package com.mobiagent.ai

import com.mobiagent.ai.providers.GeminiProvider
import com.mobiagent.ai.providers.ProviderErrorCode
import com.mobiagent.ai.providers.ProviderResult
import com.mobiagent.ai.ui.readableFailure
import com.mobiagent.ai.ui.runCancellableCatching
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.runBlocking
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.OkHttpClient
import okhttp3.Protocol
import okhttp3.Request
import okhttp3.Response
import okhttp3.ResponseBody.Companion.toResponseBody
import okio.Buffer
import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Assert.fail
import org.junit.Test
import java.net.SocketTimeoutException
import java.net.UnknownHostException
import java.util.concurrent.atomic.AtomicInteger
import java.util.concurrent.atomic.AtomicReference

/**
 * Regression coverage for the two user-triggered network paths (Test connection and Send).
 * Every HTTP response is mocked in-process; no real API key or network call is used.
 */
class GeminiProviderMockedResponseTest {
    private val testKey = "unit-test-dummy-key-not-real"
    private val modelId = "gemini-3.5-flash-lite"
    private val responseJsonMediaType = "application/json; charset=utf-8".toMediaType()

    private class CapturedRequest(
        val request: Request,
        val bodyUtf8: String
    )

    private fun mockingClient(
        code: Int,
        body: String,
        captured: AtomicReference<CapturedRequest?>? = null
    ): OkHttpClient = OkHttpClient.Builder()
        .addInterceptor { chain ->
            val request = chain.request()
            val text = Buffer().also { buffer -> request.body?.writeTo(buffer) }.readUtf8()
            captured?.set(CapturedRequest(request, text))
            Response.Builder()
                .request(request)
                .protocol(Protocol.HTTP_1_1)
                .code(code)
                .message("Mocked")
                .body(body.toResponseBody(responseJsonMediaType))
                .build()
        }
        .build()

    private fun failingClient(
        error: java.io.IOException,
        captured: AtomicReference<CapturedRequest?>? = null
    ): OkHttpClient = OkHttpClient.Builder()
        .addInterceptor { chain ->
            val request = chain.request()
            captured?.set(CapturedRequest(request, ""))
            throw error
        }
        .build()

    private fun failure(result: ProviderResult<*>): com.mobiagent.ai.providers.ProviderError {
        assertTrue("Expected ProviderResult.Failure but was $result", result is ProviderResult.Failure)
        return (result as ProviderResult.Failure).error
    }

    @Test
    fun validateKeySuccessUsesDeleteSafeHeaderAndExpectedEndpoint() = runBlocking {
        val captured = AtomicReference<CapturedRequest?>()
        val provider = GeminiProvider(
            mockingClient(200, """{"models":[{"name":"models/dummy"}]}""", captured)
        )

        val result = provider.validateKey(testKey)

        assertTrue(result is ProviderResult.Success<*>)
        val request = captured.get()?.request ?: error("request was not sent")
        assertEquals("GET", request.method)
        assertEquals(
            "https://generativelanguage.googleapis.com/v1beta/models?pageSize=1",
            request.url.toString()
        )
        assertEquals(testKey, request.header("x-goog-api-key"))
        assertFalse("API key must never be placed in the URL", request.url.toString().contains(testKey))
    }

    @Test
    fun validateKeyInvalidApiKeyReturnsReadableAuthFailure() = runBlocking {
        val body = """{"error":{"code":400,"message":"API key not valid. Please pass a valid API key.","status":"INVALID_ARGUMENT"}}"""
        val provider = GeminiProvider(mockingClient(400, body))

        val error = failure(provider.validateKey(testKey))

        assertEquals(ProviderErrorCode.AUTH_FAILED, error.code)
        assertTrue(error.message.contains("API key", ignoreCase = true))
        assertFalse(error.message.contains(testKey))
    }

    @Test
    fun generateTextSuccessParsesCandidatesAndSendsExpectedRequest() = runBlocking {
        val captured = AtomicReference<CapturedRequest?>()
        val response = """{"candidates":[{"content":{"parts":[{"text":"Hello "},{"text":"from mock"}]}}]}"""
        val provider = GeminiProvider(mockingClient(200, response, captured))

        val result = provider.generateText(
            apiKey = testKey,
            modelId = modelId,
            prompt = "Create a local note: milk and eggs",
            systemInstruction = "Return strict JSON."
        )

        assertTrue(result is ProviderResult.Success<*>)
        assertEquals("Hello from mock", (result as ProviderResult.Success<*>).value)
        val sent = captured.get() ?: error("request was not sent")
        assertEquals("POST", sent.request.method)
        assertEquals(
            "https://generativelanguage.googleapis.com/v1beta/models/$modelId:generateContent",
            sent.request.url.toString()
        )
        assertEquals(testKey, sent.request.header("x-goog-api-key"))
        val json = JSONObject(sent.bodyUtf8)
        assertEquals("Create a local note: milk and eggs", json
            .getJSONArray("contents").getJSONObject(0)
            .getJSONArray("parts").getJSONObject(0)
            .getString("text"))
        assertEquals("Return strict JSON.", json
            .getJSONObject("systemInstruction")
            .getJSONArray("parts").getJSONObject(0)
            .getString("text"))
        assertEquals(
            "application/json",
            json.getJSONObject("generationConfig").getString("responseMimeType")
        )
    }

    @Test
    fun generateTextInvalidApiKeyReturnsAuthFailure() = runBlocking {
        val body = """{"error":{"code":400,"message":"API key not valid. Please pass a valid API key.","status":"INVALID_ARGUMENT"}}"""
        val provider = GeminiProvider(mockingClient(400, body))

        val error = failure(provider.generateText(testKey, modelId, "hello"))

        assertEquals(ProviderErrorCode.AUTH_FAILED, error.code)
        assertTrue(error.message.isNotBlank())
    }

    @Test
    fun generateTextModelNotFoundReturnsModelNotFound() = runBlocking {
        val body = """{"error":{"code":404,"message":"models/does-not-exist is not found","status":"NOT_FOUND"}}"""
        val provider = GeminiProvider(mockingClient(404, body))

        val error = failure(provider.generateText(testKey, "missing-model", "hello"))

        assertEquals(ProviderErrorCode.MODEL_NOT_FOUND, error.code)
        assertTrue(error.message.contains("Model not found", ignoreCase = true))
    }

    @Test
    fun generateTextQuotaOrRateLimitReturnsQuotaExceeded() = runBlocking {
        val body = """{"error":{"code":429,"message":"Quota exceeded for quota metric","status":"RESOURCE_EXHAUSTED"}}"""
        val provider = GeminiProvider(mockingClient(429, body))

        val error = failure(provider.generateText(testKey, modelId, "hello"))

        assertEquals(ProviderErrorCode.QUOTA_EXCEEDED, error.code)
        assertTrue(error.message.contains("Quota", ignoreCase = true) || error.message.contains("rate limit", ignoreCase = true))
    }

    @Test
    fun generateTextServerUnavailableReturnsVisibleFailure() = runBlocking {
        val provider = GeminiProvider(mockingClient(503, "Service Unavailable"))

        val error = failure(provider.generateText(testKey, modelId, "hello"))

        assertTrue(error.message.isNotBlank())
        assertTrue(error.message.contains("503") || error.message.contains("unavailable", ignoreCase = true))
    }

    @Test
    fun validateKeyServerErrorReturnsVisibleFailure() = runBlocking {
        val provider = GeminiProvider(mockingClient(500, "Internal Server Error"))

        val error = failure(provider.validateKey(testKey))

        assertEquals(ProviderErrorCode.UNKNOWN, error.code)
        assertTrue(error.message.isNotBlank())
    }

    @Test
    fun generateTextTimeoutReturnsTimeoutNetworkFailure() = runBlocking {
        val provider = GeminiProvider(failingClient(SocketTimeoutException("simulated timeout")))

        val error = failure(provider.generateText(testKey, modelId, "hello"))

        assertEquals(ProviderErrorCode.NETWORK_UNAVAILABLE, error.code)
        assertTrue(error.message.contains("timed out", ignoreCase = true))
    }

    @Test
    fun generateTextOfflineReturnsNetworkUnavailableFailure() = runBlocking {
        val provider = GeminiProvider(failingClient(UnknownHostException("simulated offline")))

        val error = failure(provider.generateText(testKey, modelId, "hello"))

        assertEquals(ProviderErrorCode.NETWORK_UNAVAILABLE, error.code)
        assertTrue(error.message.contains("Network unavailable", ignoreCase = true))
    }

    @Test
    fun validateKeyOfflineReturnsNetworkUnavailableFailure() = runBlocking {
        val provider = GeminiProvider(failingClient(UnknownHostException("simulated offline")))

        val error = failure(provider.validateKey(testKey))

        assertEquals(ProviderErrorCode.NETWORK_UNAVAILABLE, error.code)
        assertTrue(error.message.isNotBlank())
    }

    @Test
    fun generateTextMalformedJsonReturnsVisibleFailure() = runBlocking {
        val provider = GeminiProvider(mockingClient(200, "this is not json"))

        val error = failure(provider.generateText(testKey, modelId, "hello"))

        assertEquals(ProviderErrorCode.UNKNOWN, error.code)
        assertTrue(error.message.isNotBlank())
        assertTrue(error.message.contains("malformed", ignoreCase = true) || error.message.contains("empty", ignoreCase = true))
    }

    @Test
    fun generateTextEmptyResponseReturnsVisibleFailure() = runBlocking {
        val provider = GeminiProvider(mockingClient(200, ""))

        val error = failure(provider.generateText(testKey, modelId, "hello"))

        assertEquals(ProviderErrorCode.UNKNOWN, error.code)
        assertTrue(error.message.isNotBlank())
    }

    @Test
    fun generateTextUnexpectedResponseStructureReturnsVisibleFailure() = runBlocking {
        val provider = GeminiProvider(
            mockingClient(200, """{"unexpected":"shape","candidates":[{"content":{"parts":[]}}]}""")
        )

        val error = failure(provider.generateText(testKey, modelId, "hello"))

        assertEquals(ProviderErrorCode.UNKNOWN, error.code)
        assertTrue(error.message.isNotBlank())
    }

    @Test
    fun generateTextBlockedPromptReturnsVisibleFailure() = runBlocking {
        val provider = GeminiProvider(
            mockingClient(200, """{"promptFeedback":{"blockReason":"SAFETY"}}""")
        )

        val error = failure(provider.generateText(testKey, modelId, "hello"))

        assertEquals(ProviderErrorCode.UNKNOWN, error.code)
        assertTrue(error.message.isNotBlank())
    }

    @Test
    fun invalidHeaderCharactersInKeyAreRejectedBeforeRequestWithoutCrashing() = runBlocking {
        val calls = AtomicInteger(0)
        val client = OkHttpClient.Builder()
            .addInterceptor { chain ->
                calls.incrementAndGet()
                Response.Builder()
                    .request(chain.request())
                    .protocol(Protocol.HTTP_1_1)
                    .code(200)
                    .message("Should not be reached")
                    .body("{}".toResponseBody(responseJsonMediaType))
                    .build()
            }
            .build()
        val provider = GeminiProvider(client)
        val keys = listOf("line\nbreak", "carriage\rreturn", "smart\u2013dash", "zero\u200bwidth")

        for (badKey in keys) {
            val validate = failure(provider.validateKey(badKey))
            assertEquals(ProviderErrorCode.AUTH_FAILED, validate.code)
            val generate = failure(provider.generateText(badKey, modelId, "hello"))
            assertEquals(ProviderErrorCode.AUTH_FAILED, generate.code)
        }
        assertEquals(0, calls.get())
    }

    @Test
    fun speechTranscriptSubmissionReportsMockedProviderFailureWithoutThrowing() = runBlocking {
        val transcript = "Create a local note: call mom tomorrow"
        val body = """{"error":{"code":503,"message":"The model is overloaded","status":"UNAVAILABLE"}}"""
        val provider = GeminiProvider(mockingClient(503, body))

        // Mirrors HomeViewModel's guarded execution boundary for a transcript submitted as a command.
        val outcome = runCancellableCatching {
            when (val result = provider.generateText(testKey, modelId, transcript)) {
                is ProviderResult.Success -> result.value
                is ProviderResult.Failure -> "I couldn't get a response: ${result.error.message}"
            }
        }

        assertTrue(outcome.isSuccess)
        val visibleReply = outcome.getOrThrow()
        assertTrue(visibleReply.isNotBlank())
        assertTrue(visibleReply.contains("couldn't get a response", ignoreCase = true))
    }

    @Test
    fun unexpectedExceptionDuringCommandSubmissionBecomesVisibleError() = runBlocking {
        val outcome = runCancellableCatching<Unit> {
            throw IllegalStateException("simulated engine failure")
        }

        assertTrue(outcome.isFailure)
        val visible = "Something went wrong while handling that command: ${readableFailure(outcome.exceptionOrNull()!!)}"
        assertTrue(visible.contains("Something went wrong"))
        assertNotNull(outcome.exceptionOrNull())
    }

    @Test
    fun runCancellableCatchingPropagatesCancellation() = runBlocking {
        try {
            runCancellableCatching<Unit> { throw CancellationException("user stopped task") }
            fail("CancellationException must not be swallowed")
        } catch (e: CancellationException) {
            assertEquals("user stopped task", e.message)
        }
    }

    @Test
    fun readableFailureNeverEchoesRawExceptionMessage() {
        val message = readableFailure(IllegalArgumentException("header value $testKey leaked"))
        assertFalse(message.contains(testKey))
        assertTrue(message.isNotBlank())
    }

    @Test
    fun validateKeyUnauthorized401ReturnsAuthFailure() = runBlocking {
        val provider = GeminiProvider(
            mockingClient(401, """{"error":{"code":401,"message":"Request had invalid authentication credentials.","status":"UNAUTHENTICATED"}}""")
        )

        val error = failure(provider.validateKey(testKey))

        assertEquals(ProviderErrorCode.AUTH_FAILED, error.code)
        assertTrue(error.message.contains("Authentication failed", ignoreCase = true))
    }

    @Test
    fun generateTextForbidden403ReturnsAuthFailure() = runBlocking {
        val provider = GeminiProvider(
            mockingClient(403, """{"error":{"code":403,"message":"Permission denied","status":"PERMISSION_DENIED"}}""")
        )

        val error = failure(provider.generateText(testKey, modelId, "hello"))

        assertEquals(ProviderErrorCode.AUTH_FAILED, error.code)
        assertTrue(error.message.isNotBlank())
    }

    @Test
    fun generateTextServerError500ReturnsReadableUnavailableMessage() = runBlocking {
        val provider = GeminiProvider(mockingClient(500, "Internal Server Error"))

        val error = failure(provider.generateText(testKey, modelId, "hello"))

        assertEquals(ProviderErrorCode.UNKNOWN, error.code)
        assertTrue(error.message.contains("temporarily unavailable", ignoreCase = true))
    }

    @Test
    fun generateTextRejectsModelIdThatSanitizesToEmptyWithoutCallingNetwork() = runBlocking {
        val calls = AtomicInteger(0)
        val client = OkHttpClient.Builder()
            .addInterceptor { chain ->
                calls.incrementAndGet()
                chain.proceed(chain.request())
            }
            .build()
        val provider = GeminiProvider(client)

        val error = failure(provider.generateText(testKey, "!!!/...", "hello"))

        assertEquals(ProviderErrorCode.INVALID_REQUEST, error.code)
        assertEquals(0, calls.get())
    }
}
