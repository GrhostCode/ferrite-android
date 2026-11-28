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
| `browser/Browser.kt` | Tabs, navigation, engine switching, session save/restore, popups, page prompts; implements `AgentBrowser` |
| `browser/Urls.kt` | Omnibox input → URL (same rules as desktop), host display, search engines |
| `engine/EngineTab.kt` | `EngineTab` base, `TabHost` callbacks, `PagePrompt`, `AdBlock` |
| `engine/WebViewTab.kt` | WebView tab. Agent calls run `assets/ext/page_agent.js` via `evaluateJavascript` |
| `engine/GeckoTab.kt`, `engine/Gecko.kt` | GeckoView tab and the single `GeckoRuntime`. Agent calls go through the built-in extension `assets/ext/` (content script `bridge.js` ↔ native port "ferrite"); `background.js` blocks ad hosts via webRequest (port "ferrite-bg" toggles it) |
| `agent/Agent.kt`, `agent/Provider.kt` | Tool loop and provider wire formats (ported from desktop `crates/agent`). Browser tools only, no local tools |
| `data/Settings.kt` | Settings ↔ `filesDir/config.json` (unknown keys preserved) |
| `data/Secrets.kt` | API keys, AES-GCM with an Android Keystore key, in `secrets` SharedPreferences (excluded from backup) |
| `data/Library.kt` | history.json, bookmarks.json, session.json |
| `update/Updater.kt`, `update/InstallReceiver.kt` | GitHub Releases updater: download, same-signature + higher-versionCode check, PackageInstaller session (silent once self-installed) |
| `ui/*` | Compose screens: BrowserScreen (toolbar, page, find, dialogs, update banner), Menu, TabSwitcher, AgentPanel, SettingsScreen, LibraryScreens, ThemesScreen, NewTab, Theme, Common |

Shared with desktop (copy over when desktop changes them): `assets/themes.json`, `assets/ext/page_agent.js`,
`assets/ext/blocklist.txt`.

## Settings (`filesDir/config.json`)

```json
{"engine": "chromium", "theme": "chromium-dark", "search": "https://duckduckgo.com/?q=%s",
 "homepage": "ferrite://newtab", "block_ads": true, "restore_session": true, "toolbar_bottom": true,
 "desktop_mode": false, "engine_rules": [{"pattern": "youtube.com", "engine": "firefox"}],
 "agent": {"provider": "anthropic", "model": "claude-opus-5-5", "base_url": "", "max_turns": 40},
 "updates": {"auto_check": true, "auto_install": true}}
```

App updates keep `filesDir`, SharedPreferences and Keystore keys (same package + same signing key), so
nothing here needs migrating on update. Add new keys with defaults; never rename existing ones.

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
