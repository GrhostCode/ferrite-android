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
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.grid.GridCells
import androidx.compose.foundation.lazy.grid.GridItemSpan
import androidx.compose.foundation.lazy.grid.LazyVerticalGrid
import androidx.compose.foundation.lazy.grid.items
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import app.ferrite.android.browser.Browser

@Composable
fun ThemesScreen(browser: Browser, onBack: () -> Unit) {
    val ctx = LocalContext.current
    val s by browser.settings.state.collectAsState()
    val groups = remember { Themes.all(ctx).groupBy { it.family } }
    ScreenScaffold("Themes", onBack) {
        LazyVerticalGrid(
            columns = GridCells.Adaptive(150.dp),
            contentPadding = PaddingValues(12.dp),
            horizontalArrangement = Arrangement.spacedBy(10.dp),
            verticalArrangement = Arrangement.spacedBy(10.dp),
            modifier = Modifier.fillMaxSize(),
        ) {
            groups.forEach { (family, list) ->
                item(span = { GridItemSpan(maxLineSpan) }, key = "f-$family") {
                    Text(family.uppercase(), color = LocalTheme.current.accent, fontSize = 12.sp, fontWeight = FontWeight.SemiBold, letterSpacing = 0.8.sp, modifier = Modifier.padding(top = 10.dp, start = 4.dp))
                }
                items(list, key = { it.id }) { t ->
                    val on = t.id == s.theme
                    val shape = RoundedCornerShape(14.dp)
                    Column(
                        Modifier.clip(shape).background(t.frame).border(if (on) 2.dp else 1.dp, if (on) LocalTheme.current.accent else t.border, shape)
                            .clickable { browser.settings.update { it.copy(theme = t.id) } }
                    ) {
                        // A tiny toolbar preview in the theme's own colors.
                        Row(Modifier.fillMaxWidth().background(t.toolbar).padding(8.dp), verticalAlignment = Alignment.CenterVertically) {
                            Box(Modifier.weight(1f).height(16.dp).clip(RoundedCornerShape(8.dp)).background(t.omnibox))
                            Spacer(Modifier.width(6.dp))
                            Box(Modifier.size(12.dp).clip(CircleShape).background(t.accent))
                        }
                        Column(Modifier.fillMaxWidth().padding(horizontal = 10.dp, vertical = 10.dp)) {
                            Text(t.name, color = t.text, fontSize = 14.sp, fontWeight = FontWeight.Medium, lineHeight = 18.sp, maxLines = 2)
                            Text(if (t.dark) "Dark" else "Light", color = t.textDim, fontSize = 12.sp, maxLines = 1)
                        }
                    }
                }
            }
        }
    }
}
