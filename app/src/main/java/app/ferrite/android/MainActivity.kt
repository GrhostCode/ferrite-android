package app.ferrite.android

import android.app.DownloadManager
import android.content.ActivityNotFoundException
import android.content.Intent
import android.content.pm.PackageManager
import android.net.Uri
import android.os.Bundle
import android.os.Environment
import android.provider.MediaStore
import android.webkit.CookieManager
import android.webkit.URLUtil
import android.widget.Toast
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import androidx.activity.enableEdgeToEdge
import androidx.activity.result.contract.ActivityResultContracts
import androidx.core.content.ContextCompat
import androidx.core.content.FileProvider
import app.ferrite.android.agent.Agent
import app.ferrite.android.agent.AgentConfig
import app.ferrite.android.agent.ProviderConfig
import app.ferrite.android.browser.Browser
import app.ferrite.android.browser.Platform
import app.ferrite.android.browser.isMarkdownMime
import app.ferrite.android.engine.Gecko
import app.ferrite.android.engine.WebCookies
import app.ferrite.android.ui.BrowserScreen
import app.ferrite.android.ui.Themes
import app.ferrite.android.update.Updater
import java.io.File

class MainActivity : ComponentActivity(), Platform {
    private lateinit var browser: Browser
    private lateinit var agent: Agent
    private val app get() = application as FerriteApp

    private var fileCallback: ((List<Uri>?) -> Unit)? = null
    private var captureUri: Uri? = null
    private val pickFiles = registerForActivityResult(ActivityResultContracts.StartActivityForResult()) { r ->
        val cb = fileCallback
        fileCallback = null
        val data = r.data
        val uris = when {
            r.resultCode != RESULT_OK -> null
            data?.clipData != null -> (0 until data.clipData!!.itemCount).map { data.clipData!!.getItemAt(it).uri }
            data?.data != null -> listOf(data.data!!)
            captureUri != null -> listOf(captureUri!!)
            else -> null
        }
        captureUri = null
        cb?.invoke(uris)
    }

    private var permCallback: ((Boolean) -> Unit)? = null
    private val askPerms = registerForActivityResult(ActivityResultContracts.RequestMultiplePermissions()) { res ->
        val cb = permCallback
        permCallback = null
        cb?.invoke(res.values.any { it })
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        enableEdgeToEdge()
        browser = Browser(this, app.settings, app.library, this)
        browser.darkPages = Themes.byId(this, app.settings.value.theme).dark
        Gecko.setDark(browser.darkPages)
        Gecko.setBlockAds(app.settings.value.blockAds)
        agent = Agent(browser) {
            val s = app.settings.value
            AgentConfig(ProviderConfig(s.agentProvider, s.agentModel, s.agentBaseUrl, app.secrets.get(s.agentProvider)), s.agentMaxTurns)
        }
        browser.onBrowsingBoundary = agent::switchPrivacy
        browser.restoreOrStart(urlFrom(intent), markdown = isMarkdownIntent(intent))
        setContent { BrowserScreen(browser, agent, app.secrets) }
    }

    override fun onNewIntent(intent: Intent) {
        super.onNewIntent(intent)
        urlFrom(intent)?.let { browser.openIntent(it, markdown = isMarkdownIntent(intent)) }
    }

    private fun isMarkdownIntent(intent: Intent?): Boolean =
        intent?.action == Intent.ACTION_VIEW && intent.data?.scheme in setOf("content", "file") &&
            isMarkdownMime(intent.type)

    private fun urlFrom(intent: Intent?): String? = when (intent?.action) {
        Intent.ACTION_VIEW -> intent.dataString
        Intent.ACTION_WEB_SEARCH -> intent.getStringExtra("query")
        Intent.ACTION_SEND -> intent.getStringExtra(Intent.EXTRA_TEXT)?.trim()?.let { t ->
            Regex("https?://\\S+").find(t)?.value ?: t
        }
        else -> null
    }

    override fun onResume() {
        super.onResume()
        // Back from the "Install unknown apps" screen with permission granted: carry on installing.
        if (Updater.state.value is app.ferrite.android.update.UpdateState.NeedsPermission && packageManager.canRequestPackageInstalls()) {
            Updater.install(this)
        }
    }

    override fun onPause() {
        super.onPause()
        browser.saveSessionNow()
    }

    override fun onStop() {
        super.onStop()
        WebCookies.flushNow()
        // Install a downloaded update while Ferrite is in the background, so it never interrupts browsing.
        if (app.settings.value.autoInstall && Updater.state.value is app.ferrite.android.update.UpdateState.Ready &&
            !isChangingConfigurations && Updater.canInstallSilently(this)) {
            Updater.install(this)
        }
    }

    override fun onDestroy() {
        browser.destroy()
        agent.reset()
        super.onDestroy()
    }

    // ---- Platform ----

    override fun pickFiles(mimeTypes: List<String>, multiple: Boolean, capture: Boolean, allowCamera: Boolean, result: (List<Uri>?) -> Unit) {
        fileCallback?.invoke(null)
        fileCallback = result
        val types = mimeTypes.filter { it.contains('/') }.ifEmpty { listOf("*/*") }
        val pick = Intent(Intent.ACTION_GET_CONTENT).apply {
            addCategory(Intent.CATEGORY_OPENABLE)
            type = if (types.size == 1) types[0] else "*/*"
            if (types.size > 1) putExtra(Intent.EXTRA_MIME_TYPES, types.toTypedArray())
            putExtra(Intent.EXTRA_ALLOW_MULTIPLE, multiple)
        }
        val extras = mutableListOf<Intent>()
        if (allowCamera && types.any { it.startsWith("image/") } && packageManager.hasSystemFeature(PackageManager.FEATURE_CAMERA_ANY)) {
            val dir = File(cacheDir, "uploads").apply { mkdirs() }
            val f = File(dir, "photo-${System.currentTimeMillis()}.jpg")
            captureUri = FileProvider.getUriForFile(this, "$packageName.files", f)
            extras.add(Intent(MediaStore.ACTION_IMAGE_CAPTURE).putExtra(MediaStore.EXTRA_OUTPUT, captureUri).addFlags(Intent.FLAG_GRANT_WRITE_URI_PERMISSION))
        }
        val chooser = if (capture && extras.isNotEmpty()) extras[0] else Intent.createChooser(pick, null).apply {
            if (extras.isNotEmpty()) putExtra(Intent.EXTRA_INITIAL_INTENTS, extras.toTypedArray())
        }
        try {
            pickFiles.launch(chooser)
        } catch (e: ActivityNotFoundException) {
            fileCallback = null
            result(null)
        }
    }

    override fun requestPermissions(perms: List<String>, result: (Boolean) -> Unit) {
        val missing = perms.filter { ContextCompat.checkSelfPermission(this, it) != PackageManager.PERMISSION_GRANTED }
        if (missing.isEmpty()) { result(true); return }
        permCallback?.invoke(false)
        permCallback = result
        askPerms.launch(missing.toTypedArray())
    }

    override fun download(url: String, userAgent: String?, contentDisposition: String?, mime: String?) {
        if (url.startsWith("blob:") || url.startsWith("data:")) {
            toast("This download type isn't supported yet")
            return
        }
        try {
            val name = URLUtil.guessFileName(url, contentDisposition, mime)
            val req = DownloadManager.Request(Uri.parse(url))
                .setTitle(name)
                .setMimeType(mime)
                .setNotificationVisibility(DownloadManager.Request.VISIBILITY_VISIBLE_NOTIFY_COMPLETED)
                .setDestinationInExternalPublicDir(Environment.DIRECTORY_DOWNLOADS, name)
            CookieManager.getInstance().getCookie(url)?.let { req.addRequestHeader("Cookie", it) }
            userAgent?.let { req.addRequestHeader("User-Agent", it) }
            (getSystemService(DOWNLOAD_SERVICE) as DownloadManager).enqueue(req)
            toast("Downloading $name")
        } catch (e: Exception) {
            toast("Download failed: ${e.message}")
        }
    }

    override fun openExternal(url: String): Boolean {
        return try {
            val intent = if (url.startsWith("intent:")) Intent.parseUri(url, Intent.URI_INTENT_SCHEME) else Intent(Intent.ACTION_VIEW, Uri.parse(url))
            intent.addCategory(Intent.CATEGORY_BROWSABLE)
            intent.component = null
            intent.selector = null
            try {
                startActivity(intent)
            } catch (e: ActivityNotFoundException) {
                // intent: links may carry a web fallback.
                val fallback = intent.getStringExtra("browser_fallback_url")
                if (fallback != null) browser.active?.let { browser.navigate(it, fallback) } else toast("No app can open this link")
            }
            true
        } catch (e: Exception) {
            false
        }
    }

    override fun toast(text: String) {
        Toast.makeText(this, text, Toast.LENGTH_SHORT).show()
    }
}
