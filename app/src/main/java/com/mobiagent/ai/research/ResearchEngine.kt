package com.mobiagent.ai.research

import okhttp3.OkHttpClient
import okhttp3.Request
import java.net.URLEncoder

/**
 * Performs real web research via DuckDuckGo HTML endpoint (no API key required).
 * Extracts titles, URLs, and snippets from results. Returns results with citations.
 * Network failures and blocked/CAPTCHA responses are reported honestly.
 */
class ResearchEngine(
    private val client: OkHttpClient = OkHttpClient.Builder()
        .connectTimeout(20, java.util.concurrent.TimeUnit.SECONDS)
        .readTimeout(30, java.util.concurrent.TimeUnit.SECONDS)
        .build()
) {
    private val userAgent = "Mozilla/5.0 (Linux; Android 12; Nokia 3.4) AppleWebKit/537.36"

    suspend fun search(query: String, maxResults: Int = 5): ResearchSearchResult {
        val encoded = URLEncoder.encode(query, "UTF-8")
        val url = "https://lite.duckduckgo.com/lite/?q=$encoded"
        val request = Request.Builder()
            .url(url)
            .header("User-Agent", userAgent)
            .header("Accept", "text/html")
            .build()

        return try {
            val response = client.newCall(request).execute()
            val body = response.body?.string() ?: ""
            if (!response.isSuccessful) {
                ResearchSearchResult.Failure("Search returned HTTP ${response.code}")
            } else if (body.contains("unusual traffic", ignoreCase = true) ||
                body.contains("captcha", ignoreCase = true) ||
                body.contains("robot", ignoreCase = true)) {
                ResearchSearchResult.Failure("Search engine presented a CAPTCHA or blocked the request. Try again later.")
            } else {
                val results = parseResults(body, maxResults)
                if (results.isEmpty()) {
                    ResearchSearchResult.Failure("No search results found for: $query")
                } else {
                    ResearchSearchResult.Success(results)
                }
            }
        } catch (e: java.net.SocketTimeoutException) {
            ResearchSearchResult.Failure("Search timed out — check your connection.")
        } catch (e: java.io.IOException) {
            ResearchSearchResult.Failure("Network unavailable — check your connection.")
        } catch (e: Exception) {
            ResearchSearchResult.Failure("Search failed: ${e.javaClass.simpleName}")
        }
    }

    private fun parseResults(html: String, maxResults: Int): List<ResearchResult> {
        val results = mutableListOf<ResearchResult>()
        // DuckDuckGo lite results are in <a rel="nofollow" href="...">Title</a> followed by <td class="result-snippet">Snippet</td>
        val linkPattern = """<a[^>]+rel="nofollow"[^>]+href="([^"]+)"[^>]*>(.*?)</a>""".toRegex()
        val snippetPattern = """<td class="result-snippet">(.*?)</td>""".toRegex()

        val links = linkPattern.findAll(html).toList()
        val snippets = snippetPattern.findAll(html).toList()

        for (i in links.indices) {
            if (results.size >= maxResults) break
            val link = links[i]
            val rawUrl = link.groupValues[1]
            val rawTitle = link.groupValues[2].removeSurrounding("<b>", "</b>").removeSurrounding("<b>", "</b>")

            // Skip redirect links and ads
            if (rawUrl.contains("duckduckgo.com/l/") || rawUrl.contains("duckduckgo.com/y.js")) continue

            val title = stripHtml(rawTitle).trim()
            val url = rawUrl.takeIf { it.startsWith("http") } ?: ""

            val snippet = if (i < snippets.size) {
                stripHtml(snippets[i].groupValues[1]).trim()
            } else ""

            if (title.isNotBlank() && url.isNotBlank()) {
                results.add(ResearchResult(title = title, url = url, snippet = snippet, source = "DuckDuckGo"))
            }
        }
        return results
    }

    private fun stripHtml(html: String): String {
        return html
            .replace("<[^>]+>".toRegex(), "")
            .replace("&amp;", "&")
            .replace("&lt;", "<")
            .replace("&gt;", ">")
            .replace("&quot;", "\"")
            .replace("&#39;", "'")
            .replace("&nbsp;", " ")
            .trim()
    }

    sealed class ResearchSearchResult {
        data class Success(val results: List<ResearchResult>) : ResearchSearchResult()
        data class Failure(val error: String) : ResearchSearchResult()
    }
}