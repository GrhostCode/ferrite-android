# AGENTS.md — Ferrite for Android

Guide for AI coding agents (Claude Code, Codex, others). Keep it current: any change to architecture,
commands, file layout, settings schema or conventions updates this file in the same change.

Desktop Ferrite lives in `~/Projects/ferrite` (Rust). This app trails it on purpose: port features
every few desktop releases rather than keeping both in lockstep.

## What it is

Native Android browser (Kotlin + Jetpack Compose, minSdk 26, compileSdk 37.2, targetSdk 36). Each tab is
an `EngineTab`: `WebViewTab` (Chromium, Android System WebView) or `GeckoTab` (GeckoView). The UI is all
Compose; engine views are embedded with `AndroidView`.

## Commands

```bash
export JAVA_HOME=$(mise where java@21) ANDROID_HOME=$HOME/.local/share/android-sdk
export GRADLE_OPTS=-Djava.io.tmpdir=$HOME/.cache/ferrite-android-tmp   # /tmp has a small quota here
./gradlew assembleDebug testDebugUnitTest
./gradlew assembleRelease                 # needs ~/.local/share/ferrite/android/signing.properties
./scripts/release.sh X.Y.Z [notes.md]     # bump, build, verify, commit, tag, push, gh release (APK assets)
```

Release assets must be named `ferrite-<abi>.apk` (`arm64-v8a`, `x86_64`). The updater picks the one for
`Build.SUPPORTED_ABIS`. `versionCode` = major*10000 + minor*100 + patch, from `ferrite.version` in gradle.properties.

**Signing key:** `~/.local/share/ferrite/android/release.jks`, password in the Secret Service
(`secret-tool lookup service ferrite-android user signing`). Never commit it. If it's lost, installed apps
can't update; users would have to uninstall and lose their data.

## Testing on the emulator (headless, never on the user's screen)

```bash
$ANDROID_HOME/emulator/emulator -avd ferrite-test -no-window -no-audio -gpu swiftshader_indirect -no-snapshot-save &
adb install -r app/build/outputs/apk/debug/app-x86_64-debug.apk
adb shell am start -n app.ferrite.android.debug/app.ferrite.android.MainActivity
adb exec-out screencap -p > shot.png
```

Debug builds are debuggable, so `adb shell run-as app.ferrite.android.debug` can read and write
`files/config.json`. For agent tests, point the agent at a fake OpenAI-compatible server on the host
(`http://10.0.2.2:PORT/v1` from the emulator). Fit checks: `adb shell wm size 720x1440; adb shell wm density 360`
(320 dp wide) plus `adb shell settings put system font_scale 1.3` (and 2.0). Reset afterwards.

## Layout

| Path | Role |
|---|---|
| `FerriteApp.kt` | Application: settings, library, secrets, ad-block list, starts the updater (main process only; Gecko has child processes) |
| `MainActivity.kt` | Compose host and `Platform` impl: file pickers, permissions, DownloadManager, external intents, auto-install on `onStop` |
| `browser/Browser.kt` | Tabs, navigation, engine switching, session save/restore, private tab sets, popups, page prompts and `AgentBrowser` access |
| `browser/Urls.kt` | Omnibox input → URL (same rules as desktop), host display, search engines |
| `engine/EngineTab.kt` | `EngineTab` base, `TabHost` callbacks, `PagePrompt`, `AdBlock` |
| `browser/Markdown.kt`, `engine/MarkdownSurface.kt` | Markdown intent/URL matching, document loading, CommonMark rendering and a script-free reader |
| `privacy/PrivateIdentity.kt`, `privacy/PrivacyNetwork.kt` | Temporary engine profiles, tracking parameter removal, Tor bootstrap and process-wide engine routes |
| `engine/WebCookies.kt` | Normal WebView cookie acceptance and debounced flushes, with a synchronous flush in `onStop` |
| `engine/WebViewTab.kt` | WebView tab. Agent calls run `assets/ext/page_agent.js` via `evaluateJavascript` |
| `engine/GeckoTab.kt`, `engine/Gecko.kt` | GeckoView tab and the single `GeckoRuntime`. Agent calls go through the built-in extension `assets/ext/` (content script `bridge.js` ↔ native port "ferrite"); `background.js` blocks ad hosts via webRequest (port "ferrite-bg" toggles it) |
| `agent/Agent.kt`, `agent/Provider.kt` | Tool loop and provider wire formats (ported from desktop `crates/agent`). Browser tools only, no local tools |
| `data/Settings.kt` | Settings ↔ `filesDir/config.json` (unknown keys preserved) |
| `data/Secrets.kt` | API keys, AES-GCM with an Android Keystore key, in `secrets` SharedPreferences (excluded from backup) |
| `data/Library.kt` | history.json, bookmarks.json, session.json |
| `update/Updater.kt`, `update/InstallReceiver.kt` | GitHub Releases updater: download, same-signature + higher-versionCode check, PackageInstaller session (silent once self-installed) |
| `ui/*` | Compose screens: BrowserScreen (toolbar, page, find, dialogs, update banner), Menu, TabSwitcher, AgentPanel, SettingsScreen, LibraryScreens, ThemesScreen, NewTab, PrivatePage, MarkdownPage, Theme, Common |

Shared with desktop (copy over when desktop changes them): `assets/themes.json`, `assets/ext/page_agent.js`,
`assets/ext/blocklist.txt`.

## Settings (`filesDir/config.json`)

```json
{"engine": "chromium", "theme": "chromium-dark", "search": "https://duckduckgo.com/?q=%s",
 "homepage": "ferrite://newtab", "block_ads": true, "restore_session": true, "toolbar_bottom": true,
 "desktop_mode": false, "engine_rules": [{"pattern": "youtube.com", "engine": "firefox"}],
 "agent": {"provider": "anthropic", "model": "claude-opus-5-5", "base_url": "", "max_turns": 40},
 "privacy": {"random_engine": true, "tor": false, "agent": false},
 "updates": {"auto_check": true, "auto_install": true}}
```

App updates keep `filesDir`, SharedPreferences and Keystore keys (same package + same signing key), so
nothing here needs migrating on update. Add new keys with defaults; never rename existing ones.

## Updater

- PackageInstaller confirmation stays pending until Android returns a final result. If Ferrite resumes
  without a result for two minutes, offer a retry using the verified APK in the update cache.
- The `updater` preferences retain the last install result and its Android diagnostics. Settings shows
  the result and links to the GitHub release. Use `adb logcat -s FerriteUpdater` for every status broadcast.

## Privacy mode

- The menu and tab switcher open a separate violet private tab set. Normal tabs are parked, with Firefox
  views unloaded while shared Gecko privacy preferences are active and Chromium views unloaded when
  Tor is selected.
  Firefox and WebView navigation state are kept in memory for restoration where the engines provide it.
  Filter history and title updates at the engine callback boundary. Save only parked normal tabs to
  `session.json` and leave private tabs out of the closed-tab stack. Users can explicitly save bookmarks.
  Private downloads are disabled because Android DownloadManager would create a durable record.
- Normal Firefox uses standard protection and Total Cookie Protection. The Ferrite blocklist in both
  engines exempts `google.com`, `youtube.com` and their subdomains for Google sign-in. Both Android
  engines block the `www.facebook.com/tr` pixel by path. Blocklisted subresources return HTTP 403
  in WebView and are canceled by the Firefox extension. Normal WebView service worker requests use
  the same rules. The setting controls the Ferrite blocklist in normal tabs, and private tabs always
  use it. Normal Firefox waits for blocklist extension setup on the first load when blocking is
  enabled. The extension must be enabled in private Firefox before private navigation starts.
  Normal WebView tabs, including popups, accept third-party cookies. Normal cookie jars are
  engine-specific and survive app updates and switching engines.
- Each identity uses a Gecko private context and, when supported, a named `private-*` WebView profile.
  Tor requires Firefox for every private tab. With Tor off, private Chromium requires multi-profile,
  document-start scripts and browsing-data deletion. Firefox is the fallback. Android WebView may refuse to
  delete an in-use profile even after views close. Wipe that profile with WebStorageCompat and delete the
  profile at the next process start. Private WebView service workers have network loads disabled. Keep
  WebView profiles and Tor state out of Android backup.
- Firefox uses native Resist Fingerprinting, strict ETP and built-in GPC in Privacy mode. GeckoView
  preferences set UTC and US English through RFP and the requested locale, disable WebRTC and device
  exposure APIs, and restrict cross-site referrers. GeckoView 160 handles canvas access through RFP
  targets for prompting and blocking extraction before user input.
- `private_shield.js` installs at document start in every matching frame of a private WebView. It
  masks JavaScript timezone, languages, phone dimensions, hardware and GPU properties, adds
  identity-seeded canvas and audio noise, and hides device enumeration and WebRTC in page scripts.
  The script cannot change native WebView or worker behavior. CSS layout, legacy local-time date
  parsing, and other platform surfaces can still expose device details. Chromium requests a fixed
  `Accept-Language` through profile headers where supported and on explicit app loads. WebView can
  keep a native header on a collision and has no reliable app-wide cross-site referrer policy.
  WebView's request callback sees the first URL of a redirect chain.
- The Tor toolbar pill shows bootstrap progress. Browser navigation waits for an established circuit
  and confirmation that the Firefox SOCKS route is installed. Use GeckoView 160's
  `GeckoPreferenceController` on the in-memory default preference branch for shared privacy and Tor
  settings. Restore the original defaults before reopening normal tabs. Route changes and
  **New identity** discard private tabs. Tor receives NEWNYM for a connected identity, subject to Tor's
  circuit timing. The daemon comes from Guardian Project's Maven repository.
- Tor applies to private page loads and remote Markdown reads. App-level calls such as updates and
  opted-in model requests use their own connections. Android provides no OS-level network isolation
  here, so verify Firefox HTTP egress, DNS and stopped-proxy behavior before release.

## Markdown

- MainActivity handles Android VIEW intents for `content://` and `file://` with Markdown MIME types or
  matching extensions. Remote `.md` and `.markdown` paths open in the reader, except on the main
  GitHub, GitLab, Codeberg and Bitbucket hosts. The optional `markdown` flag in saved normal tabs
  remembers explicit MIME opens.
- CommonMark 0.32.0 renders tables, strikethrough and task lists. The reader escapes embedded HTML and
  disables script and subresource loading. Links open new tabs in the current browsing mode. On devices
  without private WebView profiles the private reader uses Android formatted text.
- Remote reads omit browser cookies and use an explicit SOCKS connection when Tor is selected.
  Legacy file URIs require an accessible shared-storage path. Some content providers give temporary
  grants that expire when reopening a document after app restart.

### Test the release build, on ARM

Release builds are shrunk by R8, which can break libraries that use JNI (tor-android crashed with
NoSuchFieldError until it got keep rules in app/proguard-rules.pro). Before publishing, install the release
`app-arm64-v8a-release.apk` on the emulator with `adb install --abi arm64-v8a` (the x86_64 image runs ARM through
translation, like the user's phone) and exercise Tor, both engines and the agent.

## UI rules (the user cares a lot about these)

- Nothing may overflow the screen or need sideways scrolling. Every screen must work at 320 dp wide with 130%
  and 200% text. Check with screenshots after UI changes.
- Text in buttons wraps (`PillButton`) or the layout grows. Don't clip or cut labels. Ellipsis is only for
  inherently unbounded content (page titles, URLs in lists). The omnibox host shrinks to fit (`TextAutoSize`)
  before it ellipsizes.
- Touch targets at least 44–48 dp. Rows use `heightIn(min = …)`, never fixed heights for text.
- Grids are `Adaptive` with minimum cells scaled by `fontScale` where labels sit under icons.
- Colors come from the active `FTheme` (`LocalTheme.current`), never hard-coded.

## Conventions

- No new dependencies without a reason in the commit message. Networking is `HttpURLConnection` + `org.json`.
- Page content is untrusted. Agent results from pages are wrapped in `<untrusted_page_content>`. Form submits
  and password fields need `AgentBrowser.confirm`.
- Never log or store API keys outside `Secrets`. Never put secrets in URLs.
- After every change: unit tests pass → build → install on the emulator when UI changed → commit. Releases go
  out with `scripts/release.sh` when the user wants the phone updated.
