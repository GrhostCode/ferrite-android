package app.ferrite.android.engine

import android.net.Uri
import android.view.View
import android.webkit.ServiceWorkerClient
import android.webkit.ServiceWorkerController
import android.webkit.WebResourceRequest
import android.webkit.WebResourceResponse
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.withTimeoutOrNull
import org.json.JSONArray
import java.io.ByteArrayInputStream

data class PageState(
    val url: String = "",
    val title: String = "",
    val progress: Float = 0f,
    val loading: Boolean = false,
    val canBack: Boolean = false,
    val canForward: Boolean = false,
    val secure: Boolean = false,
    val findMatches: Int = -1,
    val findIndex: Int = 0,
)

/** Result of a page-agent call: the value (String/Number/Boolean/JSONObject/null) or an error. */
sealed interface AgentResult {
    data class Ok(val value: Any?) : AgentResult
    data class Err(val message: String) : AgentResult
}

/** Dialogs pages ask for (alert/confirm/prompt/select/permissions), shown by the UI. */
sealed interface PagePrompt {
    val host: String
    data class Alert(override val host: String, val message: String, val done: () -> Unit) : PagePrompt
    data class Confirm(override val host: String, val message: String, val result: (Boolean) -> Unit) : PagePrompt
    data class TextInput(override val host: String, val message: String, val default: String, val result: (String?) -> Unit) : PagePrompt
    data class Choice(override val host: String, val items: List<ChoiceItem>, val multiple: Boolean, val result: (List<String>?) -> Unit) : PagePrompt
    data class Permission(override val host: String, val what: String, val result: (Boolean) -> Unit) : PagePrompt
}

data class ChoiceItem(val id: String, val label: String, val selected: Boolean, val enabled: Boolean, val separator: Boolean = false, val group: Boolean = false)

/** What engine tabs need from the browser around them. */
interface TabHost {
    /** A page opened a new window (target=_blank / window.open). Returns the new tab's engine tab, already created. */
    fun openPopup(from: EngineTab, url: String?): EngineTab?
    fun closeFromPage(tab: EngineTab)
    /** Handle a top-level GET that belongs in an internal viewer. */
    fun openDocument(from: EngineTab, url: String): Boolean
    fun download(tab: EngineTab, url: String, userAgent: String?, contentDisposition: String?, mime: String?)
    fun pickFiles(tab: EngineTab, mimeTypes: List<String>, multiple: Boolean, capture: Boolean, result: (List<Uri>?) -> Unit)
    fun fullscreen(tab: EngineTab, on: Boolean, customView: View? = null)
    fun requestAndroidPermissions(perms: List<String>, result: (Boolean) -> Unit)
    fun prompt(tab: EngineTab, p: PagePrompt)
    fun visited(tab: EngineTab, url: String, title: String)
    /** intent:, mailto:, tel:, market: … Returns true if handled outside the browser. */
    fun openExternal(from: EngineTab, url: String): Boolean
    fun blockAds(): Boolean
    fun desktopMode(): Boolean
    /** Long-press on a link or image. */
    fun contextMenu(tab: EngineTab, linkUrl: String?, imageUrl: String?, linkText: String?)
}

abstract class EngineTab(val id: Long, val engine: String, protected val host: TabHost) {
    @Volatile var parked = false
        private set

    fun park() {
        parked = true
        stop()
        setActive(false)
    }

    fun unpark() { parked = false }

    protected val _state = MutableStateFlow(PageState())
    val state: StateFlow<PageState> = _state

    abstract val view: View
    abstract fun load(url: String)
    abstract fun back()
    abstract fun forward()
    abstract fun reload(hard: Boolean = false)
    abstract fun stop()
    abstract fun find(query: String, forward: Boolean = true)
    abstract fun clearFind()
    abstract fun setActive(active: Boolean)
    abstract fun applyDesktopMode(on: Boolean)
    abstract fun destroy()

    /** Run a function of the page agent (page_agent.js): snapshot, click, type, inspect, scroll, find, text. */
    abstract suspend fun agent(op: String, args: JSONArray = JSONArray()): AgentResult

    /** Wait until the current load finishes (or the timeout passes). */
    suspend fun awaitLoaded(timeoutMs: Long = 20_000) {
        kotlinx.coroutines.delay(250)
        withTimeoutOrNull(timeoutMs) { state.first { !it.loading } }
    }

    protected fun update(f: (PageState) -> PageState) {
        _state.value = f(_state.value)
    }
}

const val DESKTOP_UA = "Mozilla/5.0 (X11; Linux x86_64) AppleWebKit/537.36 (KHTML, like Gecko) Chrome/142.0.0.0 Safari/537.36"

/** Hosts of the ad/tracker blocklist (same list as desktop Ferrite). */
object AdBlock {
    @Volatile private var hosts: Set<String> = emptySet()
    private var workerClientInstalled = false

    fun load(context: android.content.Context) {
        if (hosts.isNotEmpty()) return
        hosts = runCatching {
            context.assets.open("ext/blocklist.txt").bufferedReader().use { it.readLines() }
                .map { it.trim().lowercase() }
                .filter { it.isNotEmpty() && !it.startsWith("#") }
                .toSet()
        }.getOrDefault(emptySet())
    }

    fun installNormalWorkerClient(enabled: () -> Boolean) {
        if (workerClientInstalled) return
        ServiceWorkerController.getInstance().setServiceWorkerClient(object : ServiceWorkerClient() {
            override fun shouldInterceptRequest(request: WebResourceRequest): WebResourceResponse? =
                if (enabled() && blocked(request.url.host, request.url.path)) forbidden() else null
        })
        workerClientInstalled = true
    }

    fun forbidden() = WebResourceResponse(
        "text/plain", "UTF-8", 403, "Forbidden",
        mapOf("Cache-Control" to "no-store"), ByteArrayInputStream(ByteArray(0)),
    )

    fun blocked(host: String?, path: String?): Boolean {
        var h = host?.lowercase()?.trimEnd('.') ?: return false
        if (h == "www.facebook.com" && (path == "/tr" || path?.startsWith("/tr/") == true)) return true
        if (h == "google.com" || h.endsWith(".google.com") ||
            h == "youtube.com" || h.endsWith(".youtube.com")) return false
        while (true) {
            if (h in hosts) return true
            val i = h.indexOf('.')
            if (i < 0) return false
            h = h.substring(i + 1)
        }
    }
}
