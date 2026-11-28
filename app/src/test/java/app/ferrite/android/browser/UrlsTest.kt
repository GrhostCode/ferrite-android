package app.ferrite.android.browser

import org.junit.Assert.assertEquals
import org.junit.Test

class UrlsTest {
    private val ddg = "https://duckduckgo.com/?q=%s"

    @Test fun urlsAndSearches() {
        assertEquals("https://example.com", resolveInput("example.com", ddg))
        assertEquals("https://example.com/a?b=1", resolveInput(" example.com/a?b=1 ", ddg))
        assertEquals("http://localhost:3000", resolveInput("localhost:3000", ddg))
        assertEquals("http://192.168.1.4:8080/x", resolveInput("192.168.1.4:8080/x", ddg))
        assertEquals("https://x.org", resolveInput("https://x.org", ddg))
        assertEquals("ferrite://newtab", resolveInput("", ddg))
        assertEquals("https://duckduckgo.com/?q=how+are+you", resolveInput("how are you", ddg))
        assertEquals("https://duckduckgo.com/?q=rust", resolveInput("rust", ddg))
        assertEquals("https://duckduckgo.com/?q=v1.2", resolveInput("v1.2", ddg))
    }

    @Test fun hosts() {
        assertEquals("github.com", displayHost("https://www.github.com/a/b"))
        assertEquals("ferrite://newtab", displayHost("ferrite://newtab"))
    }
}
