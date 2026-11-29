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
import android.widget.TextView;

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
    private static final long SITE_TIMEOUT_MS = 30000;
    private static final long POLL_MS = 1200;

    static final class Source {
        final String key, name, host, searchUrl, linkRegex;
        final int color;

        Source(String key, String name, String host, String searchUrl, String linkRegex, int color) {
            this.key = key;
            this.name = name;
            this.host = host;
            this.searchUrl = searchUrl;
            this.linkRegex = linkRegex;
            this.color = color;
        }

        String urlFor(String q) {
            return searchUrl.replace("%s", Uri.encode(q));
        }
    }

    static final List<Source> SOURCES = Arrays.asList(
            new Source("makerworld", "MakerWorld", "makerworld.com",
                    "https://makerworld.com/en/search/models?keyword=%s",
                    "/models/(\\d+)", 0xFF00AE42),
            new Source("printables", "Printables", "printables.com",
                    "https://www.printables.com/search/models?q=%s",
                    "/model/(\\d+)", 0xFFFA6831),
            new Source("thingiverse", "Thingiverse", "thingiverse.com",
                    "https://www.thingiverse.com/search?q=%s&type=things&sort=relevant",
                    "/thing:(\\d+)", 0xFF248BFB)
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
            "return {challenge:/just a moment|security verification|verify you are human|attention required/i.test(head),count:list.length,items:list.slice(0,30)};" +
            "}catch(e){return {error:String(e),count:0,items:[]};}})";

    private WebView results;
    private EditText search;
    private FrameLayout hiddenHost;
    private final List<SiteSearch> running = new ArrayList<>();
    private boolean resultsReady;
    private final List<String> pendingJs = new ArrayList<>();
    private boolean needsRetryOnResume;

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
        TextView close = HubUi.text(this, "‹", 26, TEXT, false);
        close.setGravity(Gravity.CENTER);
        close.setBackground(HubUi.pressable(BG, dp(20)));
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
        search.setBackground(HubUi.rounded(CARD, dp(12)));
        search.setPadding(dp(14), dp(10), dp(14), dp(10));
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
        results.loadDataWithBaseURL("https://slicehub.local/", resultsPage(), "text/html", "utf-8", null);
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
        runJs("window.reset(" + JSONObject.quote(q) + "," + sources + ")");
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
        int lastCount = -1, stableTicks, polls;
        boolean done, sawChallenge;

        SiteSearch(Source source, String query) {
            this.source = source;
            this.query = query;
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
            web.loadUrl(source.urlFor(query));
            HubUi.MAIN.postDelayed(this::poll, 2500);
        }

        void poll() {
            if (done || web == null || isFinishing()) return;
            polls++;
            boolean scroll = polls > 1 && polls < 6;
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
                runJs("window.setResults(" + JSONObject.quote(source.key) + "," + sanitize(items) + ")");
                status("ok", count);
                if (stableTicks >= 2 || count >= 30 || timedOut) {
                    finish(null);
                    return;
                }
            } else if (timedOut) {
                finish(sawChallenge ? "challenge" : "empty");
                return;
            } else {
                status(challenge ? "checking" : "loading", 0);
            }
            HubUi.MAIN.postDelayed(this::poll, POLL_MS);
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

        /** Only pass through http(s) links on this site's own domain. */
        String sanitize(JSONArray items) {
            JSONArray out = new JSONArray();
            if (items == null) return out.toString();
            for (int i = 0; i < items.length(); i++) {
                JSONObject it = items.optJSONObject(i);
                if (it == null) continue;
                String url = it.optString("url");
                if (!isOnHost(url, source.host)) continue;
                String img = it.optString("image");
                if (!(img.startsWith("https://") || img.startsWith("http://"))) img = "";
                try {
                    out.put(new JSONObject()
                            .put("id", source.key + ":" + it.optString("id"))
                            .put("url", url)
                            .put("title", it.optString("title"))
                            .put("image", img));
                } catch (Exception ignored) {}
            }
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

    private static String resultsPage() {
        return "<!DOCTYPE html><html><head><meta name='viewport' content='width=device-width,initial-scale=1'>" +
                "<meta name='referrer' content='no-referrer'><style>" +
                "*{box-sizing:border-box}body{margin:0;background:#121417;color:#F1F3F5;font-family:sans-serif;-webkit-tap-highlight-color:transparent}" +
                "#status{display:flex;flex-wrap:wrap;gap:8px;padding:8px 12px 4px}" +
                ".chip{border:0;border-radius:999px;padding:7px 12px;background:#1D2126;color:#F1F3F5;font-size:13px;display:flex;align-items:center;gap:6px}" +
                ".chip.on{background:#F1F3F5;color:#121417}.dot{width:8px;height:8px;border-radius:4px;display:inline-block}" +
                ".chip small{opacity:.7}" +
                "#notes{padding:0 12px}.note{background:#1D2126;border-radius:12px;padding:12px;margin:8px 0;font-size:13px;color:#C9D0D6;display:flex;gap:10px;align-items:center}" +
                ".note button{margin-left:auto;border:0;border-radius:10px;padding:8px 12px;background:#1AC5A2;color:#06231D;font-weight:600;font-size:13px}" +
                "#grid{display:grid;grid-template-columns:repeat(auto-fill,minmax(155px,1fr));gap:10px;padding:10px 12px 24px}" +
                ".card{background:#1D2126;border-radius:14px;overflow:hidden;display:flex;flex-direction:column}" +
                ".card:active{opacity:.7}.thumb{width:100%;aspect-ratio:4/3;background:#2A3037;object-fit:cover;display:block}" +
                ".meta{padding:8px 10px 10px}.title{font-size:13px;line-height:1.3;max-height:2.6em;overflow:hidden;display:-webkit-box;-webkit-line-clamp:2;-webkit-box-orient:vertical}" +
                ".src{font-size:11px;margin-top:6px;display:flex;align-items:center;gap:5px;color:#9AA3AD}" +
                "#empty{color:#9AA3AD;text-align:center;padding:40px 24px;font-size:14px}" +
                "</style></head><body><div id='status'></div><div id='notes'></div><div id='grid'></div><div id='empty'>Searching…</div><script>" +
                "var S={},R={},C={},filter=null,q='';" +
                "function el(t,c,x){var e=document.createElement(t);if(c)e.className=c;if(x!=null)e.textContent=x;return e;}" +
                "window.reset=function(query,sources){q=query;S={};R={};C={};filter=null;sources.forEach(function(s){S[s.key]={name:s.name,color:s.color,state:'loading',count:0};R[s.key]=[];});render();};" +
                "window.setStatus=function(k,state,count){if(!S[k])return;S[k].state=state;if(count)S[k].count=count;render();};" +
                "window.setResults=function(k,items){if(!S[k])return;R[k]=items;S[k].count=items.length;render();};" +
                "window.retryProblems=function(){Object.keys(S).forEach(function(k){if(S[k].state=='challenge'||S[k].state=='empty'){S[k].state='loading';Hub.retry(k);}});render();};" +
                "function label(s){switch(s.state){case 'ok':return s.count;case 'loading':return '…';case 'checking':return 'checking';case 'challenge':return 'tap to verify';case 'empty':return '0';}return '';}" +
                "function render(){var st=document.getElementById('status');st.innerHTML='';" +
                " var all=el('button','chip'+(filter?'':' on'),'All');all.onclick=function(){filter=null;render();};st.appendChild(all);" +
                " Object.keys(S).forEach(function(k){var s=S[k];var c=el('button','chip'+(filter==k?' on':''));var d=el('span','dot');d.style.background=s.color;c.appendChild(d);c.appendChild(el('span',null,s.name));c.appendChild(el('small',null,label(s)));c.onclick=function(){filter=(filter==k?null:k);render();};st.appendChild(c);});" +
                " var notes=document.getElementById('notes');notes.innerHTML='';" +
                " Object.keys(S).forEach(function(k){var s=S[k];if(s.state!='challenge'&&s.state!='empty')return;" +
                "  var n=el('div','note');n.appendChild(el('span',null,s.state=='challenge'?s.name+' wants to check you\\'re human first.':'No results from '+s.name+'.'));" +
                "  var b=el('button',null,s.state=='challenge'?'Verify':'Retry');b.onclick=function(){if(s.state=='challenge')Hub.verify(k);else{S[k].state='loading';render();Hub.retry(k);}};n.appendChild(b);notes.appendChild(n);});" +
                // Mix the sites together: first result of each, then the second of each, and so on.
                " var keys=filter?[filter]:Object.keys(S),list=[],max=0;keys.forEach(function(k){max=Math.max(max,R[k].length);});" +
                " for(var i=0;i<max;i++)keys.forEach(function(k){if(R[k][i])list.push([k,R[k][i]]);});" +
                " var g=document.getElementById('grid');while(g.firstChild)g.removeChild(g.firstChild);" +
                " list.forEach(function(p){var k=p[0],it=p[1],s=S[k],c=C[it.id];if(c&&c.dataset.t==it.title+'|'+it.image){g.appendChild(c);return;}c=el('div','card');c.dataset.t=it.title+'|'+it.image;C[it.id]=c;" +
                "  var im=el('img','thumb');im.loading='lazy';im.referrerPolicy='no-referrer';if(it.image)im.src=it.image;im.onerror=function(){im.removeAttribute('src');};c.appendChild(im);" +
                "  var m=el('div','meta');m.appendChild(el('div','title',it.title||'Untitled model'));var sr=el('div','src');var d=el('span','dot');d.style.background=s.color;sr.appendChild(d);sr.appendChild(el('span',null,s.name));m.appendChild(sr);c.appendChild(m);" +
                "  c.onclick=function(){Hub.open(k,it.url);};g.appendChild(c);});" +
                " var busy=Object.keys(S).some(function(k){return S[k].state=='loading'||S[k].state=='checking';});" +
                " var em=document.getElementById('empty');em.style.display=list.length?'none':'block';em.textContent=busy?'Searching '+Object.keys(S).map(function(k){return S[k].name;}).join(', ')+'…':'No models found for \\u201C'+q+'\\u201D.';}" +
                "</script></body></html>";
    }
}
