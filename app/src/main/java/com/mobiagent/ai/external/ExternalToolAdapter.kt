package com.mobiagent.ai.external

/**
 * Provider-neutral interface for external AI platform integrations.
 * Preferred integration order: official API/connector → documented export/share →
 * user-authorized browser/app UI automation through allowlisted target.
 * Respect provider terms, login, rate limits, and security controls.
 */
interface ExternalToolAdapter {
    val platformName: String
    val integrationType: IntegrationType
    val isAvailable: Boolean

    fun status(): String
}

enum class IntegrationType {
    OFFICIAL_API,      // Official REST/SDK API
    EXPORT_SHARE,      // Documented export/share mechanism
    UI_AUTOMATION,     // Authorized browser/app UI automation
    NOT_CONFIGURED     // Not yet configured
}

data class ExternalToolInfo(
    val name: String,
    val type: IntegrationType,
    val available: Boolean,
    val description: String
)

/**
 * Registry of external AI platforms. No credentials are stored in MobiAgent.
 * User logs into provider directly. Pause for login/MFA/captcha/manual confirmation.
 */
class ExternalToolRegistry {
    private val adapters = mutableListOf<ExternalToolAdapter>()

    fun register(adapter: ExternalToolAdapter) {
        adapters.add(adapter)
    }

    fun list(): List<ExternalToolInfo> = adapters.map { adapter ->
        ExternalToolInfo(
            name = adapter.platformName,
            type = adapter.integrationType,
            available = adapter.isAvailable,
            description = adapter.status()
        )
    }

    fun byName(name: String): ExternalToolAdapter? = adapters.find { it.platformName == name }
}

class FreebuffAdapter : ExternalToolAdapter {
    override val platformName = "Freebuff AI"
    override val integrationType = IntegrationType.NOT_CONFIGURED
    override val isAvailable = false
    override fun status() = "Not configured — requires user login and verified API/connector."
}

class GoogleAIStudioAdapter : ExternalToolAdapter {
    override val platformName = "Google AI Studio"
    override val integrationType = IntegrationType.NOT_CONFIGURED
    override val isAvailable = false
    override fun status() = "Not configured — requires user login and verified API/connector."
}

class AntigravityAdapter : ExternalToolAdapter {
    override val platformName = "Antigravity"
    override val integrationType = IntegrationType.NOT_CONFIGURED
    override val isAvailable = false
    override fun status() = "Not configured — requires user login and verified API/connector."
}