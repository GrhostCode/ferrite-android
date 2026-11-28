// Ferrite page agent: injected into pages (Chromium and Firefox) to give AI
// agents a text outline with stable element refs, and to act on them.
// Evaluated as an expression; defines window.__ferrite once per document.
(function () {
  if (window.__ferrite && window.__ferrite.v === 2) return window.__ferrite;
  const refs = [];
  const ids = new WeakMap();
  const refOf = (el) => {
    let id = ids.get(el);
    if (id === undefined) { id = refs.length; refs.push(el); ids.set(el, id); }
    return id;
  };
  const clip = (s, n) => { s = (s || "").replace(/\s+/g, " ").trim(); return s.length > n ? s.slice(0, n) + "…" : s; };
  const visible = (el) => {
    if (!(el instanceof Element)) return false;
    if (el.checkVisibility && !el.checkVisibility({ checkOpacity: true, checkVisibilityCSS: true })) return false;
    const r = el.getBoundingClientRect();
    return r.width > 0 || r.height > 0 || el.tagName === "OPTION";
  };
  const role = (el) => {
    const r = el.getAttribute("role");
    if (r && /^(button|link|checkbox|radio|tab|menuitem|switch|option|textbox|searchbox|combobox|slider)$/.test(r)) return r === "searchbox" ? "textbox" : r;
    const t = el.tagName;
    if (t === "A" && el.hasAttribute("href")) return "link";
    if (t === "BUTTON" || t === "SUMMARY") return "button";
    if (t === "SELECT") return "combobox";
    if (t === "TEXTAREA") return "textbox";
    if (el.isContentEditable && el.parentElement && !el.parentElement.isContentEditable) return "textbox";
    if (t === "INPUT") {
      const ty = (el.type || "text").toLowerCase();
      if (ty === "hidden") return null;
      if (ty === "checkbox" || ty === "radio") return ty;
      if (/^(submit|button|reset|image)$/.test(ty)) return "button";
      if (ty === "range") return "slider";
      if (ty === "file") return "file";
      return "textbox";
    }
    if (el.hasAttribute("onclick") || (el.tabIndex >= 0 && el.hasAttribute("tabindex"))) return "clickable";
    return null;
  };
  const name = (el) => {
    const a = el.getAttribute("aria-label");
    if (a && a.trim()) return clip(a, 120);
    const lb = el.getAttribute("aria-labelledby");
    if (lb) { const t = lb.split(/\s+/).map((id) => document.getElementById(id)).filter(Boolean).map((e) => e.innerText).join(" "); if (t.trim()) return clip(t, 120); }
    if (el.labels && el.labels.length) return clip(el.labels[0].innerText, 120);
    if (/^(INPUT|TEXTAREA|SELECT)$/.test(el.tagName)) {
      if (/^(submit|button|reset)$/i.test(el.type || "")) return clip(el.value || "Submit", 120);
      return clip(el.placeholder || el.name || el.title || "", 120);
    }
    if (el.tagName === "IMG") return clip(el.alt || el.title || "", 120);
    let t = clip(el.innerText || el.textContent || "", 120);
    if (!t) {
      const img = el.querySelector("img[alt]");
      t = clip((img && img.alt) || el.title || (el.querySelector("[title]") || {}).title || (el.querySelector("svg title") || {}).textContent || "", 120);
    }
    return t;
  };
  const inView = (el) => { const r = el.getBoundingClientRect(); return r.bottom >= 0 && r.top <= innerHeight; };

  function snapshot(max) {
    max = max || 12000;
    const out = [`Page: ${document.title} — ${location.href}`,
      `Viewport: scroll ${Math.round(scrollY)}/${Math.max(0, document.documentElement.scrollHeight - innerHeight)}px. (offscreen) marks elements outside the viewport.`];
    let len = 0;
    const push = (line) => { out.push(line); len += line.length + 1; };
    const SKIP = /^(SCRIPT|STYLE|NOSCRIPT|TEMPLATE|SVG|HEAD|META|LINK)$/;
    const walk = (node, depth) => {
      if (len > max) return;
      for (const el of node.children) {
        if (SKIP.test(el.tagName) || !visible(el)) continue;
        const ind = "  ".repeat(Math.min(depth, 10));
        const r = role(el);
        if (r) {
          let line = `${ind}- ${r} "${name(el)}" [ref=${refOf(el)}]`;
          if (r === "link") line += ` -> ${clip(el.href, 120)}`;
          if (r === "textbox") line += ` value="${clip(el.value !== undefined ? el.value : el.innerText, 80)}"${document.activeElement === el ? " (focused)" : ""}`;
          if ((r === "checkbox" || r === "radio") && (el.checked || el.getAttribute("aria-checked") === "true")) line += " checked";
          if (r === "combobox" && el.options) line += " options: " + [...el.options].slice(0, 20).map((o) => (o.selected ? "*" : "") + clip(o.text, 40)).join(" | ");
          if (el.disabled) line += " (disabled)";
          if (!inView(el)) line += " (offscreen)";
          push(line);
          if (r !== "clickable") continue;
        }
        const t = el.tagName;
        if (/^H[1-6]$/.test(t)) { push(`${ind}${"#".repeat(+t[1])} ${clip(el.innerText, 200)}`); continue; }
        if (t === "IMG") { const a = name(el); if (a) push(`${ind}- img "${a}"`); continue; }
        if (t === "IFRAME") { push(`${ind}- iframe ${clip(el.src, 100)}`); continue; }
        // Direct text of block-ish elements.
        let own = "";
        for (const c of el.childNodes) {
          if (c.nodeType === 3) own += c.textContent;
          else if (c.nodeType === 1 && !role(c) && getComputedStyle(c).display === "inline") own += c.innerText || "";
          own += " ";
        }
        own = clip(own, 400);
        if (own && getComputedStyle(el).display !== "inline") push(`${ind}${own}`);
        walk(el, depth + (/^(UL|OL|NAV|TABLE|SECTION|ARTICLE|ASIDE|MAIN|HEADER|FOOTER|DIALOG|FORM)$/.test(t) ? 1 : 0));
      }
    };
    if (document.body) walk(document.body, 0);
    let s = out.join("\n");
    if (s.length > max) s = s.slice(0, max) + "\n…(truncated; scroll or use find to see more)";
    return s;
  }

  const el = (ref) => { const e = refs[ref]; if (!e || !e.isConnected) throw new Error(`ref ${ref} is stale; call read_page again`); return e; };
  let clearHighlight = () => {};
  function highlight(element, action) {
    let host;
    let frame;
    let timer;
    const clear = () => {
      try { cancelAnimationFrame(frame); clearTimeout(timer); host?.remove(); } catch {}
    };
    try {
      clearHighlight();
      host = document.createElement("div");
      host.setAttribute("aria-hidden", "true");
      host.style.cssText = "all:initial!important;display:block!important;position:fixed!important;inset:0!important;pointer-events:none!important;z-index:2147483647!important";
      const shadow = host.attachShadow({ mode: "closed" });
      const outline = document.createElement("div");
      outline.style.cssText = "position:absolute;box-sizing:border-box;pointer-events:none;border:2px solid rgba(139,116,255,.95);border-radius:6px;box-shadow:0 0 0 4px rgba(139,116,255,.22)";
      const label = document.createElement("span");
      label.style.cssText = "position:absolute;left:-2px;top:-25px;padding:3px 7px;border-radius:4px;background:#5b43b5;color:white;font:600 11px/16px system-ui,sans-serif;white-space:nowrap";
      label.textContent = `Agent · ${action}`;
      outline.append(label);
      shadow.append(outline);
      document.documentElement.append(host);
      clearHighlight = clear;
      timer = setTimeout(clear, 900);
      if (!matchMedia("(prefers-reduced-motion: reduce)").matches) {
        outline.animate([{ opacity: 1 }, { opacity: 1, offset: 0.8 }, { opacity: 0 }], 900);
      }

      // Follow the target through smooth scrolling and layout changes.
      let lastBounds;
      const track = () => {
        try {
          if (!element.isConnected || !host.isConnected) { clear(); return; }
          const rect = element.getBoundingClientRect();
          const left = Math.max(0, rect.left);
          const top = Math.max(0, rect.top);
          const width = Math.min(innerWidth, rect.right) - left;
          const height = Math.min(innerHeight, rect.bottom) - top;
          const bounds = `${left},${top},${width},${height}`;
          if (bounds !== lastBounds) {
            lastBounds = bounds;
            outline.style.visibility = width > 0 && height > 0 ? "visible" : "hidden";
            outline.style.left = `${left}px`;
            outline.style.top = `${top}px`;
            outline.style.width = `${width}px`;
            outline.style.height = `${height}px`;
            label.style.top = top < 25 ? "0" : "-25px";
          }
          frame = requestAnimationFrame(track);
        } catch { clear(); }
      };
      track();
    } catch { clear(); }
  }
  function click(ref) {
    const e = el(ref);
    e.scrollIntoView({ block: "center", inline: "center" });
    highlight(e, "click");
    const r = e.getBoundingClientRect();
    const opts = { bubbles: true, cancelable: true, view: window, clientX: r.left + r.width / 2, clientY: r.top + r.height / 2, button: 0 };
    for (const t of ["pointerdown", "mousedown", "pointerup", "mouseup"]) e.dispatchEvent(new (t.startsWith("pointer") ? PointerEvent : MouseEvent)(t, opts));
    if (e.focus) e.focus();
    e.click();
    return "clicked";
  }
  function type(ref, text, submit) {
    const e = el(ref);
    e.scrollIntoView({ block: "center" });
    e.focus();
    highlight(e, "type");
    if (e.isContentEditable) {
      e.textContent = text;
    } else {
      const proto = e.tagName === "TEXTAREA" ? HTMLTextAreaElement.prototype : HTMLInputElement.prototype;
      const setter = Object.getOwnPropertyDescriptor(proto, "value").set;
      setter.call(e, text);
    }
    e.dispatchEvent(new Event("input", { bubbles: true }));
    e.dispatchEvent(new Event("change", { bubbles: true }));
    if (submit) {
      const kd = { key: "Enter", code: "Enter", keyCode: 13, which: 13, bubbles: true, cancelable: true };
      const ok = e.dispatchEvent(new KeyboardEvent("keydown", kd));
      e.dispatchEvent(new KeyboardEvent("keyup", kd));
      if (ok && e.form) { if (e.form.requestSubmit) e.form.requestSubmit(); else e.form.submit(); }
    }
    return submit ? "typed and submitted" : "typed";
  }
  function inspect(ref) {
    const e = el(ref);
    const form = e.form || e.closest("form");
    const btn = e.closest("button, input[type=submit], input[type=image]");
    const submits = !!form && !!btn && (btn.tagName !== "BUTTON" || !btn.type || btn.type === "submit");
    return { tag: e.tagName.toLowerCase(), type: (e.type || "").toLowerCase(), password: e.type === "password", submits, label: name(e), host: location.host, textField: role(e) === "textbox" };
  }
  function scroll(dir, ref) {
    if (ref !== undefined && ref !== null) {
      const e = el(ref);
      e.scrollIntoView({ block: "center" });
      highlight(e, "scroll");
    } else if (dir === "top") scrollTo(0, 0);
    else if (dir === "bottom") scrollTo(0, document.documentElement.scrollHeight);
    else scrollBy(0, (dir === "up" ? -1 : 1) * innerHeight * 0.85);
    return `scroll ${Math.round(scrollY)}/${Math.max(0, document.documentElement.scrollHeight - innerHeight)}`;
  }
  function find(text) {
    if (!text) return 0;
    const body = (document.body && document.body.innerText) || "";
    const n = body.toLowerCase().split(text.toLowerCase()).length - 1;
    if (n > 0 && window.find) { getSelection().removeAllRanges(); window.find(text, false, false, true); }
    return n;
  }
  const text = (max) => { max = max || 20000; const t = document.body ? document.body.innerText : ""; return t.length > max ? t.slice(0, max) + "…" : t; };
  window.__ferrite = { v: 2, snapshot, click, type, inspect, scroll, find, text };
  return window.__ferrite;
})()
