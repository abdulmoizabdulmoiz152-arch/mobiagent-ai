package com.mobiagent.ai.tools

import android.content.Context
import com.mobiagent.ai.research.ResearchEngine
import kotlinx.coroutines.CancellationException
import org.json.JSONObject

/**
 * Performs real in-chat web research via DuckDuckGo HTML endpoint.
 * Returns results with clickable citations. Never claims delivery or fabrication.
 */
class WebSearchResearchTool(private val context: Context) : DeviceTool {
    private val engine = ResearchEngine()

    override val descriptor = ToolDescriptor(
        id = "web_search_research",
        displayName = "Web research",
        description = "Search the web and return sourced results with citations inside MobiAgent chat.",
        inputHint = "{\"query\":\"today's weather in Karachi\"}",
        requiredArgs = listOf("query"),
        risk = RiskLevel.R1_LOW_REVERSIBLE,
        requiresConfirmation = false,
        expectedPostcondition = "Search results with titles, URLs, and snippets returned."
    )

    override fun validate(arguments: JSONObject): String? {
        val query = arguments.optString("query").trim()
        if (query.isEmpty()) return "Provide a 'query' to research."
        return null
    }

    override suspend fun execute(arguments: JSONObject): ToolResult {
        validate(arguments)?.let { return ToolResult(false, it, errorCode = ToolErrorCode.INVALID_ARGUMENTS) }
        val query = arguments.optString("query").trim()
        return try {
            val result = engine.search(query)
            when (result) {
                is ResearchEngine.ResearchSearchResult.Success -> {
                    val formatted = result.results.joinToString("\n\n") { r ->
                        "- ${r.title}\n  ${r.url}\n  ${r.snippet.take(300)}"
                    }
                    ToolResult(
                        success = true,
                        message = "Web research results for \"$query\":\n\n$formatted",
                        evidence = "${result.results.size} source(s) from DuckDuckGo"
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