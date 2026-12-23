package com.mobiagent.ai

import com.mobiagent.ai.providers.GeminiProvider
import com.mobiagent.ai.providers.ProviderErrorCode
import com.mobiagent.ai.security.SecretString
import com.mobiagent.ai.tools.UriValidator
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class SecurityAndProviderTest {
    @Test
    fun uriValidatorAllowsSafeSchemes() {
        assertNull(UriValidator.validate("https://example.com/path?q=1"))
        assertNull(UriValidator.validate("http://example.org"))
        assertNull(UriValidator.validate("mailto:user@example.com"))
        assertNull(UriValidator.validate("geo:0,0?q=coffee"))
    }

    @Test
    fun uriValidatorBlocksUnsafeSchemes() {
        assertNotNull(UriValidator.validate("javascript:alert(1)"))
        assertNotNull(UriValidator.validate("file:///etc/passwd"))
        assertNotNull(UriValidator.validate("content://com.example/secret"))
        assertNotNull(UriValidator.validate("intent://scan/#Intent;scheme=zxing;end"))
        assertNotNull(UriValidator.validate("not a url"))
        assertNotNull(UriValidator.validate(""))
    }

    @Test
    fun secretStringMasksValue() {
        val secret = SecretString("AIzaSyTESTKEY1234")
        assertFalse(secret.toString().contains("TESTKEY"))
        assertEquals("AIzaSyTESTKEY1234", secret.reveal())
    }

    @Test
    fun geminiResponseParsing() {
        val ok = """{"candidates":[{"content":{"parts":[{"text":"Hello "},{"text":"world"}]}}]}"""
        assertEquals("Hello world", GeminiProvider.parseGenerateContentResponse(ok))
        assertNull(GeminiProvider.parseGenerateContentResponse("""{"promptFeedback":{"blockReason":"SAFETY"}}"""))
        assertNull(GeminiProvider.parseGenerateContentResponse("""{"candidates":[]}"""))
        assertNull(GeminiProvider.parseGenerateContentResponse("not json"))
    }

    @Test
    fun geminiErrorMapping() {
        val provider = GeminiProvider()
        assertEquals(ProviderErrorCode.AUTH_FAILED, provider.mapError(401, "").code)
        assertEquals(ProviderErrorCode.AUTH_FAILED, provider.mapError(403, "").code)
        assertEquals(ProviderErrorCode.QUOTA_EXCEEDED, provider.mapError(429, """{"error":{"message":"quota"}}""").code)
        assertEquals(ProviderErrorCode.MODEL_NOT_FOUND, provider.mapError(404, "").code)
        assertEquals(ProviderErrorCode.INVALID_REQUEST, provider.mapError(400, """{"error":{"status":"INVALID_ARGUMENT","message":"bad field"}}""").code)
        assertEquals(ProviderErrorCode.AUTH_FAILED, provider.mapError(400, """{"error":{"status":"INVALID_ARGUMENT","message":"API key not valid"}}""").code)
        assertEquals(ProviderErrorCode.UNKNOWN, provider.mapError(500, "").code)
    }

    @Test
    fun modelPathIsSanitized() {
        assertEquals("gemini-3.5-flash-lite", GeminiProvider.encodeModelPath("models/gemini-3.5-flash-lite"))
        assertEquals("gemini3.5flash", GeminiProvider.encodeModelPath("../gemini/3.5:flash"))
    }
}
