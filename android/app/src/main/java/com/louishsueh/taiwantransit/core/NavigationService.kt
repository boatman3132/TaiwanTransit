package com.louishsueh.taiwantransit.core

import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.app.Service
import android.content.Context
import android.content.Intent
import android.content.pm.ServiceInfo
import android.os.Build
import android.os.IBinder
import androidx.core.app.NotificationCompat
import androidx.core.app.ServiceCompat
import com.louishsueh.taiwantransit.MainActivity
import com.louishsueh.taiwantransit.R

/** YouBike 導航中的前景服務：鎖定螢幕、切到其他 App 時仍能繼續定位與語音提示 */
class NavigationService : Service() {
    override fun onBind(intent: Intent?): IBinder? = null

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        val manager = getSystemService(Context.NOTIFICATION_SERVICE) as NotificationManager
        manager.createNotificationChannel(
            NotificationChannel(channelID, "YouBike 導航", NotificationManager.IMPORTANCE_LOW).apply { setShowBadge(false) },
        )
        val open = PendingIntent.getActivity(
            this, 0,
            Intent(this, MainActivity::class.java).addFlags(Intent.FLAG_ACTIVITY_SINGLE_TOP),
            PendingIntent.FLAG_IMMUTABLE,
        )
        val notification = NotificationCompat.Builder(this, channelID)
            .setSmallIcon(R.drawable.ic_notification)
            .setContentTitle("YouBike 導航中")
            .setContentText("點一下回到導航畫面")
            .setContentIntent(open)
            .setOngoing(true)
            .setCategory(NotificationCompat.CATEGORY_NAVIGATION)
            .setForegroundServiceBehavior(NotificationCompat.FOREGROUND_SERVICE_IMMEDIATE)
            .build()
        val type = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) ServiceInfo.FOREGROUND_SERVICE_TYPE_LOCATION else 0
        // 沒有定位權限時系統會拒絕：停掉就好，導航仍可在畫面上看路線
        runCatching { ServiceCompat.startForeground(this, notificationID, notification, type) }.onFailure { stopSelf() }
        return START_NOT_STICKY
    }

    private companion object {
        const val channelID = "navigation"
        const val notificationID = 7_001
    }
}
