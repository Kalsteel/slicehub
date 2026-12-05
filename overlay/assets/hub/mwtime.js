/*
 * Runs inside the hidden MakerWorld search page (same site, same sign-in).
 * Asks MakerWorld's search for prints within a time range, then reads each model's print
 * profiles and estimates how long its main profile takes on a Geeetech M1 Mini.
 *
 * Estimator (fitted on real OrcaSlicer slices, 5 Dec 2026):
 *   M1 minutes ~ k1 x site minutes + k2 x grams
 *   site time from a P1S/X1-class printer: k1 0.46, k2 2.72; from an A1 / A1 mini: k1 0.315, k2 2.82
 *   no weight listed: about 1.8 x site minutes
 *
 * window.__hubStart(query, siteMaxMinutes) starts the job; window.__hubRead() returns progress.
 */
(function () {
  if (window.__hubStart) return;

  function estimate(ins) {
    var mi = (ins.extention && ins.extention.modelInfo) || {};
    var comp = mi.compatibility || {};
    var printer = comp.devProductName || '';
    var k = /A1/i.test(printer) ? [0.315, 2.82] : [0.46, 2.72];
    var site = ins.prediction / 60, grams = ins.weight || 0;
    var m = grams > 0 ? k[0] * site + k[1] * grams : 1.8 * site;
    return {m: Math.round(m * 10) / 10, site: Math.round(site * 10) / 10, g: grams, printer: printer,
            profile: (ins.titleTranslated || ins.title || '').slice(0, 80)};
  }

  /*
   * The model's main print profile decides its time. Faster profiles count too, but only if they
   * print most of the same model (at least half the weight): an add-on part such as "just the eyes"
   * must not make a big figure look like a 10-minute print.
   */
  function bestEstimate(design) {
    var all = (design.instances || []).filter(function (i) { return i.prediction > 0; });
    if (!all.length) return null;
    var main = all.filter(function (i) { return i.isDefault; })[0] ||
               all.slice().sort(function (a, b) { return (b.printCount || 0) - (a.printCount || 0); })[0];
    var best = null;
    all.forEach(function (i) {
      if (i !== main && (main.weight || 0) > 0 && (i.weight || 0) < 0.5 * main.weight) return;
      var e = estimate(i);
      if (!best || e.m < best.m) best = e;
    });
    return best;
  }

  window.__hubStart = function (query, siteMax) {
    var key = query + '|' + siteMax;
    if (window.__hub && window.__hub.key === key) return 'running';
    var st = window.__hub = {key: key, done: false, err: '', total: 0, checked: 0, items: []};
    (async function () {
      try {
        var hits = [], seen = {};
        for (var off = 0; off < 60; off += 20) {
          var url = '/api/v1/search-service/select/design2?orderBy=score&designType=0&keyword=' +
                    encodeURIComponent(query) + '&print_duration=1%2C' + siteMax + '&limit=20&offset=' + off;
          var r = await fetch(url, {credentials: 'include'});
          if (!r.ok) { st.err = 'search ' + r.status; break; }
          var j = await r.json(), page = j.hits || [];
          page.forEach(function (x) { if (!x.nsfw && !seen[x.id]) { seen[x.id] = 1; hits.push(x); } });
          st.total = hits.length;
          if (page.length < 20) break;
        }
        var next = 0;
        async function worker() {
          while (next < hits.length) {
            var idx = next++, x = hits[idx], est = null;
            try {
              var d = await (await fetch('/api/v1/design-service/design/' + x.id, {credentials: 'include'})).json();
              est = bestEstimate(d);
            } catch (e) { /* keep it, marked unknown */ }
            st.items.push({
              rank: idx, id: String(x.id),
              url: location.origin + '/en/models/' + x.id + (x.slug ? '-' + x.slug : ''),
              title: x.titleTranslated || x.title || '',
              image: x.cover || '',
              est: est
            });
            st.checked++;
          }
        }
        await Promise.all([worker(), worker(), worker(), worker()]);
      } catch (e) {
        st.err = String(e);
      }
      st.done = true;
    })();
    return 'started';
  };

  window.__hubRead = function () {
    var st = window.__hub;
    if (!st) return null;
    var head = (document.title || '') + ' ' + (document.body ? document.body.innerText.slice(0, 400) : '');
    return {done: st.done, err: st.err, total: st.total, checked: st.checked, items: st.items,
            challenge: /just a moment|security verification|verify you are human|attention required/i.test(head)};
  };
})();
