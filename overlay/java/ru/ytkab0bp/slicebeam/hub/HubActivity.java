package ru.ytkab0bp.slicebeam.hub;

import android.app.Activity;
import android.app.AlertDialog;
import android.content.Intent;
import android.net.Uri;
import android.os.Build;
import android.os.Bundle;
import android.text.InputType;
import android.text.format.DateUtils;
import android.view.Gravity;
import android.view.KeyEvent;
import android.view.View;
import android.view.ViewGroup;
import android.view.inputmethod.EditorInfo;
import android.view.inputmethod.InputMethodManager;
import android.widget.EditText;
import android.widget.LinearLayout;
import android.widget.ScrollView;
import android.widget.TextView;

import java.io.File;
import java.util.List;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

import static ru.ytkab0bp.slicebeam.hub.HubUi.ACCENT;
import static ru.ytkab0bp.slicebeam.hub.HubUi.BG;
import static ru.ytkab0bp.slicebeam.hub.HubUi.CARD;
import static ru.ytkab0bp.slicebeam.hub.HubUi.TEXT;
import static ru.ytkab0bp.slicebeam.hub.HubUi.TEXT_DIM;

/** SliceHub home: search every model site, browse one, or reopen a model you already downloaded. */
public class HubActivity extends Activity {
    private static final int REQUEST_PICK_FILE = 4101;
    private static final Pattern URL_PATTERN = Pattern.compile("https?://\\S+");

    private EditText search;
    private LinearLayout modelsList;
    private TextView modelsEmpty;

    @Override
    protected void onCreate(Bundle savedInstanceState) {
        super.onCreate(savedInstanceState);
        HubUi.styleWindow(this);
        setContentView(buildContent());
        handleIntent(getIntent());
    }

    @Override
    protected void onNewIntent(Intent intent) {
        super.onNewIntent(intent);
        handleIntent(intent);
    }

    @Override
    protected void onResume() {
        super.onResume();
        refreshModels();
    }

    private int dp(float v) {
        return HubUi.dp(this, v);
    }

    private View buildContent() {
        ScrollView scroll = new ScrollView(this);
        scroll.setBackgroundColor(BG);
        scroll.setFillViewport(true);
        HubUi.applyInsets(scroll);

        LinearLayout col = new LinearLayout(this);
        col.setOrientation(LinearLayout.VERTICAL);
        col.setPadding(dp(18), dp(18), dp(18), dp(28));
        scroll.addView(col, new ScrollView.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT));

        // Header
        LinearLayout header = new LinearLayout(this);
        header.setGravity(Gravity.CENTER_VERTICAL);
        TextView title = HubUi.text(this, "SliceHub", 30, TEXT, true);
        header.addView(title, new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f));
        TextView slicerBtn = HubUi.button(this, "Slicer  ›", CARD, ACCENT);
        slicerBtn.setOnClickListener(v -> HubUi.openSlicer(this));
        header.addView(slicerBtn);
        col.addView(header);

        TextView sub = HubUi.text(this, "Find a model on any site, slice it for your printer, export the G-code.", 14, TEXT_DIM, false);
        sub.setPadding(0, dp(4), 0, dp(18));
        col.addView(sub);

        // Search
        search = new EditText(this);
        search.setHint("Search models, e.g. phone stand");
        search.setHintTextColor(TEXT_DIM);
        search.setTextColor(TEXT);
        search.setSingleLine(true);
        search.setInputType(InputType.TYPE_CLASS_TEXT);
        search.setImeOptions(EditorInfo.IME_ACTION_SEARCH);
        search.setBackground(HubUi.rounded(CARD, dp(14)));
        search.setPadding(dp(16), dp(14), dp(16), dp(14));
        search.setOnEditorActionListener((v, actionId, event) -> {
            boolean enter = event != null && event.getKeyCode() == KeyEvent.KEYCODE_ENTER && event.getAction() == KeyEvent.ACTION_DOWN;
            if (actionId == EditorInfo.IME_ACTION_SEARCH || enter) {
                searchAll();
                return true;
            }
            return false;
        });
        col.addView(search, matchWrap());

        TextView searchAll = HubUi.button(this, "Search MakerWorld, Printables & Thingiverse", ACCENT, 0xFF06231D);
        searchAll.setOnClickListener(v -> searchAll());
        LinearLayout.LayoutParams lp = matchWrap();
        lp.topMargin = dp(10);
        col.addView(searchAll, lp);

        // Sites grid
        col.addView(section("Or search one site"));
        List<HubSites.Site> sites = HubSites.SITES;
        for (int i = 0; i < sites.size(); i += 2) {
            LinearLayout row = new LinearLayout(this);
            row.setOrientation(LinearLayout.HORIZONTAL);
            for (int j = 0; j < 2; j++) {
                LinearLayout.LayoutParams cp = new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.MATCH_PARENT, 1f);
                if (j == 0) cp.rightMargin = dp(5); else cp.leftMargin = dp(5);
                if (i + j < sites.size()) {
                    row.addView(siteCard(sites.get(i + j)), cp);
                } else {
                    row.addView(new View(this), cp);
                }
            }
            LinearLayout.LayoutParams rp = matchWrap();
            rp.bottomMargin = dp(10);
            col.addView(row, rp);
        }

        // Quick actions
        col.addView(section("Quick actions"));
        LinearLayout actions = new LinearLayout(this);
        TextView openFile = HubUi.button(this, "Open file from phone", CARD, TEXT);
        openFile.setOnClickListener(v -> pickFile());
        TextView openUrl = HubUi.button(this, "Paste a link", CARD, TEXT);
        openUrl.setOnClickListener(v -> askForLink());
        LinearLayout.LayoutParams a1 = new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f);
        a1.rightMargin = dp(5);
        LinearLayout.LayoutParams a2 = new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f);
        a2.leftMargin = dp(5);
        actions.addView(openFile, a1);
        actions.addView(openUrl, a2);
        col.addView(actions, matchWrap());

        // My models
        col.addView(section("My models"));
        modelsEmpty = HubUi.text(this, "Models you download show up here, so you can slice them again any time.", 14, TEXT_DIM, false);
        col.addView(modelsEmpty);
        modelsList = new LinearLayout(this);
        modelsList.setOrientation(LinearLayout.VERTICAL);
        col.addView(modelsList, matchWrap());

        TextView how = HubUi.text(this,
                "How it works: tap Download on any model and it opens in the slicer. Pick your printer at the top of the slicer, tap Slice, then Export G-code to save or share it.",
                13, TEXT_DIM, false);
        how.setPadding(0, dp(24), 0, 0);
        col.addView(how);

        TextView credits = HubUi.text(this,
                "Slicing engine: OrcaSlicer Mobile by CodeMasterCody3D, based on SliceBeam and OrcaSlicer (AGPL-3.0). Models belong to their creators; check each model's license.",
                11, 0xFF6B747E, false);
        credits.setPadding(0, dp(12), 0, 0);
        col.addView(credits);

        return scroll;
    }

    private LinearLayout.LayoutParams matchWrap() {
        return new LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT);
    }

    private TextView section(String s) {
        TextView tv = HubUi.text(this, s, 17, TEXT, true);
        tv.setPadding(0, dp(24), 0, dp(10));
        return tv;
    }

    private View siteCard(HubSites.Site site) {
        LinearLayout card = new LinearLayout(this);
        card.setOrientation(LinearLayout.VERTICAL);
        card.setPadding(dp(14), dp(12), dp(14), dp(12));
        card.setBackground(HubUi.pressable(CARD, dp(14)));
        card.setClickable(true);

        LinearLayout top = new LinearLayout(this);
        top.setGravity(Gravity.CENTER_VERTICAL);
        View dot = new View(this);
        dot.setBackground(HubUi.rounded(site.color, dp(5)));
        top.addView(dot, new LinearLayout.LayoutParams(dp(10), dp(10)));
        TextView name = HubUi.text(this, site.name, 16, TEXT, true);
        name.setPadding(dp(8), 0, 0, 0);
        name.setSingleLine(true);
        top.addView(name);
        card.addView(top);

        TextView note = HubUi.text(this, site.note, 12, TEXT_DIM, false);
        note.setPadding(0, dp(4), 0, 0);
        card.addView(note);

        card.setOnClickListener(v -> openSite(site));
        return card;
    }

    /** One search across MakerWorld, Printables and Thingiverse, results in one grid. */
    private void searchAll() {
        String q = search.getText().toString().trim();
        if (q.isEmpty()) {
            search.setError("Type what you're looking for");
            search.requestFocus();
            return;
        }
        hideKeyboard();
        UnifiedSearchActivity.open(this, q);
    }

    private void openSite(HubSites.Site site) {
        String q = search.getText().toString();
        hideKeyboard();
        HubBrowserActivity.open(this, site.urlFor(q), site.name);
    }

    private void hideKeyboard() {
        InputMethodManager imm = (InputMethodManager) getSystemService(INPUT_METHOD_SERVICE);
        if (imm != null) imm.hideSoftInputFromWindow(search.getWindowToken(), 0);
    }

    void refreshModels() {
        if (modelsList == null) return;
        modelsList.removeAllViews();
        List<File> models = ModelImporter.listModels(this);
        modelsEmpty.setVisibility(models.isEmpty() ? View.VISIBLE : View.GONE);
        for (File f : models) modelsList.addView(modelRow(f));
    }

    private View modelRow(File f) {
        LinearLayout row = new LinearLayout(this);
        row.setOrientation(LinearLayout.HORIZONTAL);
        row.setGravity(Gravity.CENTER_VERTICAL);
        row.setPadding(dp(14), dp(12), dp(10), dp(12));
        row.setBackground(HubUi.pressable(CARD, dp(12)));
        row.setClickable(true);

        TextView badge = HubUi.text(this, ModelImporter.extension(f.getName()).toUpperCase(), 11, ACCENT, true);
        badge.setGravity(Gravity.CENTER);
        badge.setBackground(HubUi.rounded(0xFF12352E, dp(8)));
        row.addView(badge, new LinearLayout.LayoutParams(dp(44), dp(32)));

        LinearLayout texts = new LinearLayout(this);
        texts.setOrientation(LinearLayout.VERTICAL);
        texts.setPadding(dp(12), 0, dp(8), 0);
        TextView name = HubUi.text(this, f.getName(), 15, TEXT, true);
        name.setSingleLine(true);
        name.setEllipsize(android.text.TextUtils.TruncateAt.MIDDLE);
        texts.addView(name);
        CharSequence when = DateUtils.getRelativeTimeSpanString(f.lastModified(), System.currentTimeMillis(), DateUtils.MINUTE_IN_MILLIS);
        texts.addView(HubUi.text(this, HubUi.formatSize(f.length()) + "  ·  " + when, 12, TEXT_DIM, false));
        row.addView(texts, new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f));

        TextView slice = HubUi.text(this, "Slice", 14, ACCENT, true);
        slice.setPadding(dp(10), dp(6), dp(6), dp(6));
        row.addView(slice);

        row.setOnClickListener(v -> HubUi.openInSlicer(this, f));
        row.setOnLongClickListener(v -> {
            modelMenu(f);
            return true;
        });

        LinearLayout.LayoutParams lp = matchWrap();
        lp.bottomMargin = dp(8);
        row.setLayoutParams(lp);
        return row;
    }

    private void modelMenu(File f) {
        new AlertDialog.Builder(this, android.R.style.Theme_DeviceDefault_Dialog_Alert)
                .setTitle(f.getName())
                .setItems(new String[]{"Slice", "Share file", "Delete"}, (d, which) -> {
                    if (which == 0) {
                        HubUi.openInSlicer(this, f);
                    } else if (which == 1) {
                        Intent send = new Intent(Intent.ACTION_SEND);
                        send.setType("application/octet-stream");
                        send.putExtra(Intent.EXTRA_STREAM, HubUi.uriFor(this, f));
                        send.addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION);
                        startActivity(Intent.createChooser(send, f.getName()));
                    } else {
                        f.delete();
                        refreshModels();
                    }
                })
                .show();
    }

    private void pickFile() {
        Intent i = new Intent(Intent.ACTION_OPEN_DOCUMENT);
        i.addCategory(Intent.CATEGORY_OPENABLE);
        i.setType("*/*");
        startActivityForResult(i, REQUEST_PICK_FILE);
    }

    private void askForLink() {
        EditText input = new EditText(this);
        input.setHint("https://…");
        input.setSingleLine(true);
        input.setInputType(InputType.TYPE_CLASS_TEXT | InputType.TYPE_TEXT_VARIATION_URI);
        int p = dp(20);
        LinearLayout wrap = new LinearLayout(this);
        wrap.setPadding(p, dp(8), p, 0);
        wrap.addView(input, matchWrap());
        new AlertDialog.Builder(this, android.R.style.Theme_DeviceDefault_Dialog_Alert)
                .setTitle("Open a model page or file link")
                .setView(wrap)
                .setPositiveButton("Open", (d, w) -> openLink(input.getText().toString()))
                .setNegativeButton(android.R.string.cancel, null)
                .show();
    }

    private void openLink(String text) {
        if (text == null) return;
        Matcher m = URL_PATTERN.matcher(text);
        String url = m.find() ? m.group() : text.trim();
        if (url.isEmpty()) return;
        if (!url.startsWith("http://") && !url.startsWith("https://")) url = "https://" + url;
        HubBrowserActivity.open(this, url, null);
    }

    @Override
    protected void onActivityResult(int requestCode, int resultCode, Intent data) {
        super.onActivityResult(requestCode, resultCode, data);
        if (requestCode == REQUEST_PICK_FILE && resultCode == RESULT_OK && data != null && data.getData() != null) {
            importUri(data.getData());
        }
    }

    private void importUri(Uri uri) {
        HubUi.runJob(this, "Importing model", p -> ModelImporter.importUri(this, uri, p));
    }

    /** Handles links and files shared to SliceHub from other apps (e.g. "Share" in Chrome). */
    @SuppressWarnings("deprecation")
    private void handleIntent(Intent intent) {
        if (intent == null || !Intent.ACTION_SEND.equals(intent.getAction())) return;
        Uri stream = Build.VERSION.SDK_INT >= 33
                ? intent.getParcelableExtra(Intent.EXTRA_STREAM, Uri.class)
                : intent.getParcelableExtra(Intent.EXTRA_STREAM);
        String text = intent.getStringExtra(Intent.EXTRA_TEXT);
        setIntent(new Intent(this, HubActivity.class));
        if (stream != null) {
            importUri(stream);
        } else if (text != null && URL_PATTERN.matcher(text).find()) {
            openLink(text);
        }
    }
}
