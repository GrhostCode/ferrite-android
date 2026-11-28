package app.ferrite.android.engine

import android.content.Context
import android.util.Log
import app.ferrite.android.privacy.TRACKING_PARAMS
import app.ferrite.android.privacy.await
import org.json.JSONObject
import org.mozilla.geckoview.ContentBlocking
import org.mozilla.geckoview.GeckoResult
import org.mozilla.geckoview.GeckoRuntime
import org.mozilla.geckoview.GeckoRuntimeSettings
import org.mozilla.geckoview.WebExtension

/**
 * The one GeckoRuntime per process (Gecko allows only one), created on first
 * use so Chromium-only users never pay Gecko's startup cost.
 */
object Gecko {
    private var runtime: GeckoRuntime? = null

    /** The runtime if it was already created (never starts Gecko). */
    fun runtimeOrNull(): GeckoRuntime? = runtime
    @Volatile var bridge: WebExtension? = null
        private set
    private val waiting = mutableListOf<(WebExtension) -> Unit>()
    private val blockerReady = GeckoResult<Boolean>()
    private var bgPort: WebExtension.Port? = null
    private var blockAds = true
    private var dark = true
    private var privateProtection = false

    fun setPrivateProtection(on: Boolean) {
        privateProtection = on
        runtime?.settings?.contentBlocking?.apply {
            setAntiTracking(if (on) ContentBlocking.AntiTracking.STRICT else ContentBlocking.AntiTracking.DEFAULT)
            setStrictSocialTrackingProtection(on)
            setEnhancedTrackingProtectionLevel(if (on) ContentBlocking.EtpLevel.STRICT else ContentBlocking.EtpLevel.DEFAULT)
        }
    }

    fun clearPrivateContext(id: String) {
        runtime?.storageController?.clearDataForSessionContext(id)
    }

    /** Pages see prefers-color-scheme matching Ferrite's theme. */
    fun setDark(on: Boolean) {
        dark = on
        runtime?.settings?.preferredColorScheme = scheme()
    }

    private fun scheme() = if (dark) GeckoRuntimeSettings.COLOR_SCHEME_DARK else GeckoRuntimeSettings.COLOR_SCHEME_LIGHT

    fun runtime(context: Context): GeckoRuntime {
        runtime?.let { return it }
        val blocking = ContentBlocking.Settings.Builder()
            .antiTracking(ContentBlocking.AntiTracking.DEFAULT)
            .enhancedTrackingProtectionLevel(ContentBlocking.EtpLevel.DEFAULT)
            .strictSocialTrackingProtection(false)
            .cookieBehavior(ContentBlocking.CookieBehavior.ACCEPT_FIRST_PARTY_AND_ISOLATE_OTHERS)
            .cookieBehaviorPrivateMode(ContentBlocking.CookieBehavior.ACCEPT_FIRST_PARTY_AND_ISOLATE_OTHERS)
            .queryParameterStrippingPrivateBrowsingEnabled(true)
            .queryParameterStrippingStripList(*TRACKING_PARAMS.toTypedArray())
            .build()
        val settings = GeckoRuntimeSettings.Builder()
            .contentBlocking(blocking)
            .consoleOutput(false)
            .aboutConfigEnabled(true)
            .preferredColorScheme(scheme())
            .build()
        val rt = GeckoRuntime.create(context.applicationContext, settings)
        runtime = rt
        rt.settings.setFingerprintingProtectionPrivateBrowsing(true)
        if (privateProtection) setPrivateProtection(true)
        rt.webExtensionController.ensureBuiltIn("resource://android/assets/ext/", "bridge@ferrite.app").accept({ ext ->
            if (ext == null) {
                bridgeFailed("Bridge extension unavailable", null)
                return@accept
            }
            ext.setMessageDelegate(object : WebExtension.MessageDelegate {
                override fun onConnect(port: WebExtension.Port) {
                    bgPort = port
                    port.postMessage(JSONObject().put("blockAds", blockAds))
                    port.setDelegate(object : WebExtension.PortDelegate {
                        override fun onDisconnect(p: WebExtension.Port) { if (bgPort === p) bgPort = null }
                    })
                }
            }, "ferrite-bg")
            publishBridge(ext)
            if (ext.metaData.allowedInPrivateBrowsing) blockerReady.complete(true)
            else rt.webExtensionController.setAllowedInPrivateBrowsing(ext, true).accept({ updated ->
                if (updated?.metaData?.allowedInPrivateBrowsing == true) {
                    publishBridge(updated)
                    blockerReady.complete(true)
                } else bridgeFailed("Bridge extension unavailable in private tabs", null)
            }, { e -> bridgeFailed("Could not enable the bridge in private tabs", e) })
        }, { e -> bridgeFailed("Bridge extension failed", e) })
        return rt
    }

    suspend fun awaitPrivateBridge() {
        check(blockerReady.await() == true) { "Firefox tracker blocker is unavailable in private tabs" }
    }

    fun whenBlockerInitialized(action: () -> Unit) {
        blockerReady.accept { action() }
    }

    private fun bridgeFailed(message: String, error: Throwable?) {
        Log.w("Ferrite", message, error)
        blockerReady.complete(false)
    }

    private fun publishBridge(extension: WebExtension) {
        bridge = extension
        val callbacks = synchronized(waiting) { waiting.toList().also { waiting.clear() } }
        callbacks.forEach { it(extension) }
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
