package app.ferrite.android.browser

import java.net.URLEncoder

/** Omnibox text → URL to load (same rules as desktop Ferrite). */
fun resolveInput(input: String, searchTemplate: String): String {
    val t = input.trim()
    if (t.isEmpty()) return "ferrite://newtab"
    if (t.startsWith("ferrite://")) return t
    if (Regex("^[a-zA-Z][a-zA-Z0-9+.-]*://").containsMatchIn(t)) return t
    if (t.startsWith("about:") || t.startsWith("data:") || t.startsWith("javascript:") || t.startsWith("view-source:")) return t
    if (!t.contains(' ')) {
        if (Regex("^localhost(:\\d+)?(/.*)?$").matches(t)) return "http://$t"
        if (Regex("^\\d{1,3}(\\.\\d{1,3}){3}(:\\d+)?(/.*)?$").matches(t)) return "http://$t"
        if (Regex("^[^/\\s]+\\.[a-zA-Z][a-zA-Z0-9-]+(:\\d+)?([/?#].*)?$").matches(t)) return "https://$t"
    }
    val q = URLEncoder.encode(t, "UTF-8")
    return if (searchTemplate.contains("%s")) searchTemplate.replace("%s", q) else searchTemplate + q
}

/** What the omnibox shows when not editing: the host (plus path for internal pages). */
fun displayHost(url: String): String {
    if (url.startsWith("ferrite://")) return url
    val noScheme = url.substringAfter("://", url)
    return noScheme.substringBefore('/').substringBefore('?').removePrefix("www.").ifEmpty { url }
}

val SEARCH_ENGINES = listOf(
    "DuckDuckGo" to "https://duckduckgo.com/?q=%s",
    "Google" to "https://www.google.com/search?q=%s",
    "Bing" to "https://www.bing.com/search?q=%s",
    "Brave Search" to "https://search.brave.com/search?q=%s",
    "Startpage" to "https://www.startpage.com/do/search?q=%s",
    "Ecosia" to "https://www.ecosia.org/search?q=%s",
    "Kagi" to "https://kagi.com/search?q=%s",
)
