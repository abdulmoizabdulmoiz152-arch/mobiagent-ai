package com.mobiagent.ai.messaging

data class MessageDraft(
    val recipient: String,
    val packageName: String,
    val text: String,
    val approved: Boolean = false
)