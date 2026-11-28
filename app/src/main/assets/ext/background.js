// Blocks third-party ad/tracker requests using Ferrite's host list.
// The app turns it on/off over the "ferrite-bg" port.
let enabled = true;
const hosts = new Set();
fetch(browser.runtime.getURL("blocklist.txt"))
  .then((r) => r.text())
  .then((t) => {
    for (const line of t.split("\n")) {
      const h = line.trim().toLowerCase();
      if (h && !h.startsWith("#")) hosts.add(h);
    }
  });

function blocked(host) {
  let h = host.toLowerCase().replace(/\.$/, "");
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
    if (!enabled || d.type === "main_frame") return {};
    try {
      return { cancel: blocked(new URL(d.url).hostname) };
    } catch (e) {
      return {};
    }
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
