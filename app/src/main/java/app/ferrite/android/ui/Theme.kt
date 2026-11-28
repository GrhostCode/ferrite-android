package app.ferrite.android.ui

import android.content.Context
import androidx.compose.material3.ColorScheme
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.darkColorScheme
import androidx.compose.material3.lightColorScheme
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.Immutable
import androidx.compose.runtime.staticCompositionLocalOf
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.lerp
import org.json.JSONObject

/** One theme from desktop Ferrite's themes.json (same ids, same colors). */
@Immutable
data class FTheme(
    val id: String,
    val name: String,
    val family: String,
    val dark: Boolean,
    val frame: Color,
    val toolbar: Color,
    val tabActive: Color,
    val tabHover: Color,
    val omnibox: Color,
    val omniboxFocus: Color,
    val text: Color,
    val textDim: Color,
    val accent: Color,
    val accentText: Color,
    val border: Color,
    val panel: Color,
    val card: Color,
    val danger: Color,
    val success: Color,
    val warning: Color,
)

/** Pull the selected theme toward the desktop privacy palette. */
fun FTheme.privatized(): FTheme {
    val violet = Color(0xFF1D1233)
    val raised = Color(0xFF2C1D4A)
    return copy(
        dark = true,
        frame = lerp(frame, violet, 0.85f),
        toolbar = lerp(toolbar, raised, 0.85f),
        tabActive = lerp(tabActive, raised, 0.8f),
        tabHover = lerp(tabHover, raised, 0.7f),
        omnibox = lerp(omnibox, Color(0xFF140C24), 0.85f),
        omniboxFocus = lerp(omniboxFocus, Color(0xFF24183D), 0.85f),
        panel = lerp(panel, violet, 0.8f),
        card = lerp(card, raised, 0.75f),
        border = lerp(border, Color(0xFF4A3575), 0.7f),
        text = Color(0xFFF1ECFF),
        textDim = Color(0xFFB4A8D2),
        accent = Color(0xFFB392FF),
        accentText = Color(0xFF140A26),
        warning = Color(0xFFFFCC66),
    )
}

fun parseColor(s: String?, fallback: Color): Color {
    if (s == null) return fallback
    val h = s.trim().removePrefix("#")
    return runCatching {
        when (h.length) {
            6 -> Color(0xFF000000 or h.toLong(16))
            8 -> {
                val rgb = h.substring(0, 6).toLong(16)
                val a = h.substring(6, 8).toLong(16)
                Color((a shl 24) or rgb)
            }
            3 -> Color(0xFF000000 or h.map { "$it$it" }.joinToString("").toLong(16))
            else -> fallback
        }
    }.getOrDefault(fallback)
}

object Themes {
    @Volatile private var cache: List<FTheme>? = null

    fun all(context: Context): List<FTheme> {
        cache?.let { return it }
        val text = context.assets.open("themes.json").bufferedReader().use { it.readText() }
        val arr = JSONObject(text).getJSONArray("themes")
        val list = (0 until arr.length()).map { i ->
            val t = arr.getJSONObject(i)
            val c = t.getJSONObject("colors")
            val dark = t.optBoolean("dark", true)
            val fg = if (dark) Color.White else Color.Black
            val bg = if (dark) Color(0xFF202124) else Color.White
            fun col(k: String, fb: Color) = parseColor(c.optString(k, null), fb)
            val frame = col("frame", bg)
            val toolbar = col("toolbar", frame)
            FTheme(
                id = t.getString("id"),
                name = t.optString("name", t.getString("id")),
                family = t.optString("family", "Other"),
                dark = dark,
                frame = frame,
                toolbar = toolbar,
                tabActive = col("tab_active", toolbar),
                tabHover = col("tab_hover", toolbar),
                omnibox = col("omnibox", frame),
                omniboxFocus = col("omnibox_focus", toolbar),
                text = col("text", fg),
                textDim = col("text_dim", fg.copy(alpha = 0.65f)),
                accent = col("accent", Color(0xFF8AB4F8)),
                accentText = col("accent_text", Color.Black),
                border = col("border", fg.copy(alpha = 0.15f)),
                panel = col("panel", toolbar),
                card = col("card", toolbar),
                danger = col("danger", Color(0xFFF28B82)),
                success = col("success", Color(0xFF81C995)),
                warning = col("warning", Color(0xFFFDD663)),
            )
        }
        cache = list
        return list
    }

    fun byId(context: Context, id: String): FTheme {
        val l = all(context)
        return l.firstOrNull { it.id == id } ?: l.firstOrNull { it.id == "chromium-dark" } ?: l.first()
    }
}

val LocalTheme = staticCompositionLocalOf<FTheme> { error("no theme") }

private fun FTheme.scheme(): ColorScheme {
    val base = if (dark) darkColorScheme() else lightColorScheme()
    return base.copy(
        primary = accent,
        onPrimary = accentText,
        primaryContainer = accent.copy(alpha = 0.25f).compositeOver(card),
        onPrimaryContainer = text,
        secondary = accent,
        onSecondary = accentText,
        secondaryContainer = card,
        onSecondaryContainer = text,
        background = frame,
        onBackground = text,
        surface = panel,
        onSurface = text,
        surfaceVariant = card,
        onSurfaceVariant = textDim,
        surfaceContainer = panel,
        surfaceContainerLow = panel,
        surfaceContainerLowest = frame,
        surfaceContainerHigh = card,
        surfaceContainerHighest = card,
        surfaceBright = card,
        surfaceDim = frame,
        outline = border,
        outlineVariant = border,
        error = danger,
        onError = if (dark) Color.Black else Color.White,
    )
}

private fun Color.compositeOver(bg: Color): Color {
    val a = alpha
    return Color(
        red = red * a + bg.red * (1 - a),
        green = green * a + bg.green * (1 - a),
        blue = blue * a + bg.blue * (1 - a),
        alpha = 1f,
    )
}

@Composable
fun FerriteTheme(theme: FTheme, content: @Composable () -> Unit) {
    CompositionLocalProvider(LocalTheme provides theme) {
        MaterialTheme(colorScheme = theme.scheme(), content = content)
    }
}
