package app.ferrite.android.update

import android.app.PendingIntent
import android.content.Context
import android.content.Intent
import android.content.pm.PackageInfo
import android.content.pm.PackageInstaller
import android.content.pm.PackageManager
import android.net.Uri
import android.os.Build
import android.provider.Settings
import app.ferrite.android.BuildConfig
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import org.json.JSONArray
import org.json.JSONObject
import java.io.File
import java.io.IOException
import java.net.HttpURLConnection
import java.net.URI
import java.security.MessageDigest
import java.util.concurrent.atomic.AtomicBoolean

sealed interface UpdateState {
    data object Idle : UpdateState
    data object Checking : UpdateState
    data class UpToDate(val version: String) : UpdateState
    data class Downloading(val version: String, val progress: Float) : UpdateState
    data class Ready(val version: String, val notes: String) : UpdateState
    data class Installing(val version: String) : UpdateState
    data class NeedsPermission(val version: String) : UpdateState
    data class Failed(val message: String) : UpdateState
}

private val versionPattern = Regex("[0-9]+\\.[0-9]+\\.[0-9]+")

internal fun parseVersion(s: String): List<Int>? {
    val version = s.removePrefix("v")
    if (!versionPattern.matches(version)) return null
    return version.split('.').map { it.toIntOrNull() ?: return null }
}

internal fun isNewer(remote: String, local: String): Boolean {
    val candidate = parseVersion(remote) ?: return false
    val installed = parseVersion(local) ?: return false
    for (i in candidate.indices) {
        if (candidate[i] != installed[i]) return candidate[i] > installed[i]
    }
    return false
}

internal fun pickAsset(assets: JSONArray, abis: List<String>): Pair<String, String>? {
    val preferred = abis.filter { it == "arm64-v8a" || it == "x86_64" } + "universal"
    for (abi in preferred) {
        val name = "ferrite-$abi.apk"
        for (i in 0 until assets.length()) {
            val asset = assets.optJSONObject(i) ?: continue
            if (asset.optString("name") != name) continue
            val url = asset.opt("browser_download_url") as? String ?: continue
            if (url.isNotBlank()) return name to url
        }
    }
    return null
}

object Updater {
    private const val CHECK_INTERVAL_MS = 6 * 60 * 60 * 1000L
    private const val LAST_CHECK = "last_check"
    private const val USER_AGENT = "Ferrite-Android-Updater"
    private const val NO_SIGNATURE_MATCH = "Update signature doesn't match"

    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
    private val started = AtomicBoolean()
    private val operation = Mutex()
    private val mutableState = MutableStateFlow<UpdateState>(UpdateState.Idle)
    val state: StateFlow<UpdateState> = mutableState.asStateFlow()

    /** Run a startup check if due, then check every six hours while the process lives. */
    fun start(context: Context, autoCheck: () -> Boolean) {
        if (!started.compareAndSet(false, true)) return
        val app = context.applicationContext
        scope.launch {
            while (true) {
                runOperation {
                    if (autoCheck()) check(app, manual = false)
                }
                delay(CHECK_INTERVAL_MS)
            }
        }
    }

    /** Check for and download an update without the automatic check throttle. */
    fun checkNow(context: Context) {
        val app = context.applicationContext
        scope.launch { runOperation { check(app, manual = true) } }
    }

    /** Install the verified update, or request permission to install it. */
    fun install(context: Context) {
        val app = context.applicationContext
        scope.launch {
            runOperation {
                val version = when (val current = state.value) {
                    is UpdateState.Ready -> current.version
                    is UpdateState.NeedsPermission -> current.version
                    else -> return@runOperation
                }
                if (!app.packageManager.canRequestPackageInstalls()) {
                    report(UpdateState.NeedsPermission(version))
                    return@runOperation
                }
                val apk = File(updatesDir(app), "ferrite-$version.apk")
                if (!apk.isFile) throw IOException("Downloaded update is no longer available")
                report(UpdateState.Installing(version))
                commitInstall(app, apk)
            }
        }
    }

    /** Open Android's install permission settings for Ferrite. */
    fun openInstallPermissionSettings(context: Context) {
        val intent = Intent(
            Settings.ACTION_MANAGE_UNKNOWN_APP_SOURCES,
            Uri.fromParts("package", context.packageName, null),
        ).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
        try {
            context.startActivity(intent)
        } catch (e: Exception) {
            report(UpdateState.Failed(e.message ?: "Couldn't open install permission settings"))
        }
    }

    internal fun report(state: UpdateState) {
        if (state is UpdateState.Ready) lastReady = state
        mutableState.value = state
    }

    @Volatile private var lastReady: UpdateState.Ready? = null

    /** The install prompt is up (or was cancelled): go back to Ready so the banner can retry. */
    internal fun backToReady() {
        lastReady?.let { mutableState.value = it }
    }

    /**
     * True when Android will install an update without asking: Android 12+ and
     * Ferrite installed the current version itself. The very first update
     * (after installing from a browser or file manager) always asks once.
     */
    fun canInstallSilently(context: Context): Boolean {
        if (Build.VERSION.SDK_INT < 31) return false
        if (!context.packageManager.canRequestPackageInstalls()) return false
        return runCatching {
            context.packageManager.getInstallSourceInfo(context.packageName).installingPackageName == context.packageName
        }.getOrDefault(false)
    }

    private fun runOperation(action: () -> Unit) {
        // Coalesce concurrent checks and installs, including Activity.onStop during a manual install.
        if (!operation.tryLock()) return
        try {
            if (state.value !is UpdateState.Installing) action()
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            report(UpdateState.Failed(e.message ?: "Update failed"))
        } finally {
            operation.unlock()
        }
    }

    private fun check(context: Context, manual: Boolean) {
        val prefs = context.getSharedPreferences("updater", Context.MODE_PRIVATE)
        val now = System.currentTimeMillis()
        val lastCheck = prefs.getLong(LAST_CHECK, 0L)
        if (!manual && now - lastCheck in 0L until CHECK_INTERVAL_MS) return
        report(UpdateState.Checking)
        prefs.edit().putLong(LAST_CHECK, now).apply()

        val local = BuildConfig.VERSION_NAME
        val directory = updatesDir(context)
        val latestReleaseUrl = "https://api.github.com/repos/${BuildConfig.UPDATE_REPO}/releases/latest"
        val release = get(latestReleaseUrl, "application/vnd.github+json") { connection ->
            connection.inputStream.bufferedReader().use { JSONObject(it.readText()) }
        }
        val tag = release.optString("tag_name")
        if (release.optBoolean("draft") || release.optBoolean("prerelease") || !isNewer(tag, local)) {
            cleanCache(directory, local)
            report(UpdateState.UpToDate(local))
            return
        }

        val version = tag.removePrefix("v")
        if (!directory.mkdirs() && !directory.isDirectory) {
            throw IOException("Couldn't create the update cache")
        }
        val apk = File(directory, "ferrite-$version.apk")
        if (!apk.isFile || !verifyApk(context, apk)) {
            apk.delete()
            val assets = release.optJSONArray("assets") ?: JSONArray()
            val (_, downloadUrl) = pickAsset(assets, Build.SUPPORTED_ABIS.toList())
                ?: throw IOException("No compatible APK in release $version")
            // Keep unfinished and unverified downloads out of the final cache path.
            val partial = File(directory, "ferrite-$version.part.apk")
            try {
                download(downloadUrl, version, partial)
                if (!verifyApk(context, partial)) throw IOException(NO_SIGNATURE_MATCH)
                if (!partial.renameTo(apk)) throw IOException("Couldn't save the downloaded update")
            } finally {
                partial.delete()
            }
        }
        cleanCache(directory, version, apk)
        report(UpdateState.Ready(version, release.opt("body") as? String ?: ""))
    }

    private fun updatesDir(context: Context) = File(context.cacheDir, "updates")

    private fun cleanCache(directory: File, version: String, keep: File? = null) {
        directory.listFiles()?.forEach { file ->
            if (file == keep || !file.name.startsWith("ferrite-") || !file.name.endsWith(".apk")) {
                return@forEach
            }
            val cached = file.name.removePrefix("ferrite-").removeSuffix(".apk")
            val cachedVersion = cached.removeSuffix(".part")
            if (parseVersion(cachedVersion) != null &&
                (cached != cachedVersion || !isNewer(cachedVersion, version))
            ) {
                file.delete()
            }
        }
    }

    private fun <T> get(url: String, accept: String, read: (HttpURLConnection) -> T): T {
        val endpoint = URI(url).toURL()
        if (endpoint.protocol != "https") throw IOException("Update URL must use HTTPS")
        val connection = endpoint.openConnection() as HttpURLConnection
        try {
            connection.connectTimeout = 15_000
            connection.readTimeout = 15_000
            connection.instanceFollowRedirects = true
            connection.setRequestProperty("User-Agent", USER_AGENT)
            connection.setRequestProperty("Accept", accept)
            val status = connection.responseCode
            if (status !in 200..299) throw IOException("Update request failed (HTTP $status)")
            return read(connection)
        } finally {
            connection.disconnect()
        }
    }

    private fun download(url: String, version: String, partial: File) {
        report(UpdateState.Downloading(version, -1f))
        get(url, "application/octet-stream") { connection ->
            val length = connection.contentLengthLong
            if (length > 0) report(UpdateState.Downloading(version, 0f))
            var bytes = 0L
            connection.inputStream.use { input ->
                partial.outputStream().buffered().use { output ->
                    val buffer = ByteArray(DEFAULT_BUFFER_SIZE)
                    while (true) {
                        val count = input.read(buffer)
                        if (count == -1) break
                        output.write(buffer, 0, count)
                        bytes += count
                        if (length > 0) {
                            val progress = (bytes.toDouble() / length).toFloat().coerceIn(0f, 1f)
                            report(UpdateState.Downloading(version, progress))
                        }
                    }
                }
            }
            if (length >= 0 && bytes != length) throw IOException("Update download was incomplete")
        }
    }

    @Suppress("DEPRECATION")
    private fun verifyApk(context: Context, apk: File): Boolean {
        val manager = context.packageManager
        val flags = if (Build.VERSION.SDK_INT >= 28) {
            PackageManager.GET_SIGNING_CERTIFICATES
        } else {
            PackageManager.GET_SIGNATURES
        }
        val archive = manager.getPackageArchiveInfo(apk.absolutePath, flags) ?: return false
        if (archive.packageName != context.packageName) return false
        val installed = manager.getPackageInfo(context.packageName, flags)
        val archiveVersion = if (Build.VERSION.SDK_INT >= 28) archive.longVersionCode else archive.versionCode.toLong()
        val installedVersion = if (Build.VERSION.SDK_INT >= 28) installed.longVersionCode else installed.versionCode.toLong()
        val signers = archive.signerDigests()
        return archiveVersion > installedVersion && signers.isNotEmpty() && signers == installed.signerDigests()
    }

    @Suppress("DEPRECATION")
    private fun PackageInfo.signerDigests(): Set<List<Byte>> {
        val signers = if (Build.VERSION.SDK_INT >= 28) signingInfo?.apkContentsSigners else signatures
        val sha256 = MessageDigest.getInstance("SHA-256")
        return signers.orEmpty().map { sha256.digest(it.toByteArray()).toList() }.toSet()
    }

    private fun commitInstall(context: Context, apk: File) {
        val installer = context.packageManager.packageInstaller
        val params = PackageInstaller.SessionParams(PackageInstaller.SessionParams.MODE_FULL_INSTALL).apply {
            setAppPackageName(context.packageName)
            if (Build.VERSION.SDK_INT >= 31) setRequireUserAction(PackageInstaller.SessionParams.USER_ACTION_NOT_REQUIRED)
            if (Build.VERSION.SDK_INT >= 34) setPackageSource(PackageInstaller.PACKAGE_SOURCE_DOWNLOADED_FILE)
        }
        val sessionId = installer.createSession(params)
        try {
            installer.openSession(sessionId).use { session ->
                apk.inputStream().use { input ->
                    session.openWrite("base.apk", 0, apk.length()).use { output ->
                        input.copyTo(output)
                        session.fsync(output)
                    }
                }
                // The installer fills in status extras and may send more than one result.
                val flags = if (Build.VERSION.SDK_INT >= 31) PendingIntent.FLAG_MUTABLE else 0
                val result = PendingIntent.getBroadcast(context, sessionId, Intent(context, InstallReceiver::class.java), flags)
                session.commit(result.intentSender)
            }
        } catch (e: Exception) {
            runCatching { installer.abandonSession(sessionId) }
            throw e
        }
    }
}
