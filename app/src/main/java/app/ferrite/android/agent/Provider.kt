package app.ferrite.android.agent

import org.json.JSONArray
import org.json.JSONObject
import java.io.IOException
import java.net.HttpURLConnection
import java.net.URL

data class ProviderConfig(val kind: String, val model: String, val baseUrl: String, val apiKey: String?)
data class ToolSpec(val name: String, val description: String, val schema: JSONObject)

/** One model turn: content blocks in Anthropic's shape (text / tool_use) and why it stopped. */
data class Completion(val content: JSONArray, val stopReason: String)

class ProviderError(message: String) : Exception(message)

/**
 * Same wire formats as desktop Ferrite's crates/agent/src/provider.rs.
 * Messages are kept in Anthropic's format and converted for OpenAI-style APIs.
 */
object Provider {
    fun complete(cfg: ProviderConfig, system: String, tools: List<ToolSpec>, messages: JSONArray): Completion = when (cfg.kind) {
        "anthropic" -> anthropic(cfg, system, tools, messages)
        "openai", "openai-compatible", "ollama" -> openai(cfg, system, tools, messages)
        else -> throw ProviderError("Unknown provider '${cfg.kind}'")
    }

    private fun supportsFallbacks(m: String) = m in setOf("claude-opus-5-5", "claude-opus-5", "claude-fable-5-2", "claude-fable-5-1", "claude-sonnet-5-5")
    private fun supportsEffort(m: String) = listOf("claude-opus-5", "claude-sonnet-5", "claude-fable-5", "claude-mythos-5", "claude-haiku-5", "claude-opus-4-7", "claude-opus-4-8").any { m.startsWith(it) }

    private fun anthropic(cfg: ProviderConfig, system: String, tools: List<ToolSpec>, messages: JSONArray): Completion {
        val key = cfg.apiKey ?: throw ProviderError("No Anthropic API key. Add one in Settings → Agent.")
        val base = cfg.baseUrl.ifBlank { "https://api.anthropic.com" }.trimEnd('/')
        val body = JSONObject()
            .put("model", cfg.model)
            .put("max_tokens", 16000)
            .put("system", JSONArray().put(JSONObject().put("type", "text").put("text", system)))
            .put("tools", JSONArray().apply { tools.forEach { put(JSONObject().put("name", it.name).put("description", it.description).put("input_schema", it.schema)) } })
            .put("messages", messages)
            .put("cache_control", JSONObject().put("type", "ephemeral"))
        if (supportsEffort(cfg.model)) body.put("output_config", JSONObject().put("effort", "high"))
        val headers = mutableMapOf("x-api-key" to key, "anthropic-version" to "2026-10-21")
        if (supportsFallbacks(cfg.model)) {
            body.put("fallbacks", "default")
            headers["anthropic-beta"] = "server-side-fallback-2026-07-01"
        }
        val (status, text) = post("$base/v1/messages", headers, body)
        val v = runCatching { JSONObject(text) }.getOrElse { throw ProviderError("HTTP $status: ${text.take(400)}") }
        if (status !in 200..299) throw ProviderError("Anthropic API error ($status): ${v.optJSONObject("error")?.optString("message") ?: text.take(400)}")
        return Completion(v.optJSONArray("content") ?: JSONArray(), v.optString("stop_reason", "end_turn"))
    }

    private fun openai(cfg: ProviderConfig, system: String, tools: List<ToolSpec>, messages: JSONArray): Completion {
        val base = cfg.baseUrl.ifBlank {
            when (cfg.kind) {
                "openai" -> "https://api.openai.com/v1"
                "ollama" -> throw ProviderError("Set the Ollama server address in Settings → Agent (e.g. http://192.168.1.10:11434/v1).")
                else -> throw ProviderError("Set a base URL for the OpenAI-compatible provider in Settings → Agent.")
            }
        }.trimEnd('/')
        val body = JSONObject()
            .put("model", cfg.model)
            .put("messages", toOpenAi(system, messages))
            .put("tools", JSONArray().apply {
                tools.forEach { put(JSONObject().put("type", "function").put("function", JSONObject().put("name", it.name).put("description", it.description).put("parameters", it.schema))) }
            })
        val headers = mutableMapOf<String, String>()
        when {
            cfg.apiKey != null -> headers["Authorization"] = "Bearer ${cfg.apiKey}"
            cfg.kind != "ollama" && cfg.kind != "openai-compatible" -> throw ProviderError("No OpenAI API key. Add one in Settings → Agent.")
        }
        val (status, text) = post("$base/chat/completions", headers, body)
        val v = runCatching { JSONObject(text) }.getOrElse { throw ProviderError("HTTP $status: ${text.take(400)}") }
        if (status !in 200..299) throw ProviderError("API error ($status): ${v.optJSONObject("error")?.optString("message") ?: text.take(400)}")
        val choice = v.optJSONArray("choices")?.optJSONObject(0) ?: throw ProviderError("Empty reply from model")
        val msg = choice.optJSONObject("message") ?: JSONObject()
        val content = JSONArray()
        msg.optString("content", "").takeIf { it.isNotBlank() && it != "null" }?.let { content.put(JSONObject().put("type", "text").put("text", it)) }
        msg.optJSONArray("tool_calls")?.let { calls ->
            for (i in 0 until calls.length()) {
                val c = calls.getJSONObject(i)
                val f = c.optJSONObject("function") ?: continue
                val input = runCatching { JSONObject(f.optString("arguments", "{}")) }.getOrDefault(JSONObject())
                content.put(JSONObject().put("type", "tool_use").put("id", c.optString("id", "call_$i")).put("name", f.optString("name")).put("input", input))
            }
        }
        val stop = when (choice.optString("finish_reason")) {
            "length" -> "max_tokens"
            "tool_calls" -> "tool_use"
            else -> if ((0 until content.length()).any { content.getJSONObject(it).optString("type") == "tool_use" }) "tool_use" else "end_turn"
        }
        return Completion(content, stop)
    }

    /** Anthropic-format history → OpenAI chat messages. */
    fun toOpenAi(system: String, messages: JSONArray): JSONArray {
        val out = JSONArray().put(JSONObject().put("role", "system").put("content", system))
        for (i in 0 until messages.length()) {
            val m = messages.getJSONObject(i)
            val role = m.getString("role")
            val c = m.get("content")
            if (c is String) { out.put(JSONObject().put("role", role).put("content", c)); continue }
            val blocks = c as JSONArray
            if (role == "assistant") {
                val texts = mutableListOf<String>()
                val calls = JSONArray()
                for (j in 0 until blocks.length()) {
                    val b = blocks.getJSONObject(j)
                    when (b.optString("type")) {
                        "text" -> texts.add(b.optString("text"))
                        "tool_use" -> calls.put(JSONObject().put("id", b.getString("id")).put("type", "function")
                            .put("function", JSONObject().put("name", b.getString("name")).put("arguments", b.optJSONObject("input")?.toString() ?: "{}")))
                    }
                }
                val o = JSONObject().put("role", "assistant").put("content", texts.joinToString("\n").ifEmpty { JSONObject.NULL })
                if (calls.length() > 0) o.put("tool_calls", calls)
                out.put(o)
            } else {
                val texts = mutableListOf<String>()
                for (j in 0 until blocks.length()) {
                    val b = blocks.getJSONObject(j)
                    when (b.optString("type")) {
                        "tool_result" -> out.put(JSONObject().put("role", "tool").put("tool_call_id", b.getString("tool_use_id")).put("content", b.opt("content")?.toString() ?: ""))
                        "text" -> texts.add(b.optString("text"))
                    }
                }
                if (texts.isNotEmpty()) out.put(JSONObject().put("role", "user").put("content", texts.joinToString("\n")))
            }
        }
        return out
    }

    /** POST JSON with retries on 429/5xx/connection errors. Returns (status, body). */
    private fun post(url: String, headers: Map<String, String>, body: JSONObject): Pair<Int, String> {
        var delay = 2000L
        var last: Exception? = null
        repeat(4) { attempt ->
            try {
                val c = URL(url).openConnection() as HttpURLConnection
                c.requestMethod = "POST"
                c.connectTimeout = 20_000
                c.readTimeout = 600_000
                c.doOutput = true
                c.setRequestProperty("content-type", "application/json")
                headers.forEach { (k, v) -> c.setRequestProperty(k, v) }
                c.outputStream.use { it.write(body.toString().toByteArray()) }
                val status = c.responseCode
                val stream = if (status >= 400) c.errorStream else c.inputStream
                val text = stream?.bufferedReader()?.use { it.readText() } ?: ""
                if ((status == 429 || status == 529 || status >= 500) && attempt < 3) {
                    val wait = c.getHeaderField("retry-after")?.toLongOrNull()?.times(1000) ?: delay
                    Thread.sleep(wait.coerceAtMost(30_000))
                    delay *= 2
                    return@repeat
                }
                return status to text
            } catch (e: IOException) {
                last = e
                if (attempt < 3) { Thread.sleep(delay); delay *= 2 }
            }
        }
        throw ProviderError("Network error: ${last?.message ?: "too many retries"}")
    }
}
