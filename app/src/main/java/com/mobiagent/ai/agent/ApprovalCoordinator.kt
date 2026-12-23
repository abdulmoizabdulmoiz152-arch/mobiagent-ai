package com.mobiagent.ai.agent

import com.mobiagent.ai.tools.RiskLevel
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow

/** Exact action binding shown in the approval sheet (docs/06 section 6). */
data class PendingApproval(
    val approvalId: String,
    val taskId: Long,
    val stepId: String,
    val toolId: String,
    val toolName: String,
    val risk: RiskLevel,
    val target: String,
    val payloadSummary: String,
    val reason: String,
    val payloadHash: String
)

/**
 * Holds at most one pending confirmation. Confirmation is bound to the exact approvalId and
 * payload hash; no auto-confirm timeout exists. A second/different callback is ignored.
 */
class ApprovalCoordinator {
    private val _pending = MutableStateFlow<PendingApproval?>(null)
    val pending: StateFlow<PendingApproval?> = _pending

    private var deferred: CompletableDeferred<Boolean>? = null

    suspend fun request(approval: PendingApproval): Boolean {
        val d = CompletableDeferred<Boolean>()
        val previous = deferred
        deferred = d
        _pending.value = approval
        previous?.complete(false)
        return try {
            d.await()
        } finally {
            if (deferred === d) {
                _pending.value = null
                deferred = null
            }
        }
    }

    /** Resolve only if the approvalId matches the currently pending action. */
    fun resolve(approvalId: String, approved: Boolean): Boolean {
        val current = _pending.value ?: return false
        if (current.approvalId != approvalId) return false
        val d = deferred ?: return false
        return d.complete(approved)
    }

    fun cancelPending() {
        deferred?.complete(false)
    }
}
