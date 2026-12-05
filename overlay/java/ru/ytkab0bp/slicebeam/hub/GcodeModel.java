package ru.ytkab0bp.slicebeam.hub;

import java.io.BufferedInputStream;
import java.io.DataInputStream;
import java.io.DataOutputStream;
import java.io.File;
import java.io.FileInputStream;
import java.io.FileOutputStream;
import java.io.IOException;
import java.io.InputStream;
import java.io.BufferedOutputStream;
import java.io.RandomAccessFile;
import java.nio.ByteBuffer;
import java.nio.ByteOrder;
import java.nio.channels.FileChannel;
import java.util.Arrays;
import java.util.Locale;

/**
 * G-code reader for SliceHub's own viewer, built to handle prints of any size.
 *
 * The file is read once, line by line. Every move becomes a 5-byte record in a cache file on disk
 * (end point in 0.02 mm steps + kind; each move starts where the previous one ended) and only a
 * per-layer index stays in memory, so a 300 MB G-code needs a few MB of RAM. Layers are read back
 * from the cache one at a time.
 *
 * Print time: the slicer's own estimate for the printer is read from the file. A simple motion
 * model (feedrate + acceleration from the file) gives every move a weight, which spreads that
 * total over layers and feature types.
 */
public final class GcodeModel {

    // ---------------------------------------------------------------- kinds of moves

    public static final byte TRAVEL = 0, OUTER_WALL = 1, INNER_WALL = 2, OVERHANG = 3, SPARSE_INFILL = 4,
            SOLID_INFILL = 5, TOP = 6, BOTTOM = 7, BRIDGE = 8, GAP = 9, SKIRT = 10, SUPPORT = 11,
            SUPPORT_IF = 12, TOWER = 13, IRONING = 14, CUSTOM = 15, WIPE = 16, RETRACT = 17, JUMP = 18;
    /** JUMP = the head position changed without a drawn move (homing, G92); never drawn. */
    public static final int KINDS = 19;
    /** Kinds that lay down plastic. */
    public static final int FIRST_EXTRUSION = OUTER_WALL, LAST_EXTRUSION = CUSTOM;

    public static final String[] NAMES = {
            "Travel", "Outer wall", "Inner wall", "Overhang wall", "Sparse infill",
            "Internal solid infill", "Top surface", "Bottom surface", "Bridge", "Gap infill", "Skirt / brim",
            "Support", "Support interface", "Prime tower", "Ironing", "Custom", "Wipe", "Retraction", "Jump"};

    public static final int[] COLORS = {
            0xFF3D5AFE, 0xFFFF7D38, 0xFFFFE64D, 0xFF3355FF, 0xFFB03029,
            0xFF9654CC, 0xFFF04040, 0xFF4F7DFF, 0xFF4D80BA, 0xFFF2F2F2, 0xFF00A88A,
            0xFF4CE05A, 0xFF1E9E3A, 0xFFB3E3AB, 0xFFFF8C69, 0xFF5ED194, 0xFFFFD23F, 0xFFE040FB, 0};

    public static boolean isExtrusion(int kind) {
        return kind >= FIRST_EXTRUSION && kind <= LAST_EXTRUSION;
    }

    static final int RECORD = 5;
    static final float UNIT = 0.02f;

    static int q(double v) {
        long r = Math.round(v / UNIT);
        return (int) Math.max(Short.MIN_VALUE, Math.min(Short.MAX_VALUE, r));
    }

    // ---------------------------------------------------------------- results

    public final File source;
    public final File cache;

    public int layerCount;
    long[] layerStart = new long[256];
    int[] layerSize = new int[256];
    float[] layerZ = new float[256];
    float[] layerHeight = new float[256];
    double[] layerTime = new double[256];
    int[] layerKinds = new int[256 * KINDS];
    short[] layerSX = new short[256], layerSY = new short[256];

    public float minX = Float.MAX_VALUE, minY = Float.MAX_VALUE, maxX = -Float.MAX_VALUE, maxY = -Float.MAX_VALUE, maxZ;
    public long segments;

    /** Seconds per kind (scaled to the slicer's total when the file has one). */
    public final double[] kindTime = new double[KINDS];
    /** Filament length (mm) per kind. */
    public final double[] kindFilament = new double[KINDS];

    /** From the file's comments; NaN / null when missing. */
    public double slicerTimeSeconds = Double.NaN;
    public double filamentMm = Double.NaN, filamentGrams = Double.NaN;
    public String printer, filamentType;
    /** True when the times came from the slicer's estimate, false when only our own model was used. */
    public boolean timeFromSlicer;

    public interface Progress {
        /** @return false to cancel */
        boolean onProgress(float fraction);
    }

    private GcodeModel(File source, File cache) {
        this.source = source;
        this.cache = cache;
    }

    public float z(int layer) { return layerZ[layer]; }
    public float height(int layer) { return layerHeight[layer]; }
    public double time(int layer) { return layerTime[layer]; }
    public int size(int layer) { return layerSize[layer]; }
    /** How many moves of this kind the layer has. */
    public int count(int layer, int kind) { return layerKinds[layer * KINDS + kind]; }

    /** Bed rectangle from the printer settings in the file (NaN when unknown). */
    public float bedMinX = Float.NaN, bedMinY = Float.NaN, bedMaxX = Float.NaN, bedMaxY = Float.NaN;

    public double totalTime() {
        double t = 0;
        for (double k : kindTime) t += k;
        return t;
    }

    /** Seconds from the start of the print to the end of this layer. */
    public double timeUntilEnd(int layer) {
        double t = 0;
        for (int i = 0; i <= layer && i < layerCount; i++) t += layerTime[i];
        return t;
    }

    // ---------------------------------------------------------------- reading a layer back

    /** One layer's moves in print order. */
    public static final class Layer {
        public final float[] xy;   // 4 per move: x1 y1 x2 y2
        public final byte[] kind;  // 1 per move
        public final int count;

        Layer(int n) {
            xy = new float[n * 4];
            kind = new byte[n];
            count = n;
        }
    }

    public Layer readLayer(int layer) throws IOException {
        int n = layerSize[layer];
        Layer out = new Layer(n);
        if (n == 0) return out;
        ByteBuffer buf = ByteBuffer.allocate(n * RECORD).order(ByteOrder.LITTLE_ENDIAN);
        float px = layerSX[layer] * UNIT, py = layerSY[layer] * UNIT;
        try (RandomAccessFile raf = new RandomAccessFile(cache, "r"); FileChannel ch = raf.getChannel()) {
            long pos = layerStart[layer] * RECORD;
            while (buf.hasRemaining()) {
                int r = ch.read(buf, pos + buf.position());
                if (r < 0) break;
            }
        }
        buf.flip();
        for (int i = 0; i < n; i++) {
            float nx = buf.getShort() * UNIT, ny = buf.getShort() * UNIT;
            out.xy[i * 4] = px;
            out.xy[i * 4 + 1] = py;
            out.xy[i * 4 + 2] = nx;
            out.xy[i * 4 + 3] = ny;
            out.kind[i] = buf.get();
            px = nx;
            py = ny;
        }
        return out;
    }

    // ---------------------------------------------------------------- loading

    /** Reads (or reuses the cached result for) a G-code file. */
    public static GcodeModel load(File gcode, File cacheDir, Progress progress) throws IOException {
        if (!cacheDir.exists()) cacheDir.mkdirs();
        String key = Integer.toHexString((gcode.getAbsolutePath() + "|" + gcode.length() + "|" + gcode.lastModified()).hashCode());
        File bin = new File(cacheDir, key + ".moves");
        File idx = new File(cacheDir, key + ".index");
        GcodeModel m = new GcodeModel(gcode, bin);
        if (bin.isFile() && idx.isFile()) {
            try {
                m.readIndex(idx);
                if (progress != null) progress.onProgress(1f);
                return m;
            } catch (Exception ignored) {
                // fall through and read the G-code again
            }
        }
        // Keep the cache small: only the most recent viewed files.
        File[] old = cacheDir.listFiles();
        if (old != null && old.length > 2) {
            Arrays.sort(old, (a, b) -> Long.compare(a.lastModified(), b.lastModified()));
            for (int i = 0; i < old.length - 2; i++) old[i].delete();
        }
        boolean ok = false;
        try {
            new Parser(m, progress).run();
            m.writeIndex(idx);
            ok = true;
        } finally {
            if (!ok) {
                bin.delete();
                idx.delete();
            }
        }
        return m;
    }

    private static final int INDEX_VERSION = 5;

    private void writeIndex(File f) throws IOException {
        try (DataOutputStream o = new DataOutputStream(new BufferedOutputStream(new FileOutputStream(f)))) {
            o.writeInt(INDEX_VERSION);
            o.writeInt(layerCount);
            for (int i = 0; i < layerCount; i++) {
                o.writeLong(layerStart[i]);
                o.writeInt(layerSize[i]);
                o.writeFloat(layerZ[i]);
                o.writeFloat(layerHeight[i]);
                o.writeDouble(layerTime[i]);
                for (int k = 0; k < KINDS; k++) o.writeInt(layerKinds[i * KINDS + k]);
                o.writeShort(layerSX[i]);
                o.writeShort(layerSY[i]);
            }
            o.writeFloat(minX); o.writeFloat(minY); o.writeFloat(maxX); o.writeFloat(maxY); o.writeFloat(maxZ);
            o.writeLong(segments);
            for (int k = 0; k < KINDS; k++) { o.writeDouble(kindTime[k]); o.writeDouble(kindFilament[k]); }
            o.writeDouble(slicerTimeSeconds); o.writeDouble(filamentMm); o.writeDouble(filamentGrams);
            o.writeUTF(printer == null ? "" : printer);
            o.writeUTF(filamentType == null ? "" : filamentType);
            o.writeBoolean(timeFromSlicer);
            o.writeFloat(bedMinX); o.writeFloat(bedMinY); o.writeFloat(bedMaxX); o.writeFloat(bedMaxY);
        }
    }

    private void readIndex(File f) throws IOException {
        try (DataInputStream in = new DataInputStream(new BufferedInputStream(new FileInputStream(f)))) {
            if (in.readInt() != INDEX_VERSION) throw new IOException("old cache");
            int n = in.readInt();
            ensure(n);
            layerCount = n;
            for (int i = 0; i < n; i++) {
                layerStart[i] = in.readLong();
                layerSize[i] = in.readInt();
                layerZ[i] = in.readFloat();
                layerHeight[i] = in.readFloat();
                layerTime[i] = in.readDouble();
                for (int k = 0; k < KINDS; k++) layerKinds[i * KINDS + k] = in.readInt();
                layerSX[i] = in.readShort();
                layerSY[i] = in.readShort();
            }
            minX = in.readFloat(); minY = in.readFloat(); maxX = in.readFloat(); maxY = in.readFloat(); maxZ = in.readFloat();
            segments = in.readLong();
            for (int k = 0; k < KINDS; k++) { kindTime[k] = in.readDouble(); kindFilament[k] = in.readDouble(); }
            slicerTimeSeconds = in.readDouble(); filamentMm = in.readDouble(); filamentGrams = in.readDouble();
            String p = in.readUTF(); printer = p.isEmpty() ? null : p;
            String ft = in.readUTF(); filamentType = ft.isEmpty() ? null : ft;
            timeFromSlicer = in.readBoolean();
            bedMinX = in.readFloat(); bedMinY = in.readFloat(); bedMaxX = in.readFloat(); bedMaxY = in.readFloat();
        }
    }

    void ensure(int n) {
        if (n <= layerStart.length) return;
        int cap = Math.max(n, layerStart.length * 2);
        layerStart = Arrays.copyOf(layerStart, cap);
        layerSize = Arrays.copyOf(layerSize, cap);
        layerZ = Arrays.copyOf(layerZ, cap);
        layerHeight = Arrays.copyOf(layerHeight, cap);
        layerTime = Arrays.copyOf(layerTime, cap);
        layerKinds = Arrays.copyOf(layerKinds, cap * KINDS);
        layerSX = Arrays.copyOf(layerSX, cap);
        layerSY = Arrays.copyOf(layerSY, cap);
    }

    // ---------------------------------------------------------------- formatting helpers

    public static String formatTime(double seconds) {
        if (Double.isNaN(seconds) || seconds < 0) return "–";
        long s = Math.round(seconds);
        long d = s / 86400, h = (s % 86400) / 3600, m = (s % 3600) / 60, sec = s % 60;
        if (d > 0) return String.format(Locale.US, "%dd %dh %dm", d, h, m);
        if (h > 0) return String.format(Locale.US, "%dh %dm", h, m);
        if (m > 0) return String.format(Locale.US, "%dm %ds", m, sec);
        return sec + "s";
    }

    /** "1d 2h 3m 4s", "2h 3m", "45m 12s", "75s" → seconds. */
    static double parseDuration(String s) {
        if (s == null) return Double.NaN;
        double total = 0;
        boolean any = false;
        double num = 0;
        boolean inNum = false, frac = false;
        double scale = 0.1;
        for (int i = 0; i < s.length(); i++) {
            char c = s.charAt(i);
            if (c >= '0' && c <= '9') {
                if (!inNum) { num = 0; inNum = true; frac = false; scale = 0.1; }
                if (frac) { num += (c - '0') * scale; scale /= 10; } else num = num * 10 + (c - '0');
            } else if (c == '.' && inNum) {
                frac = true;
            } else if (inNum && (c == 'd' || c == 'h' || c == 'm' || c == 's')) {
                total += num * (c == 'd' ? 86400 : c == 'h' ? 3600 : c == 'm' ? 60 : 1);
                any = true;
                inNum = false;
            } else if (inNum && c != ' ') {
                inNum = false;
            }
        }
        if (!any && inNum) return num; // plain seconds
        return any ? total : Double.NaN;
    }

    // ---------------------------------------------------------------- the parser

    static final class Parser {
        private final GcodeModel m;
        private final Progress progress;

        // machine state
        private double x, y, z, e;
        private boolean absXYZ = true, absE = true, eModeSet;
        private double feed = 50; // mm/s
        private double accelPrint = 0, accelTravel = 0, accelDefault = 0;
        private double maxAccelConfig = 0, maxAccelExtrudingConfig = 0, maxAccelTravelConfig = 0;
        private byte feature = CUSTOM;
        private boolean inWipe;

        // layers
        private boolean markerMode;
        private int cur = -1;              // current layer
        private boolean curHasExtrusion;
        private float pendingZ = Float.NaN, pendingHeight = Float.NaN;
        private double lastExtrusionZ = Double.NaN;

        // output
        private final ByteBuffer out = ByteBuffer.allocate(RECORD * 8192).order(ByteOrder.LITTLE_ENDIAN);
        private FileChannel ch;
        private long written;

        private final double[] rawKindTime = new double[KINDS];
        private double[] rawLayerTime;
        private double totalRaw;
        private double prevSpeed;

        Parser(GcodeModel m, Progress progress) {
            this.m = m;
            this.progress = progress;
            rawLayerTime = new double[256];
        }

        void run() throws IOException {
            long total = Math.max(1, m.source.length());
            try (InputStream in = new BufferedInputStream(new FileInputStream(m.source), 1 << 20);
                 FileOutputStream fos = new FileOutputStream(m.cache)) {
                ch = fos.getChannel();
                byte[] line = new byte[4096];
                int len = 0;
                long read = 0, nextReport = 0;
                byte[] chunk = new byte[1 << 16];
                int n;
                while ((n = in.read(chunk)) > 0) {
                    for (int i = 0; i < n; i++) {
                        byte b = chunk[i];
                        if (b == '\n') {
                            handleLine(line, len);
                            len = 0;
                        } else if (b != '\r') {
                            if (len < line.length) line[len++] = b;
                        }
                    }
                    read += n;
                    if (read >= nextReport) {
                        nextReport = read + total / 200 + 1;
                        if (progress != null && !progress.onProgress(Math.min(0.99f, read / (float) total))) {
                            throw new IOException("Cancelled");
                        }
                    }
                }
                if (len > 0) handleLine(line, len);
                closeLayer();
                flush();
            }
            finish();
        }

        // ------------------------------------------------------------ lines

        private void handleLine(byte[] b, int len) {
            int i = 0;
            while (i < len && (b[i] == ' ' || b[i] == '\t')) i++;
            if (i >= len) return;
            if (b[i] == ';') {
                comment(new String(b, i + 1, len - i - 1, java.nio.charset.StandardCharsets.UTF_8).trim());
                return;
            }
            // strip trailing comment
            int end = i;
            while (end < len && b[end] != ';') end++;
            char letter = (char) (b[i] | 0x20); // lower
            if (letter != 'g' && letter != 'm') return;
            int code = 0, p = i + 1;
            boolean digits = false;
            while (p < end && b[p] >= '0' && b[p] <= '9') { code = code * 10 + (b[p] - '0'); p++; digits = true; }
            if (!digits) return;
            if (p < end && b[p] == '.') { // G1.1 etc - ignore subcodes
                p++;
                while (p < end && b[p] >= '0' && b[p] <= '9') p++;
            }
            if (letter == 'g') {
                switch (code) {
                    case 0: case 1: move(b, p, end, false, false); break;
                    case 2: move(b, p, end, true, true); break;
                    case 3: move(b, p, end, true, false); break;
                    case 4: dwell(b, p, end); break;
                    case 90: absXYZ = true; if (!eModeSet) absE = true; break;
                    case 91: absXYZ = false; if (!eModeSet) absE = false; break;
                    case 92: setPosition(b, p, end); break;
                    case 28: homing(b, p, end); break;
                    default: break;
                }
            } else {
                switch (code) {
                    case 82: absE = true; eModeSet = true; break;
                    case 83: absE = false; eModeSet = true; break;
                    case 204: accel(b, p, end); break;
                    default: break;
                }
            }
        }

        // parsed words of the current command
        private final double[] w = new double[26];
        private final boolean[] has = new boolean[26];

        private void words(byte[] b, int p, int end) {
            Arrays.fill(has, false);
            while (p < end) {
                byte c = b[p];
                int l = (c | 0x20) - 'a';
                if (l >= 0 && l < 26) {
                    p++;
                    // number
                    int start = p;
                    boolean neg = false;
                    if (p < end && (b[p] == '-' || b[p] == '+')) { neg = b[p] == '-'; p++; }
                    double v = 0, scale = 0;
                    boolean any = false;
                    while (p < end) {
                        byte d = b[p];
                        if (d >= '0' && d <= '9') {
                            any = true;
                            if (scale == 0) v = v * 10 + (d - '0');
                            else { v += (d - '0') * scale; scale /= 10; }
                        } else if (d == '.' && scale == 0) {
                            scale = 0.1;
                        } else break;
                        p++;
                    }
                    if (any) {
                        w[l] = neg ? -v : v;
                        has[l] = true;
                    } else if (p == start) {
                        // letter without a number
                    }
                } else {
                    p++;
                }
            }
        }

        private void setPosition(byte[] b, int p, int end) {
            words(b, p, end);
            boolean anyAxis = has['x' - 'a'] || has['y' - 'a'] || has['z' - 'a'] || has['e' - 'a'];
            if (!anyAxis) { x = y = z = e = 0; return; }
            if (has['x' - 'a']) x = w['x' - 'a'];
            if (has['y' - 'a']) y = w['y' - 'a'];
            if (has['z' - 'a']) z = w['z' - 'a'];
            if (has['e' - 'a']) e = w['e' - 'a'];
        }

        private void homing(byte[] b, int p, int end) {
            words(b, p, end);
            boolean any = has['x' - 'a'] || has['y' - 'a'] || has['z' - 'a'];
            if (!any || has['x' - 'a']) x = 0;
            if (!any || has['y' - 'a']) y = 0;
            if (!any || has['z' - 'a']) z = 0;
        }

        private void accel(byte[] b, int p, int end) {
            words(b, p, end);
            if (has['s' - 'a']) { accelPrint = w['s' - 'a']; accelTravel = w['s' - 'a']; }
            if (has['p' - 'a']) accelPrint = w['p' - 'a'];
            if (has['t' - 'a']) accelTravel = w['t' - 'a'];
        }

        private void dwell(byte[] b, int p, int end) {
            words(b, p, end);
            double t = 0;
            if (has['p' - 'a']) t = w['p' - 'a'] / 1000.0;
            if (has['s' - 'a']) t = w['s' - 'a'];
            addTime(t, CUSTOM);
        }

        // ------------------------------------------------------------ moves

        private void move(byte[] b, int p, int end, boolean arc, boolean clockwise) {
            words(b, p, end);
            if (has['f' - 'a'] && w['f' - 'a'] > 0) feed = w['f' - 'a'] / 60.0;
            double nx = x, ny = y, nz = z, ne = e;
            if (has['x' - 'a']) nx = absXYZ ? w['x' - 'a'] : x + w['x' - 'a'];
            if (has['y' - 'a']) ny = absXYZ ? w['y' - 'a'] : y + w['y' - 'a'];
            if (has['z' - 'a']) nz = absXYZ ? w['z' - 'a'] : z + w['z' - 'a'];
            double de = 0;
            if (has['e' - 'a']) {
                if (absE) { ne = w['e' - 'a']; de = ne - e; } else { de = w['e' - 'a']; ne = e + de; }
            }
            double dx = nx - x, dy = ny - y, dz = nz - z;
            boolean xyMove = Math.abs(dx) > 1e-6 || Math.abs(dy) > 1e-6 || (arc && (has['i' - 'a'] || has['j' - 'a']));

            byte kind;
            if (!xyMove) {
                // Z only, or E only (retract / unretract)
                double dist = Math.sqrt(dz * dz + de * de);
                if (de < -1e-6 && Math.abs(dz) < 1e-6) {
                    emit((float) x, (float) y, (float) x, (float) y, RETRACT);
                    addTime(moveTime(Math.abs(de), Math.min(feed, 120), 0), RETRACT);
                } else if (dist > 0) {
                    addTime(moveTime(dist, feed, accelTravel), TRAVEL);
                }
                x = nx; y = ny; z = nz; e = ne;
                return;
            }

            if (de > 1e-6) {
                kind = feature;
                // layers without ;LAYER_CHANGE comments: a new Z with plastic = a new layer
                if (!markerMode && (Double.isNaN(lastExtrusionZ) || Math.abs(nz - lastExtrusionZ) > 1e-4)) {
                    if (cur >= 0 && curHasExtrusion) {
                        closeLayer();
                        openLayer();
                        m.layerHeight[cur] = Double.isNaN(lastExtrusionZ) ? (float) nz : (float) (nz - lastExtrusionZ);
                    }
                    if (cur >= 0) m.layerZ[cur] = (float) nz;
                }
                lastExtrusionZ = nz;
                m.kindFilament[kind] += de;
            } else if (de < -1e-6 || inWipe) {
                kind = WIPE;
            } else {
                kind = TRAVEL;
            }
            if (cur < 0) openLayer();
            if (isExtrusion(kind)) {
                if (!curHasExtrusion && Float.isNaN(m.layerZ[cur])) m.layerZ[cur] = (float) nz;
                curHasExtrusion = true;
            }

            double accel = isExtrusion(kind) ? accelPrint : accelTravel;
            if (arc) {
                arcMove(nx, ny, nz, clockwise, kind, accel);
            } else {
                emit((float) x, (float) y, (float) nx, (float) ny, kind);
                double len = Math.sqrt(dx * dx + dy * dy + dz * dz);
                addTime(moveTime(len, feed, accel), kind);
                if (isExtrusion(kind)) bounds(nx, ny, nz);
            }
            x = nx; y = ny; z = nz; e = ne;
        }

        private void arcMove(double nx, double ny, double nz, boolean cw, byte kind, double accel) {
            double cx, cy;
            if (has['r' - 'a'] && !(has['i' - 'a'] || has['j' - 'a'])) {
                // radius form
                double r = w['r' - 'a'];
                double mx = (x + nx) / 2, my = (y + ny) / 2;
                double dx = nx - x, dy = ny - y;
                double d = Math.sqrt(dx * dx + dy * dy);
                if (d < 1e-9) return;
                double hh = Math.sqrt(Math.max(0, r * r - d * d / 4));
                double sgn = (cw ^ (r < 0)) ? -1 : 1;
                cx = mx - sgn * hh * dy / d;
                cy = my + sgn * hh * dx / d;
            } else {
                cx = x + (has['i' - 'a'] ? w['i' - 'a'] : 0);
                cy = y + (has['j' - 'a'] ? w['j' - 'a'] : 0);
            }
            double r = Math.hypot(x - cx, y - cy);
            double a0 = Math.atan2(y - cy, x - cx), a1 = Math.atan2(ny - cy, nx - cx);
            double sweep = a1 - a0;
            if (cw) { if (sweep >= -1e-9) sweep -= 2 * Math.PI; } else { if (sweep <= 1e-9) sweep += 2 * Math.PI; }
            double length = Math.abs(sweep) * r;
            int steps = (int) Math.max(2, Math.min(64, Math.ceil(length / 0.8)));
            double px = x, py = y;
            for (int s = 1; s <= steps; s++) {
                double a = a0 + sweep * s / steps;
                double qx = s == steps ? nx : cx + r * Math.cos(a);
                double qy = s == steps ? ny : cy + r * Math.sin(a);
                emit((float) px, (float) py, (float) qx, (float) qy, kind);
                if (isExtrusion(kind)) bounds(qx, qy, nz);
                px = qx; py = qy;
            }
            addTime(moveTime(Math.hypot(length, nz - z), feed, accel), kind);
        }

        private void bounds(double px, double py, double pz) {
            if (px < m.minX) m.minX = (float) px;
            if (px > m.maxX) m.maxX = (float) px;
            if (py < m.minY) m.minY = (float) py;
            if (py > m.maxY) m.maxY = (float) py;
            if (pz > m.maxZ) m.maxZ = (float) pz;
        }

        /** Trapezoid with the speed carried over from the last move (a rough junction model). */
        private double moveTime(double dist, double v, double a) {
            if (dist <= 0) return 0;
            if (v <= 0) v = 10;
            if (a <= 0) a = accelDefault > 0 ? accelDefault : (maxAccelExtrudingConfig > 0 ? maxAccelExtrudingConfig : 1500);
            double v0 = Math.min(Math.min(prevSpeed, v), 8);
            prevSpeed = v;
            double accelDist = (v * v - v0 * v0) / a; // up and down
            if (dist >= accelDist) return (dist - accelDist) / v + 2 * (v - v0) / a;
            double peak = Math.sqrt(v0 * v0 + a * dist);
            return 2 * (peak - v0) / a;
        }

        private void addTime(double t, byte kind) {
            if (t <= 0) return;
            rawKindTime[kind] += t;
            totalRaw += t;
            if (cur >= 0) rawLayerTime[cur] += t; else preTime += t;
        }

        // ------------------------------------------------------------ comments

        private void comment(String c) {
            if (c.isEmpty()) return;
            char c0 = c.charAt(0);
            if ((c0 == 'L' && (c.startsWith("LAYER_CHANGE") || c.startsWith("LAYER:"))) || (c0 == 'C' && c.startsWith("CHANGE_LAYER"))) {
                if (!markerMode && cur == 0 && curHasExtrusion) {
                    // Start G-code (purge line) before the first layer marker belongs to layer 1.
                    markerMode = true;
                    m.layerZ[cur] = Float.NaN;
                    m.layerHeight[cur] = Float.NaN;
                } else {
                    markerMode = true;
                    closeLayer();
                    openLayer();
                }
                if (!Float.isNaN(pendingZ)) { m.layerZ[cur] = pendingZ; pendingZ = Float.NaN; }
                return;
            }
            if ((c0 == 'Z' && c.startsWith("Z:")) || (c0 == 'Z' && c.startsWith("Z_HEIGHT:"))) {
                float v = parseFloat(c.substring(c.indexOf(':') + 1));
                if (cur >= 0 && markerMode && Float.isNaN(m.layerZ[cur])) m.layerZ[cur] = v; else if (!markerMode || cur < 0) pendingZ = v;
                return;
            }
            if ((c0 == 'H' && c.startsWith("HEIGHT:")) || (c0 == 'L' && c.startsWith("LAYER_HEIGHT:"))) {
                float v = parseFloat(c.substring(c.indexOf(':') + 1));
                if (cur >= 0) m.layerHeight[cur] = v;
                return;
            }
            if ((c0 == 'T' && c.startsWith("TYPE:")) || (c0 == 'F' && c.startsWith("FEATURE:"))) {
                feature = featureOf(c.substring(c.indexOf(':') + 1).trim());
                return;
            }
            if (c.startsWith("WIPE_START")) { inWipe = true; return; }
            if (c.startsWith("WIPE_END")) { inWipe = false; return; }
            if (c0 == 'T' && c.startsWith("TIME:")) { // Cura, seconds
                double v = parseFloat(c.substring(5));
                if (!Double.isNaN(v) && Double.isNaN(m.slicerTimeSeconds)) m.slicerTimeSeconds = v;
                return;
            }
            if (c0 == 'F' && c.startsWith("Filament used:")) { // Cura, metres
                double v = parseFloat(c.substring(14).replace("m", ""));
                if (!Double.isNaN(v) && Double.isNaN(m.filamentMm)) m.filamentMm = v * 1000;
                return;
            }
            int eq = c.indexOf('=');
            String lower = c.toLowerCase(Locale.ROOT);
            if (lower.contains("estimated printing time (normal mode)") && eq > 0) {
                m.slicerTimeSeconds = parseDuration(c.substring(eq + 1));
            } else if (lower.contains("total estimated time")) {
                // Bambu / Orca: "; model printing time: 1h 2m; total estimated time: 1h 9m"
                int k = lower.indexOf("total estimated time");
                String rest = c.substring(k + "total estimated time".length()).replaceFirst("^[\\s:=]+", "");
                int semi = rest.indexOf(';');
                double v = parseDuration(semi >= 0 ? rest.substring(0, semi) : rest);
                if (!Double.isNaN(v)) m.slicerTimeSeconds = v;
            } else if (eq > 0) {
                String keyName = lower.substring(0, eq).trim();
                String value = c.substring(eq + 1).trim();
                switch (keyName) {
                    case "filament used [mm]": m.filamentMm = sumList(value); break;
                    case "filament used [g]":
                    case "total filament used [g]": m.filamentGrams = sumList(value); break;
                    case "printer_model":
                        if (!value.isEmpty()) m.printer = value;
                        break;
                    case "printer_settings_id":
                        if (m.printer == null && !value.isEmpty()) m.printer = value.replace("\"", "");
                        break;
                    case "filament_type":
                        if (!value.isEmpty()) m.filamentType = value.split(";")[0].trim();
                        break;
                    case "printable_area":
                    case "bed_shape":
                        bed(value);
                        break;
                    case "default_acceleration":
                        accelDefault = firstNumber(value);
                        break;
                    case "machine_max_acceleration_extruding":
                        maxAccelExtrudingConfig = firstNumber(value);
                        break;
                    case "machine_max_acceleration_travel":
                        maxAccelTravelConfig = firstNumber(value);
                        break;
                    default: break;
                }
            }
        }

        /** "0x0,220x0,220x220,0x220" */
        private void bed(String value) {
            float a = Float.MAX_VALUE, b = Float.MAX_VALUE, c = -Float.MAX_VALUE, d = -Float.MAX_VALUE;
            boolean any = false;
            for (String pt : value.replace("\"", "").split(",")) {
                int xi = pt.indexOf('x');
                if (xi <= 0) continue;
                float px = parseFloat(pt.substring(0, xi)), py = parseFloat(pt.substring(xi + 1));
                if (Float.isNaN(px) || Float.isNaN(py)) continue;
                a = Math.min(a, px); b = Math.min(b, py); c = Math.max(c, px); d = Math.max(d, py);
                any = true;
            }
            if (any && c > a && d > b) { m.bedMinX = a; m.bedMinY = b; m.bedMaxX = c; m.bedMaxY = d; }
        }

        static byte featureOf(String raw) {
            String t = raw.toLowerCase(Locale.ROOT).replace('-', ' ').replace('_', ' ');
            if (t.contains("support interface") || t.contains("support transition") || t.contains("support material interface")) return SUPPORT_IF;
            if (t.contains("support")) return SUPPORT;
            if (t.contains("overhang")) return OVERHANG;
            if (t.contains("outer wall") || t.contains("external perimeter") || t.equals("wall outer")) return OUTER_WALL;
            if (t.contains("inner wall") || t.contains("perimeter") || t.equals("wall inner") || t.contains("wall")) return INNER_WALL;
            if (t.contains("bridge")) return BRIDGE;
            if (t.contains("top")) return TOP;
            if (t.contains("bottom")) return BOTTOM;
            if (t.contains("internal solid") || t.contains("solid infill") || t.equals("skin")) return SOLID_INFILL;
            if (t.contains("gap")) return GAP;
            if (t.contains("ironing")) return IRONING;
            if (t.contains("skirt") || t.contains("brim")) return SKIRT;
            if (t.contains("prime tower") || t.contains("wipe tower")) return TOWER;
            if (t.contains("infill") || t.equals("fill")) return SPARSE_INFILL;
            return CUSTOM;
        }

        private static float parseFloat(String s) {
            try {
                return Float.parseFloat(s.trim());
            } catch (Exception e) {
                return Float.NaN;
            }
        }

        private static double firstNumber(String s) {
            for (String part : s.split("[,;\\s]+")) {
                try { return Double.parseDouble(part); } catch (Exception ignored) {}
            }
            return 0;
        }

        private static double sumList(String s) {
            double t = 0;
            boolean any = false;
            for (String part : s.split("[,;\\s]+")) {
                try { t += Double.parseDouble(part); any = true; } catch (Exception ignored) {}
            }
            return any ? t : Double.NaN;
        }

        // ------------------------------------------------------------ layers and output

        private void openLayer() {
            cur++;
            m.ensure(cur + 1);
            if (cur >= rawLayerTime.length) rawLayerTime = Arrays.copyOf(rawLayerTime, Math.max(cur + 1, rawLayerTime.length * 2));
            m.layerStart[cur] = written;
            m.layerSX[cur] = (short) lastQX;
            m.layerSY[cur] = (short) lastQY;
            m.layerSize[cur] = 0;
            m.layerZ[cur] = Float.NaN;
            m.layerHeight[cur] = Float.NaN;
            Arrays.fill(m.layerKinds, cur * KINDS, cur * KINDS + KINDS, 0);
            rawLayerTime[cur] = 0;
            curHasExtrusion = false;
        }

        /** Ends the current layer. A layer with no plastic (only travel) is folded into the next one. */
        private void closeLayer() {
            if (cur < 0) return;
            if (!curHasExtrusion) {
                // Keep its moves (they're already written) but merge them into the next layer.
                long start = m.layerStart[cur];
                double t = rawLayerTime[cur];
                int[] counts = Arrays.copyOfRange(m.layerKinds, cur * KINDS, cur * KINDS + KINDS);
                cur--;
                if (cur >= 0) {
                    for (int k = 0; k < KINDS; k++) m.layerKinds[cur * KINDS + k] += counts[k];
                    // previous layer absorbs the travel moves so nothing is lost
                    m.layerSize[cur] = (int) (written - m.layerStart[cur]);
                    rawLayerTime[cur] += t;
                } else {
                    // nothing before: the next layer starts at these moves
                    for (int k = 0; k < KINDS; k++) pendingKinds[k] += counts[k];
                    if (pendingStart < 0) {
                        pendingStart = start;
                        pendingSX = m.layerSX[0];
                        pendingSY = m.layerSY[0];
                    }
                    pendingTime += t;
                }
                return;
            }
            if (pendingStart >= 0) {
                m.layerStart[cur] = pendingStart;
                m.layerSX[cur] = pendingSX;
                m.layerSY[cur] = pendingSY;
                for (int k = 0; k < KINDS; k++) m.layerKinds[cur * KINDS + k] += pendingKinds[k];
                rawLayerTime[cur] += pendingTime;
                pendingStart = -1;
                pendingTime = 0;
            }
            m.layerSize[cur] = (int) (written - m.layerStart[cur]);
            if (Float.isNaN(m.layerZ[cur])) m.layerZ[cur] = (float) z;
            if (Float.isNaN(m.layerHeight[cur]) || m.layerHeight[cur] <= 0) {
                float prev = cur > 0 ? m.layerZ[cur - 1] : 0;
                m.layerHeight[cur] = m.layerZ[cur] - prev;
            }
            m.layerCount = cur + 1;
        }

        private long pendingStart = -1;
        private short pendingSX, pendingSY;
        private final int[] pendingKinds = new int[KINDS];
        private double pendingTime, preTime;

        private int lastQX, lastQY;

        private void emit(float x1, float y1, float x2, float y2, byte kind) {
            if (cur < 0) openLayer();
            int sx = q(x1), sy = q(y1);
            if (sx != lastQX || sy != lastQY) put(sx, sy, JUMP);
            put(q(x2), q(y2), kind);
        }

        private void put(int qx, int qy, byte kind) {
            if (out.remaining() < RECORD) flush();
            out.putShort((short) qx).putShort((short) qy).put(kind);
            written++;
            m.layerSize[cur]++;
            m.layerKinds[cur * KINDS + kind]++;
            lastQX = qx;
            lastQY = qy;
        }

        private void flush() {
            out.flip();
            try {
                while (out.hasRemaining()) ch.write(out);
            } catch (IOException ex) {
                throw new RuntimeException(ex);
            }
            out.clear();
        }

        private void finish() {
            m.segments = written;
            if (m.layerCount == 0 && cur >= 0) {
                // file without any plastic: show what is there as one layer
                m.layerCount = 1;
                m.layerSize[0] = (int) written;
                if (Float.isNaN(m.layerZ[0])) m.layerZ[0] = (float) z;
            }
            if (m.minX > m.maxX) { m.minX = 0; m.maxX = 200; m.minY = 0; m.maxY = 200; }
            // Spread the slicer's estimate (it knows the printer) using our per-move weights.
            double scale = 1;
            m.timeFromSlicer = !Double.isNaN(m.slicerTimeSeconds) && m.slicerTimeSeconds > 0 && totalRaw > 0;
            if (m.timeFromSlicer) scale = m.slicerTimeSeconds / totalRaw;
            for (int k = 0; k < KINDS; k++) m.kindTime[k] = rawKindTime[k] * scale;
            for (int i = 0; i < m.layerCount; i++) m.layerTime[i] = rawLayerTime[i] * scale;
            // time spent before the first layer (start G-code, heating moves) goes to layer 1
            if (m.layerCount > 0) m.layerTime[0] += (preTime + pendingTime) * scale;
        }
    }
}
