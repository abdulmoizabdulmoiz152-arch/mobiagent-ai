package com.mobiagent.ai.service

import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.Service
import android.content.Context
import android.app.PendingIntent
import android.content.Intent
import android.content.pm.ServiceInfo
import android.os.Build
import android.os.IBinder
import androidx.core.app.NotificationCompat
import androidx.core.app.ServiceCompat
import com.mobiagent.ai.MobiAgentApplication
import com.mobiagent.ai.util.FatalErrors

class ScreenCaptureForegroundService : Service() {
    override fun onCreate() {
        super.onCreate()
        try {
            createChannel()
            val type = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
                ServiceInfo.FOREGROUND_SERVICE_TYPE_MEDIA_PROJECTION
            } else {
                0
            }
            ServiceCompat.startForeground(this, NOTIFICATION_ID, buildNotification("Screen capture active"), type)
            // Start actual MediaProjection capture only after this foreground service is running.
            val app = application as? MobiAgentApplication
            app?.container?.screenShareManager?.onServiceReady()
        } catch (e: Throwable) {
            FatalErrors.rethrowIfFatal(e)
            android.util.Log.e("ScreenCaptureFGS", "onCreate failed: ${e.javaClass.simpleName}: ${e.message}", e)
            FatalErrors.runCatchingNonFatal { stopSelf() }
        }
    }

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        if (intent?.action == ACTION_STOP) {
            val app = application as? MobiAgentApplication
            app?.container?.screenShareManager?.stop()
            stopSelf()
            return START_NOT_STICKY
        }
        return START_NOT_STICKY
    }

    override fun onDestroy() {
        val app = application as? MobiAgentApplication
        app?.container?.screenShareManager?.onServiceDestroyed()
        super.onDestroy()
    }

    override fun onBind(intent: Intent?): IBinder? = null

    private fun createChannel() {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
            val manager = getSystemService(Context.NOTIFICATION_SERVICE) as NotificationManager
            val channel = NotificationChannel(CHANNEL_ID, "MobiAgent Screen Share", NotificationManager.IMPORTANCE_LOW)
            manager.createNotificationChannel(channel)
        }
    }

    private fun buildNotification(text: String): Notification {
        val stopIntent = Intent(this, ScreenCaptureForegroundService::class.java).apply { action = ACTION_STOP }
        val stopPending = PendingIntent.getService(
            this,
            2,
            stopIntent,
            PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE
        )
        val builder = NotificationCompat.Builder(this, CHANNEL_ID)
            .setContentTitle("MobiAgent Screen Share")
            .setContentText(text)
            .setSmallIcon(android.R.drawable.ic_menu_view)
            .addAction(0, "Stop", stopPending)
            .setOngoing(true)
        return builder.build()
    }

    companion object {
        const val CHANNEL_ID = "mobiagent_screen"
        const val NOTIFICATION_ID = 43
        const val ACTION_STOP = "com.mobiagent.ai.action.STOP_SCREEN_SHARE"

        /** Updates the ongoing screen-share notification text without changing its channel. */
        fun updateNotificationText(context: Context, text: String) {
            FatalErrors.runCatchingNonFatal {
                val manager = context.getSystemService(Context.NOTIFICATION_SERVICE) as NotificationManager
                val stopPending = PendingIntent.getService(
                    context,
                    2,
                    Intent(context, ScreenCaptureForegroundService::class.java).apply { action = ACTION_STOP },
                    PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE
                )
                val notification = NotificationCompat.Builder(context, CHANNEL_ID)
                    .setContentTitle("MobiAgent Screen Share")
                    .setContentText(text)
                    .setSmallIcon(android.R.drawable.ic_menu_view)
                    .addAction(0, "Stop", stopPending)
                    .setOngoing(true)
                    .build()
                manager.notify(NOTIFICATION_ID, notification)
            }
        }
    }
}
