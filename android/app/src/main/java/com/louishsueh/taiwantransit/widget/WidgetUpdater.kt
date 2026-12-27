package com.louishsueh.taiwantransit.widget

import android.app.AlarmManager
import android.app.PendingIntent
import android.app.job.JobInfo
import android.app.job.JobScheduler
import android.appwidget.AppWidgetManager
import android.content.ComponentName
import android.content.Context
import android.content.Intent
import android.os.Build
import android.os.SystemClock
import kotlinx.coroutines.async
import kotlinx.coroutines.coroutineScope
import java.util.UUID
import java.util.concurrent.ConcurrentHashMap

/** 更新桌面上的「即時查」小工具 */
object WidgetUpdater {
    /** 多久更新一次（同 iOS 版向系統要求的間隔） */
    private const val INTERVAL = 5 * 60_000L

    /** WorkManager 的工作編號從 0 開始往上用，不會用到這裡 */
    private const val JOB_ID = 2_000_000_001

    /** 上次查到的內容：改變大小時直接重畫，不必再查一次 */
    private val entries = ConcurrentHashMap<Int, FavoritesEntry>()

    private fun ids(context: Context): List<Int> {
        val manager = AppWidgetManager.getInstance(context) ?: return emptyList()
        return FavoritesWidget.all.flatMap { manager.getAppWidgetIds(ComponentName(context, it)).toList() }
    }

    /** 用手上有的內容畫一個小工具 */
    fun show(context: Context, id: Int) {
        val manager = AppWidgetManager.getInstance(context) ?: return
        val entry = entries[id] ?: FavoritesProvider.localEntry(WidgetSettings.groupID(id))
        manager.updateAppWidget(id, WidgetViews(context, WidgetSize.of(context, manager.getAppWidgetOptions(id))).make(entry))
    }

    /** 開始定時更新，並馬上更新一次。手機螢幕關著時鬧鐘不會響，下次打開螢幕才補，不耗電 */
    fun start(context: Context) {
        if (ids(context).isEmpty()) return
        val alarms = context.getSystemService(AlarmManager::class.java) ?: return
        alarms.setInexactRepeating(AlarmManager.ELAPSED_REALTIME, SystemClock.elapsedRealtime() + INTERVAL, INTERVAL, alarmIntent(context))
        refresh(context)
    }

    fun stopIfUnused(context: Context) {
        if (ids(context).isNotEmpty()) return
        context.getSystemService(AlarmManager::class.java)?.cancel(alarmIntent(context))
        context.getSystemService(JobScheduler::class.java)?.cancel(JOB_ID)
    }

    private fun alarmIntent(context: Context): PendingIntent =
        PendingIntent.getBroadcast(context, 0, Intent(context, WidgetAlarmReceiver::class.java), PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE)

    /** 請系統盡快在背景更新（收藏、主題改變時也呼叫，等於 iOS 的 `reloadAllTimelines`）；桌面上沒有小工具時不做事 */
    fun refresh(context: Context) {
        if (ids(context).isEmpty()) return
        val job = JobInfo.Builder(JOB_ID, ComponentName(context, WidgetRefreshService::class.java))
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) job.setExpedited(true) else job.setOverrideDeadline(0)
        context.getSystemService(JobScheduler::class.java)?.schedule(job.build())
    }

    /** 查到站時間並重畫所有小工具；選同一個群組的只查一次 */
    suspend fun update(context: Context) = coroutineScope {
        val groups: Map<UUID?, List<Int>> = ids(context).groupBy { WidgetSettings.groupID(it) }
        for ((group, ids) in groups) async {
            val entry = FavoritesProvider.makeEntry(group)
            for (id in ids) {
                entries[id] = entry
                show(context, id)
            }
        }
    }

    /** 換了群組：丟掉舊內容，先顯示新群組的收藏再更新 */
    fun changeGroup(context: Context, id: Int, group: UUID) {
        WidgetSettings.setGroup(id, group)
        entries.remove(id)
        show(context, id)
        start(context)
    }

    fun remove(id: Int) {
        entries.remove(id)
        WidgetSettings.remove(id)
    }
}
