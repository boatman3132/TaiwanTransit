package com.louishsueh.taiwantransit.feature.transitmap

import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.runtime.Composable
import androidx.compose.runtime.SideEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.key
import androidx.compose.runtime.mutableStateMapOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Rect
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import com.louishsueh.taiwantransit.core.app
import com.louishsueh.taiwantransit.model.GeoPoint
import com.louishsueh.taiwantransit.ui.colors
import com.louishsueh.taiwantransit.ui.components.AppMenu
import com.louishsueh.taiwantransit.ui.components.BottomCard
import com.louishsueh.taiwantransit.ui.components.CircleIconButton
import com.louishsueh.taiwantransit.ui.components.ErrorStateView
import com.louishsueh.taiwantransit.ui.components.LocalDismiss
import com.louishsueh.taiwantransit.ui.components.LocalPageInsets
import com.louishsueh.taiwantransit.ui.components.MapSearchHeader
import com.louishsueh.taiwantransit.ui.components.MenuItem
import com.louishsueh.taiwantransit.ui.components.PageTask
import com.louishsueh.taiwantransit.ui.components.PlaceResult
import com.louishsueh.taiwantransit.ui.components.PlaceSearch
import com.louishsueh.taiwantransit.ui.components.Spinner
import com.louishsueh.taiwantransit.ui.components.Symbol
import com.louishsueh.taiwantransit.ui.components.TabBarOverMap
import com.louishsueh.taiwantransit.ui.components.Text
import com.louishsueh.taiwantransit.ui.components.TextStyles
import com.louishsueh.taiwantransit.ui.components.press
import com.louishsueh.taiwantransit.ui.components.semibold
import com.louishsueh.taiwantransit.ui.map.BaseMap
import com.louishsueh.taiwantransit.ui.map.MapBalloon
import com.louishsueh.taiwantransit.ui.map.MapCamera
import com.louishsueh.taiwantransit.ui.map.MapCanvas
import com.louishsueh.taiwantransit.ui.map.MapController
import com.louishsueh.taiwantransit.ui.map.MapCornerControls
import com.louishsueh.taiwantransit.ui.map.MapLevel
import com.louishsueh.taiwantransit.ui.map.MapRegion
import com.louishsueh.taiwantransit.ui.map.MapUserLocation
import com.louishsueh.taiwantransit.ui.map.MetroMapStyle
import com.louishsueh.taiwantransit.ui.map.RailwayLayer
import com.louishsueh.taiwantransit.ui.map.SettledLayout
import com.louishsueh.taiwantransit.ui.map.StationDetail
import com.louishsueh.taiwantransit.ui.map.StationExitLayer
import com.louishsueh.taiwantransit.ui.map.StationNameLayout
import com.louishsueh.taiwantransit.ui.map.StationNameStyle
import com.louishsueh.taiwantransit.ui.map.StationTierLimits
import com.louishsueh.taiwantransit.ui.map.TransitMapLayers
import com.louishsueh.taiwantransit.ui.map.TransitNameLayout
import com.louishsueh.taiwantransit.ui.map.TransitStationMark
import com.louishsueh.taiwantransit.ui.map.placeNames
import com.louishsueh.taiwantransit.ui.map.rectAround
import com.louishsueh.taiwantransit.ui.systemColors
import com.louishsueh.taiwantransit.util.attempt
import kotlin.math.abs
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext

/**
 * 大眾運輸地圖（首頁左上選單進入）：高鐵、臺鐵、阿里山林業鐵路，以及台北、桃園機捷、台中、高雄捷運路網合在同一張地圖。
 * 右上角可以切換到日本（新幹線、JR 主要幹線）、韓國與中國（高速鐵路）的內建路網（見 `WorldRailNetwork`）。
 * 路線、車站圓點、站名的樣式與 YouBike 地圖相同（站名規則見 `StationNameLayout`）。
 * 上方是地點搜尋列（同 YouBike 地圖）：選了結果就移過去，並插上紅色大頭針。
 */
@Composable
fun TransitMapView(initialCountry: TransitMapCountry = TransitMapCountry.taiwan) {
    val location = app.location
    val dismiss = LocalDismiss.current
    val state = remember { TransitMapState(initialCountry) }
    val country = state.country
    val network = state.network
    var cardHeight by remember { mutableStateOf(0.dp) }
    PageTask(country) { state.prepare(country, location.location) }

    MapSearchHeader(
        near = { state.map?.controller?.region?.center ?: location.effectiveLocation }, onSelect = state::jump, onClear = { state.searchedPlace = null },
        fallbackRegion = network?.region ?: PlaceSearch.taiwanRegion, bundledResults = state::bundledResults,
        leading = { CircleIconButton("chevron.left", "返回", onClick = dismiss) },
        trailing = { CountryMenu(country) { state.country = it } },
    ) {
        val map = state.map
        val selected = state.selected
        when {
            // 換國家時整張地圖重建（圖層、可移動範圍都不同）
            map != null && map.country == country -> key(country) {
                TransitNetworkMap(map, state.searchedPlace) { state.selected = it }
                MapCornerControls(
                    map.controller, bottomObstruction = if (selected == null) 0.dp else cardHeight,
                    // 目前位置在這張地圖移動不到的地方（例如人在台灣看日本地圖）：不顯示定位鈕，不然按下去只看到一片海
                    showsLocation = location.location?.let { map.content.boundary.contains(it) } ?: true, showsScale = true,
                )
            }
            state.loadFailed -> Box(Modifier.fillMaxSize().padding(LocalPageInsets.current.top), contentAlignment = Alignment.Center) {
                ErrorStateView("無法載入${country.title}鐵路資料")
            }
            else -> Box(Modifier.fillMaxSize(), contentAlignment = Alignment.Center) { Spinner() }
        }
        var last by remember { mutableStateOf<Pair<WorldRailNetwork.Station, WorldRailNetwork>?>(null) }
        if (selected != null && network != null) last = selected to network
        BottomCard(selected != null && network != null, LocalPageInsets.current.bottom, { cardHeight = it }) {
            last?.let { (station, network) ->
                WorldStationCard(station, remember(station.id, network) { network.stops(station) }, onSelect = state::show, onClose = { state.selected = null })
            }
        }
    }
}

/** 右上角：切換國家 */
@Composable
private fun CountryMenu(country: TransitMapCountry, onSelect: (TransitMapCountry) -> Unit) {
    var isOpen by remember { mutableStateOf(false) }
    Box {
        Row(
            Modifier
                .press { isOpen = true }
                .height(40.dp)
                .background(Color.Black.copy(alpha = 0.45f), CircleShape)
                .testTag("transitMap.country")
                .semantics(mergeDescendants = true) { contentDescription = "切換國家，目前${country.title}" }
                .padding(horizontal = 12.dp),
            horizontalArrangement = Arrangement.spacedBy(4.dp), verticalAlignment = Alignment.CenterVertically,
        ) {
            Text(country.title, color = Color.White, style = TextStyles.subheadline.semibold, maxLines = 1)
            Symbol("chevron.down", 10, weight = FontWeight.Bold, tint = Color.White)
        }
        AppMenu(isOpen, { isOpen = false }) {
            for (c in TransitMapCountry.entries) MenuItem(c.title, isSelected = c == country, tag = "transitMap.country.${c.rawValue}") { onSelect(c) }
        }
    }
}

/** 一個國家的地圖 */
private class CountryMap(val country: TransitMapCountry, val content: TransitMapContent, region: MapRegion) {
    val controller = MapController(region)
}

private class TransitMapState(initialCountry: TransitMapCountry) {
    var country by mutableStateOf(initialCountry)

    /** 日本、韓國、中國的路網：切到那個國家時才讀檔 */
    private val networks = mutableStateMapOf<TransitMapCountry, WorldRailNetwork>()
    val network: WorldRailNetwork? get() = networks[country]

    /** 目前國家的地圖；換國家時重建，再回到這頁維持使用者自己移動的位置 */
    var map by mutableStateOf<CountryMap?>(null)
        private set
    var loadFailed by mutableStateOf(false)
        private set

    /** 搜尋到的地點（地圖上插紅色標記） */
    var searchedPlace by mutableStateOf<PlaceResult?>(null)

    /** 點選的日本、韓國、中國車站（下方卡片） */
    var selected by mutableStateOf<WorldRailNetwork.Station?>(null)

    /** 上一次要求地圖顯示的範圍 */
    private var region = TransitMapContent.taiwanRegion

    /** 讀取路網（日本、韓國、中國），並把地圖移到那個國家 */
    suspend fun prepare(country: TransitMapCountry, user: GeoPoint?) {
        if (map?.country == country) return
        selected = null
        searchedPlace = null
        loadFailed = false
        val content = withContext(Dispatchers.Default) {
            if (country == TransitMapCountry.taiwan) {
                TransitMapLayers.prepare()
                return@withContext TransitMapContent.taiwan
            }
            attempt { networks[country] ?: WorldRailNetwork.loadBundled(country) }?.let { TransitMapContent(it) }
        }
        if (content == null) {
            loadFailed = true
            return
        }
        content.network?.let { networks[country] = it }
        // 使用者就在這個國家：拉近到附近；否則顯示整個路網
        region = if (user != null && isNearby(user, content.network)) MapRegion.meters(user, 9_000.0) else content.network?.region ?: TransitMapContent.taiwanRegion
        map = CountryMap(country, content, region)
    }

    private fun isNearby(user: GeoPoint, network: WorldRailNetwork?): Boolean =
        if (network == null) TransitMapContent.taiwanRegion.contains(user) else network.stations.any { it.location.distance(user) < 20_000 }

    private fun move(to: MapRegion) {
        region = to
        map?.controller?.setRegion(to, animated = true)
    }

    /** 從卡片點前後站：換到那一站，地圖跟著移過去 */
    fun show(station: WorldRailNetwork.Station) {
        selected = station
        move(cardCamera(station.location, (region.latitudeDelta * 111_000).coerceIn(4_000.0, 30_000.0)))
    }

    /** 車站放在卡片上方露出來的地圖中間：地圖中心往南移，車站才不會被卡片蓋住 */
    private fun cardCamera(point: GeoPoint, meters: Double) = MapRegion.meters(GeoPoint(point.lat - meters * 0.4 / 111_000, point.lon), meters)

    fun bundledResults(query: String): List<PlaceResult> {
        val network = network ?: return emptyList()
        return network.search(query).map { st -> PlaceResult(st.name + "站", network.stops(st).joinToString("、") { it.line.name }, st.location) }
    }

    /** 選了搜尋結果：地圖移到那附近（約 1 公里，看得到車站出口），插上標記；是內建的車站就打開車站卡片 */
    fun jump(place: PlaceResult) {
        val station = network?.stations?.firstOrNull { it.location == place.location }
        selected = station
        searchedPlace = if (station == null) place else null
        move(if (station != null) cardCamera(station.location, 4_000.0) else MapRegion.meters(place.location, 1_000.0))
    }
}

/** 大眾運輸地圖本體。`onSelect`：點到日本、韓國、中國的車站；點空白處是 null */
@Composable
private fun TransitNetworkMap(map: CountryMap, searchedPlace: PlaceResult?, onSelect: (WorldRailNetwork.Station?) -> Unit) {
    val scope = rememberCoroutineScope()
    val select by rememberUpdatedState(onSelect)
    val coordinator = remember { TransitMapCoordinator(map.controller, scope, map.content) { select(it) } }
    val isDark = colors.isDark
    SideEffect { coordinator.apply(searchedPlace, isDark) }
    Box(Modifier.fillMaxSize().testTag("transitMap.map")) { MapCanvas(map.controller, BaseMap.muted) }
    MapUserLocation(map.controller)
    TabBarOverMap()
}

private class TransitMapCoordinator(
    private val controller: MapController, scope: CoroutineScope, private val content: TransitMapContent, private val onSelect: (WorldRailNetwork.Station?) -> Unit,
) {
    private val railways = content.railways.mapIndexed { i, rail -> RailwayLayer(controller, "transit.rail.$i", ORDER_RAIL + i, rail) }

    /** 放大到車站時顯示出口（只有台灣有資料） */
    private val exits = StationExitLayer(controller, StationExitLayer.stations(content.marks), showsStationBody = false)
    private val labels = SettledLayout(controller, scope, ::layout)
    private var searchedPlace: PlaceResult? = null
    private var isDark: Boolean? = null

    /** 目前顯示的車站圓點（`content.dotGroups` 裡的位置） */
    private val shownDots = HashSet<Int>()

    init {
        controller.limitDistance(400.0..content.maxCameraDistance, content.boundary)
        // 路線在下、車站圓點在上
        content.metroLines?.let { controller.setLines("transit.metro", ORDER_METRO, it) }
        for (rail in railways) rail.update(settled = true)
        controller.onCameraMove = { for (rail in railways) rail.update(settled = false) }
        controller.onCameraIdle = {
            for (rail in railways) rail.update(settled = true)
            labels.settle()
        }
        // 點車站看路線；雙擊放大時不算點選
        if (content.network != null) controller.onConfirmedTap = ::tapped
    }

    fun apply(place: PlaceResult?, dark: Boolean) {
        if (place == searchedPlace && dark == isDark) return
        val first = isDark == null
        val changesLook = dark != isDark
        searchedPlace = place
        isDark = dark
        controller.setMarkers(
            "transit.place", MapLevel.bus,
            if (place == null) emptyList() else MapBalloon.markers("place", place.location, place.name, "mappin", systemColors(dark).red, dark),
        )
        if (first || changesLook) labels.now()
    }

    /** 放大到車站時顯示出口，站名避開出口與車站圓圈 */
    private fun layout() {
        val camera = controller.camera
        val exitRects = exits.update()
        val scale = camera.metersPerPoint
        val hiddenStations = updateRailwayDots(scale)
        // 台灣：縮小後收起來的車站，圓點、站名都不畫（見 `StationTier`）
        val visible = content.marks.filter { it.limits?.detail(scale)?.shows(it.tier) ?: true }
        if (content.network == null && StationTierLimits.metro.detail(scale) != StationDetail.all) {
            layoutThinned(camera, visible)
            return
        }
        val badges = TransitNameLayout.badgesAllOrDots(camera, visible, showsCodes = true)
        controller.setMarkers("transit.badges", MapLevel.badge, badges.markers)
        val marks = badges.marks.map { if (it.id in hiddenStations) it.copy(badgeHeight = MetroMapStyle.lineWidth) else it }
        val fixed = exits.placeNames(exitRects + badges.rects, marks, camera)
        val names = TransitNameLayout.names(
            camera, controller.region, marks, look, fixed.mapValues { it.value.offset }, exitRects + badges.rects + fixed.values.map { it.rect },
            movesKeyNames = true, badges,
        )
        controller.setMarkers("transit.names", MapLevel.name, names.shown(camera, exitRects))
    }

    /** 縮小後：依分級、等級、進出站人數一站一站放站名。捷運站的圓點跟站名一起排，放不下就整站不畫 */
    private fun layoutThinned(camera: MapCamera, marks: List<TransitStationMark>) {
        val metro = marks.filter { it.badge != null }.mapTo(HashSet()) { it.id }
        val railwayDots = marks.filter { it.badge == null }.map { rectAround(camera.project(it.point), Size(it.size - 2, it.size - 2)) }
        val placed = StationNameLayout.placeAround(
            marks.filter { it.showsName }.map { it.tieredNameCandidate }, controller.region, EVERYWHERE, railwayDots,
            badge = { Size(it.dotSize, it.dotSize) }, claimsBadge = { it.id in metro }, project = camera::project,
        )
        val offsets = placed.associate { it.candidate.id to it.offset }
        val kept = marks.filter { it.id in offsets }
        controller.setMarkers("transit.badges", MapLevel.badge, TransitNameLayout.badgesAllOrDots(camera, kept, showsCodes = false).markers)
        controller.setMarkers("transit.names", MapLevel.name, TransitNameLayout.names(camera, controller.region, kept, look, offsets, movesKeyNames = true).fixed)
    }

    private val look: StationNameStyle.Look get() = if (isDark == true) StationNameStyle.Look.dark else StationNameStyle.Look.light

    /** 臺鐵、高鐵、林鐵依分級，國外鐵路依疏密，縮小時整組圓點不畫。回傳圓點被隱藏的車站 */
    private fun updateRailwayDots(scale: Double): Set<String> {
        val hidden = HashSet<String>()
        content.dotGroups.forEachIndexed { i, group ->
            val isHidden = group.isHidden(scale)
            if (isHidden) group.marks.mapTo(hidden) { it.id }
            if (isHidden && shownDots.remove(i)) controller.remove("transit.dots.$i")
            if (!isHidden && shownDots.add(i)) controller.setDots("transit.dots.$i", ORDER_DOTS + i, group.dots)
        }
        return hidden
    }

    /** 點車站（日本、韓國、中國）：點到車站附近（含站名）就選那一站；都不在附近就是點空白處 */
    private fun tapped(at: Offset) {
        val network = content.network ?: return
        val camera = controller.camera
        val best = content.marks.mapNotNull { mark ->
            val p = camera.project(mark.point)
            if (abs(p.x - at.x) >= 40 || abs(p.y - at.y) >= 40) return@mapNotNull null
            // 站名寫在圓點下方，點站名也算；縮小到很擠時，大站優先
            val distance = minOf((p - at).getDistance(), (p + Offset(0f, 14f) - at).getDistance()) - if (mark.isKey) 6 else 0
            if (distance < 22) mark.id to distance else null
        }.minByOrNull { it.second }
        onSelect(best?.let { network.station(it.first) })
    }

    private companion object {
        const val ORDER_METRO = 10
        const val ORDER_RAIL = 20
        const val ORDER_DOTS = 40
        val EVERYWHERE = Rect(-1e6f, -1e6f, 1e6f, 1e6f)
    }
}
