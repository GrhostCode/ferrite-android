// Installed before site scripts in every frame of a private WebView.
(() => {
  "use strict";
  const seed = __SEED__ >>> 0;
  const nativeSource = Function.prototype.toString;
  const masked = new WeakMap();
  const fixed = (object, key, value) => {
    try {
      const old = Object.getOwnPropertyDescriptor(object, key);
      const get = Object.getOwnPropertyDescriptor({ get [key]() { return value; } }, key).get;
      masked.set(get, old?.get ? nativeSource.call(old.get) : "function get " + key + "() { [native code] }");
      Object.defineProperty(object, key, { get, enumerable: old?.enumerable, configurable: true });
    } catch (_) {}
  };
  const patch = (object, key, wrap) => {
    const old = object && Object.getOwnPropertyDescriptor(object, key);
    if (typeof old?.value !== "function") return;
    try {
      const original = old.value;
      const value = wrap(original);
      Object.defineProperty(value, "name", { value: original.name });
      Object.defineProperty(value, "length", { value: original.length });
      masked.set(value, nativeSource.call(original));
      Object.defineProperty(object, key, { ...old, value });
    } catch (_) {}
  };
  patch(Function.prototype, "toString", (original) => function () {
    return masked.get(this) ?? original.call(this);
  });

  // Keep local Date operations and default Intl formatting in the same UTC zone.
  const nativeDate = Date;
  const date = nativeDate.prototype;
  const utcOptions = (options) => {
    if (options === null) return options;
    const settings = Object(options);
    if (settings.timeZone !== undefined) return options;
    return Object.create(settings, { timeZone: { value: "UTC" } });
  };
  const enUS = (locales) => locales === undefined ? "en-US" : locales;
  const nativeFormat = Intl.DateTimeFormat;
  const intlArgs = ([locales, options]) => [enUS(locales), utcOptions(options)];
  patch(Intl, "DateTimeFormat", (original) => new Proxy(original, {
    apply: (target, receiver, args) => Reflect.apply(target, receiver, intlArgs(args)),
    construct: (target, args, constructor) => Reflect.construct(target, intlArgs(args), constructor),
  }));
  patch(nativeFormat.prototype, "constructor", () => Intl.DateTimeFormat);
  for (const key of ["toLocaleString", "toLocaleDateString", "toLocaleTimeString"]) {
    patch(date, key, (original) => function (locales, options) {
      return original.call(this, enUS(locales), utcOptions(options));
    });
  }

  const utcMethod = (local, utc) => patch(date, local, () => {
    const original = date[utc];
    return function (...args) { return original.apply(this, args); };
  });
  for (const part of ["Date", "FullYear", "Hours", "Milliseconds", "Minutes", "Month", "Seconds"]) {
    utcMethod("get" + part, "getUTC" + part);
    utcMethod("set" + part, "setUTC" + part);
  }
  utcMethod("getDay", "getUTCDay");
  const getTime = date.getTime;
  const getUTCFullYear = date.getUTCFullYear;
  const setUTCFullYear = date.setUTCFullYear;
  patch(date, "getTimezoneOffset", () => function () {
    return Number.isNaN(getTime.call(this)) ? NaN : 0;
  });
  patch(date, "getYear", () => function () { return getUTCFullYear.call(this) - 1900; });
  patch(date, "setYear", () => function (year) {
    const y = Math.trunc(+year);
    return setUTCFullYear.call(this, y >= 0 && y <= 99 ? y + 1900 : y);
  });
  const utcString = date.toUTCString;
  const datePart = (parts) => [parts[0].slice(0, -1), parts[2], parts[1], parts[3]].join(" ");
  const timePart = (parts) => parts[4] + " GMT+0000 (Coordinated Universal Time)";
  for (const [key, format] of [
    ["toDateString", datePart],
    ["toTimeString", timePart],
    ["toString", (parts) => datePart(parts) + " " + timePart(parts)],
  ]) {
    patch(date, key, () => function () {
      const value = utcString.call(this);
      return value === "Invalid Date" ? value : format(value.split(" "));
    });
  }
  // ISO datetimes with no explicit offset are local times, unlike ISO dates.
  const utcInput = (value) => typeof value === "string" &&
    /^(?:[+-]\d{6}|\d{4})-\d{2}-\d{2}[Tt ]\d{2}:\d{2}(?::\d{2}(?:\.\d+)?)?$/.test(value)
    ? value + "Z" : value;
  patch(nativeDate, "parse", (original) => function (value) {
    return original(utcInput(`${value}`));
  });
  const utcTimestamp = nativeDate.UTC;
  const dateString = date.toString;
  patch(window, "Date", (original) => new Proxy(original, {
    apply: () => dateString.call(new nativeDate()),
    construct: (target, args, constructor) => {
      const values = args.length > 1 ? [utcTimestamp(...args)] : args.map(utcInput);
      return Reflect.construct(target, values, constructor);
    },
  }));
  patch(date, "constructor", () => window.Date);

  const nav = Navigator.prototype;
  fixed(nav, "platform", "Linux armv8l");
  fixed(nav, "language", "en-US");
  fixed(nav, "languages", Object.freeze(["en-US", "en"]));
  fixed(nav, "hardwareConcurrency", 8);
  fixed(nav, "deviceMemory", 8);
  fixed(nav, "maxTouchPoints", 5);
  fixed(nav, "globalPrivacyControl", true);
  fixed(nav, "connection", undefined);
  fixed(nav, "getBattery", undefined);
  patch(nav, "getGamepads", () => function () { return []; });
  patch(window.MediaDevices?.prototype, "enumerateDevices", () => function () { return Promise.resolve([]); });

  for (const key of ["width", "availWidth"]) fixed(Screen.prototype, key, 393);
  for (const key of ["height", "availHeight"]) fixed(Screen.prototype, key, 873);
  for (const key of ["innerWidth", "outerWidth"]) fixed(window, key, 393);
  fixed(window, "innerHeight", 800);
  fixed(window, "outerHeight", 873);
  fixed(window, "devicePixelRatio", 2.75);

  for (const Context of [window.WebGLRenderingContext, window.WebGL2RenderingContext]) {
    patch(Context?.prototype, "getParameter", (original) => function (parameter) {
      const value = original.call(this, parameter);
      if (value !== null && parameter === 0x9245) return "Google Inc. (ARM)";
      if (value !== null && parameter === 0x9246) return "ANGLE (ARM, Mali-G78, OpenGL ES 3.2)";
      return value;
    });
  }
  // Android WebView has no public native WebRTC policy. Hide the connection APIs
  // in the document before sites run, including those that use data channels.
  for (const key of ["RTCPeerConnection", "webkitRTCPeerConnection", "mozRTCPeerConnection"]) {
    fixed(window, key, undefined);
  }

  const tweakPixels = (data) => {
    const count = data.length >> 2;
    if (!count) return;
    // Float16 canvas readback uses half floats. Flip a mantissa bit directly.
    const channels = data.BYTES_PER_ELEMENT === 2
      ? new Uint16Array(data.buffer, data.byteOffset, data.length) : data;
    let state = (seed ^ 0x9e3779b9) >>> 0 || 7;
    const next = () => {
      state ^= state << 13;
      state ^= state >>> 17;
      state ^= state << 5;
      return state >>> 0;
    };
    const changed = new Set();
    for (let tries = 0; tries < 400 && changed.size < Math.min(count, 16); tries++) {
      const pixel = (next() % count) * 4;
      if (data[pixel + 3] === 0 || changed.has(pixel)) continue;
      channels[pixel + (next() % 3)] ^= 1;
      changed.add(pixel);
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
