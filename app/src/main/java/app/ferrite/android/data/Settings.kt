package app.ferrite.android.data

import android.content.Context
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import org.json.JSONArray
import org.json.JSONObject
import java.io.File

data class EngineRule(val pattern: String, val engine: String)

/**
 * User settings, mirrored from desktop Ferrite's config.toml where it makes
 * sense on a phone. Stored as JSON in filesDir/config.json; app updates keep
 * filesDir, so settings survive every update. Unknown keys are preserved.
 */
data class Settings(
    val engine: String = "chromium", // chromium | firefox
    val theme: String = "chromium-dark",
    val search: String = "https://duckduckgo.com/?q=%s",
    val homepage: String = "ferrite://newtab",
    val blockAds: Boolean = true,
    val restoreSession: Boolean = true,
    val toolbarBottom: Boolean = true,
    val desktopMode: Boolean = false,
    val engineRules: List<EngineRule> = emptyList(),
    val agentProvider: String = "anthropic", // anthropic | openai | openai-compatible | ollama
    val agentModel: String = "claude-opus-5-5",
    val agentBaseUrl: String = "",
    val agentMaxTurns: Int = 40,
    val privacyRandomEngine: Boolean = true,
    val privacyTor: Boolean = false,
    val privacyAgent: Boolean = false,
    val autoUpdate: Boolean = true,
    val autoInstall: Boolean = true,
) {
    fun toJson(base: JSONObject = JSONObject()): JSONObject = base.apply {
        put("engine", engine)
        put("theme", theme)
        put("search", search)
        put("homepage", homepage)
        put("block_ads", blockAds)
        put("restore_session", restoreSession)
        put("toolbar_bottom", toolbarBottom)
        put("desktop_mode", desktopMode)
        put("engine_rules", JSONArray().apply {
            engineRules.forEach { put(JSONObject().put("pattern", it.pattern).put("engine", it.engine)) }
        })
        put("agent", JSONObject().apply {
            put("provider", agentProvider)
            put("model", agentModel)
            put("base_url", agentBaseUrl)
            put("max_turns", agentMaxTurns)
        })
        put("privacy", (optJSONObject("privacy") ?: JSONObject()).apply {
            put("random_engine", privacyRandomEngine)
            put("tor", privacyTor)
            put("agent", privacyAgent)
        })
        put("updates", JSONObject().put("auto_check", autoUpdate).put("auto_install", autoInstall))
    }

    companion object {
        fun fromJson(o: JSONObject): Settings {
            val d = Settings()
            val a = o.optJSONObject("agent") ?: JSONObject()
            val p = o.optJSONObject("privacy") ?: JSONObject()
            val u = o.optJSONObject("updates") ?: JSONObject()
            val rules = o.optJSONArray("engine_rules")?.let { arr ->
                (0 until arr.length()).mapNotNull { i ->
                    arr.optJSONObject(i)?.let { r -> EngineRule(r.optString("pattern"), r.optString("engine", "chromium")) }
                }.filter { it.pattern.isNotBlank() }
            } ?: d.engineRules
            return Settings(
                engine = o.optString("engine", d.engine).let { if (it == "firefox") "firefox" else "chromium" },
                theme = o.optString("theme", d.theme),
                search = o.optString("search", d.search),
                homepage = o.optString("homepage", d.homepage),
                blockAds = o.optBoolean("block_ads", d.blockAds),
                restoreSession = o.optBoolean("restore_session", d.restoreSession),
                toolbarBottom = o.optBoolean("toolbar_bottom", d.toolbarBottom),
                desktopMode = o.optBoolean("desktop_mode", d.desktopMode),
                engineRules = rules,
                agentProvider = a.optString("provider", d.agentProvider),
                agentModel = a.optString("model", d.agentModel),
                agentBaseUrl = a.optString("base_url", d.agentBaseUrl),
                agentMaxTurns = a.optInt("max_turns", d.agentMaxTurns).coerceIn(1, 200),
                privacyRandomEngine = p.optBoolean("random_engine", d.privacyRandomEngine),
                privacyTor = p.optBoolean("tor", d.privacyTor),
                privacyAgent = p.optBoolean("agent", d.privacyAgent),
                autoUpdate = u.optBoolean("auto_check", d.autoUpdate),
                autoInstall = u.optBoolean("auto_install", d.autoInstall),
            )
        }
    }
}

/** Engine for a URL: first matching rule (host suffix, or `*` glob over the URL), else the default. */
fun Settings.engineFor(url: String): String {
    val host = runCatching { android.net.Uri.parse(url).host }.getOrNull()?.lowercase() ?: ""
    for (r in engineRules) {
        if (ruleMatches(r.pattern, url, host)) return r.engine
    }
    return engine
}

fun ruleMatches(pattern: String, url: String, host: String): Boolean {
    val p = pattern.trim().lowercase()
    if (p.isEmpty()) return false
    if (p.contains('*')) {
        val rx = Regex(p.split('*').joinToString(".*") { Regex.escape(it) })
        return rx.matches(url.lowercase())
    }
    return host == p || host.endsWith(".$p")
}

class SettingsStore(context: Context) {
    private val file = File(context.filesDir, "config.json")
    private var raw: JSONObject = runCatching { JSONObject(file.readText()) }.getOrDefault(JSONObject())
    private val _state = MutableStateFlow(Settings.fromJson(raw))
    val state: StateFlow<Settings> = _state
    val value: Settings get() = _state.value

    @Synchronized
    fun update(f: (Settings) -> Settings) {
        val next = f(_state.value)
        if (next == _state.value) return
        _state.value = next
        raw = next.toJson(raw)
        writeAtomic(file, raw.toString(2))
    }
}

fun writeAtomic(file: File, text: String) {
    runCatching {
        file.parentFile?.mkdirs()
        val tmp = File(file.parentFile, file.name + ".tmp")
        tmp.writeText(text)
        if (!tmp.renameTo(file)) {
            file.writeText(text)
            tmp.delete()
        }
    }
}
