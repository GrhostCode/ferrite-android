// Blocks tracker subresources using Ferrite's list. The normal browsing
// setting comes over the "ferrite-bg" port. Private blocking is always on.
let enabled = true;
const blocklist = fetch(browser.runtime.getURL("blocklist.txt"))
  .then((r) => {
    if (!r.ok) throw new Error("Could not read Ferrite's blocklist");
    return r.text();
  })
  .then((t) => {
    const hosts = new Set();
    for (const line of t.split("\n")) {
      const h = line.trim().toLowerCase();
      if (h && !h.startsWith("#")) hosts.add(h);
    }
    return hosts;
  })
  .catch((error) => {
    console.error(error);
    return new Set();
  });

function blocked(url, hosts) {
  let h = url.hostname.toLowerCase().replace(/\.+$/, "");
  if (h === "www.facebook.com") {
    try {
      const path = decodeURIComponent(url.pathname);
      if (path === "/tr" || path.startsWith("/tr/")) return true;
    } catch (_) {}
  }
  if (h === "google.com" || h.endsWith(".google.com") ||
      h === "youtube.com" || h.endsWith(".youtube.com")) return false;
  for (;;) {
    if (hosts.has(h)) return true;
    const i = h.indexOf(".");
    if (i < 0) return false;
    h = h.slice(i + 1);
  }
}

browser.webRequest.onBeforeRequest.addListener(
  (d) => {
    if ((!enabled && !d.incognito) || d.type === "main_frame" || !/^(https?|wss?):/.test(d.url)) return {};
    // Firefox accepts a Promise for a blocking handler. The first page can
    // start before the packaged list has been read.
    return blocklist.then((hosts) => ({ cancel: blocked(new URL(d.url), hosts) }));
  },
  { urls: ["<all_urls>"] },
  ["blocking"]
);

try {
  const port = browser.runtime.connectNative("ferrite-bg");
  port.onMessage.addListener((m) => {
    if (m && "blockAds" in m) enabled = !!m.blockAds;
  });
} catch (e) {}
