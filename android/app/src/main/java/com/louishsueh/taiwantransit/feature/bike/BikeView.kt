package com.louishsueh.taiwantransit.feature.bike

import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxScope
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.IntrinsicSize
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.RowScope
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.offset
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import com.louishsueh.taiwantransit.core.app
import com.louishsueh.taiwantransit.feature.bike.navigation.BikeArrivedCard
import com.louishsueh.taiwantransit.feature.bike.navigation.BikeGuidanceBanner
import com.louishsueh.taiwantransit.feature.bike.navigation.BikeGuidanceCard
import com.louishsueh.taiwantransit.feature.bike.navigation.BikeNavigator
import com.louishsueh.taiwantransit.feature.bike.navigation.BikeTripCard
import com.louishsueh.taiwantransit.model.GeoPoint
import com.louishsueh.taiwantransit.persistence.AppGroup
import com.louishsueh.taiwantransit.provider.bike.BikeStation
import com.louishsueh.taiwantransit.ui.colors
import com.louishsueh.taiwantransit.ui.components.AppMenu
import com.louishsueh.taiwantransit.ui.components.BottomCard
import com.louishsueh.taiwantransit.ui.components.CardCloseButton
import com.louishsueh.taiwantransit.ui.components.CircleIconButton
import com.louishsueh.taiwantransit.ui.components.FloatingCard
import com.louishsueh.taiwantransit.ui.components.LocalDismiss
import com.louishsueh.taiwantransit.ui.components.LocalPageInsets
import com.louishsueh.taiwantransit.ui.components.MenuItem
import com.louishsueh.taiwantransit.ui.components.OnChange
import com.louishsueh.taiwantransit.ui.components.PageAppearance
import com.louishsueh.taiwantransit.ui.components.PageTask
import com.louishsueh.taiwantransit.ui.components.PlaceResult
import com.louishsueh.taiwantransit.ui.components.PlaceSearchField
import com.louishsueh.taiwantransit.ui.components.ProminentButton
import com.louishsueh.taiwantransit.ui.components.SoftShadow
import com.louishsueh.taiwantransit.ui.components.Spinner
import com.louishsueh.taiwantransit.ui.components.Symbol
import com.louishsueh.taiwantransit.ui.components.Text
import com.louishsueh.taiwantransit.ui.components.TextButton
import com.louishsueh.taiwantransit.ui.components.TextStyles
import com.louishsueh.taiwantransit.ui.components.background
import com.louishsueh.taiwantransit.ui.components.blocksTouches
import com.louishsueh.taiwantransit.ui.components.monospacedDigit
import com.louishsueh.taiwantransit.ui.components.paragraph
import com.louishsueh.taiwantransit.ui.components.press
import com.louishsueh.taiwantransit.ui.components.rememberIsForeground
import com.louishsueh.taiwantransit.ui.components.reportsHeight
import com.louishsueh.taiwantransit.ui.components.semibold
import com.louishsueh.taiwantransit.ui.etaRed
import com.louishsueh.taiwantransit.ui.map.MapController
import com.louishsueh.taiwantransit.ui.map.MapCornerControls
import com.louishsueh.taiwantransit.ui.map.MapRegion
import com.louishsueh.taiwantransit.ui.map.MapTracking
import com.louishsueh.taiwantransit.util.Fmt
import kotlinx.coroutines.Job
import kotlinx.coroutines.launch

/**
 * 公共自行車：地圖上每個站點上方標示可借車輛、下方標示可還空位（每分鐘自動更新）；點站點以浮動卡片顯示詳情。
 *
 * @param isRoot 作為最下方「YouBike」分頁的根畫面（不顯示返回）
 */
@Composable
fun BikeView(isRoot: Boolean = false) {
    val environment = app
    val location = environment.location
    val navigator = environment.bikeNavigator
    val insets = LocalPageInsets.current
    val dismiss = LocalDismiss.current
    val context = LocalContext.current
    val scope = rememberCoroutineScope()

    val model = remember { BikeModel(scope) }
    val controller = remember { MapController(MapRegion.meters(GeoPoint.taipeiMainStation, BikeCamera.openingSpan)) }
    var focused by remember { mutableStateOf<BikeStation?>(null) }

    /** 站點卡片、導航卡片的高度（定位鈕要移到卡片上方） */
    var cardHeight by remember { mutableStateOf(0.dp) }
    var tripHeight by remember { mutableStateOf(0.dp) }

    /** 上方導航指示的高度（指北針要移到它下面） */
    var bannerHeight by remember { mutableStateOf(0.dp) }

    /** 已經把地圖移到使用者位置（只在第一次打開時做；之後維持使用者自己移動的位置） */
    var centeredOnUser by remember { mutableStateOf(false) }

    /** 搜尋到的地點（地圖上插紅色標記） */
    var searchedPlace by remember { mutableStateOf<PlaceResult?>(null) }

    /** 導航中按了「全程」：地圖顯示整條路線，不跟著使用者 */
    var showsWholeTrip by remember { mutableStateOf(false) }

    /** 長按地圖選的目的地：規劃好後把整段路放進畫面 */
    var fitsTripWhenReady by remember { mutableStateOf(false) }

    /** 長按後查地名（再長按別處就取消） */
    val pinLookup = remember { arrayOfNulls<Job>(1) }

    /** 地圖模式（預設「大眾運輸」，記住上次選的） */
    var mapMode by remember { mutableStateOf(BikeMapMode[AppGroup.appDefaults.string(BikeMapMode.key)]) }

    val phase = navigator.phase
    val isNavigating = navigator.isNavigating
    val navigation = remember(navigator.plan, isNavigating, navigator.legIndex, navigator.destinationStation) { BikeMapNavigation(navigator) }

    // 浮動卡片顯示最新一次載入的資料（地圖移動後會重抓）
    val focusedStation = focused?.let { f -> model.stations.firstOrNull { it.id == f.id } ?: f }

    fun showWholeTrip() {
        val region = BikeMapNavigation(navigator)?.region ?: return
        BikeCamera.fit(controller, region, tripHeight.value)
    }

    /** 地圖跟著使用者移動、依朝向轉動 */
    fun follow() {
        centeredOnUser = true
        showsWholeTrip = false
        BikeCamera.follow(controller, location.effectiveLocation)
    }

    fun endTrip() {
        navigator.stop()
        searchedPlace = null
    }

    /** 長按地圖：先插上標記，查到地名後規劃從目前位置到那裡的路線（導航中不接受長按） */
    fun dropPin(point: GeoPoint) {
        if (navigator.isNavigating) return
        focused = null
        pinLookup[0]?.cancel()
        val pin = PlaceResult(MapPointName.placeholder, "", point)
        searchedPlace = pin
        navigator.stop()
        pinLookup[0] = scope.launch {
            val named = MapPointName.lookup(context, point)
            if (searchedPlace?.id != pin.id || navigator.isNavigating) return@launch
            val place = named ?: pin
            searchedPlace = place
            fitsTripWhenReady = true
            navigator.select(place, location.location)
        }
    }

    /** 打開時用 App 已經取得的位置定位地圖（不必等地圖自己定位） */
    fun centerOnUserOnce() {
        val p = location.location ?: return
        if (centeredOnUser) return
        centeredOnUser = true
        controller.setRegion(MapRegion.meters(p, BikeCamera.openingSpan), animated = false)
    }

    /** 選了搜尋結果：地圖移到那個地點附近（約 1 公里範圍），插上標記，查那附近的即時數量，並規劃騎 YouBike 過去的路線 */
    fun jump(place: PlaceResult) {
        pinLookup[0]?.cancel()
        fitsTripWhenReady = false
        searchedPlace = place
        focused = null
        controller.tracking = MapTracking.none
        controller.setRegion(MapRegion.meters(place.location, BikeCamera.searchSpan), animated = true)
        scope.launch { model.jump(place.location) }
        navigator.select(place, location.location)
    }

    fun refresh() {
        scope.launch { model.fetchAvailability(force = true) }
    }

    PageAppearance({
        model.isNavigating = navigator.isNavigating
        if (navigator.isNavigating) follow()
        centerOnUserOnce()
    }, { model.stop() })
    LaunchedEffect(location.location) { centerOnUserOnce() }
    OnChange(isNavigating) {
        model.isNavigating = isNavigating
        showsWholeTrip = false
        if (isNavigating) follow() else {
            // 導航結束：地圖轉回正北，不再跟著走
            controller.tracking = MapTracking.none
            BikeCamera.limit(controller, false, location.effectiveLocation.lat)
            controller.resetNorth()
        }
    }
    OnChange(phase) {
        if (phase == BikeNavigator.Phase.preview && (navigator.destinationStation != null || fitsTripWhenReady)) showWholeTrip()
        if (phase != BikeNavigator.Phase.planning) fitsTripWhenReady = false
    }
    // 導航中跟著走時不讓地圖縮得太小；使用者拖動地圖（不再跟隨）就解除，按定位鈕重新跟隨時再限制
    OnChange(controller.tracking) {
        if (navigator.isNavigating) BikeCamera.limit(controller, controller.tracking != MapTracking.none, location.effectiveLocation.lat)
    }
    val isForeground = rememberIsForeground()
    PageTask(isForeground) {
        if (!isForeground) return@PageTask
        model.start(location.effectiveLocation)
        model.runAutoRefresh()
    }

    Box(Modifier.fillMaxSize()) {
        // 移動、縮放中不查網路；停下來時先用手機裡的站點更新畫面，開放資料馬上查整個畫面、TDX 停 5 秒後才查附近 1 公里的即時數量
        BikeMapView(
            controller,
            BikeMapContent(
                mapMode, navigation?.visible(model.stations) ?: model.stations,
                // 導航中沒有小圓點，只剩要去的站
                model.isCompact && !isNavigating, focused?.id,
                if (navigator.destinationStation == null) navigator.destination ?: searchedPlace else null, navigation, colors.isDark,
            ),
            BikeMapActions(
                model::cameraChanging, model::cameraSettled, onSelect = { focused = it }, onTapBackground = { focused = null },
                onLongPress = if (isNavigating) null else ::dropPin,
            ),
        )
        val obstruction = if (focused != null) cardHeight else if (phase == BikeNavigator.Phase.idle) 0.dp else tripHeight
        MapCornerControls(controller, bottomObstruction = obstruction, topObstruction = if (isNavigating) bannerHeight else 0.dp, baseMap = mapMode.base)

        // 載入失敗或附近沒有站點時以浮動提示告知
        if (focused == null && phase == BikeNavigator.Phase.idle) BikeNotes(model, environment.settings.tdxConfigured, ::refresh)

        // 導航卡片、站點詳情：浮在地圖上（分頁列上方）
        BottomCard(focusedStation == null && phase != BikeNavigator.Phase.idle, insets.bottom, { tripHeight = it }) {
            when (phase) {
                BikeNavigator.Phase.navigating -> BikeGuidanceCard(
                    navigator, showsWholeTrip,
                    onToggleOverview = {
                        showsWholeTrip = !showsWholeTrip
                        if (showsWholeTrip) showWholeTrip() else follow()
                    },
                    onEnd = ::endTrip,
                )
                BikeNavigator.Phase.arrived -> BikeArrivedCard(navigator.destination?.name.orEmpty(), ::endTrip)
                BikeNavigator.Phase.idle -> Unit
                else -> BikeTripCard(
                    navigator, onStart = { navigator.start(location) }, onOverview = ::showWholeTrip,
                    onRetry = { navigator.retry(location.location) }, onClose = { navigator.stop() },
                )
            }
        }
        var lastStation by remember { mutableStateOf<BikeStation?>(null) }
        if (focusedStation != null) lastStation = focusedStation
        BottomCard(focusedStation != null, insets.bottom, { cardHeight = it }) {
            lastStation?.let { station ->
                BikeStationCard(
                    station, location.location?.distance(station.location),
                    onWalk = if (isNavigating) null else ({
                        focused = null
                        navigator.walk(station, location.location)
                    }),
                    onClose = { focused = null },
                )
            }
        }

        if (isNavigating) {
            BikeGuidanceBanner(navigator, Modifier.padding(top = insets.top).reportsHeight { bannerHeight = it }.padding(top = 6.dp, start = 12.dp, end = 12.dp))
        } else {
            BikeHeader(
                isRoot, model.isLoading, mapMode, near = { model.center ?: location.effectiveLocation }, onBack = dismiss, onSelect = ::jump,
                onClear = {
                    searchedPlace = null
                    navigator.stop()
                },
                onMode = {
                    mapMode = it
                    AppGroup.appDefaults.set(BikeMapMode.key, it.name)
                },
                onRefresh = ::refresh,
            )
        }
    }
}

/** 上方的搜尋框與按鈕（導航中改成顯示指示） */
@Composable
private fun BoxScope.BikeHeader(
    isRoot: Boolean, isLoading: Boolean, mode: BikeMapMode, near: () -> GeoPoint, onBack: () -> Unit, onSelect: (PlaceResult) -> Unit, onClear: () -> Unit,
    onMode: (BikeMapMode) -> Unit, onRefresh: () -> Unit,
) = Row(
    Modifier.align(Alignment.TopCenter).fillMaxWidth().padding(top = LocalPageInsets.current.top + 6.dp, start = 14.dp, end = 14.dp),
    horizontalArrangement = Arrangement.spacedBy(8.dp),
) {
    if (isRoot) Spacer(Modifier.size(40.dp)) else CircleIconButton("chevron.left", "返回", onClick = onBack)
    // 地點搜尋：輸入地名、捷運站、店家、景點，選了就跳到那附近
    PlaceSearchField(near, onSelect, Modifier.weight(1f), onClear = onClear)
    // 地圖模式：大眾運輸（預設）／標準／衛星
    var isOpen by remember { mutableStateOf(false) }
    Box {
        CircleIconButton(mode.icon, "地圖模式：${mode.title}", Modifier.testTag("bike.mapMode")) { isOpen = true }
        AppMenu(isOpen, { isOpen = false }) {
            for (m in BikeMapMode.entries) MenuItem(m.title, m.icon, isSelected = m == mode) { onMode(m) }
        }
    }
    Box(
        Modifier
            .press(!isLoading, onClick = onRefresh)
            .size(40.dp)
            .background(Color.Black.copy(alpha = 0.45f), CircleShape)
            .testTag("bike.refresh")
            .semantics { contentDescription = "重新整理" },
        contentAlignment = Alignment.Center,
    ) {
        if (isLoading) Spinner(color = Color.White) else Symbol("arrow.clockwise", 17, weight = FontWeight.SemiBold, tint = Color.White)
    }
}

/** 浮在地圖下方（分頁列上方）的提示 */
@Composable
private fun BoxScope.BikeNotes(model: BikeModel, tdxConfigured: Boolean, onRetry: () -> Unit) {
    val error = model.error
    when {
        model.isPreparingStations -> FloatingNote {
            Row(horizontalArrangement = Arrangement.spacedBy(10.dp), verticalAlignment = Alignment.CenterVertically) {
                Spinner()
                Text("第一次使用：正在下載全部站點位置，之後移動地圖就不必再上網查站點。", color = colors.secondaryLabel, style = TextStyles.footnote.paragraph)
            }
        }
        error != null && model.stations.isEmpty() -> FloatingNote {
            Row(horizontalArrangement = Arrangement.spacedBy(8.dp), verticalAlignment = Alignment.CenterVertically) {
                Symbol("exclamationmark.triangle", 13, tint = colors.secondaryLabel)
                Text(error, Modifier.weight(1f), color = colors.secondaryLabel, style = TextStyles.footnote.paragraph)
                TextButton("重試", style = TextStyles.footnote.semibold, onClick = onRetry)
            }
        }
        model.stations.isEmpty() && !model.isLoading && model.lastAttempt != null -> FloatingNote {
            Row(horizontalArrangement = Arrangement.spacedBy(8.dp), verticalAlignment = Alignment.CenterVertically) {
                Symbol("bicycle", 13, tint = colors.label)
                Text("附近沒有公共自行車站", color = colors.label, style = TextStyles.footnote)
            }
            if (!tdxConfigured) {
                Text(
                    "免金鑰模式只涵蓋臺北市 YouBike；設定 TDX 金鑰可查詢全台。", Modifier.padding(top = 4.dp),
                    color = colors.secondaryLabel, style = TextStyles.caption.paragraph,
                )
            }
        }
    }
}

@Composable
private fun BoxScope.FloatingNote(content: @Composable () -> Unit) = Column(
    Modifier
        .align(Alignment.BottomCenter)
        .padding(start = 12.dp, end = 12.dp, bottom = LocalPageInsets.current.bottom + 10.dp)
        .fillMaxWidth()
        .background(colors.material, RoundedCornerShape(16.dp), SoftShadow(10.dp, 3.dp, 0.12f))
        .blocksTouches()
        .padding(14.dp),
) { content() }

/**
 * 點地圖上的站點時，浮在地圖上的站點詳情卡片。
 *
 * @param distance 與目前位置的距離（未取得定位時不顯示）
 * @param onWalk 「步行前往」；已經在導航時是 null（不顯示按鈕）
 */
@Composable
private fun BikeStationCard(station: BikeStation, distance: Double?, onWalk: (() -> Unit)?, onClose: () -> Unit) = FloatingCard(Modifier.testTag("bike.card")) {
    val isKnown = station.isAvailabilityKnown
    Row(horizontalArrangement = Arrangement.spacedBy(10.dp)) {
        Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(4.dp)) {
            Text(station.name, color = colors.label, style = TextStyles.headline.paragraph, maxLines = 2, overflow = TextOverflow.Ellipsis)
            Row(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                Text(station.systemName, color = colors.secondaryLabel, style = TextStyles.caption)
                if (distance != null) Text("・${Fmt.distance(distance)}", color = colors.secondaryLabel, style = TextStyles.caption)
                if (!station.isActive) Text("暫停營運", color = etaRed, style = TextStyles.caption.semibold)
            }
        }
        CardCloseButton("bike.card.close", onClose)
    }

    Row(Modifier.height(IntrinsicSize.Min), horizontalArrangement = Arrangement.spacedBy(10.dp)) {
        val general = station.generalBikes
        val electric = station.electricBikes
        Stat(
            "可借車輛", if (isKnown) "${station.availableBikes}" else "—",
            if (isKnown && general != null && electric != null) "一般 $general・電輔 $electric" else null,
            if (isKnown) BikeMarker.color(station.availableBikes, station.isActive, colors.isDark) else colors.secondaryLabel,
        )
        Stat(
            "可還空位", if (isKnown) "${station.emptyDocks}" else "—", station.capacity?.let { "共 $it 位" },
            if (!isKnown) colors.secondaryLabel else if (station.emptyDocks == 0) etaRed else colors.label,
        )
    }

    if (station.address.isNotEmpty()) {
        Row(Modifier.heightIn(min = 17.dp), horizontalArrangement = Arrangement.spacedBy(8.dp), verticalAlignment = Alignment.CenterVertically) {
            Symbol("mappin.and.ellipse", 13, tint = colors.secondaryLabel)
            Text(station.address, color = colors.secondaryLabel, style = TextStyles.footnote.paragraph, maxLines = 2, overflow = TextOverflow.Ellipsis)
        }
    }

    val updatedAt = station.updatedAt
    if (!isKnown || updatedAt != null || onWalk != null) {
        Row(verticalAlignment = Alignment.CenterVertically) {
            if (!isKnown) {
                Text("數量暫時查不到", color = colors.orange, style = TextStyles.caption)
            } else if (updatedAt != null) {
                Text("資料時間 ${Fmt.time(updatedAt)}", color = colors.tertiaryLabel, style = TextStyles.caption.monospacedDigit)
            }
            Spacer(Modifier.weight(1f))
            if (onWalk != null) ProminentButton("步行前往", "figure.walk", Modifier.height(34.7.dp).testTag("bike.card.walk"), small = true, onClick = onWalk)
        }
    }
}

@Composable
private fun RowScope.Stat(label: String, value: String, detail: String?, color: Color) = Column(
    Modifier
        .weight(1f)
        .fillMaxHeight()
        .background(colors.secondaryBackground, RoundedCornerShape(12.dp))
        .semantics(mergeDescendants = true) {}
        .padding(start = 12.dp, end = 12.dp, top = 10.dp, bottom = 10.7.dp),
    verticalArrangement = Arrangement.spacedBy(2.dp),
) {
    Text(label, color = colors.secondaryLabel, style = TextStyles.caption)
    Text(value, Modifier.offset(y = 1.dp), color = color, style = TextStyles.fixed(30, FontWeight.SemiBold, 36).monospacedDigit)
    if (detail != null) Text(detail, Modifier.offset(y = (-1.7).dp), color = colors.secondaryLabel, style = TextStyles.caption2)
}
