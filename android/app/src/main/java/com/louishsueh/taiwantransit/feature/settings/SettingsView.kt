package com.louishsueh.taiwantransit.feature.settings

import android.os.Build
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.RowScope
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.unit.dp
import com.louishsueh.taiwantransit.BuildConfig
import com.louishsueh.taiwantransit.core.AppSettings
import com.louishsueh.taiwantransit.core.AppUpdater
import com.louishsueh.taiwantransit.core.BikeBackgroundRefresh
import com.louishsueh.taiwantransit.core.Destination
import com.louishsueh.taiwantransit.core.LocationManager
import com.louishsueh.taiwantransit.core.app
import com.louishsueh.taiwantransit.persistence.AppGroup
import com.louishsueh.taiwantransit.provider.metro.TRTCCredentialsStore
import com.louishsueh.taiwantransit.provider.tdx.TDXClient
import com.louishsueh.taiwantransit.provider.tdx.TDXRouteIndex
import com.louishsueh.taiwantransit.provider.tdx.TDXStopSequenceStore
import com.louishsueh.taiwantransit.ui.colors
import com.louishsueh.taiwantransit.ui.components.DisclosureIndicator
import com.louishsueh.taiwantransit.ui.components.Form
import com.louishsueh.taiwantransit.ui.components.FormSection
import com.louishsueh.taiwantransit.ui.components.LabeledContent
import com.louishsueh.taiwantransit.ui.components.MenuPicker
import com.louishsueh.taiwantransit.ui.components.NavigationPage
import com.louishsueh.taiwantransit.ui.components.OnReturnToForeground
import com.louishsueh.taiwantransit.ui.components.PageTask
import com.louishsueh.taiwantransit.ui.components.Spinner
import com.louishsueh.taiwantransit.ui.components.Stepper
import com.louishsueh.taiwantransit.ui.components.Symbol
import com.louishsueh.taiwantransit.ui.components.Text
import com.louishsueh.taiwantransit.ui.components.TextButton
import com.louishsueh.taiwantransit.ui.components.TextStyles
import com.louishsueh.taiwantransit.ui.components.Toggle
import com.louishsueh.taiwantransit.ui.components.bold
import com.louishsueh.taiwantransit.ui.components.rememberScope
import com.louishsueh.taiwantransit.ui.secondaryText
import com.louishsueh.taiwantransit.ui.theme
import com.louishsueh.taiwantransit.util.Fmt
import com.louishsueh.taiwantransit.util.relativeText
import kotlinx.coroutines.launch

@Composable
fun SettingsView() = NavigationPage("設定") { insets ->
    val environment = app
    val router = environment.router
    val settings = environment.settings
    val scope = rememberScope()
    var storedBytes by remember { mutableStateOf<Long?>(null) }
    val context = LocalContext.current

    suspend fun loadStoredBytes() {
        storedBytes = TDXClient.shared.diskUsage().first + TDXRouteIndex.shared.diskBytes() + TDXStopSequenceStore.shared.diskBytes()
    }

    Form(insets) {
        FormSection(isFirst = true) {
            row {
                Box(
                    Modifier.padding(vertical = 9.dp).size(54.dp).background(theme.gradient, RoundedCornerShape(13.dp)),
                    contentAlignment = Alignment.Center,
                ) { Symbol("bus.fill", 26, tint = Color.White) }
                Column(Modifier.padding(start = 6.dp), verticalArrangement = Arrangement.spacedBy(3.dp)) {
                    Text("搭車通", style = TextStyles.title3.bold)
                    Text("公車・捷運・臺鐵・高鐵・YouBike", color = secondaryText, style = TextStyles.caption)
                }
            }
        }

        FormSection(
            "資料來源",
            footer = (if (settings.tdxConfigured) "已啟用 TDX：公車可查全台，臺鐵、高鐵、捷運票價與進站動態使用即時資料。"
            else "未設定 TDX 金鑰時：雙北公車使用臺北市開放資料，YouBike 使用雙北、桃園、臺中、高雄的市政府開放資料（皆免金鑰），臺鐵、高鐵以示範資料呈現。") +
                (if (settings.trtcConfigured) "" else "臺北捷運精確到秒的進站倒數、列車即時位置與車廂擁擠度，需要臺北捷運金鑰。"),
        ) {
            row { LabeledContent("公車資料", settings.busSourceDescription) }
            row(onClick = { router.push(Destination.TDXSettings) }) {
                LabeledContent("TDX 金鑰") {
                    Text(
                        if (settings.tdxConfigured) "已設定" else "未設定", Modifier.testTag("settings.tdx"),
                        color = if (settings.tdxConfigured) theme.accent else colors.secondaryLabel,
                    )
                }
                DisclosureIndicator()
            }
            row(onClick = { router.push(Destination.TRTCSettings) }) {
                LabeledContent("臺北捷運金鑰") {
                    Text(
                        when (settings.trtcSource) {
                            TRTCCredentialsStore.Source.user -> "已設定"
                            TRTCCredentialsStore.Source.builtIn -> "使用內建"
                            TRTCCredentialsStore.Source.none -> "未設定"
                        },
                        Modifier.testTag("settings.trtc"),
                        color = if (settings.trtcSource == TRTCCredentialsStore.Source.none) colors.secondaryLabel else theme.accent,
                    )
                }
                DisclosureIndicator()
            }
            if (settings.tdxConfigured) row(onClick = { router.push(Destination.TDXCities) }) {
                LabeledContent("公車查詢縣市", "${settings.tdxCities.size} 個")
                DisclosureIndicator()
            }
        }

        if (settings.tdxConfigured) {
            PageTask { loadStoredBytes() }
            FormSection(
                "本機資料",
                footer = "公車路線清單、路線站序與線型、車站、票價與時刻表會存在手機裡，用到時直接讀取，不必再呼叫 TDX。App 啟動後也會在背景預先下載收藏路線，以及常用臺鐵／高鐵路線今天的時刻表。到站時間、列車位置等即時資料無法事先下載。",
            ) {
                row { LabeledContent("已存在手機的 TDX 資料", storedBytes?.let { Fmt.bytes(it) } ?: "計算中") }
                row(onClick = {
                    scope.launch {
                        TDXClient.shared.clearCache()
                        TDXRouteIndex.shared.removeAll()
                        TDXStopSequenceStore.shared.removeAll()
                        loadStoredBytes()
                    }
                }) { Text("清除本機資料", color = colors.red) }
            }
        }

        FormSection("外觀") {
            row(onClick = { router.push(Destination.ThemePicker) }) {
                Text("主題顏色")
                Spacer(Modifier.weight(1f))
                Box(Modifier.size(22.dp).background(theme.gradient, RoundedCornerShape(5.dp)))
                Text(theme.name, color = secondaryText)
                DisclosureIndicator()
            }
        }

        FormSection("動態資訊") {
            row {
                Text("自動更新間隔（首頁、站牌）", Modifier.weight(1f))
                MenuPicker(settings.refreshInterval, AppSettings.refreshOptions, { "$it 秒" }, { settings.refreshInterval = it })
            }
            row {
                val lead = settings.reminderLeadMinutes
                val range = AppSettings.reminderMinuteRange
                LabeledContent("到站提醒", "到站前 $lead 分鐘")
                Stepper(
                    canDecrement = lead > range.first, canIncrement = lead < range.last, label = "到站前 $lead 分鐘",
                    onDecrement = { settings.reminderLeadMinutes = lead - 1 }, onIncrement = { settings.reminderLeadMinutes = lead + 1 },
                    modifier = Modifier.padding(start = 1.dp),
                )
            }
            row(onClick = { settings.reminderContinuous = !settings.reminderContinuous }) {
                Text("${settings.reminderLeadMinutes} 分鐘內每分鐘持續提醒", Modifier.weight(1f))
                Toggle(settings.reminderContinuous, { settings.reminderContinuous = it }, description = "持續提醒")
            }
            row { NotificationStatusRow() }
            // Android 12 以上要另外允許，提醒才會準時（不允許時系統可能晚幾分鐘才通知）
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) row { ExactAlarmRow() }
        }

        BikeBackgroundSection()

        FormSection("收藏") {
            row(onClick = { router.push(Destination.FavoriteGroups) }) {
                Text("管理收藏群組", Modifier.weight(1f))
                DisclosureIndicator()
            }
        }

        val update = AppUpdater.state
        FormSection(
            "關於",
            footer = when {
                update is AppUpdater.State.Failed -> update.message
                AppUpdater.needsPermission -> "請允許搭車通「安裝未知的應用程式」，回來後再按一次「安裝新版本」。"
                else -> "按下「檢查更新」時才會連到 GitHub 查詢。下載後由系統詢問是否安裝，收藏與設定會保留。"
            },
        ) {
            row(onClick = { router.push(Destination.About) }) {
                Text("關於與資料來源", Modifier.weight(1f))
                DisclosureIndicator()
            }
            row { LabeledContent("版本", BuildConfig.VERSION_NAME) }
            row(onClick = {
                when (update) {
                    is AppUpdater.State.Available -> AppUpdater.asks = true
                    is AppUpdater.State.Downloaded -> AppUpdater.install(context, update.file)
                    else -> AppUpdater.check()
                }
            }) {
                LabeledContent(
                    when (update) {
                        is AppUpdater.State.Available -> "更新到 ${update.release.version}"
                        is AppUpdater.State.Downloading -> "下載中"
                        is AppUpdater.State.Downloaded -> "安裝新版本"
                        else -> "檢查更新"
                    },
                ) {
                    when (update) {
                        AppUpdater.State.Checking -> Spinner()
                        AppUpdater.State.UpToDate -> Text("已是最新版本", color = secondaryText)
                        is AppUpdater.State.Downloading -> Text("${update.percent}%", color = secondaryText)
                        is AppUpdater.State.Failed -> Text("重試", color = theme.accent)
                        else -> Unit
                    }
                }
            }
        }
    }
    UpdateDialog()
}

/** 從系統設定回來時重新讀取（權限可能改了） */
@Composable
private fun rememberForegroundCount(): Int {
    var count by remember { mutableIntStateOf(0) }
    OnReturnToForeground { count += 1 }
    return count
}

/** 設定 › YouBike 背景更新（見 `BikeBackgroundRefresh`） */
@Composable
private fun BikeBackgroundSection() {
    val environment = app
    val location = environment.location
    val context = LocalContext.current
    val scope = rememberScope()
    var enabled by remember { mutableStateOf(BikeBackgroundRefresh.isEnabled) }
    var cellular by remember { mutableStateOf(BikeBackgroundRefresh.allowsCellular) }
    val foreground = rememberForegroundCount()
    val lastRun = remember(foreground) { BikeBackgroundRefresh.lastRun }

    /** 系統只會問一次「一律允許」；問過還是沒開，就帶使用者去「設定」 */
    fun allowAlways() {
        val asked = AppGroup.appDefaults.bool("location.askedAlways") ?: false
        if (location.authorization == LocationManager.Authorization.notDetermined ||
            (location.authorization == LocationManager.Authorization.whenInUse && !asked)
        ) {
            AppGroup.appDefaults.set("location.askedAlways", true)
            scope.launch { location.requestAlways() }
        } else {
            environment.permissions.openAppSettings()
        }
    }

    fun toggle(on: Boolean) {
        enabled = on
        BikeBackgroundRefresh.isEnabled = on
        BikeBackgroundRefresh.schedule(context)
    }

    fun toggleCellular(on: Boolean) {
        cellular = on
        BikeBackgroundRefresh.allowsCellular = on
        BikeBackgroundRefresh.schedule(context)
    }

    FormSection(
        "YouBike",
        footer = "App 在背景時，約每 30 分鐘更新你附近 1 公里的可借／可還數量，實際時間由 Android 依電量與使用習慣決定。每次下載約 0.3～1.7 MB，耗電很少。沒有選擇「一律允許」定位時，更新的是你上次打開 App 的地方；位置只存在手機裡。",
    ) {
        row(onClick = { toggle(!enabled) }) {
            Text("背景更新附近站點", Modifier.weight(1f))
            Toggle(enabled, { toggle(it) }, Modifier.testTag("settings.bikeBackground"), description = "背景更新附近站點")
        }
        if (enabled) {
            row(onClick = { toggleCellular(!cellular) }) {
                Text("沒有 Wi-Fi 時使用行動網路", Modifier.weight(1f))
                Toggle(cellular, { toggleCellular(it) }, description = "沒有 Wi-Fi 時使用行動網路")
            }
            row {
                LabeledContent("跟著我移動") {
                    if (location.authorization == LocationManager.Authorization.always) Text("已開啟", color = secondaryText)
                    else TextButton("設為「一律允許」定位", onClick = { allowAlways() })
                }
            }
            row { LabeledContent("上次背景更新", lastRun?.let { "${relativeText(it.date)}・${it.count} 站" } ?: "還沒有") }
        }
    }
}

@Composable
private fun RowScope.NotificationStatusRow() {
    val permissions = app.permissions
    val scope = rememberScope()
    val foreground = rememberForegroundCount()
    var requests by remember { mutableIntStateOf(0) }
    val isEnabled = remember(foreground, requests) { permissions.notificationsEnabled }
    val isDenied = remember(foreground, requests) { permissions.notificationsDenied }
    LabeledContent("通知權限") {
        when {
            isEnabled -> Text("已開啟", color = secondaryText)
            isDenied -> TextButton("前往開啟", onClick = { permissions.openNotificationSettings() })
            else -> TextButton("開啟", onClick = {
                scope.launch {
                    permissions.requestNotifications()
                    requests += 1
                }
            })
        }
    }
}

@Composable
private fun RowScope.ExactAlarmRow() {
    val permissions = app.permissions
    val foreground = rememberForegroundCount()
    val isAllowed = remember(foreground) { permissions.exactAlarmsAllowed }
    LabeledContent("準時提醒（鬧鐘和提醒權限）") {
        if (isAllowed) Text("已開啟", color = secondaryText)
        else TextButton("前往開啟", onClick = { permissions.openExactAlarmSettings() })
    }
}
