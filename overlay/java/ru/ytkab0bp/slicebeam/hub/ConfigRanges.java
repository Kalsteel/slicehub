package ru.ytkab0bp.slicebeam.hub;

import java.io.BufferedReader;
import java.io.InputStreamReader;
import java.nio.charset.StandardCharsets;
import java.util.HashMap;
import java.util.Map;

import ru.ytkab0bp.slicebeam.SliceBeam;

/**
 * Keeps imported settings inside the limits the OrcaSlicer engine accepts.
 *
 * Projects saved by Bambu Studio (most MakerWorld 3MFs) carry values Orca rejects, e.g.
 * raft_first_layer_expansion = -1 ("auto" in Bambu, min 0 in Orca), which makes every slice
 * fail with "-1 not in range [0, ...]". The limits table is generated at build time from the
 * engine's own PrintConfig.cpp (assets/slicehub_ranges.txt: "key min max", "-" = no limit).
 */
public final class ConfigRanges {
    private static Map<String, double[]> ranges;

    private ConfigRanges() {}

    private static synchronized Map<String, double[]> table() {
        if (ranges != null) return ranges;
        Map<String, double[]> m = new HashMap<>();
        try (BufferedReader r = new BufferedReader(new InputStreamReader(
                SliceBeam.INSTANCE.getAssets().open("slicehub_ranges.txt"), StandardCharsets.UTF_8))) {
            String line;
            while ((line = r.readLine()) != null) {
                String[] p = line.trim().split("\\s+");
                if (p.length != 3) continue;
                double min = p[1].equals("-") ? Double.NEGATIVE_INFINITY : Double.parseDouble(p[1]);
                double max = p[2].equals("-") ? Double.POSITIVE_INFINITY : Double.parseDouble(p[2]);
                m.put(p[0], new double[]{min, max});
            }
        } catch (Throwable ignored) {
            // Missing table: behave exactly like before.
        }
        ranges = m;
        return m;
    }

    /**
     * Returns the value to write for the slicer, or null to leave the key out so the engine
     * uses its own default. Single values out of range are dropped; lists are clamped per item.
     */
    public static String sanitize(String key, String value) {
        if (value == null) return null;
        double[] lim;
        try {
            lim = table().get(key);
        } catch (Throwable t) {
            return value;
        }
        if (lim == null) return value;
        String[] parts = value.split(",", -1);
        boolean changed = false;
        for (int i = 0; i < parts.length; i++) {
            String s = parts[i].trim();
            boolean pct = s.endsWith("%");
            String num = pct ? s.substring(0, s.length() - 1).trim() : s;
            double v;
            try {
                v = Double.parseDouble(num);
            } catch (NumberFormatException e) {
                continue; // nil, expressions, etc.
            }
            if (Double.isNaN(v) || (v >= lim[0] && v <= lim[1])) continue;
            if (parts.length == 1) return null;
            double c = Math.max(lim[0], Math.min(lim[1], v));
            String out = (c == Math.rint(c) && !num.contains(".")) ? String.valueOf((long) c) : String.valueOf(c);
            parts[i] = pct ? out + "%" : out;
            changed = true;
        }
        return changed ? String.join(",", parts) : value;
    }
}
