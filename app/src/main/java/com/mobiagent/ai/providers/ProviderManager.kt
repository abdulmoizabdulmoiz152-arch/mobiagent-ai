package com.mobiagent.ai.providers

import kotlinx.coroutines.CancellationException

data class ProviderStatus(
    val providerId: String,
    val displayName: String,
    val configured: Boolean,
    val defaultModelId: String,
    val capabilities: ProviderCapabilities,
    val privacyPolicyUrl: String
) {
    fun summary(): String = buildString {
        append(displayName)
        append(if (configured) " — configured" else " — not configured")
        append(" · model ").append(defaultModelId)
        append(" · text=").append(capabilities.text)
        append(", vision=").append(capabilities.vision)
        append(", liveAudio=").append(capabilities.audioInput)
        append(", tts=").append(capabilities.tts)
        append(", search=").append(capabilities.searchGrounding)
    }
}

data class ProviderAttempt(
    val providerId: String,
    val success: Boolean,
    val errorCode: ProviderErrorCode? = null,
    val message: String = ""
)

data class ProviderRunResult(
    val result: ProviderResult<String>,
    val providerId: String?,
    val attempts: List<ProviderAttempt>
)

/**
 * Provider registry with an explicit capability matrix, status reporting and
 * fallback across only the providers that are actually implemented and configured.
 * No paid provider is silently used: callers pass the user-approved order.
 */
class ProviderManager(
    private val providers: List<AiProvider>,
    private val configuredProviderIds: (Set<String>) -> Set<String> = { emptySet() }
) {
    fun providers(): List<AiProvider> = providers.toList()

    fun byId(providerId: String): AiProvider? = providers.firstOrNull { it.providerId == providerId }

    fun statuses(configuredIds: Set<String> = configuredProviderIds(providers.map { it.providerId }.toSet())): List<ProviderStatus> =
        providers.map { provider ->
            ProviderStatus(
                providerId = provider.providerId,
                displayName = provider.displayName,
                configured = provider.providerId in configuredIds,
                defaultModelId = provider.defaultModelId,
                capabilities = provider.capabilities,
                privacyPolicyUrl = provider.privacyPolicyUrl
            )
        }

    fun statusSummary(configuredIds: Set<String> = configuredProviderIds(providers.map { it.providerId }.toSet())): String =
        statuses(configuredIds).joinToString("\n") { it.summary() }

    /**
     * Try providers in the supplied fallback order. Only transient/quota/model errors move to the
     * next provider; auth and invalid-request failures are returned immediately so a bad key is
     * not masked by silent fallback.
     */
    suspend fun generateText(
        providerOrder: List<String>,
        apiKeyFor: suspend (String) -> String?,
        modelIdFor: suspend (String) -> String,
        prompt: String,
        systemInstruction: String? = null
    ): ProviderRunResult {
        val attempts = mutableListOf<ProviderAttempt>()
        val seen = mutableSetOf<String>()
        for (providerId in providerOrder) {
            if (!seen.add(providerId)) continue
            val provider = byId(providerId)
            if (provider == null) {
                attempts += ProviderAttempt(providerId, false, ProviderErrorCode.UNKNOWN, "Provider adapter is not implemented.")
                continue
            }
            if (!provider.capabilities.text) {
                attempts += ProviderAttempt(providerId, false, ProviderErrorCode.INVALID_REQUEST, "Provider does not support text generation.")
                continue
            }
            val key = try {
                apiKeyFor(providerId)?.trim().orEmpty()
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                attempts += ProviderAttempt(providerId, false, ProviderErrorCode.AUTH_FAILED, "Could not read stored key.")
                continue
            }
            if (key.isEmpty()) {
                attempts += ProviderAttempt(providerId, false, ProviderErrorCode.AUTH_FAILED, "No API key configured.")
                continue
            }
            val model = modelIdFor(providerId).trim().ifBlank { provider.defaultModelId }
            val result = try {
                provider.generateText(key, model, prompt, systemInstruction)
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                ProviderResult.Failure(
                    ProviderError(ProviderErrorCode.UNKNOWN, "Provider call failed (${e.javaClass.simpleName}).")
                )
            }
            when (result) {
                is ProviderResult.Success -> {
                    attempts += ProviderAttempt(providerId, true, message = "OK")
                    return ProviderRunResult(result, providerId, attempts)
                }
                is ProviderResult.Failure -> {
                    val code = result.error.code
                    attempts += ProviderAttempt(providerId, false, code, result.error.message.take(200))
                    val retryable = code == ProviderErrorCode.NETWORK_UNAVAILABLE ||
                        code == ProviderErrorCode.QUOTA_EXCEEDED ||
                        code == ProviderErrorCode.MODEL_NOT_FOUND ||
                        code == ProviderErrorCode.UNKNOWN
                    if (!retryable) {
                        return ProviderRunResult(result, providerId, attempts)
                    }
                }
            }
        }
        val failure = if (attempts.isEmpty()) {
            ProviderError(ProviderErrorCode.INVALID_REQUEST, "No provider was requested.")
        } else {
            ProviderError(ProviderErrorCode.UNKNOWN, "All configured providers failed: ${attempts.joinToString("; ") { "${it.providerId}: ${it.message}" }.take(300)}")
        }
        return ProviderRunResult(ProviderResult.Failure(failure), attempts.lastOrNull()?.providerId, attempts)
    }

    fun status(): String = "Provider manager ready.\n" + statusSummary()
}
