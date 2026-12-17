package com.optimizer.gameboost

import android.app.Application
import android.app.NotificationChannel
import android.app.NotificationManager
import android.os.Build

class GameBoostApp : Application() {
    override fun onCreate() {
        super.onCreate()
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
            val nm = getSystemService(NotificationManager::class.java)
            nm?.createNotificationChannel(
                NotificationChannel(
                    MONITOR_CHANNEL_ID,
                    "Game Monitor",
                    NotificationManager.IMPORTANCE_LOW
                )
            )
        }
    }

    companion object {
        const val MONITOR_CHANNEL_ID = "game_monitor"
    }
}
