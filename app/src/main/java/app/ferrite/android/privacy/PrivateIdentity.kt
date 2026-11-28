package app.ferrite.android.privacy

import android.content.Context
import android.util.Log
import androidx.webkit.CustomHeader
import androidx.webkit.Profile
import androidx.webkit.ProfileStore
import androidx.webkit.WebStorageCompat
import androidx.webkit.WebViewFeature
import kotlinx.coroutines.CompletableDeferred
import org.json.JSONArray
import java.net.URLDecoder
import java.security.SecureRandom
import java.util.UUID

/** One disposable profile per engine, shared by all its tabs in a private window. */
class PrivateIdentity {
    val id = "private-${UUID.randomUUID()}"
    private val random = SecureRandom()
    private val seed = random.nextInt().toUInt()
    private var profile: Profile? = null
    var profileSendsGpc = false
        private set

    fun engine(default: String, randomize: Boolean, tor: Boolean): String = when {
        !supportsChromium(tor) -> "firefox"
        randomize -> if (random.nextBoolean()) "firefox" else "chromium"
        else -> default
    }

    fun webProfile(): String {
        val created = profile ?: ProfileStore.getInstance().getOrCreateProfile(id).also { newProfile ->
            profile = newProfile
            if (WebViewFeature.isFeatureSupported(WebViewFeature.CUSTOM_REQUEST_HEADERS)) {
                profileSendsGpc = addHeader(newProfile, "Sec-GPC", "1")
                addHeader(newProfile, "Accept-Language", ACCEPT_LANGUAGE)
            }
        }
        // Check even when a previous attempt to configure this profile failed.
        created.serviceWorkerController.serviceWorkerWebSettings.blockNetworkLoads = true
        return id
    }

    fun destroy(): CompletableDeferred<Unit>? {
        val created = profile ?: return null
        profile = null
        try {
            ProfileStore.getInstance().deleteProfile(id)
            return null
        } catch (_: IllegalStateException) {
            // WebView keeps loaded profiles in memory. Wipe the contents now and
            // remove the empty profile directory on the next process start.
            val complete = CompletableDeferred<Unit>()
            try {
                WebStorageCompat.deleteBrowsingData(created.webStorage) { complete.complete(Unit) }
            } catch (e: Exception) {
                complete.completeExceptionally(e)
            }
            return complete
        }
    }

    fun userAgent(default: String): String {
        val major = Regex("""Chrome/(\d+)""").find(default)?.groupValues?.get(1) ?: return default
        return "Mozilla/5.0 (Linux; Android 13; Pixel 6a) AppleWebKit/537.36 " +
            "(KHTML, like Gecko) Chrome/$major.0.0.0 Mobile Safari/537.36"
    }

    fun shield(context: Context): String = context.assets.open("private_shield.js")
        .bufferedReader().use { it.readText() }
        .replace("__SEED__", seed.toString())
        .replace("__PARAMS__", JSONArray(TRACKING_PARAMS.toList()).toString())

    private fun addHeader(profile: Profile, name: String, value: String) = runCatching {
        profile.addCustomHeader(CustomHeader(name, value, setOf("*")))
    }.onFailure {
        Log.w("Ferrite", "Private WebView could not register the $name header", it)
    }.isSuccess

    companion object {
        const val ACCEPT_LANGUAGE = "en-US,en;q=0.9"

        fun supportsChromium(tor: Boolean): Boolean =
            !tor && WebViewFeature.isFeatureSupported(WebViewFeature.MULTI_PROFILE) &&
                WebViewFeature.isFeatureSupported(WebViewFeature.DOCUMENT_START_SCRIPT) &&
                WebViewFeature.isFeatureSupported(WebViewFeature.DELETE_BROWSING_DATA)

        fun cleanStaleProfiles() {
            runCatching {
                if (!WebViewFeature.isFeatureSupported(WebViewFeature.MULTI_PROFILE)) return
                val store = ProfileStore.getInstance()
                store.getAllProfileNames().filter { it.startsWith("private-") }.forEach { name ->
                    runCatching { store.deleteProfile(name) }
                        .onFailure { Log.w("Ferrite", "Could not remove a temporary WebView profile", it) }
                }
            }.onFailure { Log.w("Ferrite", "Could not check for old WebView profiles", it) }
        }
    }
}

internal val TRACKING_PARAMS = setOf(
    "utm_source", "utm_medium", "utm_campaign", "utm_term", "utm_content", "utm_id", "utm_name",
    "fbclid", "gclid", "gclsrc", "dclid", "gbraid", "wbraid", "msclkid", "mc_eid", "mc_cid",
    "igshid", "yclid", "twclid", "ttclid", "li_fat_id", "_hsenc", "_hsmi", "mkt_tok",
    "oly_anon_id", "oly_enc_id", "vero_id", "wickedid", "rb_clickid", "s_cid", "ref_src",
    "si", "spm", "scm",
)

/** Remove only known trackers and leave the original encoding of all other fields intact. */
fun stripTracking(url: String): String {
    if (!url.startsWith("https://", ignoreCase = true) && !url.startsWith("http://", ignoreCase = true)) return url
    val fragment = url.indexOf('#').takeIf { it >= 0 } ?: url.length
    val separator = url.indexOf('?')
    if (separator < 0 || separator >= fragment) return url
    val pairs = url.substring(separator + 1, fragment).split('&')
    val kept = pairs.filter { pair ->
        val key = pair.substringBefore('=')
        val decoded = runCatching { URLDecoder.decode(key, "UTF-8") }.getOrDefault(key)
        decoded.lowercase() !in TRACKING_PARAMS
    }
    if (kept.size == pairs.size) return url
    val query = if (kept.isEmpty()) "" else kept.joinToString("&", prefix = "?")
    return url.substring(0, separator) + query + url.substring(fragment)
}
