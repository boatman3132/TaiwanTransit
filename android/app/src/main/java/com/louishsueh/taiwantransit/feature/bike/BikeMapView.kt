package com.louishsueh.taiwantransit.feature.bike

import android.graphics.Path
import android.graphics.RectF
import android.view.HapticFeedbackConstants
import androidx.compose.runtime.Composable
import androidx.compose.runtime.SideEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Rect
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.toArgb
import androidx.compose.ui.platform.LocalView
import com.louishsueh.taiwantransit.feature.bike.navigation.BikeNavigator
import com.louishsueh.taiwantransit.feature.bike.navigation.TravelMode
import com.louishsueh.taiwantransit.model.GeoPoint
import com.louishsueh.taiwantransit.provider.bike.BikeStation
import com.louishsueh.taiwantransit.ui.components.PageTask
import com.louishsueh.taiwantransit.ui.components.PlaceResult
import com.louishsueh.taiwantransit.ui.components.TabBarOverMap
import com.louishsueh.taiwantransit.ui.map.MapBalloon
import com.louishsueh.taiwantransit.ui.map.MapCamera
import com.louishsueh.taiwantransit.ui.map.MapCanvas
import com.louishsueh.taiwantransit.ui.map.MapController
import com.louishsueh.taiwantransit.ui.map.MapDot
import com.louishsueh.taiwantransit.ui.map.MapFont
import com.louishsueh.taiwantransit.ui.map.MapImage
import com.louishsueh.taiwantransit.ui.map.MapInsets
import com.louishsueh.taiwantransit.ui.map.MapLevel
import com.louishsueh.taiwantransit.ui.map.MapLine
import com.louishsueh.taiwantransit.ui.map.MapMarker
import com.louishsueh.taiwantransit.ui.map.MapRegion
import com.louishsueh.taiwantransit.ui.map.MapText
import com.louishsueh.taiwantransit.ui.map.MapTracking
import com.louishsueh.taiwantransit.ui.map.MapUserLocation
import com.louishsueh.taiwantransit.ui.map.MetroBadgeSize
import com.louishsueh.taiwantransit.ui.map.RailwayLayer
import com.louishsueh.taiwantransit.ui.map.SettledLayout
import com.louishsueh.taiwantransit.ui.map.StationExitLayer
import com.louishsueh.taiwantransit.ui.map.StationNameStyle
import com.louishsueh.taiwantransit.ui.map.TransitMapLayers
import com.louishsueh.taiwantransit.ui.map.TransitNameLayout
import com.louishsueh.taiwantransit.ui.map.TransitStationMark
import com.louishsueh.taiwantransit.ui.map.fillPaint
import com.louishsueh.taiwantransit.ui.map.hexString
import com.louishsueh.taiwantransit.ui.map.placeNames
import com.louishsueh.taiwantransit.ui.map.rectAround
import com.louishsueh.taiwantransit.ui.map.strokePaint
import com.louishsueh.taiwantransit.ui.systemColors
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext

/** 地圖上的導航路線：步行是藍色點線，騎車是紫色實線（避開捷運各線與站點標示的顏色）；走完的變灰色 */
data class BikeMapNavigation(
    val legs: List<Leg>,
    /** 目前在第幾段；預覽時是 null（每段都一樣清楚） */
    val current: Int?,
    /** 借車站、還車站，或步行要去的站 */
    val stations: List<BikeStation>,
) {
    data class Leg(val mode: TravelMode, val points: List<GeoPoint>)

    val isActive: Boolean get() = current != null

    /** 整趟路線的範圍 */
    val region: MapRegion? get() = MapRegion.enclosing(legs.flatMap { it.points })

    /** 地圖上要顯示哪些站點：導航中只留借車站、還車站（或步行要去的站），其他都隱藏 */
    fun visible(all: List<BikeStation>): List<BikeStation> {
        if (!isActive) return all
        val ids = stations.mapTo(HashSet()) { it.id }
        return all.filter { it.id in ids }
    }

    companion object {
        val walkColor = Color(0.04f, 0.45f, 0.95f)
        val rideColor = Color(0xFF7A3DF0)

        operator fun invoke(navigator: BikeNavigator): BikeMapNavigation? {
            val plan = navigator.plan ?: return null
            return BikeMapNavigation(
                plan.legs.map { Leg(it.route.mode, it.route.points) }, if (navigator.isNavigating) navigator.legIndex else null,
                plan.legs.mapNotNull { it.station } + listOfNotNull(navigator.destinationStation),
            )
        }
    }
}

/** 地圖要畫的內容 */
data class BikeMapContent(
    val mode: BikeMapMode,
    val stations: List<BikeStation>,
    val isCompact: Boolean,
    val focusedID: String?,
    val searchedPlace: PlaceResult?,
    /** 導航路線（預覽或導航中才有） */
    val navigation: BikeMapNavigation?,
    val dark: Boolean,
)

/** 地圖上的操作 */
class BikeMapActions(
    val onCameraChanging: (MapRegion) -> Unit,
    val onCameraSettled: (MapRegion) -> Unit,
    val onSelect: (BikeStation) -> Unit,
    val onTapBackground: () -> Unit,
    /** 長按地圖上某一點（導航到那裡）；null 時不接受長按 */
    val onLongPress: ((GeoPoint) -> Unit)?,
)

/**
 * YouBike 頁的地圖：
 * - 捷運、臺鐵路線與車站（大眾運輸、衛星模式）
 * - 標數量的站點；縮小時改成小圓點，整個畫面合成一層
 * - 導航路線、搜尋到的地點
 */
@Composable
fun BikeMapView(controller: MapController, content: BikeMapContent, actions: BikeMapActions) {
    val scope = rememberCoroutineScope()
    val view = LocalView.current
    val coordinator = remember { BikeMapCoordinator(controller, scope) { view.performHapticFeedback(HapticFeedbackConstants.LONG_PRESS) } }
    val latest by rememberUpdatedState(actions)
    MapCanvas(controller, content.mode.base)
    TabBarOverMap()
    MapUserLocation(controller)
    SideEffect {
        coordinator.actions = { latest }
        coordinator.apply(content)
    }
    PageTask {
        withContext(Dispatchers.Default) { TransitMapLayers.prepare() }
        coordinator.showTransit()
    }
}

private class BikeMapCoordinator(private val controller: MapController, scope: CoroutineScope, private val vibrate: () -> Unit) {
    var actions: () -> BikeMapActions? = { null }
    private var content = BikeMapContent(BikeMapMode.transit, emptyList(), false, null, null, null, false)

    /** 路網資料整理好了 */
    private var isTransitReady = false

    /** 目前有沒有畫捷運、臺鐵路網 */
    private var showsTransit = false
    private val railways by lazy { TransitMapLayers.traRailways.mapIndexed { i, r -> RailwayLayer(controller, "bike.tra.$i", ORDER_RAIL + i, r) } }

    /** 放大到車站時顯示出口；出口標示在 YouBike 站點下面 */
    private val exits by lazy { StationExitLayer(controller, StationExitLayer.stations(TransitStationMark.all), showsStationBody = false) }

    /** 標數量的站點，照上下順序排（後面的在上面） */
    private var markers: List<BikeStation> = emptyList()
    private var bigIDs: Set<String> = emptySet()

    private val labels = SettledLayout(controller, scope, ::layoutLabels)

    /** 這次點擊已經處理過了（點到標數量的站點，放開手指就打開） */
    private var handledTap = false

    init {
        controller.onCameraMove = {
            if (showsTransit) for (r in railways) r.update(settled = false)
            actions()?.onCameraChanging?.invoke(controller.region)
        }
        controller.onCameraIdle = {
            actions()?.onCameraSettled?.invoke(controller.region)
            if (showsTransit) for (r in railways) r.update(settled = true)
            labels.settle()
        }
        // 詳細站點模式點到站點 → 放開手指馬上打開；其他情況（小圓點、空白處）→ 等確定不是點兩下放大才處理
        controller.onTap = { at ->
            handledTap = false
            if (!content.isCompact) markerAt(at)?.let {
                handledTap = true
                actions()?.onSelect?.invoke(it)
            }
        }
        controller.onConfirmedTap = { at -> if (!handledTap) tapped(at) }
        controller.onLongPress = { at ->
            val point = controller.camera.unproject(at)
            val action = actions()?.onLongPress
            if (action != null && point.isValid) {
                vibrate()
                action(point)
            }
        }
    }

    fun showTransit() {
        if (isTransitReady) return
        isTransitReady = true
        applyTransit()
        labels.now()
    }

    /** 每次重新計算畫面都會呼叫：只處理有變的部分 */
    fun apply(new: BikeMapContent) {
        val old = content
        if (new == old) return
        content = new
        val transitChanged = applyTransit()
        if (old.navigation?.legs != new.navigation?.legs || old.navigation?.current != new.navigation?.current) updateRoute(new.navigation)
        if (old.searchedPlace != new.searchedPlace || old.dark != new.dark || old.mode != new.mode) updatePlace()
        val bikesChanged = old.stations != new.stations || old.isCompact != new.isCompact || old.focusedID != new.focusedID ||
            old.navigation?.stations != new.navigation?.stations
        if (bikesChanged) updateBikes()
        if (transitChanged || bikesChanged || old.dark != new.dark || old.mode != new.mode || old.searchedPlace != new.searchedPlace) labels.now()
    }

    // MARK: 大眾運輸圖層

    /** 捷運、臺鐵路線與車站：全部顯示或全部拿掉。導航中不畫，只留導航路線 */
    private fun applyTransit(): Boolean {
        val shows = isTransitReady && content.mode.showsRailLines && content.navigation?.isActive != true
        if (shows == showsTransit) return false
        showsTransit = shows
        if (shows) {
            for (r in railways) r.update(settled = true)
            controller.setLines("bike.metro", ORDER_METRO, TransitMapLayers.metroLines)
            controller.setDots("bike.stations", ORDER_STATIONS, TransitStationMark.tra.map { it.dot })
        } else {
            for (r in railways) r.remove()
            controller.remove("bike.metro")
            controller.remove("bike.stations")
        }
        return true
    }

    /**
     * 編號牌、出口、站名。放大到車站時顯示出口，站名避開出口與車站圓圈；
     * 其他站名規則見 `StationNameLayout`（所有地圖共用），被 YouBike 站點、搜尋到的地點擋到的站名不顯示
     */
    private fun layoutLabels() {
        if (!isTransitReady) return
        val exitRects = exits.update(enabled = showsTransit)
        if (!showsTransit) {
            controller.setMarkers("bike.badges", MapLevel.badge, emptyList())
            controller.setMarkers("bike.names", MapLevel.name, emptyList())
            return
        }
        val camera = controller.camera
        val look = when {
            content.mode == BikeMapMode.satellite -> StationNameStyle.Look.satellite
            content.dark -> StationNameStyle.Look.dark
            else -> StationNameStyle.Look.light
        }
        val badges = TransitNameLayout.badges(camera, TransitStationMark.all, MetroBadgeSize.small)
        controller.setMarkers("bike.badges", MapLevel.badge, badges.markers)
        val fixed = exits.placeNames(exitRects + badges.rects, badges.marks, camera)
        val names = TransitNameLayout.names(
            camera, controller.region, badges.marks, look, fixed.mapValues { it.value.offset }, exitRects + badges.rects + fixed.values.map { it.rect },
        )
        val covered = markers.map { markerRect(it, camera) } + listOfNotNull(content.searchedPlace?.let { rectAround(camera.project(it.location) - Offset(0f, 14f), Size(34f, 52f)) })
        controller.setMarkers("bike.names", MapLevel.name, names.shown(camera, exitRects + covered))
    }

    // MARK: YouBike 站點

    private fun updateBikes() {
        val c = content
        // 標數量的站點（小圓點模式只有點開的那站）。
        // 導航要去的站一定顯示，而且用大的標示（地圖上有更新的數量就用地圖的）
        val pinned = c.navigation?.stations.orEmpty().map { s -> c.stations.firstOrNull { it.id == s.id && it.isAvailabilityKnown } ?: s }.distinctBy { it.id }
        val pinnedIDs = pinned.mapTo(HashSet()) { it.id }
        val listed = if (c.isCompact) c.stations.filter { it.id == c.focusedID } else c.stations
        bigIDs = if (c.focusedID != null) pinnedIDs + c.focusedID else pinnedIDs
        // 南邊的站在上面；點開的、導航要去的站在最上面
        markers = (listed.filter { it.id !in pinnedIDs } + pinned).sortedBy { sort(it) }
        controller.setMarkers(
            "bike.markers", MapLevel.bike,
            markers.map { s ->
                val big = s.id in bigIDs
                MapMarker(s.id, s.location, BikeMarkerImage.image(s, big, c.dark), Offset(0f, -BikeMarkerImage.size(big).height / 2), sort = sort(s).toFloat(), label = spoken(s))
            },
        )
        // 縮小時的小圓點：白底＋依可借數量著色
        if (c.isCompact) {
            controller.setDots("bike.dots", ORDER_BIKES, c.stations.map { MapDot(it.location, 10f, BikeMarker.dot(it, c.dark), Color.White, 1.5f) })
        } else {
            controller.remove("bike.dots")
        }
    }

    private fun spoken(s: BikeStation): String =
        if (!s.isAvailabilityKnown) "${s.name}，數量暫時查不到"
        else "${s.name}，可借 ${s.availableBikes} 台，可還 ${s.emptyDocks} 位" + (if (s.cachedAt != null) "（上一次的資料）" else "")

    private fun sort(s: BikeStation): Double = (if (s.id in bigIDs) 1000 else 0) - s.location.lat

    private fun markerRect(s: BikeStation, camera: MapCamera): Rect {
        val size = BikeMarkerImage.size(s.id in bigIDs)
        val p = camera.project(s.location)
        return Rect(p.x - size.width / 2, p.y - size.height, p.x + size.width / 2, p.y)
    }

    private fun updatePlace() {
        val place = content.searchedPlace
        controller.setMarkers(
            "bike.place", MapLevel.bus,
            if (place == null) emptyList()
            else MapBalloon.markers("place", place.location, place.name, "mappin", systemColors(content.dark).red, content.dark || content.mode == BikeMapMode.satellite),
        )
    }

    // MARK: 導航路線

    private fun updateRoute(navigation: BikeMapNavigation?) {
        val legs = navigation?.legs.orEmpty().filter { it.points.size >= 2 }
        for (i in 0 until maxOf(legs.size, shownLegs)) {
            val leg = legs.getOrNull(i)
            if (leg == null) {
                controller.remove("bike.route.$i.white")
                controller.remove("bike.route.$i")
                continue
            }
            val current = navigation?.current
            val color = if (current != null && i < current) Color(0xFFAEAEB2) else if (leg.mode == TravelMode.ride) BikeMapNavigation.rideColor else BikeMapNavigation.walkColor
            // 目前這段最後畫，蓋在最上面
            val order = ORDER_ROUTE + (if (i == current) 40 else i * 2)
            controller.setLines("bike.route.$i.white", order, listOf(MapLine(leg.points, Color.White, 10f)))
            // 步行畫成點線
            if (leg.mode == TravelMode.walk) controller.setDottedLine("bike.route.$i", order + 1, leg.points, color, WALK_DOT, WALK_DOT_SPACING)
            else controller.setLines("bike.route.$i", order + 1, listOf(MapLine(leg.points, color, 6f)))
        }
        shownLegs = legs.size
    }

    private var shownLegs = 0

    // MARK: 點擊

    /** 點擊位置上的標數量站點（沒有就是 null）；重疊時選最上面的 */
    private fun markerAt(at: Offset): BikeStation? {
        val camera = controller.camera
        return markers.lastOrNull { markerRect(it, camera).contains(at) }
    }

    private fun tapped(at: Offset) {
        val actions = actions() ?: return
        val station = markerAt(at) ?: if (content.isCompact) nearestDot(at) else null
        if (station != null) actions.onSelect(station) else actions.onTapBackground()
    }

    /** 小圓點：離點擊位置 22 內最近的一個 */
    private fun nearestDot(at: Offset): BikeStation? {
        val camera = controller.camera
        return content.stations.map { it to (camera.project(it.location) - at).getDistance() }.filter { it.second <= 22 }.minByOrNull { it.second }?.first
    }

    private companion object {
        // 線條圖層的順序：臺鐵 → 捷運 → 臺鐵車站圓點 → 導航路線 → YouBike 小圓點
        const val ORDER_RAIL = 10
        const val ORDER_METRO = 20
        const val ORDER_STATIONS = 30
        const val ORDER_ROUTE = 100
        const val ORDER_BIKES = 200

        /** 步行路線的圓點大小與間隔 */
        const val WALK_DOT = 11f
        const val WALK_DOT_SPACING = 19f
    }
}

/** 地圖上標數量的站點：上方是可借車輛、下方是可還空位。 */
internal object BikeMarkerImage {
    private val small = MapFont(11f, 700, tabular = true)
    private val large = MapFont(14f, 700, tabular = true)

    /** 陰影留的邊 */
    private const val MARGIN = 3f

    fun size(big: Boolean): Size = if (big) Size(38f, 42f) else Size(30f, 32f)

    fun image(s: BikeStation, big: Boolean, dark: Boolean): MapImage {
        val known = s.isAvailabilityKnown
        val bikes = if (known) "${s.availableBikes}" else "?"
        val docks = if (known) "${s.emptyDocks}" else "?"
        val bikeColor = if (known) BikeMarker.color(s.availableBikes, s.isActive, dark) else BikeMarker.gray
        val dockColor = if (known) BikeMarker.dockColor(s.emptyDocks, s.isActive, dark) else BikeMarker.gray
        val size = size(big)
        val font = if (big) large else small
        val corner = if (big) 9f else 7f
        // 標示的中心對齊站點上方半個高度，四邊留一樣的邊
        return MapImage("bike.$big.$bikes.$docks.${bikeColor.hexString}.${dockColor.hexString}", Size(size.width + MARGIN * 2, size.height + MARGIN * 2)) { canvas ->
            canvas.translate(MARGIN, MARGIN)
            val box = RectF(0f, 0f, size.width, size.height)
            canvas.drawRoundRect(box, corner, corner, fillPaint(Color.White).apply { setShadowLayer(1.5f, 0f, 0.5f, Color.Black.copy(alpha = 0.25f).toArgb()) })
            canvas.save()
            canvas.clipPath(Path().apply { addRoundRect(box, corner, corner, Path.Direction.CW) })
            canvas.drawRect(0f, 0f, size.width, size.height / 2, fillPaint(bikeColor))
            canvas.restore()
            canvas.drawRoundRect(0.75f, 0.75f, size.width - 0.75f, size.height - 0.75f, corner - 0.75f, corner - 0.75f, strokePaint(bikeColor, 1.5f))
            fun number(text: String, y: Float, color: Color) {
                // 三位數放不下時縮小（最多縮到 0.6 倍）
                val scale = ((size.width - 4) / MapText.width(text, font)).coerceIn(0.6f, 1f)
                val f = if (scale < 1) font.copy(size = font.size * scale) else font
                MapText.draw(canvas, text, size.width / 2, y + f.size * 0.355f, f, color)
            }
            number(bikes, size.height / 4, Color.White)
            number(docks, size.height * 3 / 4, dockColor)
        }
    }
}

/** 導航時地圖怎麼移動 */
object BikeCamera {
    /** 打開時的範圍（公尺） */
    const val openingSpan = 1_400.0

    /** 搜尋地點後看得到的範圍（公尺） */
    const val searchSpan = 1_200.0

    /** 導航跟隨時看得到的範圍（公尺）：看得清楚路口 */
    private const val followSpan = 450.0

    /** 導航跟隨時最遠到每點幾公尺：地圖自己縮小到看不清路口時會拉回來 */
    private const val followMetersPerPoint = 0.92

    /** 整段都放進畫面（讓開上方指示與下方卡片） */
    fun fit(controller: MapController, region: MapRegion, cardHeight: Float) {
        controller.tracking = MapTracking.none
        limit(controller, false, region.center.lat)
        // 上下多留一些（62、34），和 iOS 版實際看到的留白一樣
        controller.setRegion(region, animated = true, MapInsets(left = 40f, top = 130f + 62, right = 40f, bottom = cardHeight + 20 + 34), northUp = true)
    }

    /** 跟著使用者移動、朝向轉動：先放大到看得清楚路口，再交給地圖自己跟著走 */
    fun follow(controller: MapController, near: GeoPoint) {
        controller.setRegion(MapRegion.meters(near, followSpan), animated = false)
        limit(controller, true, near.lat)
        controller.tracking = MapTracking.followWithHeading
    }

    fun limit(controller: MapController, limited: Boolean, latitude: Double) =
        controller.limit(if (limited) MapCamera.zoom(followMetersPerPoint, latitude)..20.0 else 0.0..20.0)
}
