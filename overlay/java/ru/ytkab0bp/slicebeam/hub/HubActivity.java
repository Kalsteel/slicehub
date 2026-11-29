package ru.ytkab0bp.slicebeam.hub;

import android.annotation.SuppressLint;
import android.app.Activity;
import android.app.AlertDialog;
import android.content.Intent;
import android.net.Uri;
import android.os.Build;
import android.os.Bundle;
import android.text.InputType;
import android.text.format.DateUtils;
import android.view.View;
import android.webkit.CookieManager;
import android.webkit.JavascriptInterface;
import android.webkit.WebSettings;
import android.webkit.WebStorage;
import android.webkit.WebView;
import android.webkit.WebViewClient;
import android.widget.EditText;
import android.widget.FrameLayout;
import android.widget.LinearLayout;
import android.widget.Toast;

import org.json.JSONArray;
import org.json.JSONObject;

import java.io.File;
import java.util.List;
import java.util.Locale;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/**
 * SliceHub home. The screen itself is a local page (assets/hub/home.html) so it can look sharp on
 * every phone; this activity feeds it data and does the work behind its buttons.
 */
public class HubActivity extends Activity {
    private static final int REQUEST_PICK_FILE = 4101;
    private static final Pattern URL_PATTERN = Pattern.compile("https?://\\S+");
    /** Cookie names that usually mean "signed in" on these sites. */
    private static final Pattern AUTH_COOKIE = Pattern.compile(
            "(?i)^(token|access[_-]?token|refresh[_-]?token|jwt|auth|auth[_-]?token|id[_-]?token|user[_-]?token"
                    + "|.*session[_-]?token.*|remember[_-]?(me|token|user).*|.*logged[_-]?in.*|user_session|_session_id"
                    + "|sb-.*-auth-token.*|mmf_.*auth.*|cults_.*session.*)$");

    private WebView web;
    private FrameLayout root;
    private boolean pageReady;

    @SuppressLint({"SetJavaScriptEnabled", "AddJavascriptInterface"})
    @Override
    protected void onCreate(Bundle savedInstanceState) {
        super.onCreate(savedInstanceState);
        HubUi.styleWindow(this);

        root = new FrameLayout(this);
        root.setBackgroundColor(HubUi.BG);
        HubUi.applyInsets(root);

        web = new WebView(this);
        web.setBackgroundColor(HubUi.BG);
        web.setOverScrollMode(View.OVER_SCROLL_NEVER);
        web.setVerticalScrollBarEnabled(false);
        WebSettings s = web.getSettings();
        s.setJavaScriptEnabled(true);
        s.setDomStorageEnabled(true);
        s.setTextZoom(100);
        web.addJavascriptInterface(new Bridge(), "App");
        web.setWebViewClient(new WebViewClient() {
            @Override
            public void onPageFinished(WebView view, String url) {
                pageReady = true;
            }

            @Override
            public boolean shouldOverrideUrlLoading(WebView view, String url) {
                return true;
            }
        });
        root.addView(web, new FrameLayout.LayoutParams(FrameLayout.LayoutParams.MATCH_PARENT, FrameLayout.LayoutParams.MATCH_PARENT));
        setContentView(root);
        web.loadUrl("file:///android_asset/hub/home.html");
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

    /** Re-reads models and sign-in state into the page. */
    void refreshModels() {
        if (web != null && pageReady) web.evaluateJavascript("window.refresh&&window.refresh()", null);
    }

    @Override
    public void onBackPressed() {
        if (web == null) {
            super.onBackPressed();
            return;
        }
        web.evaluateJavascript("(function(){var h=document.getElementById('tab-home');if(h&&h.hidden){showTab('home');return 1;}return 0;})()",
                r -> { if (!"1".equals(r)) super.onBackPressed(); });
    }

    @Override
    protected void onDestroy() {
        if (web != null) {
            web.destroy();
            web = null;
        }
        super.onDestroy();
    }

    // ---------------------------------------------------------------- data for the page

    private String state() {
        JSONObject o = new JSONObject();
        try {
            JSONArray sites = new JSONArray();
            JSONArray accounts = new JSONArray();
            for (HubSites.Site s : HubSites.SITES) {
                JSONObject j = new JSONObject()
                        .put("key", s.key).put("name", s.name).put("note", s.note)
                        .put("color", hex(s.color)).put("color2", hex(s.color2));
                sites.put(j);
                if (s.signIn != null) {
                    Boolean known = AccountCheck.known(this, s);
                    boolean signedIn = known != null ? known : looksSignedIn(s);
                    accounts.put(new JSONObject(j.toString())
                            .put("signedIn", signedIn)
                            .put("checking", AccountCheck.isChecking(s)));
                }
            }
            JSONArray models = new JSONArray();
            for (File f : ModelImporter.listModels(this)) {
                models.put(new JSONObject()
                        .put("name", f.getName())
                        .put("ext", ModelImporter.extension(f.getName()))
                        .put("size", HubUi.formatSize(f.length()))
                        .put("when", DateUtils.getRelativeTimeSpanString(f.lastModified(), System.currentTimeMillis(),
                                DateUtils.MINUTE_IN_MILLIS).toString()));
            }
            o.put("sites", sites).put("accounts", accounts).put("models", models);
        } catch (Exception ignored) {}
        return o.toString();
    }

    private static String hex(int c) {
        return String.format(Locale.ROOT, "#%06X", c & 0xFFFFFF);
    }

    static boolean looksSignedIn(HubSites.Site s) {
        String cookies = CookieManager.getInstance().getCookie("https://" + s.domain);
        String www = CookieManager.getInstance().getCookie("https://www." + s.domain);
        String all = (cookies == null ? "" : cookies) + ";" + (www == null ? "" : www);
        for (String part : all.split(";")) {
            int eq = part.indexOf('=');
            if (eq <= 0) continue;
            String name = part.substring(0, eq).trim();
            String value = part.substring(eq + 1).trim();
            if (value.length() > 8 && AUTH_COOKIE.matcher(name).matches()) return true;
        }
        return false;
    }

    private File modelNamed(String name) {
        if (name == null || name.contains("/") || name.contains("\\")) return null;
        File f = new File(ModelImporter.modelsDir(this), name);
        return f.isFile() ? f : null;
    }

    // ---------------------------------------------------------------- what the page's buttons do

    private final class Bridge {
        @JavascriptInterface
        public String getState() {
            return state();
        }

        @JavascriptInterface
        public void searchAll(String q) {
            HubUi.MAIN.post(() -> UnifiedSearchActivity.open(HubActivity.this, q));
        }

        @JavascriptInterface
        public void openSite(String key, String q) {
            HubSites.Site s = HubSites.byKey(key);
            if (s != null) HubUi.MAIN.post(() -> HubBrowserActivity.open(HubActivity.this, s.urlFor(q), s.name));
        }

        @JavascriptInterface
        public void openSlicer() {
            HubUi.MAIN.post(() -> HubUi.openSlicer(HubActivity.this));
        }

        @JavascriptInterface
        public void pickFile() {
            HubUi.MAIN.post(() -> {
                Intent i = new Intent(Intent.ACTION_OPEN_DOCUMENT);
                i.addCategory(Intent.CATEGORY_OPENABLE);
                i.setType("*/*");
                startActivityForResult(i, REQUEST_PICK_FILE);
            });
        }

        @JavascriptInterface
        public void pasteLink() {
            HubUi.MAIN.post(HubActivity.this::askForLink);
        }

        @JavascriptInterface
        public void openModel(String name) {
            HubUi.MAIN.post(() -> {
                File f = modelNamed(name);
                if (f != null) HubUi.openInSlicer(HubActivity.this, f);
                else refreshModels();
            });
        }

        @JavascriptInterface
        public void modelMenu(String name) {
            HubUi.MAIN.post(() -> {
                File f = modelNamed(name);
                if (f != null) HubActivity.this.modelMenu(f);
            });
        }

        @JavascriptInterface
        public void signIn(String key) {
            HubSites.Site s = HubSites.byKey(key);
            if (s == null || s.signIn == null) return;
            HubUi.MAIN.post(() -> HubBrowserActivity.openForSignIn(HubActivity.this, s.signIn, s.name, s.key));
        }

        /** Looks at each site to see if you're signed in (runs when the Accounts tab opens). */
        @JavascriptInterface
        public void checkAccounts() {
            HubUi.MAIN.post(() -> {
                if (root == null || isFinishing()) return;
                AccountCheck.checkAll(HubActivity.this, root, HubActivity.this::refreshModels);
                refreshModels();
            });
        }

        @JavascriptInterface
        public void clearSignIns() {
            HubUi.MAIN.post(HubActivity.this::confirmClearSignIns);
        }
    }

    private void modelMenu(File f) {
        HubUi.styled(new AlertDialog.Builder(this, android.R.style.Theme_DeviceDefault_Dialog_Alert)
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
                .show());
    }

    private void confirmClearSignIns() {
        HubUi.styled(new AlertDialog.Builder(this, android.R.style.Theme_DeviceDefault_Dialog_Alert)
                .setTitle("Sign out of every site?")
                .setMessage("SliceHub will forget your sign-ins for MakerWorld, Printables, Thingiverse and the other sites. Your downloaded models stay.")
                .setPositiveButton("Sign out", (d, w) -> {
                    CookieManager cm = CookieManager.getInstance();
                    cm.removeAllCookies(ok -> {
                        cm.flush();
                        WebStorage.getInstance().deleteAllData();
                        AccountCheck.forgetAll(this);
                        refreshModels();
                        Toast.makeText(this, "Signed out of every site", Toast.LENGTH_SHORT).show();
                    });
                })
                .setNegativeButton(android.R.string.cancel, null)
                .show());
    }

    private void askForLink() {
        EditText input = new EditText(this);
        input.setHint("https://…");
        input.setSingleLine(true);
        input.setInputType(InputType.TYPE_CLASS_TEXT | InputType.TYPE_TEXT_VARIATION_URI);
        int p = HubUi.dp(this, 20);
        LinearLayout wrap = new LinearLayout(this);
        wrap.setPadding(p, HubUi.dp(this, 8), p, 0);
        wrap.addView(input, new LinearLayout.LayoutParams(LinearLayout.LayoutParams.MATCH_PARENT, LinearLayout.LayoutParams.WRAP_CONTENT));
        HubUi.styled(new AlertDialog.Builder(this, android.R.style.Theme_DeviceDefault_Dialog_Alert)
                .setTitle("Open a model page or file link")
                .setView(wrap)
                .setPositiveButton("Open", (d, w) -> openLink(input.getText().toString()))
                .setNegativeButton(android.R.string.cancel, null)
                .show());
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
