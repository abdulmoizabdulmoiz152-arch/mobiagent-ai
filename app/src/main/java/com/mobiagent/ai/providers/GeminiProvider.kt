package com.mobiagent.ai.providers

import kotlinx.coroutines.CancellationException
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
import java.io.InterruptedIOException
import java.net.SocketTimeoutException
import java.util.concurrent.TimeUnit
import kotlin.coroutines.resume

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

    /** Result of the HTTP exchange; the body is consumed on the OkHttp thread, never on Main. */
    private sealed interface HttpOutcome {
        data class Response(val code: Int, val body: String) : HttpOutcome
        data class Failure(val error: IOException) : HttpOutcome
        data class ProtocolError(val detail: String) : HttpOutcome
    }

    private suspend fun execute(request: Request): HttpOutcome =
        suspendCancellableCoroutine { cont ->
            val call = client.newCall(request)
            cont.invokeOnCancellation { runCatching { call.cancel() } }
            val callback = object : Callback {
                override fun onFailure(call: Call, e: IOException) {
                    if (cont.isActive) {
                        try {
                            cont.resume(HttpOutcome.Failure(e))
                        } catch (_: IllegalStateException) {
                            // The continuation was cancelled/completed concurrently; nothing to report.
                        }
                    }
                }

                override fun onResponse(call: Call, response: Response) {
                    val outcome = try {
                        response.use { resp ->
                            HttpOutcome.Response(resp.code, resp.body?.string().orEmpty())
                        }
                    } catch (e: IOException) {
                        HttpOutcome.Failure(e)
                    } catch (e: Exception) {
                        HttpOutcome.ProtocolError(e.javaClass.simpleName)
                    }
                    if (cont.isActive) {
                        try {
                            cont.resume(outcome)
                        } catch (_: IllegalStateException) {
                            // The continuation was cancelled/completed concurrently; nothing to report.
                        }
                    }
                }
            }
            try {
                call.enqueue(callback)
            } catch (e: Exception) {
                if (cont.isActive) {
                    try {
                        cont.resume(
                            HttpOutcome.Failure(
                                IOException("Could not start the request: ${e.javaClass.simpleName}")
                            )
                        )
                    } catch (_: IllegalStateException) {
                        // Already cancelled.
                    }
                }
            }
        }

    /**
     * Gemini keys are printable ASCII. Rejecting whitespace/control/non-ASCII characters
     * here gives a readable error before OkHttp header validation can throw.
     */
    private fun validateKeyCharacters(key: String): ProviderError? {
        if (key.isEmpty()) {
            return ProviderError(ProviderErrorCode.AUTH_FAILED, "API key is empty")
        }
        if (key.any { it.code !in 0x21..0x7e }) {
            return ProviderError(
                ProviderErrorCode.AUTH_FAILED,
                "API key contains unsupported characters (spaces, line breaks, or non-ASCII characters). Paste the key again in Settings."
            )
        }
        return null
    }

    private fun networkFailure(e: IOException): ProviderError {
        val timedOut = e is SocketTimeoutException ||
            (e is InterruptedIOException && e.message?.contains("timeout", ignoreCase = true) == true)
        val message = if (timedOut) {
            "Request timed out — check your connection and try again."
        } else {
            "Network unavailable — check your connection and try again."
        }
        return ProviderError(ProviderErrorCode.NETWORK_UNAVAILABLE, message)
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
            code == 400 && ((apiStatus == "INVALID_ARGUMENT" && safeMessage.contains("API key", true)) || apiStatus == "FAILED_PRECONDITION") ->
                ProviderError(ProviderErrorCode.AUTH_FAILED, "API key rejected: $safeMessage")
            code == 401 || code == 403 ->
                ProviderError(ProviderErrorCode.AUTH_FAILED, "Authentication failed: $safeMessage")
            code == 429 ->
                ProviderError(ProviderErrorCode.QUOTA_EXCEEDED, "Quota or rate limit exceeded: $safeMessage")
            code == 404 ->
                ProviderError(ProviderErrorCode.MODEL_NOT_FOUND, "Model not found: $safeMessage")
            code in 400..499 ->
                ProviderError(ProviderErrorCode.INVALID_REQUEST, "Request rejected: $safeMessage")
            code in 500..599 ->
                ProviderError(ProviderErrorCode.UNKNOWN, "Gemini service is temporarily unavailable (HTTP $code). Please try again later.")
            else ->
                ProviderError(ProviderErrorCode.UNKNOWN, "Provider error ($code): $safeMessage")
        }
    }

    override suspend fun validateKey(apiKey: String): ProviderResult<Unit> {
        val key = apiKey.trim()
        validateKeyCharacters(key)?.let { return ProviderResult.Failure(it) }
        return try {
            val request = Request.Builder()
                .url("$baseUrl/models?pageSize=1")
                .header("x-goog-api-key", key)
                .get()
                .build()
            when (val outcome = execute(request)) {
                is HttpOutcome.Response ->
                    if (outcome.code in 200..299) {
                        ProviderResult.Success(Unit)
                    } else {
                        ProviderResult.Failure(mapError(outcome.code, outcome.body))
                    }
                is HttpOutcome.Failure ->
                    ProviderResult.Failure(networkFailure(outcome.error))
                is HttpOutcome.ProtocolError ->
                    ProviderResult.Failure(
                        ProviderError(
                            ProviderErrorCode.UNKNOWN,
                            "Could not read the provider response. Please try again."
                        )
                    )
            }
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            ProviderResult.Failure(
                ProviderError(
                    ProviderErrorCode.UNKNOWN,
                    "Connection test failed due to an unexpected error. Please try again."
                )
            )
        }
    }

    override suspend fun generateText(
        apiKey: String,
        modelId: String,
        prompt: String,
        systemInstruction: String?
    ): ProviderResult<String> {
        val key = apiKey.trim()
        validateKeyCharacters(key)?.let { return ProviderResult.Failure(it) }
        val model = modelId.trim().ifBlank { defaultModelId }
        val encodedModel = encodeModelPath(model)
        if (encodedModel.isBlank()) {
            return ProviderResult.Failure(
                ProviderError(
                    ProviderErrorCode.INVALID_REQUEST,
                    "Model ID is invalid. Enter a valid Gemini model ID in Settings."
                )
            )
        }
        return try {
            val body = buildRequestBody(prompt, systemInstruction)
            val request = Request.Builder()
                .url("$baseUrl/models/$encodedModel:generateContent")
                .header("x-goog-api-key", key)
                .post(body.toRequestBody(JSON_MEDIA_TYPE))
                .build()
            when (val outcome = execute(request)) {
                is HttpOutcome.Response -> {
                    if (outcome.code in 200..299) {
                        val parsed = parseGenerateContentResponse(outcome.body)
                        if (parsed == null) {
                            ProviderResult.Failure(
                                ProviderError(
                                    ProviderErrorCode.UNKNOWN,
                                    "Provider returned an empty, blocked, or malformed response. Please try again."
                                )
                            )
                        } else {
                            ProviderResult.Success(parsed)
                        }
                    } else {
                        ProviderResult.Failure(mapError(outcome.code, outcome.body))
                    }
                }
                is HttpOutcome.Failure ->
                    ProviderResult.Failure(networkFailure(outcome.error))
                is HttpOutcome.ProtocolError ->
                    ProviderResult.Failure(
                        ProviderError(
                            ProviderErrorCode.UNKNOWN,
                            "Could not read the provider response. Please try again."
                        )
                    )
            }
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            ProviderResult.Failure(
                ProviderError(
                    ProviderErrorCode.UNKNOWN,
                    "Request failed due to an unexpected error. Please try again."
                )
            )
        }
    }

    override suspend fun generateWithImage(
        apiKey: String,
        modelId: String,
        prompt: String,
        imageJpeg: ByteArray,
        systemInstruction: String?
    ): ProviderResult<String> {
        val key = apiKey.trim()
        validateKeyCharacters(key)?.let { return ProviderResult.Failure(it) }
        if (!capabilities.vision) {
            return ProviderResult.Failure(ProviderError(ProviderErrorCode.INVALID_REQUEST, "Configured provider does not support vision."))
        }
        if (imageJpeg.isEmpty() || imageJpeg.size > MAX_IMAGE_BYTES) {
            return ProviderResult.Failure(ProviderError(ProviderErrorCode.INVALID_REQUEST, "Screen frame is missing or too large."))
        }
        val model = modelId.trim().ifBlank { defaultModelId }
        val encodedModel = encodeModelPath(model)
        if (encodedModel.isBlank()) {
            return ProviderResult.Failure(ProviderError(ProviderErrorCode.INVALID_REQUEST, "Model ID is invalid."))
        }
        return try {
            val body = buildVisionRequestBody(prompt, systemInstruction, imageJpeg)
            val request = Request.Builder()
                .url("$baseUrl/models/$encodedModel:generateContent")
                .header("x-goog-api-key", key)
                .post(body.toRequestBody(JSON_MEDIA_TYPE))
                .build()
            when (val outcome = execute(request)) {
                is HttpOutcome.Response -> {
                    if (outcome.code in 200..299) {
                        val parsed = parseGenerateContentResponse(outcome.body)
                        if (parsed == null) {
                            ProviderResult.Failure(ProviderError(ProviderErrorCode.UNKNOWN, "Vision response was empty or blocked."))
                        } else {
                            ProviderResult.Success(parsed)
                        }
                    } else {
                        ProviderResult.Failure(mapError(outcome.code, outcome.body))
                    }
                }
                is HttpOutcome.Failure -> ProviderResult.Failure(networkFailure(outcome.error))
                is HttpOutcome.ProtocolError -> ProviderResult.Failure(ProviderError(ProviderErrorCode.UNKNOWN, "Could not read the provider response."))
            }
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            ProviderResult.Failure(ProviderError(ProviderErrorCode.UNKNOWN, "Vision request failed due to an unexpected error."))
        }
    }

    companion object {
        private val JSON_MEDIA_TYPE = "application/json".toMediaType()
        private const val MAX_IMAGE_BYTES = 4 * 1024 * 1024

        /** Builds a generateContent body containing one transient JPEG screen frame. */
        internal fun buildVisionRequestBody(prompt: String, systemInstruction: String?, jpeg: ByteArray): String {
            val root = JSONObject()
            if (!systemInstruction.isNullOrBlank()) {
                root.put("systemInstruction", JSONObject().put(
                    "parts", JSONArray().put(JSONObject().put("text", systemInstruction))
                ))
            }
            val parts = JSONArray()
                .put(JSONObject().put("text", prompt))
                .put(
                    JSONObject().put(
                        "inlineData",
                        JSONObject()
                            .put("mimeType", "image/jpeg")
                            .put("data", java.util.Base64.getEncoder().encodeToString(jpeg))
                    )
                )
            root.put("contents", JSONArray().put(JSONObject().put("role", "user").put("parts", parts)))
            root.put("generationConfig", JSONObject().apply {
                put("temperature", 0.2)
                put("maxOutputTokens", 512)
            })
            return root.toString()
        }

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
