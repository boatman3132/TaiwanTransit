package com.louishsueh.taiwantransit.core

import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import com.louishsueh.taiwantransit.model.BusSource
import com.louishsueh.taiwantransit.persistence.AppGroup
import com.louishsueh.taiwantransit.persistence.TDXCredentialsStore
import com.louishsueh.taiwantransit.provider.metro.TRTCClient
import com.louishsueh.taiwantransit.provider.metro.TRTCCredentialsStore
import com.louishsueh.taiwantransit.provider.tdx.TDXCity
import com.louishsueh.taiwantransit.provider.tdx.TDXCitySettings
import com.louishsueh.taiwantransit.ui.AppTheme

/** @param onThemeChange 換主題後呼叫（桌面小工具跟著換色） */
class AppSettings(private val onThemeChange: () -> Unit = {}) {
    private val defaults = AppGroup.defaults

    private var themeIDState by mutableStateOf(defaults.string("settings.theme") ?: AppTheme.all[0].id)
    var themeID: String
        get() = themeIDState
        set(value) {
            themeIDState = value
            defaults.set("settings.theme", value)
            onThemeChange()
        }

    private var refreshIntervalState by mutableStateOf(defaults.int("settings.refreshInterval")?.takeIf { it > 0 } ?: 20)

    /** 首頁、站牌頁的自動更新間隔（秒）；公車路線頁固定每 20 秒（見 `RouteDetailViewModel.refreshInterval`） */
    var refreshInterval: Int
        get() = refreshIntervalState
        set(value) {
            refreshIntervalState = value
            defaults.set("settings.refreshInterval", value)
        }

    private var reminderLeadState by mutableStateOf(
        defaults.int("settings.reminderLead")?.takeIf { it > 0 }?.coerceAtMost(reminderMinuteRange.last) ?: 3,
    )

    /** 到站提醒預設提前分鐘數（使用者自訂，範圍見 reminderMinuteRange） */
    var reminderLeadMinutes: Int
        get() = reminderLeadState
        set(value) {
            reminderLeadState = value
            defaults.set("settings.reminderLead", value)
        }

    private var reminderContinuousState by mutableStateOf(defaults.bool("settings.reminderContinuous") ?: false)

    /** 到站提醒預設是否「N 分鐘內每分鐘持續提醒」 */
    var reminderContinuous: Boolean
        get() = reminderContinuousState
        set(value) {
            reminderContinuousState = value
            defaults.set("settings.reminderContinuous", value)
        }

    /** 是否已設定 TDX 金鑰（存檔後呼叫 reloadTDXStatus 更新） */
    var tdxConfigured by mutableStateOf(TDXCredentialsStore.hasCredentials)
        private set

    /** 臺北捷運 API 帳密的來源（存檔後呼叫 reloadTRTCStatus 更新） */
    var trtcSource by mutableStateOf(TRTCCredentialsStore.source)
        private set

    /** 有沒有臺北捷運 API 帳密（自己填的或內建的） */
    val trtcConfigured: Boolean get() = trtcSource != TRTCCredentialsStore.Source.none

    fun reloadTRTCStatus() {
        trtcSource = TRTCCredentialsStore.source
        TRTCClient.shared.clearCache()
    }

    private var tdxCitiesState by mutableStateOf(TDXCitySettings.load())
    var tdxCities: List<TDXCity>
        get() = tdxCitiesState
        set(value) {
            tdxCitiesState = value
            TDXCitySettings.save(value)
        }

    val theme: AppTheme get() = AppTheme.with(themeID)

    val busSourceDescription: String
        get() = if (tdxConfigured) BusSource.tdx.displayName else "${BusSource.taipeiOpenData.displayName}（免金鑰，雙北）"

    fun reloadTDXStatus() {
        tdxConfigured = TDXCredentialsStore.hasCredentials
    }

    companion object {
        val refreshOptions = listOf(10, 15, 20, 30, 60)

        /** 到站提醒可設定的分鐘數 */
        val reminderMinuteRange = 1..30
    }
}
