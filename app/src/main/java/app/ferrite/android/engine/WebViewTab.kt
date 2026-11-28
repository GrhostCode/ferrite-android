package app.ferrite.android.engine

import android.annotation.SuppressLint
import android.content.Context
import android.graphics.Bitmap
import android.net.Uri
import android.os.Message
import android.view.View
import android.webkit.CookieManager
import android.webkit.GeolocationPermissions
import android.webkit.JsPromptResult
import android.webkit.JsResult
import android.webkit.PermissionRequest
import android.webkit.ValueCallback
import android.webkit.WebChromeClient
import android.webkit.WebResourceRequest
import android.webkit.WebResourceResponse
import android.webkit.WebSettings
import android.webkit.WebView
import android.webkit.WebViewClient
import kotlinx.coroutines.suspendCancellableCoroutine
import org.json.JSONArray
import org.json.JSONObject
import org.json.JSONTokener
import kotlin.coroutines.resume

/** A tab rendered by Android System WebView (Chromium). */
@SuppressLint("SetJavaScriptEnabled")
class WebViewTab(
    context: Context,
    id: Long,
    host: TabHost,
    /** Set when this tab is the target of a page's window.open. */
    popupFor: Message? = null,
) : EngineTab(id, "chromium", host) {

    private val web = WebView(context)
    override val view: View get() = web
    private var mobileUa: String = ""
    private var customView: View? = null
    private var customCallback: WebChromeClient.CustomViewCallback? = null

    init {
        val s = web.settings
        s.javaScriptEnabled = true
        s.domStorageEnabled = true
        s.loadWithOverviewMode = true
        s.useWideViewPort = true
        s.builtInZoomControls = true
        s.displayZoomControls = false
        s.setSupportZoom(true)
        s.setSupportMultipleWindows(true)
        s.javaScriptCanOpenWindowsAutomatically = false
        s.mediaPlaybackRequiresUserGesture = true
        s.mixedContentMode = WebSettings.MIXED_CONTENT_COMPATIBILITY_MODE
        s.setGeolocationEnabled(true)
        mobileUa = s.userAgentString
        if (host.desktopMode()) applyDesktopMode(true)
        CookieManager.getInstance().setAcceptThirdPartyCookies(web, true)
        web.isFocusable = true
        web.isFocusableInTouchMode = true

        web.webViewClient = object : WebViewClient() {
            override fun shouldOverrideUrlLoading(view: WebView, request: WebResourceRequest): Boolean {
                val u = request.url.toString()
                val scheme = request.url.scheme?.lowercase() ?: return false
                if (scheme == "http" || scheme == "https" || scheme == "about" || scheme == "data" || scheme == "blob" || scheme == "javascript") return false
                return host.openExternal(u) || true
            }

            override fun shouldInterceptRequest(view: WebView, request: WebResourceRequest): WebResourceResponse? {
                if (!request.isForMainFrame && host.blockAds() && AdBlock.blocked(request.url.host)) {
                    return WebResourceResponse("text/plain", "utf-8", null)
                }
                return null
            }

            override fun onPageStarted(view: WebView, url: String, favicon: Bitmap?) {
                update { it.copy(url = url, loading = true, progress = 0.05f, secure = url.startsWith("https:"), findMatches = -1) }
            }

            override fun onPageFinished(view: WebView, url: String) {
                update { it.copy(url = url, loading = false, progress = 1f, canBack = web.canGoBack(), canForward = web.canGoForward()) }
                host.visited(this@WebViewTab, url, web.title ?: "")
            }

            override fun doUpdateVisitedHistory(view: WebView, url: String, isReload: Boolean) {
                update { it.copy(url = url, canBack = web.canGoBack(), canForward = web.canGoForward(), secure = url.startsWith("https:")) }
            }
        }

        web.webChromeClient = object : WebChromeClient() {
            override fun onProgressChanged(view: WebView, newProgress: Int) {
                update { it.copy(progress = newProgress / 100f, loading = newProgress < 100) }
            }

            override fun onReceivedTitle(view: WebView, title: String?) {
                update { it.copy(title = title ?: "") }
            }

            override fun onCreateWindow(view: WebView, isDialog: Boolean, isUserGesture: Boolean, resultMsg: Message): Boolean {
                val target = host.openPopup(this@WebViewTab, null) as? WebViewTab ?: return false
                val transport = resultMsg.obj as? WebView.WebViewTransport ?: return false
                transport.webView = target.web
                resultMsg.sendToTarget()
                return true
            }

            override fun onCloseWindow(window: WebView) {
                host.closeFromPage(this@WebViewTab)
            }

            override fun onShowFileChooser(view: WebView, callback: ValueCallback<Array<Uri>>, params: FileChooserParams): Boolean {
                val types = params.acceptTypes.flatMap { it.split(',') }.map { it.trim() }.filter { it.isNotEmpty() }
                host.pickFiles(types, params.mode == FileChooserParams.MODE_OPEN_MULTIPLE, params.isCaptureEnabled) { uris ->
                    callback.onReceiveValue(uris?.toTypedArray())
                }
                return true
            }

            override fun onShowCustomView(view: View, callback: CustomViewCallback) {
                customView = view
                customCallback = callback
                host.fullscreen(this@WebViewTab, true, view)
            }

            override fun onHideCustomView() {
                customView = null
                customCallback = null
                host.fullscreen(this@WebViewTab, false, null)
            }

            override fun onPermissionRequest(request: PermissionRequest) {
                val wanted = request.resources.toList()
                val android = buildList {
                    if (PermissionRequest.RESOURCE_VIDEO_CAPTURE in wanted) add(android.Manifest.permission.CAMERA)
                    if (PermissionRequest.RESOURCE_AUDIO_CAPTURE in wanted) add(android.Manifest.permission.RECORD_AUDIO)
                }
                val what = buildList {
                    if (PermissionRequest.RESOURCE_VIDEO_CAPTURE in wanted) add("camera")
                    if (PermissionRequest.RESOURCE_AUDIO_CAPTURE in wanted) add("microphone")
                    if (PermissionRequest.RESOURCE_PROTECTED_MEDIA_ID in wanted) add("protected media")
                }.joinToString(" and ").ifEmpty { "device access" }
                val origin = request.origin.host ?: request.origin.toString()
                host.prompt(this@WebViewTab, PagePrompt.Permission(origin, what) { ok ->
                    if (!ok) request.deny()
                    else if (android.isEmpty()) request.grant(request.resources)
                    else host.requestAndroidPermissions(android) { granted -> if (granted) request.grant(request.resources) else request.deny() }
                })
            }

            override fun onGeolocationPermissionsShowPrompt(origin: String, callback: GeolocationPermissions.Callback) {
                val h = Uri.parse(origin).host ?: origin
                host.prompt(this@WebViewTab, PagePrompt.Permission(h, "location") { ok ->
                    if (!ok) callback.invoke(origin, false, false)
                    else host.requestAndroidPermissions(listOf(android.Manifest.permission.ACCESS_FINE_LOCATION, android.Manifest.permission.ACCESS_COARSE_LOCATION)) { g ->
                        callback.invoke(origin, g, false)
                    }
                })
            }

            override fun onJsAlert(view: WebView, url: String, message: String, result: JsResult): Boolean {
                host.prompt(this@WebViewTab, PagePrompt.Alert(hostOf(url), message) { result.confirm() })
                return true
            }

            override fun onJsConfirm(view: WebView, url: String, message: String, result: JsResult): Boolean {
                host.prompt(this@WebViewTab, PagePrompt.Confirm(hostOf(url), message) { if (it) result.confirm() else result.cancel() })
                return true
            }

            override fun onJsPrompt(view: WebView, url: String, message: String, defaultValue: String?, result: JsPromptResult): Boolean {
                host.prompt(this@WebViewTab, PagePrompt.TextInput(hostOf(url), message, defaultValue ?: "") { if (it == null) result.cancel() else result.confirm(it) })
                return true
            }
        }

        web.setDownloadListener { url, userAgent, contentDisposition, mimetype, _ ->
            host.download(url, userAgent, contentDisposition, mimetype)
        }
        web.setOnLongClickListener {
            val r = web.hitTestResult
            when (r.type) {
                WebView.HitTestResult.SRC_ANCHOR_TYPE -> { host.contextMenu(this, r.extra, null, null); true }
                WebView.HitTestResult.IMAGE_TYPE -> { host.contextMenu(this, null, r.extra, null); true }
                WebView.HitTestResult.SRC_IMAGE_ANCHOR_TYPE -> {
                    // extra is the image; ask WebView for the link around it.
                    val msg = android.os.Handler(android.os.Looper.getMainLooper()).obtainMessage()
                    web.requestFocusNodeHref(msg)
                    host.contextMenu(this, msg.data.getString("url"), r.extra, msg.data.getString("title"))
                    true
                }
                else -> false
            }
        }
        web.setFindListener { active, count, _ ->
            update { it.copy(findMatches = count, findIndex = if (count == 0) 0 else active + 1) }
        }
    }

    private fun hostOf(url: String) = Uri.parse(url).host ?: url

    override fun load(url: String) {
        update { it.copy(url = url, loading = true, progress = 0.05f) }
        web.loadUrl(url)
    }

    override fun back() { if (web.canGoBack()) web.goBack() }
    override fun forward() { if (web.canGoForward()) web.goForward() }

    override fun reload(hard: Boolean) {
        if (hard) web.clearCache(false)
        web.reload()
    }

    override fun stop() = web.stopLoading()

    override fun find(query: String, forward: Boolean) {
        if (query.isEmpty()) { clearFind(); return }
        if (_state.value.findMatches >= 0 && lastFind == query) web.findNext(forward) else web.findAllAsync(query)
        lastFind = query
    }
    private var lastFind = ""

    override fun clearFind() {
        lastFind = ""
        web.clearMatches()
        update { it.copy(findMatches = -1, findIndex = 0) }
    }

    override fun setActive(active: Boolean) {
        if (active) web.onResume() else web.onPause()
    }

    override fun applyDesktopMode(on: Boolean) {
        web.settings.userAgentString = if (on) DESKTOP_UA else mobileUa
    }

    override fun destroy() {
        web.stopLoading()
        (web.parent as? android.view.ViewGroup)?.removeView(web)
        web.destroy()
    }

    override suspend fun agent(op: String, args: JSONArray): AgentResult {
        val src = pageAgentSource(web.context)
        val js = """(function(){try{const f=$src
;const r=f[${JSONObject.quote(op)}].apply(null,${args});return JSON.stringify({ok:r===undefined?null:r});}catch(e){return JSON.stringify({err:String((e&&e.message)||e)});}})()"""
        val raw = suspendCancellableCoroutine { cont -> web.evaluateJavascript(js) { cont.resume(it) } }
        return decodeAgentResult(raw)
    }
}

/** evaluateJavascript hands back the JSON encoding of the returned string. */
internal fun decodeAgentResult(raw: String?): AgentResult {
    if (raw == null || raw == "null") return AgentResult.Err("page did not answer (still loading, or scripts are blocked here)")
    return runCatching {
        val inner = JSONTokener(raw).nextValue() as String
        val o = JSONObject(inner)
        if (o.has("err")) AgentResult.Err(o.getString("err")) else AgentResult.Ok(o.opt("ok").takeUnless { it == JSONObject.NULL })
    }.getOrElse { AgentResult.Err("bad page reply: ${it.message}") }
}

@Volatile private var agentSrc: String? = null

fun pageAgentSource(context: Context): String =
    agentSrc ?: context.assets.open("ext/page_agent.js").bufferedReader().use { it.readText() }.also { agentSrc = it }
