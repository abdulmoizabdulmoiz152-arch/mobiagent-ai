package com.mobiagent.ai.memory

/** Provider-neutral cloud memory contract. Cloud sync is disabled until a backend is configured. */
interface CloudMemoryAdapter {
    val providerName: String
    val isConfigured: Boolean
    suspend fun upload(items: List<MemoryEntity>): CloudSyncResult
}

data class CloudSyncResult(
    val success: Boolean,
    val uploadedCount: Int,
    val message: String
)

/** Honest placeholder adapter: no network calls and never reports success. */
class DisabledCloudMemoryAdapter : CloudMemoryAdapter {
    override val providerName: String = "None configured"
    override val isConfigured: Boolean = false
    override suspend fun upload(items: List<MemoryEntity>): CloudSyncResult =
        CloudSyncResult(false, 0, "Cloud memory sync is disabled until an owner-approved backend is configured.")
}
