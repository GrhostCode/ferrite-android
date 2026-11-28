# Ferrite for Android

The Android version of [Ferrite](https://github.com/GrhostCode), an agent-first browser. It's a native
Kotlin / Jetpack Compose app (not a web wrapper), with two real page engines you can switch per tab:

- **Chromium**: Android System WebView (the default)
- **Firefox**: GeckoView, Mozilla's engine

## Features

- Tabs with session restore, a tab grid, and a reopen-closed-tab stack
- An address bar at the bottom (or top) with history and bookmark suggestions
- Per-site engine rules, e.g. always open youtube.com in Firefox
- Ad and tracker blocking with Ferrite's own blocklist in both engines, plus Firefox's standard tracking protection and Total Cookie Protection in regular tabs
- Bookmarks, history, downloads, find in page, desktop-site mode, share, and link/image long-press menus
- File uploads (including the camera), fullscreen video, and page permission prompts (camera, mic, location)
- **Privacy mode** with temporary engine profiles, tracking-parameter cleanup, optional Tor, and a fresh identity on demand
- A theme-matched **Markdown reader** for Android files and direct Markdown links, with tables, strikethrough, and task lists
- All 63 desktop Ferrite themes
- **Built-in agent** using your own API key (Anthropic, OpenAI, an OpenAI-compatible endpoint, or Ollama on your network). It can read pages, click, type, scroll, and open and close tabs. It asks before submitting forms or typing into password fields, and page content is always treated as untrusted.
- **Self-updating**: checks this repo's GitHub Releases, downloads the APK for your phone's CPU, checks that it's signed with the same key, and installs it. After the first update you confirm, later updates install silently while Ferrite is in the background. Settings, tabs, history, bookmarks and API keys survive updates.

## Privacy mode

Open **Privacy mode** from the menu or tab switcher. Ferrite parks your regular tabs and opens a
separate set, with purple browser controls and a mask in the toolbar. Leaving erases private site data
and brings back your regular tabs. Private visits stay out of history and session restore. You can save
a bookmark explicitly. Downloads are unavailable in this mode.

Use the Tor pill to route private browsing through the Tor network. Private pages wait for a connection.
Changing the route or choosing **New identity** closes the current private tabs. Under **Settings → Privacy**,
you can choose whether new private tabs pick an engine at random and whether the agent can use them.
Agent access is off by default. If enabled, the agent may send page content to your configured provider.

Private Chromium depends on the installed Android System WebView. Ferrite uses Firefox when the
required private profile or proxy features are unavailable. Fingerprint protection varies by engine,
and WebView uses the device timezone. Tor covers Ferrite's private page traffic and Markdown reads.
Updates and model requests use their own network connections.

## Markdown

Open a `.md` or `.markdown` document from Android's **Open with** chooser, or enter the URL of a raw
Markdown file in the address bar. Code-hosting pages on GitHub, GitLab, Codeberg, and Bitbucket still
open as websites. The reader displays the source name or URL and opens links in new tabs. Embedded
HTML is escaped and remote images are blocked. Android controls which apps can access shared files.

## Install

Download `ferrite-arm64-v8a.apk` from the [latest release](https://github.com/GrhostCode/ferrite-android/releases/latest)
and open it. Android will ask you to allow installs from your browser or file manager. After that, Ferrite updates itself.

## Build

Needs JDK 21 and the Android SDK (platform 37.2, build-tools 36+).

```bash
./gradlew assembleDebug          # debug APKs (package app.ferrite.android.debug, installs beside the release)
./gradlew testDebugUnitTest      # unit tests
./scripts/make-keystore.sh       # one time: release signing key (keep a backup!)
./scripts/release.sh 0.2.0       # build, sign, tag, push, and publish a GitHub release
```

## Not yet

- Claude Code / Codex / other CLI agents through a server you own (planned: connect over SSH with a pairing code)
- Voice, music controls, workflow recording, the command palette, split view and tab groups from desktop Ferrite
- Gecko downloads don't carry cookies, so a download that needs a login may fail in the Firefox engine
- No iOS version
