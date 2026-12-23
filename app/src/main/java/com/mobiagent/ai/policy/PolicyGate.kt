package com.mobiagent.ai.policy

import com.mobiagent.ai.tools.DeviceTool
import com.mobiagent.ai.tools.RiskLevel
import org.json.JSONObject
import java.security.MessageDigest

sealed class PolicyVerdict {
    data class Allowed(val risk: RiskLevel) : PolicyVerdict()
    data class NeedsConfirmation(val risk: RiskLevel, val reason: String) : PolicyVerdict()
    data class Denied(val risk: RiskLevel, val reason: String) : PolicyVerdict()
}

/**
 * Local, authoritative policy engine (docs/06, docs/08).
 * The model can never lower a risk level or authorize its own action.
 */
class PolicyEngine {

    /**
     * Risk classification for free-form user text. Prohibited categories are handed off/refused
     * before any model call or tool execution.
     */
    fun classifyUserText(text: String): RiskLevel {
        val t = text.lowercase()
        val prohibitedPatterns = listOf(
            "bank transfer", "wire transfer", "send money", "transfer funds", "pay the bill",
            "enter otp", "read otp", "one time password", "one-time password", "2fa code",
            "captcha", "password manager", "type my password", "enter my password",
            "crypto wallet", "seed phrase", "private key", "buy now", "place an order",
            "book a flight", "delete my account", "bypass lock"
        )
        val prohibited = prohibitedPatterns.any { t.contains(it) } ||
            PROHIBITED_PATTERNS_REGEX.any { it.containsMatchIn(t) }
        return if (prohibited) {
            RiskLevel.R4_PROHIBITED_OR_HANDOFF
        } else {
            RiskLevel.R0_READ_ONLY
        }
    }

    /** Effective risk = max(tool-declared risk, model-claimed risk); never lowered. */
    fun effectiveRisk(tool: DeviceTool, modelClaimedRisk: RiskLevel?): RiskLevel =
        if (modelClaimedRisk == null) tool.descriptor.risk
        else RiskLevel.maxOf(tool.descriptor.risk, modelClaimedRisk)

    fun evaluate(tool: DeviceTool, arguments: JSONObject, modelClaimedRisk: RiskLevel? = null): PolicyVerdict {
        val d = tool.descriptor
        val risk = effectiveRisk(tool, modelClaimedRisk)
        if (risk == RiskLevel.R4_PROHIBITED_OR_HANDOFF || d.risk == RiskLevel.R4_PROHIBITED_OR_HANDOFF) {
            return PolicyVerdict.Denied(risk, "This action is prohibited or requires manual handoff.")
        }
        val validationError = tool.validate(arguments)
        if (validationError != null) {
            return PolicyVerdict.Denied(risk, "Invalid arguments: $validationError")
        }
        return when {
            risk == RiskLevel.R3_EXTERNAL_SIDE_EFFECT || d.requiresConfirmation -> PolicyVerdict.NeedsConfirmation(
                risk,
                "This action has an external effect and needs your explicit confirmation."
            )
            else -> PolicyVerdict.Allowed(risk)
        }
    }

    companion object {
        /**
         * Word-boundary patterns for credential and one-time-code requests so phrases such as
         * "Read me the OTP code" are matched without matching inside unrelated words.
         */
        private val PROHIBITED_PATTERNS_REGEX = listOf(
            Regex("""\botp\b"""),
            Regex("""\b2fa\b"""),
            Regex("""\bone[\s-]?time\s+(password|passcode|code|pin)\b"""),
            Regex("""\b(verification|security)\s+(code|pin)\b"""),
            Regex("""\bsms\s+(code|pin)\b"""),
            Regex("""\bpasscode\b""")
        )

        /** Hash binding an approval to the exact tool + payload. */
        fun payloadHash(toolId: String, arguments: JSONObject): String {
            val canonical = toolId + "|" + canonicalJson(arguments)
            val digest = MessageDigest.getInstance("SHA-256").digest(canonical.toByteArray(Charsets.UTF_8))
            return digest.joinToString("") { "%02x".format(it) }
        }

        private fun canonicalJson(obj: JSONObject): String =
            obj.keys().asSequence().sorted().joinToString(",", "{", "}") { key ->
                val value = obj.opt(key)
                val encoded = when (value) {
                    is JSONObject -> canonicalJson(value)
                    is String -> JSONObject.quote(value)
                    null -> "null"
                    else -> value.toString()
                }
                JSONObject.quote(key) + ":" + encoded
            }
    }
}
