package app.ferrite.android.privacy

import android.content.ComponentName
import android.content.Context
import android.content.Intent
import android.content.ServiceConnection
import android.os.IBinder
import app.ferrite.android.engine.Gecko
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.runInterruptible
import kotlinx.coroutines.suspendCancellableCoroutine
import kotlinx.coroutines.withTimeout
import kotlinx.coroutines.withTimeoutOrNull
import org.mozilla.geckoview.GeckoPreferenceController
import org.mozilla.geckoview.GeckoPreferenceController.SetGeckoPreference
import org.mozilla.geckoview.GeckoResult
import org.torproject.jni.TorService
import kotlin.coroutines.resume
import kotlin.coroutines.resumeWithException

sealed interface TorStatus {
    data object Off : TorStatus
    data class Connecting(val progress: Int) : TorStatus
    data object Ready : TorStatus
    data object Failed : TorStatus
}

/** The Gecko runtime is shared. Browsers wait for the previous Activity's cleanup. */
object PrivacyNetwork {
    var activityCleanup: Job? = null
    private val originalPrefs = linkedMapOf<String, Any>()

    suspend fun prepare(context: Context, socksPort: Int?) {
        val runtime = Gecko.runtime(context)
        Gecko.setPrivateProtection(true)
        // GeckoView writes intl.accept_languages (user branch) from the runtime locales, which would
        // override our default-branch value with the phone's languages. Ask for US English only while
        // private; clear() hands locale control back to the system.
        runtime.settings.setLocales(arrayOf("en-US"))
        val prefs = linkedMapOf<String, Any>(
            // Gecko derives its fallback Accept-Language from the app locale.
            "intl.accept_languages" to "en-US, en",
            "intl.locale.requested" to "en-US",
            "privacy.spoof_english" to 2,
            "privacy.resistFingerprinting" to true,
            "media.navigator.enabled" to false,
            "media.peerconnection.enabled" to false,
            "dom.battery.enabled" to false,
            "dom.netinfo.enabled" to false,
            "network.http.referer.XOriginPolicy" to 2,
            "webgl.enable-debug-renderer-info" to false,
            "device.sensors.enabled" to false,
            "dom.gamepad.enabled" to false,
            "dom.serviceWorkers.privateBrowsing.enabled" to false,
        )
        if (socksPort != null) prefs.putAll(linkedMapOf(
            "network.proxy.type" to 1,
            "network.proxy.http" to "",
            "network.proxy.ssl" to "",
            "network.proxy.socks" to "127.0.0.1",
            "network.proxy.socks_port" to socksPort,
            "network.proxy.socks_version" to 5,
            "network.proxy.socks_remote_dns" to true,
            "network.proxy.socks5_remote_dns" to true,
            "network.proxy.no_proxies_on" to "",
            "network.proxy.allow_hijacking_localhost" to true,
            "network.proxy.retry_failed_proxies" to true,
            "network.proxy.allow_bypass" to false,
            "network.proxy.failover_direct" to false,
            "network.trr.mode" to 5,
            "network.dns.blockDotOnion" to false,
            "network.dns.disablePrefetch" to true,
            "network.http.speculative-parallel-limit" to 0,
            "network.http.http3.enable" to false,
            "network.prefetch-next" to false,
            "security.OCSP.enabled" to 0,
        ))
        val before = GeckoPreferenceController.getGeckoPrefs(prefs.keys.toList()).await().orEmpty()
            .associateBy { it.pref }
        // Some builds compile out the direct-failover pref along with the feature.
        if (before["network.proxy.failover_direct"]?.value == null) prefs.remove("network.proxy.failover_direct")
        for (key in prefs.keys) {
            val original = checkNotNull(before[key]?.defaultValue) { "Gecko preference unavailable: $key" }
            originalPrefs.putIfAbsent(key, original)
        }
        setPrefs(prefs)
        val after = GeckoPreferenceController.getGeckoPrefs(prefs.keys.toList()).await().orEmpty().associateBy { it.pref }
        val overridden = prefs.filter { (key, value) ->
            val actual = after[key]?.value
            if (key == "intl.accept_languages") !onlyUsEnglish(actual as? String) else actual != value
        }.keys
        check(overridden.isEmpty()) { "Gecko privacy preferences were overridden: $overridden" }
        Gecko.awaitPrivateBridge()
    }

    suspend fun clear() {
        if (originalPrefs.isNotEmpty()) {
            setPrefs(originalPrefs)
            originalPrefs.clear()
        }
        Gecko.setPrivateProtection(false)
        Gecko.runtimeOrNull()?.settings?.setLocales(null)
    }

    /** "en-US, en" / "en-US,en" / "en-us" all count; any other language is a leak. */
    internal fun onlyUsEnglish(v: String?): Boolean {
        val tags = v?.split(',')?.map { it.substringBefore(';').trim().lowercase() }?.filter { it.isNotEmpty() } ?: return false
        return tags.isNotEmpty() && tags.all { it == "en-us" || it == "en" }
    }

    private suspend fun setPrefs(values: Map<String, Any>) {
        // Changing the default branch keeps proxy ports out of the Firefox profile on process death.
        val branch = GeckoPreferenceController.PREF_BRANCH_DEFAULT
        val prefs = values.map { (key, value) ->
            when (value) {
                is Boolean -> SetGeckoPreference.setBoolPref(key, value, branch)
                is Int -> SetGeckoPreference.setIntPref(key, value, branch)
                is String -> SetGeckoPreference.setStringPref(key, value, branch)
                else -> error("Unsupported Gecko preference")
            }
        }
        val results = GeckoPreferenceController.setGeckoPrefs(prefs).await().orEmpty()
        check(values.keys.all { results[it] == true }) { "Could not configure Gecko privacy preferences" }
    }
}

/** Binds the daemon only while Tor is selected and polls the control connection for bootstrap. */
class PrivateTor(context: Context, private val onDisconnect: () -> Unit) : ServiceConnection {
    private val app = context.applicationContext
    private var bound = false
    private var service: TorService? = null
    private var disconnected = false
    private var closing = false
    private var listenerPort: Int? = null

    override fun onServiceConnected(name: ComponentName, binder: IBinder) {
        service = (binder as? TorService.LocalBinder)?.service
        if (service == null) loseConnection()
    }

    override fun onServiceDisconnected(name: ComponentName) = loseConnection()
    override fun onBindingDied(name: ComponentName) = loseConnection()
    override fun onNullBinding(name: ComponentName) = loseConnection()

    private fun loseConnection() {
        service = null
        disconnected = true
        if (!closing) onDisconnect()
    }

    suspend fun connect(onProgress: (Int) -> Unit): Int = withTimeout(180_000) {
        if (!bound) {
            shutdown?.join()
            disconnected = false
            bound = app.bindService(Intent(app, TorService::class.java), this@PrivateTor, Context.BIND_AUTO_CREATE)
            check(bound) { "Tor service unavailable" }
        }
        var port: Int? = null
        while (port == null) {
            check(!disconnected) { "Tor service disconnected" }
            val current = service
            if (current != null) {
                val (progress, listener) = runInterruptible(Dispatchers.IO) {
                    val bootstrap = current.getInfo("status/bootstrap-phase").orEmpty()
                    val percent = Regex("""\bPROGRESS=(\d+)""").find(bootstrap)?.groupValues?.get(1)?.toIntOrNull()
                    val socks = if (percent == 100 && current.getInfo("status/circuit-established") == "1") {
                        current.getInfo("net/listeners/socks")
                    } else null
                    percent to socks
                }
                onProgress(progress?.coerceIn(0, 100) ?: 0)
                port = Regex("""(?:^|["\s])127\.0\.0\.1:(\d+)(?:["\s]|$)""")
                    .find(listener.orEmpty())?.groupValues?.get(1)?.toIntOrNull()?.takeIf { it in 1..65535 }
            }
            if (port == null) delay(500)
        }
        listenerPort = port
        port
    }

    suspend fun newIdentity() {
        val control = checkNotNull(service?.torControlConnection)
        runInterruptible(Dispatchers.IO) { control.signal("NEWNYM") }
    }

    suspend fun monitor() {
        while (true) {
            delay(2_000)
            val current = service
            if (current == null || runInterruptible(Dispatchers.IO) { current.getInfo("status/circuit-established") } != "1") {
                loseConnection()
                return
            }
        }
    }

    fun close() {
        if (!bound || closing) return
        closing = true
        // This TorService version can miss shutdown if unbound before its
        // control socket opens. Finish teardown independently of the Activity.
        shutdown = lifetime.launch {
            try {
                withTimeoutOrNull(12_000) {
                    while (!disconnected && service?.torControlConnection == null) delay(50)
                }
                listenerPort = listenerPort ?: service?.socksPort?.takeIf { it in 1..65535 }
                app.unbindService(this@PrivateTor)
                listenerPort?.let { port ->
                    withTimeoutOrNull(3_000) {
                        while (runInterruptible(Dispatchers.IO) { acceptsConnections(port) }) delay(50)
                    }
                }
            } catch (e: Exception) {
                android.util.Log.w("Ferrite", "Could not stop Tor cleanly", e)
            } finally {
                bound = false
                service = null
            }
        }
    }

    private fun acceptsConnections(port: Int): Boolean = runCatching {
        java.net.Socket().use { it.connect(java.net.InetSocketAddress("127.0.0.1", port), 150) }
    }.isSuccess

    private companion object {
        val lifetime = CoroutineScope(SupervisorJob() + Dispatchers.Main)
        var shutdown: Job? = null
    }
}

internal suspend fun <T> GeckoResult<T>.await(): T? = suspendCancellableCoroutine { done ->
    accept(
        { if (done.isActive) done.resume(it) },
        { error -> if (done.isActive) done.resumeWithException(error ?: IllegalStateException("Gecko request failed")) },
    )
}
