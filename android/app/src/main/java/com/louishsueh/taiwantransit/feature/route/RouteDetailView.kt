package com.louishsueh.taiwantransit.feature.route

import android.content.Context
import android.content.Intent
import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.core.CubicBezierEasing
import androidx.compose.animation.core.EaseInOut
import androidx.compose.animation.core.animate
import androidx.compose.animation.core.spring
import androidx.compose.animation.core.tween
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.foundation.ScrollState
import androidx.compose.foundation.background
import androidx.compose.foundation.combinedClickable
import androidx.compose.foundation.gestures.awaitEachGesture
import androidx.compose.foundation.gestures.awaitFirstDown
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.offset
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.key
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.alpha
import androidx.compose.ui.draw.clipToBounds
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.SolidColor
import androidx.compose.ui.hapticfeedback.HapticFeedbackType
import androidx.compose.ui.input.pointer.PointerEventPass
import androidx.compose.ui.input.pointer.PointerInputScope
import androidx.compose.ui.input.pointer.changedToUpIgnoreConsumed
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.input.pointer.util.VelocityTracker
import androidx.compose.ui.layout.layout
import androidx.compose.ui.layout.onSizeChanged
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.LocalHapticFeedback
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.selected
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.IntOffset
import androidx.compose.ui.unit.dp
import com.louishsueh.taiwantransit.core.app
import com.louishsueh.taiwantransit.model.ARRIVING_THRESHOLD
import com.louishsueh.taiwantransit.model.ArrivalState
import com.louishsueh.taiwantransit.model.BusRoute
import com.louishsueh.taiwantransit.model.BusStop
import com.louishsueh.taiwantransit.model.RouteDirection
import com.louishsueh.taiwantransit.model.ShortTurnLink
import com.louishsueh.taiwantransit.ui.colors
import com.louishsueh.taiwantransit.ui.components.AppMenu
import com.louishsueh.taiwantransit.ui.components.BottomSheet
import com.louishsueh.taiwantransit.ui.components.BottomSheetMetrics
import com.louishsueh.taiwantransit.ui.components.CircleIconButton
import com.louishsueh.taiwantransit.ui.components.EmptyStateView
import com.louishsueh.taiwantransit.ui.components.ErrorStateView
import com.louishsueh.taiwantransit.ui.components.FittingText
import com.louishsueh.taiwantransit.ui.components.LoadingStateView
import com.louishsueh.taiwantransit.ui.components.LocalBottomSheetLift
import com.louishsueh.taiwantransit.ui.components.LocalDismiss
import com.louishsueh.taiwantransit.ui.components.LocalPageInsets
import com.louishsueh.taiwantransit.ui.components.MenuItem
import com.louishsueh.taiwantransit.ui.components.OnChange
import com.louishsueh.taiwantransit.ui.components.OnReturnToForeground
import com.louishsueh.taiwantransit.ui.components.PageTask
import com.louishsueh.taiwantransit.ui.components.RefreshFooter
import com.louishsueh.taiwantransit.ui.components.Refreshable
import com.louishsueh.taiwantransit.ui.components.SheetDetent
import com.louishsueh.taiwantransit.ui.components.Symbol
import com.louishsueh.taiwantransit.ui.components.Text
import com.louishsueh.taiwantransit.ui.components.TextStyles
import com.louishsueh.taiwantransit.ui.components.ToastView
import com.louishsueh.taiwantransit.ui.components.paragraph
import com.louishsueh.taiwantransit.ui.components.press
import com.louishsueh.taiwantransit.ui.components.rememberIsForeground
import com.louishsueh.taiwantransit.ui.map.MapAttribution
import com.louishsueh.taiwantransit.ui.map.MapCompass
import com.louishsueh.taiwantransit.ui.map.MapController
import com.louishsueh.taiwantransit.ui.map.MapPoint
import com.louishsueh.taiwantransit.ui.map.MapRegion
import com.louishsueh.taiwantransit.ui.theme
import kotlin.math.abs
import kotlin.math.max
import kotlin.math.roundToInt
import kotlinx.coroutines.Job
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch

/** 要時刻表捲到定位的站 */
private class ScrollRequest(
    val animated: Boolean = true,
    /** 抽屜停穩：把拖曳／收合時的位移換成真正的捲動（畫面上不會有任何變化） */
    val settle: Boolean = false,
    /** 左右滑換方向：列表藏在預覽底下，捲好之後才拿掉預覽 */
    val revealSwipe: Boolean = false,
)

/** 左右滑時貼在目前列表旁邊的另一個方向 */
private data class SwipePreview(
    val index: Int,
    val focusID: String?,
    /** 預覽在哪一側：1 右邊、-1 左邊、0 已滑到原位 */
    val side: Float,
)

/**
 * 路線動態：上方地圖（路線、站牌、公車位置），下方可拖曳的站牌時刻表。
 *
 * 時刻表只有兩段高度：
 * - 第一段：只露出已定位（或離使用者最近）的那一站
 * - 第二段（預設）：露出 5 站，定位的站在第 3 列
 * 地圖會把定位的站放在時刻表上方露出區域的中間。
 */
@Composable
fun RouteDetailView(route: BusRoute, focusStopID: String?, direction: Int?) {
    val environment = app
    val reminders = environment.reminders
    val location = environment.location
    val context = LocalContext.current
    val dismiss = LocalDismiss.current
    val haptics = LocalHapticFeedback.current
    val density = LocalDensity.current
    val insets = LocalPageInsets.current
    val accent = theme.accent

    val model = remember { RouteDetailViewModel(route, focusStopID, direction) }
    val controller = remember { MapController(MapRegion.meters(location.effectiveLocation, 1_300.0)) }
    val list = remember { StopListState() }
    var detent by remember { mutableStateOf(SheetDetent.half) }
    var selectedStop by remember { mutableStateOf<BusStop?>(null) }
    var showInfo by remember { mutableStateOf(false) }
    /** 時刻表標題列（路線名稱＋方向分頁）的實際高度 */
    var headerHeight by remember { mutableStateOf(76.dp) }
    /** 離開 App 再回來的次數：每次回來都重新開始更新（立刻查一次） */
    var foregroundCount by remember { mutableIntStateOf(0) }
    var didAutoLocate by remember { mutableStateOf(false) }

    // 時刻表高度：第一段露出 1 站，第二段露出 5 站（不含分頁列）
    fun visibleListHeight(d: SheetDetent): Dp = StopRowMetrics.height * if (d == SheetDetent.collapsed) 1 else 5
    fun sheetHeight(d: SheetDetent): Dp = BottomSheetMetrics.handleHeight + headerHeight + visibleListHeight(d)

    fun focusedStop(): BusStop? = model.focusStopID?.let { f -> model.currentDirection?.stops?.firstOrNull { it.id == f } }

    /** 地圖露出範圍的正中間（畫面座標）：上方按鈕以下、時刻表以上 */
    fun visibleMapBand(): ClosedFloatingPointRange<Float> {
        val top = insets.top.value + 52
        val bottom = controller.camera.size.height - insets.bottom.value - sheetHeight(detent).value
        return top..max(bottom, top + 80)
    }

    fun focus(stop: BusStop, animated: Boolean) {
        if (!stop.location.isValid) return
        val band = visibleMapBand()
        // 畫面寬約 1.3 公里
        val unit = 1_300 / MapPoint.metersPerPoint(stop.location.lat) / controller.camera.size.width
        controller.place(stop.location, (band.start + band.endInclusive) / 2, unit, animated)
    }

    fun fitRoute(animated: Boolean) {
        val dir = model.currentDirection ?: return
        val points = (if (dir.shape.size >= 2) dir.shape else dir.stops.map { it.location }).filter { it.isValid }.map { MapPoint(it) }
        if (points.isEmpty()) return
        val left = points.minOf { it.x }
        val right = points.maxOf { it.x }
        val top = points.minOf { it.y }
        val bottom = points.maxOf { it.y }
        // 整條路線放進時刻表上方露出的區域。到站時間載入後，標題列常會多出「下一班…」那一行，
        // 時刻表跟著變高：先把那一行的高度空下來
        val visible = visibleMapBand()
        val band = visible.start..visible.endInclusive - 24
        val padding = 28f
        val width = controller.camera.size.width
        val center = MapPoint((left + right) / 2, (top + bottom) / 2).geo
        val unit = maxOf(
            (right - left) / max(width - padding * 2, 100f), (bottom - top) / max(band.endInclusive - band.start - padding * 2, 60f),
            1_000 / MapPoint.metersPerPoint(center.lat) / width,
        )
        controller.place(center, (band.start + band.endInclusive) / 2, unit, animated)
    }

    /** 有定位的站就把它放到地圖露出區域的中間，否則顯示整條路線 */
    fun showFocusOnMap(animated: Boolean) {
        val stop = focusedStop()
        if (stop != null) focus(stop, animated) else fitRoute(animated)
    }

    /** 還沒有定位的站時，定位到使用者附近最近的站；有定位到回傳 true */
    fun autoLocateIfNeeded(): Boolean {
        val user = location.location
        val dir = model.currentDirection
        if (didAutoLocate || model.focusStopID != null || user == null || dir == null) return false
        val nearest = RouteDetailViewModel.nearestStop(dir, user) ?: return false
        didAutoLocate = true
        model.focusStopID = nearest.id
        return true
    }

    /** 長按時刻表上的站點：定位到這一站，並跳出站牌選單（加入收藏、到站提醒） */
    fun openStopMenu(stop: BusStop) {
        focus(stop, animated = true)
        model.focusStopID = stop.id
        haptics.performHapticFeedback(HapticFeedbackType.LongPress)
        selectedStop = stop
    }

    val isForeground = rememberIsForeground()
    OnReturnToForeground { foregroundCount += 1 }
    PageTask(foregroundCount, isForeground) { if (isForeground) model.run(reminders) }

    val detail = model.detail
    var hadDetail by remember { mutableStateOf(false) }
    LaunchedEffect(detail) {
        if (detail == null) return@LaunchedEffect
        if (hadDetail) {
            // 有站變成不停靠（或恢復停靠）：列數變了，重新捲到定位的站；地圖不動，除非定位的站換了
            if (model.focusStopID != null) list.request = ScrollRequest(animated = false)
            return@LaunchedEffect
        }
        hadDetail = true
        // 從搜尋進來（沒有指定站牌）：使用者附近有站就定位到最近的站
        autoLocateIfNeeded()
        showFocusOnMap(animated = false)
    }
    OnChange(model.unservedFocusMoves) { showFocusOnMap(animated = true) }
    OnChange(model.directionIndex) {
        // 換方向：定位已換成對向的同一站（見 selectDirection），地圖與時刻表都跟著過去
        showFocusOnMap(animated = true)
        // 左右滑換方向：列表藏在預覽底下，直接捲好（不用動畫），捲完才拿掉預覽
        list.request = if (list.isSwitching) ScrollRequest(animated = false, revealSwipe = true) else ScrollRequest()
    }
    OnChange(detent) {
        // 時刻表高度改變，地圖露出的範圍也變了：把定位的站重新放到中間。
        // 時刻表不在這時捲動：抽屜移動中由 FocusCenteringOffset 的位移讓定位的站保持在正中間；停穩後再一次把位移換成捲動。
        showFocusOnMap(animated = true)
        delay(700)
        list.request = ScrollRequest(animated = false, settle = true)
    }
    LaunchedEffect(location.location) {
        // 定位比路線資料晚到：補做一次自動定位
        if (model.detail == null || !hadDetail || !autoLocateIfNeeded()) return@LaunchedEffect
        showFocusOnMap(animated = true)
        list.request = ScrollRequest()
    }

    Box(Modifier.fillMaxSize()) {
        val dir = model.currentDirection
        val forecast = remember(model.showsTripForecast, model.focusStopID, model.arrivals, model.vehicles, dir) { model.tripForecast }
        RouteMapView(
            controller,
            RouteMapContent(
                directionID = dir?.id,
                path = remember(dir?.shape, dir?.direction) { dir?.let { RouteDetailViewModel.orientedPath(it) }.orEmpty() },
                stops = remember(dir) { dir?.stops?.filter { it.location.isValid }.orEmpty() },
                shortTurn = model.currentShortTurnSegments,
                busPins = remember(model.vehicles, dir) { model.busPins },
                forecast = forecast,
                accent = accent,
                dark = colors.isDark,
            ),
            // 點地圖上的站：不跳出選單，時刻表直接捲到這一站，並顯示下一班到這站與後面各站的時間（之後換方向也會維持這個定位）
            onSelectStop = {
                model.tapStop(it)
                list.request = ScrollRequest()
            },
        )
        MapCompass(controller, Modifier.align(Alignment.TopEnd).padding(top = insets.top + 56.dp, end = 16.dp))

        BottomSheet(
            detent, { detent = it }, height = { d, _ -> sheetHeight(d) },
            detents = listOf(SheetDetent.collapsed, SheetDetent.half), headerBackground = SolidColor(accent),
            above = { MapAttribution(Modifier.align(Alignment.BottomStart).padding(start = 10.dp, bottom = 3.dp)) },
            header = {
                SheetHeader(
                    model, detent, tripText(model, forecast, focusedStop()),
                    onToggle = { detent = if (detent == SheetDetent.collapsed) SheetDetent.half else SheetDetent.collapsed },
                    onInfo = { showInfo = true },
                    onSelectDirection = { model.selectDirection(it, location.location) },
                    Modifier.onSizeChanged { headerHeight = with(density) { it.height.toDp() } },
                )
            },
        ) {
            val scope = rememberCoroutineScope()
            when {
                dir != null -> StopList(
                    model, list, dir, forecast,
                    visibleHeight = with(density) { visibleListHeight(detent).toPx() },
                    isCollapsed = detent == SheetDetent.collapsed,
                    onTap = {
                        // 點一下定位（地圖移到這一站），並顯示下一班到這站與後面各站的時間；長按才跳出站牌選單
                        model.tapStop(it)
                        focus(it, animated = true)
                    },
                    onLongPress = ::openStopMenu,
                )
                model.isLoading -> LoadingStateView(text = "載入路線…")
                model.loadError != null && detail == null -> ErrorStateView(model.loadError.orEmpty()) { scope.launch { model.load() } }
                else -> EmptyStateView("mappin.slash", "此路線沒有站牌資料")
            }
        }

        Row(Modifier.fillMaxWidth().padding(top = insets.top + 6.dp, start = 14.dp, end = 14.dp), horizontalArrangement = Arrangement.SpaceBetween) {
            CircleIconButton("xmark", "關閉", onClick = dismiss)
            Box {
                var isMenuOpen by remember { mutableStateOf(false) }
                CircleIconButton("ellipsis", "更多") { isMenuOpen = true }
                AppMenu(isMenuOpen, { isMenuOpen = false }) {
                    MenuItem("路線資訊", "info.circle") { showInfo = true }
                    MenuItem("切換方向", "arrow.left.arrow.right") { model.switchDirection(location.location) }
                    MenuItem("分享路線", "square.and.arrow.up") { share(context, model.displayRoute) }
                }
            }
        }

        val toast = environment.router.toast
        var lastToast by remember { mutableStateOf("") }
        if (toast != null) lastToast = toast
        AnimatedVisibility(toast != null, Modifier.align(Alignment.TopCenter).padding(top = insets.top + 60.dp), enter = fadeIn(), exit = fadeOut()) { ToastView(lastToast) }
    }

    selectedStop?.let { stop ->
        StopActionSheet(
            model.displayRoute, stop, model.currentDirection?.direction ?: 0, model.arrivals[stop.id], model.vehicles(stop.id),
            model.favoriteCompanions(stop), onDismiss = { selectedStop = null },
        )
    }
    if (showInfo) RouteInfoSheet(model.displayRoute) { showInfo = false }
}

private fun share(context: Context, route: BusRoute) {
    val send = Intent(Intent.ACTION_SEND).setType("text/plain").putExtra(Intent.EXTRA_TEXT, "${route.name}（${route.endpointsText}）")
    context.startActivity(Intent.createChooser(send, "分享路線"))
}

// MARK: 標題列

/** 點選一站後，標題列說明下面的時間是哪一班車 */
private fun tripText(model: RouteDetailViewModel, forecast: BusTripForecast?, stop: BusStop?): String? {
    if (!model.showsTripForecast || stop == null || model.lastUpdated == null) return null
    val seconds = forecast?.seconds?.get(stop.id) ?: return "${stop.name}目前沒有可預估的班次"
    val arrival = if (seconds < ARRIVING_THRESHOLD) "進站中" else "${seconds / 60} 分後到"
    val bus = if (forecast.isScheduled) "下一班（${if (forecast.isUnsure) "不一定開" else "尚未發車"}）" else "下一班 ${forecast.plate.orEmpty()}".trim()
    return "$bus：$arrival${stop.name}，往後各站為同一班車"
}

@Composable
private fun SheetHeader(
    model: RouteDetailViewModel, detent: SheetDetent, tripText: String?,
    onToggle: () -> Unit, onInfo: () -> Unit, onSelectDirection: (Int) -> Unit, modifier: Modifier,
) = Column(modifier.fillMaxWidth().padding(bottom = 2.dp), verticalArrangement = Arrangement.spacedBy(6.dp), horizontalAlignment = Alignment.CenterHorizontally) {
    val route = model.displayRoute
    val isCollapsed = detent == SheetDetent.collapsed
    Row(Modifier.fillMaxWidth().padding(horizontal = 8.dp), verticalAlignment = Alignment.CenterVertically) {
        HeaderButton(if (isCollapsed) "chevron.up" else "chevron.down", 18, FontWeight.SemiBold, if (isCollapsed) "展開時刻表" else "收合時刻表", onToggle)
        Column(Modifier.weight(1f), horizontalAlignment = Alignment.CenterHorizontally) {
            Text(route.name, color = Color.White, style = TextStyles.fixed(22, FontWeight.SemiBold, 26), maxLines = 1)
            if (route.cityName.isNotEmpty()) Text(route.cityName, color = Color.White.copy(alpha = 0.75f), style = TextStyles.fixed(10, lineHeight = 12))
        }
        HeaderButton("info.circle", 20, FontWeight.Normal, "路線資訊", onInfo)
    }
    val detail = model.detail
    if (detail != null) {
        Row(Modifier.fillMaxWidth()) {
            detail.directions.forEachIndexed { index, dir ->
                val isSelected = index == model.directionIndex
                Column(
                    Modifier
                        .weight(1f)
                        .press(role = Role.Tab) { onSelectDirection(index) }
                        .testTag("direction.$index")
                        .semantics { selected = isSelected },
                    verticalArrangement = Arrangement.spacedBy(5.dp), horizontalAlignment = Alignment.CenterHorizontally,
                ) {
                    FittingText(
                        dir.headsign, TextStyles.fixed(16, if (isSelected) FontWeight.SemiBold else FontWeight.Normal, 19),
                        if (isSelected) theme.highlight else Color.White.copy(alpha = 0.7f), Modifier.padding(horizontal = 6.dp), textAlign = TextAlign.Center,
                    )
                    Box(Modifier.size(72.dp, 3.dp).background(if (isSelected) theme.highlight else Color.Transparent, CircleShape))
                }
            }
        }
    } else {
        Text(route.endpointsText, Modifier.padding(bottom = 8.dp), color = Color.White.copy(alpha = 0.8f), style = TextStyles.subheadline.paragraph)
    }
    (tripText ?: model.nextDepartureText)?.let { text ->
        Row(
            Modifier.padding(horizontal = 14.dp).padding(bottom = 2.dp).testTag("nextDeparture"),
            horizontalArrangement = Arrangement.spacedBy(8.dp), verticalAlignment = Alignment.CenterVertically,
        ) {
            Symbol(if (model.showsTripForecast) "bus" else "clock", 12, weight = FontWeight.Medium, tint = Color.White)
            FittingText(text, TextStyles.fixed(12, FontWeight.Medium, 14), Color.White, Modifier.weight(1f, fill = false), minScale = 0.75f)
        }
    }
    model.shortTurn?.let { ShortTurnLegend(it, route.name, serves = model.currentDirection?.let { d -> it.serves(d.direction) } ?: true) }
}

@Composable
private fun HeaderButton(symbol: String, size: Int, weight: FontWeight, description: String, onClick: () -> Unit) = Box(
    Modifier.press(onClick = onClick).size(36.dp, 30.dp).semantics { contentDescription = description }, contentAlignment = Alignment.Center,
) { Symbol(symbol, size, weight = weight, tint = Color.White) }

/** 有區間車時，時刻表兩欄的標題：左欄主線、右欄區間車（與 StopRow 的兩個到站膠囊對齊） */
@Composable
private fun ShortTurnLegend(link: ShortTurnLink, mainName: String, serves: Boolean) = Row(
    Modifier
        .fillMaxWidth()
        .padding(start = StopRowMetrics.leadingInset, end = StopRowMetrics.shortTurnTrailingInset, bottom = 2.dp)
        .semantics(mergeDescendants = true) { contentDescription = "左欄$mainName，右欄${link.route.name}" },
    verticalAlignment = Alignment.CenterVertically,
) {
    val style = TextStyles.fixed(12, FontWeight.SemiBold, 14)
    FittingText(mainName, style, Color.White, Modifier.width(StopRowMetrics.compactPillWidth), textAlign = TextAlign.Center)
    Spacer(Modifier.weight(1f))
    if (!serves) {
        Text("此方向無${link.route.name}", color = Color.White.copy(alpha = 0.7f), style = style)
        Spacer(Modifier.weight(1f))
    }
    FittingText(
        link.route.name, style, Color.White.copy(alpha = if (serves) 1f else 0.5f), Modifier.width(StopRowMetrics.compactPillWidth), textAlign = TextAlign.Center,
    )
}

// MARK: 時刻表

/** 時刻表的捲動位置、左右滑換方向的狀態 */
private class StopListState {
    val scroll = ScrollState(0)
    var request by mutableStateOf<ScrollRequest?>(null)

    /**
     * 時刻表目前的捲動位置是依多高的露出範圍排的（定位的站在那個高度的正中間）。
     * 抽屜移動中只用位移補差距；停穩後才真的捲動並改成目前段位。
     */
    var scrolledHeight by mutableFloatStateOf(0f)
    var contentHeight by mutableFloatStateOf(0f)
    var width by mutableFloatStateOf(0f)

    /** 時刻表跟著手指的水平位移 */
    var swipeOffset by mutableFloatStateOf(0f)
    var preview by mutableStateOf<SwipePreview?>(null)

    /** 已放手、預覽蓋在上面，底下的列表正在換方向並捲到定位的站 */
    var isSwitching by mutableStateOf(false)
    var swipeJob: Job? = null

    fun finishSwipe() {
        isSwitching = false
        preview = null
    }
}

@Composable
private fun StopList(
    model: RouteDetailViewModel, list: StopListState, dir: RouteDirection, forecast: BusTripForecast?,
    visibleHeight: Float, isCollapsed: Boolean, onTap: (BusStop) -> Unit, onLongPress: (BusStop) -> Unit,
) {
    val environment = app
    val density = LocalDensity.current
    val scope = rememberCoroutineScope()
    val rowHeight = with(density) { StopRowMetrics.height.toPx() }
    var errorHeight by remember { mutableFloatStateOf(0f) }
    if (list.scrolledHeight == 0f) list.scrolledHeight = visibleHeight
    val lift = LocalBottomSheetLift.current

    /** 定位的站停住時的捲動位置：第一段在最上面（只露出這一站）；第二段在第 3 列（前後各露出 2 站）。沒有定位的站就是第一站 */
    fun target(stops: List<BusStop>, focusID: String?): Float {
        val index = if (focusID == null) -1 else stops.indexOfFirst { it.id == focusID }
        val top = if (index < 0) 0 else if (isCollapsed) index else max(index - 2, 0)
        return if (top == 0 && index < 0) 0f else errorHeight + top * rowHeight
    }

    val focusIndex = dir.stops.indexOfFirst { it.id == model.focusStopID }
    val focusCenter = if (focusIndex < 0) null else errorHeight + (focusIndex + 0.5f) * rowHeight
    fun shift(): Float = FocusCenteringOffset.shift(focusCenter, list.scrolledHeight, visibleHeight + lift(), list.contentHeight)

    /** 捲到定位的站；捲動位置改成依目前段位排，位移同時歸零 */
    suspend fun scrollToFocus(animated: Boolean) {
        val stops = model.currentDirection?.stops ?: return
        val end = max(list.contentHeight - visibleHeight, 0f)
        val to = target(stops, model.focusStopID).coerceAtMost(end).roundToInt()
        val shown = list.scroll.value - shift()
        list.scrolledHeight = visibleHeight
        if (animated || abs(shown - to) > rowHeight / 2 && list.preview == null && shown != list.scroll.value.toFloat()) {
            list.scroll.scrollTo(shown.roundToInt())
            list.scroll.animateScrollTo(to, tween(300, easing = EaseInOut))
        } else {
            list.scroll.scrollTo(to)
        }
    }

    LaunchedEffect(list.request) {
        val request = list.request ?: return@LaunchedEffect
        if (request.settle) {
            if (model.focusStopID != null) scrollToFocus(animated = false) else list.scrolledHeight = visibleHeight
            return@LaunchedEffect
        }
        // 換方向時等新的站牌列表排好再捲
        delay(60)
        scrollToFocus(request.animated)
        if (request.revealSwipe) list.finishSwipe()
    }
    LaunchedEffect(model.detail?.route?.id) {
        // 第一次顯示：捲到指定的站或最近的站
        delay(120)
        if (model.focusStopID != null) scrollToFocus(animated = false)
    }

    Box(
        Modifier
            .fillMaxSize()
            .clipToBounds()
            .onSizeChanged { list.width = it.width.toFloat() }
            // 在站牌列表上左右滑：往右滑看左邊的方向、往左滑看右邊的方向（和上方方向分頁同順序）
            .pointerInput(Unit) {
                directionSwipe(
                    isEnabled = { !list.isSwitching },
                    onStart = { list.swipeJob?.cancel() },
                    onDrag = { dx ->
                        val index = swipeTarget(model, dx)
                        if (index != null) {
                            // 另一個方向的列表貼在旁邊，跟著手指一起進來
                            if (list.preview?.index != index) {
                                list.preview = SwipePreview(index, model.focusStopID(index, environment.location.location), if (dx < 0) 1f else -1f)
                            }
                            list.swipeOffset = dx
                        } else {
                            // 那一側沒有方向：加阻力，只能拉一點點
                            list.preview = null
                            list.swipeOffset = dx * 0.2f
                        }
                    },
                    onEnd = { dx, projected ->
                        list.swipeJob = scope.launch {
                            val preview = list.preview
                            val passed = abs(dx) > list.width * 0.25f || (abs(projected) > list.width * 0.5f && projected * dx > 0)
                            if (preview == null || swipeTarget(model, dx) != preview.index || !passed) {
                                // 沒滑過門檻：彈回原位，再拿掉旁邊的預覽
                                animate(list.swipeOffset, 0f, animationSpec = spring(0.86f, 440f)) { v, _ -> list.swipeOffset = v }
                                list.preview = null
                                return@launch
                            }
                            // 兩個列表一起滑到底：新的方向剛好停在原位
                            animate(list.swipeOffset, -preview.side * list.width, animationSpec = tween(220, easing = easeOut)) { v, _ -> list.swipeOffset = v }
                            // 預覽留在原位蓋住；底下的列表換方向、捲到定位的站之後再換回來（見 finishSwipe）
                            list.isSwitching = true
                            list.preview = preview.copy(side = 0f)
                            list.swipeOffset = 0f
                            model.selectDirection(preview.index, environment.location.location)
                            model.focusStopID = preview.focusID
                            // 保險：列表沒有捲動請求時也要拿掉預覽
                            delay(600)
                            if (list.isSwitching) list.finishSwipe()
                        }
                    },
                )
            },
    ) {
        // 左右滑換好方向後，目前的列表先藏在預覽底下捲到定位的站，捲好才換回來（畫面上看不出交換）
        Box(Modifier.alpha(if (list.isSwitching) 0f else 1f)) {
            Refreshable({ model.refresh(environment.reminders) }) {
                Column(
                    Modifier
                        .fillMaxSize()
                        .verticalScroll(list.scroll)
                        .onSizeChanged { list.contentHeight = it.height.toFloat() }
                        .offset { IntOffset(list.swipeOffset.roundToInt(), shift().roundToInt()) },
                ) {
                    ArrivalErrorRow(model, Modifier.onSizeChanged { errorHeight = it.height.toFloat() }) { errorHeight = 0f }
                    dir.stops.forEachIndexed { index, stop ->
                        key(stop.id) {
                            RouteStopRow(
                                model, dir, stop, index, model.focusStopID, forecast,
                                Modifier
                                    .combinedClickable(
                                        remember { MutableInteractionSource() }, indication = null,
                                        onLongClickLabel = "站牌選項", onLongClick = { onLongPress(stop) }, onClick = { onTap(stop) },
                                    )
                                    .testTag("stopRow"),
                            )
                        }
                    }
                    RouteFooter(model)
                }
            }
        }
        list.preview?.let { preview ->
            val other = model.detail?.directions?.getOrNull(preview.index) ?: return@let
            // 換過去之後列表會停在哪裡：預覽先畫成一模一樣的位置
            val height = errorHeight + other.stops.size * rowHeight + (list.contentHeight - errorHeight - dir.stops.size * rowHeight).coerceAtLeast(0f)
            val top = target(other.stops, preview.focusID).coerceIn(0f, max(height - visibleHeight, 0f))
            key(preview.index) {
                DirectionPreview(
                    model, other, preview.focusID, top, visibleHeight, rowHeight, errorHeight,
                    Modifier.offset { IntOffset((preview.side * list.width + list.swipeOffset).roundToInt(), 0) },
                )
            }
        }
    }
}

private val easeOut = CubicBezierEasing(0f, 0f, 0.58f, 1f)

/** 往右滑（dx > 0）→ 左邊的方向；往左滑 → 右邊的方向；那一側沒有方向就回傳 null */
private fun swipeTarget(model: RouteDetailViewModel, dx: Float): Int? {
    val count = model.detail?.directions?.size ?: 0
    if (count <= 1 || dx == 0f) return null
    return (model.directionIndex + if (dx > 0) -1 else 1).takeIf { it in 0 until count }
}

/** 左右滑的手勢：拖曳開始時決定一次是左右滑（換方向）還是上下捲動 */
private suspend fun PointerInputScope.directionSwipe(
    isEnabled: () -> Boolean, onStart: () -> Unit, onDrag: (Float) -> Unit, onEnd: (dx: Float, projected: Float) -> Unit,
) = coroutineScope {
    awaitEachGesture {
        val down = awaitFirstDown(requireUnconsumed = false, pass = PointerEventPass.Initial)
        if (!isEnabled()) return@awaitEachGesture
        val tracker = VelocityTracker()
        var origin: Float? = null
        var dx = 0f
        while (true) {
            val event = awaitPointerEvent(PointerEventPass.Initial)
            val change = event.changes.firstOrNull { it.id == down.id }
            if (change == null || !isEnabled()) break
            tracker.addPosition(change.uptimeMillis, change.position)
            val start = origin
            if (start == null) {
                val moved = change.position - down.position
                if (change.changedToUpIgnoreConsumed()) return@awaitEachGesture
                if (moved.getDistance() < viewConfiguration.touchSlop) continue
                // 上下捲動：交給列表
                if (abs(moved.x) <= abs(moved.y) * 1.2f || change.isConsumed) return@awaitEachGesture
                origin = change.position.x
                onStart()
                change.consume()
                continue
            }
            dx = change.position.x - start
            change.consume()
            if (change.changedToUpIgnoreConsumed()) break
            onDrag(dx)
        }
        if (origin != null) onEnd(dx, dx + tracker.calculateVelocity().x * 0.2f)
    }
}

/** 左右滑時，緊貼在目前列表旁邊的另一個方向：已捲到換過去後會定位的站，手指一滑就直接看到，不會有空白 */
@Composable
private fun DirectionPreview(
    model: RouteDetailViewModel, dir: RouteDirection, focusID: String?, top: Float, visibleHeight: Float, rowHeight: Float, errorHeight: Float, modifier: Modifier,
) = Box(modifier.fillMaxSize().background(colors.background).pointerInput(Unit) { }) {
    // 只畫看得到的那幾列
    val first = ((top - errorHeight) / rowHeight).toInt().coerceIn(0, dir.stops.size)
    val last = ((top + visibleHeight - errorHeight) / rowHeight).toInt().coerceIn(0, dir.stops.size - 1)
    Column(
        Modifier.layout { measurable, constraints ->
            val placeable = measurable.measure(constraints.copy(minHeight = 0, maxHeight = androidx.compose.ui.unit.Constraints.Infinity))
            val y = if (first == 0) -top else errorHeight + first * rowHeight - top
            layout(placeable.width, constraints.maxHeight) { placeable.place(0, y.roundToInt()) }
        },
    ) {
        if (first == 0) ArrivalErrorRow(model, Modifier) {}
        for (i in first..last) RouteStopRow(model, dir, dir.stops[i], i, focusID, null, Modifier)
        if (last == dir.stops.size - 1) RouteFooter(model)
    }
}

/** 一列站牌（目前的列表與左右滑時另一個方向的預覽共用，兩邊畫出來一模一樣） */
@Composable
private fun RouteStopRow(
    model: RouteDetailViewModel, dir: RouteDirection, stop: BusStop, index: Int, focusID: String?, trip: BusTripForecast?, modifier: Modifier,
) {
    val environment = app
    val route = model.displayRoute
    StopRow(
        stop,
        state = model.arrivals[stop.id] ?: if (model.lastUpdated == null) null else ArrivalState.Unknown,
        vehicles = model.vehicles(stop.id, dir.direction),
        shortTurn = model.shortTurnCell(stop.id, dir.direction)?.let { ShortTurnColumn(route.name, model.shortTurn?.route?.name.orEmpty(), it) },
        tripSeconds = if (trip == null || trip.originStopID == stop.id) null else trip.seconds[stop.id],
        isFirst = index == 0,
        isLast = index == dir.stops.size - 1,
        isFocused = stop.id == focusID,
        isFavorite = environment.favorites.isFavorite(route, stop.id),
        hasReminder = environment.reminders.isActive(route, stop.id),
        modifier,
    )
}

@Composable
private fun ArrivalErrorRow(model: RouteDetailViewModel, modifier: Modifier, onHidden: () -> Unit) {
    val error = model.arrivalError
    if (error == null) {
        LaunchedEffect(Unit) { onHidden() }
        return
    }
    Text(
        "到站時間更新失敗：$error", modifier.fillMaxWidth().padding(horizontal = 16.dp, vertical = 8.dp),
        color = colors.secondaryLabel, style = TextStyles.footnote.paragraph,
    )
}

/** 時刻表最下方的更新倒數。獨立成一個畫面：每秒倒數時只重畫這一列，不會重畫整個地圖與時刻表。 */
@Composable
private fun RouteFooter(model: RouteDetailViewModel) = RefreshFooter(
    model.countdown, model.lastUpdated, model.displayRoute.source.displayName,
    Modifier.padding(horizontal = 16.dp).padding(top = 10.dp, bottom = 30.dp),
)
