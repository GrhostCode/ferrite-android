package app.ferrite.android.update

import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.content.pm.PackageInstaller
import android.os.Build

class InstallReceiver : BroadcastReceiver() {
    @Suppress("DEPRECATION")
    override fun onReceive(context: Context, intent: Intent) {
        when (intent.getIntExtra(PackageInstaller.EXTRA_STATUS, PackageInstaller.STATUS_FAILURE)) {
            PackageInstaller.STATUS_SUCCESS -> Unit
            PackageInstaller.STATUS_PENDING_USER_ACTION -> {
                try {
                    val confirmation = if (Build.VERSION.SDK_INT >= 33) {
                        intent.getParcelableExtra(Intent.EXTRA_INTENT, Intent::class.java)
                    } else {
                        intent.getParcelableExtra<Intent>(Intent.EXTRA_INTENT)
                    }
                    if (confirmation == null) {
                        Updater.report(UpdateState.Failed("Install confirmation is unavailable"))
                    } else {
                        context.startActivity(confirmation.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK))
                        // If Android blocks the prompt (app in background), the banner offers it again.
                        Updater.backToReady()
                    }
                } catch (e: Exception) {
                    Updater.report(UpdateState.Failed(e.message ?: "Couldn't open install confirmation"))
                }
            }
            PackageInstaller.STATUS_FAILURE_ABORTED -> Updater.backToReady()
            else -> {
                val message = intent.getStringExtra(PackageInstaller.EXTRA_STATUS_MESSAGE)
                Updater.report(UpdateState.Failed(message ?: "Update installation failed"))
            }
        }
    }
}
