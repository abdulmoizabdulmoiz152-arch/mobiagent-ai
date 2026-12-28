package com.mobiagent.ai.service

import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.app.Service
import android.content.Context
import android.content.Intent
import android.os.Build
import android.os.IBinder
import androidx.core.app.NotificationCompat
import com.mobiagent.ai.MobiAgentApplication
import com.mobiagent.ai.assistant.AssistantState
import com.mobiagent.ai.MainActivity
import com.mobiagent.ai.wake.VoskWakeWordEngine

class AssistantForegroundService : Service() {
    private lateinit var container: com.mobiagent.ai.AppContainer
    private var wakeEngine: VoskWakeWordEngine? = null

    override fun onCreate() {
        super.onCreate()
        container = (application as MobiAgentApplication).container
        createChannel()
    }

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        if (intent?.action == ACTION_STOP) {
            stopAssistant()
            stopSelf()
            return START_NOT_STICKY
        }
        container.stateStore.set(AssistantState.STARTING)
        startForeground(NOTIFICATION_ID, buildNotification())
        container.conversationManager.start()
        startWakeEngine()
        return START_STICKY
    }

    override fun onDestroy() {
        stopAssistant()
        super.onDestroy()
    }

    override fun onBind(intent: Intent?): IBinder? = null

    private fun startWakeEngine() {
        runCatching {
            val engine = VoskWakeWordEngine(this, "hey mobi")
            wakeEngine = engine
            engine.start { phrase ->
                container.stateStore.set(AssistantState.LISTENING_USER)
                container.conversationManager.onWake(phrase)
            }
            container.stateStore.set(AssistantState.LISTENING_WAKE)
        }.onFailure {
            container.stateStore.set(AssistantState.ERROR)
        }
    }

    private fun stopAssistant() {
        runCatching { wakeEngine?.stop() }
        wakeEngine = null
        container.conversationManager.stop()
        container.stateStore.set(AssistantState.OFF)
    }

    private fun createChannel() {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
            val manager = getSystemService(Context.NOTIFICATION_SERVICE) as NotificationManager
            val channel = NotificationChannel(
                CHANNEL_ID,
                "MobiAgent Assistant",
                NotificationManager.IMPORTANCE_LOW
            ).apply { description = "Keeps the MobiAgent voice assistant available." }
            manager.createNotificationChannel(channel)
        }
    }

    private fun buildNotification(): Notification {
        val openIntent = Intent(this, MainActivity::class.java)
        val openPending = PendingIntent.getActivity(this, 0, openIntent, PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE)
        val stopIntent = Intent(this, AssistantForegroundService::class.java).apply { action = ACTION_STOP }
        val stopPending = PendingIntent.getService(this, 1, stopIntent, PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE)
        return NotificationCompat.Builder(this, CHANNEL_ID)
            .setContentTitle("MobiAgent Assistant")
            .setContentText("Listening for Hey Mobi")
            .setSmallIcon(android.R.drawable.ic_btn_speak_now)
            .setContentIntent(openPending)
            .addAction(0, "Stop", stopPending)
            .setOngoing(true)
            .build()
    }

    companion object {
        const val CHANNEL_ID = "mobiagent_assistant"
        const val NOTIFICATION_ID = 42
        const val ACTION_STOP = "com.mobiagent.ai.action.STOP_ASSISTANT"
    }
}