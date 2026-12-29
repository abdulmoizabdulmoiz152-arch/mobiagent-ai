package com.mobiagent.ai.agent

import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.os.Build
import androidx.core.app.NotificationCompat
import com.mobiagent.ai.MainActivity
import com.mobiagent.ai.MobiAgentApplication
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

/**
 * Surfaces pending R3 confirmations even when MobiAgent is in the background (for example after
 * a voice command was spoken while another app was open). Shows a high-priority notification
 * with explicit Approve/Deny actions bound to the exact approvalId and best-effort brings the
 * approval dialog to the front. The notification is removed as soon as the pending approval
 * resolves, is canceled, or times out.
 */
class ApprovalNotifier(
    context: Context,
    approvals: ApprovalCoordinator,
    scope: CoroutineScope
) {
    private val appContext = context.applicationContext
    private val manager = appContext.getSystemService(Context.NOTIFICATION_SERVICE) as NotificationManager

    init {
        createChannel()
        scope.launch {
            try {
                approvals.pending.collect { pending ->
                    withContext(Dispatchers.Main.immediate) {
                        if (pending == null) {
                            runCatching { manager.cancel(NOTIFICATION_ID) }
                        } else {
                            show(pending)
                        }
                    }
                }
            } catch (_: Exception) {
                // Notification failures must never crash the assistant.
            }
        }
    }

    private fun createChannel() {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
            val channel = NotificationChannel(
                CHANNEL_ID,
                "MobiAgent approvals",
                NotificationManager.IMPORTANCE_HIGH
            ).apply {
                description = "Confirmation requests for external actions."
                enableVibration(true)
            }
            runCatching { manager.createNotificationChannel(channel) }
        }
    }

    private fun show(pending: PendingApproval) {
        // When MobiAgent is already on screen the Compose ApprovalDialog is visible; no
        // notification or activity launch is needed, and launching would disrupt the app the
        // user is about to automate.
        if (AppForegroundState.isVisible) {
            runCatching { manager.cancel(NOTIFICATION_ID) }
            return
        }
        val requestBase = pending.approvalId.hashCode()
        val contentIntent = Intent(appContext, MainActivity::class.java).apply {
            action = ACTION_SHOW_APPROVAL
            addFlags(
                Intent.FLAG_ACTIVITY_NEW_TASK or
                    Intent.FLAG_ACTIVITY_SINGLE_TOP or
                    Intent.FLAG_ACTIVITY_REORDER_TO_FRONT
            )
        }
        val contentPending = PendingIntent.getActivity(
            appContext,
            requestBase,
            contentIntent,
            PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE
        )
        val approvePending = PendingIntent.getBroadcast(
            appContext,
            requestBase,
            Intent(appContext, ApprovalActionReceiver::class.java).apply {
                action = ACTION_APPROVE
                putExtra(EXTRA_APPROVAL_ID, pending.approvalId)
            },
            PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE
        )
        val denyPending = PendingIntent.getBroadcast(
            appContext,
            requestBase + 1,
            Intent(appContext, ApprovalActionReceiver::class.java).apply {
                action = ACTION_DENY
                putExtra(EXTRA_APPROVAL_ID, pending.approvalId)
            },
            PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE
        )
        val notification = NotificationCompat.Builder(appContext, CHANNEL_ID)
            .setSmallIcon(android.R.drawable.ic_dialog_alert)
            .setContentTitle("MobiAgent confirmation needed")
            .setContentText("${pending.toolName}: ${pending.target}")
            .setStyle(NotificationCompat.BigTextStyle().bigText("${pending.toolName}: ${pending.target}\n${pending.reason}"))
            .setPriority(NotificationCompat.PRIORITY_HIGH)
            .setCategory(NotificationCompat.CATEGORY_REMINDER)
            .setContentIntent(contentPending)
            .setAutoCancel(false)
            .setOngoing(true)
            .addAction(0, "Approve", approvePending)
            .addAction(0, "Deny", denyPending)
            .build()
        runCatching { manager.notify(NOTIFICATION_ID, notification) }
        // Do not force MobiAgent to the foreground here: Approve/Deny notification actions let
        // the user confirm without leaving the target app, so screen actions still run in the
        // intended window. Tapping the notification body opens MobiAgent if desired.
    }

    companion object {
        const val CHANNEL_ID = "mobiagent_approvals"
        const val NOTIFICATION_ID = 43
        const val ACTION_SHOW_APPROVAL = "com.mobiagent.ai.action.SHOW_APPROVAL"
        const val ACTION_APPROVE = "com.mobiagent.ai.action.APPROVE_PENDING"
        const val ACTION_DENY = "com.mobiagent.ai.action.DENY_PENDING"
        const val EXTRA_APPROVAL_ID = "approval_id"
    }
}

/** Tracks whether MobiAgent's activity is currently visible to the user. */
object AppForegroundState {
    @Volatile
    var isVisible: Boolean = false
}

/** Receives Approve/Deny taps from the approval notification and resolves the exact pending id. */
class ApprovalActionReceiver : BroadcastReceiver() {
    override fun onReceive(context: Context, intent: Intent?) {
        if (intent == null) return
        val approvalId = intent.getStringExtra(ApprovalNotifier.EXTRA_APPROVAL_ID) ?: return
        val app = context.applicationContext as? MobiAgentApplication ?: return
        val approved = when (intent.action) {
            ApprovalNotifier.ACTION_APPROVE -> true
            ApprovalNotifier.ACTION_DENY -> false
            else -> return
        }
        app.container.approvals.resolve(approvalId, approved)
    }
}
