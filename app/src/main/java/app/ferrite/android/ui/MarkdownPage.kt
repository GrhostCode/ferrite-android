package app.ferrite.android.ui

import android.widget.FrameLayout
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.key
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.toArgb
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.unit.dp
import androidx.compose.ui.viewinterop.AndroidView
import app.ferrite.android.browser.Browser
import app.ferrite.android.browser.Tab
import app.ferrite.android.engine.MarkdownSurface
import kotlin.math.roundToInt

@Composable
fun MarkdownPage(browser: Browser, tab: Tab, modifier: Modifier) {
    val state = tab.markdown ?: return
    val document = state.document
    val theme = LocalTheme.current
    val fontScale = LocalDensity.current.fontScale
    if (document == null) {
        Column(
            modifier.verticalScroll(rememberScrollState()).padding(20.dp),
            verticalArrangement = Arrangement.spacedBy(12.dp),
        ) {
            Text(if (state.failed) "Could not open this Markdown document" else "Opening Markdown…", color = theme.text)
            if (state.failed) PillButton("Retry") { browser.navigate(tab, state.url, markdown = true) }
        }
        return
    }
    val private = browser.privateMode
    // The viewer WebView can't load anything from the network and runs no scripts, so it's safe in
    // privacy mode even without a separate WebView profile.
    val allowWebView = true
    key(document, theme, fontScale, allowWebView) {
        AndroidView(
            factory = { context ->
                val surface = MarkdownSurface(
                    context, document.body, markdownCss(theme),
                    theme.text.toArgb(), theme.frame.toArgb(), allowWebView,
                    privateProfile = if (private) ({ browser.privateWebProfile }) else null,
                    onOpen = { url -> browser.openMarkdownLink(tab, url) },
                )
                (surface.view as? android.webkit.WebView)?.settings?.textZoom = (fontScale * 100).roundToInt()
                tab.markdownSurface = surface
                FrameLayout(context).apply {
                    tag = surface
                    addView(surface.view, FrameLayout.LayoutParams(-1, -1))
                }
            },
            onRelease = { container ->
                val surface = container.tag as MarkdownSurface
                if (tab.markdownSurface === surface) tab.markdownSurface = null
                surface.close()
            },
            modifier = modifier.fillMaxSize(),
        )
    }
}

private fun Color.css() = "#%06x".format(toArgb() and 0xFFFFFF)

private fun markdownCss(theme: FTheme) = """
    :root { color-scheme: ${if (theme.dark) "dark" else "light"}; }
    * { box-sizing: border-box; }
    body { margin: 0; color: ${theme.text.css()}; background: ${theme.frame.css()};
        font: 1rem/1.6 system-ui, sans-serif; overflow-wrap: anywhere; }
    main { max-width: 52rem; padding: 1.2rem; margin: 0 auto; }
    h1, h2, h3 { line-height: 1.25; }
    a { color: ${theme.accent.css()}; }
    pre, code { background: ${theme.card.css()}; border-radius: .3rem; }
    pre { padding: .8rem; white-space: pre-wrap; }
    blockquote { margin-inline: 0; padding-inline-start: 1rem;
        border-inline-start: 3px solid ${theme.accent.css()}; color: ${theme.textDim.css()}; }
    table { width: 100%; table-layout: fixed; border-collapse: collapse; }
    th, td { padding: .3rem; border: 1px solid ${theme.border.css()}; }
    th { background: ${theme.card.css()}; }
    img { max-width: 100%; }
""".trimIndent()
