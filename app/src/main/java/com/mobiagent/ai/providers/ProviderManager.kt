package com.mobiagent.ai.providers

class ProviderManager {
    // Secure key storage is handled by SecretStore; this manager exposes status only.
    fun status(): String = "Provider manager ready. Configure keys in Settings."
}