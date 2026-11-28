package app.ferrite.android.privacy

import android.content.ComponentName
import android.content.Context
import android.content.Intent
import android.content.ServiceConnection
import android.os.IBinder
import android.webkit.ServiceWorkerController
import androidx.core.content.ContextCompat
import androidx.webkit.ProxyConfig
import androidx.webkit.ProxyController
import androidx.webkit.WebViewFeature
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

/** Both proxy APIs are process-wide. Browsers wait for the previous Activity's cleanup. */
object PrivacyNetwork {
    var activityCleanup: Job? = null
    private val originalPrefs = linkedMapOf<String, Any>()
    private var webProxySet = false
    private var normalWorkersBlocked: Boolean? = null

    suspend fun prepare(context: Context, socksPort: Int?, chromium: Boolean) {
        Gecko.runtime(context)
        Gecko.setPrivateProtection(true)
        val prefs = linkedMapOf<String, Any>(
            "media.peerconnection.enabled" to false,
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
        check(prefs.all { (key, value) -> after[key]?.value == value }) { "Gecko privacy preferences were overridden" }
        if (socksPort != null && chromium) {
            val normalWorkers = ServiceWorkerController.getInstance().serviceWorkerWebSettings
            if (normalWorkersBlocked == null) normalWorkersBlocked = normalWorkers.blockNetworkLoads
            normalWorkers.blockNetworkLoads = true
            webProxySet = true
            webProxy(context, socksPort)
        }
    }

    suspend fun clear(context: Context) {
        if (webProxySet) {
            webProxy(context, null)
            webProxySet = false
        }
        normalWorkersBlocked?.let { wasBlocked ->
            ServiceWorkerController.getInstance().serviceWorkerWebSettings.blockNetworkLoads = wasBlocked
            normalWorkersBlocked = null
        }
        if (originalPrefs.isNotEmpty()) {
            setPrefs(originalPrefs)
            originalPrefs.clear()
        }
        Gecko.setPrivateProtection(false)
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

    private suspend fun webProxy(context: Context, port: Int?) = suspendCancellableCoroutine<Unit> { done ->
        check(WebViewFeature.isFeatureSupported(WebViewFeature.PROXY_OVERRIDE))
        val proxy = ProxyController.getInstance()
        val executor = ContextCompat.getMainExecutor(context)
        val callback = Runnable { if (done.isActive) done.resume(Unit) }
        if (port == null) proxy.clearProxyOverride(executor, callback)
        else proxy.setProxyOverride(
            ProxyConfig.Builder().addProxyRule("socks5://127.0.0.1:$port").removeImplicitRules().build(),
            executor, callback,
        )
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
