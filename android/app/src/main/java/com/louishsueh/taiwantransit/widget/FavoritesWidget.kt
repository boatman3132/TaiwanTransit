package com.louishsueh.taiwantransit.widget

import android.app.job.JobParameters
import android.app.job.JobService
import android.appwidget.AppWidgetManager
import android.appwidget.AppWidgetProvider
import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.os.Bundle
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.launch

/**
 * 桌面小工具「即時查」：不用打開 App，直接看收藏站牌的公車多久會來。
 * 三種大小在小工具選單裡分開列；放到桌面後可以再拉大縮小，版面依實際大小決定（見 `WidgetFamily`）。
 */
sealed class FavoritesWidget : AppWidgetProvider() {
    override fun onUpdate(context: Context, manager: AppWidgetManager, ids: IntArray) {
        // 剛放上桌面、重新開機、更新 App 後：先畫出收藏，再去查到站時間
        for (id in ids) WidgetUpdater.show(context, id)
        WidgetUpdater.start(context)
    }

    override fun onAppWidgetOptionsChanged(context: Context, manager: AppWidgetManager, id: Int, options: Bundle) = WidgetUpdater.show(context, id)

    override fun onDeleted(context: Context, ids: IntArray) = ids.forEach(WidgetUpdater::remove)

    override fun onDisabled(context: Context) = WidgetUpdater.stopIfUnused(context)

    class Small : FavoritesWidget()
    class Medium : FavoritesWidget()
    class Large : FavoritesWidget()

    companion object {
        val all = listOf(Small::class.java, Medium::class.java, Large::class.java)
    }
}

/** 每 5 分鐘的鬧鐘（手機沒在用時不會響，見 `WidgetUpdater.start`） */
class WidgetAlarmReceiver : BroadcastReceiver() {
    override fun onReceive(context: Context, intent: Intent) = WidgetUpdater.refresh(context)
}

/** 在背景查到站時間、更新所有小工具 */
class WidgetRefreshService : JobService() {
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Default)
    private var work: Job? = null

    override fun onStartJob(params: JobParameters): Boolean {
        work = scope.launch {
            WidgetUpdater.update(applicationContext)
            jobFinished(params, false)
        }
        return true
    }

    override fun onStopJob(params: JobParameters): Boolean {
        work?.cancel()
        return true
    }

    override fun onDestroy() {
        scope.cancel()
        super.onDestroy()
    }
}
