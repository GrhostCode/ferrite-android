package app.ferrite.android.ui

import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import app.ferrite.android.browser.Browser
import app.ferrite.android.browser.displayHost

/** ferrite://newtab: a calm start page with bookmarks and frequent sites. Never shows loading. */
@OptIn(ExperimentalLayoutApi::class)
@Composable
fun NewTabPage(browser: Browser, modifier: Modifier) {
    val th = LocalTheme.current
    val bookmarks by browser.library.bookmarks.collectAsState()
    val history by browser.library.history.collectAsState()
    val tiles = remember(bookmarks, history) {
        val freq = history.groupBy { displayHost(it.url) }.entries.sortedByDescending { it.value.size }
            .map { it.value.first().let { e -> e.title to e.url } }
        (bookmarks.map { it.title to it.url } + freq).distinctBy { displayHost(it.second) }.take(8)
    }
    Column(
        modifier.background(th.frame).verticalScroll(rememberScrollState()).padding(horizontal = 20.dp),
        horizontalAlignment = Alignment.CenterHorizontally,
    ) {
        Spacer(Modifier.height(56.dp))
        Text("Ferrite", color = th.text, fontSize = 34.sp, fontWeight = FontWeight.SemiBold)
        Spacer(Modifier.height(6.dp))
        Text("Search, open a site, or ask the agent.", color = th.textDim, fontSize = 15.sp, textAlign = TextAlign.Center)
        Spacer(Modifier.height(28.dp))
        Box(
            Modifier.fillMaxWidth().widthIn(max = 520.dp).then(cardModifier()).clickable { browser.editing = true }.padding(horizontal = 18.dp, vertical = 14.dp)
        ) { Text("Search or type a URL", color = th.textDim, fontSize = 16.sp, maxLines = 1) }
        Spacer(Modifier.height(28.dp))
        if (tiles.isNotEmpty()) {
            FlowRow(
                Modifier.fillMaxWidth().widthIn(max = 520.dp),
                horizontalArrangement = Arrangement.spacedBy(8.dp, Alignment.CenterHorizontally),
                verticalArrangement = Arrangement.spacedBy(12.dp),
                maxItemsInEachRow = 4,
            ) {
                tiles.forEach { (title, url) ->
                    Column(
                        Modifier.weight(1f).clip(RoundedCornerShape(12.dp)).clickable { browser.active?.let { browser.navigate(it, url) } }.padding(vertical = 8.dp, horizontal = 2.dp),
                        horizontalAlignment = Alignment.CenterHorizontally,
                    ) {
                        val host = displayHost(url)
                        Box(Modifier.size(48.dp).clip(CircleShape).background(th.card), contentAlignment = Alignment.Center) {
                            Text(host.firstOrNull()?.uppercase() ?: "?", color = th.accent, fontSize = 20.sp, fontWeight = FontWeight.Bold)
                        }
                        Spacer(Modifier.height(6.dp))
                        Text(
                            title.ifBlank { host }, color = th.text, fontSize = 12.sp, lineHeight = 15.sp,
                            maxLines = 2, overflow = TextOverflow.Ellipsis, textAlign = TextAlign.Center, modifier = Modifier.fillMaxWidth(),
                        )
                    }
                }
            }
        }
        Spacer(Modifier.height(40.dp))
    }
}
