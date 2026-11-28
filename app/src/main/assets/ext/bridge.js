// Content script: runs page-agent functions for the app over a native port.
// Only the app can post here; pages can't reach this port.
(function () {
  const port = browser.runtime.connectNative("ferrite");
  port.onMessage.addListener((m) => {
    let reply;
    try {
      const f = window.__ferrite;
      const r = f[m.op].apply(null, m.args || []);
      reply = { id: m.id, ok: r === undefined ? null : r };
    } catch (e) {
      reply = { id: m.id, err: String((e && e.message) || e) };
    }
    port.postMessage(reply);
  });
})();
