// SPDX-License-Identifier: GPL-3.0-only
package com.aniket.voicebubble

import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.content.Context
import android.content.Intent

/** The two notifications the app shows: "listening" (required while the mic is on) and "update ready". */
object Notify {
    const val LISTENING_ID = 1
    private const val UPDATE_ID = 2
    private const val CH_MIC = "listening"
    private const val CH_UPDATE = "updates"

    private fun channels(c: Context) {
        val nm = c.getSystemService(NotificationManager::class.java)
        nm.createNotificationChannel(NotificationChannel(CH_MIC, "While listening", NotificationManager.IMPORTANCE_LOW))
        nm.createNotificationChannel(NotificationChannel(CH_UPDATE, "App updates", NotificationManager.IMPORTANCE_DEFAULT))
    }

    private fun openApp(c: Context) = PendingIntent.getActivity(c, 0,
        Intent(c, MainActivity::class.java).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK), PendingIntent.FLAG_IMMUTABLE)

    fun listening(c: Context): Notification {
        channels(c)
        return Notification.Builder(c, CH_MIC)
            .setSmallIcon(R.drawable.ic_bird)
            .setColor(Brand.MELON)
            .setContentTitle("Listening")
            .setContentText("Tap the bird again to stop")
            .setOngoing(true)
            .build()
    }

    fun updateReady(c: Context) {
        channels(c)
        val n = Notification.Builder(c, CH_UPDATE)
            .setSmallIcon(R.drawable.ic_bird)
            .setColor(Brand.MELON)
            .setContentTitle("Myna update ready")
            .setContentText("Tap to install")
            .setContentIntent(openApp(c))
            .setAutoCancel(true)
            .build()
        try { c.getSystemService(NotificationManager::class.java).notify(UPDATE_ID, n) } catch (_: SecurityException) {}
    }
}
