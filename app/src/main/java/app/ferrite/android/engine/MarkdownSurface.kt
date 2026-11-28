package app.ferrite.android.engine

import android.content.Context
import android.text.Html
import android.text.SpannableStringBuilder
import android.text.Spanned
import android.text.method.LinkMovementMethod
import android.text.style.ClickableSpan
import android.text.style.URLSpan
import android.view.View
import android.view.ViewGroup
import android.webkit.WebResourceRequest
import android.webkit.WebView
import android.webkit.WebViewClient
import android.widget.ScrollView
import android.widget.TextView
import androidx.webkit.WebViewCompat

/** The reader accepts only escaped HTML and never fetches network resources itself. */
class MarkdownSurface(
    context: Context,
    body: String,
    css: String,
    textColor: Int,
    background: Int,
    allowWebView: Boolean,
    privateProfile: (() -> String?)?,
    onOpen: (String) -> Unit,
) {
    private val web = if (allowWebView) WebView(context) else null
    private var closed = false
    val view: View

    init {
        val renderer = web?.let { candidate ->
            try {
                if (privateProfile != null) {
                    privateProfile()?.let { WebViewCompat.setProfile(candidate, it) }
                }
                candidate
            } catch (_: Exception) {
                // No separate profile available: still fine, the viewer is offline and stores nothing.
                candidate
            }
        }
        view = if (renderer == null) ScrollView(context).apply {
            setBackgroundColor(background)
            val text = SpannableStringBuilder(Html.fromHtml(body, Html.FROM_HTML_MODE_COMPACT))
            text.getSpans(0, text.length, URLSpan::class.java).forEach { span ->
                val start = text.getSpanStart(span)
                val end = text.getSpanEnd(span)
                text.removeSpan(span)
                text.setSpan(object : ClickableSpan() {
                    override fun onClick(widget: View) = onOpen(span.url)
                }, start, end, Spanned.SPAN_EXCLUSIVE_EXCLUSIVE)
            }
            addView(TextView(context).apply {
                val inset = (18 * resources.displayMetrics.density).toInt()
                setPadding(inset, inset, inset, inset)
                setText(text)
                setTextColor(textColor)
                setLinkTextColor(textColor)
                textSize = 16f
                movementMethod = LinkMovementMethod.getInstance()
            })
        } else renderer.apply {
            settings.apply {
                javaScriptEnabled = false
                domStorageEnabled = false
                allowFileAccess = false
                allowContentAccess = false
                blockNetworkLoads = true
                loadsImagesAutomatically = false
                cacheMode = android.webkit.WebSettings.LOAD_NO_CACHE
            }
            setBackgroundColor(background)
            webViewClient = object : WebViewClient() {
                override fun shouldOverrideUrlLoading(view: WebView, request: WebResourceRequest): Boolean {
                    if (request.isForMainFrame && request.hasGesture()) {
                        onOpen(request.url.toString())
                    }
                    return true
                }
            }
            loadDataWithBaseURL("https://ferrite.invalid/", """
                <!doctype html><html><head><meta charset="utf-8">
                <meta name="viewport" content="width=device-width,initial-scale=1">
                <meta http-equiv="Content-Security-Policy" content="default-src 'none'; style-src 'unsafe-inline'">
                <style>$css</style></head><body><main>$body</main></body></html>
            """.trimIndent(), "text/html", "utf-8", null)
        }
    }

    fun close() {
        if (closed) return
        closed = true
        (view.parent as? ViewGroup)?.removeView(view)
        web?.destroy()
    }
}
