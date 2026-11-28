// Installed before site scripts in every frame of a private WebView.
(() => {
  "use strict";
  const seed = __SEED__ >>> 0;
  const fixed = (object, key, value) => {
    try { Object.defineProperty(object, key, { get: () => value }); } catch (_) {}
  };
  const patch = (object, key, wrap) => {
    if (!object || typeof object[key] !== "function") return;
    try { Object.defineProperty(object, key, { value: wrap(object[key]), configurable: true }); } catch (_) {}
  };

  const nav = Navigator.prototype;
  fixed(nav, "platform", "Linux armv8l");
  fixed(nav, "hardwareConcurrency", 8);
  fixed(nav, "deviceMemory", __MEMORY__);
  fixed(nav, "maxTouchPoints", 5);
  fixed(nav, "globalPrivacyControl", true);
  fixed(nav, "getBattery", undefined);

  for (const key of ["width", "availWidth"]) fixed(Screen.prototype, key, __WIDTH__);
  for (const key of ["height", "availHeight"]) fixed(Screen.prototype, key, __HEIGHT__);
  // Android WebView has no public native WebRTC policy. Hide the connection APIs
  // in the document before sites run, including those that use data channels.
  for (const key of ["RTCPeerConnection", "webkitRTCPeerConnection", "mozRTCPeerConnection"]) {
    fixed(window, key, undefined);
  }

  const tweakPixels = (data) => {
    let state = seed || 1;
    for (let i = 0; i < Math.min(data.length / 4, 32); i++) {
      state = Math.imul(state, 1664525) + 1013904223 | 0;
      const pixel = ((state >>> 0) % (data.length / 4)) * 4;
      if (data[pixel + 3]) data[pixel + ((state >>> 16) % 3)] ^= 1;
    }
  };
  const ctx2d = CanvasRenderingContext2D.prototype;
  const originalPixels = ctx2d.getImageData;
  patch(ctx2d, "getImageData", (original) => function (...args) {
    const image = original.apply(this, args);
    tweakPixels(image.data);
    return image;
  });
  const noisyCopy = (canvas) => {
    try {
      const { width, height } = canvas;
      if (!width || !height || width * height > 4000000) return canvas;
      const copy = document.createElement("canvas");
      copy.width = width;
      copy.height = height;
      const ctx = copy.getContext("2d");
      ctx.drawImage(canvas, 0, 0);
      const image = originalPixels.call(ctx, 0, 0, width, height);
      tweakPixels(image.data);
      ctx.putImageData(image, 0, 0);
      return copy;
    } catch (_) { return canvas; }
  };
  for (const key of ["toBlob", "toDataURL"]) {
    patch(HTMLCanvasElement.prototype, key, (original) => function (...args) {
      return original.apply(noisyCopy(this), args);
    });
  }

  const tweakAudio = (data, offset = 0) => {
    for (let i = (100 - (offset % 100)) % 100; i < data.length; i += 100) {
      data[i] += ((Math.imul(seed, i + offset + 1) >>> 0) / 4294967296 - 0.5) * 1e-7;
    }
  };
  const audio = window.AudioBuffer?.prototype;
  const readChannel = audio?.getChannelData;
  const perturbed = new WeakSet();
  patch(audio, "getChannelData", (original) => function (...args) {
    const data = original.apply(this, args);
    if (!perturbed.has(data)) {
      tweakAudio(data);
      perturbed.add(data);
    }
    return data;
  });
  patch(audio, "copyFromChannel", (original) => function (data, channel, offset = 0) {
    original.call(this, data, channel, offset);
    if (!perturbed.has(readChannel.call(this, channel))) {
      tweakAudio(data.subarray(0, Math.max(0, this.length - offset)), offset);
    }
  });
  patch(window.AnalyserNode?.prototype, "getFloatFrequencyData", (original) => function (data) {
    original.call(this, data);
    tweakAudio(data);
  });

  const trackers = new Set(__PARAMS__);
  const clean = (event) => {
    const link = event.target.closest?.("a[href]");
    if (!link) return;
    link.removeAttribute("ping");
    try {
      const url = new URL(link.href);
      if (url.protocol !== "https:" && url.protocol !== "http:") return;
      const query = url.search.slice(1);
      const kept = query.split("&").filter((pair) => {
        try { return !trackers.has(decodeURIComponent(pair.split("=", 1)[0]).toLowerCase()); }
        catch (_) { return true; }
      }).join("&");
      if (kept !== query) {
        url.search = kept;
        link.href = url.href;
      }
    } catch (_) {}
  };
  addEventListener("pointerdown", clean, true);
  addEventListener("click", clean, true);
})();
