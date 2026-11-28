package app.ferrite.android.ui

import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Close
import androidx.compose.material.icons.filled.Delete
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import app.ferrite.android.browser.Browser
import app.ferrite.android.browser.displayHost
import java.text.DateFormat
import java.util.Calendar
import java.util.Date

@Composable
fun HistoryScreen(browser: Browser, onBack: () -> Unit, onOpen: (String) -> Unit) {
    val history by browser.library.history.collectAsState()
    var q by remember { mutableStateOf("") }
    val shown = remember(history, q) { if (q.isBlank()) history else history.filter { it.title.contains(q, true) || it.url.contains(q, true) } }
    val groups = remember(shown) { shown.take(1000).groupBy { dayLabel(it.ts) } }
    ScreenScaffold("History", onBack) {
        Column(Modifier.fillMaxSize()) {
            SearchField(q, { q = it }, "Search history")
            LazyColumn(Modifier.weight(1f)) {
                if (shown.isEmpty()) item { Dim(if (q.isBlank()) "Pages you visit show up here." else "No matches.", Modifier.padding(20.dp)) }
                groups.forEach { (day, entries) ->
                    item(key = "h-$day") { SectionTitle(day) }
                    items(entries, key = { "${it.url}@${it.ts}" }) { e ->
                        LinkRow(e.title, e.url, DateFormat.getTimeInstance(DateFormat.SHORT).format(Date(e.ts)), onClick = { onOpen(e.url) }) {
                            IconBtn(Icons.Default.Close, "Remove from history", tint = LocalTheme.current.textDim) { browser.library.deleteHistory(e) }
                        }
                    }
                }
            }
        }
    }
}

@Composable
fun BookmarksScreen(browser: Browser, onBack: () -> Unit, onOpen: (String) -> Unit) {
    val bookmarks by browser.library.bookmarks.collectAsState()
    var q by remember { mutableStateOf("") }
    val shown = remember(bookmarks, q) { if (q.isBlank()) bookmarks else bookmarks.filter { it.title.contains(q, true) || it.url.contains(q, true) } }
    ScreenScaffold("Bookmarks", onBack) {
        Column(Modifier.fillMaxSize()) {
            SearchField(q, { q = it }, "Search bookmarks")
            LazyColumn(Modifier.weight(1f)) {
                if (shown.isEmpty()) item { Dim(if (q.isBlank()) "Tap Bookmark in the menu to save a page here." else "No matches.", Modifier.padding(20.dp)) }
                items(shown, key = { it.url }) { b ->
                    LinkRow(b.title, b.url, null, onClick = { onOpen(b.url) }) {
                        IconBtn(Icons.Default.Delete, "Remove bookmark", tint = LocalTheme.current.textDim) { browser.library.toggleBookmark(b.url, b.title) }
                    }
                }
            }
        }
    }
}

@Composable
private fun SearchField(value: String, onChange: (String) -> Unit, hint: String) {
    OutlinedTextField(
        value, onChange, singleLine = true, placeholder = { Text(hint, maxLines = 1) },
        modifier = Modifier.fillMaxWidth().padding(horizontal = 16.dp, vertical = 4.dp),
        colors = fieldColors(),
    )
}

@Composable
private fun LinkRow(title: String, url: String, meta: String?, onClick: () -> Unit, trailing: @Composable () -> Unit) {
    val th = LocalTheme.current
    Row(
        Modifier.fillMaxWidth().clickable(onClick = onClick).heightIn(min = 60.dp).padding(start = 20.dp, end = 4.dp, top = 6.dp, bottom = 6.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Column(Modifier.weight(1f)) {
            Text(title.ifBlank { displayHost(url) }, color = th.text, fontSize = 15.sp, maxLines = 1, overflow = TextOverflow.Ellipsis)
            Text(listOfNotNull(displayHost(url), meta).joinToString("  ·  "), color = th.textDim, fontSize = 13.sp, maxLines = 1, overflow = TextOverflow.Ellipsis)
        }
        Box { trailing() }
    }
}

private fun dayLabel(ts: Long): String {
    val c = Calendar.getInstance()
    val today = c.get(Calendar.DAY_OF_YEAR) to c.get(Calendar.YEAR)
    c.add(Calendar.DAY_OF_YEAR, -1)
    val yesterday = c.get(Calendar.DAY_OF_YEAR) to c.get(Calendar.YEAR)
    c.timeInMillis = ts
    val d = c.get(Calendar.DAY_OF_YEAR) to c.get(Calendar.YEAR)
    return when (d) {
        today -> "Today"
        yesterday -> "Yesterday"
        else -> DateFormat.getDateInstance(DateFormat.MEDIUM).format(Date(ts))
    }
}
