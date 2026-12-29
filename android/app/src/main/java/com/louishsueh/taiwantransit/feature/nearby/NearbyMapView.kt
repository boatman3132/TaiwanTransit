package com.louishsueh.taiwantransit.feature.nearby

import android.content.Context
import android.content.Intent
import android.net.Uri
import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxScope
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.KeyboardActions
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.SideEffect
import androidx.compose.runtime.Stable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.focus.onFocusChanged
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Rect
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.toArgb
import androidx.compose.ui.layout.onSizeChanged
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.LocalFocusManager
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import com.louishsueh.taiwantransit.core.Destination
import com.louishsueh.taiwantransit.core.app
import com.louishsueh.taiwantransit.model.GeoPoint
import com.louishsueh.taiwantransit.model.NearbyStation
import com.louishsueh.taiwantransit.net.userMessage
import com.louishsueh.taiwantransit.provider.BusProviders
import com.louishsueh.taiwantransit.ui.colors
import com.louishsueh.taiwantransit.ui.components.AppConfirmation
import com.louishsueh.taiwantransit.ui.components.CircleIconButton
import com.louishsueh.taiwantransit.ui.components.DialogButton
import com.louishsueh.taiwantransit.ui.components.Divider
import com.louishsueh.taiwantransit.ui.components.LocalDismiss
import com.louishsueh.taiwantransit.ui.components.LocalPageInsets
import com.louishsueh.taiwantransit.ui.components.PageTask
import com.louishsueh.taiwantransit.ui.components.PlaceResult
import com.louishsueh.taiwantransit.ui.components.PlaceSearch
import com.louishsueh.taiwantransit.ui.components.PlainTextField
import com.louishsueh.taiwantransit.ui.components.SoftShadow
import com.louishsueh.taiwantransit.ui.components.Symbol
import com.louishsueh.taiwantransit.ui.components.TabBarOverMap
import com.louishsueh.taiwantransit.ui.components.Text
import com.louishsueh.taiwantransit.ui.components.TextButton
import com.louishsueh.taiwantransit.ui.components.TextStyles
import com.louishsueh.taiwantransit.ui.components.background
import com.louishsueh.taiwantransit.ui.components.medium
import com.louishsueh.taiwantransit.ui.components.paragraph
import com.louishsueh.taiwantransit.ui.components.press
import com.louishsueh.taiwantransit.ui.components.semibold
import com.louishsueh.taiwantransit.ui.map.BaseMap
import com.louishsueh.taiwantransit.ui.map.MapAttribution
import com.louishsueh.taiwantransit.ui.map.MapBalloon
import com.louishsueh.taiwantransit.ui.map.MapCanvas
import com.louishsueh.taiwantransit.ui.map.MapCompass
import com.louishsueh.taiwantransit.ui.map.MapControlStyle
import com.louishsueh.taiwantransit.ui.map.MapController
import com.louishsueh.taiwantransit.ui.map.MapFont
import com.louishsueh.taiwantransit.ui.map.MapText
import com.louishsueh.taiwantransit.ui.map.MapImage
import com.louishsueh.taiwantransit.ui.map.MapInsets
import com.louishsueh.taiwantransit.ui.map.MapLevel
import com.louishsueh.taiwantransit.ui.map.MapLine
import com.louishsueh.taiwantransit.ui.map.MapLineStyle
import com.louishsueh.taiwantransit.ui.map.MapLines
import com.louishsueh.taiwantransit.ui.map.MapLocationButton
import com.louishsueh.taiwantransit.ui.map.MapMarker
import com.louishsueh.taiwantransit.ui.map.MapRegion
import com.louishsueh.taiwantransit.ui.map.MapUserLocation
import com.louishsueh.taiwantransit.ui.map.MetroBadgeLayout
import com.louishsueh.taiwantransit.ui.map.MetroBadgeSize
import com.louishsueh.taiwantransit.ui.map.StationNameLayout
import com.louishsueh.taiwantransit.ui.map.StationNameStyle
import com.louishsueh.taiwantransit.ui.map.TransitMapLayers
import com.louishsueh.taiwantransit.ui.map.TransitStationMark
import com.louishsueh.taiwantransit.ui.map.drawSymbol
import com.louishsueh.taiwantransit.ui.map.fillPaint
import com.louishsueh.taiwantransit.ui.map.plus
import com.louishsueh.taiwantransit.ui.map.rectAround
import com.louishsueh.taiwantransit.ui.map.strokePaint
import com.louishsueh.taiwantransit.ui.systemColors
import com.louishsueh.taiwantransit.ui.theme
import com.louishsueh.taiwantransit.util.timeIntervalSince
import java.time.Instant
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

@Stable
class NearbyMapModel(private val fetch: suspend (GeoPoint) -> List<NearbyStation> = { BusProviders.default.nearbyStations(it, DirectBusRoutes.loadRadius) }) {
    var stations by mutableStateOf<List<NearbyStation>>(emptyList())
        private set
    var isLoading by mutableStateOf(false)
        private set
    var error by mutableStateOf<String?>(null)
        private set
    var center by mutableStateOf<GeoPoint?>(null)
        private set
    private var generation = 0

    suspend fun load(around: GeoPoint, force: Boolean = false) {
        val c = center
        if (!force && c != null && c.distance(around) < 120 && stations.isNotEmpty()) return
        center = around
        // 只採用最後一次請求的結果：較早發出（例如打開時預設的臺北車站範圍）但較晚回來的結果不能蓋掉使用者附近的站牌
        generation += 1
        val current = generation
        isLoading = true
        try {
            val result = fetch(around)
            if (current != generation) return
            stations = result
            error = null
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            if (current == generation) error = e.userMessage
        } finally {
            if (current == generation) isLoading = false
        }
    }
}

/** 打開時的範圍（公尺）：以使用者為中心，看得到附近站牌（站牌抓 500 公尺內） */
private const val OPENING_SPAN = 1_000.0

/** 地圖上方被搜尋列蓋住的部分（狀態列以外）：使用者的位置放在剩下範圍的中間 */
private const val TOP_PADDING = 142f

/**
 * 站牌地圖：附近站牌、搜尋地點、規劃路線到目的地、選起訖站查直達公車。
 * 每個站位的站名直接標在地圖上（像捷運圖的站名：文字加描邊，不用方塊）；
 * 站名依螢幕位置自動放在站點的上下左右，盡量不互相遮住，所有站名都會顯示。
 */
@Composable
fun NearbyMapView() {
    val environment = app
    val location = environment.location
    val insets = LocalPageInsets.current
    val dismiss = LocalDismiss.current
    val focus = LocalFocusManager.current
    val scope = rememberCoroutineScope()
    val context = LocalContext.current

    val model = remember { NearbyMapModel() }
    val controller = remember { MapController(MapRegion.meters(GeoPoint.taipeiMainStation, OPENING_SPAN)) }
    /** 打開地圖的時間：定位晚到時，只在剛打開的幾秒內自動移過去，避免打斷使用者自己移動地圖 */
    val openedAt = remember { Instant.now() }
    /** 已經以使用者位置為中心（打開時定位還沒到，等定位到了再移過去，只做一次） */
    var centeredOnUser by remember { mutableStateOf(false) }
    var searchText by remember { mutableStateOf("") }
    var searchResults by remember { mutableStateOf<List<PlaceResult>>(emptyList()) }
    var destination by remember { mutableStateOf<PlaceResult?>(null) }
    var showDirections by remember { mutableStateOf(false) }
    var searchFocused by remember { mutableStateOf(false) }
    /** 「起訖站」選站中（null＝平常模式，點站牌看到站時間） */
    var stopPair by remember { mutableStateOf<StopPairSelection?>(null) }
    /** 選站面板的高度（px） */
    var stopPairHeight by remember { mutableIntStateOf(0) }
    val panelHeight = if (stopPair == null) 0f else with(LocalDensity.current) { stopPairHeight.toDp().value }

    fun region(around: GeoPoint) = MapRegion.meters(around, OPENING_SPAN)

    /** 以使用者位置為中心，載入使用者附近的站牌 */
    fun centerOnUser(animated: Boolean) {
        val user = location.location ?: return
        centeredOnUser = true
        controller.setRegion(region(user), animated, MapInsets(top = TOP_PADDING))
        scope.launch { model.load(user, force = true) }
    }

    suspend fun runSearch() {
        val q = searchText.trim()
        if (q.isEmpty()) return
        searchResults = PlaceSearch.search(q, model.center ?: location.effectiveLocation)
    }

    fun select(place: PlaceResult) {
        destination = place
        searchText = place.name
        searchResults = emptyList()
        focus.clearFocus()
        controller.setRegion(MapRegion.meters(GeoPoint(place.location.lat - 0.002, place.location.lon), 1_200.0), animated = true, MapInsets(top = TOP_PADDING))
        scope.launch { model.load(place.location, force = true) }
    }

    fun clearDestination() {
        searchText = ""
        searchResults = emptyList()
        destination = null
    }

    fun searchStopPair() {
        val (from, to) = stopPair?.pair ?: return
        environment.router.push(Destination.StopPair(from, to))
    }

    /** 點站牌：平常打開到站時間；選起訖站時放進起點或終點，兩站都選好就查詢 */
    fun tap(station: NearbyStation) {
        val picked = stopPair?.pick(station) ?: return environment.router.push(Destination.Station(station))
        stopPair = picked
        if (picked.pair != null && picked.note == null) searchStopPair()
    }

    LaunchedEffect(Unit) {
        controller.followPadding = MapInsets(top = TOP_PADDING)
        location.start()
        // 已經知道使用者在哪：直接以使用者為中心；定位還沒到：先顯示預設位置附近的站牌
        if (location.location != null) {
            centerOnUser(animated = false)
        } else {
            controller.setRegion(region(GeoPoint.taipeiMainStation), animated = false, MapInsets(top = TOP_PADDING))
            model.load(location.effectiveLocation)
        }
    }
    LaunchedEffect(location.location) {
        // 打開時還沒定位到：定位一到就移到使用者這裡（只做一次，且使用者還沒搜尋地點）
        if (centeredOnUser || destination != null || Instant.now().timeIntervalSince(openedAt) >= 8) return@LaunchedEffect
        centerOnUser(animated = true)
    }
    LaunchedEffect(searchText) {
        if (!searchFocused || searchText.trim().length < 2) return@LaunchedEffect
        delay(350)
        runSearch()
    }

    Box(Modifier.fillMaxSize()) {
        NearbyMapCanvas(
            controller,
            NearbyMapContent(
                stopPair?.shown(model.stations) ?: model.stations, destination, location.location, colors.isDark,
                insets.top.value + 88, insets.resting.value + 17 + panelHeight, stopPair,
            ),
            onSelect = ::tap,
            onSettle = { center -> scope.launch { model.load(center) } },
        )
        MapCompass(controller, Modifier.align(Alignment.TopEnd).padding(top = insets.top + 66.dp, end = 15.dp))
        BottomBar(
            controller, model, destination != null, settingsConfigured = environment.settings.tdxConfigured,
            onDirections = { showDirections = true },
            onRetry = { scope.launch { model.load(model.center ?: location.effectiveLocation, force = true) } },
            onStopPair = {
                focus.clearFocus()
                stopPair = StopPairSelection()
            },
            panel = stopPair?.let { selection ->
                {
                    StopPairPanel(
                        selection, { stopPair = it }, onSearch = ::searchStopPair, onClose = { stopPair = null },
                        Modifier.padding(top = 8.dp).onSizeChanged { stopPairHeight = it.height },
                    )
                }
            },
        )

        Row(Modifier.fillMaxWidth().padding(top = insets.top + 6.dp, start = 12.dp, end = 12.dp), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            CircleIconButton("chevron.left", "返回", size = 46, onClick = dismiss)
            Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                SearchBar(
                    searchText, { searchText = it }, hasDestination = destination != null,
                    onFocus = { searchFocused = it }, onSubmit = { scope.launch { runSearch() } }, onClear = ::clearDestination, onDirections = { showDirections = true },
                )
                if (searchFocused && searchResults.isNotEmpty()) SearchResults(searchResults.take(6), ::select)
            }
        }
    }

    AppConfirmation(
        showDirections && destination != null, "規劃路線到目的地",
        listOf(
            DialogButton("Google 地圖（大眾運輸）") { destination?.let { MapApps.openGoogleMaps(context, it.location) } },
            DialogButton("其他地圖 App") { destination?.let { MapApps.openOther(context, it.name, it.location) } },
            DialogButton("清除目的地", DialogButton.Style.destructive) { clearDestination() },
        ),
        onDismiss = { showDirections = false }, atBottom = true,
    )
}

/** 用手機上的地圖 App 規劃路線 */
private object MapApps {
    fun openGoogleMaps(context: Context, to: GeoPoint) =
        open(context, Intent(Intent.ACTION_VIEW, Uri.parse("https://www.google.com/maps/dir/?api=1&destination=${to.lat},${to.lon}&travelmode=transit")))

    fun openOther(context: Context, name: String, to: GeoPoint) =
        open(context, Intent.createChooser(Intent(Intent.ACTION_VIEW, Uri.parse("geo:${to.lat},${to.lon}?q=${to.lat},${to.lon}(${Uri.encode(name)})")), "用其他地圖打開"))

    private fun open(context: Context, intent: Intent) {
        runCatching { context.startActivity(intent.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)) }
    }
}

// MARK: 搜尋列、下方按鈕

@Composable
private fun SearchBar(
    text: String, onChange: (String) -> Unit, hasDestination: Boolean, onFocus: (Boolean) -> Unit, onSubmit: () -> Unit, onClear: () -> Unit, onDirections: () -> Unit,
) = Row(
    Modifier
        .fillMaxWidth()
        .height(46.dp)
        .background(colors.material, RoundedCornerShape(12.dp), SoftShadow(6.dp, 2.dp, 0.12f))
        .padding(horizontal = 12.dp),
    horizontalArrangement = Arrangement.spacedBy(8.dp), verticalAlignment = Alignment.CenterVertically,
) {
    Symbol(if (hasDestination) "flag.fill" else "magnifyingglass", 17, tint = if (hasDestination) colors.red else colors.secondaryLabel)
    PlainTextField(
        text, onChange, "搜尋地點、地標", Modifier.weight(1f).onFocusChanged { onFocus(it.isFocused) },
        keyboardOptions = KeyboardOptions(imeAction = ImeAction.Search), keyboardActions = KeyboardActions(onSearch = { onSubmit() }),
    )
    if (text.isNotEmpty()) {
        Symbol("xmark", 17, Modifier.press(onClick = onClear).semantics { contentDescription = "清除搜尋" }, tint = theme.accent.copy(alpha = 0.5f))
    }
    if (hasDestination) {
        Box(Modifier.width((1 / LocalDensity.current.density).dp).height(22.dp).background(colors.divider))
        Symbol("arrow.triangle.turn.up.right.diamond", 17, Modifier.press(onClick = onDirections).semantics { contentDescription = "規劃路線" }, tint = theme.accent)
    }
}

@Composable
private fun SearchResults(places: List<PlaceResult>, onSelect: (PlaceResult) -> Unit) = Column(
    Modifier.fillMaxWidth().clip(RoundedCornerShape(12.dp)).background(colors.material),
) {
    for (place in places) {
        Column(Modifier.fillMaxWidth().press { onSelect(place) }.padding(horizontal = 14.dp, vertical = 9.dp), verticalArrangement = Arrangement.spacedBy(2.dp)) {
            Text(place.name, color = colors.label, style = TextStyles.subheadline.medium.paragraph)
            if (place.address.isNotEmpty()) {
                Text(place.address, color = colors.secondaryLabel, style = TextStyles.caption, maxLines = 1, overflow = TextOverflow.Ellipsis)
            }
        }
        Divider()
    }
}

/** 定位鈕、規劃路線；出錯或附近沒有站牌時才顯示說明。圖資來源在左下角，下方有按鈕、說明時移到它們上面，不會被蓋住 */
@Composable
private fun BoxScope.BottomBar(
    controller: MapController, model: NearbyMapModel, hasDestination: Boolean, settingsConfigured: Boolean, onDirections: () -> Unit, onRetry: () -> Unit,
    onStopPair: () -> Unit, panel: (@Composable () -> Unit)?,
) {
    val bottom = LocalPageInsets.current.bottom
    var covered by remember { mutableIntStateOf(0) }
    val content = with(LocalDensity.current) { covered.toDp() }
    // 左下角有「起訖站」按鈕時，圖資來源移到按鈕上面
    val above = if (panel == null) content + MapControlStyle.buttonSize + 12.dp else content + 4.dp
    MapAttribution(Modifier.align(Alignment.BottomStart).padding(bottom = bottom + above + 4.dp, start = 10.dp))
    Column(Modifier.align(Alignment.BottomCenter).fillMaxWidth().padding(start = 16.dp, end = 16.dp, bottom = bottom + 12.dp), horizontalAlignment = Alignment.CenterHorizontally) {
        Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
            if (panel == null) StopPairButton(onStopPair)
            Spacer(Modifier.weight(1f))
            MapLocationButton(controller, isRaised = true)
        }
        Column(Modifier.onSizeChanged { covered = it.height }, horizontalAlignment = Alignment.CenterHorizontally) {
            BottomContent(model, hasDestination, settingsConfigured, onDirections, onRetry)
            panel?.invoke()
        }
    }
}

/** 進入選站模式 */
@Composable
private fun StopPairButton(onClick: () -> Unit) = Row(
    Modifier
        .testTag("nearby.stopPair")
        .press(label = "選起點和終點，查直達的公車", onClick = onClick)
        .heightIn(min = MapControlStyle.buttonSize)
        .background(colors.material, CircleShape, SoftShadow(4.dp, 1.dp, 0.12f))
        .padding(horizontal = 16.dp),
    horizontalArrangement = Arrangement.spacedBy(8.dp), verticalAlignment = Alignment.CenterVertically,
) {
    Symbol("arrow.left.arrow.right", 15, weight = FontWeight.SemiBold, tint = theme.accent)
    Text("起訖站", color = theme.accent, style = TextStyles.subheadline.semibold)
}

@Composable
private fun BottomContent(model: NearbyMapModel, hasDestination: Boolean, settingsConfigured: Boolean, onDirections: () -> Unit, onRetry: () -> Unit) {
    if (hasDestination) {
        Row(
            Modifier.padding(top = 8.dp).press(onClick = onDirections).background(theme.accent, CircleShape, SoftShadow(3.dp, 0.dp, 0.33f)).padding(horizontal = 16.dp, vertical = 10.dp),
            horizontalArrangement = Arrangement.spacedBy(8.dp), verticalAlignment = Alignment.CenterVertically,
        ) {
            Symbol("arrow.triangle.turn.up.right.diamond.fill", 15, weight = FontWeight.SemiBold, tint = Color.White)
            Text("規劃路線到目的地", color = Color.White, style = TextStyles.subheadline.semibold)
        }
    }
    val problem = when {
        model.stations.isNotEmpty() || model.isLoading -> null
        model.error != null -> model.error
        model.center == null -> null
        settingsConfigured -> "附近 500 公尺內沒有站牌，移動地圖查看其他地方"
        else -> "附近沒有站牌（免金鑰模式只涵蓋臺北市聯營公車）"
    }
    AnimatedVisibility(problem != null, enter = fadeIn(), exit = fadeOut()) {
        Row(
            Modifier
                .padding(top = 8.dp)
                .background(colors.material, CircleShape, SoftShadow(6.dp, 2.dp, 0.15f))
                .padding(horizontal = 14.dp, vertical = 8.dp),
            horizontalArrangement = Arrangement.spacedBy(10.dp), verticalAlignment = Alignment.CenterVertically,
        ) {
            Text(problem.orEmpty(), Modifier.weight(1f, fill = false), color = colors.secondaryLabel, style = TextStyles.caption.paragraph, maxLines = 2, overflow = TextOverflow.Ellipsis)
            TextButton("重試", style = TextStyles.caption.semibold, onClick = onRetry)
        }
    }
}

// MARK: 地圖

private data class NearbyMapContent(
    val stations: List<NearbyStation>,
    val destination: PlaceResult?,
    /** 目前位置（站名避開藍點） */
    val user: GeoPoint?,
    val dark: Boolean,
    /** 上方搜尋列、下方分頁列蓋住的高度（站名避開這些區域） */
    val topCovered: Float,
    val bottomCovered: Float,
    /** 選起訖站中：選好的站改畫綠色「起」、紅色「迄」 */
    val stopPair: StopPairSelection? = null,
)

@Composable
private fun NearbyMapCanvas(controller: MapController, content: NearbyMapContent, onSelect: (NearbyStation) -> Unit, onSettle: (GeoPoint) -> Unit) {
    val coordinator = remember { NearbyMapCoordinator(controller) }
    val select by rememberUpdatedState(onSelect)
    val settle by rememberUpdatedState(onSettle)
    MapCanvas(controller, BaseMap.standard)
    TabBarOverMap()
    MapUserLocation(controller)
    SideEffect {
        coordinator.onSelect = { select(it) }
        coordinator.onSettle = { settle(it) }
        coordinator.apply(content)
    }
    PageTask {
        withContext(Dispatchers.Default) {
            TransitMapLayers.prepare()
            NearbyTransitLayer.lines.json
        }
        coordinator.showTransit()
    }
}

/** 疊在附近站牌地圖上的捷運、臺鐵路網（App 內建路網，跟 YouBike 地圖同一份資料）。地圖縮得很小（範圍超過 `maxSpan`）時不畫。 */
private object NearbyTransitLayer {
    /** 地圖範圍（緯度跨度）超過這個值就不畫路網 */
    const val maxSpan = 0.25

    val lines: MapLines by lazy {
        val tra = TransitMapLayers.plainTRALines
        MapLines(tra + TransitMapLayers.metroLines.lines.map { MapLine(it.points, it.color, 4f) })
    }

    /** 畫面範圍往外擴一倍以內的車站（拖曳時邊緣也有站） */
    fun marks(region: MapRegion): List<TransitStationMark> {
        if (region.latitudeDelta > maxSpan) return emptyList()
        val area = MapRegion(region.center, region.latitudeDelta * 2, region.longitudeDelta * 2)
        return TransitStationMark.all.filter { area.contains(it.point) }
    }
}

private class NearbyMapCoordinator(private val controller: MapController) {
    var onSelect: (NearbyStation) -> Unit = {}
    var onSettle: (GeoPoint) -> Unit = {}
    private var content = NearbyMapContent(emptyList(), null, null, false, 150f, 100f)
    private var showsTransit = false
    private var linesVisible = false

    init {
        controller.onCameraIdle = {
            layout()
            onSettle(region.center)
        }
        controller.onTap = ::tapped
    }

    /** 沒被搜尋列、分頁列蓋住的範圍 */
    private val region: MapRegion get() = controller.camera.region(controller.insets + MapInsets(top = TOP_PADDING))

    fun showTransit() {
        if (showsTransit) return
        showsTransit = true
        layout()
    }

    fun apply(new: NearbyMapContent) {
        val old = content
        if (new == old) return
        content = new
        if (new.destination != old.destination || new.dark != old.dark) {
            val d = new.destination
            controller.setMarkers(
                "nearby.destination", MapLevel.bus,
                if (d == null) emptyList() else MapBalloon.markers("destination", d.location, d.name, "flag.fill", systemColors(new.dark).red, new.dark),
            )
        }
        val moved = old.user != new.user && (old.user == null || new.user == null || old.user.distance(new.user) > 5)
        if (new.stations !== old.stations || new.dark != old.dark || new.topCovered != old.topCovered ||
            new.bottomCovered != old.bottomCovered || new.stopPair != old.stopPair || moved
        ) layout()
    }

    /** 依目前畫面上各站位的位置重新安排標籤（近的站位優先選位置） */
    private fun layout() {
        val camera = controller.camera
        val size = camera.size
        val look = if (content.dark) StationNameStyle.Look.dark else StationNameStyle.Look.light
        val stations = content.stations.distinctBy { it.id }.sortedBy { it.distance }
        val items = stations.map { NearbyLabelLayout.Item(it.id, camera.project(it.location), NearbyLabelLayout.labelSize(it)) }
        // 避開：上方搜尋列、下方分頁列、目前位置的藍點；也盡量不要超出畫面
        val obstacles = arrayListOf(Rect(0f, 0f, size.width, content.topCovered), Rect(0f, size.height - content.bottomCovered, size.width, size.height))
        content.user?.let { obstacles += rectAround(camera.project(it), Size(28f, 28f)) }
        if (showsTransit) obstacles += layoutTransit(items.map { rectAround(it.point, Size(NearbyLabelLayout.pinSize, NearbyLabelLayout.pinSize)) }, look)

        val sides = NearbyLabelLayout.place(items, camera.bounds, obstacles)
        controller.setMarkers("nearby.pins", MapLevel.busStop, stations.map {
            val role = content.stopPair?.role(it)
            val prefix = role?.let { r -> "${r.title}，" }.orEmpty()
            MapMarker(it.id, it.location, NearbyPin.image(role), label = "$prefix${it.name}，${it.signCount} 個站牌，${it.stops.size} 條路線")
        })
        controller.setMarkers(
            "nearby.names", MapLevel.busStopName,
            stations.mapIndexed { i, s ->
                MapMarker(s.id, s.location, StationNameStyle.image(s.name, look), NearbyLabelLayout.offset(sides[s.id] ?: NearbyLabelLayout.Side.top, items[i].size))
            },
        )
    }

    /** 捷運、臺鐵：同 YouBike 地圖的規則挑出不重疊的站名，並避開公車站點圖示。回傳車站與站名佔的範圍 */
    private fun layoutTransit(pins: List<Rect>, look: StationNameStyle.Look): List<Rect> {
        val camera = controller.camera
        val region = region
        val isVisible = region.latitudeDelta <= NearbyTransitLayer.maxSpan
        if (isVisible != linesVisible) {
            linesVisible = isVisible
            if (isVisible) controller.setLines("nearby.lines", 10, NearbyTransitLayer.lines, MapLineStyle(alpha = 0.85f)) else controller.remove("nearby.lines")
        }
        val all = NearbyTransitLayer.marks(region)
        val spots = all.mapNotNull { m -> m.badge?.let { MetroBadgeLayout.Spot(m.id, camera.project(m.point), it) } }
        val badges = MetroBadgeLayout.place(spots, MetroBadgeSize.small, pins)
        val marks = all.map { if (it.badge == null) it else it.copy(badgeHeight = badges[it.id]?.rect?.height ?: it.size) }
        val shown = StationNameLayout.place(marks.filter { it.showsName }.map { it.nameCandidate }, region, avoiding = pins, project = camera::project)
        controller.setMarkers(
            "nearby.marks", MapLevel.badge,
            all.filter { it.badge == null }.map { MapMarker(it.id, it.point, it.dotImage, label = it.name) } + MetroBadgeLayout.markers(badges, all.mapNotNull { it.badgeItem }),
        )
        controller.setMarkers(
            "nearby.markNames", MapLevel.name,
            shown.map { MapMarker(it.id, it.point, StationNameStyle.image(it.name, look), Offset(0f, StationNameStyle.centerOffset(it.name, it.dotSize)), label = it.name) },
        )
        // 公車站名避開車站圓點與顯示出來的站名
        val named = shown.mapTo(HashSet()) { it.id }
        return marks.flatMap { m ->
            val p = camera.project(m.point)
            listOfNotNull(rectAround(p, Size(m.markerHeight, m.markerHeight)), if (m.id in named) StationNameStyle.rect(m.name, m.markerHeight, p) else null)
        }
    }

    /** 只有站點圖示可以點（圖示中心 22 內最近的一個） */
    private fun tapped(at: Offset) {
        val camera = controller.camera
        content.stations.map { it to (camera.project(it.location) - at).getDistance() }.filter { it.second <= 22 }.minByOrNull { it.second }?.let { onSelect(it.first) }
    }
}

/** 站位圖示：深灰圓底、白框、公車；選為起點、終點時改成大一點的綠色「起」、紅色「迄」 */
private object NearbyPin {
    fun image(role: StopPairSelection.Role?): MapImage = when (role) {
        null -> plain
        StopPairSelection.Role.from -> from
        StopPairSelection.Role.to -> to
    }

    private val from by lazy { badge(StopPairSelection.Role.from) }
    private val to by lazy { badge(StopPairSelection.Role.to) }

    private fun badge(role: StopPairSelection.Role): MapImage {
        val scale = 1.25f
        val margin = 4f
        val side = NearbyLabelLayout.pinSize * scale + margin * 2
        return MapImage("nearby.pin.${role.name}", Size(side, side)) { canvas ->
            val c = side / 2
            val r = NearbyLabelLayout.pinSize * scale / 2
            canvas.drawCircle(c, c, r, fillPaint(Color.White).apply { setShadowLayer(2f, 0f, 1f, Color.Black.copy(alpha = 0.25f).toArgb()) })
            canvas.drawCircle(c, c, r - scale, fillPaint(role.color))
            canvas.drawCircle(c, c, r - scale, strokePaint(Color.White, 2 * scale))
            val font = MapFont(11f * scale, 700)
            MapText.draw(canvas, role.badge, c, c + font.size * 0.365f, font, Color.White)
        }
    }

    private val plain: MapImage = run {
        val margin = 4f
        val side = NearbyLabelLayout.pinSize + margin * 2
        MapImage("nearby.pin", Size(side, side)) { canvas ->
            val c = side / 2
            val r = NearbyLabelLayout.pinSize / 2
            canvas.drawCircle(c, c, r, fillPaint(Color.White).apply { setShadowLayer(2f, 0f, 1f, Color.Black.copy(alpha = 0.25f).toArgb()) })
            canvas.drawCircle(c, c, r - 1, fillPaint(Color(0xFF555555)))
            canvas.drawCircle(c, c, r - 1, strokePaint(Color.White, 2f))
            drawSymbol(canvas, "bus.fill", Offset(c, c), 10f, Color.White, FontWeight.Bold)
        }
    }
}
