package com.barelyhuman.kamal.assistant

import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import okhttp3.HttpUrl
import okhttp3.HttpUrl.Companion.toHttpUrl
import okhttp3.HttpUrl.Companion.toHttpUrlOrNull
import okhttp3.OkHttpClient
import okhttp3.Request
import java.io.IOException
import java.net.InetAddress
import java.net.URLDecoder
import java.util.concurrent.TimeUnit

data class SearchHit(val title: String, val url: String, val snippet: String)
data class FetchedPage(val url: String, val text: String)

/** What the web tools need from the network. A fake in tests; [HttpWebClient] on the phone. */
interface WebClient {
    suspend fun search(query: String, maxResults: Int): List<SearchHit>
    suspend fun fetch(url: String): FetchedPage
}

/**
 * Search through DuckDuckGo's plain HTML page (no account or key) and fetch pages directly.
 * Nothing is cached. Pages the model asks for are untrusted, so addresses on this phone or its local network are
 * refused, including after a redirect: a web page must not be able to make the phone probe a router or a service on it.
 */
class HttpWebClient(
    private val http: OkHttpClient = defaultHttp,
    private val searchUrl: HttpUrl = "https://html.duckduckgo.com/html/".toHttpUrl(),
    /** Only tests talking to a local mock server turn this on. */
    private val allowPrivateHosts: Boolean = false,
    private val maxChars: Int = 3_000,
) : WebClient {

    override suspend fun search(query: String, maxResults: Int): List<SearchHit> = withContext(Dispatchers.IO) {
        val url = searchUrl.newBuilder().addQueryParameter("q", query).build()
        val html = get(url).first
        parseSearch(html).take(maxResults)
    }

    override suspend fun fetch(url: String): FetchedPage = withContext(Dispatchers.IO) {
        var current = url.toHttpUrlOrNull() ?: throw IOException("not a valid web address: $url")
        repeat(MAX_REDIRECTS + 1) {
            checkAllowed(current)
            val (body, redirect) = get(current)
            if (redirect == null) return@withContext FetchedPage(current.toString(), htmlToText(body).let { if (it.length > maxChars) it.take(maxChars) + "\n[cut at $maxChars characters]" else it })
            current = current.resolve(redirect) ?: throw IOException("bad redirect from $current")
        }
        throw IOException("too many redirects")
    }

    /** Returns the body, or the Location header if this is a redirect (followed by hand so every hop is checked). */
    private fun get(url: HttpUrl): Pair<String, String?> {
        val request = Request.Builder().url(url).header("User-Agent", USER_AGENT).header("Accept-Language", "en").build()
        http.newCall(request).execute().use { r ->
            if (r.code in 300..399) return "" to (r.header("Location") ?: throw IOException("redirect without a location"))
            if (!r.isSuccessful) throw IOException("the website answered HTTP ${r.code}")
            val body = r.body!!.source().let { src ->
                val buf = okio.Buffer()
                while (buf.size < MAX_BYTES && src.read(buf, 8192) != -1L) { /* read at most MAX_BYTES */ }
                buf.readUtf8()
            }
            return body to null
        }
    }

    private fun checkAllowed(url: HttpUrl) {
        if (url.scheme != "https" && url.scheme != "http") throw IOException("only web addresses can be fetched")
        if (allowPrivateHosts) return
        val addresses = try { InetAddress.getAllByName(url.host) } catch (e: IOException) { throw IOException("could not find ${url.host}") }
        if (addresses.any { it.isLoopbackAddress || it.isAnyLocalAddress || it.isLinkLocalAddress || it.isSiteLocalAddress || it.isMulticastAddress || isUniqueLocal(it) }) {
            throw IOException("addresses on this phone or its local network are not allowed")
        }
    }

    private fun isUniqueLocal(a: InetAddress) = a.address.size == 16 && (a.address[0].toInt() and 0xFE) == 0xFC

    companion object {
        private val SENTENCE_PUNCT = Regex("[.!?:;]")
        private const val MAX_REDIRECTS = 3
        private const val MAX_BYTES = 1_500_000L
        private const val USER_AGENT = "Mozilla/5.0 (Linux; Android 14) Kamal"

        val defaultHttp: OkHttpClient = OkHttpClient.Builder()
            .followRedirects(false)
            .connectTimeout(10, TimeUnit.SECONDS)
            .readTimeout(20, TimeUnit.SECONDS)
            .build()

        private val RESULT = Regex(
            """<a[^>]*class="result__a"[^>]*href="([^"]+)"[^>]*>(.*?)</a>.*?<a[^>]*class="result__snippet"[^>]*>(.*?)</a>""",
            setOf(RegexOption.DOT_MATCHES_ALL),
        )

        fun parseSearch(html: String): List<SearchHit> = RESULT.findAll(html).mapNotNull { m ->
            val url = unwrap(decode(m.groupValues[1])) ?: return@mapNotNull null
            SearchHit(strip(m.groupValues[2]), url, strip(m.groupValues[3]))
        }.toList()

        /** DuckDuckGo wraps result links as //duckduckgo.com/l/?uddg=<encoded url>. */
        private fun unwrap(href: String): String? {
            val full = if (href.startsWith("//")) "https:$href" else href
            val parsed = full.toHttpUrlOrNull() ?: return null
            val target = parsed.queryParameter("uddg") ?: return full
            return URLDecoder.decode(target, "UTF-8").takeIf { it.toHttpUrlOrNull() != null }
        }

        private fun strip(s: String) = decode(s.replace(Regex("<[^>]+>"), "")).replace(Regex("\\s+"), " ").trim()

        fun htmlToText(html: String): String {
            val noScripts = html.replace(Regex("(?is)<(script|style|noscript|svg|head)[^>]*>.*?</\\1>"), " ")
            val breaks = noScripts.replace(Regex("(?i)</(p|div|li|h[1-6]|tr|br)>|<br\\s*/?>"), "\n")
            return decode(breaks.replace(Regex("<[^>]+>"), " "))
                .replace(Regex("[ \\t\\u00a0]+"), " ").replace(Regex("\\s*\\n\\s*"), "\n").trim()
                .lines().filter { it.length >= 25 || SENTENCE_PUNCT.containsMatchIn(it) }.joinToString("\n")
        }

        private fun decode(s: String) = s.replace("&amp;", "&").replace("&lt;", "<").replace("&gt;", ">")
            .replace("&quot;", "\"").replace("&#x27;", "'").replace("&#39;", "'").replace("&nbsp;", " ")
    }
}

fun webTools(web: WebClient): List<Tool> = listOf(WebSearch(web), WebFetch(web))

class WebSearch(private val web: WebClient) : Tool {
    override val name = "web_search"
    override val description = "Search the web."
    override val readOnly = false
    override val params = listOf(Param("query", ParamType.STRING))

    override suspend fun execute(args: Args): ToolResult {
        val query = args.string("query").trim()
        if (query.isEmpty()) throw ToolException("error: query is empty")
        val hits = try { web.search(query, SEARCH_RESULTS).take(SEARCH_RESULTS) } catch (e: IOException) { throw ToolException("error: search failed: ${e.message}") }
        if (hits.isEmpty()) return ToolResult("no results for: $query")
        return ToolResult(hits.mapIndexed { i, h -> "${i + 1}. ${h.title}\n   ${cleanUrl(h.url)}\n   ${h.snippet.cut(SNIPPET_CHARS)}" }.joinToString("\n\n"))
    }
}

class WebFetch(private val web: WebClient) : Tool {
    override val name = "web_fetch"
    override val description = "Read a web page."
    override val readOnly = false
    override val params = listOf(Param("url", ParamType.STRING))

    override suspend fun execute(args: Args): ToolResult {
        val url = args.string("url").trim()
        if (url.isEmpty()) throw ToolException("error: url is empty")
        val page = try { web.fetch(url) } catch (e: IOException) { throw ToolException("error: could not fetch $url: ${e.message}") }
        if (page.text.isBlank()) return ToolResult("the page at ${page.url} has no readable text")
        return ToolResult("${page.url}\n\n${page.text}")
    }
}

private const val SEARCH_RESULTS = 4
private const val SNIPPET_CHARS = 160

private fun String.cut(n: Int) = if (length <= n) this else take(n - 1).trimEnd() + "…"

private val TRACKING = Regex("^(utm_.*|fbclid|gclid|ref)$", RegexOption.IGNORE_CASE)

/** Drops tracking query parameters (utm_*, fbclid, gclid, ref) so results cost fewer tokens. */
internal fun cleanUrl(url: String): String {
    val parsed = url.toHttpUrlOrNull() ?: return url
    val drop = parsed.queryParameterNames.filter { TRACKING.matches(it) }
    if (drop.isEmpty()) return url
    val b = parsed.newBuilder()
    for (n in drop) b.removeAllQueryParameters(n)
    return b.build().toString()
}
