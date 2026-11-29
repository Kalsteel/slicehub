package ru.ytkab0bp.slicebeam.hub;

import android.annotation.SuppressLint;
import android.app.Activity;
import android.content.ActivityNotFoundException;
import android.content.Context;
import android.content.Intent;
import android.content.res.ColorStateList;
import android.graphics.Bitmap;
import android.net.Uri;
import android.os.Bundle;
import android.text.TextUtils;
import android.view.Gravity;
import android.view.View;
import android.view.ViewGroup;
import android.webkit.CookieManager;
import android.webkit.JavascriptInterface;
import android.webkit.WebChromeClient;
import android.webkit.WebResourceRequest;
import android.webkit.WebSettings;
import android.webkit.WebView;
import android.webkit.WebViewClient;
import android.widget.FrameLayout;
import android.widget.LinearLayout;
import android.widget.ProgressBar;
import android.widget.TextView;
import android.widget.Toast;

import java.util.Locale;

import static ru.ytkab0bp.slicebeam.hub.HubUi.ACCENT;
import static ru.ytkab0bp.slicebeam.hub.HubUi.BG;
import static ru.ytkab0bp.slicebeam.hub.HubUi.CARD;
import static ru.ytkab0bp.slicebeam.hub.HubUi.TEXT;
import static ru.ytkab0bp.slicebeam.hub.HubUi.TEXT_DIM;

/**
 * A plain in-app browser for model sites. You browse and log in to the real site as usual;
 * when the site starts a download, SliceHub catches the file and opens it in the slicer.
 */
public class HubBrowserActivity extends Activity {
    private static final String EXTRA_URL = "url";
    private static final String EXTRA_TITLE = "title";
    private static final String EXTRA_SIGN_IN = "sign_in";
    private static final String EXTRA_SITE = "site";

    private WebView web;
    private TextView titleView;
    private TextView urlView;
    private ProgressBar loading;
    private String fixedTitle;

    public static void open(Context ctx, String url, String title) {
        ctx.startActivity(new Intent(ctx, HubBrowserActivity.class)
                .putExtra(EXTRA_URL, url)
                .putExtra(EXTRA_TITLE, title));
    }

    /** Opens a site so you can sign in; the sign-in is kept for every later visit and download. */
    public static void openForSignIn(Context ctx, String url, String title, String siteKey) {
        ctx.startActivity(new Intent(ctx, HubBrowserActivity.class)
                .putExtra(EXTRA_URL, url)
                .putExtra(EXTRA_TITLE, title)
                .putExtra(EXTRA_SIGN_IN, true)
                .putExtra(EXTRA_SITE, siteKey));
    }

    private int dp(float v) {
        return HubUi.dp(this, v);
    }

    @SuppressLint({"SetJavaScriptEnabled", "AddJavascriptInterface"})
    @Override
    protected void onCreate(Bundle savedInstanceState) {
        super.onCreate(savedInstanceState);
        HubUi.styleWindow(this);
        fixedTitle = getIntent().getStringExtra(EXTRA_TITLE);

        LinearLayout root = new LinearLayout(this);
        root.setOrientation(LinearLayout.VERTICAL);
        root.setBackgroundColor(BG);
        HubUi.applyInsets(root);

        // Toolbar
        LinearLayout bar = new LinearLayout(this);
        bar.setGravity(Gravity.CENTER_VERTICAL);
        bar.setPadding(dp(4), dp(4), dp(4), dp(4));
        bar.addView(toolButton(HubIcons.CLOSE, v -> finish()));
        LinearLayout titles = new LinearLayout(this);
        titles.setOrientation(LinearLayout.VERTICAL);
        titles.setPadding(dp(6), 0, dp(6), 0);
        titleView = HubUi.text(this, fixedTitle != null ? fixedTitle : "Loading…", 15, TEXT, true);
        titleView.setSingleLine(true);
        titleView.setEllipsize(TextUtils.TruncateAt.END);
        urlView = HubUi.text(this, "", 11, TEXT_DIM, false);
        urlView.setSingleLine(true);
        urlView.setEllipsize(TextUtils.TruncateAt.MIDDLE);
        titles.addView(titleView);
        titles.addView(urlView);
        bar.addView(titles, new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f));
        bar.addView(toolButton(HubIcons.BACK, v -> { if (web.canGoBack()) web.goBack(); }));
        bar.addView(toolButton(HubIcons.FORWARD, v -> { if (web.canGoForward()) web.goForward(); }));
        bar.addView(toolButton(HubIcons.RELOAD, v -> web.reload()));
        root.addView(bar, new LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT));

        loading = new ProgressBar(this, null, android.R.attr.progressBarStyleHorizontal);
        loading.setMax(100);
        loading.setProgressTintList(ColorStateList.valueOf(ACCENT));
        root.addView(loading, new LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, dp(3)));

        FrameLayout frame = new FrameLayout(this);
        web = new WebView(this);
        frame.addView(web, new FrameLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT));
        root.addView(frame, new LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, 0, 1f));

        boolean signIn = getIntent().getBooleanExtra(EXTRA_SIGN_IN, false);
        LinearLayout hintBar = new LinearLayout(this);
        hintBar.setGravity(Gravity.CENTER);
        hintBar.setPadding(dp(12), dp(8), dp(12), dp(10));
        LinearLayout pill = new LinearLayout(this);
        pill.setGravity(Gravity.CENTER_VERTICAL);
        pill.setPadding(dp(12), dp(8), dp(14), dp(8));
        pill.setBackground(HubUi.rounded(CARD, dp(999)));
        android.widget.ImageView hintIcon = new android.widget.ImageView(this);
        hintIcon.setImageDrawable(new HubIcons(signIn ? HubIcons.LOCK : HubIcons.DOWNLOAD, ACCENT));
        pill.addView(hintIcon, new LinearLayout.LayoutParams(dp(18), dp(18)));
        TextView hint = HubUi.text(this, signIn
                ? "Tap Log in or Sign in on the page. SliceHub remembers it."
                : "Tap Download on any model to slice it", 12.5f, TEXT, false);
        hint.setPadding(dp(8), 0, 0, 0);
        pill.addView(hint);
        hintBar.addView(pill);
        root.addView(hintBar, new LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT));

        setContentView(root);
        setupWebView();

        if (savedInstanceState != null) {
            web.restoreState(savedInstanceState);
        } else {
            String url = getIntent().getStringExtra(EXTRA_URL);
            web.loadUrl(url != null ? url : HubSites.EVERYWHERE.home);
        }
    }

    private View toolButton(int icon, View.OnClickListener l) {
        android.widget.ImageView b = new android.widget.ImageView(this);
        b.setImageDrawable(new HubIcons(icon, TEXT));
        b.setPadding(dp(10), dp(10), dp(10), dp(10));
        b.setBackground(HubUi.pressable(BG, dp(21)));
        b.setClickable(true);
        b.setOnClickListener(l);
        b.setLayoutParams(new LinearLayout.LayoutParams(dp(42), dp(42)));
        return b;
    }

    @SuppressLint("SetJavaScriptEnabled")
    private void setupWebView() {
        WebSettings s = web.getSettings();
        s.setJavaScriptEnabled(true);
        s.setDomStorageEnabled(true);
        s.setDatabaseEnabled(true);
        s.setLoadWithOverviewMode(true);
        s.setUseWideViewPort(true);
        s.setBuiltInZoomControls(true);
        s.setDisplayZoomControls(false);
        s.setSupportMultipleWindows(false); // target=_blank and window.open load in this view
        s.setJavaScriptCanOpenWindowsAutomatically(true);
        s.setMixedContentMode(WebSettings.MIXED_CONTENT_COMPATIBILITY_MODE);
        CookieManager.getInstance().setAcceptCookie(true);
        CookieManager.getInstance().setAcceptThirdPartyCookies(web, true);

        web.addJavascriptInterface(new BlobBridge(), "SliceHubBridge");

        web.setWebViewClient(new WebViewClient() {
            @Override
            public boolean shouldOverrideUrlLoading(WebView view, WebResourceRequest request) {
                return handleUrl(request.getUrl().toString());
            }

            @SuppressWarnings("deprecation")
            @Override
            public boolean shouldOverrideUrlLoading(WebView view, String url) {
                return handleUrl(url);
            }

            @Override
            public void onPageStarted(WebView view, String url, Bitmap favicon) {
                urlView.setText(url);
                loading.setVisibility(View.VISIBLE);
            }

            @Override
            public void onPageFinished(WebView view, String url) {
                urlView.setText(url);
                loading.setVisibility(View.INVISIBLE);
                CookieManager.getInstance().flush();
            }
        });

        web.setWebChromeClient(new WebChromeClient() {
            @Override
            public void onProgressChanged(WebView view, int newProgress) {
                loading.setProgress(newProgress);
                loading.setVisibility(newProgress >= 100 ? View.INVISIBLE : View.VISIBLE);
            }

            @Override
            public void onReceivedTitle(WebView view, String title) {
                if (title != null && !title.isEmpty()) titleView.setText(title);
            }
        });

        web.setDownloadListener((url, userAgent, contentDisposition, mimetype, contentLength) ->
                startDownload(url, userAgent, contentDisposition));
    }

    /** Lets app links (intent://, market://, mailto:) open outside, and grabs direct model links. */
    private boolean handleUrl(String url) {
        Uri uri = Uri.parse(url);
        String scheme = uri.getScheme() == null ? "" : uri.getScheme().toLowerCase(Locale.ROOT);
        if (scheme.equals("http") || scheme.equals("https")) {
            String path = uri.getPath() == null ? "" : uri.getPath().toLowerCase(Locale.ROOT);
            if (path.endsWith(".stl") || path.endsWith(".3mf") || path.endsWith(".obj") || path.endsWith(".amf")) {
                startDownload(url, web.getSettings().getUserAgentString(), null);
                return true;
            }
            return false;
        }
        if (scheme.equals("blob") || scheme.equals("data") || scheme.equals("about") || scheme.equals("javascript")) {
            return false;
        }
        try {
            Intent i = scheme.equals("intent") ? Intent.parseUri(url, Intent.URI_INTENT_SCHEME) : new Intent(Intent.ACTION_VIEW, uri);
            i.addCategory(Intent.CATEGORY_BROWSABLE);
            i.setComponent(null);
            i.setSelector(null);
            startActivity(i);
        } catch (ActivityNotFoundException e) {
            if (scheme.equals("intent")) {
                try {
                    String fallback = Intent.parseUri(url, Intent.URI_INTENT_SCHEME).getStringExtra("browser_fallback_url");
                    if (fallback != null) web.loadUrl(fallback);
                } catch (Exception ignored) {}
            }
        } catch (Exception ignored) {}
        return true;
    }

    private void startDownload(String url, String userAgent, String contentDisposition) {
        if (url == null) return;
        String guessedName = ModelImporter.parseContentDisposition(contentDisposition);
        if (url.startsWith("blob:") || url.startsWith("data:")) {
            // The page made the file itself; ask it to hand the bytes over.
            String js = "(function(){var u=" + jsString(url) + ";fetch(u).then(function(r){return r.blob();}).then(function(b){"
                    + "var fr=new FileReader();fr.onloadend=function(){SliceHubBridge.onData(fr.result," + jsString(guessedName == null ? "" : guessedName) + ");};"
                    + "fr.onerror=function(){SliceHubBridge.onError('Could not read the file from the page');};fr.readAsDataURL(b);"
                    + "}).catch(function(e){SliceHubBridge.onError(String(e));});})();";
            Toast.makeText(this, "Getting file…", Toast.LENGTH_SHORT).show();
            web.evaluateJavascript(js, null);
            return;
        }
        String referer = web.getUrl();
        HubUi.runJob(this, "Downloading model", p ->
                ModelImporter.download(this, url, userAgent, referer, contentDisposition, p));
    }

    private static String jsString(String s) {
        StringBuilder sb = new StringBuilder("'");
        for (char c : s.toCharArray()) {
            if (c == '\'' || c == '\\') sb.append('\\').append(c);
            else if (c == '\n') sb.append("\\n");
            else if (c == '\r') sb.append("\\r");
            else if (c < 0x20 || c == 0x2028 || c == 0x2029) sb.append(String.format(Locale.ROOT, "\\u%04x", (int) c));
            else sb.append(c);
        }
        return sb.append('\'').toString();
    }

    private final class BlobBridge {
        @JavascriptInterface
        public void onData(String dataUrl, String name) {
            String fileName = name == null || name.isEmpty() ? guessNameFromPage() : name;
            HubUi.MAIN.post(() -> HubUi.runJob(HubBrowserActivity.this, "Saving model",
                    p -> ModelImporter.saveDataUrl(HubBrowserActivity.this, dataUrl, fileName)));
        }

        @JavascriptInterface
        public void onError(String message) {
            HubUi.MAIN.post(() -> HubUi.error(HubBrowserActivity.this, message));
        }
    }

    private String guessNameFromPage() {
        CharSequence t = titleView.getText();
        String base = t == null ? "model" : t.toString().split("[|–—-]")[0].trim();
        return base.isEmpty() ? "model" : base;
    }

    @Override
    public void onBackPressed() {
        if (web != null && web.canGoBack()) {
            web.goBack();
        } else {
            super.onBackPressed();
        }
    }

    @Override
    protected void onSaveInstanceState(Bundle outState) {
        super.onSaveInstanceState(outState);
        if (web != null) web.saveState(outState);
    }

    @Override
    protected void onPause() {
        // Leaving the sign-in page: note whether the site now shows you as signed in.
        if (getIntent().getBooleanExtra(EXTRA_SIGN_IN, false)) {
            AccountCheck.checkOpenPage(getApplicationContext(), web, HubSites.byKey(getIntent().getStringExtra(EXTRA_SITE)));
        }
        super.onPause();
        if (web != null) web.onPause();
        CookieManager.getInstance().flush();
    }

    @Override
    protected void onResume() {
        super.onResume();
        if (web != null) web.onResume();
    }

    @Override
    protected void onDestroy() {
        if (web != null) {
            web.destroy();
            web = null;
        }
        super.onDestroy();
    }
}
