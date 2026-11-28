package app.ferrite.android.ui

import android.app.DownloadManager
import android.content.Intent
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.lazy.grid.GridCells
import androidx.compose.foundation.lazy.grid.LazyVerticalGrid
import androidx.compose.foundation.lazy.grid.items
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.ArrowBack
import androidx.compose.material.icons.automirrored.filled.ArrowForward
import androidx.compose.material.icons.filled.Add
import androidx.compose.material.icons.filled.AutoAwesome
import androidx.compose.material.icons.filled.Bookmarks
import androidx.compose.material.icons.filled.Computer
import androidx.compose.material.icons.filled.Download
import androidx.compose.material.icons.filled.FindInPage
import androidx.compose.material.icons.filled.History
import androidx.compose.material.icons.filled.Masks
import androidx.compose.material.icons.filled.RestartAlt
import androidx.compose.material.icons.filled.Palette
import androidx.compose.material.icons.filled.Refresh
import androidx.compose.material.icons.filled.Settings
import androidx.compose.material.icons.filled.Share
import androidx.compose.material.icons.filled.Star
import androidx.compose.material.icons.filled.StarBorder
import androidx.compose.material.icons.filled.SwapHoriz
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.Icon
import androidx.compose.material3.ModalBottomSheet
import androidx.compose.material3.Text
import androidx.compose.material3.rememberModalBottomSheetState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import app.ferrite.android.browser.Browser

private data class MenuItem(val icon: ImageVector, val label: String, val enabled: Boolean = true, val on: Boolean = false, val action: () -> Unit)

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun MenuSheet(browser: Browser, onDismiss: () -> Unit, onScreen: (Screen) -> Unit, onFind: () -> Unit, onAgent: () -> Unit) {
    val th = LocalTheme.current
    val ctx = LocalContext.current
    val settings by browser.settings.state.collectAsState()
    @Suppress("UNUSED_VARIABLE") val tick = browser.tick
    val tab = browser.active
    val st = tab?.page?.state?.value
    val web = tab != null && tab.internal == null && tab.page != null
    val bookmarks by browser.library.bookmarks.collectAsState()
    val private = browser.privateMode
    val hasPage = web || tab?.markdown?.document != null
    val starred = hasPage && bookmarks.any { it.url == tab.url }
    val other = if (tab?.engine == "firefox") "Chromium" else "Firefox"

    val items = listOfNotNull(
        MenuItem(Icons.Default.Masks, "Privacy mode", enabled = !browser.leavingPrivacy, on = private) {
            browser.togglePrivacy()
            onDismiss()
        },
        if (private) MenuItem(Icons.Default.RestartAlt, "New identity", enabled = !browser.leavingPrivacy) {
            browser.newIdentity()
            onDismiss()
        } else null,
        MenuItem(Icons.AutoMirrored.Filled.ArrowBack, "Back", enabled = st?.canBack == true && web) { tab?.page?.back(); onDismiss() },
        MenuItem(Icons.AutoMirrored.Filled.ArrowForward, "Forward", enabled = st?.canForward == true && web) { tab?.page?.forward(); onDismiss() },
        MenuItem(Icons.Default.Refresh, "Reload", enabled = hasPage) {
            if (tab?.markdown != null) browser.navigate(tab, tab.url, markdown = true) else tab?.page?.reload()
            onDismiss()
        },
        MenuItem(Icons.Default.Add, "New tab") { browser.newTab(null); onDismiss() },
        MenuItem(if (starred) Icons.Default.Star else Icons.Default.StarBorder, if (starred) "Saved" else "Bookmark", enabled = hasPage, on = starred) {
            tab?.let { browser.library.toggleBookmark(it.url, it.title) }
        },
        MenuItem(Icons.Default.Bookmarks, "Bookmarks") { onScreen(Screen.Bookmarks) },
        MenuItem(Icons.Default.History, "History", enabled = !private) { onScreen(Screen.History) },
        MenuItem(Icons.Default.Download, "Downloads", enabled = !private) {
            runCatching { ctx.startActivity(Intent(DownloadManager.ACTION_VIEW_DOWNLOADS).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)) }
            onDismiss()
        },
        MenuItem(Icons.Default.FindInPage, "Find", enabled = web) { onFind() },
        MenuItem(Icons.Default.Share, "Share", enabled = hasPage) {
            tab?.let {
                ctx.startActivity(Intent.createChooser(Intent(Intent.ACTION_SEND).setType("text/plain").putExtra(Intent.EXTRA_SUBJECT, it.title).putExtra(Intent.EXTRA_TEXT, it.url), null))
            }
            onDismiss()
        },
        MenuItem(Icons.Default.AutoAwesome, "Agent", enabled = !private || settings.privacyAgent) { onAgent() },
        MenuItem(Icons.Default.Computer, "Desktop site", enabled = !private, on = !private && settings.desktopMode) { browser.setDesktopMode(!settings.desktopMode) },
        if (!private || browser.canUsePrivateChromium) {
            MenuItem(Icons.Default.SwapHoriz, "Use $other", enabled = tab != null && tab.markdown == null) {
                tab?.let { browser.switchEngine(it) }
                onDismiss()
            }
        } else null,
        MenuItem(Icons.Default.Palette, "Themes") { onScreen(Screen.Themes) },
        MenuItem(Icons.Default.Settings, "Settings") { onScreen(Screen.Settings) },
    )

    ModalBottomSheet(
        onDismissRequest = onDismiss,
        sheetState = rememberModalBottomSheetState(skipPartiallyExpanded = true),
        containerColor = th.panel,
        contentColor = th.text,
    ) {
        Column(Modifier.navigationBarsPadding()) {
            if (tab != null && web) {
                Text(tab.title, color = th.text, fontSize = 15.sp, maxLines = 2, modifier = Modifier.padding(horizontal = 20.dp))
                Text(
                    "${tab.url}  ·  ${if (tab.engine == "firefox") "Firefox" else "Chromium"}",
                    color = th.textDim, fontSize = 12.sp, maxLines = 2, modifier = Modifier.padding(horizontal = 20.dp),
                )
                Spacer(Modifier.height(8.dp))
            }
            // Cells grow with the font scale so labels always have room (they wrap to two lines at most).
            val minCell = (70 * LocalDensity.current.fontScale.coerceAtLeast(1f)).dp
            LazyVerticalGrid(
                columns = GridCells.Adaptive(minCell),
                modifier = Modifier.fillMaxWidth().heightIn(max = 600.dp).padding(horizontal = 8.dp),
                verticalArrangement = Arrangement.spacedBy(2.dp),
            ) {
                items(items) { m ->
                    Column(
                        Modifier
                            .clip(RoundedCornerShape(14.dp))
                            .clickable(enabled = m.enabled, onClick = m.action)
                            .padding(vertical = 10.dp, horizontal = 2.dp),
                        horizontalAlignment = Alignment.CenterHorizontally,
                    ) {
                        val c = (if (m.on) th.accent else th.text).copy(alpha = if (m.enabled) 1f else 0.35f)
                        Icon(m.icon, null, tint = c, modifier = Modifier.size(24.dp))
                        Spacer(Modifier.height(6.dp))
                        Text(m.label, color = c, fontSize = 12.sp, lineHeight = 15.sp, textAlign = TextAlign.Center, maxLines = 2, modifier = Modifier.fillMaxWidth())
                    }
                }
            }
            Spacer(Modifier.height(12.dp))
        }
    }
}
