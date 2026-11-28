package app.ferrite.android.ui

import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.safeDrawing
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.windowInsetsPadding
import androidx.compose.foundation.lazy.grid.GridCells
import androidx.compose.foundation.lazy.grid.LazyVerticalGrid
import androidx.compose.foundation.lazy.grid.items
import androidx.compose.foundation.lazy.grid.rememberLazyGridState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.ArrowBack
import androidx.compose.material.icons.filled.Close
import androidx.compose.material.icons.filled.Restore
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import app.ferrite.android.browser.Browser
import app.ferrite.android.browser.displayHost

@Composable
fun TabSwitcher(browser: Browser, onDone: () -> Unit) {
    val th = LocalTheme.current
    @Suppress("UNUSED_VARIABLE") val tick = browser.tick
    var confirmAll by remember { mutableStateOf(false) }
    val grid = rememberLazyGridState()
    LaunchedEffect(Unit) {
        val i = browser.tabs.indexOfFirst { it.id == browser.activeId }
        if (i > 0) grid.scrollToItem(i)
    }
    Column(Modifier.fillMaxSize().background(th.frame).windowInsetsPadding(WindowInsets.safeDrawing)) {
        Row(Modifier.fillMaxWidth().heightIn(min = 56.dp).padding(horizontal = 4.dp), verticalAlignment = Alignment.CenterVertically) {
            IconBtn(Icons.AutoMirrored.Filled.ArrowBack, "Back", onClick = onDone)
            Text(
                if (browser.tabs.size == 1) "1 tab" else "${browser.tabs.size} tabs",
                color = th.text, fontSize = 20.sp, fontWeight = FontWeight.SemiBold,
                modifier = Modifier.weight(1f).padding(start = 4.dp),
            )
            if (browser.canReopen) IconBtn(Icons.Default.Restore, "Reopen closed tab") { browser.reopenClosed(); onDone() }
            TextButton(onClick = { confirmAll = true }) { Text("Close all", color = th.textDim) }
        }
        SwitchRow("Privacy mode", checked = browser.privateMode) {
            if (!browser.leavingPrivacy) {
                browser.togglePrivacy()
                onDone()
            }
        }
        LazyVerticalGrid(
            state = grid,
            columns = GridCells.Adaptive(150.dp),
            contentPadding = PaddingValues(12.dp),
            horizontalArrangement = Arrangement.spacedBy(10.dp),
            verticalArrangement = Arrangement.spacedBy(10.dp),
            modifier = Modifier.weight(1f).fillMaxWidth(),
        ) {
            items(browser.tabs.toList(), key = { it.id }) { t ->
                val on = t.id == browser.activeId
                val shape = RoundedCornerShape(16.dp)
                Column(
                    Modifier
                        .clip(shape)
                        .background(th.card)
                        .border(if (on) 2.dp else 1.dp, if (on) th.accent else th.border, shape)
                        .clickable { browser.activate(t.id); onDone() }
                ) {
                    Row(Modifier.fillMaxWidth().padding(start = 12.dp, top = 4.dp), verticalAlignment = Alignment.CenterVertically) {
                        Text(
                            when {
                                t.markdown != null -> "Markdown"
                                t.engine == "firefox" -> "Firefox"
                                else -> "Chromium"
                            },
                            color = th.textDim, fontSize = 11.sp, modifier = Modifier.weight(1f),
                        )
                        IconBtn(Icons.Default.Close, "Close tab", tint = th.textDim) { browser.close(t) }
                    }
                    Box(Modifier.fillMaxWidth().height(64.dp), contentAlignment = Alignment.Center) {
                        val host = if (t.internal != null) "+" else displayHost(t.url)
                        Box(Modifier.size(44.dp).clip(CircleShape).background(th.frame), contentAlignment = Alignment.Center) {
                            Text(host.firstOrNull()?.uppercase() ?: "?", color = th.accent, fontSize = 20.sp, fontWeight = FontWeight.Bold)
                        }
                    }
                    Column(Modifier.fillMaxWidth().padding(start = 12.dp, end = 12.dp, bottom = 12.dp)) {
                        Text(t.title, color = th.text, fontSize = 14.sp, lineHeight = 18.sp, maxLines = 2, overflow = TextOverflow.Ellipsis)
                        Spacer(Modifier.height(2.dp))
                        Text(if (t.internal != null) t.title else displayHost(t.url), color = th.textDim, fontSize = 12.sp, maxLines = 1, overflow = TextOverflow.Ellipsis)
                    }
                }
            }
        }
        Row(Modifier.fillMaxWidth().padding(12.dp), horizontalArrangement = Arrangement.Center) {
            PillButton("New tab", primary = true, modifier = Modifier.fillMaxWidth()) { browser.newTab(null); onDone() }
        }
    }
    if (confirmAll) AlertDialog(
        onDismissRequest = { confirmAll = false },
        title = { Text("Close all tabs?") },
        text = {
            if (!browser.privateMode) Text("Recently closed tabs can be reopened with the restore button at the top of this screen.")
        },
        confirmButton = { TextButton(onClick = { confirmAll = false; browser.closeAll(); onDone() }) { Text("Close all") } },
        dismissButton = { TextButton(onClick = { confirmAll = false }) { Text("Cancel") } },
    )
}
