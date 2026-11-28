package app.ferrite.android.update

import android.app.Activity
import android.app.Application
import android.app.PendingIntent
import android.content.ActivityNotFoundException
import android.content.Context
import android.content.Intent
import android.content.SharedPreferences
import android.content.pm.PackageInfo
import android.content.pm.PackageInstaller
import android.content.pm.PackageManager
import android.net.Uri
import android.os.Build
import android.os.Bundle
import android.provider.Settings
import android.util.Log
import android.widget.Toast
import app.ferrite.android.BuildConfig
import app.ferrite.android.MainActivity
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.withContext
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
    data class WaitingForConfirmation(val version: String) : UpdateState
    data class NeedsPermission(val version: String) : UpdateState
    data class Failed(val message: String, val retryVersion: String? = null) : UpdateState
}

internal const val INSTALL_LOG_TAG = "FerriteUpdater"
internal const val EXTRA_UPDATE_VERSION = "app.ferrite.android.update.VERSION"
internal const val NO_INSTALL_SESSION = -1
private const val CONFIRMATION_TIMEOUT = "CONFIRMATION_TIMEOUT"

internal data class InstallResult(
    val statusName: String,
    val message: String,
    val statusMessage: String? = null,
    val otherPackageName: String? = null,
    val storagePath: String? = null,
    val timestamp: Long = System.currentTimeMillis(),
    val version: String? = null,
    val sessionId: Int = NO_INSTALL_SESSION,
) {
    fun toJson(): String = JSONObject()
        .put("status", statusName)
        .put("message", message)
        .put("status_message", statusMessage)
        .put("other_package_name", otherPackageName)
        .put("storage_path", storagePath)
        .put("timestamp", timestamp)
        .put("version", version)
        .put("session_id", sessionId)
        .toString()

    fun retryState(installedVersion: String): UpdateState.Failed? {
        val retryVersion = version?.takeIf { isNewer(it, installedVersion) } ?: return null
        return if (statusName == "STATUS_SUCCESS") null else UpdateState.Failed(message, retryVersion)
    }

    companion object {
        fun fromJson(value: String): InstallResult {
            val json = JSONObject(value)
            return InstallResult(
                statusName = json.getString("status"),
                message = json.getString("message"),
                statusMessage = json.opt("status_message") as? String,
                otherPackageName = json.opt("other_package_name") as? String,
                storagePath = json.opt("storage_path") as? String,
                timestamp = json.getLong("timestamp"),
                version = json.opt("version") as? String,
                sessionId = json.optInt("session_id", NO_INSTALL_SESSION),
            )
        }
    }
}

private data class InstallAttempt(val id: Int, val version: String, val waitingForConfirmation: Boolean = false)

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
    private const val INSTALL_TIMEOUT_MS = 2 * 60 * 1000L
    private const val LAST_CHECK = "last_check"
    private const val LAST_INSTALL_RESULT = "last_install_result"
    private const val INSTALL_SESSION = "install_session"
    private const val INSTALL_VERSION = "install_version"
    private const val INSTALL_WAITING = "install_waiting"
    private const val USER_AGENT = "Ferrite-Android-Updater"
    private const val NO_SIGNATURE_MATCH = "Update signature doesn't match"

    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Main.immediate)
    private val started = AtomicBoolean()
    private val operation = Mutex()
    private val mutableState = MutableStateFlow<UpdateState>(UpdateState.Idle)
    val state: StateFlow<UpdateState> = mutableState.asStateFlow()
    private val mutableLastInstallResult = MutableStateFlow<InstallResult?>(null)
    internal val lastInstallResult: StateFlow<InstallResult?> = mutableLastInstallResult.asStateFlow()

    // Session state, lifecycle callbacks and installer broadcasts are handled on the main thread.
    private var activeInstall: InstallAttempt? = null
    private var resumed = false
    private var installTimeout: Job? = null

    /** Run a startup check if due, then check every six hours while the process lives. */
    fun start(context: Context, autoCheck: () -> Boolean) {
        if (!started.compareAndSet(false, true)) return
        val app = context.applicationContext as Application
        restoreInstall(app)
        app.registerActivityLifecycleCallbacks(object : Application.ActivityLifecycleCallbacks {
            override fun onActivityResumed(activity: Activity) {
                if (activity !is MainActivity) return
                resumed = true
                watchInstall(app)
            }

            override fun onActivityPaused(activity: Activity) {
                if (activity !is MainActivity) return
                resumed = false
                installTimeout?.cancel()
            }

            override fun onActivityCreated(activity: Activity, savedInstanceState: Bundle?) = Unit
            override fun onActivityStarted(activity: Activity) = Unit
            override fun onActivityStopped(activity: Activity) = Unit
            override fun onActivitySaveInstanceState(activity: Activity, outState: Bundle) = Unit
            override fun onActivityDestroyed(activity: Activity) = Unit
        })
        scope.launch {
            while (true) {
                runOperation {
                    if (activeInstall == null && autoCheck()) {
                        withContext(Dispatchers.IO) { check(app, manual = false) }
                    }
                }
                delay(CHECK_INTERVAL_MS)
            }
        }
    }

    /** Check for and download an update without the automatic check throttle. */
    fun checkNow(context: Context) {
        val app = context.applicationContext
        scope.launch { runOperation { withContext(Dispatchers.IO) { check(app, manual = true) } } }
    }

    /** Install a ready update, retry a failed update, or request install permission. */
    fun install(context: Context) {
        val app = context.applicationContext
        scope.launch {
            runOperation {
                val version = when (val current = state.value) {
                    is UpdateState.Ready -> current.version
                    is UpdateState.NeedsPermission -> current.version
                    is UpdateState.Failed -> current.retryVersion ?: run {
                        withContext(Dispatchers.IO) { check(app, manual = true) }
                        return@runOperation
                    }
                    else -> return@runOperation
                }
                if (!app.packageManager.canRequestPackageInstalls()) {
                    report(UpdateState.NeedsPermission(version))
                    return@runOperation
                }
                val apk = File(updatesDir(app), "ferrite-$version.apk")
                val previous = activeInstall
                if (previous != null) saveInstall(app, null)
                val verified = withContext(Dispatchers.IO) {
                    if (previous != null) abandonInstall(app.packageManager.packageInstaller, previous.id)
                    verifyApk(app, apk)
                }
                if (!verified) {
                    withContext(Dispatchers.IO) { check(app, manual = true) }
                    return@runOperation
                }
                report(UpdateState.Installing(version))
                try {
                    withContext(Dispatchers.IO) { commitInstall(app, apk, version) }
                    watchInstall(app)
                } catch (e: CancellationException) {
                    throw e
                } catch (e: Exception) {
                    if (installInProgress()) {
                        finishInstall(app, InstallResult("INSTALL_ERROR", "Android couldn't start the install", e.message, version = version))
                    }
                }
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
            val current = state.value as? UpdateState.NeedsPermission ?: return
            finishInstall(context, InstallResult("INSTALL_ERROR", "Couldn't open install permission settings", e.message, version = current.version), keepSession = true)
        }
    }

    fun openReleasesPage(context: Context): Boolean {
        val intent = Intent(Intent.ACTION_VIEW, Uri.parse("https://github.com/${BuildConfig.UPDATE_REPO}/releases/latest"))
            .addCategory(Intent.CATEGORY_BROWSABLE)
            .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
        return try {
            context.startActivity(intent)
            true
        } catch (_: ActivityNotFoundException) {
            Toast.makeText(context, "Couldn't open the GitHub releases page", Toast.LENGTH_LONG).show()
            false
        }
    }

    private fun report(state: UpdateState) {
        mutableState.value = state
    }

    private fun prefs(context: Context): SharedPreferences = context.getSharedPreferences("updater", Context.MODE_PRIVATE)

    private fun restoreInstall(context: Context) {
        val prefs = prefs(context)
        val result = prefs.getString(LAST_INSTALL_RESULT, null)?.let { value ->
            runCatching { InstallResult.fromJson(value) }.getOrNull()
        }
        mutableLastInstallResult.value = result
        val id = prefs.getInt(INSTALL_SESSION, NO_INSTALL_SESSION)
        val version = prefs.getString(INSTALL_VERSION, null)
        if (id != NO_INSTALL_SESSION && version != null) {
            if (isNewer(version, BuildConfig.VERSION_NAME)) {
                val waiting = prefs.getBoolean(INSTALL_WAITING, false)
                activeInstall = InstallAttempt(id, version, waiting)
                val failed = result?.takeIf { it.sessionId == id }?.retryState(BuildConfig.VERSION_NAME)
                report(failed ?: if (waiting) {
                    UpdateState.WaitingForConfirmation(version)
                } else {
                    UpdateState.Installing(version)
                })
                return
            }
            saveInstall(context, null)
        }
        result?.retryState(BuildConfig.VERSION_NAME)?.let(::report)
    }

    private fun saveInstall(context: Context, attempt: InstallAttempt?, result: InstallResult? = null) {
        val editor = prefs(context).edit()
        if (attempt == null) {
            editor.remove(INSTALL_SESSION).remove(INSTALL_VERSION).remove(INSTALL_WAITING)
        } else {
            editor.putInt(INSTALL_SESSION, attempt.id).putString(INSTALL_VERSION, attempt.version)
                .putBoolean(INSTALL_WAITING, attempt.waitingForConfirmation)
        }
        if (result != null) editor.putString(LAST_INSTALL_RESULT, result.toJson())
        // Save before handing off to Android, which can replace this process during an update.
        if (!editor.commit()) Log.w(INSTALL_LOG_TAG, "Couldn't persist updater install state")
        activeInstall = attempt
        if (result != null) mutableLastInstallResult.value = result
    }

    private fun installInProgress(): Boolean = state.value is UpdateState.Installing || state.value is UpdateState.WaitingForConfirmation

    private fun watchInstall(context: Context) {
        installTimeout?.cancel()
        if (!resumed || activeInstall == null || !installInProgress()) return
        installTimeout = scope.launch {
            delay(INSTALL_TIMEOUT_MS)
            val attempt = activeInstall ?: return@launch
            Log.i(INSTALL_LOG_TAG, "No final install status for session ${attempt.id}")
            finishInstall(context, InstallResult(CONFIRMATION_TIMEOUT, "The install didn't finish"), keepSession = true)
        }
    }

    internal fun receiveInstallStatus(context: Context, result: InstallResult, confirmation: (() -> Intent?)?) {
        val attempt = activeInstall
        if (attempt == null || attempt.id != result.sessionId) {
            // After package replacement the app may have already cleared the old session on startup.
            if (attempt == null && result.statusName == "STATUS_SUCCESS" &&
                (result.version == null || result.version == BuildConfig.VERSION_NAME)
            ) {
                saveInstall(context, null, result.copy(version = BuildConfig.VERSION_NAME))
            }
            return
        }
        if (confirmation == null) {
            finishInstall(context, result)
            return
        }
        if (!installInProgress()) return

        try {
            val prompt = confirmation()
            if (prompt == null) {
                finishInstall(context, result.copy(message = "Install confirmation is unavailable"), keepSession = true)
                return
            }
            saveInstall(context, attempt.copy(waitingForConfirmation = true))
            report(UpdateState.WaitingForConfirmation(attempt.version))
            watchInstall(context)
            context.startActivity(prompt.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK))
        } catch (e: Exception) {
            Log.i(INSTALL_LOG_TAG, "Couldn't open install confirmation", e)
            finishInstall(context, result.copy(message = "Couldn't open install confirmation"), keepSession = true)
        }
    }

    private fun finishInstall(context: Context, result: InstallResult, keepSession: Boolean = false) {
        installTimeout?.cancel()
        val attempt = activeInstall
        val recorded = result.copy(version = attempt?.version ?: result.version, sessionId = attempt?.id ?: result.sessionId)
        saveInstall(context, attempt.takeIf { keepSession }, recorded)
        report(if (recorded.statusName == "STATUS_SUCCESS") {
            UpdateState.UpToDate(recorded.version ?: BuildConfig.VERSION_NAME)
        } else {
            UpdateState.Failed(recorded.message, recorded.version)
        })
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

    private suspend fun runOperation(action: suspend () -> Unit) {
        // Coalesce concurrent checks and installs, including Activity.onStop during a manual install.
        if (!operation.tryLock()) return
        try {
            if (!installInProgress()) action()
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            val retryVersion = lastInstallResult.value?.retryState(BuildConfig.VERSION_NAME)?.retryVersion
            report(UpdateState.Failed(e.message ?: "Update failed", retryVersion))
        } finally {
            operation.unlock()
        }
    }

    private fun check(context: Context, manual: Boolean) {
        val prefs = prefs(context)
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
        if (!verifyApk(context, apk)) {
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
        val failed = lastInstallResult.value?.takeIf { it.version == version }?.retryState(local)
        report(failed ?: UpdateState.Ready(version, release.opt("body") as? String ?: ""))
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
        if (!apk.isFile) return false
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

    private suspend fun commitInstall(context: Context, apk: File, version: String) {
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
                val callback = Intent(context, InstallReceiver::class.java)
                    .putExtra(PackageInstaller.EXTRA_SESSION_ID, sessionId)
                    .putExtra(EXTRA_UPDATE_VERSION, version)
                val result = PendingIntent.getBroadcast(context, sessionId, callback, flags)
                withContext(Dispatchers.Main.immediate) { saveInstall(context, InstallAttempt(sessionId, version)) }
                session.commit(result.intentSender)
            }
        } catch (e: Exception) {
            abandonInstall(installer, sessionId)
            throw e
        }
    }

    private fun abandonInstall(installer: PackageInstaller, sessionId: Int) {
        runCatching { installer.abandonSession(sessionId) }
    }
}
