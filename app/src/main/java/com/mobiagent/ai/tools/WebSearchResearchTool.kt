package com.mobiagent.ai.tools

import android.content.Context
import com.mobiagent.ai.research.ResearchEngine
import com.mobiagent.ai.research.ResearchRepository
import com.mobiagent.ai.research.ResearchSummarizer
import kotlinx.coroutines.CancellationException
import org.json.JSONArray
import org.json.JSONObject

/**
 * Performs real in-chat web research via DuckDuckGo lite endpoint.
 * Returns an extractive summary with numbered source citations and stores results locally.
 * Never claims delivery or fabricates results.
 */
class WebSearchResearchTool(
    @Suppress("unused") private val context: Context,
    private val engine: ResearchEngine = ResearchEngine(),
    private val repository: ResearchRepository? = null
) : DeviceTool {

    override val descriptor = ToolDescriptor(
        id = "web_search_research",
        displayName = "Web research",
        description = "Search the web and return sourced results with numbered citations inside MobiAgent chat.",
        inputHint = "{\"query\":\"today's weather in Karachi\"}",
        requiredArgs = listOf("query"),
        risk = RiskLevel.R1_LOW_REVERSIBLE,
        requiresConfirmation = false,
        expectedPostcondition = "Search results with titles, URLs, and snippets returned."
    )

    override fun validate(arguments: JSONObject): String? {
        val query = arguments.optString("query").trim()
        if (query.isEmpty()) return "Provide a 'query' to research."
        if (query.length > 300) return "Query is too long (max 300 characters)."
        return null
    }

    override suspend fun execute(arguments: JSONObject): ToolResult {
        validate(arguments)?.let { return ToolResult(false, it, errorCode = ToolErrorCode.INVALID_ARGUMENTS) }
        val query = arguments.optString("query").trim()
        return try {
            val result = engine.search(query)
            when (result) {
                is ResearchEngine.ResearchSearchResult.Success -> {
                    val summary = ResearchSummarizer.summarize(query, result.results)
                    runCatching { repository?.saveAll(query, summary.citations) }
                    val citations = JSONArray()
                    summary.citations.forEachIndexed { index, c ->
                        citations.put(JSONObject().apply {
                            put("index", index + 1)
                            put("title", c.title)
                            put("url", c.url)
                            put("source", c.source)
                        })
                    }
                    ToolResult(
                        success = true,
                        message = summary.summaryText,
                        evidence = "${summary.citations.size} source(s) from DuckDuckGo; citations attached",
                        data = JSONObject().apply {
                            put("query", query)
                            put("citations", citations)
                        }
                    )
                }
                is ResearchEngine.ResearchSearchResult.Failure -> {
                    ToolResult(false, result.error, errorCode = ToolErrorCode.PLATFORM_UNSUPPORTED)
                }
            }
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            ToolResult(false, "Research failed: ${e.javaClass.simpleName}", errorCode = ToolErrorCode.INTERNAL_ERROR)
        }
    }
}
