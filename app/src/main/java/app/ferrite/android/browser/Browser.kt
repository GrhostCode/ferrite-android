package app.ferrite.android.browser

import android.app.Activity
import android.net.Uri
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
import app.ferrite.android.engine.PagePrompt
import app.ferrite.android.engine.PageState
import app.ferrite.android.engine.TabHost
import app.ferrite.android.engine.WebViewTab
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch

/** Things only the Activity can do (system pickers, permissions, intents). */
interface Platform {
    fun pickFiles(mimeTypes: List<String>, multiple: Boolean, capture: Boolean, result: (List<Uri>?) -> Unit)
    fun requestPermissions(perms: List<String>, result: (Boolean) -> Unit)
    fun download(url: String, userAgent: String?, contentDisposition: String?, mime: String?)
    fun openExternal(url: String): Boolean
    fun toast(text: String)
}

class Tab(val id: Long, engine: String) {
    var engine by mutableStateOf(engine)
    var page: EngineTab? by mutableStateOf(null)
    /** Native page shown instead of the engine ("newtab"), or null for web content. */
    var internal: String? by mutableStateOf("newtab")
    /** Tab that opened this one (popups go back to it when closed). */
    var opener: Long? = null
    /** Title/URL before the engine reports anything (restored tabs). */
    var pendingTitle = ""
    var pendingUrl = ""

    val title: String get() = internal?.let { "New tab" } ?: page?.state?.value?.title?.ifBlank { null } ?: pendingTitle.ifBlank { displayHost(url) }
    val url: String get() = internal?.let { "ferrite://$it" } ?: page?.state?.value?.url?.ifBlank { null } ?: pendingUrl
}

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
            val parent = tabs.firstOrNull { it.page === from }
            val t = Tab(nextId++, from.engine)
            t.opener = parent?.id
            t.internal = null
            val page = createPage(t, from.engine, popup = true)
            t.page = page
            insertAfter(parent, t)
            activate(t.id)
            return page
        }

        override fun closeFromPage(tab: EngineTab) {
            tabs.firstOrNull { it.page === tab }?.let { close(it) }
        }

        override fun download(url: String, userAgent: String?, contentDisposition: String?, mime: String?) =
            platform.download(url, userAgent, contentDisposition, mime)

        override fun pickFiles(mimeTypes: List<String>, multiple: Boolean, capture: Boolean, result: (List<Uri>?) -> Unit) =
            platform.pickFiles(mimeTypes, multiple, capture, result)

        override fun fullscreen(tab: EngineTab, on: Boolean, customView: View?) {
            fullscreen = on
            fullscreenView = if (on) customView else null
        }

        override fun requestAndroidPermissions(perms: List<String>, result: (Boolean) -> Unit) = platform.requestPermissions(perms, result)

        override fun prompt(tab: EngineTab, p: PagePrompt) {
            val t = tabs.firstOrNull { it.page === tab } ?: return
            prompts.add(t.id to p)
        }

        override fun visited(tab: EngineTab, url: String, title: String) {
            library.addHistory(url, title)
            saveSessionSoon()
        }

        override fun openExternal(url: String) = platform.openExternal(url)
        override fun blockAds() = settings.value.blockAds
        override fun desktopMode() = settings.value.desktopMode
        override fun contextMenu(tab: EngineTab, linkUrl: String?, imageUrl: String?, linkText: String?) {
            contextMenu = ContextMenuReq(linkUrl, imageUrl, linkText)
        }
    }

    private fun createPage(t: Tab, engine: String, popup: Boolean = false): EngineTab {
        val p: EngineTab = if (engine == "firefox") GeckoTab(activity, t.id, host) else WebViewTab(pageContext(), t.id, host)
        // Mirror page state changes into Compose and history titles.
        scope.launch {
            var lastTitle = ""
            p.state.collect { st: PageState ->
                tick++
                if (st.title.isNotBlank() && st.title != lastTitle) {
                    lastTitle = st.title
                    library.updateTitle(st.url, st.title)
                }
            }
        }
        return p
    }

    /** Pages match Ferrite's theme: light themes get light pages, dark themes dark ones. */
    var darkPages = true
    private fun pageContext(): android.content.Context =
        android.view.ContextThemeWrapper(activity, if (darkPages) app.ferrite.android.R.style.Theme_Ferrite_PageDark else app.ferrite.android.R.style.Theme_Ferrite_PageLight)

    /** Theme changed light <-> dark: recreate Chromium tabs so their pages follow (Gecko switches live). */
    fun applyPageTheme(dark: Boolean) {
        if (dark == darkPages) return
        darkPages = dark
        Gecko.setDark(dark)
        tabs.filter { it.engine == "chromium" && it.page != null }.forEach { t ->
            val url = t.page!!.state.value.url
            t.page!!.destroy()
            t.page = null
            if (t.id == activeId && url.isNotBlank()) {
                t.page = createPage(t, "chromium").also { it.setActive(true); it.load(url) }
            } else if (url.isNotBlank()) {
                t.pendingUrl = url
            }
        }
        tick++
    }

    val canReopen: Boolean get() = closed.isNotEmpty()

    private fun insertAfter(parent: Tab?, t: Tab) {
        val i = parent?.let { tabs.indexOf(it) } ?: -1
        if (i >= 0) tabs.add(i + 1, t) else tabs.add(t)
    }

    // ---- tabs ----

    fun restoreOrStart(initialUrl: String?) {
        if (settings.value.restoreSession) {
            val (saved, active) = library.loadSession()
            saved.forEach { s ->
                val t = Tab(nextId++, s.engine)
                if (s.url.startsWith("ferrite://")) t.internal = "newtab" else {
                    t.internal = null
                    t.pendingUrl = s.url
                    t.pendingTitle = s.title
                }
                tabs.add(t)
            }
            if (tabs.isNotEmpty()) activate(tabs[active.coerceIn(0, tabs.size - 1)].id)
        }
        if (initialUrl != null) newTab(initialUrl)
        else if (tabs.isEmpty()) newTab(null)
    }

    fun newTab(input: String?, activate: Boolean = true): Tab {
        val t = Tab(nextId++, settings.value.engine)
        tabs.add(t)
        if (activate) activate(t.id)
        val target = input ?: settings.value.homepage
        if (target.isNotBlank() && target != "ferrite://newtab") navigate(t, target)
        saveSessionSoon()
        return t
    }

    fun activate(id: Long) {
        val prev = active
        activeId = id
        prev?.page?.setActive(false)
        val t = active ?: return
        // Restored tabs load lazily, when first shown.
        if (t.page == null && t.internal == null && t.pendingUrl.isNotBlank()) {
            val url = t.pendingUrl
            t.page = createPage(t, t.engine)
            t.page!!.load(url)
        }
        t.page?.setActive(true)
        saveSessionSoon()
    }

    fun close(t: Tab) {
        val i = tabs.indexOf(t)
        if (i < 0) return
        if (t.internal == null && t.url.isNotBlank()) closed.addLast(SavedTab(t.url, t.title, t.engine))
        if (closed.size > 25) closed.removeFirst()
        tabs.removeAt(i)
        prompts.removeAll { it.first == t.id }
        t.page?.destroy()
        t.page = null
        if (tabs.isEmpty()) newTab(null)
        else if (activeId == t.id) {
            val opener = t.opener?.let { o -> tabs.firstOrNull { it.id == o } }
            activate((opener ?: tabs[(i - 1).coerceAtLeast(0)]).id)
        }
        saveSessionSoon()
    }

    fun closeAll() {
        tabs.toList().forEach { it.page?.destroy() }
        tabs.clear()
        prompts.clear()
        newTab(null)
    }

    fun reopenClosed(): Boolean {
        val s = closed.removeLastOrNull() ?: return false
        val t = Tab(nextId++, s.engine)
        tabs.add(t)
        activate(t.id)
        navigate(t, s.url, engine = s.engine)
        return true
    }

    // ---- navigation ----

    fun navigate(t: Tab, input: String, engine: String? = null) {
        val url = resolveInput(input, settings.value.search)
        if (url.startsWith("ferrite://")) {
            t.internal = url.removePrefix("ferrite://").ifBlank { "newtab" }
            t.page?.stop()
            tick++
            saveSessionSoon()
            return
        }
        val want = engine ?: if (t.page == null) settings.value.engineFor(url) else t.engine
        if (t.page != null && want != t.engine) {
            t.page?.destroy()
            t.page = null
        }
        t.engine = want
        t.internal = null
        val page = t.page ?: createPage(t, want).also { t.page = it }
        if (t.id == activeId) page.setActive(true)
        page.load(url)
        tick++
    }

    fun switchEngine(t: Tab) {
        val url = t.url
        val other = if (t.engine == "firefox") "chromium" else "firefox"
        t.page?.destroy()
        t.page = null
        t.engine = other
        if (t.internal == null && url.isNotBlank()) {
            t.page = createPage(t, other)
            if (t.id == activeId) t.page!!.setActive(true)
            t.page!!.load(url)
        }
        tick++
        saveSessionSoon()
    }

    fun setDesktopMode(on: Boolean) {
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
        val list = tabs.map { SavedTab(it.url.ifBlank { "ferrite://newtab" }, it.title, it.engine) }
        library.saveSession(list, tabs.indexOfFirst { it.id == activeId }.coerceAtLeast(0))
    }

    fun answerPrompt(p: Pair<Long, PagePrompt>) { prompts.remove(p) }

    // ---- agent ----

    override fun tabs(): List<TabInfo> = tabs.map { TabInfo(it.id, it.title, it.url, it.id == activeId) }

    override suspend fun openTab(url: String): Long {
        val t = newTab(url)
        t.page?.awaitLoaded()
        return t.id
    }

    override suspend fun navigate(tab: Long?, input: String) {
        val t = (tab?.let { id -> tabs.firstOrNull { it.id == id } } ?: active) ?: throw IllegalStateException("No such tab")
        navigate(t, input)
        t.page?.awaitLoaded()
    }

    override fun page(tab: Long?): EngineTab? {
        val t = (tab?.let { id -> tabs.firstOrNull { it.id == id } } ?: active) ?: return null
        if (t.page == null && t.id == activeId && t.pendingUrl.isNotBlank()) activate(t.id)
        return t.page
    }

    override fun closeTab(id: Long) {
        tabs.firstOrNull { it.id == id }?.let { close(it) }
    }

    override suspend fun confirm(title: String, detail: String): Boolean {
        val d = CompletableDeferred<Boolean>()
        confirm = ConfirmReq(title, detail, d)
        return try { d.await() } finally { confirm = null }
    }

    fun destroy() {
        saveSessionNow()
        tabs.forEach { it.page?.destroy() }
    }
}
