package ru.ytkab0bp.slicebeam.hub;

import android.app.Activity;
import android.app.AlertDialog;
import android.content.Context;
import android.content.Intent;
import android.content.res.ColorStateList;
import android.graphics.Color;
import android.graphics.Typeface;
import android.graphics.drawable.ColorDrawable;
import android.graphics.drawable.Drawable;
import android.graphics.drawable.GradientDrawable;
import android.graphics.drawable.RippleDrawable;
import android.net.Uri;
import android.os.Build;
import android.os.Handler;
import android.os.Looper;
import android.util.TypedValue;
import android.view.Gravity;
import android.view.View;
import android.view.ViewGroup;
import android.view.Window;
import android.widget.LinearLayout;
import android.widget.ProgressBar;
import android.widget.TextView;
import android.widget.Toast;

import androidx.core.content.FileProvider;

import java.io.File;
import java.io.IOException;
import java.util.List;
import java.util.Locale;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;

import ru.ytkab0bp.slicebeam.BuildConfig;
import ru.ytkab0bp.slicebeam.MainActivity;
import ru.ytkab0bp.slicebeam.SetupActivity;
import ru.ytkab0bp.slicebeam.SliceBeam;

/** Colours, small view helpers and the "got a file -> open it in the slicer" flow. */
public final class HubUi {
    public static final int BG = 0xFF07090C;
    public static final int CARD = 0xFF141A21;
    public static final int CARD_PRESSED = 0xFF1E262F;
    public static final int DIALOG = 0xFF151B22;
    public static final int TEXT = 0xFFF3F6F9;
    public static final int TEXT_DIM = 0xFF8B96A3;
    public static final int ACCENT = 0xFF2EE6C3;

    public static final ExecutorService IO = Executors.newSingleThreadExecutor();
    public static final Handler MAIN = new Handler(Looper.getMainLooper());

    public static int dp(Context ctx, float v) {
        return (int) TypedValue.applyDimension(TypedValue.COMPLEX_UNIT_DIP, v, ctx.getResources().getDisplayMetrics());
    }

    public static Drawable rounded(int color, float radiusPx) {
        GradientDrawable d = new GradientDrawable();
        d.setColor(color);
        d.setCornerRadius(radiusPx);
        return d;
    }

    public static Drawable pressable(int color, float radiusPx) {
        return new RippleDrawable(ColorStateList.valueOf(0x33FFFFFF), rounded(color, radiusPx), rounded(Color.WHITE, radiusPx));
    }

    public static TextView text(Context ctx, String s, float sp, int color, boolean bold) {
        TextView tv = new TextView(ctx);
        tv.setText(s);
        tv.setTextSize(TypedValue.COMPLEX_UNIT_SP, sp);
        tv.setTextColor(color);
        if (bold) tv.setTypeface(Typeface.create("sans-serif-medium", Typeface.NORMAL));
        return tv;
    }

    public static TextView button(Context ctx, String label, int bg, int fg) {
        TextView b = text(ctx, label, 15, fg, true);
        b.setGravity(Gravity.CENTER);
        b.setPadding(dp(ctx, 16), dp(ctx, 12), dp(ctx, 16), dp(ctx, 12));
        b.setBackground(pressable(bg, dp(ctx, 12)));
        b.setClickable(true);
        b.setFocusable(true);
        return b;
    }

    /** Rounded dark card look for system dialogs, matching the rest of SliceHub. */
    public static AlertDialog styled(AlertDialog d) {
        try {
            Window w = d.getWindow();
            if (w != null) w.setBackgroundDrawable(rounded(DIALOG, dp(d.getContext(), 24)));
            android.widget.Button pos = d.getButton(AlertDialog.BUTTON_POSITIVE);
            if (pos != null) pos.setTextColor(ACCENT);
            android.widget.Button neg = d.getButton(AlertDialog.BUTTON_NEGATIVE);
            if (neg != null) neg.setTextColor(TEXT_DIM);
            android.widget.Button neu = d.getButton(AlertDialog.BUTTON_NEUTRAL);
            if (neu != null) neu.setTextColor(TEXT_DIM);
        } catch (Exception ignored) {}
        return d;
    }

    public static void styleWindow(Activity a) {
        Window w = a.getWindow();
        w.setBackgroundDrawable(new ColorDrawable(BG));
        w.setStatusBarColor(BG);
        w.setNavigationBarColor(BG);
        if (Build.VERSION.SDK_INT >= 23) {
            View decor = w.getDecorView();
            decor.setSystemUiVisibility(decor.getSystemUiVisibility() & ~View.SYSTEM_UI_FLAG_LIGHT_STATUS_BAR);
        }
    }

    /** Android 15 draws apps edge to edge, so pad the root by the system bars (and keyboard). */
    @SuppressWarnings("deprecation")
    public static void applyInsets(View root) {
        root.setOnApplyWindowInsetsListener((v, insets) -> {
            int bottom = insets.getSystemWindowInsetBottom();
            v.setPadding(insets.getSystemWindowInsetLeft(), insets.getSystemWindowInsetTop(),
                    insets.getSystemWindowInsetRight(), bottom);
            return insets.consumeSystemWindowInsets();
        });
        root.requestApplyInsets();
    }

    public static String formatSize(long bytes) {
        if (bytes < 1024) return bytes + " B";
        if (bytes < 1024 * 1024) return String.format(Locale.US, "%.0f KB", bytes / 1024f);
        return String.format(Locale.US, "%.1f MB", bytes / (1024f * 1024f));
    }

    // ---------------------------------------------------------------- progress dialog

    public static final class ProgressDialogHandle implements ModelImporter.Progress {
        final AlertDialog dialog;
        final ProgressBar bar;
        final TextView label;
        volatile boolean cancelled;

        ProgressDialogHandle(Activity a, String title) {
            LinearLayout ll = new LinearLayout(a);
            ll.setOrientation(LinearLayout.VERTICAL);
            int p = dp(a, 22);
            ll.setPadding(p, p, p, dp(a, 8));
            label = text(a, "Starting…", 14, TEXT_DIM, false);
            ll.addView(label);
            bar = new ProgressBar(a, null, android.R.attr.progressBarStyleHorizontal);
            bar.setIndeterminate(true);
            bar.setProgressTintList(ColorStateList.valueOf(ACCENT));
            bar.setIndeterminateTintList(ColorStateList.valueOf(ACCENT));
            ll.addView(bar, new LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT));
            dialog = new AlertDialog.Builder(a, android.R.style.Theme_DeviceDefault_Dialog_Alert)
                    .setTitle(title)
                    .setView(ll)
                    .setNegativeButton(android.R.string.cancel, (d, w) -> cancelled = true)
                    .setCancelable(false)
                    .create();
            dialog.show();
            styled(dialog);
        }

        @Override
        public void onProgress(long done, long total) {
            MAIN.post(() -> {
                if (total > 0) {
                    bar.setIndeterminate(false);
                    bar.setMax(1000);
                    bar.setProgress((int) (done * 1000 / total));
                    label.setText(formatSize(done) + " of " + formatSize(total));
                } else {
                    label.setText(formatSize(done) + " downloaded");
                }
            });
        }

        @Override
        public boolean isCancelled() {
            return cancelled;
        }

        public void dismiss() {
            MAIN.post(() -> {
                try { dialog.dismiss(); } catch (Exception ignored) {}
            });
        }
    }

    public static ProgressDialogHandle progress(Activity a, String title) {
        return new ProgressDialogHandle(a, title);
    }

    public interface FileJob {
        File run(ModelImporter.Progress progress) throws IOException;
    }

    /** Runs a download/import in the background, then sorts out the result and opens it. */
    public static void runJob(Activity a, String title, FileJob job) {
        ProgressDialogHandle pd = progress(a, title);
        IO.execute(() -> {
            try {
                File raw = job.run(pd);
                ModelImporter.Prepared prepared = ModelImporter.prepare(raw);
                pd.dismiss();
                MAIN.post(() -> handlePrepared(a, prepared));
            } catch (ModelImporter.CancelledException e) {
                pd.dismiss();
            } catch (Exception e) {
                pd.dismiss();
                MAIN.post(() -> error(a, e.getMessage() != null ? e.getMessage() : e.toString()));
            }
        });
    }

    public static void handlePrepared(Activity a, ModelImporter.Prepared p) {
        if (a.isFinishing()) return;
        if (p.error != null) {
            error(a, p.error);
            return;
        }
        if (p.model != null) {
            openInSlicer(a, p.model);
            return;
        }
        List<String> entries = p.entries;
        String[] labels = new String[entries.size()];
        for (int i = 0; i < labels.length; i++) labels[i] = ModelImporter.baseName(entries.get(i));
        styled(new AlertDialog.Builder(a, android.R.style.Theme_DeviceDefault_Dialog_Alert)
                .setTitle("This download has " + labels.length + " models. Pick one to slice:")
                .setItems(labels, (d, which) -> extractAndOpen(a, p.archive, entries, which))
                .setNegativeButton("Save all", (d, w) -> saveAll(a, p.archive, entries))
                .setNeutralButton(android.R.string.cancel, (d, w) -> p.archive.delete())
                .setOnCancelListener(d -> p.archive.delete())
                .show());
    }

    private static void extractAndOpen(Activity a, File archive, List<String> entries, int which) {
        IO.execute(() -> {
            try {
                File f = ModelImporter.extractEntry(archive, entries.get(which));
                archive.delete();
                MAIN.post(() -> openInSlicer(a, f));
            } catch (IOException e) {
                MAIN.post(() -> error(a, e.getMessage()));
            }
        });
    }

    private static void saveAll(Activity a, File archive, List<String> entries) {
        IO.execute(() -> {
            int ok = 0;
            for (String e : entries) {
                try {
                    ModelImporter.extractEntry(archive, e);
                    ok++;
                } catch (IOException ignored) {}
            }
            archive.delete();
            int saved = ok;
            MAIN.post(() -> {
                Toast.makeText(a, "Saved " + saved + " models to My models", Toast.LENGTH_LONG).show();
                if (a instanceof HubActivity) ((HubActivity) a).refreshModels();
                else a.startActivity(new Intent(a, HubActivity.class).addFlags(Intent.FLAG_ACTIVITY_CLEAR_TOP | Intent.FLAG_ACTIVITY_SINGLE_TOP));
            });
        });
    }

    public static void error(Activity a, String message) {
        if (a.isFinishing()) return;
        styled(new AlertDialog.Builder(a, android.R.style.Theme_DeviceDefault_Dialog_Alert)
                .setTitle("Couldn't open that")
                .setMessage(message)
                .setPositiveButton(android.R.string.ok, null)
                .show());
    }

    public static Uri uriFor(Context ctx, File f) {
        return FileProvider.getUriForFile(ctx, BuildConfig.APPLICATION_ID + ".provider", f);
    }

    /** Hands the file to OrcaSlicer's main screen, which loads it onto the plate of the selected printer. */
    public static void openInSlicer(Activity a, File f) {
        if (SliceBeam.CONFIG == null) {
            styled(new AlertDialog.Builder(a, android.R.style.Theme_DeviceDefault_Dialog_Alert)
                    .setTitle("Pick your printer first")
                    .setMessage("\"" + f.getName() + "\" is saved in My models. Set up your printer once, then tap the model to slice it.")
                    .setPositiveButton("Set up printer", (d, w) -> a.startActivity(new Intent(a, SetupActivity.class)))
                    .setNegativeButton("Later", null)
                    .show());
            return;
        }
        Intent i = new Intent(a, MainActivity.class);
        i.setAction(Intent.ACTION_VIEW);
        i.setDataAndType(uriFor(a, f), "application/octet-stream");
        i.addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION);
        a.startActivity(i);
    }

    public static void openSlicer(Activity a) {
        // SetupActivity forwards straight to the slicer once a printer is configured.
        a.startActivity(new Intent(a, SetupActivity.class));
    }

    private HubUi() {}
}
