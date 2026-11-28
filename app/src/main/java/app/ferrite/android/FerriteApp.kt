package app.ferrite.android

import android.app.Application
import app.ferrite.android.data.Library
import app.ferrite.android.data.Secrets
import app.ferrite.android.data.SettingsStore
import app.ferrite.android.engine.AdBlock
import app.ferrite.android.update.Updater
import app.ferrite.android.privacy.PrivateIdentity

class FerriteApp : Application() {
    lateinit var settings: SettingsStore
        private set
    lateinit var library: Library
        private set
    lateinit var secrets: Secrets
        private set

    override fun onCreate() {
        super.onCreate()
        // GeckoView runs some of its own processes with this Application class; keep them light.
        if (!isMainProcess()) return
        PrivateIdentity.cleanStaleProfiles()
        settings = SettingsStore(this)
        library = Library(this)
        secrets = Secrets(this)
        Thread { AdBlock.load(this) }.start()
        Updater.start(this) { settings.value.autoUpdate }
    }

    private fun isMainProcess(): Boolean = getProcessName() == packageName
}
