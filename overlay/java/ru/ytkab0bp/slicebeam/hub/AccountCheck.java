package ru.ytkab0bp.slicebeam.hub;

import android.annotation.SuppressLint;
import android.content.Context;
import android.content.SharedPreferences;
import android.net.Uri;
import android.view.ViewGroup;
import android.webkit.CookieManager;
import android.webkit.WebSettings;
import android.webkit.WebView;
import android.webkit.WebViewClient;
import android.widget.FrameLayout;

import org.json.JSONObject;

import java.util.ArrayDeque;
import java.util.HashMap;
import java.util.Map;

/**
 * Works out whether you're signed in to each site by looking at the site itself, the same way you
 * would: if its page shows a "Log in" / "Sign in" button you're signed out, otherwise you're in.
 * (Sites store sign-ins in different ways, so checking cookies alone isn't reliable.)
 */
public final class AccountCheck {
    /** Returns {state:"in"|"out"|"unknown"} for the page that's currently loaded. */
    static final String DETECT_JS = "(function(){try{"
            + "var head=(document.title||'')+' '+(document.body?document.body.innerText.slice(0,400):'');"
            + "if(/just a moment|security verification|verify you are human|attention required/i.test(head))return {state:'unknown'};"
            + "if(document.readyState!=='complete'||document.querySelectorAll('a').length<15)return {state:'unknown'};"
            + "var re=/^(log ?in|sign ?in|login|signin)( (log ?in|sign ?in|login|signin))*( \\/ ?(sign ?up|register))?$/;"
            + "var els=document.querySelectorAll('a,button,[role=button]');"
            + "for(var i=0;i<els.length;i++){var e=els[i];"
            + " var l=((e.innerText||'')+' '+(e.getAttribute('aria-label')||'')).trim().toLowerCase().replace(/\\s+/g,' ');"
            + " var h=(e.getAttribute('href')||'').toLowerCase();"
            + " if(re.test(l)||/(^|\\/)(login|signin|sign-in|log-in)([/?#]|$)/.test(h.replace(/^https?:\\/\\/[^/]+/,'')))return {state:'out'};}"
            + "return {state:'in'};}catch(e){return {state:'unknown'};}})()";

    private static final String PREFS = "slicehub_accounts";
    /** Sites being checked right now, with when the check started (stale entries expire). */
    private static final Map<String, Long> checking = new HashMap<>();
    private static final long CHECK_EXPIRES_MS = 60000;

    public interface Done {
        void onDone();
    }

    private static SharedPreferences prefs(Context ctx) {
        return ctx.getApplicationContext().getSharedPreferences(PREFS, Context.MODE_PRIVATE);
    }

    /** Last known answer: TRUE, FALSE, or null if we haven't been able to tell yet. */
    public static Boolean known(Context ctx, HubSites.Site s) {
        SharedPreferences p = prefs(ctx);
        if (!p.contains(s.key)) return null;
        return p.getBoolean(s.key, false);
    }

    public static boolean isChecking(HubSites.Site s) {
        Long started = checking.get(s.key);
        return started != null && System.currentTimeMillis() - started < CHECK_EXPIRES_MS;
    }

    public static void forgetAll(Context ctx) {
        prefs(ctx).edit().clear().apply();
    }

    static void save(Context ctx, HubSites.Site s, boolean signedIn) {
        prefs(ctx).edit().putBoolean(s.key, signedIn).apply();
    }

    /** Reads the answer off a page that is already open (used when you leave the sign-in browser). */
    public static void checkOpenPage(Context ctx, WebView web, HubSites.Site s) {
        if (web == null || s == null) return;
        String url = web.getUrl();
        if (url == null || !UnifiedSearchActivity.isOnHost(url, s.domain)) return;
        web.evaluateJavascript(DETECT_JS, json -> {
            String state = parse(json);
            if (!"unknown".equals(state)) save(ctx, s, "in".equals(state));
        });
    }

    /** Opens each site's home page in a hidden browser, one at a time, and records the answer. */
    @SuppressLint("SetJavaScriptEnabled")
    public static void checkAll(Context ctx, FrameLayout host, Done done) {
        ArrayDeque<HubSites.Site> queue = new ArrayDeque<>();
        for (HubSites.Site s : HubSites.SITES) {
            if (s.signIn != null && !isChecking(s)) {
                queue.add(s);
                checking.put(s.key, System.currentTimeMillis());
            }
        }
        if (queue.isEmpty()) return;
        WebView web = new WebView(ctx);
        WebSettings ws = web.getSettings();
        ws.setJavaScriptEnabled(true);
        ws.setDomStorageEnabled(true);
        CookieManager.getInstance().setAcceptThirdPartyCookies(web, true);
        web.setWebViewClient(new WebViewClient() {
            @Override
            public boolean shouldOverrideUrlLoading(WebView view, String url) {
                String scheme = Uri.parse(url).getScheme();
                return !("http".equals(scheme) || "https".equals(scheme));
            }
        });
        web.setDownloadListener((u, a, c, m, l) -> { });
        host.addView(web, 0, new FrameLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT));
        next(ctx, host, web, queue, done);
    }

    private static void next(Context ctx, FrameLayout host, WebView web, ArrayDeque<HubSites.Site> queue, Done done) {
        HubSites.Site s = queue.poll();
        if (s == null) {
            host.removeView(web);
            web.destroy();
            return;
        }
        web.loadUrl(s.home);
        poll(ctx, host, web, queue, s, done, 0);
    }

    private static void poll(Context ctx, FrameLayout host, WebView web, ArrayDeque<HubSites.Site> queue,
                             HubSites.Site s, Done done, int tries) {
        HubUi.MAIN.postDelayed(() -> web.evaluateJavascript(DETECT_JS, json -> {
            String state = parse(json);
            if ("unknown".equals(state) && tries < 10) {
                poll(ctx, host, web, queue, s, done, tries + 1);
                return;
            }
            if (!"unknown".equals(state)) save(ctx, s, "in".equals(state));
            checking.remove(s.key);
            if (done != null) done.onDone();
            next(ctx, host, web, queue, done);
        }), tries == 0 ? 3500 : 1500);
    }

    private static String parse(String json) {
        try {
            return new JSONObject(json).optString("state", "unknown");
        } catch (Exception e) {
            return "unknown";
        }
    }

    private AccountCheck() {}
}
