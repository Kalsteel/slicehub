package ru.ytkab0bp.slicebeam.hub;

import android.content.ContentResolver;
import android.content.Context;
import android.database.Cursor;
import android.net.Uri;
import android.provider.OpenableColumns;
import android.util.Base64;
import android.webkit.CookieManager;

import java.io.File;
import java.io.FileInputStream;
import java.io.FileOutputStream;
import java.io.IOException;
import java.io.InputStream;
import java.io.OutputStream;
import java.net.HttpURLConnection;
import java.net.URL;
import java.net.URLDecoder;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Collections;
import java.util.Enumeration;
import java.util.List;
import java.util.Locale;
import java.util.regex.Matcher;
import java.util.regex.Pattern;
import java.util.zip.ZipEntry;
import java.util.zip.ZipFile;

/**
 * Downloads or imports model files, works out what they really are (sites often send .3mf as
 * "application/zip" or wrap several STLs in one .zip), and leaves ready-to-slice files in
 * {@link #modelsDir(Context)}.
 */
public final class ModelImporter {
    public static final List<String> MODEL_EXTENSIONS = Arrays.asList("stl", "3mf", "obj", "amf");

    public interface Progress {
        void onProgress(long done, long total);
        boolean isCancelled();
    }

    /** Outcome of {@link #prepare(File)}: either one model, an archive to pick from, or an error. */
    public static final class Prepared {
        public File model;
        public File archive;
        public List<String> entries;
        public String error;

        static Prepared model(File f) { Prepared p = new Prepared(); p.model = f; return p; }
        static Prepared error(String e) { Prepared p = new Prepared(); p.error = e; return p; }
    }

    public static class CancelledException extends IOException {
        public CancelledException() { super("Cancelled"); }
    }

    public static File modelsDir(Context ctx) {
        File f = new File(ctx.getFilesDir(), "hub_models");
        if (!f.exists()) f.mkdirs();
        return f;
    }

    public static List<File> listModels(Context ctx) {
        File[] files = modelsDir(ctx).listFiles();
        List<File> out = new ArrayList<>();
        if (files == null) return out;
        for (File f : files) {
            if (f.isFile() && isModelName(f.getName())) out.add(f);
        }
        Collections.sort(out, (a, b) -> Long.compare(b.lastModified(), a.lastModified()));
        return out;
    }

    public static boolean isModelName(String name) {
        return MODEL_EXTENSIONS.contains(extension(name));
    }

    public static String extension(String name) {
        if (name == null) return "";
        int dot = name.lastIndexOf('.');
        if (dot < 0 || dot == name.length() - 1) return "";
        return name.substring(dot + 1).toLowerCase(Locale.ROOT);
    }

    // ---------------------------------------------------------------- downloading

    public static File download(Context ctx, String url, String userAgent, String referer,
                                String contentDisposition, Progress progress) throws IOException {
        CookieManager cookies = CookieManager.getInstance();
        HttpURLConnection conn = null;
        String current = url;
        for (int hop = 0; hop < 12; hop++) {
            URL u = new URL(current);
            conn = (HttpURLConnection) u.openConnection();
            conn.setInstanceFollowRedirects(false);
            conn.setConnectTimeout(20000);
            conn.setReadTimeout(60000);
            if (userAgent != null) conn.setRequestProperty("User-Agent", userAgent);
            if (referer != null) conn.setRequestProperty("Referer", referer);
            conn.setRequestProperty("Accept", "*/*");
            String cookie = cookies.getCookie(current);
            if (cookie != null) conn.setRequestProperty("Cookie", cookie);

            int code = conn.getResponseCode();
            List<String> setCookies = conn.getHeaderFields().get("Set-Cookie");
            if (setCookies != null) {
                for (String c : setCookies) cookies.setCookie(current, c);
            }
            if (code >= 300 && code < 400) {
                String loc = conn.getHeaderField("Location");
                conn.disconnect();
                if (loc == null) throw new IOException("Redirect without a location");
                current = new URL(u, loc).toString();
                continue;
            }
            if (code >= 400) {
                conn.disconnect();
                if (code == 401 || code == 403) {
                    throw new IOException("The site refused the download (" + code + "). Log in to the site in the browser, then tap Download again.");
                }
                throw new IOException("The site returned error " + code + ".");
            }
            break;
        }
        if (conn == null) throw new IOException("Too many redirects");

        String name = parseContentDisposition(conn.getHeaderField("Content-Disposition"));
        if (name == null) name = parseContentDisposition(contentDisposition);
        if (name == null) name = nameFromUrl(current);
        if (name == null) name = nameFromUrl(url);

        long total = -1;
        try {
            String len = conn.getHeaderField("Content-Length");
            if (len != null) total = Long.parseLong(len.trim());
        } catch (NumberFormatException ignored) {}

        File partial = new File(modelsDir(ctx), ".download.partial");
        try (InputStream in = conn.getInputStream(); OutputStream out = new FileOutputStream(partial)) {
            copy(in, out, total, progress);
        } catch (IOException e) {
            partial.delete();
            throw e;
        } finally {
            conn.disconnect();
        }
        File dest = uniqueFile(modelsDir(ctx), sanitize(name));
        if (!partial.renameTo(dest)) throw new IOException("Could not save the file");
        return dest;
    }

    /** For blob: and data: downloads, which the page hands over as a data URL. */
    public static File saveDataUrl(Context ctx, String dataUrl, String name) throws IOException {
        int comma = dataUrl.indexOf(',');
        if (comma < 0) throw new IOException("Bad data from the page");
        String meta = dataUrl.substring(0, comma);
        String payload = dataUrl.substring(comma + 1);
        byte[] bytes;
        if (meta.contains(";base64")) {
            bytes = Base64.decode(payload, Base64.DEFAULT);
        } else {
            bytes = Uri.decode(payload).getBytes("UTF-8");
        }
        File dest = uniqueFile(modelsDir(ctx), sanitize(name == null ? "model" : name));
        try (FileOutputStream fos = new FileOutputStream(dest)) {
            fos.write(bytes);
        }
        return dest;
    }

    /** Copies a file picked from the phone (or shared from another app) into the models folder. */
    public static File importUri(Context ctx, Uri uri, Progress progress) throws IOException {
        ContentResolver resolver = ctx.getContentResolver();
        String name = null;
        long size = -1;
        try (Cursor c = resolver.query(uri, new String[]{OpenableColumns.DISPLAY_NAME, OpenableColumns.SIZE}, null, null, null)) {
            if (c != null && c.moveToFirst()) {
                name = c.getString(0);
                if (!c.isNull(1)) size = c.getLong(1);
            }
        } catch (Exception ignored) {}
        if (name == null) name = uri.getLastPathSegment();
        File dest = uniqueFile(modelsDir(ctx), sanitize(name == null ? "model" : name));
        try (InputStream in = resolver.openInputStream(uri); OutputStream out = new FileOutputStream(dest)) {
            if (in == null) throw new IOException("Could not open the file");
            copy(in, out, size, progress);
        } catch (IOException e) {
            dest.delete();
            throw e;
        }
        return dest;
    }

    // ---------------------------------------------------------------- figuring out what we got

    public static Prepared prepare(File raw) {
        try {
            byte[] head = readHead(raw, 512);
            String lower = raw.getName().toLowerCase(Locale.ROOT);

            if (isZip(head)) {
                List<String> models = new ArrayList<>();
                boolean is3mf = false;
                try (ZipFile zip = new ZipFile(raw)) {
                    Enumeration<? extends ZipEntry> en = zip.entries();
                    while (en.hasMoreElements()) {
                        ZipEntry e = en.nextElement();
                        String n = e.getName();
                        String nl = n.toLowerCase(Locale.ROOT);
                        if (nl.equals("3d/3dmodel.model") || nl.endsWith("/3d/3dmodel.model")) is3mf = true;
                        if (e.isDirectory() || nl.startsWith("__macosx/") || baseName(n).startsWith("._")) continue;
                        if (isModelName(n)) models.add(n);
                    }
                }
                if (is3mf) {
                    return Prepared.model(lower.endsWith(".3mf") ? raw : renameExt(raw, "3mf"));
                }
                if (models.isEmpty()) {
                    raw.delete();
                    return Prepared.error("That zip file has no STL, 3MF or OBJ models in it.");
                }
                if (models.size() == 1) {
                    File out = extractEntry(raw, models.get(0));
                    raw.delete();
                    return Prepared.model(out);
                }
                Collections.sort(models, String.CASE_INSENSITIVE_ORDER);
                Prepared p = new Prepared();
                p.archive = raw;
                p.entries = models;
                return p;
            }

            if (isModelName(lower) && !lower.endsWith(".3mf")) {
                if (looksLikeHtml(head)) {
                    raw.delete();
                    return Prepared.error(htmlError());
                }
                return Prepared.model(raw);
            }
            if (looksLikeHtml(head)) {
                raw.delete();
                return Prepared.error(htmlError());
            }
            if (looksLikeAsciiStl(head) || looksLikeBinaryStl(raw, head)) {
                return Prepared.model(renameExt(raw, "stl"));
            }
            if (lower.endsWith(".3mf")) {
                raw.delete();
                return Prepared.error("That .3mf file is damaged or incomplete.");
            }
            raw.delete();
            return Prepared.error("\"" + raw.getName() + "\" isn't a model file the slicer can open (STL, 3MF, OBJ or AMF).");
        } catch (IOException e) {
            return Prepared.error("Couldn't read the file: " + e.getMessage());
        }
    }

    public static File extractEntry(File zipFile, String entryName) throws IOException {
        try (ZipFile zip = new ZipFile(zipFile)) {
            ZipEntry e = zip.getEntry(entryName);
            if (e == null) throw new IOException("Missing " + entryName);
            // Only keep the last path segment so a crafted zip can't write outside our folder.
            File dest = uniqueFile(zipFile.getParentFile(), sanitize(baseName(entryName)));
            try (InputStream in = zip.getInputStream(e); OutputStream out = new FileOutputStream(dest)) {
                copy(in, out, e.getSize(), null);
            }
            return dest;
        }
    }

    // ---------------------------------------------------------------- helpers

    private static String htmlError() {
        return "The site sent a web page instead of a model file. You may need to log in to the site first, then tap Download again.";
    }

    private static void copy(InputStream in, OutputStream out, long total, Progress progress) throws IOException {
        byte[] buf = new byte[64 * 1024];
        long done = 0;
        long lastReport = 0;
        int n;
        while ((n = in.read(buf)) != -1) {
            if (progress != null && progress.isCancelled()) throw new CancelledException();
            out.write(buf, 0, n);
            done += n;
            if (progress != null && done - lastReport > 128 * 1024) {
                lastReport = done;
                progress.onProgress(done, total);
            }
        }
        if (progress != null) progress.onProgress(done, total);
    }

    private static byte[] readHead(File f, int max) throws IOException {
        try (FileInputStream in = new FileInputStream(f)) {
            byte[] buf = new byte[max];
            int read = 0, n;
            while (read < max && (n = in.read(buf, read, max - read)) > 0) read += n;
            return Arrays.copyOf(buf, read);
        }
    }

    private static boolean isZip(byte[] h) {
        return h.length >= 4 && h[0] == 'P' && h[1] == 'K' && h[2] == 3 && h[3] == 4;
    }

    private static boolean looksLikeHtml(byte[] h) {
        String s = new String(h, 0, Math.min(h.length, 256)).trim().toLowerCase(Locale.ROOT);
        return s.startsWith("<!doctype html") || s.startsWith("<html") || s.startsWith("<?xml") && s.contains("<html");
    }

    private static boolean looksLikeAsciiStl(byte[] h) {
        String s = new String(h, 0, Math.min(h.length, 256)).trim().toLowerCase(Locale.ROOT);
        return s.startsWith("solid") && s.contains("facet");
    }

    private static boolean looksLikeBinaryStl(File f, byte[] h) {
        if (h.length < 84) return false;
        long count = (h[80] & 0xFFL) | (h[81] & 0xFFL) << 8 | (h[82] & 0xFFL) << 16 | (h[83] & 0xFFL) << 24;
        return count > 0 && f.length() == 84 + count * 50;
    }

    private static File renameExt(File f, String ext) {
        String name = f.getName();
        int dot = name.lastIndexOf('.');
        String base = dot > 0 ? name.substring(0, dot) : name;
        File dest = uniqueFile(f.getParentFile(), base + "." + ext);
        return f.renameTo(dest) ? dest : f;
    }

    static String baseName(String path) {
        int slash = Math.max(path.lastIndexOf('/'), path.lastIndexOf('\\'));
        return slash >= 0 ? path.substring(slash + 1) : path;
    }

    static String parseContentDisposition(String cd) {
        if (cd == null) return null;
        Matcher m = Pattern.compile("filename\\*\\s*=\\s*([^']*)'[^']*'([^;]+)", Pattern.CASE_INSENSITIVE).matcher(cd);
        if (m.find()) {
            try {
                String cs = m.group(1).trim();
                return URLDecoder.decode(m.group(2).trim().replace("\"", ""), cs.isEmpty() ? "UTF-8" : cs);
            } catch (Exception ignored) {}
        }
        m = Pattern.compile("filename\\s*=\\s*\"([^\"]*)\"", Pattern.CASE_INSENSITIVE).matcher(cd);
        if (m.find() && !m.group(1).trim().isEmpty()) return m.group(1).trim();
        m = Pattern.compile("filename\\s*=\\s*([^;]+)", Pattern.CASE_INSENSITIVE).matcher(cd);
        if (m.find() && !m.group(1).trim().isEmpty()) return m.group(1).trim();
        return null;
    }

    static String nameFromUrl(String url) {
        try {
            String seg = Uri.parse(url).getLastPathSegment();
            if (seg == null || seg.trim().isEmpty()) return null;
            return seg;
        } catch (Exception e) {
            return null;
        }
    }

    static String sanitize(String name) {
        String s = name.replaceAll("[\\\\/:*?\"<>|\\p{Cntrl}]", "_").trim();
        while (s.startsWith(".")) s = s.substring(1);
        if (s.length() > 120) {
            String ext = extension(s);
            s = s.substring(0, 110) + (ext.isEmpty() ? "" : "." + ext);
        }
        return s.isEmpty() ? "model" : s;
    }

    static File uniqueFile(File dir, String name) {
        File f = new File(dir, name);
        if (!f.exists()) return f;
        int dot = name.lastIndexOf('.');
        String base = dot > 0 ? name.substring(0, dot) : name;
        String ext = dot > 0 ? name.substring(dot) : "";
        for (int i = 2; ; i++) {
            f = new File(dir, base + " (" + i + ")" + ext);
            if (!f.exists()) return f;
        }
    }

    private ModelImporter() {}
}
