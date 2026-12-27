package com.louishsueh.taiwantransit.core

import android.Manifest
import android.app.AlarmManager
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.net.Uri
import android.os.Build
import android.os.SystemClock
import androidx.core.app.NotificationCompat
import androidx.core.app.NotificationManagerCompat
import androidx.core.content.ContextCompat
import com.louishsueh.taiwantransit.MainActivity
import com.louishsueh.taiwantransit.R

/**
 * 用系統鬧鐘在指定時間發出到站提醒：App 在背景、甚至被系統收掉時也會準時通知。
 * Android 12 以上要使用者允許「鬧鐘和提醒」才能準時；沒有允許時由系統決定時間，可能晚幾分鐘。
 */
class AlarmReminderNotifier(private val context: Context, private val permissions: PermissionRequester) : ReminderNotifier {
    private val alarms = context.getSystemService(AlarmManager::class.java)

    override suspend fun requestAuthorization(): Boolean {
        if (!permissions.requestNotifications()) return false
        permissions.requestExactAlarmsOnce()
        return true
    }

    override fun add(notificationID: String, threadID: String, title: String, body: String, fireIn: Double) {
        val intent = pendingIntent(notificationID, title, body, threadID, PendingIntent.FLAG_UPDATE_CURRENT) ?: return
        val at = SystemClock.elapsedRealtime() + (maxOf(1.0, fireIn) * 1000).toLong()
        if (canScheduleExactAlarms(context)) {
            alarms.setExactAndAllowWhileIdle(AlarmManager.ELAPSED_REALTIME_WAKEUP, at, intent)
        } else {
            alarms.setAndAllowWhileIdle(AlarmManager.ELAPSED_REALTIME_WAKEUP, at, intent)
        }
    }

    override fun removePending(notificationIDs: Collection<String>) {
        for (id in notificationIDs) {
            val intent = pendingIntent(id, "", "", "", PendingIntent.FLAG_NO_CREATE) ?: continue
            alarms.cancel(intent)
            intent.cancel()
        }
    }

    private fun pendingIntent(id: String, title: String, body: String, threadID: String, flag: Int): PendingIntent? {
        // 用網址區分每一則通知：同一個識別碼才會互相取代
        val intent = Intent(context, ReminderReceiver::class.java)
            .setData(Uri.fromParts("reminder", id, null))
            .putExtra(ReminderReceiver.EXTRA_ID, id)
            .putExtra(ReminderReceiver.EXTRA_TITLE, title)
            .putExtra(ReminderReceiver.EXTRA_BODY, body)
            .putExtra(ReminderReceiver.EXTRA_THREAD, threadID)
        return PendingIntent.getBroadcast(context, 0, intent, flag or PendingIntent.FLAG_IMMUTABLE)
    }

    companion object {
        fun canScheduleExactAlarms(context: Context): Boolean =
            Build.VERSION.SDK_INT < Build.VERSION_CODES.S ||
                context.getSystemService(AlarmManager::class.java).canScheduleExactAlarms()
    }
}

/** 時間到：顯示通知 */
class ReminderReceiver : BroadcastReceiver() {
    override fun onReceive(context: Context, intent: Intent) {
        val id = intent.getStringExtra(EXTRA_ID) ?: return
        createChannel(context)
        val granted = Build.VERSION.SDK_INT < Build.VERSION_CODES.TIRAMISU ||
            ContextCompat.checkSelfPermission(context, Manifest.permission.POST_NOTIFICATIONS) == PackageManager.PERMISSION_GRANTED
        if (!granted) return
        val open = PendingIntent.getActivity(
            context, 0,
            Intent(context, MainActivity::class.java).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_SINGLE_TOP),
            PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT,
        )
        val notification = NotificationCompat.Builder(context, CHANNEL_ID)
            .setSmallIcon(R.drawable.ic_notification)
            .setColor(ContextCompat.getColor(context, R.color.accent))
            .setContentTitle(intent.getStringExtra(EXTRA_TITLE))
            .setContentText(intent.getStringExtra(EXTRA_BODY))
            .setStyle(NotificationCompat.BigTextStyle().bigText(intent.getStringExtra(EXTRA_BODY)))
            .setPriority(NotificationCompat.PRIORITY_HIGH)
            .setCategory(NotificationCompat.CATEGORY_REMINDER)
            .setAutoCancel(true)
            .setContentIntent(open)
            .build()
        NotificationManagerCompat.from(context).notify(id, 1, notification)
    }

    companion object {
        const val CHANNEL_ID = "arrival"
        const val EXTRA_ID = "id"
        const val EXTRA_TITLE = "title"
        const val EXTRA_BODY = "body"
        const val EXTRA_THREAD = "thread"

        fun createChannel(context: Context) {
            val channel = NotificationChannel(CHANNEL_ID, "到站提醒", NotificationManager.IMPORTANCE_HIGH)
                .apply { description = "公車快到站時通知你" }
            context.getSystemService(NotificationManager::class.java).createNotificationChannel(channel)
        }
    }
}
