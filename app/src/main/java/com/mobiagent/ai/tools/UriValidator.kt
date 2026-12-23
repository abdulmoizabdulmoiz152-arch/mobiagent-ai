package com.mobiagent.ai.tools

import java.net.URI

/** Allowlist validation for URIs opened via Android intents (docs/06, docs/08). */
object UriValidator {
    private val allowedSchemes = setOf("http", "https", "mailto", "geo", "tel")
    private val blockedSchemes = setOf(
        "javascript", "file", "content", "intent", "android-app", "data", "vbscript", "about", "chrome"
    )

    fun validate(raw: String): String? {
        val trimmed = raw.trim()
        if (trimmed.isEmpty()) return "URL is empty"
        if (trimmed.length > 2048) return "URL is too long"
        if (trimmed.any { it.isWhitespace() || it.isISOControl() }) {
            return "URI contains whitespace or control characters"
        }
        val uri = try {
            URI(trimmed)
        } catch (e: Exception) {
            return "Malformed URI"
        }
        val scheme = (uri.scheme ?: "").lowercase()
        if (scheme.isEmpty()) return "Missing URI scheme (use https://)"
        if (scheme in blockedSchemes) return "Blocked URI scheme: $scheme"
        if (scheme !in allowedSchemes) return "Unsupported URI scheme: $scheme"
        if (scheme == "http" || scheme == "https") {
            val host = uri.host ?: return "Missing host"
            if (host.isBlank() || host.any { it.isWhitespace() }) return "Invalid host"
            if (!host.contains('.') && host != "localhost") return "Host must be a valid domain"
        }
        return null
    }
}
