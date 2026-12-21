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

        /** [text] null = nothing is running, stop the service. */
        @Synchronized fun set(ctx: Context, text: String?) {
            val app = ctx.applicationContext
            if (text == null) { if (started) { app.stopService(Intent(app, KeepAliveService::class.java)); started = false }; return }
            if (!started) {
                try { app.startForegroundService(Intent(app, KeepAliveService::class.java).putExtra("text", text)); started = true } catch (e: Exception) { /* app not allowed to start it right now; work continues while visible */ }
            } else app.getSystemService(NotificationManager::class.java).notify(ID, notification(app, text))
        }
    }
}
