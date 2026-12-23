package com.mobiagent.ai.providers

import kotlinx.coroutines.suspendCancellableCoroutine
import okhttp3.Call
import okhttp3.Callback
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.RequestBody.Companion.toRequestBody
import okhttp3.Response
import org.json.JSONArray
import org.json.JSONObject
import java.io.IOException
import java.util.concurrent.TimeUnit
import kotlin.coroutines.resume
import kotlin.coroutines.resumeWithException

/**
 * Gemini provider adapter using the stable v1beta generateContent REST surface.
 * Docs checked 2026-12-23: generateContent remains fully supported; the newer Interactions API
 * is also available. Model ID is user-configurable; default is a current stable Flash-Lite model.
 * The API key is sent via x-goog-api-key header, never in URLs or logs.
 */
class GeminiProvider(
    private val client: OkHttpClient = OkHttpClient.Builder()
        .connectTimeout(20, TimeUnit.SECONDS)
        .readTimeout(60, TimeUnit.SECONDS)
        .callTimeout(90, TimeUnit.SECONDS)
        .build()
) : AiProvider {
    override val providerId = "gemini"
    override val displayName = "Google Gemini"
    override val defaultModelId = "gemini-3.5-flash-lite"
    override val privacyPolicyUrl = "https://ai.google.dev/gemini-api/terms"
    override val capabilities = ProviderCapabilities(
        text = true,
        streaming = false,
        toolCalls = true,
        structuredOutput = true,
        vision = true,
        audioInput = false,
        tts = false,
        stt = false,
        searchGrounding = false
    )

    private val baseUrl = "https://generativelanguage.googleapis.com/v1beta"

    private suspend fun execute(request: Request): Response {
        val call = client.newCall(request)
        return suspendCancellableCoroutine { cont ->
            cont.invokeOnCancellation { call.cancel() }
            call.enqueue(object : Callback {
                override fun onFailure(call: Call, e: IOException) {
                    if (cont.isActive) cont.resumeWithException(e)
                }

                override fun onResponse(call: Call, response: Response) {
                    if (cont.isActive) cont.resume(response) else response.close()
                }
            })
        }
    }

    /// Maps an HTTP failure response to a typed provider error. Visible for tests.
    internal fun mapError(code: Int, body: String): ProviderError {
        val apiStatus = try {
            JSONObject(body).optJSONObject("error")?.optString("status").orEmpty()
        } catch (e: Exception) {
            ""
        }
        val message = try {
            JSONObject(body).optJSONObject("error")?.optString("message").orEmpty()
        } catch (e: Exception) {
            ""
        }
        val safeMessage = if (message.isBlank()) "HTTP $code" else message.take(200)
        return when {
            code == 400 && (apiStatus == "INVALID_ARGUMENT" && safeMessage.contains("API key", true) || apiStatus == "FAILED_PRECONDITION") ->
                ProviderError(ProviderErrorCode.AUTH_FAILED, "API key rejected: $safeMessage")
            code == 401 || code == 403 ->
                ProviderError(ProviderErrorCode.AUTH_FAILED, "Authentication failed: $safeMessage")
            code == 429 ->
                ProviderError(ProviderErrorCode.QUOTA_EXCEEDED, "Quota or rate limit exceeded: $safeMessage")
            code == 404 ->
                ProviderError(ProviderErrorCode.MODEL_NOT_FOUND, "Model not found: $safeMessage")
            code in 400..499 ->
                ProviderError(ProviderErrorCode.INVALID_REQUEST, "Request rejected: $safeMessage")
            else ->
                ProviderError(ProviderErrorCode.UNKNOWN, "Provider error ($code): $safeMessage")
        }
    }

    override suspend fun validateKey(apiKey: String): ProviderResult<Unit> {
        if (apiKey.isBlank()) {
            return ProviderResult.Failure(ProviderError(ProviderErrorCode.AUTH_FAILED, "API key is empty"))
        }
        val request = Request.Builder()
            .url("$baseUrl/models?pageSize=1")
            .header("x-goog-api-key", apiKey)
            .get()
            .build()
        return try {
            execute(request).use { resp ->
                if (resp.isSuccessful) {
                    ProviderResult.Success(Unit)
                } else {
                    ProviderResult.Failure(mapError(resp.code, resp.body?.string().orEmpty()))
                }
            }
        } catch (e: IOException) {
            ProviderResult.Failure(ProviderError(ProviderErrorCode.NETWORK_UNAVAILABLE, "Network unavailable — check your connection and try again."))
        } catch (e: Exception) {
            ProviderResult.Failure(ProviderError(ProviderErrorCode.UNKNOWN, "Connection test failed: ${e.message?.take(120)}"))
        }
    }

    override suspend fun generateText(
        apiKey: String,
        modelId: String,
        prompt: String,
        systemInstruction: String?
    ): ProviderResult<String> {
        if (apiKey.isBlank()) {
            return ProviderResult.Failure(ProviderError(ProviderErrorCode.AUTH_FAILED, "No API key configured"))
        }
        val model = modelId.ifBlank { defaultModelId }
        val body = buildRequestBody(prompt, systemInstruction)
        val request = Request.Builder()
            .url("$baseUrl/models/${encodeModelPath(model)}:generateContent")
            .header("x-goog-api-key", apiKey)
            .post(body.toRequestBody(JSON_MEDIA_TYPE))
            .build()
        return try {
            execute(request).use { resp ->
                val text = resp.body?.string().orEmpty()
                if (resp.isSuccessful) {
                    val parsed = parseGenerateContentResponse(text)
                    if (parsed == null) {
                        ProviderResult.Failure(ProviderError(ProviderErrorCode.UNKNOWN, "Provider returned an empty or blocked response"))
                    } else {
                        ProviderResult.Success(parsed)
                    }
                } else {
                    ProviderResult.Failure(mapError(resp.code, text))
                }
            }
        } catch (e: IOException) {
            ProviderResult.Failure(ProviderError(ProviderErrorCode.NETWORK_UNAVAILABLE, "Network unavailable — check your connection and try again."))
        } catch (e: Exception) {
            ProviderResult.Failure(ProviderError(ProviderErrorCode.UNKNOWN, "Request failed: ${e.message?.take(120)}"))
        }
    }

    companion object {
        private val JSON_MEDIA_TYPE = "application/json".toMediaType()

        /** Prevent path manipulation via user-supplied model IDs. */
        internal fun encodeModelPath(modelId: String): String =
            modelId.trim().removePrefix("models/")
                .filter { it.isLetterOrDigit() || it == '-' || it == '.' || it == '_' }
                .trimStart('.')

        internal fun buildRequestBody(prompt: String, systemInstruction: String?): String {
            val root = JSONObject()
            if (!systemInstruction.isNullOrBlank()) {
                root.put("systemInstruction", JSONObject().put(
                    "parts", JSONArray().put(JSONObject().put("text", systemInstruction))
                ))
            }
            root.put("contents", JSONArray().put(JSONObject().put(
                "role", "user"
            ).put(
                "parts", JSONArray().put(JSONObject().put("text", prompt))
            )))
            root.put("generationConfig", JSONObject().apply {
                put("temperature", 0.2)
                put("maxOutputTokens", 1024)
                put("responseMimeType", "application/json")
            })
            return root.toString()
        }

        /** Extract text from a generateContent response, or null if empty/blocked. Pure for tests. */
        internal fun parseGenerateContentResponse(raw: String): String? = try {
            val json = JSONObject(raw)
            val promptFeedback = json.optJSONObject("promptFeedback")
            if (promptFeedback?.optString("blockReason").orEmpty().isNotBlank()) {
                null
            } else {
                val candidates = json.optJSONArray("candidates")
                val parts = candidates?.optJSONObject(0)
                    ?.optJSONObject("content")?.optJSONArray("parts")
                val sb = StringBuilder()
                if (parts != null) {
                    for (i in 0 until parts.length()) {
                        val t = parts.optJSONObject(i)?.optString("text").orEmpty()
                        if (t.isNotEmpty()) sb.append(t)
                    }
                }
                sb.toString().takeIf { it.isNotBlank() }
            }
        } catch (e: Exception) {
            null
        }
    }
}
