package app.ferrite.android.data

import android.content.Context
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import org.json.JSONArray
import org.json.JSONObject
import java.io.File
import java.util.concurrent.Executors

data class HistoryEntry(val url: String, val title: String, val ts: Long)
data class Bookmark(val url: String, val title: String, val ts: Long)

/** Session tab, saved so tabs come back after a restart or an update. */
data class SavedTab(val url: String, val title: String, val engine: String, val markdown: Boolean = false)

/**
 * History, bookmarks and the open-tab session, as small JSON files in filesDir.
 * Writes happen on one background thread so the UI never blocks on disk.
 */
class Library(context: Context) {
    private val dir = context.filesDir
    private val io = Executors.newSingleThreadExecutor()

    private val _history = MutableStateFlow(loadList(File(dir, "history.json")) { HistoryEntry(it.getString("url"), it.optString("title"), it.optLong("ts")) })
    val history: StateFlow<List<HistoryEntry>> = _history

    private val _bookmarks = MutableStateFlow(loadList(File(dir, "bookmarks.json")) { Bookmark(it.getString("url"), it.optString("title"), it.optLong("ts")) })
    val bookmarks: StateFlow<List<Bookmark>> = _bookmarks

    fun addHistory(url: String, title: String) {
        if (url.isBlank() || url.startsWith("ferrite:") || url == "about:blank") return
        val now = System.currentTimeMillis()
        val cur = _history.value
        // Same page again within a few minutes just refreshes the entry.
        val rest = cur.filterIndexed { i, e -> !(e.url == url && (i < 3 || now - e.ts < 300_000)) }
        _history.value = (listOf(HistoryEntry(url, title.ifBlank { cur.firstOrNull { it.url == url }?.title ?: "" }, now)) + rest).take(5000)
        save("history.json", _history.value) { JSONObject().put("url", it.url).put("title", it.title).put("ts", it.ts) }
    }

    fun updateTitle(url: String, title: String) {
        val cur = _history.value
        val first = cur.firstOrNull() ?: return
        if (first.url == url && first.title != title && title.isNotBlank()) {
            _history.value = listOf(first.copy(title = title)) + cur.drop(1)
            save("history.json", _history.value) { JSONObject().put("url", it.url).put("title", it.title).put("ts", it.ts) }
        }
    }

    fun clearHistory() {
        _history.value = emptyList()
        save("history.json", emptyList<HistoryEntry>()) { JSONObject() }
    }

    fun deleteHistory(e: HistoryEntry) {
        _history.value = _history.value.filterNot { it == e }
        save("history.json", _history.value) { JSONObject().put("url", it.url).put("title", it.title).put("ts", it.ts) }
    }

    fun isBookmarked(url: String) = _bookmarks.value.any { it.url == url }

    fun toggleBookmark(url: String, title: String): Boolean {
        val on = isBookmarked(url)
        _bookmarks.value = if (on) _bookmarks.value.filterNot { it.url == url }
        else listOf(Bookmark(url, title.ifBlank { url }, System.currentTimeMillis())) + _bookmarks.value
        save("bookmarks.json", _bookmarks.value) { JSONObject().put("url", it.url).put("title", it.title).put("ts", it.ts) }
        return !on
    }

    fun loadSession(): Pair<List<SavedTab>, Int> {
        val o = runCatching { JSONObject(File(dir, "session.json").readText()) }.getOrNull() ?: return emptyList<SavedTab>() to 0
        val arr = o.optJSONArray("tabs") ?: JSONArray()
        val tabs = (0 until arr.length()).mapNotNull { i ->
            arr.optJSONObject(i)?.let {
                SavedTab(it.optString("url"), it.optString("title"), it.optString("engine", "chromium"), it.optBoolean("markdown"))
            }
        }.filter { it.url.isNotBlank() }
        return tabs to o.optInt("active", 0).coerceIn(0, (tabs.size - 1).coerceAtLeast(0))
    }

    fun saveSession(tabs: List<SavedTab>, active: Int) {
        val o = JSONObject().put("active", active).put("tabs", JSONArray().apply {
            tabs.forEach { tab ->
                put(JSONObject().put("url", tab.url).put("title", tab.title).put("engine", tab.engine).apply {
                    if (tab.markdown) put("markdown", true)
                })
            }
        })
        io.execute { writeAtomic(File(dir, "session.json"), o.toString()) }
    }

    private fun <T> save(name: String, items: List<T>, f: (T) -> JSONObject) {
        val text = JSONArray().apply { items.forEach { put(f(it)) } }.toString()
        io.execute { writeAtomic(File(dir, name), text) }
    }

    private fun <T> loadList(file: File, f: (JSONObject) -> T): List<T> = runCatching {
        val arr = JSONArray(file.readText())
        (0 until arr.length()).mapNotNull { i -> runCatching { f(arr.getJSONObject(i)) }.getOrNull() }
    }.getOrDefault(emptyList())
}
