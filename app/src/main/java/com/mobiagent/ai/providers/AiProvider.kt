package com.mobiagent.ai.providers

/** Provider-neutral contracts (docs/02, docs/05). */
data class ProviderCapabilities(
    val text: Boolean,
    val streaming: Boolean,
    val toolCalls: Boolean,
    val structuredOutput: Boolean,
    val vision: Boolean,
    val audioInput: Boolean,
    val tts: Boolean,
    val stt: Boolean,
    val searchGrounding: Boolean
)

enum class ProviderErrorCode {
    AUTH_FAILED,
    QUOTA_EXCEEDED,
    MODEL_NOT_FOUND,
    NETWORK_UNAVAILABLE,
    INVALID_REQUEST,
    UNKNOWN
}

data class ProviderError(
    val code: ProviderErrorCode,
    val message: String
)

sealed class ProviderResult<out T> {
    data class Success<T>(val value: T) : ProviderResult<T>()
    data class Failure(val error: ProviderError) : ProviderResult<Nothing>()
}

interface AiProvider {
    val providerId: String
    val displayName: String
    val defaultModelId: String
    val privacyPolicyUrl: String
    val capabilities: ProviderCapabilities

    /** Validate the key against the provider with a cheap authenticated call. */
    suspend fun validateKey(apiKey: String): ProviderResult<Unit>

    /** Single-turn text generation; returns plain text on success. */
    suspend fun generateText(
        apiKey: String,
        modelId: String,
        prompt: String,
        systemInstruction: String? = null
    ): ProviderResult<String>

    /**
     * Send a transient JPEG frame to a vision-capable provider and return a textual description.
     * Implementations that do not support images must honestly fail instead of pretending.
     */
    suspend fun generateWithImage(
        apiKey: String,
        modelId: String,
        prompt: String,
        imageJpeg: ByteArray,
        systemInstruction: String? = null
    ): ProviderResult<String> = ProviderResult.Failure(
        ProviderError(
            ProviderErrorCode.INVALID_REQUEST,
            "${displayName} does not support image input in this build."
        )
    )
}
