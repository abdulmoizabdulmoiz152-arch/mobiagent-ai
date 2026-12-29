package com.mobiagent.ai.research

import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.suspendCancellableCoroutine
import okhttp3.Call
import okhttp3.Callback
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.Response
import java.io.IOException
import java.net.SocketTimeoutException
import java.net.URLEncoder
import java.util.concurrent.TimeUnit
import kotlin.coroutines.resume

/**
 * Performs real web research via the DuckDuckGo HTML endpoint (no API key required).
 * Extracts titles, URLs, and snippets with citations. Network failures, timeouts, cancellation,
 * CAPTCHA and empty results are reported honestly; no results are ever invented.
 */
class ResearchEngine(
    private val client: OkHttpClient = OkHttpClient.Builder()
        .connectTimeout(20, TimeUnit.SECONDS)
        .readTimeout(30, TimeUnit.SECONDS)
        .callTimeout(45, TimeUnit.SECONDS)
        .build()
) {
    private val userAgent = "Mozilla/5.0 (Linux; Android 12; Nokia 3.4) AppleWebKit/537.36"

    private sealed interface FetchOutcome {
        data class Response(val code: Int, val body: String) : FetchOutcome
        data class Failure(val error: IOException) : FetchOutcome
        data class ProtocolError(val detail: String) : FetchOutcome
    }

    private suspend fun fetch(request: Request): FetchOutcome = suspendCancellableCoroutine { cont ->
        val call = client.newCall(request)
        cont.invokeOnCancellation { runCatching { call.cancel() } }
        val callback = object : Callback {
            override fun onFailure(call: Call, e: IOException) {
                if (cont.isActive) {
                    runCatching { cont.resume(FetchOutcome.Failure(e)) }
                }
            }

            override fun onResponse(call: Call, response: Response) {
                val outcome = try {
                    response.use { resp -> FetchOutcome.Response(resp.code, resp.body?.string().orEmpty()) }
                } catch (e: IOException) {
                    FetchOutcome.Failure(e)
                } catch (e: Exception) {
                    FetchOutcome.ProtocolError(e.javaClass.simpleName)
                }
                if (cont.isActive) {
                    runCatching { cont.resume(outcome) }
                }
            }
        }
        try {
            call.enqueue(callback)
        } catch (e: Exception) {
            if (cont.isActive) {
                runCatching { cont.resume(FetchOutcome.Failure(IOException("Could not start search: ${e.javaClass.simpleName}"))) }
            }
        }
    }

    suspend fun search(query: String, maxResults: Int = 5): ResearchSearchResult {
        val trimmed = query.trim()
        if (trimmed.isEmpty()) return ResearchSearchResult.Failure("Provide a search query.")
        if (trimmed.length > 300) return ResearchSearchResult.Failure("Search query is too long (max 300 characters).")
        val limit = maxResults.coerceIn(1, 10)
        val encoded = URLEncoder.encode(trimmed, "UTF-8")
        val request = Request.Builder()
            .url("https://lite.duckduckgo.com/lite/?q=$encoded")
            .header("User-Agent", userAgent)
            .header("Accept", "text/html")
            .build()
        return try {
            when (val outcome = fetch(request)) {
                is FetchOutcome.Response -> {
                    if (outcome.code !in 200..299) {
                        ResearchSearchResult.Failure("Search returned HTTP ${outcome.code}. No results were retrieved.")
                    } else if (isBlockedPage(outcome.body)) {
                        ResearchSearchResult.Failure("Search engine presented a CAPTCHA or blocked the request. Try again later.")
                    } else {
                        val results = parseResults(outcome.body, limit)
                        if (results.isEmpty()) {
                            ResearchSearchResult.Failure("No search results found for: $trimmed")
                        } else {
                            ResearchSearchResult.Success(results)
                        }
                    }
                }
                is FetchOutcome.Failure -> {
                    val timedOut = outcome.error is SocketTimeoutException
                    ResearchSearchResult.Failure(
                        if (timedOut) "Search timed out — check your connection."
                        else "Network unavailable — check your connection."
                    )
                }
                is FetchOutcome.ProtocolError ->
                    ResearchSearchResult.Failure("Could not read search results (${outcome.detail}).")
            }
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            ResearchSearchResult.Failure("Search failed: ${e.javaClass.simpleName}")
        }
    }

    private fun isBlockedPage(body: String): Boolean =
        body.contains("unusual traffic", ignoreCase = true) ||
            body.contains("captcha", ignoreCase = true) ||
            body.contains("robot check", ignoreCase = true)

    internal fun parseResults(html: String, maxResults: Int): List<ResearchResult> {
        val results = mutableListOf<ResearchResult>()
        val anchorPattern = Regex("""<a\b([^>]*)>(.*?)</a>""", setOf(RegexOption.DOT_MATCHES_ALL, RegexOption.IGNORE_CASE))
        val relNofollow = Regex("""\brel\s*=\s*["'][^"']*nofollow[^"']*["']""", RegexOption.IGNORE_CASE)
        val hrefPattern = Regex("""\bhref\s*=\s*["']([^"']+)["']""", RegexOption.IGNORE_CASE)
        val snippetPattern = Regex("""<td\b[^>]*class\s*=\s*["'][^"']*result-snippet[^"']*["'][^>]*>(.*?)</td>""", setOf(RegexOption.DOT_MATCHES_ALL, RegexOption.IGNORE_CASE))

        val snippets = snippetPattern.findAll(html).map { stripHtml(it.groupValues[1]) }.toList()
        val seenUrls = mutableSetOf<String>()
        var snippetIndex = 0
        for (anchor in anchorPattern.findAll(html)) {
            if (results.size >= maxResults) break
            val attrs = anchor.groupValues[1]
            val rawTitle = anchor.groupValues[2]
            if (!relNofollow.containsMatchIn(attrs)) continue
            val rawUrl = hrefPattern.find(attrs)?.groupValues?.get(1).orEmpty()
            if (rawUrl.contains("duckduckgo.com/l/") || rawUrl.contains("duckduckgo.com/y.js")) continue
            val title = stripHtml(rawTitle)
            val url = normalizeUrl(rawUrl) ?: continue
            if (title.isBlank() || !seenUrls.add(url)) continue
            val snippet = snippets.getOrNull(snippetIndex).orEmpty()
            snippetIndex++
            results += ResearchResult(title = title.take(300), url = url, snippet = snippet.take(800), source = "DuckDuckGo")
        }
        return results
    }

    private fun normalizeUrl(raw: String): String? {
        val url = raw.trim()
        if (!url.startsWith("http://") && !url.startsWith("https://")) return null
        if (url.length > 2048 || url.any { it.isWhitespace() || it.isISOControl() }) return null
        return url
    }

    private fun stripHtml(html: String): String = decodeEntities(
        html.replace(Regex("<[^>]+>"), " ")
    ).replace(Regex("\\s+"), " ").trim()

    private fun decodeEntities(text: String): String {
        var out = text
            .replace("&amp;", "&")
            .replace("&lt;", "<")
            .replace("&gt;", ">")
            .replace("&quot;", "\"")
            .replace("&#39;", "'")
            .replace("&apos;", "'")
            .replace("&nbsp;", " ")
        out = Regex("&#x([0-9a-fA-F]+);").replace(out) { m ->
            m.groupValues[1].toIntOrNull(16)?.let { String(Character.toChars(it)) } ?: m.value
        }
        out = Regex("&#([0-9]+);").replace(out) { m ->
            m.groupValues[1].toIntOrNull()?.let { String(Character.toChars(it)) } ?: m.value
        }
        return out
    }

    sealed class ResearchSearchResult {
        data class Success(val results: List<ResearchResult>) : ResearchSearchResult()
        data class Failure(val error: String) : ResearchSearchResult()
    }
}
