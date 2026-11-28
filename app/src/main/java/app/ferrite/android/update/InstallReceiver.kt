package app.ferrite.android.update

import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.content.pm.PackageInstaller
import android.os.Build
import android.util.Log

internal fun installStatus(status: Int): Pair<String, String> = when (status) {
    PackageInstaller.STATUS_PENDING_USER_ACTION -> "STATUS_PENDING_USER_ACTION" to "Waiting for Android install confirmation"
    PackageInstaller.STATUS_SUCCESS -> "STATUS_SUCCESS" to "Update installed successfully"
    PackageInstaller.STATUS_FAILURE_ABORTED -> "STATUS_FAILURE_ABORTED" to
        "Android cancelled the install (it may have been blocked by Play Protect or a security setting)"
    PackageInstaller.STATUS_FAILURE_BLOCKED -> "STATUS_FAILURE_BLOCKED" to "The install was blocked by the system or by device policy"
    PackageInstaller.STATUS_FAILURE_CONFLICT -> "STATUS_FAILURE_CONFLICT" to
        "The update conflicts with the installed app (different signature or a work-profile copy)"
    PackageInstaller.STATUS_FAILURE_INCOMPATIBLE -> "STATUS_FAILURE_INCOMPATIBLE" to "The update is incompatible with this device"
    PackageInstaller.STATUS_FAILURE_INVALID -> "STATUS_FAILURE_INVALID" to "Android found the update APK invalid"
    PackageInstaller.STATUS_FAILURE_STORAGE -> "STATUS_FAILURE_STORAGE" to "There isn't enough storage to install the update"
    PackageInstaller.STATUS_FAILURE_TIMEOUT -> "STATUS_FAILURE_TIMEOUT" to "Android timed out while installing the update"
    PackageInstaller.STATUS_FAILURE -> "STATUS_FAILURE" to "Android couldn't install the update"
    else -> "UNKNOWN_STATUS_$status" to "Android couldn't install the update"
}

class InstallReceiver : BroadcastReceiver() {
    @Suppress("DEPRECATION")
    override fun onReceive(context: Context, intent: Intent) {
        val status = intent.getIntExtra(PackageInstaller.EXTRA_STATUS, PackageInstaller.STATUS_FAILURE)
        val (name, message) = installStatus(status)
        val extras = intent.extras?.let { bundle ->
            bundle.keySet().sorted().joinToString { key -> "$key=${bundle.get(key)}" }
        }.orEmpty()
        Log.i(INSTALL_LOG_TAG, "$name ($status) extras=[$extras]")

        val result = InstallResult(
            statusName = name,
            message = message,
            statusMessage = intent.getStringExtra(PackageInstaller.EXTRA_STATUS_MESSAGE),
            otherPackageName = intent.getStringExtra(PackageInstaller.EXTRA_OTHER_PACKAGE_NAME),
            storagePath = intent.getStringExtra(PackageInstaller.EXTRA_STORAGE_PATH),
            version = intent.getStringExtra(EXTRA_UPDATE_VERSION),
            sessionId = intent.getIntExtra(PackageInstaller.EXTRA_SESSION_ID, NO_INSTALL_SESSION),
        )
        val confirmation: (() -> Intent?)? = if (status == PackageInstaller.STATUS_PENDING_USER_ACTION) {
            {
                if (Build.VERSION.SDK_INT >= 33) {
                    intent.getParcelableExtra(Intent.EXTRA_INTENT, Intent::class.java)
                } else {
                    intent.getParcelableExtra<Intent>(Intent.EXTRA_INTENT)
                }
            }
        } else null
        Updater.receiveInstallStatus(context.applicationContext, result, confirmation)
    }
}
