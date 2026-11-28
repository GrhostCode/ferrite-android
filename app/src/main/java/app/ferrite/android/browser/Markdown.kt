package app.ferrite.android.browser

import android.content.Context
import android.net.Uri
import android.os.Environment
import android.provider.OpenableColumns
import app.ferrite.android.privacy.stripTracking
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.withContext
import org.commonmark.ext.gfm.strikethrough.StrikethroughExtension
import org.commonmark.ext.gfm.tables.TablesExtension
import org.commonmark.ext.task.list.items.TaskListItemsExtension
import org.commonmark.node.Link
import org.commonmark.parser.Parser
import org.commonmark.renderer.html.AttributeProvider
import org.commonmark.renderer.html.HtmlRenderer
import java.io.ByteArrayOutputStream
import java.io.File
import java.io.InputStream
import java.net.HttpURLConnection
import java.net.InetSocketAddress
import java.net.Proxy
import java.net.URI
import java.net.URL

private const val MAX_MARKDOWN_BYTES = 4 * 1024 * 1024
private val markdownHosts = setOf("github.com", "gitlab.com", "codeberg.org", "bitbucket.org")
private val markdownExtensions = listOf(TablesExtension.create(), StrikethroughExtension.create(), TaskListItemsExtension.create())
private val parser = Parser.builder().extensions(markdownExtensions).build()

data class MarkdownDocument(val name: String, val body: String)

fun isMarkdownMime(type: String?): Boolean = type?.substringBefore(';')?.trim()?.lowercase() in
    setOf("text/markdown", "text/x-markdown")

fun hasMarkdownExtension(path: String?): Boolean {
    val lower = path?.lowercase().orEmpty()
    return lower.endsWith(".md") || lower.endsWith(".markdown")
}

fun isMarkdownUrl(url: String): Boolean {
    val uri = Uri.parse(url)
    if (!hasMarkdownExtension(uri.path)) return false
    return when (uri.scheme?.lowercase()) {
        "content", "file" -> true
        "http", "https" -> {
            val host = uri.host?.lowercase()?.trimEnd('.') ?: return false
            // File-serving subdomains such as raw.githubusercontent.com still open in the viewer.
            markdownHosts.none { host == it || host == "www.$it" }
        }
        else -> false
    }
}

fun markdownName(url: String): String = Uri.parse(url).lastPathSegment
    ?.substringAfterLast('/')?.takeIf { it.isNotBlank() } ?: "Markdown"

suspend fun readMarkdown(context: Context, url: String, private: Boolean, socksPort: Int?): MarkdownDocument {
    val uri = Uri.parse(url)
    val (name, source, finalUrl) = when (uri.scheme?.lowercase()) {
        "content", "file" -> withContext(Dispatchers.IO) {
            val resolver = context.contentResolver
            if (uri.scheme == "file") {
                // ACTION_VIEW is exported. A caller must never use it to read Ferrite's sandbox.
                require(uri.authority.isNullOrEmpty())
                val file = File(checkNotNull(uri.path)).canonicalFile
                val shared = Environment.getExternalStorageDirectory().canonicalFile
                require(file.toPath().startsWith(shared.toPath()) && file != shared)
                Triple(file.name, file.inputStream().readMarkdownText(), url)
            } else {
                val display = runCatching {
                    resolver.query(uri, arrayOf(OpenableColumns.DISPLAY_NAME), null, null, null)?.use {
                        if (it.moveToFirst()) it.getString(0) else null
                    }
                }.getOrNull()
                Triple(display ?: markdownName(url), checkNotNull(resolver.openInputStream(uri)).readMarkdownText(), url)
            }
        }
        "http", "https" -> {
            val (source, finalUrl) = withContext(Dispatchers.IO) { fetchMarkdown(url, private, socksPort) }
            Triple(markdownName(url), source, finalUrl)
        }
        else -> error("Unsupported Markdown source")
    }
    return withContext(Dispatchers.Default) {
        val html = HtmlRenderer.builder().extensions(markdownExtensions)
            .escapeHtml(true).sanitizeUrls(true)
            .attributeProviderFactory {
                AttributeProvider { node, tag, attributes ->
                    if (node is Link && tag == "a") {
                        val resolved = resolveMarkdownLink(finalUrl, node.destination, localLinks = true)
                        if (resolved == null) attributes.remove("href") else attributes["href"] = resolved
                    }
                }
            }
            .build()
            .render(parser.parse(source))
        MarkdownDocument(name, html)
    }
}

private suspend fun fetchMarkdown(url: String, private: Boolean, socksPort: Int?): Pair<String, String> {
    val proxy = socksPort?.let { Proxy(Proxy.Type.SOCKS, InetSocketAddress("127.0.0.1", it)) }
    var target = url
    repeat(8) {
        currentCoroutineContext().ensureActive()
        val address = URL(target)
        // Android's SOCKS route keeps the destination unresolved. An explicit
        // proxy also ensures a request cannot switch to the system route during teardown.
        val conn = (if (proxy == null) address.openConnection() else address.openConnection(proxy)) as HttpURLConnection
        try {
            conn.connectTimeout = 15_000
            conn.readTimeout = 20_000
            conn.instanceFollowRedirects = false
            conn.useCaches = false
            if (private) {
                conn.setRequestProperty("Sec-GPC", "1")
                conn.setRequestProperty("Connection", "close")
            }
            val code = conn.responseCode
            val location = conn.getHeaderField("Location")
            if (code in 300..399 && location != null) {
                target = checkNotNull(resolveMarkdownLink(target, location))
                if (private) target = stripTracking(target)
            } else {
                require(code in 200..299)
                return conn.inputStream.readMarkdownText() to target
            }
        } finally {
            conn.disconnect()
        }
    }
    error("Too many redirects")
}

private fun resolveMarkdownLink(base: String, destination: String, localLinks: Boolean = false): String? = runCatching {
    val target = URI(base).resolve(destination)
    when (target.scheme?.lowercase()) {
        "http", "https" -> target.toASCIIString().takeIf { target.host != null && target.userInfo == null }
        "file", "content" -> target.toASCIIString().takeIf { localLinks && isMarkdownUrl(it) }
        else -> null
    }
}.getOrNull()

private fun InputStream.readMarkdownText(): String = use { input ->
    val output = ByteArrayOutputStream()
    val buffer = ByteArray(8192)
    while (true) {
        val count = input.read(buffer)
        if (count < 0) break
        require(output.size() + count <= MAX_MARKDOWN_BYTES) { "Markdown document is too large" }
        output.write(buffer, 0, count)
    }
    output.toString("UTF-8").removePrefix("\uFEFF")
}
