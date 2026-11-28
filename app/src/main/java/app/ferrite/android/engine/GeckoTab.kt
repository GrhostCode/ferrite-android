package app.ferrite.android.engine

import android.content.Context
import android.net.Uri
import android.view.View
import app.ferrite.android.privacy.PrivateIdentity
import app.ferrite.android.privacy.stripTracking
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.withTimeoutOrNull
import org.json.JSONArray
import org.json.JSONObject
import org.mozilla.geckoview.AllowOrDeny
import org.mozilla.geckoview.GeckoResult
import org.mozilla.geckoview.GeckoSession
import org.mozilla.geckoview.GeckoSession.PermissionDelegate
import org.mozilla.geckoview.GeckoSession.PromptDelegate
import org.mozilla.geckoview.GeckoSessionSettings
import org.mozilla.geckoview.GeckoView
import org.mozilla.geckoview.WebExtension
import org.mozilla.geckoview.WebResponse
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.atomic.AtomicLong

/** A tab rendered by GeckoView (Firefox's engine). */
class GeckoTab(
    context: Context,
    id: Long,
    host: TabHost,
    private val identity: PrivateIdentity? = null,
    popup: Boolean = false,
) : EngineTab(id, "firefox", host) {

    private val geckoView = GeckoView(context)
    override val view: View get() = geckoView
    val session = GeckoSession(settings(identity == null && host.desktopMode()))
    private var destroyed = false
    private var waitingForBlocker = identity == null
    private var pendingLoad: (() -> Unit)? = null
    var savedState: GeckoSession.SessionState? = null
        private set

    private var port: WebExtension.Port? = null
    private var portWaiters = mutableListOf<CompletableDeferred<WebExtension.Port>>()
    private val pending = ConcurrentHashMap<Long, CompletableDeferred<AgentResult>>()
    private val seq = AtomicLong(1)
    private var lastFind = ""

    private fun settings(desktop: Boolean) = GeckoSessionSettings.Builder()
        .useTrackingProtection(true)
        .userAgentMode(if (desktop) GeckoSessionSettings.USER_AGENT_MODE_DESKTOP else GeckoSessionSettings.USER_AGENT_MODE_MOBILE)
        .viewportMode(if (desktop) GeckoSessionSettings.VIEWPORT_MODE_DESKTOP else GeckoSessionSettings.VIEWPORT_MODE_MOBILE)
        .suspendMediaWhenInactive(identity != null)
        .apply { if (identity != null) usePrivateMode(true).contextId(identity.id) }
        .build()

    init {
        val runtime = Gecko.runtime(context)
        session.navigationDelegate = object : GeckoSession.NavigationDelegate {
            override fun onLocationChange(s: GeckoSession, url: String?, perms: MutableList<PermissionDelegate.ContentPermission>, hasUserGesture: Boolean) {
                if (url != null) update { it.copy(url = url, secure = url.startsWith("https:"), findMatches = -1) }
            }
            override fun onCanGoBack(s: GeckoSession, canGoBack: Boolean) = update { it.copy(canBack = canGoBack) }
            override fun onCanGoForward(s: GeckoSession, canGoForward: Boolean) = update { it.copy(canForward = canGoForward) }

            override fun onLoadRequest(s: GeckoSession, request: GeckoSession.NavigationDelegate.LoadRequest): GeckoResult<AllowOrDeny> {
                if (parked || destroyed) return GeckoResult.deny()
                val scheme = Uri.parse(request.uri).scheme?.lowercase()
                if (request.hasUserGesture && !request.isDirectNavigation && !request.isRedirect &&
                    host.openDocument(this@GeckoTab, request.uri)) return GeckoResult.deny()
                if (identity != null && request.uri != "about:blank" && scheme !in setOf("http", "https", "data", "blob", "javascript")) {
                    return GeckoResult.deny()
                }
                val web = scheme in setOf("http", "https", "about", "data", "blob", "javascript", "resource", "moz-extension", "file")
                if (!web && host.openExternal(this@GeckoTab, request.uri)) return GeckoResult.fromValue(AllowOrDeny.DENY)
                return GeckoResult.fromValue(if (web) AllowOrDeny.ALLOW else AllowOrDeny.DENY)
            }

            override fun onNewSession(s: GeckoSession, uri: String): GeckoResult<GeckoSession>? {
                val t = host.openPopup(this@GeckoTab, uri) as? GeckoTab ?: return null
                return GeckoResult.fromValue(t.session)
            }
        }
        session.progressDelegate = object : GeckoSession.ProgressDelegate {
            override fun onPageStart(s: GeckoSession, url: String) = update { it.copy(url = url, loading = true, progress = 0.05f) }
            override fun onSessionStateChange(s: GeckoSession, state: GeckoSession.SessionState) {
                if (identity == null && state.isNotEmpty()) savedState = state
            }
            override fun onPageStop(s: GeckoSession, success: Boolean) {
                update { it.copy(loading = false, progress = 1f) }
                host.visited(this@GeckoTab, _state.value.url, _state.value.title)
            }
            override fun onProgressChange(s: GeckoSession, progress: Int) = update { it.copy(progress = progress / 100f, loading = progress < 100) }
            override fun onSecurityChange(s: GeckoSession, info: GeckoSession.ProgressDelegate.SecurityInformation) = update { it.copy(secure = info.isSecure) }
        }
        session.contentDelegate = object : GeckoSession.ContentDelegate {
            override fun onTitleChange(s: GeckoSession, title: String?) = update { it.copy(title = title ?: "") }
            override fun onCloseRequest(s: GeckoSession) = host.closeFromPage(this@GeckoTab)
            override fun onFullScreen(s: GeckoSession, fullScreen: Boolean) = host.fullscreen(this@GeckoTab, fullScreen)
            override fun onExternalResponse(s: GeckoSession, response: WebResponse) {
                runCatching { response.body?.close() }
                host.download(this@GeckoTab, response.uri, null, response.headers["Content-Disposition"] ?: response.headers["content-disposition"], response.headers["Content-Type"] ?: response.headers["content-type"])
            }
            override fun onContextMenu(s: GeckoSession, screenX: Int, screenY: Int, element: GeckoSession.ContentDelegate.ContextElement) {
                if (element.linkUri != null || element.srcUri != null) host.contextMenu(this@GeckoTab, element.linkUri, if (element.type == GeckoSession.ContentDelegate.ContextElement.TYPE_IMAGE) element.srcUri else null, element.linkText)
            }
            override fun onCrash(s: GeckoSession) { s.close(); reopen(runtime) }
            override fun onKill(s: GeckoSession) { reopen(runtime) }
        }
        session.promptDelegate = Prompts()
        session.permissionDelegate = Permissions()
        if (!popup) session.open(runtime)
        if (identity != null) geckoView.setAutofillEnabled(false)
        geckoView.setSession(session)
        Gecko.withBridge { ext -> if (!destroyed) session.webExtensionController.setMessageDelegate(ext, bridgeDelegate(), "ferrite") }
        if (waitingForBlocker) Gecko.whenBlockerInitialized {
            waitingForBlocker = false
            val load = pendingLoad
            pendingLoad = null
            if (!parked && !destroyed) load?.invoke()
        }
    }

    private fun reopen(runtime: org.mozilla.geckoview.GeckoRuntime) {
        if (parked || destroyed) return
        val url = _state.value.url
        runCatching { if (!session.isOpen) session.open(runtime) }
        if (url.isNotBlank()) load(url)
    }

    private fun bridgeDelegate() = object : WebExtension.MessageDelegate {
        override fun onConnect(p: WebExtension.Port) {
            port = p
            p.setDelegate(object : WebExtension.PortDelegate {
                override fun onPortMessage(message: Any, p2: WebExtension.Port) {
                    val o = message as? JSONObject ?: return
                    val d = pending.remove(o.optLong("id")) ?: return
                    d.complete(if (o.has("err")) AgentResult.Err(o.optString("err")) else AgentResult.Ok(o.opt("ok").takeUnless { it == JSONObject.NULL }))
                }
                override fun onDisconnect(p2: WebExtension.Port) {
                    if (port === p2) port = null
                }
            })
            val w = portWaiters.toList()
            portWaiters.clear()
            w.forEach { it.complete(p) }
        }
    }

    override suspend fun agent(op: String, args: JSONArray): AgentResult {
        val p = port ?: run {
            val d = CompletableDeferred<WebExtension.Port>()
            portWaiters.add(d)
            withTimeoutOrNull(5000) { d.await() }
        } ?: return AgentResult.Err("page did not answer (still loading, or this is a page extensions can't access)")
        val id = seq.getAndIncrement()
        val d = CompletableDeferred<AgentResult>()
        pending[id] = d
        p.postMessage(JSONObject().put("id", id).put("op", op).put("args", args))
        return withTimeoutOrNull(15_000) { d.await() } ?: run {
            pending.remove(id)
            AgentResult.Err("page agent timed out")
        }
    }

    override fun load(url: String) = loadWithBlocker {
        update { it.copy(url = url, loading = true, progress = 0.05f) }
        session.loadUri(if (identity == null) url else stripTracking(url))
    }

    fun restore(state: GeckoSession.SessionState, url: String) = loadWithBlocker {
        update { it.copy(url = url, loading = true) }
        session.restoreState(state)
    }

    private fun loadWithBlocker(load: () -> Unit) {
        if (waitingForBlocker && host.blockAds()) pendingLoad = load
        else {
            pendingLoad = null
            load()
        }
    }

    override fun back() = session.goBack()
    override fun forward() = session.goForward()
    override fun reload(hard: Boolean) = if (hard) session.reload(GeckoSession.LOAD_FLAGS_BYPASS_CACHE) else session.reload()
    override fun stop() {
        pendingLoad = null
        session.stop()
    }

    override fun find(query: String, forward: Boolean) {
        if (query.isEmpty()) { clearFind(); return }
        val again = query == lastFind
        lastFind = query
        val flags = if (again && !forward) GeckoSession.FINDER_FIND_BACKWARDS else 0
        session.finder.find(if (again) null else query, flags).accept { r ->
            if (r != null) update { it.copy(findMatches = r.total, findIndex = r.current) }
        }
    }

    override fun clearFind() {
        lastFind = ""
        session.finder.clear()
        update { it.copy(findMatches = -1, findIndex = 0) }
    }

    override fun setActive(active: Boolean) {
        session.setActive(active)
        Gecko.bridge?.let { runCatching { Gecko.runtime(geckoView.context).webExtensionController.setTabActive(session, active) } }
    }

    override fun applyDesktopMode(on: Boolean) {
        if (identity != null) return
        session.settings.userAgentMode = if (on) GeckoSessionSettings.USER_AGENT_MODE_DESKTOP else GeckoSessionSettings.USER_AGENT_MODE_MOBILE
        session.settings.viewportMode = if (on) GeckoSessionSettings.VIEWPORT_MODE_DESKTOP else GeckoSessionSettings.VIEWPORT_MODE_MOBILE
    }

    override fun destroy() {
        destroyed = true
        pendingLoad = null
        portWaiters.forEach { it.cancel() }
        portWaiters.clear()
        pending.values.forEach { it.complete(AgentResult.Err("tab closed")) }
        runCatching { geckoView.releaseSession() }
        (geckoView.parent as? android.view.ViewGroup)?.removeView(geckoView)
        runCatching { session.close() }
    }

    private fun hostOf(s: String?) = s?.let { Uri.parse(it).host } ?: Uri.parse(_state.value.url).host ?: ""

    private inner class Prompts : PromptDelegate {
        private fun <T> ask(f: (GeckoResult<PromptDelegate.PromptResponse>) -> Unit): GeckoResult<PromptDelegate.PromptResponse> {
            val r = GeckoResult<PromptDelegate.PromptResponse>()
            f(r)
            return r
        }

        override fun onAlertPrompt(s: GeckoSession, p: PromptDelegate.AlertPrompt) = ask<Unit> { r ->
            host.prompt(this@GeckoTab, PagePrompt.Alert(hostOf(null), p.message ?: "") { r.complete(p.dismiss()) })
        }

        override fun onButtonPrompt(s: GeckoSession, p: PromptDelegate.ButtonPrompt) = ask<Unit> { r ->
            host.prompt(this@GeckoTab, PagePrompt.Confirm(hostOf(null), p.message ?: "") { ok ->
                r.complete(p.confirm(if (ok) PromptDelegate.ButtonPrompt.Type.POSITIVE else PromptDelegate.ButtonPrompt.Type.NEGATIVE))
            })
        }

        override fun onTextPrompt(s: GeckoSession, p: PromptDelegate.TextPrompt) = ask<Unit> { r ->
            host.prompt(this@GeckoTab, PagePrompt.TextInput(hostOf(null), p.message ?: "", p.defaultValue ?: "") { v ->
                r.complete(if (v == null) p.dismiss() else p.confirm(v))
            })
        }

        override fun onChoicePrompt(s: GeckoSession, p: PromptDelegate.ChoicePrompt) = ask<Unit> { r ->
            val items = mutableListOf<ChoiceItem>()
            fun add(c: PromptDelegate.ChoicePrompt.Choice) {
                val kids = c.items
                if (kids != null) {
                    items.add(ChoiceItem(c.id, c.label, false, false, group = true))
                    kids.forEach { add(it) }
                } else items.add(ChoiceItem(c.id, c.label, c.selected, !c.disabled, separator = c.separator))
            }
            p.choices.forEach { add(it) }
            val multiple = p.type == PromptDelegate.ChoicePrompt.Type.MULTIPLE
            host.prompt(this@GeckoTab, PagePrompt.Choice(hostOf(null), items, multiple) { ids ->
                r.complete(
                    when {
                        ids == null -> p.dismiss()
                        multiple -> p.confirm(ids.toTypedArray())
                        ids.isEmpty() -> p.dismiss()
                        else -> p.confirm(ids.first())
                    }
                )
            })
        }

        override fun onFilePrompt(s: GeckoSession, p: PromptDelegate.FilePrompt) = ask<Unit> { r ->
            val types = p.mimeTypes?.toList() ?: emptyList()
            host.pickFiles(this@GeckoTab, types, p.type == PromptDelegate.FilePrompt.Type.MULTIPLE, p.capture != PromptDelegate.FilePrompt.Capture.NONE) { uris ->
                r.complete(if (uris.isNullOrEmpty()) p.dismiss() else p.confirm(geckoView.context, uris.toTypedArray()))
            }
        }

        override fun onPopupPrompt(s: GeckoSession, p: PromptDelegate.PopupPrompt): GeckoResult<PromptDelegate.PromptResponse> =
            GeckoResult.fromValue(p.confirm(AllowOrDeny.DENY))

        override fun onBeforeUnloadPrompt(s: GeckoSession, p: PromptDelegate.BeforeUnloadPrompt): GeckoResult<PromptDelegate.PromptResponse> =
            GeckoResult.fromValue(p.confirm(AllowOrDeny.ALLOW))

        override fun onRepostConfirmPrompt(s: GeckoSession, p: PromptDelegate.RepostConfirmPrompt) = ask<Unit> { r ->
            host.prompt(this@GeckoTab, PagePrompt.Confirm(hostOf(null), "Send the form data again?") { ok ->
                r.complete(p.confirm(if (ok) AllowOrDeny.ALLOW else AllowOrDeny.DENY))
            })
        }
    }

    private inner class Permissions : PermissionDelegate {
        override fun onAndroidPermissionsRequest(s: GeckoSession, permissions: Array<out String>?, callback: PermissionDelegate.Callback) {
            val list = permissions?.toList().orEmpty()
            if (list.isEmpty()) { callback.grant(); return }
            host.requestAndroidPermissions(list) { if (it) callback.grant() else callback.reject() }
        }

        override fun onContentPermissionRequest(s: GeckoSession, perm: PermissionDelegate.ContentPermission): GeckoResult<Int> {
            val what = when (perm.permission) {
                PermissionDelegate.PERMISSION_GEOLOCATION -> "location"
                PermissionDelegate.PERMISSION_DESKTOP_NOTIFICATION -> "notifications"
                PermissionDelegate.PERMISSION_PERSISTENT_STORAGE -> "persistent storage"
                PermissionDelegate.PERMISSION_MEDIA_KEY_SYSTEM_ACCESS -> "protected media"
                PermissionDelegate.PERMISSION_AUTOPLAY_INAUDIBLE -> return GeckoResult.fromValue(PermissionDelegate.ContentPermission.VALUE_ALLOW)
                PermissionDelegate.PERMISSION_AUTOPLAY_AUDIBLE -> return GeckoResult.fromValue(PermissionDelegate.ContentPermission.VALUE_DENY)
                else -> return GeckoResult.fromValue(PermissionDelegate.ContentPermission.VALUE_PROMPT)
            }
            val r = GeckoResult<Int>()
            host.prompt(this@GeckoTab, PagePrompt.Permission(hostOf(perm.uri), what) { ok ->
                r.complete(if (ok) PermissionDelegate.ContentPermission.VALUE_ALLOW else PermissionDelegate.ContentPermission.VALUE_DENY)
            })
            return r
        }

        override fun onMediaPermissionRequest(
            s: GeckoSession, uri: String,
            video: Array<out PermissionDelegate.MediaSource>?, audio: Array<out PermissionDelegate.MediaSource>?,
            callback: PermissionDelegate.MediaCallback,
        ) {
            val what = listOfNotNull(video?.firstOrNull()?.let { "camera" }, audio?.firstOrNull()?.let { "microphone" }).joinToString(" and ")
            host.prompt(this@GeckoTab, PagePrompt.Permission(hostOf(uri), what.ifEmpty { "media" }) { ok ->
                if (ok) callback.grant(video?.firstOrNull(), audio?.firstOrNull()) else callback.reject()
            })
        }
    }
}
