package ru.ytkab0bp.slicebeam.hub;

import android.annotation.SuppressLint;
import android.app.Activity;
import android.content.Context;
import android.content.Intent;
import android.net.Uri;
import android.os.Bundle;
import android.text.InputType;
import android.view.Gravity;
import android.view.KeyEvent;
import android.view.View;
import android.view.ViewGroup;
import android.view.inputmethod.EditorInfo;
import android.view.inputmethod.InputMethodManager;
import android.webkit.CookieManager;
import android.webkit.JavascriptInterface;
import android.webkit.WebSettings;
import android.webkit.WebView;
import android.webkit.WebViewClient;
import android.widget.EditText;
import android.widget.FrameLayout;
import android.widget.LinearLayout;

import org.json.JSONArray;
import org.json.JSONObject;

import java.util.ArrayList;
import java.util.Arrays;
import java.util.List;
import java.util.Locale;

import static ru.ytkab0bp.slicebeam.hub.HubUi.BG;
import static ru.ytkab0bp.slicebeam.hub.HubUi.CARD;
import static ru.ytkab0bp.slicebeam.hub.HubUi.TEXT;
import static ru.ytkab0bp.slicebeam.hub.HubUi.TEXT_DIM;

/**
 * Searches MakerWorld, Printables and Thingiverse at the same time and shows every result in one grid.
 * Each site is searched in its own background browser page (exactly what you'd see visiting the
 * site's search page), the model cards are read off that page, and tapping one opens the model
 * page in the SliceHub browser, where Download works as usual.
 */
public class UnifiedSearchActivity extends Activity {
    private static final String EXTRA_QUERY = "query";

    /** How long to wait for one site before giving up on it. */
    private static final long SITE_TIMEOUT_MS = 45000;
    private static final long POLL_MS = 1100;
    /** Most results kept from one site. */
    private static final int MAX_PER_SITE = 60;

    static final class Source {
        final String key, name, host, searchUrl, linkRegex;
        final int color;
        /** Extra result pages to open after the first (0 = the site loads more as you scroll). */
        final int extraPages;
        /** Added to the search URL for page N, with %d replaced by N. */
        final String pageSuffix;

        Source(String key, String name, String host, String searchUrl, String linkRegex, int color, int extraPages, String pageSuffix) {
            this.key = key;
            this.name = name;
            this.host = host;
            this.searchUrl = searchUrl;
            this.linkRegex = linkRegex;
            this.color = color;
            this.extraPages = extraPages;
            this.pageSuffix = pageSuffix;
        }

        String urlFor(String q) {
            return searchUrl.replace("%s", Uri.encode(q));
        }

        String urlFor(String q, int page) {
            if (page <= 1 || pageSuffix == null) return urlFor(q);
            return urlFor(q) + pageSuffix.replace("%d", String.valueOf(page));
        }
    }

    static final List<Source> SOURCES = Arrays.asList(
            new Source("makerworld", "MakerWorld", "makerworld.com",
                    "https://makerworld.com/en/search/models?keyword=%s",
                    "/models/(\\d+)", 0xFF2FD36B, 0, null),
            new Source("printables", "Printables", "printables.com",
                    "https://www.printables.com/search/models?q=%s",
                    "/model/(\\d+)", 0xFFFF8A4C, 0, null),
            new Source("thingiverse", "Thingiverse", "thingiverse.com",
                    "https://www.thingiverse.com/search?q=%s&type=things&sort=relevant",
                    "/thing:(\\d+)", 0xFF4AA3FF, 2, "&page=%d")
    );

    /** Reads model cards off a search page. Returns {challenge, count, items:[{id,url,title,image}]}. */
    private static final String EXTRACT_JS =
            "(function(reSrc, scroll){try{" +
            "var re=new RegExp(reSrc),out={},order=[],as=document.querySelectorAll('a[href]');" +
            "for(var i=0;i<as.length;i++){var a=as[i],m=a.href.match(re);if(!m)continue;var id=m[1],o=out[id];" +
            " if(!o){o=out[id]={id:id,url:a.href.split('?')[0].split('#')[0],title:'',image:''};order.push(id);}" +
            " var img=a.querySelector('img'),card=a;for(var k=0;!img&&k<4&&card.parentElement;k++){card=card.parentElement;img=card.querySelector('img');}" +
            " if(img&&!o.image){var s=img.currentSrc||img.getAttribute('src')||img.getAttribute('data-src')||'';" +
            "  if(!s||s.indexOf('data:')==0){var ss=img.getAttribute('srcset')||img.getAttribute('data-srcset')||'';if(ss)s=ss.split(',')[0].trim().split(' ')[0];}" +
            "  if(s&&s.indexOf('data:')!=0){try{o.image=new URL(s,location.href).href;}catch(e){}}}" +
            // Titles: the thumbnail's alt text is the most reliable; never use links to comments/likes/etc.
            " var rest=a.href.slice(a.href.indexOf(m[0])+m[0].length).split('?')[0];" +
            " var sub=/[\\/#]/.test(rest.replace(/^[-\\w%.]*/,''));" +
            " var ui=/^(view |see )?(\\d[\\d.,]*\\s*[km]?\\s*)?(comments?|likes?|makes?|remix(es)?|downloads?|collect(ions)?|share|boosts?|prints?|ratings?|reviews?)$|^\\d[\\d.,]*\\s*[km]?$/i;" +
            " var alt=img&&a.contains(img)?(img.getAttribute('alt')||'').replace(/^Thumbnail representing\\s+/i,'').trim():'';" +
            " var t=sub?'':(a.getAttribute('title')||a.getAttribute('aria-label')||'').trim();" +
            " if(!t&&!sub)t=((a.innerText||'').trim().split('\\n')[0]||'').trim();" +
            " if(ui.test(t))t='';" +
            " if(alt&&!ui.test(alt)&&alt.length<160){o.title=alt;o.alt=true;}" +
            " else if(!o.alt&&t&&t.length<160&&t.length>o.title.length)o.title=t;}" +
            "var list=[];for(var j=0;j<order.length;j++){var x=out[order[j]];if(x.title||x.image)list.push(x);}" +
            "var head=(document.title||'')+' '+(document.body?document.body.innerText.slice(0,400):'');" +
            "if(scroll)window.scrollBy(0,1600);" +
            "for(var q2=0;q2<list.length;q2++){list[q2].title=list[q2].title.replace(/\\s+3d model$/i,'').replace(/\\s*\\|\\s*(free\\s+)?(stl|3d)[^|]*$/i,'');}" +
            "return {challenge:/just a moment|security verification|verify you are human|attention required/i.test(head),count:list.length,items:list.slice(0,80)};" +
            "}catch(e){return {error:String(e),count:0,items:[]};}})";

    private WebView results;
    private EditText search;
    private FrameLayout hiddenHost;
    private final List<SiteSearch> running = new ArrayList<>();
    private boolean resultsReady;
    private final List<String> pendingJs = new ArrayList<>();
    private boolean needsRetryOnResume;
    /** Print-time limit in minutes on the class printer (Geeetech M1 Mini); 0 = any time. */
    private int timeLimit;
    private String mwTimeJs;

    private static final String PREFS = "slicehub_search";
    private static final String PREF_LIMIT = "time_limit";
    /** Choices offered on the results page. */
    static final int[] LIMITS = {0, 5, 10, 15, 20, 30, 45, 60};

    /**
     * MakerWorld's own time filter is in its printers' minutes. The M1 Mini can be as fast as 0.7x
     * a Bambu time on thin prints, so ask for a bit more than the limit and let the estimate decide.
     */
    static int siteMaxFor(int limit) {
        return (int) Math.ceil(limit * 1.5) + 1;
    }

    public static void open(Context ctx, String query) {
        ctx.startActivity(new Intent(ctx, UnifiedSearchActivity.class).putExtra(EXTRA_QUERY, query));
    }

    private int dp(float v) {
        return HubUi.dp(this, v);
    }

    @SuppressLint({"SetJavaScriptEnabled", "AddJavascriptInterface"})
    @Override
    protected void onCreate(Bundle savedInstanceState) {
        super.onCreate(savedInstanceState);
        HubUi.styleWindow(this);

        LinearLayout root = new LinearLayout(this);
        root.setOrientation(LinearLayout.VERTICAL);
        root.setBackgroundColor(BG);
        HubUi.applyInsets(root);

        LinearLayout bar = new LinearLayout(this);
        bar.setGravity(Gravity.CENTER_VERTICAL);
        bar.setPadding(dp(6), dp(6), dp(10), dp(6));
        android.widget.ImageView close = new android.widget.ImageView(this);
        close.setImageDrawable(new HubIcons(HubIcons.BACK, TEXT));
        close.setPadding(dp(9), dp(9), dp(9), dp(9));
        close.setBackground(HubUi.pressable(BG, dp(21)));
        close.setOnClickListener(v -> finish());
        bar.addView(close, new LinearLayout.LayoutParams(dp(42), dp(42)));

        search = new EditText(this);
        search.setText(getIntent().getStringExtra(EXTRA_QUERY));
        search.setHint("Search models");
        search.setHintTextColor(TEXT_DIM);
        search.setTextColor(TEXT);
        search.setSingleLine(true);
        search.setInputType(InputType.TYPE_CLASS_TEXT);
        search.setImeOptions(EditorInfo.IME_ACTION_SEARCH);
        search.setBackground(HubUi.rounded(CARD, dp(16)));
        search.setPadding(dp(12), dp(11), dp(14), dp(11));
        HubIcons glass = new HubIcons(HubIcons.SEARCH, TEXT_DIM);
        glass.setBounds(0, 0, dp(20), dp(20));
        search.setCompoundDrawables(glass, null, null, null);
        search.setCompoundDrawablePadding(dp(10));
        search.setTextSize(15);
        search.setOnEditorActionListener((v, actionId, event) -> {
            boolean enter = event != null && event.getKeyCode() == KeyEvent.KEYCODE_ENTER && event.getAction() == KeyEvent.ACTION_DOWN;
            if (actionId == EditorInfo.IME_ACTION_SEARCH || enter) {
                startSearch();
                return true;
            }
            return false;
        });
        LinearLayout.LayoutParams sp = new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f);
        sp.leftMargin = dp(4);
        bar.addView(search, sp);
        root.addView(bar, new LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT));

        // The background search pages sit underneath the results page: laid out and running
        // (so the sites render normally) but covered, so you only see the combined results.
        FrameLayout stack = new FrameLayout(this);
        hiddenHost = new FrameLayout(this);
        stack.addView(hiddenHost, new FrameLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT));

        results = new WebView(this);
        results.setBackgroundColor(BG);
        WebSettings rs = results.getSettings();
        rs.setJavaScriptEnabled(true);
        rs.setDomStorageEnabled(true);
        results.addJavascriptInterface(new ResultsBridge(), "Hub");
        results.setWebViewClient(new WebViewClient() {
            @Override
            public void onPageFinished(WebView view, String url) {
                resultsReady = true;
                for (String js : pendingJs) results.evaluateJavascript(js, null);
                pendingJs.clear();
            }

            @Override
            public boolean shouldOverrideUrlLoading(WebView view, String url) {
                return true; // all navigation goes through the Hub bridge
            }
        });
        stack.addView(results, new FrameLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT));
        root.addView(stack, new LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, 0, 1f));

        setContentView(root);
        timeLimit = getSharedPreferences(PREFS, MODE_PRIVATE).getInt(PREF_LIMIT, 0);
        try (java.io.InputStream in = getAssets().open("hub/mwtime.js")) {
            java.io.ByteArrayOutputStream bo = new java.io.ByteArrayOutputStream();
            byte[] buf = new byte[8192];
            for (int n; (n = in.read(buf)) > 0; ) bo.write(buf, 0, n);
            mwTimeJs = bo.toString("UTF-8");
        } catch (Exception e) {
            mwTimeJs = null;
        }
        results.loadUrl("file:///android_asset/hub/results.html");
        startSearch();
    }

    private void startSearch() {
        String q = search.getText().toString().trim();
        InputMethodManager imm = (InputMethodManager) getSystemService(INPUT_METHOD_SERVICE);
        if (imm != null) imm.hideSoftInputFromWindow(search.getWindowToken(), 0);
        if (q.isEmpty()) return;
        stopAll();
        JSONArray sources = new JSONArray();
        for (Source s : SOURCES) {
            try {
                sources.put(new JSONObject().put("key", s.key).put("name", s.name)
                        .put("color", String.format(Locale.ROOT, "#%06X", s.color & 0xFFFFFF)));
            } catch (Exception ignored) {}
        }
        JSONArray limits = new JSONArray();
        for (int l : LIMITS) limits.put(l);
        runJs("window.reset(" + JSONObject.quote(q) + "," + sources + "," + timeLimit + "," + limits + ")");
        for (Source s : SOURCES) startSource(s, q);
    }

    private void startSource(Source s, String q) {
        SiteSearch ss = new SiteSearch(s, q);
        running.add(ss);
        ss.start();
    }

    private void runJs(String js) {
        if (resultsReady) results.evaluateJavascript(js, null);
        else pendingJs.add(js);
    }

    private void stopAll() {
        for (SiteSearch s : running) s.destroy();
        running.clear();
    }

    /** One site being searched in a background page. */
    private final class SiteSearch {
        final Source source;
        final String query;
        WebView web;
        long startedAt;
        int lastCount = -1, stableTicks, polls, page = 1;
        boolean done, sawChallenge;
        /** Every result found so far for this site, in page order, without duplicates. */
        final java.util.LinkedHashMap<String, JSONObject> found = new java.util.LinkedHashMap<>();

        /** MakerWorld with a time limit: results come from its API with an M1 Mini estimate each. */
        final boolean timed;
        boolean timedStarted;
        int restarts;
        String lastTimedOut = "", lastProgress = "";
        int lastStatusCount = -1;

        SiteSearch(Source source, String query) {
            this.source = source;
            this.query = query;
            this.timed = timeLimit > 0 && "makerworld".equals(source.key) && mwTimeJs != null;
        }

        @SuppressLint("SetJavaScriptEnabled")
        void start() {
            web = new WebView(UnifiedSearchActivity.this);
            WebSettings s = web.getSettings();
            s.setJavaScriptEnabled(true);
            s.setDomStorageEnabled(true);
            s.setLoadsImagesAutomatically(true);
            s.setMediaPlaybackRequiresUserGesture(true);
            CookieManager.getInstance().setAcceptThirdPartyCookies(web, true);
            web.setWebViewClient(new WebViewClient() {
                @Override
                public boolean shouldOverrideUrlLoading(WebView view, String url) {
                    Uri u = Uri.parse(url);
                    String scheme = u.getScheme() == null ? "" : u.getScheme();
                    return !(scheme.equals("http") || scheme.equals("https"));
                }
            });
            web.setDownloadListener((url, ua, cd, mime, len) -> { /* never download from background pages */ });
            hiddenHost.addView(web, new FrameLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT));
            status("loading", 0);
            startedAt = System.currentTimeMillis();
            String url = source.urlFor(query, page);
            if (timed) url += "&print_duration=1%2C" + siteMaxFor(timeLimit);
            web.loadUrl(url);
            HubUi.MAIN.postDelayed(this::poll, 2500);
        }

        /** Opens the next results page in the same background browser, keeping what we found. */
        boolean nextPage() {
            if (page > source.extraPages || found.size() >= MAX_PER_SITE || web == null) return false;
            page++;
            polls = 0;
            stableTicks = 0;
            lastCount = -1;
            web.loadUrl(source.urlFor(query, page));
            HubUi.MAIN.postDelayed(this::poll, 2500);
            return true;
        }

        void poll() {
            if (done || web == null || isFinishing()) return;
            if (timed) {
                pollTimed();
                return;
            }
            polls++;
            // Keep scrolling so sites that load more as you scroll (MakerWorld, Printables) show more.
            boolean scroll = polls > 1 && polls < 16;
            web.evaluateJavascript(EXTRACT_JS + "(" + JSONObject.quote(source.linkRegex) + "," + scroll + ")", this::onExtract);
        }

        void onExtract(String json) {
            if (done || web == null) return;
            int count = 0;
            boolean challenge = false;
            JSONArray items = null;
            try {
                JSONObject o = new JSONObject(json);
                count = o.optInt("count");
                challenge = o.optBoolean("challenge");
                items = o.optJSONArray("items");
            } catch (Exception ignored) {}
            if (challenge) sawChallenge = true;

            boolean timedOut = System.currentTimeMillis() - startedAt > SITE_TIMEOUT_MS;
            if (count > 0) {
                stableTicks = count == lastCount ? stableTicks + 1 : 0;
                lastCount = count;
                merge(items);
                runJs("window.setResults(" + JSONObject.quote(source.key) + "," + resultsJson() + ")");
                status("ok", found.size());
                boolean pageDone = stableTicks >= 3 || count >= MAX_PER_SITE;
                if (found.size() >= MAX_PER_SITE || timedOut) {
                    finish(null);
                    return;
                }
                if (pageDone) {
                    if (!nextPage()) finish(null);
                    return;
                }
            } else if (!found.isEmpty() && (timedOut || polls > 8)) {
                finish(null); // a later page came back empty; keep what we have
                return;
            } else if (timedOut) {
                finish(sawChallenge ? "challenge" : "empty");
                return;
            } else {
                status(challenge ? "checking" : "loading", 0);
            }
            HubUi.MAIN.postDelayed(this::poll, POLL_MS);
        }

        /** Starts the estimate job inside the MakerWorld page, then reads its progress. */
        void pollTimed() {
            polls++;
            String start = timedStarted ? "" :
                    mwTimeJs + ";window.__hubStart(" + JSONObject.quote(query) + "," + siteMaxFor(timeLimit) + ");";
            timedStarted = true;
            web.evaluateJavascript("(function(){" + start + "return window.__hubRead?window.__hubRead():null;})()", this::onTimed);
        }

        void onTimed(String json) {
            if (done || web == null) return;
            boolean timedOut = System.currentTimeMillis() - startedAt > SITE_TIMEOUT_MS + 30000;
            JSONObject o = null;
            try {
                if (json != null && !json.equals("null")) o = new JSONObject(json);
            } catch (Exception ignored) {}
            if (o == null) {
                // The page reloaded under us (or isn't ready yet): start the job again.
                timedStarted = false;
                if (++restarts > 6 || timedOut) {
                    finish("empty");
                    return;
                }
                HubUi.MAIN.postDelayed(this::poll, POLL_MS);
                return;
            }
            if (o.optBoolean("challenge")) sawChallenge = true;
            JSONArray items = o.optJSONArray("items");
            int checked = o.optInt("checked"), total = o.optInt("total");
            JSONArray out = new JSONArray();
            int over = 0;
            if (items != null) {
                // Keep MakerWorld's own order (best match first).
                java.util.List<JSONObject> list = new java.util.ArrayList<>();
                for (int i = 0; i < items.length(); i++) {
                    JSONObject it = items.optJSONObject(i);
                    if (it != null) list.add(it);
                }
                java.util.Collections.sort(list, (a, b) -> Integer.compare(a.optInt("rank"), b.optInt("rank")));
                for (JSONObject it : list) {
                    String url = it.optString("url");
                    if (!isOnHost(url, source.host)) continue;
                    JSONObject est = it.optJSONObject("est");
                    if (est == null || est.optDouble("m", 1e9) > timeLimit) {
                        over++;
                        continue;
                    }
                    String img = it.optString("image");
                    if (!(img.startsWith("https://") || img.startsWith("http://"))) img = "";
                    try {
                        out.put(new JSONObject().put("id", source.key + ":" + it.optString("id")).put("url", url)
                                .put("title", it.optString("title")).put("image", img)
                                .put("est", est.optDouble("m")).put("site", est.optDouble("site"))
                                .put("g", est.optInt("g")).put("printer", est.optString("printer")));
                    } catch (Exception ignored) {}
                }
            }
            String outJson = out.toString(), progress = checked + "," + total + "," + over;
            if (!outJson.equals(lastTimedOut)) {
                lastTimedOut = outJson;
                runJs("window.setResults(" + JSONObject.quote(source.key) + "," + outJson + ")");
            }
            if (!progress.equals(lastProgress)) {
                lastProgress = progress;
                runJs("window.setProgress(" + JSONObject.quote(source.key) + "," + progress + ")");
            }
            boolean jobDone = o.optBoolean("done");
            if (jobDone) {
                String err = o.optString("err");
                if (total == 0 && (sawChallenge || !err.isEmpty())) finish(sawChallenge ? "challenge" : "empty");
                else {
                    status("ok", out.length());
                    finish(null);
                }
                return;
            }
            if (timedOut) {
                status("ok", out.length());
                finish(null);
                return;
            }
            if (out.length() > 0 && out.length() != lastStatusCount) {
                lastStatusCount = out.length();
                status("checking", out.length());
            }
            HubUi.MAIN.postDelayed(this::poll, 700);
        }

        void finish(String problem) {
            done = true;
            if (problem != null) {
                status(problem, 0);
                if (problem.equals("challenge")) needsRetryOnResume = true;
            }
            destroy();
        }

        void status(String state, int count) {
            runJs("window.setStatus(" + JSONObject.quote(source.key) + "," + JSONObject.quote(state) + "," + count + ")");
        }

        /** Adds new results, only passing through http(s) links on this site's own domain. */
        void merge(JSONArray items) {
            if (items == null) return;
            for (int i = 0; i < items.length() && found.size() < MAX_PER_SITE; i++) {
                JSONObject it = items.optJSONObject(i);
                if (it == null) continue;
                String url = it.optString("url");
                if (!isOnHost(url, source.host)) continue;
                String img = it.optString("image");
                if (!(img.startsWith("https://") || img.startsWith("http://"))) img = "";
                String id = source.key + ":" + it.optString("id");
                JSONObject old = found.get(id);
                try {
                    if (old == null) {
                        found.put(id, new JSONObject().put("id", id).put("url", url)
                                .put("title", it.optString("title")).put("image", img));
                    } else {
                        // Pictures and titles often fill in a moment later as the page loads.
                        if (old.optString("image").isEmpty() && !img.isEmpty()) old.put("image", img);
                        if (it.optString("title").length() > old.optString("title").length()) old.put("title", it.optString("title"));
                    }
                } catch (Exception ignored) {}
            }
        }

        String resultsJson() {
            JSONArray out = new JSONArray();
            for (JSONObject o : found.values()) out.put(o);
            return out.toString();
        }

        void destroy() {
            done = true;
            if (web != null) {
                hiddenHost.removeView(web);
                web.destroy();
                web = null;
            }
        }
    }

    static boolean isOnHost(String url, String host) {
        try {
            Uri u = Uri.parse(url);
            String h = u.getHost();
            String scheme = u.getScheme();
            return h != null && ("https".equals(scheme) || "http".equals(scheme))
                    && (h.equals(host) || h.endsWith("." + host));
        } catch (Exception e) {
            return false;
        }
    }

    static Source sourceByKey(String key) {
        for (Source s : SOURCES) if (s.key.equals(key)) return s;
        return null;
    }

    private final class ResultsBridge {
        @JavascriptInterface
        public void open(String key, String url) {
            Source s = sourceByKey(key);
            if (s == null || !isOnHost(url, s.host)) return;
            HubUi.MAIN.post(() -> HubBrowserActivity.open(UnifiedSearchActivity.this, url, s.name));
        }

        /** Opens the site's own search page so you can pass its "are you human" check. */
        @JavascriptInterface
        public void verify(String key) {
            Source s = sourceByKey(key);
            if (s == null) return;
            String q = search.getText().toString().trim();
            needsRetryOnResume = true;
            HubUi.MAIN.post(() -> HubBrowserActivity.open(UnifiedSearchActivity.this, s.urlFor(q), s.name));
        }

        /** Sets the print-time limit (minutes on the class printer, 0 = any) and searches again. */
        @JavascriptInterface
        public void setLimit(int minutes) {
            boolean ok = false;
            for (int l : LIMITS) ok |= l == minutes;
            if (!ok) return;
            HubUi.MAIN.post(() -> {
                timeLimit = minutes;
                getSharedPreferences(PREFS, MODE_PRIVATE).edit().putInt(PREF_LIMIT, minutes).apply();
                startSearch();
            });
        }

        @JavascriptInterface
        public void retry(String key) {
            Source s = sourceByKey(key);
            if (s == null) return;
            String q = search.getText().toString().trim();
            HubUi.MAIN.post(() -> startSource(s, q));
        }
    }

    @Override
    protected void onResume() {
        super.onResume();
        if (needsRetryOnResume) {
            needsRetryOnResume = false;
            runJs("window.retryProblems()");
        }
    }

    @Override
    protected void onDestroy() {
        stopAll();
        if (results != null) {
            results.destroy();
            results = null;
        }
        super.onDestroy();
    }

}
