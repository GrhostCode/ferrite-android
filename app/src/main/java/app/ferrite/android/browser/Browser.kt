package app.ferrite.android.browser

import android.app.Activity
import android.net.Uri
import android.os.Bundle
import android.view.View
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateListOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import app.ferrite.android.agent.AgentBrowser
import app.ferrite.android.agent.TabInfo
import app.ferrite.android.data.Library
import app.ferrite.android.data.SavedTab
import app.ferrite.android.data.SettingsStore
import app.ferrite.android.data.engineFor
import app.ferrite.android.engine.EngineTab
import app.ferrite.android.engine.Gecko
import app.ferrite.android.engine.GeckoTab
import app.ferrite.android.engine.MarkdownSurface
import app.ferrite.android.engine.PagePrompt
import app.ferrite.android.engine.PageState
import app.ferrite.android.engine.TabHost
import app.ferrite.android.engine.WebViewTab
import app.ferrite.android.privacy.PrivateIdentity
import app.ferrite.android.privacy.PrivateTor
import app.ferrite.android.privacy.PrivacyNetwork
import app.ferrite.android.privacy.TorStatus
import app.ferrite.android.privacy.stripTracking
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.TimeoutCancellationException
import kotlinx.coroutines.cancel
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeout
import org.mozilla.geckoview.GeckoSession

/** Things only the Activity can do (system pickers, permissions, intents). */
interface Platform {
    fun pickFiles(mimeTypes: List<String>, multiple: Boolean, capture: Boolean, allowCamera: Boolean, result: (List<Uri>?) -> Unit)
    fun requestPermissions(perms: List<String>, result: (Boolean) -> Unit)
    fun download(url: String, userAgent: String?, contentDisposition: String?, mime: String?)
    fun openExternal(url: String): Boolean
    fun toast(text: String)
}

class Tab(val id: Long, engine: String) {
    var engine by mutableStateOf(engine)
    var page: EngineTab? by mutableStateOf(null)
    var internal: String? by mutableStateOf("newtab")
    var markdown by mutableStateOf<MarkdownPage?>(null)
        internal set
    var opener: Long? = null
    var pendingTitle = ""
    var pendingUrl = ""
    internal var pageJob: Job? = null
    internal var markdownJob: Job? = null
    internal var markdownSurface: MarkdownSurface? = null
    internal var webState: Bundle? = null
    internal var geckoState: GeckoSession.SessionState? = null

    val title: String get() = markdown?.let { it.document?.name ?: markdownName(it.url) }
        ?: internal?.let { if (it == "private") "Private tab" else "New tab" }
        ?: page?.state?.value?.title?.ifBlank { null } ?: pendingTitle.ifBlank { displayHost(url) }
    val url: String get() = markdown?.url ?: internal?.let { "ferrite://$it" }
        ?: page?.state?.value?.url?.ifBlank { null } ?: pendingUrl
}

data class MarkdownPage(val url: String, val document: MarkdownDocument? = null, val failed: Boolean = false)

data class ContextMenuReq(val link: String?, val image: String?, val text: String?)
data class ConfirmReq(val title: String, val detail: String, val result: CompletableDeferred<Boolean>)

class Browser(
    private val activity: Activity,
    val settings: SettingsStore,
    val library: Library,
    private val platform: Platform,
) : AgentBrowser {
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Main)
    val tabs = mutableStateListOf<Tab>()
    var activeId by mutableStateOf(-1L)
        private set
    private var nextId = 1L
    private val closed = ArrayDeque<SavedTab>()
    private var parkedTabs: List<Tab> = emptyList()
    private var parkedActive = -1L
    var privateMode by mutableStateOf(false)
        private set
    var privateReady by mutableStateOf(false)
        private set
    var leavingPrivacy by mutableStateOf(false)
        private set
    var torStatus by mutableStateOf<TorStatus>(TorStatus.Off)
        private set
    var privacyError by mutableStateOf<String?>(null)
        private set
    private var identity: PrivateIdentity? = null
    private var tor: PrivateTor? = null
    private var torPort: Int? = null
    private var routeJob: Job? = null
    private val profileWipes = mutableListOf<CompletableDeferred<Unit>>()
    private var startup: Job? = null
    var restoringConnection by mutableStateOf(false)
        private set
    var restoreFailed by mutableStateOf(false)
        private set
    private val queued = linkedMapOf<Tab, Pair<String, Boolean>>()
    var onBrowsingBoundary: (Boolean) -> Unit = {}

    val agentAllowed: Boolean get() = !privateMode || settings.value.privacyAgent
    val canUsePrivateChromium: Boolean get() = PrivateIdentity.supportsChromium(settings.value.privacyTor)
    val privateWebProfile: String? get() = identity?.takeIf { canUsePrivateChromium }?.webProfile()

    // UI state the screens observe.
    val prompts = mutableStateListOf<Pair<Long, PagePrompt>>()
    var contextMenu by mutableStateOf<ContextMenuReq?>(null)
    var confirm by mutableStateOf<ConfirmReq?>(null)
    var fullscreen by mutableStateOf(false)
    var fullscreenView by mutableStateOf<View?>(null)
    /** Omnibox editing state (shared by the toolbar and the suggestion list). */
    var editing by mutableStateOf(false)
    var suggestQuery by mutableStateOf("")
    fun requestCloseEditing() { editing = false; suggestQuery = "" }

    /** Bumped on every page-state change so Compose re-reads tab titles/urls. */
    var tick by mutableStateOf(0)
        private set

    val active: Tab? get() = tabs.firstOrNull { it.id == activeId }

    private val host = object : TabHost {
        override fun openPopup(from: EngineTab, url: String?): EngineTab? {
            val parent = tabFor(from) ?: return null
            if (privateMode && !privateReady) return null
            val t = Tab(nextId++, from.engine)
            t.opener = parent.id
            t.internal = null
            t.pendingUrl = url?.let { if (privateMode) stripTracking(it) else it }.orEmpty()
            val page = createPage(t, from.engine, popup = true) ?: return null
            t.page = page
            insertAfter(parent, t)
            activate(t.id)
            return page
        }

        override fun closeFromPage(tab: EngineTab) {
            tabFor(tab)?.let { close(it) }
        }

        override fun openDocument(from: EngineTab, url: String): Boolean {
            val parent = tabFor(from) ?: return false
            if (!isMarkdownUrl(url)) return false
            scope.launch {
                if (tabFor(from) !== parent) return@launch
                val t = Tab(nextId++, parent.engine)
                t.opener = parent.id
                insertAfter(parent, t)
                activate(t.id)
                navigate(t, url)
            }
            return true
        }

        override fun download(tab: EngineTab, url: String, userAgent: String?, contentDisposition: String?, mime: String?) {
            if (tabFor(tab) == null) return
            if (privateMode) platform.toast("Downloads are unavailable in Privacy mode")
            else platform.download(url, userAgent, contentDisposition, mime)
        }

        override fun pickFiles(tab: EngineTab, mimeTypes: List<String>, multiple: Boolean, capture: Boolean, result: (List<Uri>?) -> Unit) {
            if (tabFor(tab) == null) {
                result(null)
                return
            }
            platform.pickFiles(mimeTypes, multiple, capture && !privateMode, allowCamera = !privateMode) { uris ->
                if (tabFor(tab) != null) result(uris)
            }
        }

        override fun fullscreen(tab: EngineTab, on: Boolean, customView: View?) {
            if (tabFor(tab)?.id != activeId) return
            fullscreen = on
            fullscreenView = if (on) customView else null
        }

        override fun requestAndroidPermissions(perms: List<String>, result: (Boolean) -> Unit) = platform.requestPermissions(perms, result)

        override fun prompt(tab: EngineTab, p: PagePrompt) {
            val t = tabFor(tab)
            if (t == null) dismiss(p) else prompts.add(t.id to p)
        }

        override fun visited(tab: EngineTab, url: String, title: String) {
            if (privateMode || tabFor(tab) == null) return
            library.addHistory(url, title)
            saveSessionSoon()
        }

        override fun openExternal(from: EngineTab, url: String) = !privateMode && tabFor(from) != null && platform.openExternal(url)
        override fun blockAds() = settings.value.blockAds
        override fun desktopMode() = settings.value.desktopMode
        override fun contextMenu(tab: EngineTab, linkUrl: String?, imageUrl: String?, linkText: String?) {
            if (tabFor(tab)?.id == activeId) contextMenu = ContextMenuReq(linkUrl, imageUrl, linkText)
        }
    }

    private fun tabFor(page: EngineTab) = tabs.firstOrNull { it.page === page && !page.parked }

    private fun createPage(t: Tab, engine: String, popup: Boolean = false): EngineTab? {
        if (privateMode && !privateReady) return null
        val privateIdentity = identity
        val page = if (engine == "firefox" || (privateMode && !canUsePrivateChromium)) {
            if (popup && engine != "firefox") return null
            t.engine = "firefox"
            GeckoTab(activity, t.id, host, privateIdentity, popup)
        } else try {
            WebViewTab(pageContext(), t.id, host, privateIdentity)
        } catch (e: Exception) {
            if (privateIdentity == null) throw e
            if (popup) return null
            t.engine = "firefox"
            GeckoTab(activity, t.id, host, privateIdentity)
        }
        t.pageJob = scope.launch {
            var lastTitle = ""
            page.state.collect { st: PageState ->
                tick++
                if (!privateMode && tabFor(page) != null && st.title.isNotBlank() && st.title != lastTitle) {
                    lastTitle = st.title
                    library.updateTitle(st.url, st.title)
                }
            }
        }
        return page
    }

    private fun destroyPage(t: Tab) {
        t.pageJob?.cancel()
        t.pageJob = null
        val page = t.page
        t.page = null
        page?.destroy()
    }

    private fun parkNormalPages(unloadChromium: Boolean) {
        for (tab in parkedTabs) {
            tab.markdownSurface?.close()
            tab.markdownSurface = null
            val page = tab.page ?: continue
            page.park()
            if (page is GeckoTab || unloadChromium) {
                if (tab.internal == null) {
                    tab.pendingUrl = tab.url
                    tab.pendingTitle = tab.title
                    tab.webState = (page as? WebViewTab)?.save()
                    tab.geckoState = (page as? GeckoTab)?.savedState
                }
                destroyPage(tab)
            }
        }
    }

    /** Pages match Ferrite's theme: light themes get light pages, dark themes dark ones. */
    var darkPages = true
    private fun pageContext(): android.content.Context =
        android.view.ContextThemeWrapper(activity, if (darkPages) app.ferrite.android.R.style.Theme_Ferrite_PageDark else app.ferrite.android.R.style.Theme_Ferrite_PageLight)

    /** Theme changed light <-> dark: recreate Chromium tabs so their pages follow. */
    fun applyPageTheme(dark: Boolean) {
        if (dark == darkPages) return
        darkPages = dark
        Gecko.setDark(dark)
        if (privateMode) return
        tabs.filter { it.engine == "chromium" && it.page != null }.forEach { tab ->
            if (tab.internal == null) {
                tab.pendingUrl = tab.url
                tab.pendingTitle = tab.title
                tab.webState = (tab.page as? WebViewTab)?.save()
            }
            destroyPage(tab)
        }
        active?.let { activate(it.id) }
        tick++
    }

    val canReopen: Boolean get() = !privateMode && closed.isNotEmpty()

    private fun insertAfter(parent: Tab?, t: Tab) {
        val i = parent?.let { tabs.indexOf(it) } ?: -1
        if (i >= 0) tabs.add(i + 1, t) else tabs.add(t)
    }

    // ---- tabs ----

    fun restoreOrStart(initialUrl: String?, markdown: Boolean = false) {
        val cleanup = PrivacyNetwork.activityCleanup
        if (cleanup == null) restoreTabs(initialUrl, markdown)
        else {
            restoringConnection = true
            restoreFailed = false
            startup = scope.launch {
                restoreAfterCleanup(cleanup, initialUrl, markdown)
            }
        }
    }

    private suspend fun restoreAfterCleanup(cleanup: Job, initialUrl: String?, markdown: Boolean) {
        cleanup.join()
        try {
            withTimeout(15_000) { PrivacyNetwork.clear() }
            PrivacyNetwork.activityCleanup = null
            restoreTabs(initialUrl, markdown)
            restoringConnection = false
        } catch (e: TimeoutCancellationException) {
            restoreFailed = true
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            restoreFailed = true
        }
    }

    fun openIntent(url: String, markdown: Boolean) {
        val pending = startup
        if (pending?.isCompleted == false) scope.launch {
            pending.join()
            if (PrivacyNetwork.activityCleanup == null) newTab(url, markdown = markdown)
        } else if (PrivacyNetwork.activityCleanup == null) newTab(url, markdown = markdown)
    }

    private fun restoreTabs(initialUrl: String?, markdown: Boolean) {
        if (settings.value.restoreSession) {
            val (saved, active) = library.loadSession()
            saved.forEach { s ->
                val t = Tab(nextId++, s.engine)
                if (s.url.startsWith("ferrite://")) t.internal = "newtab" else {
                    t.internal = null
                    t.pendingUrl = s.url
                    t.pendingTitle = s.title
                    if (s.markdown) t.markdown = MarkdownPage(s.url)
                }
                tabs.add(t)
            }
            if (tabs.isNotEmpty()) activate(tabs[active.coerceIn(0, tabs.size - 1)].id)
        }
        if (initialUrl != null) newTab(initialUrl, markdown = markdown)
        else if (tabs.isEmpty()) newTab(null)
    }

    fun newTab(input: String?, activate: Boolean = true, markdown: Boolean = false): Tab {
        val s = settings.value
        val engine = identity?.engine(s.engine, s.privacyRandomEngine, s.privacyTor)
            ?: if (privateMode) "firefox" else s.engine
        val t = Tab(nextId++, engine)
        if (privateMode) t.internal = "private"
        tabs.add(t)
        if (activate) activate(t.id)
        val target = input ?: if (privateMode) "" else s.homepage
        if (target.isNotBlank() && target != "ferrite://newtab") navigate(t, target, markdown = markdown)
        saveSessionSoon()
        return t
    }

    fun activate(id: Long) {
        val prev = active
        activeId = id
        prev?.page?.setActive(false)
        val t = active ?: return
        // Restored tabs load lazily, when first shown.
        if (t.page == null && t.markdown == null && t.internal == null && t.pendingUrl.isNotBlank()) {
            val url = t.pendingUrl
            if (isMarkdownUrl(url)) openMarkdown(t, url)
            else {
                val page = createPage(t, t.engine)?.also { t.page = it }
                val webState = t.webState
                val geckoState = t.geckoState
                t.webState = null
                t.geckoState = null
                when {
                    webState != null && page is WebViewTab && page.restore(webState, url) -> Unit
                    geckoState != null && page is GeckoTab -> page.restore(geckoState, url)
                    else -> page?.load(url)
                }
            }
        }
        val reader = t.markdown
        if (reader != null && reader.document == null && !reader.failed && t.markdownJob == null) {
            openMarkdown(t, reader.url)
        }
        t.page?.unpark()
        t.page?.setActive(true)
        saveSessionSoon()
    }

    fun close(t: Tab) {
        val i = tabs.indexOf(t)
        if (i < 0) return
        if (!privateMode && t.internal == null && t.url.isNotBlank()) closed.addLast(SavedTab(t.url, t.title, t.engine, t.markdown != null))
        if (closed.size > 25) closed.removeFirst()
        tabs.removeAt(i)
        clearPrompts(t.id)
        queued.remove(t)
        clearMarkdown(t)
        destroyPage(t)
        if (tabs.isEmpty()) newTab(null)
        else if (activeId == t.id) {
            val opener = t.opener?.let { o -> tabs.firstOrNull { it.id == o } }
            activate((opener ?: tabs[(i - 1).coerceAtLeast(0)]).id)
        }
        saveSessionSoon()
    }

    fun closeAll() {
        clearTabs()
        newTab(null)
    }

    fun reopenClosed(): Boolean {
        if (privateMode) return false
        val s = closed.removeLastOrNull() ?: return false
        val t = Tab(nextId++, s.engine)
        tabs.add(t)
        activate(t.id)
        navigate(t, s.url, engine = s.engine, markdown = s.markdown)
        return true
    }

    // ---- navigation ----

    fun navigate(t: Tab, input: String, engine: String? = null, markdown: Boolean = false) {
        if (t !in tabs || leavingPrivacy) return
        val cleaned = input.trim()
        val resolved = if (markdown || isMarkdownUrl(cleaned)) cleaned else resolveInput(cleaned, settings.value.search)
        val url = if (privateMode) stripTracking(resolved) else resolved
        if (url.startsWith("ferrite://")) {
            queued.remove(t)
            clearMarkdown(t)
            t.internal = if (privateMode) "private" else "newtab"
            t.page?.stop()
            tick++
            saveSessionSoon()
            return
        }
        if (privateMode && !privateReady) {
            queued[t] = url to markdown
            return
        }
        if (markdown || isMarkdownUrl(url)) {
            openMarkdown(t, url)
            return
        }
        if (privateMode && url != "about:blank" && Uri.parse(url).scheme?.lowercase() !in setOf("http", "https", "data")) return
        val requested = engine ?: if (privateMode || t.page != null) t.engine else settings.value.engineFor(url)
        val want = if (privateMode && !canUsePrivateChromium) "firefox" else requested
        clearMarkdown(t)
        if (want != t.engine) destroyPage(t)
        t.engine = want
        t.internal = null
        t.pendingUrl = url
        t.pendingTitle = ""
        t.webState = null
        t.geckoState = null
        val page = t.page ?: createPage(t, want)?.also { t.page = it } ?: return
        if (t.id == activeId) page.setActive(true)
        page.load(url)
        tick++
    }

    private fun clearMarkdown(tab: Tab) {
        tab.markdownJob?.cancel()
        tab.markdownJob = null
        tab.markdown = null
        tab.markdownSurface?.close()
        tab.markdownSurface = null
    }

    fun openMarkdownLink(parent: Tab, url: String) {
        if (parent !in tabs || parent.markdown == null || (privateMode && !privateReady)) return
        if (Uri.parse(url).scheme !in setOf("http", "https") && !isMarkdownUrl(url)) return
        newTab(url).opener = parent.id
    }

    private fun openMarkdown(tab: Tab, url: String) {
        clearMarkdown(tab)
        destroyPage(tab)
        tab.internal = null
        tab.pendingUrl = url
        tab.pendingTitle = ""
        tab.markdown = MarkdownPage(url)
        val inPrivate = privateMode
        val port = if (inPrivate && settings.value.privacyTor) checkNotNull(torPort) else null
        tab.markdownJob = scope.launch {
            try {
                val document = withTimeout(60_000) { readMarkdown(activity, url, inPrivate, port) }
                tab.markdown = MarkdownPage(url, document)
                if (!inPrivate) library.addHistory(url, document.name)
            } catch (e: TimeoutCancellationException) {
                tab.markdown = MarkdownPage(url, failed = true)
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                tab.markdown = MarkdownPage(url, failed = true)
            }
            saveSessionSoon()
        }
        saveSessionSoon()
    }

    fun switchEngine(t: Tab) {
        if (t.markdown != null || (privateMode && !canUsePrivateChromium)) return
        val url = t.url
        val other = if (t.engine == "firefox") "chromium" else "firefox"
        if (t.internal == null && url.isNotBlank()) navigate(t, url, engine = other) else {
            destroyPage(t)
            t.engine = other
        }
        tick++
        saveSessionSoon()
    }

    fun setDesktopMode(on: Boolean) {
        if (privateMode) return
        settings.update { it.copy(desktopMode = on) }
        tabs.forEach { it.page?.applyDesktopMode(on) }
        active?.page?.reload()
    }

    fun applyBlockAds(on: Boolean) {
        settings.update { it.copy(blockAds = on) }
        Gecko.setBlockAds(on)
    }

    /** System back: page history, then the opener tab. Returns false when there's nowhere to go. */
    fun back(): Boolean {
        val t = active ?: return false
        val st = t.page?.state?.value
        if (t.internal == null && st?.canBack == true) {
            t.page?.back()
            return true
        }
        if (t.internal != null && t.page != null && t.page!!.state.value.url.isNotBlank()) {
            // Leaving the new-tab page back to what this tab showed before.
            t.internal = null
            tick++
            return true
        }
        val opener = t.opener?.let { o -> tabs.firstOrNull { it.id == o } }
        if (opener != null) {
            close(t)
            return true
        }
        return false
    }

    // ---- session ----

    private var saveJob: Job? = null
    fun saveSessionSoon() {
        saveJob?.cancel()
        saveJob = scope.launch {
            delay(1500)
            saveSessionNow()
        }
    }

    fun saveSessionNow() {
        val source = if (privateMode) parkedTabs else tabs
        val selected = if (privateMode) parkedActive else activeId
        if (source.isEmpty()) return
        val list = source.map { SavedTab(it.url.ifBlank { "ferrite://newtab" }, it.title, it.engine, it.markdown != null) }
        library.saveSession(list, source.indexOfFirst { it.id == selected }.coerceAtLeast(0))
    }

    fun answerPrompt(p: Pair<Long, PagePrompt>) { prompts.remove(p) }

    // ---- private browsing ----

    fun togglePrivacy() {
        if (PrivacyNetwork.activityCleanup != null) return
        if (privateMode) leavePrivacy() else enterPrivacy()
    }

    private fun enterPrivacy() {
        saveSessionNow()
        parkedTabs = tabs.toList()
        parkedActive = activeId
        privateMode = true
        parkNormalPages(unloadChromium = settings.value.privacyTor)
        // Readers use native fetchers, so cancel any requests before switching routes.
        parkedTabs.filter { it.markdownJob?.isActive == true }.forEach { tab ->
            tab.markdownJob?.cancel()
            tab.markdownJob = null
        }
        tabs.clear()
        activeId = -1L
        startIdentity()
    }

    fun setTor(on: Boolean) {
        if (settings.value.privacyTor == on || leavingPrivacy) return
        settings.update { it.copy(privacyTor = on) }
        if (!privateMode) return
        if (on) parkNormalPages(unloadChromium = true)
        startIdentity()
    }

    fun setPrivateAgent(on: Boolean) {
        settings.update { it.copy(privacyAgent = on) }
        if (privateMode && !on) onBrowsingBoundary(true)
    }

    fun newIdentity() {
        if (privateMode && !leavingPrivacy) startIdentity(rotateTor = true)
    }

    private fun startIdentity(rotateTor: Boolean = false) {
        val wantsTor = settings.value.privacyTor
        val rotate = rotateTor && torStatus == TorStatus.Ready
        val previous = routeJob
        previous?.cancel()
        privateReady = false
        torPort = null
        privacyError = null
        resetBrowserUi()
        discardIdentity()
        identity = PrivateIdentity()
        newTab(null)
        torStatus = if (wantsTor) TorStatus.Connecting(0) else TorStatus.Off
        routeJob = scope.launch {
            previous?.join()
            try {
                withContext(NonCancellable) {
                    withTimeout(15_000) {
                        awaitProfileWipes()
                        if (!rotate) PrivacyNetwork.clear()
                    }
                }
                if (!wantsTor || !rotate) {
                    tor?.close()
                    tor = null
                }
                val daemon = if (wantsTor) tor ?: PrivateTor(activity, ::torDisconnected).also { tor = it } else null
                val port = daemon?.connect { torStatus = TorStatus.Connecting(it) }
                if (rotate) daemon?.newIdentity()
                withContext(NonCancellable) {
                    withTimeout(15_000) { PrivacyNetwork.prepare(activity, port) }
                }
                if (daemon != null && torStatus == TorStatus.Failed) return@launch
                torPort = port
                privateReady = true
                torStatus = if (wantsTor) TorStatus.Ready else TorStatus.Off
                val pending = queued.toMap()
                queued.clear()
                pending.forEach { (tab, request) -> navigate(tab, request.first, markdown = request.second) }
                daemon?.monitor()
            } catch (e: TimeoutCancellationException) {
                privateSetupFailed(wantsTor)
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                android.util.Log.w("Ferrite", "Could not configure private browsing", e)
                privateSetupFailed(wantsTor)
            }
        }
    }

    private fun privateSetupFailed(wantsTor: Boolean) {
        privateReady = false
        torPort = null
        if (wantsTor) torStatus = TorStatus.Failed
        privacyError = if (wantsTor) "Tor is unavailable. Private pages are offline." else "Privacy setup failed. Private pages are offline."
        tor?.close()
        tor = null
    }

    private fun torDisconnected() {
        if (!privateMode || leavingPrivacy || !settings.value.privacyTor) return
        privateSetupFailed(wantsTor = true)
        resetBrowserUi()
        discardIdentity()
        identity = PrivateIdentity()
        newTab(null)
    }

    private fun leavePrivacy() {
        if (leavingPrivacy) return
        leavingPrivacy = true
        privateReady = false
        torPort = null
        resetBrowserUi()
        discardIdentity()
        newTab(null)
        val previous = routeJob
        previous?.cancel()
        routeJob = scope.launch {
            previous?.join()
            try {
                withContext(NonCancellable) {
                    withTimeout(15_000) {
                        awaitProfileWipes()
                        PrivacyNetwork.clear()
                    }
                }
            } catch (e: TimeoutCancellationException) {
                privacyError = "Could not restore the normal connection. Try leaving Privacy mode again."
                leavingPrivacy = false
                return@launch
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                privacyError = "Could not restore the normal connection. Try leaving Privacy mode again."
                leavingPrivacy = false
                return@launch
            }
            tor?.close()
            tor = null
            tabs.clear()
            tabs.addAll(parkedTabs)
            tabs.forEach { it.page?.unpark() }
            parkedTabs = emptyList()
            privateMode = false
            onBrowsingBoundary(false)
            leavingPrivacy = false
            torStatus = TorStatus.Off
            privacyError = null
            if (tabs.isEmpty()) newTab(null) else activate(parkedActive)
        }
    }

    private fun discardIdentity() {
        clearTabs()
        identity?.let {
            Gecko.clearPrivateContext(it.id)
            it.destroy()?.let(profileWipes::add)
        }
        identity = null
    }

    private suspend fun awaitProfileWipes() {
        val wipes = profileWipes.toList()
        for (wipe in wipes) {
            try {
                wipe.await()
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                android.util.Log.w("Ferrite", "Private WebView cleanup deferred to the next startup", e)
            }
            profileWipes.remove(wipe)
        }
    }

    private fun clearTabs() {
        clearPrompts()
        queued.clear()
        val closing = tabs.toList()
        tabs.clear()
        closing.forEach {
            clearMarkdown(it)
            destroyPage(it)
        }
    }

    private fun resetBrowserUi() {
        requestCloseEditing()
        fullscreen = false
        fullscreenView = null
        contextMenu = null
        confirm?.result?.complete(false)
        confirm = null
        onBrowsingBoundary(privateMode)
    }

    private fun clearPrompts(id: Long? = null) {
        val closing = prompts.filter { id == null || it.first == id }
        prompts.removeAll(closing.toSet())
        closing.forEach { dismiss(it.second) }
    }

    private fun dismiss(prompt: PagePrompt) {
        when (prompt) {
            is PagePrompt.Alert -> prompt.done()
            is PagePrompt.Confirm -> prompt.result(false)
            is PagePrompt.TextInput -> prompt.result(null)
            is PagePrompt.Choice -> prompt.result(null)
            is PagePrompt.Permission -> prompt.result(false)
        }
    }

    // ---- agent ----

    private fun requireAgentAccess() {
        check(!restoringConnection) { "Restoring the normal connection" }
        check(agentAllowed) { "Agent access to private tabs is off" }
        check(!privateMode || privateReady) { "Private pages are offline" }
    }

    override fun tabs(): List<TabInfo> {
        requireAgentAccess()
        return tabs.map { TabInfo(it.id, it.title, it.url, it.id == activeId) }
    }

    override suspend fun openTab(url: String): Long {
        requireAgentAccess()
        val t = newTab(url)
        t.page?.awaitLoaded()
        return t.id
    }

    override suspend fun navigate(tab: Long?, input: String) {
        requireAgentAccess()
        val t = (if (tab == null) active else tabs.firstOrNull { it.id == tab }) ?: error("No such tab")
        navigate(t, input)
        t.page?.awaitLoaded()
    }

    override fun page(tab: Long?): EngineTab? {
        requireAgentAccess()
        val t = (if (tab == null) active else tabs.firstOrNull { it.id == tab }) ?: return null
        if (t.page == null && t.id == activeId && t.pendingUrl.isNotBlank()) activate(t.id)
        return t.page
    }

    override fun closeTab(id: Long) {
        requireAgentAccess()
        tabs.firstOrNull { it.id == id }?.let { close(it) }
    }

    override suspend fun confirm(title: String, detail: String): Boolean {
        requireAgentAccess()
        val d = CompletableDeferred<Boolean>()
        confirm = ConfirmReq(title, detail, d)
        return try { d.await() } finally { if (confirm?.result === d) confirm = null }
    }

    fun destroy() {
        saveSessionNow()
        resetBrowserUi()
        if (privateMode) discardIdentity() else clearTabs()
        parkedTabs.forEach {
            clearMarkdown(it)
            destroyPage(it)
        }
        val previous = routeJob
        val daemon = tor
        scope.cancel()
        if (privateMode) PrivacyNetwork.activityCleanup = CoroutineScope(Dispatchers.Main).launch {
            previous?.join()
            try {
                withTimeout(15_000) {
                    awaitProfileWipes()
                    PrivacyNetwork.clear()
                }
            } catch (e: Exception) {
                android.util.Log.w("Ferrite", "Could not clear private connection during Activity teardown", e)
            } finally {
                daemon?.close()
            }
        }
    }
}
