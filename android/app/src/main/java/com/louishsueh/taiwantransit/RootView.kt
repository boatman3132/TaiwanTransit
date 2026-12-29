package com.louishsueh.taiwantransit

import androidx.activity.compose.BackHandler
import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.slideInVertically
import androidx.compose.animation.slideOutVertically
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.imeAnimationTarget
import androidx.compose.foundation.layout.navigationBars
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.statusBars
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.key
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.ExperimentalComposeUiApi
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.LocalFocusManager
import androidx.compose.ui.platform.LocalView
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.semantics.testTagsAsResourceId
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import androidx.core.graphics.Insets
import androidx.core.view.ViewCompat
import androidx.core.view.WindowInsetsCompat
import com.louishsueh.taiwantransit.core.AppEnvironment
import com.louishsueh.taiwantransit.core.AppTab
import com.louishsueh.taiwantransit.core.Destination
import com.louishsueh.taiwantransit.core.LocalAppEnvironment
import com.louishsueh.taiwantransit.core.TDXPrefetcher
import com.louishsueh.taiwantransit.feature.bike.BikeView
import com.louishsueh.taiwantransit.feature.home.HomeView
import com.louishsueh.taiwantransit.feature.metro.MetroView
import com.louishsueh.taiwantransit.feature.home.SideMenu
import com.louishsueh.taiwantransit.feature.nearby.NearbyMapView
import com.louishsueh.taiwantransit.feature.nearby.StopPairView
import com.louishsueh.taiwantransit.feature.rail.RailResultsView
import com.louishsueh.taiwantransit.feature.rail.RailSearchView
import com.louishsueh.taiwantransit.feature.rail.THSRTimetableView
import com.louishsueh.taiwantransit.feature.rail.THSRTrainDetailView
import com.louishsueh.taiwantransit.feature.rail.THSRTrainLoaderView
import com.louishsueh.taiwantransit.feature.rail.TRATrainDetailView
import com.louishsueh.taiwantransit.feature.route.RouteDetailView
import com.louishsueh.taiwantransit.feature.search.RouteSearchView
import com.louishsueh.taiwantransit.feature.settings.AboutView
import com.louishsueh.taiwantransit.feature.settings.FavoriteGroupsView
import com.louishsueh.taiwantransit.feature.settings.SettingsView
import com.louishsueh.taiwantransit.feature.settings.TDXCitiesView
import com.louishsueh.taiwantransit.feature.settings.TDXSettingsView
import com.louishsueh.taiwantransit.feature.settings.TRTCSettingsView
import com.louishsueh.taiwantransit.feature.settings.ThemePickerView
import com.louishsueh.taiwantransit.feature.station.StationDetailView
import com.louishsueh.taiwantransit.feature.station.StationInput
import com.louishsueh.taiwantransit.feature.transitmap.TransitMapView
import com.louishsueh.taiwantransit.provider.rail.RailSystem
import com.louishsueh.taiwantransit.ui.ThemedContent
import com.louishsueh.taiwantransit.ui.colors
import com.louishsueh.taiwantransit.ui.components.AppDialog
import com.louishsueh.taiwantransit.ui.components.AppTabBar
import com.louishsueh.taiwantransit.ui.components.DialogButton
import com.louishsueh.taiwantransit.ui.components.LocalPageInsets
import com.louishsueh.taiwantransit.ui.components.PageInsets
import com.louishsueh.taiwantransit.ui.components.PageStack
import com.louishsueh.taiwantransit.ui.components.ToastView
import com.louishsueh.taiwantransit.ui.components.appTabBarHeight
import com.louishsueh.taiwantransit.ui.components.placedWhen

@Composable
fun RootView(environment: AppEnvironment, onExit: () -> Unit) {
    // 鍵盤打開時分頁列和系統分頁列一樣被鍵盤蓋住（不會被推到鍵盤上方）
    val density = LocalDensity.current
    // 第一次排版時 Compose 還不知道系統列多高，先直接問視窗：一打開就是地圖的時候才會框在正確的範圍
    val view = LocalView.current
    val initial = remember { ViewCompat.getRootWindowInsets(view)?.getInsets(WindowInsetsCompat.Type.systemBars()) ?: Insets.NONE }
    var statusBarHeight = WindowInsets.statusBars.getTop(density)
    var navigationBarHeight = WindowInsets.navigationBars.getBottom(density)
    if (statusBarHeight == 0 && navigationBarHeight == 0) {
        statusBarHeight = initial.top
        navigationBarHeight = initial.bottom
    }
    val top = with(density) { statusBarHeight.toDp() }
    val navigationBar = with(density) { navigationBarHeight.toDp() }
    val keyboard = with(density) { WindowInsets.imeAnimationTarget.getBottom(this).toDp() }
    val keyboardVisible = keyboard > navigationBar
    val resting = navigationBar + appTabBarHeight
    val insets = PageInsets(top, if (keyboardVisible) keyboard else resting, resting)

    ThemedContent(environment.settings.theme) {
        CompositionLocalProvider(LocalAppEnvironment provides environment, LocalPageInsets provides insets) {
            Tabs(environment, top, navigationBar, keyboardVisible, onExit)
        }
    }
}

/** 五個分頁，以及蓋在上面的分頁列、側邊選單、提示訊息。`navigationBar` 是系統導覽列的高度 */
@OptIn(ExperimentalComposeUiApi::class)
@Composable
private fun Tabs(environment: AppEnvironment, top: Dp, navigationBar: Dp, keyboardVisible: Boolean, onExit: () -> Unit) {
    val router = environment.router
    val settings = environment.settings
    val focusManager = LocalFocusManager.current
    BackHandler {
        when {
            router.showSideMenu -> router.showSideMenu = false
            router.pop() -> Unit
            router.tab != AppTab.home -> router.select(AppTab.home)
            else -> onExit()
        }
    }
    // 換頁時收起鍵盤
    LaunchedEffect(router.tab, router.path(router.tab).size) { focusManager.clearFocus() }
    LaunchedEffect(settings.tdxConfigured) {
        // 背景預先下載收藏路線、常用臺鐵／高鐵路線等很少變動的資料（剛設定好金鑰時也會跑一次）
        TDXPrefetcher.run(environment.favorites.allItems)
    }

    Box(Modifier.fillMaxSize().background(colors.background).semantics { testTagsAsResourceId = true }) {
        for (tab in AppTab.entries) key(tab) {
            val isSelected = router.tab == tab
            // 第一次切到時才建立，之後一直留著（捲動位置、地圖都還在）
            var isLoaded by remember { mutableStateOf(false) }
            if (isSelected) isLoaded = true
            if (isLoaded) {
                PageStack(
                    router.path(tab), isSelected, onPop = { router.pop() }, Modifier.placedWhen(isSelected),
                    root = { TabRoot(tab) },
                ) { entry -> DestinationView(entry.destination) }
            }
        }

        if (!keyboardVisible) AppTabBar(navigationBar, Modifier.align(Alignment.BottomCenter))

        SideMenu(router.showSideMenu, top, navigationBar)

        // 路線頁會自己顯示提示訊息；其他推入的頁面維持只在首頁根畫面以外顯示
        val toast = router.toast
        val showsToast = toast != null && (!(router.tab == AppTab.home || router.tab == AppTab.search) || !router.isShowingPushedPage)
        var lastToast by remember { mutableStateOf("") }
        if (toast != null) lastToast = toast
        AnimatedVisibility(
            showsToast, Modifier.align(Alignment.TopCenter).padding(top = top + 54.dp),
            enter = slideInVertically { -it } + fadeIn(), exit = slideOutVertically { -it } + fadeOut(),
        ) { ToastView(lastToast) }
    }

    val permissions = environment.permissions
    if (permissions.explainsExactAlarms) {
        val close = { permissions.explainsExactAlarms = false }
        AppDialog(
            "讓到站提醒準時送達", "請在下一個畫面允許「鬧鐘和提醒」，否則通知可能晚幾分鐘才出現。之後也可以在設定裡開啟。",
            buttons = listOf(
                DialogButton("先不要", DialogButton.Style.cancel, action = close),
                DialogButton("前往開啟") {
                    close()
                    permissions.openExactAlarmSettings()
                },
            ),
            onDismiss = close,
        )
    }
}

@Composable
private fun TabRoot(tab: AppTab) = when (tab) {
    AppTab.home -> HomeView()
    AppTab.search -> RouteSearchView()
    AppTab.bike -> BikeView(isRoot = true)
    AppTab.tra -> RailSearchView(RailSystem.tra, isRoot = true)
    AppTab.metro -> MetroView()
}

@Composable
private fun DestinationView(destination: Destination) = when (destination) {
    Destination.Settings -> SettingsView()
    Destination.TDXSettings -> TDXSettingsView()
    Destination.TRTCSettings -> TRTCSettingsView()
    Destination.TDXCities -> TDXCitiesView()
    Destination.ThemePicker -> ThemePickerView()
    Destination.FavoriteGroups -> FavoriteGroupsView()
    Destination.About -> AboutView()
    is Destination.Route -> RouteDetailView(destination.route, destination.focusStopID, destination.direction)
    is Destination.Station -> StationDetailView(StationInput.Station(destination.station))
    is Destination.StationAt -> StationDetailView(StationInput.Lookup(destination.name, destination.point, destination.source))
    Destination.NearbyMap -> NearbyMapView()
    is Destination.StopPair -> StopPairView(destination.from, destination.to)
    Destination.Bike -> BikeView()
    is Destination.Rail -> if (destination.system == RailSystem.thsr) THSRTimetableView() else RailSearchView(destination.system)
    is Destination.RailOD -> RailSearchView(destination.system)
    is Destination.RailResults -> RailResultsView(destination.system, destination.from, destination.to, destination.date)
    is Destination.RailTrain -> when (destination.system) {
        RailSystem.tra -> TRATrainDetailView(destination.trip, destination.from, destination.to, destination.date)
        RailSystem.thsr -> THSRTrainLoaderView(destination.trip.trainNo, destination.from.id, destination.date)
    }
    is Destination.THSRTrainPage -> THSRTrainDetailView(destination.train, destination.stationID, destination.date)
    is Destination.TransitMap -> TransitMapView(destination.country)
}
