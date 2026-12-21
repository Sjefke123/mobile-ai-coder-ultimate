package com.mobileaicoder.service

import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.app.Service
import android.content.Context
import android.content.Intent
import android.content.pm.ServiceInfo
import android.os.Build
import android.os.IBinder
import com.mobileaicoder.MainActivity
import com.mobileaicoder.R

/** Foreground service: keeps downloads, chats and the on-device model alive while the app is in the background. */
class KeepAliveService : Service() {
    override fun onBind(i: Intent?): IBinder? = null

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        val n = notification(this, intent?.getStringExtra("text") ?: "AI is working")
        if (Build.VERSION.SDK_INT >= 34) startForeground(ID, n, ServiceInfo.FOREGROUND_SERVICE_TYPE_SPECIAL_USE) else startForeground(ID, n)
        return START_NOT_STICKY
    }

    companion object {
        private const val ID = 7
        private const val CHANNEL = "ai_work"
        @Volatile private var started = false

        private fun notification(ctx: Context, text: String): Notification {
            val nm = ctx.getSystemService(NotificationManager::class.java)
            if (nm.getNotificationChannel(CHANNEL) == null) nm.createNotificationChannel(NotificationChannel(CHANNEL, "AI activity", NotificationManager.IMPORTANCE_LOW))
            val open = PendingIntent.getActivity(ctx, 0, Intent(ctx, MainActivity::class.java), PendingIntent.FLAG_IMMUTABLE)
            return Notification.Builder(ctx, CHANNEL).setSmallIcon(R.drawable.ic_launcher_monochrome).setContentTitle("Mobile AI Coder")
                .setContentText(text).setOngoing(true).setContentIntent(open).build()
        }

        private val handler = android.os.Handler(android.os.Looper.getMainLooper())
        @Volatile private var wanted: String? = null

        /** [text] null = nothing is running. The service is only stopped a few seconds later, never right after it was started
         *  (Android crashes the app if a foreground service is stopped before it could call startForeground). */
        @Synchronized fun set(ctx: Context, text: String?) {
            val app = ctx.applicationContext
            wanted = text
            if (text == null) {
                handler.postDelayed({ synchronized(this) { if (wanted == null && started) { runCatching { app.stopService(Intent(app, KeepAliveService::class.java)) }; started = false } } }, 5000)
                return
            }
            if (!started) {
                try { app.startForegroundService(Intent(app, KeepAliveService::class.java).putExtra("text", text)); started = true } catch (e: Exception) { /* not allowed to start right now; work continues while the app is visible */ }
            } else runCatching { app.getSystemService(NotificationManager::class.java).notify(ID, notification(app, text)) }
        }
    }
}
