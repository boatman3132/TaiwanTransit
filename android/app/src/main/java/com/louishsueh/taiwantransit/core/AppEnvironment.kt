package com.louishsueh.taiwantransit.core

import android.annotation.SuppressLint
import android.app.Application
import android.os.Bundle
import androidx.compose.runtime.Composable
import androidx.compose.runtime.ReadOnlyComposable
import androidx.compose.runtime.staticCompositionLocalOf
import androidx.lifecycle.DefaultLifecycleObserver
import androidx.lifecycle.LifecycleOwner
import androidx.lifecycle.ProcessLifecycleOwner
import com.louishsueh.taiwantransit.BuildConfig
import com.louishsueh.taiwantransit.feature.bike.navigation.BikeNavigator
import com.louishsueh.taiwantransit.feature.bike.navigation.BikeTripPlanner
import com.louishsueh.taiwantransit.feature.bike.navigation.SpeechVoiceGuide
import com.louishsueh.taiwantransit.persistence.AppGroup
import com.louishsueh.taiwantransit.widget.WidgetUpdater
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.MainScope

/** 整個 App 共用的狀態（每個程序一份，畫面重建、切到背景都還在） */
class AppEnvironment private constructor(application: Application) {
    val scope: CoroutineScope = MainScope()
    val permissions = PermissionRequester(application)
    val router = AppRouter(scope)
    val settings = AppSettings(onThemeChange = { WidgetUpdater.refresh(application) })
    val favorites = FavoritesStore(onChange = { WidgetUpdater.refresh(application) })
    val location = LocationManager(application, permissions, scope)
    val reminders = ReminderManager(AlarmReminderNotifier(application, permissions))
    val bikeNavigator = BikeNavigator(scope, BikeTripPlanner(), SpeechVoiceGuide(application))

    init {
        WidgetUpdater.start(application)
        ProcessLifecycleOwner.get().lifecycle.addObserver(object : DefaultLifecycleObserver {
            override fun onStart(owner: LifecycleOwner) = location.enterForeground()

            override fun onStop(owner: LifecycleOwner) {
                location.enterBackground()
                // 約每半小時由系統叫醒，更新附近 YouBike 站點的數量
                BikeBackgroundRefresh.schedule(application)
            }
        })
    }

    companion object {
        @SuppressLint("StaticFieldLeak") // 只用到 Application
        private var instance: AppEnvironment? = null

        /** 第一次打開畫面時建立；`extras` 是自動化測試的啟動參數 */
        fun get(application: Application, extras: Bundle?): AppEnvironment = instance ?: run {
            prepareUITesting(extras)
            AppEnvironment(application).also { instance = it }
        }

        /**
         * 自動化測試用：`uiTesting=true` 改用另一個「測試儲存區」，`resetState=true` 先清空它，讓每次測試從乾淨狀態開始。
         * 使用者自己的收藏、TDX 金鑰與常用路線存在別處，不受影響。只有除錯版接受這些參數。
         */
        private fun prepareUITesting(extras: Bundle?) {
            if (!BuildConfig.DEBUG || extras == null || !extras.getBoolean("uiTesting")) return
            AppGroup.isUITesting = true
            if (extras.getBoolean("resetState")) AppGroup.resetUITestStorage()
            // 啟動參數（例如 metro.showList=true）也寫進測試儲存區
            for (key in extras.keySet()) {
                if ("." !in key) continue
                @Suppress("DEPRECATION")
                when (val value = extras.get(key)) {
                    is Boolean -> AppGroup.appDefaults.set(key, value)
                    is Int -> AppGroup.appDefaults.set(key, value)
                    is Double -> AppGroup.appDefaults.set(key, value)
                    is Float -> AppGroup.appDefaults.set(key, value.toDouble())
                    is String -> when (value.uppercase()) {
                        "YES", "TRUE" -> AppGroup.appDefaults.set(key, true)
                        "NO", "FALSE" -> AppGroup.appDefaults.set(key, false)
                        else -> AppGroup.appDefaults.set(key, value)
                    }
                }
            }
        }
    }
}

val LocalAppEnvironment = staticCompositionLocalOf<AppEnvironment> { error("沒有提供 AppEnvironment") }

/** 目前畫面的共用狀態 */
val app: AppEnvironment
    @Composable @ReadOnlyComposable get() = LocalAppEnvironment.current
