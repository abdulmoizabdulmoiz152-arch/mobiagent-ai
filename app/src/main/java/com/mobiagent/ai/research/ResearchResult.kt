package com.mobiagent.ai.research

data class ResearchResult(
    val title: String,
    val url: String,
    val snippet: String,
    val source: String
)

data class ResearchSummary(
    val query: String,
    val summaryText: String,
    val citations: List<ResearchResult>
)

/**
 * Builds an extractive, citation-backed summary from real search results only.
 * It never invents facts or sources; missing snippets are shown as unavailable and results are
 * limited to the numbered source list.
 */
object ResearchSummarizer {
    fun summarize(query: String, results: List<ResearchResult>, maxResults: Int = 5): ResearchSummary {
        val top = results.take(maxResults.coerceIn(1, 10))
        if (top.isEmpty()) {
            return ResearchSummary(
                query = query,
                summaryText = "No results were retrieved for \"$query\", so no summary can be produced.",
                citations = emptyList()
            )
        }
        val findings = top.mapIndexed { index, result ->
            val snippet = result.snippet.trim().ifBlank { "(no snippet provided by source)" }
            "• ${snippet.take(400)} [${index + 1}]"
        }.joinToString("\n")
        val sources = top.mapIndexed { index, result ->
            "[${index + 1}] ${result.title} — ${result.url} (source: ${result.source})"
        }.joinToString("\n")
        val text = buildString {
            appendLine("Research summary for \"$query\" (extractive from retrieved snippets):")
            appendLine(findings)
            appendLine()
            appendLine("Sources:")
            append(sources)
        }
        return ResearchSummary(query = query, summaryText = text, citations = top)
    }
}
