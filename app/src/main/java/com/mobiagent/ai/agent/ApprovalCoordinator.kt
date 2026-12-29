package com.mobiagent.ai.agent

import com.mobiagent.ai.policy.PolicyEngine
import com.mobiagent.ai.tools.RiskLevel
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import org.json.JSONObject
import java.util.concurrent.ConcurrentHashMap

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
    val payloadHash: String,
    /** Argument keys the user may edit in the approval preview before approving. */
    val editableKeys: List<String> = emptyList()
)

/**
 * Holds at most one pending confirmation. Confirmation is bound to the exact approvalId and
 * payload hash; no auto-confirm timeout exists. A second/different callback is ignored.
 * For messaging drafts the user can edit recipient/message before approving; edits update the
 * pending payload and hash before execution, and execution uses only the approved payload.
 */
class ApprovalCoordinator {
    private val _pending = MutableStateFlow<PendingApproval?>(null)
    val pending: StateFlow<PendingApproval?> = _pending

    private var deferred: CompletableDeferred<Boolean>? = null
    private val editedArguments = ConcurrentHashMap<String, JSONObject>()

    suspend fun request(approval: PendingApproval): Boolean {
        val d = CompletableDeferred<Boolean>()
        val previous = deferred
        deferred = d
        _pending.value = approval
        previous?.complete(false)
        return try {
            val approved = d.await()
            if (!approved) editedArguments.remove(approval.approvalId)
            approved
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
        if (!approved) editedArguments.remove(approvalId)
        return d.complete(approved)
    }

    /**
     * Update editable draft fields of the pending approval (e.g., WhatsApp recipient/message).
     * Only allowed while pending, only for declared editable keys, and never after resolve.
     */
    fun updateDraft(approvalId: String, updatedArguments: JSONObject): Boolean {
        val current = _pending.value ?: return false
        if (current.approvalId != approvalId || current.editableKeys.isEmpty()) return false
        if (deferred?.isCompleted == true) return false
        val sanitized = JSONObject()
        val original = runCatching { JSONObject(current.payloadSummary) }.getOrNull()
        if (original != null) {
            for (key in original.keys()) sanitized.put(key, original.opt(key))
        }
        // Only string fields that are editable may be changed by the UI.
        for (key in current.editableKeys) {
            if (updatedArguments.has(key)) sanitized.put(key, updatedArguments.optString(key))
        }
        val updatedHash = PolicyEngine.payloadHash(current.toolId, sanitized)
        editedArguments[approvalId] = sanitized
        _pending.value = current.copy(
            payloadSummary = sanitized.toString(2).take(1200),
            payloadHash = updatedHash
        )
        return true
    }

    /** Returns the approved (possibly edited) arguments once, then forgets them. */
    fun takeEditedArguments(approvalId: String): JSONObject? = editedArguments.remove(approvalId)

    fun cancelPending() {
        _pending.value?.approvalId?.let { editedArguments.remove(it) }
        deferred?.complete(false)
    }
}
