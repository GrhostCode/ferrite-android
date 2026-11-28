package app.ferrite.android.engine

import android.content.Context
import android.util.Log
import org.json.JSONObject
import org.mozilla.geckoview.ContentBlocking
import org.mozilla.geckoview.GeckoRuntime
import org.mozilla.geckoview.GeckoRuntimeSettings
import org.mozilla.geckoview.WebExtension

/**
 * The one GeckoRuntime per process (Gecko allows only one), created on first
 * use so Chromium-only users never pay Gecko's startup cost.
 */
object Gecko {
    private var runtime: GeckoRuntime? = null
    @Volatile var bridge: WebExtension? = null
        private set
    private val waiting = mutableListOf<(WebExtension) -> Unit>()
    private var bgPort: WebExtension.Port? = null
    private var blockAds = true
    private var dark = true

    /** Pages see prefers-color-scheme matching Ferrite's theme. */
    fun setDark(on: Boolean) {
        dark = on
        runtime?.settings?.preferredColorScheme = scheme()
    }

    private fun scheme() = if (dark) GeckoRuntimeSettings.COLOR_SCHEME_DARK else GeckoRuntimeSettings.COLOR_SCHEME_LIGHT

    fun runtime(context: Context): GeckoRuntime {
        runtime?.let { return it }
        val blocking = ContentBlocking.Settings.Builder()
            .antiTracking(ContentBlocking.AntiTracking.STRICT)
            .enhancedTrackingProtectionLevel(ContentBlocking.EtpLevel.STRICT)
            .cookieBehavior(ContentBlocking.CookieBehavior.ACCEPT_FIRST_PARTY_AND_ISOLATE_OTHERS)
            .build()
        val settings = GeckoRuntimeSettings.Builder()
            .contentBlocking(blocking)
            .consoleOutput(false)
            .aboutConfigEnabled(true)
            .preferredColorScheme(scheme())
            .build()
        val rt = GeckoRuntime.create(context.applicationContext, settings)
        runtime = rt
        rt.webExtensionController.ensureBuiltIn("resource://android/assets/ext/", "bridge@ferrite.app").accept({ ext ->
            if (ext == null) return@accept
            bridge = ext
            ext.setMessageDelegate(object : WebExtension.MessageDelegate {
                override fun onConnect(port: WebExtension.Port) {
                    bgPort = port
                    port.postMessage(JSONObject().put("blockAds", blockAds))
                    port.setDelegate(object : WebExtension.PortDelegate {
                        override fun onDisconnect(p: WebExtension.Port) { if (bgPort === p) bgPort = null }
                    })
                }
            }, "ferrite-bg")
            val w = synchronized(waiting) { waiting.toList().also { waiting.clear() } }
            w.forEach { it(ext) }
        }, { e -> Log.w("Ferrite", "bridge extension failed", e) })
        return rt
    }

    /** Run once the bridge extension is installed (immediately if it already is). */
    fun withBridge(f: (WebExtension) -> Unit) {
        val b = bridge
        if (b != null) f(b) else synchronized(waiting) { waiting.add(f) }
    }

    fun setBlockAds(on: Boolean) {
        blockAds = on
        bgPort?.postMessage(JSONObject().put("blockAds", on))
    }
}
