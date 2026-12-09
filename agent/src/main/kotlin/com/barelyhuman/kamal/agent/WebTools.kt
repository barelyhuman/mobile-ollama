package com.barelyhuman.kamal.agent

fun webTools(apiKey: () -> String?, web: OllamaWeb = HttpOllamaWeb(apiKey)): List<Tool> =
    listOf(WebSearch(web), WebFetch(web))

class WebSearch(
    private val web: OllamaWeb,
    private val maxChars: Int = 7_500,
) : Tool {
    override val name = "web_search"
    override val description =
        "Search the web for up-to-date information (documentation, errors, library versions). " +
            "Returns a numbered list of title, URL and a short snippet. Follow up with web_fetch on a result URL if you need the full page."
    override val readOnly = false
    override val params = listOf(
        Param("query", ParamType.STRING, "Search query"),
        Param("max_results", ParamType.INTEGER, "How many results to return (default 5, max 10)", required = false),
    )

    override suspend fun execute(args: Args): ToolResult {
        val query = args.string("query").trim()
        if (query.isBlank()) throw ToolException("error: query is empty")
        val maxResults = (args.intOrNull("max_results") ?: 5).coerceIn(1, 10)
        val hits = web.search(query, maxResults).results.take(maxResults)
        if (hits.isEmpty()) return ToolResult("no results for query: $query")
        return ToolResult(formatHits(hits))
    }

    private fun formatHits(hits: List<WebSearchHit>): String {
        val lines = mutableListOf<String>()
        var size = 0
        var shown = 0
        for ((i, hit) in hits.withIndex()) {
            val block = buildString {
                append(i + 1).append(". ").append(hit.title.ifBlank { "(no title)" }).append('\n')
                append("   ").append(hit.url.ifBlank { "(no url)" }).append('\n')
                append("   ").append(hit.content.trim().replace('\n', ' ').take(400))
            }
            if (lines.isNotEmpty() && size + block.length + 1 > maxChars) break
            lines += block
            size += block.length + 1
            shown++
        }
        val more = if (shown < hits.size) "\n[${hits.size - shown} more results not shown; lower max_results or fetch one URL]" else ""
        return lines.joinToString("\n\n") + more
    }
}

class WebFetch(
    private val web: OllamaWeb,
    private val maxChars: Int = 7_500,
) : Tool {
    override val name = "web_fetch"
    override val description =
        "Fetch the main text of one web page by URL (for example a link from web_search). Returns the page title and content."
    override val readOnly = false
    override val params = listOf(Param("url", ParamType.STRING, "URL to fetch"))

    override suspend fun execute(args: Args): ToolResult {
        val url = args.string("url").trim()
        if (url.isBlank()) throw ToolException("error: url is empty")
        val page = web.fetch(url)
        val title = page.title.ifBlank { "(no title)" }
        var body = page.content.trim()
        if (body.isEmpty()) return ToolResult("title: $title\n(empty page)")
        if (body.length > maxChars) {
            body = body.take(maxChars) + "\n[page content truncated at $maxChars characters; the page may be longer]"
        }
        val linkNote = if (page.links.isEmpty()) "" else "\n[${page.links.size} links on page; ask to fetch a specific URL if needed]"
        return ToolResult("title: $title\n$body$linkNote")
    }
}

val WEB_TOOL_NAMES = setOf("web_search", "web_fetch")