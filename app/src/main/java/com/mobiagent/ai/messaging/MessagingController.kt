package com.mobiagent.ai.messaging

import android.content.Context
import android.content.Intent

class MessagingController(private val context: Context) {
    fun openDraft(draft: MessageDraft): Intent? {
        // Use share intent for WhatsApp/others; final Send requires user approval in target app.
        val intent = Intent(Intent.ACTION_SEND).apply {
            type = "text/plain"
            putExtra(Intent.EXTRA_TEXT, draft.text)
            putExtra("jid", draft.recipient)
            setPackage(draft.packageName)
            addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
        }
        return if (intent.resolveActivity(context.packageManager) != null) intent else null
    }

    fun requiresApproval(draft: MessageDraft): Boolean = !draft.approved
}