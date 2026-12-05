package ru.ytkab0bp.slicebeam.hub;

import android.app.Activity;
import android.app.ActivityManager;
import android.app.AlertDialog;
import android.content.Context;
import android.content.Intent;
import android.content.SharedPreferences;
import android.net.Uri;
import android.util.Log;
import android.widget.Toast;

import java.io.File;
import java.io.FileInputStream;
import java.io.FileOutputStream;
import java.io.InputStream;
import java.io.OutputStream;
import java.util.Arrays;
import java.util.Locale;

import ru.ytkab0bp.slicebeam.SliceBeam;
import ru.ytkab0bp.slicebeam.fragment.BedFragment;

/**
 * Stops big prints from crashing SliceHub after slicing.
 *
 * Slicing itself works, but building the 3D toolpath preview for a large G-code file needs far
 * more memory than the slice did, and on phones that can kill the app before you can export.
 * So:
 *  1. Every sliced G-code is saved to SliceHub's own folder before the preview starts.
 *  2. If the G-code is bigger than this phone's preview limit, the 3D preview is skipped (Export,
 *     Share and Send still work). You can still choose "Show preview anyway".
 *  3. If a preview ever crashes the app, SliceHub notices on the next start, offers the saved
 *     G-code, and lowers the limit so it doesn't happen again.
 */
public final class PreviewGuard {
    private static final String TAG = "PreviewGuard";
    private static final String PREFS = "slicehub_preview";
    private static final String KEY_LIMIT = "limit_bytes";
    private static final String KEY_PENDING_SIZE = "pending_size";
    private static final String KEY_PENDING_FILE = "pending_file";
    private static final String KEY_LAST_SAVED = "last_saved";
    public static final int REQUEST_SAVE_GCODE = 4102;
    private static final int KEEP_SAVED = 3;
    private static final long MB = 1024L * 1024L;

    /** Set by "Show preview anyway" for the current G-code only. */
    private static volatile long forcedForSize = -1;
    private static volatile boolean pending;
    private static volatile long pendingSize;
    private static volatile long dialogShownFor = -1;

    private PreviewGuard() {}

    private static SharedPreferences prefs() {
        return SliceBeam.INSTANCE.getSharedPreferences(PREFS, Context.MODE_PRIVATE);
    }

    /** Preview limit in G-code bytes: about 1/80 of the phone's RAM, 40-120 MB, lowered after a crash. */
    public static long limitBytes() {
        long stored = prefs().getLong(KEY_LIMIT, 0);
        if (stored > 0) return stored;
        long total = 0;
        try {
            ActivityManager am = (ActivityManager) SliceBeam.INSTANCE.getSystemService(Context.ACTIVITY_SERVICE);
            ActivityManager.MemoryInfo mi = new ActivityManager.MemoryInfo();
            am.getMemoryInfo(mi);
            total = mi.totalMem;
        } catch (Throwable ignored) {}
        long byRam = total > 0 ? total / 80 : 60 * MB;
        return Math.max(40 * MB, Math.min(120 * MB, byRam));
    }

    private static File currentGCode() {
        try {
            return BedFragment.getTempGCodePath();
        } catch (Throwable t) {
            return null;
        }
    }

    // ------------------------------------------------------------------ called from the slicer

    /** Background thread, right after slicing: keep a copy of the G-code before anything can crash. */
    public static void saveSliced(File gcode, String name) {
        try {
            if (gcode == null || !gcode.isFile()) return;
            File dir = new File(ModelImporter.modelsDir(SliceBeam.INSTANCE), "sliced");
            if (!dir.exists()) dir.mkdirs();
            String safe = (name == null || name.trim().isEmpty()) ? "print.gcode" : name.replaceAll("[\\\\/:*?\"<>|]", "_");
            if (!safe.toLowerCase(Locale.ROOT).endsWith(".gcode") && !safe.toLowerCase(Locale.ROOT).endsWith(".bgcode")) safe += ".gcode";
            File out = new File(dir, safe);
            copy(new FileInputStream(gcode), new FileOutputStream(out));
            out.setLastModified(System.currentTimeMillis());
            prefs().edit().putString(KEY_LAST_SAVED, out.getAbsolutePath()).commit();

            File[] all = dir.listFiles((java.io.FileFilter) File::isFile);
            if (all != null && all.length > KEEP_SAVED) {
                Arrays.sort(all, (a, b) -> Long.compare(b.lastModified(), a.lastModified()));
                for (int i = KEEP_SAVED; i < all.length; i++) all[i].delete();
            }
        } catch (Throwable t) {
            Log.e(TAG, "Could not save sliced G-code", t);
        }
    }

    /** GL thread, before the toolpath preview is built. False = skip the preview for this G-code. */
    public static boolean allowPreview(Context ui) {
        File g = currentGCode();
        long size = g != null && g.isFile() ? g.length() : 0;
        if (size <= 0 || size <= limitBytes() || forcedForSize == size) {
            pending = true;
            pendingSize = size;
            prefs().edit().putLong(KEY_PENDING_SIZE, size)
                    .putString(KEY_PENDING_FILE, prefs().getString(KEY_LAST_SAVED, "")).commit();
            return true;
        }
        long stamp = g.lastModified() * 31 + size;
        if (dialogShownFor != stamp && ui instanceof Activity) {
            dialogShownFor = stamp;
            HubUi.MAIN.post(() -> showSkipped((Activity) ui, size));
        }
        return false;
    }

    /** GL thread, after a preview frame was drawn: the preview fits in memory. */
    public static void rendered() {
        if (!pending) return;
        pending = false;
        SharedPreferences p = prefs();
        SharedPreferences.Editor e = p.edit().remove(KEY_PENDING_SIZE).remove(KEY_PENDING_FILE);
        // A forced preview that worked shows this phone can handle more.
        if (pendingSize > limitBytes()) e.putLong(KEY_LIMIT, pendingSize);
        e.apply();
    }

    private static void showSkipped(Activity a, long size) {
        if (a.isFinishing()) return;
        HubUi.styled(new AlertDialog.Builder(a, android.R.style.Theme_DeviceDefault_Dialog_Alert)
                .setTitle("Big print: use the G-code viewer")
                .setMessage(String.format(Locale.ROOT,
                        "This G-code is %d MB. The slicer's built-in 3D preview could use up the phone's memory and close SliceHub, so it's skipped.\n\n"
                                + "SliceHub's G-code viewer handles any size: layers, supports, travel, and the print time for your printer. "
                                + "Export to file, Share and Send to printer below work as normal.", size / MB))
                .setPositiveButton("Open G-code viewer", (d, w) -> {
                    File g = currentGCode();
                    if (g != null && g.isFile()) GcodePreviewActivity.open(a, g, tempName());
                })
                .setNegativeButton("Close", null)
                .setNeutralButton("Try built-in preview", (d, w) -> {
                    forcedForSize = size;
                    try {
                        requestRenderIn(a.getWindow().getDecorView());
                    } catch (Throwable ignored) {}
                })
                .show());
    }

    private static String tempName() {
        try {
            return BedFragment.getTempFileName();
        } catch (Throwable t) {
            return null;
        }
    }

    /** Finds the slicer's GL view and asks it to draw again (which builds the preview). */
    private static boolean requestRenderIn(android.view.View v) {
        if (v instanceof android.opengl.GLSurfaceView) {
            ((android.opengl.GLSurfaceView) v).requestRender();
            return true;
        }
        if (v instanceof android.view.ViewGroup) {
            android.view.ViewGroup g = (android.view.ViewGroup) v;
            for (int i = 0; i < g.getChildCount(); i++) if (requestRenderIn(g.getChildAt(i))) return true;
        }
        return false;
    }

    // ------------------------------------------------------------------ after a crash

    /** Call when SliceHub starts. If the last preview crashed the app, offer the saved G-code. */
    public static void checkAfterCrash(Activity a) {
        SharedPreferences p = prefs();
        long size = p.getLong(KEY_PENDING_SIZE, -1);
        if (size < 0) return;
        String path = p.getString(KEY_PENDING_FILE, "");
        SharedPreferences.Editor e = p.edit().remove(KEY_PENDING_SIZE).remove(KEY_PENDING_FILE);
        if (size > 4 * MB) e.putLong(KEY_LIMIT, Math.max(4 * MB, size * 7 / 10));
        e.commit();

        File saved = path.isEmpty() ? null : new File(path);
        boolean have = saved != null && saved.isFile();
        AlertDialog.Builder b = new AlertDialog.Builder(a, android.R.style.Theme_DeviceDefault_Dialog_Alert)
                .setTitle("Your G-code is safe")
                .setMessage((have ? "SliceHub closed while drawing the 3D preview of \"" + saved.getName() + "\" (it was too big for the phone's memory). "
                        + "The slice finished and the G-code was saved.\n\n"
                        : "SliceHub closed while drawing the 3D preview (it was too big for the phone's memory).\n\n")
                        + "From now on, prints this big skip the built-in preview automatically. Use the G-code viewer instead: it handles any size.")
                .setPositiveButton(have ? "Open in G-code viewer" : "OK", (d, w) -> {
                    if (have) GcodePreviewActivity.open(a, saved, saved.getName());
                });
        if (have) {
            b.setNegativeButton("Save to Files", (d, w) -> {
                Intent i = new Intent(Intent.ACTION_CREATE_DOCUMENT);
                i.addCategory(Intent.CATEGORY_OPENABLE);
                i.setType("application/octet-stream");
                i.putExtra(Intent.EXTRA_TITLE, saved.getName());
                p.edit().putString(KEY_LAST_SAVED, saved.getAbsolutePath()).apply();
                a.startActivityForResult(i, REQUEST_SAVE_GCODE);
            });
            b.setNeutralButton("Share", (d, w) -> {
                Intent send = new Intent(Intent.ACTION_SEND);
                send.setType("application/octet-stream");
                send.putExtra(Intent.EXTRA_STREAM, HubUi.uriFor(a, saved));
                send.addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION);
                a.startActivity(Intent.createChooser(send, saved.getName()));
            });
        }
        HubUi.styled(b.show());
    }

    /** HubActivity.onActivityResult: writes the saved G-code where the person chose. */
    public static boolean onActivityResult(Activity a, int requestCode, int resultCode, Intent data) {
        if (requestCode != REQUEST_SAVE_GCODE) return false;
        if (resultCode != Activity.RESULT_OK || data == null || data.getData() == null) return true;
        String path = prefs().getString(KEY_LAST_SAVED, "");
        Uri target = data.getData();
        new Thread(() -> {
            try {
                copy(new FileInputStream(path), a.getContentResolver().openOutputStream(target));
                HubUi.MAIN.post(() -> Toast.makeText(a, "G-code saved", Toast.LENGTH_SHORT).show());
            } catch (Throwable t) {
                HubUi.MAIN.post(() -> Toast.makeText(a, "Couldn't save: " + t.getMessage(), Toast.LENGTH_LONG).show());
            }
        }).start();
        return true;
    }

    private static void copy(InputStream in, OutputStream out) throws java.io.IOException {
        try (InputStream i = in; OutputStream o = out) {
            byte[] buf = new byte[256 * 1024];
            int n;
            while ((n = i.read(buf)) > 0) o.write(buf, 0, n);
        }
    }
}
