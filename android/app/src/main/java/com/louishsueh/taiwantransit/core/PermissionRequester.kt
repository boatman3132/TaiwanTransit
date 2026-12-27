package com.louishsueh.taiwantransit.core

import android.Manifest
import android.annotation.SuppressLint
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.net.Uri
import android.os.Build
import android.provider.Settings
import androidx.activity.ComponentActivity
import androidx.activity.result.ActivityResultLauncher
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.core.app.NotificationManagerCompat
import androidx.core.content.ContextCompat
import com.louishsueh.taiwantransit.persistence.AppGroup
import kotlinx.coroutines.CompletableDeferred

/** 向使用者要權限（定位、通知、準時鬧鐘）。畫面還沒開時只回報目前的狀態。 */
class PermissionRequester(private val context: Context) {
    private var launcher: ActivityResultLauncher<Array<String>>? = null
    private var activity: ComponentActivity? = null
    private var waiting: CompletableDeferred<Map<String, Boolean>>? = null

    /** 在 `Activity.onCreate` 呼叫 */
    fun attach(activity: ComponentActivity) {
        this.activity = activity
        launcher = activity.registerForActivityResult(ActivityResultContracts.RequestMultiplePermissions()) { result ->
            waiting?.complete(result)
            waiting = null
        }
    }

    fun detach(activity: ComponentActivity) {
        if (this.activity !== activity) return
        this.activity = null
        launcher = null
        waiting?.complete(emptyMap())
        waiting = null
    }

    fun isGranted(permission: String): Boolean =
        ContextCompat.checkSelfPermission(context, permission) == PackageManager.PERMISSION_GRANTED

    /** 跳出系統的詢問視窗；回傳使用者是不是回答了（視窗可能還沒回答就被關掉） */
    suspend fun request(vararg permissions: String): Boolean {
        if (permissions.all { isGranted(it) }) return true
        val launcher = launcher ?: return false
        // 前一個詢問視窗還開著：等它結束
        waiting?.await()
        val result = CompletableDeferred<Map<String, Boolean>>()
        waiting = result
        launcher.launch(arrayOf(*permissions))
        return result.await().isNotEmpty()
    }

    // MARK: 通知

    val notificationsEnabled: Boolean get() = NotificationManagerCompat.from(context).areNotificationsEnabled()

    /** 通知權限問過、被拒絕了（系統不會再跳出詢問視窗，要到「設定」開啟） */
    val notificationsDenied: Boolean
        get() = !notificationsEnabled &&
            (Build.VERSION.SDK_INT < Build.VERSION_CODES.TIRAMISU || AppGroup.appDefaults.bool(KEY_ASKED_NOTIFICATIONS) == true)

    @SuppressLint("InlinedApi")
    suspend fun requestNotifications(): Boolean {
        if (notificationsEnabled) return true
        if (Build.VERSION.SDK_INT < Build.VERSION_CODES.TIRAMISU) return false
        if (request(Manifest.permission.POST_NOTIFICATIONS)) AppGroup.appDefaults.set(KEY_ASKED_NOTIFICATIONS, true)
        return notificationsEnabled
    }

    fun openNotificationSettings() = open(
        Intent(Settings.ACTION_APP_NOTIFICATION_SETTINGS).putExtra(Settings.EXTRA_APP_PACKAGE, context.packageName),
    )

    // MARK: 準時鬧鐘（Android 12 以上）

    val exactAlarmsAllowed: Boolean get() = AlarmReminderNotifier.canScheduleExactAlarms(context)

    /** 正在說明為什麼要開啟「鬧鐘和提醒」（對話框在 `RootView`） */
    var explainsExactAlarms by mutableStateOf(false)

    /** 第一次設定到站提醒時，請使用者去開啟「鬧鐘和提醒」；只問一次，之後在 App 的設定頁開 */
    fun requestExactAlarmsOnce() {
        if (exactAlarmsAllowed || AppGroup.appDefaults.bool(KEY_ASKED_EXACT_ALARMS) == true) return
        AppGroup.appDefaults.set(KEY_ASKED_EXACT_ALARMS, true)
        explainsExactAlarms = true
    }

    fun openExactAlarmSettings() {
        if (Build.VERSION.SDK_INT < Build.VERSION_CODES.S) return
        open(Intent(Settings.ACTION_REQUEST_SCHEDULE_EXACT_ALARM, packageUri))
    }

    // MARK: 系統設定

    fun openAppSettings() = open(Intent(Settings.ACTION_APPLICATION_DETAILS_SETTINGS, packageUri))

    private val packageUri: Uri get() = Uri.fromParts("package", context.packageName, null)

    private fun open(intent: Intent) {
        runCatching { (activity ?: context).startActivity(intent.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)) }
    }

    private companion object {
        const val KEY_ASKED_NOTIFICATIONS = "notifications.asked"
        const val KEY_ASKED_EXACT_ALARMS = "notifications.askedExact"
    }
}
