package com.louishsueh.taiwantransit.feature.route

import android.content.Context
import android.graphics.drawable.Drawable
import androidx.annotation.DrawableRes
import androidx.compose.runtime.Composable
import androidx.compose.runtime.SideEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.withFrameNanos
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Rect
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.compositeOver
import androidx.compose.ui.graphics.toArgb
import androidx.compose.ui.platform.LocalContext
import androidx.core.content.ContextCompat
import com.louishsueh.taiwantransit.R
import com.louishsueh.taiwantransit.core.LocationManager
import com.louishsueh.taiwantransit.model.BusStop
import com.louishsueh.taiwantransit.model.GeoPoint
import com.louishsueh.taiwantransit.model.ShortTurnRoutes
import com.louishsueh.taiwantransit.ui.components.PageTask
import com.louishsueh.taiwantransit.ui.map.BaseMap
import com.louishsueh.taiwantransit.ui.map.MapCamera
import com.louishsueh.taiwantransit.ui.map.MapCanvas
import com.louishsueh.taiwantransit.ui.map.MapController
import com.louishsueh.taiwantransit.ui.map.MapImage
import com.louishsueh.taiwantransit.ui.map.MapLevel
import com.louishsueh.taiwantransit.ui.map.MapMarker
import com.louishsueh.taiwantransit.ui.map.MapPoint
import com.louishsueh.taiwantransit.ui.map.MapUserLocation
import com.louishsueh.taiwantransit.ui.map.MetroBadgeContent
import com.louishsueh.taiwantransit.ui.map.MetroBadgeLayout
import com.louishsueh.taiwantransit.ui.map.MetroBadgeRenderer
import com.louishsueh.taiwantransit.ui.map.MetroBadgeSize
import com.louishsueh.taiwantransit.ui.map.StationNameLayout
import com.louishsueh.taiwantransit.ui.map.StationNameStyle
import com.louishsueh.taiwantransit.ui.map.TransitMapLayers
import com.louishsueh.taiwantransit.ui.map.TransitNameLayout
import com.louishsueh.taiwantransit.ui.map.TransitStationMark
import com.louishsueh.taiwantransit.ui.map.fillPaint
import com.louishsueh.taiwantransit.ui.map.hexString
import com.louishsueh.taiwantransit.ui.map.insetBy
import com.louishsueh.taiwantransit.ui.map.intersects
import com.louishsueh.taiwantransit.ui.map.rectAround
import com.louishsueh.taiwantransit.ui.map.strokePaint
import com.louishsueh.taiwantransit.util.timeIntervalSince
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.withContext
import java.time.Instant
import kotlin.math.abs
import kotlin.math.ln

/** 路線地圖要畫的內容 */
data class RouteMapContent(
    /** 哪一個方向（換方向時整條路線重畫） */
    val directionID: Int?,
    /** 依行駛方向排好的路線線型 */
    val path: List<GeoPoint>,
    /** 有座標的站 */
    val stops: List<BusStop>,
    /** 有區間車時：區間車行駛的路段畫深色、只有主線的路段畫淺色，區間車沒停的站畫成淺色小點 */
    val shortTurn: ShortTurnRoutes.MapSegments?,
    val busPins: List<BusPin>,
    /** 點選一站後，同一班車到這站與後面各站還要多久（站點改成寫分鐘數的方框） */
    val forecast: BusTripForecast?,
    val accent: Color,
    val dark: Boolean,
)

/**
 * 路線動態頁的地圖：路線（含行駛方向箭頭）、站點圓點、站名、公車、目前位置，
 * 底下墊捷運路線與車站編號牌。公車和捷運走同一條路時，捷運線不動，公車線平行移到旁邊（見 `RouteLanes`）。
 */
@Composable
fun RouteMapView(controller: MapController, content: RouteMapContent, onSelectStop: (BusStop) -> Unit) {
    val context = LocalContext.current
    val coordinator = remember { RouteMapCoordinator(controller, BusPinMarker(context)) }
    val select by rememberUpdatedState(onSelectStop)
    MapCanvas(controller, BaseMap.standard)
    MapUserLocation(controller)
    SideEffect {
        coordinator.onSelectStop = { select(it) }
        coordinator.apply(content)
    }
    PageTask {
        withContext(Dispatchers.Default) { TransitMapLayers.prepare() }
        coordinator.showMetro()
    }
    // 公車移動很慢，每秒 20 次就很順，也比較省電
    PageTask(content.busPins) {
        while (coordinator.isMoving) {
            withFrameNanos { }
            coordinator.step()
            delay(50)
        }
    }
}

private class RouteMapCoordinator(private val controller: MapController, private val busMarker: BusPinMarker) {
    var onSelectStop: (BusStop) -> Unit = {}
    private var content = RouteMapContent(null, emptyList(), emptyList(), null, emptyList(), null, Color.Gray, false)

    private var line: RouteLine? = null

    /** 一個螢幕點等於多少地圖點（地圖停下來時更新；線寬、平移都依它換算） */
    private var unit = controller.camera.unit

    /** 每一站在路線上離起點多遠（站點跟著路線平移）；離路線太遠的站沒有 */
    private var stopDistances: Map<String, Double> = emptyMap()

    /** 站點在畫面上的範圍 */
    private var stopRects: Map<String, Rect> = emptyMap()
    private var showsMetro = false

    /** 放得下的公車站名、捷運站名；真正顯示的見 `updateNames` */
    private var stopNames: List<MapMarker> = emptyList()
    private var metroNames: List<MapMarker> = emptyList()
    private var shownNames: Set<String> = emptySet()

    /** 公車目前畫在哪裡 */
    private var busPoints: List<GeoPoint> = emptyList()

    /** 上次算箭頭時的鏡頭 */
    private var arrowCamera = controller.camera

    /** 沿著路線推算公車位置（換方向時重建） */
    private var motion: BusMotionModel? = null

    /** 由 `motion` 推算位置的車牌（其他的車照原始位置顯示） */
    private var movingPlates: Set<String> = emptySet()

    private class Bus(val pin: BusPin, var point: GeoPoint, var bearing: Double?) {
        /** 不在路線上的車：從舊位置滑到新位置 */
        var glide: Pair<GeoPoint, Instant>? = null
    }

    private var buses: Map<String, Bus> = emptyMap()
    private var shownBuses: List<Pair<Offset, Float?>> = emptyList()

    init {
        controller.onCameraMove = ::cameraMoved
        controller.onCameraIdle = ::cameraSettled
        controller.onTap = ::tapped
    }

    fun showMetro() {
        if (showsMetro) return
        showsMetro = true
        // 捷運路線墊在公車路線下面；捷運站編號牌在公車路線之上、公車站點之下
        controller.setLines("metro", ORDER_METRO, TransitMapLayers.metroLines)
        updateLabels()
    }

    /** 每次重新計算畫面都會呼叫：只處理有變的部分 */
    fun apply(new: RouteMapContent) {
        val old = content
        if (new == old) return
        content = new
        val routeChanged = old.directionID != new.directionID || old.path != new.path || old.accent != new.accent || old.shortTurn != new.shortTurn
        if (routeChanged) updateRoute()
        if (routeChanged || old.stops != new.stops) {
            locateStops()
            updateLabels()
        } else if (old.forecast != new.forecast || old.dark != new.dark) {
            updateLabels()
        }
        if (routeChanged || old.busPins != new.busPins) updateBuses()
    }

    // MARK: 路線與站點

    private fun updateRoute() {
        val c = content
        val route = RoutePath(c.path)
        line = route?.let {
            val segments = c.shortTurn
            val parts = if (segments == null) {
                listOf(RouteLine.Part(c.path, c.accent, RouteArrowStyle.lineWidth))
            } else {
                // 區間車另外繞行的細線在最下面，再來淺色（只有主線）、深色（區間車也有開）
                segments.detours.map { p -> RouteLine.Part(p, detourColor, DETOUR_WIDTH) } +
                    segments.mainOnly.map { p -> RouteLine.Part(p, lightColor(c.accent), RouteArrowStyle.lineWidth) } +
                    segments.covered.map { p -> RouteLine.Part(p, c.accent, RouteArrowStyle.lineWidth) }
            }
            RouteLine(RouteLanes(it), parts, segments?.mainOnly.orEmpty())
        }
        // 換了路線：公車重新開始推算
        motion = route?.let { BusMotionModel(it, RouteDetailViewModel.refreshInterval.toDouble()) }
        movingPlates = emptySet()
        drawRoute()
    }

    private fun drawRoute() {
        controller.setLines("route", ORDER_ROUTE, line?.strokes(unit).orEmpty())
        drawArrows()
    }

    private fun drawArrows() {
        arrowCamera = controller.camera
        controller.setMarkers("route.arrows", MapLevel.userLocation, line?.arrowMarkers(arrowCamera).orEmpty(), mapAligned = true, order = -1f)
    }

    /** 地圖縮放後重新換算線寬與平移；比例差不到 `tolerance` 就不重畫 */
    private fun updateUnit(tolerance: Double) {
        val camera = controller.camera
        if (abs(ln(camera.unit / unit)) > tolerance) {
            unit = camera.unit
            if (line?.lanes?.isEmpty == false) controller.setLines("route", ORDER_ROUTE, line!!.strokes(unit))
            drawArrows()
            step(force = true)
            return
        }
        // 移動超過畫面外多算的範圍：補上新露出來的箭頭
        val moved = arrowCamera.project(camera.center) - Offset(arrowCamera.size.width / 2, arrowCamera.size.height / 2)
        if (abs(moved.x) > camera.size.width * RouteLine.MARGIN * 0.6f || abs(moved.y) > camera.size.height * RouteLine.MARGIN * 0.6f || arrowCamera.size != camera.size) drawArrows()
    }

    /** 每一站在路線上的位置：依站序往前找，路線繞回同一條路時才不會對到另一趟 */
    private fun locateStops() {
        val route = line?.lanes?.route
        val result = HashMap<String, Double>()
        if (route != null) {
            val m = route.metersPerMapPoint
            var hint = 0.0
            for (stop in content.stops) {
                val hit = route.project(MapPoint(stop.location), hint, 30 / m)
                if (hit.distance * m > 60) continue
                result[stop.id] = hit.s
                hint = hit.s
            }
        }
        stopDistances = result
    }

    /** 站點在地圖上的位置（路線移到捷運線旁邊的路段，站點跟著移） */
    private fun displayPoint(stop: BusStop): GeoPoint {
        val line = line
        val s = stopDistances[stop.id]
        if (line == null || line.lanes.isEmpty || s == null) return stop.location
        return line.shifted(MapPoint(stop.location), s, unit).geo
    }

    /** 地圖停下來、換站、換預估時間時：站點（圓點或分鐘數方框）→ 公車站名 → 捷運編號牌 → 捷運站名，後放的避開先放的 */
    private fun updateLabels() {
        val camera = controller.camera
        val stops = content.stops.distinctBy { it.id }
        val geo = stops.associate { it.id to displayPoint(it) }
        val points = geo.mapValues { camera.project(it.value) }
        val badged = updateStopMarkers(stops, geo, points)
        val (names, taken) = layoutNames(stops, geo, badged)
        stopNames = names
        metroNames = if (showsMetro) layoutMetro(camera, taken) else emptyList()
        updateNames(force = true)
    }

    private fun layoutMetro(camera: MapCamera, taken: List<Rect>): List<MapMarker> {
        // 捷運編號牌、站名放在剩下的空位，避開公車站名與站點；放不下的編號牌縮成小長方形
        val badges = TransitNameLayout.badges(camera, TransitStationMark.metro, MetroBadgeSize.small, taken)
        controller.setMarkers("metro.badges", MapLevel.badge, badges.markers)
        val look = if (content.dark) StationNameStyle.Look.dark else StationNameStyle.Look.light
        return TransitNameLayout.names(camera, controller.region, badges.marks, look, avoiding = taken + badges.rects).others
    }

    /** 公車站名、捷運站名太擠或靠近公車時收掉一些（公車會動，所以公車移動時也要重算） */
    private fun updateNames(force: Boolean = false) {
        val camera = controller.camera
        val shown = StationNameLayout.declutter(camera, stopNames + metroNames, busPoints.map { rectAround(camera.project(it), Size(BusPinMarker.POINTER, BusPinMarker.POINTER)) })
            .mapTo(HashSet()) { it.id }
        if (!force && shown == shownNames) return
        shownNames = shown
        controller.setMarkers("route.names", MapLevel.busStopName, stopNames.filter { it.id in shown })
        if (showsMetro) controller.setMarkers("metro.names", MapLevel.name, metroNames.filter { it.id in shown })
    }

    /** 站點：主題色外圈＋白色內圈的圓點；區間車沒停的站小一點、淺色外圈（和淺色路段一致） */
    private fun dot(stop: BusStop): Pair<Color, Float> {
        val served = content.shortTurn?.servedStopIDs
        return if (served == null || stop.id in served) content.accent to STOP_DOT else lightColor(content.accent) to UNSERVED_DOT
    }

    /** 點選一站後，這一站與後面各站的圓點改成寫分鐘數的方框（樣式同捷運編號牌）；互相重疊的維持圓點。回傳寫了方框的站 */
    private fun updateStopMarkers(stops: List<BusStop>, geo: Map<String, GeoPoint>, points: Map<String, Offset>): Set<String> {
        val contents = HashMap<String, MetroBadgeContent>()
        var badges: Map<String, MetroBadgeLayout.Placement> = emptyMap()
        val forecast = content.forecast
        if (forecast != null) {
            val color = content.accent.hexString
            val ordered = stops.sortedBy { it.id != forecast.originStopID }
            val spots = ordered.mapNotNull { stop ->
                val seconds = forecast.seconds[stop.id] ?: return@mapNotNull null
                val badge = MetroBadgeContent(
                    listOf(MetroBadgeContent.Cell("", color)), isInterchange = false, value = BusTripForecast.badgeValue(seconds), isOrigin = stop.id == forecast.originStopID,
                )
                contents[stop.id] = badge
                MetroBadgeLayout.Spot(stop.id, points.getValue(stop.id), badge)
            }
            badges = MetroBadgeLayout.place(spots, MetroBadgeSize.regular, emptyList()).filterValues { it.size != MetroBadgeSize.mini }
        }
        val dots = ArrayList<MapMarker>()
        val boxes = ArrayList<MapMarker>()
        val rects = HashMap<String, Rect>()
        for (stop in stops) {
            val at = geo.getValue(stop.id)
            val badge = badges[stop.id]
            if (badge != null) {
                boxes += MapMarker(
                    stop.id, at, MetroBadgeRenderer.image(contents.getValue(stop.id), badge.size), sort = if (stop.id == forecast?.originStopID) 1f else 0f,
                    label = stop.name + (contents.getValue(stop.id).value?.let { " ${it.top}${it.bottom}" } ?: ""),
                )
                rects[stop.id] = badge.rect
            } else {
                val (color, size) = dot(stop)
                dots += MapMarker(stop.id, at, dotImage(color, size), label = stop.name)
                rects[stop.id] = rectAround(points.getValue(stop.id), Size(size, size))
            }
        }
        controller.setMarkers("route.stops", MapLevel.busStop, dots)
        controller.setMarkers("route.boxes", MapLevel.busStopBadge, boxes)
        stopRects = rects
        return badges.keys
    }

    /** 站名：互相重疊的只留一個（起訖站優先，其餘依站序），放大後顯示更多。回傳放得下的站名與捷運站要避開的範圍 */
    private fun layoutNames(stops: List<BusStop>, geo: Map<String, GeoPoint>, badged: Set<String>): Pair<List<MapMarker>, List<Rect>> {
        val bounds = controller.camera.bounds.insetBy(-60f, -30f)
        var ordered = if (stops.size > 2) listOf(stops.first(), stops.last()) + stops.subList(1, stops.size - 1) else stops
        // 點選的站、寫了分鐘數的站：站名優先
        val origin = content.forecast?.originStopID
        if (origin != null) ordered = ordered.sortedBy { if (it.id == origin) 0 else if (it.id in badged) 1 else 2 }
        val badgeRects = badged.mapNotNull { stopRects[it]?.insetBy(1f, 1f) }
        val placed = ArrayList<Rect>()
        val markers = ArrayList<MapMarker>()
        val look = if (content.dark) StationNameStyle.Look.dark else StationNameStyle.Look.light
        for (stop in ordered) {
            val marker = stopRects[stop.id] ?: continue
            if (!bounds.contains(marker.center)) continue
            val rect = StationNameStyle.rect(stop.name, marker.height, marker.center).insetBy(-3f, -1f)
            if (placed.any { it.intersects(rect) } || badgeRects.any { it.intersects(rect) }) continue
            placed += rect
            markers += MapMarker(stop.id, geo.getValue(stop.id), StationNameStyle.image(stop.name, look), Offset(0f, StationNameStyle.centerOffset(stop.name, marker.height)), label = stop.name)
        }
        return markers to placed + stopRects.values.filter { bounds.intersects(it) }
    }

    // MARK: 公車

    val isMoving: Boolean get() = movingPlates.isNotEmpty() || buses.values.any { it.glide != null }

    private fun updateBuses() {
        val now = Instant.now()
        val motion = motion
        movingPlates = motion?.update(content.busPins, now).orEmpty()
        buses = content.busPins.associate { pin ->
            val old = buses[pin.plate]
            val state = motion?.state(pin.plate, now)
            val point = state?.let { displayPoint(it) } ?: pin.location
            val bus = Bus(pin, point, state?.bearing ?: pin.bearing)
            // 不在路線上的車：直接往新位置滑過去
            if (state == null && old != null && old.point != point) bus.glide = old.point to now
            pin.plate to bus
        }
        step(force = true)
    }

    /** 公車在路線上的位置：路線移到捷運線旁邊的路段，公車跟著移 */
    private fun displayPoint(state: BusMotionModel.State): GeoPoint = (line?.shifted(state.point, state.s, unit) ?: state.point).geo

    fun step(force: Boolean = false) {
        val now = Instant.now()
        val camera = controller.camera
        val list = buses.values.map { bus ->
            val state = if (bus.pin.plate in movingPlates) motion?.state(bus.pin.plate, now) else null
            var at = bus.point
            if (state != null) {
                at = displayPoint(state)
                state.bearing?.let { bus.bearing = it }
            }
            bus.glide?.let { (from, start) ->
                val t = now.timeIntervalSince(start) / GLIDE
                if (t >= 1) bus.glide = null else at = GeoPoint(from.lat + (bus.point.lat - from.lat) * t, from.lon + (bus.point.lon - from.lon) * t)
            }
            Triple(bus, at, camera.project(at))
        }
        // 動不到半個像素、轉不到 2 度就不重畫，比較省電
        val shown = list.map { (bus, _, p) -> p to bus.bearing?.toFloat() }
        val changed = force || shown.size != shownBuses.size || shown.indices.any { i ->
            val (p, r) = shown[i]
            val (q, s) = shownBuses[i]
            (p - q).getDistance() > 0.17f || (r == null) != (s == null) || (r != null && s != null && abs(LocationManager.angleDelta(r.toDouble(), s.toDouble())) >= 2)
        }
        if (!changed) return
        shownBuses = shown
        busPoints = list.map { it.second }
        updateNames()
        controller.setMarkers(
            "route.buses", MapLevel.bus,
            list.flatMapIndexed { i, (bus, at, _) ->
                // 尖端跟著行駛方向轉（地圖轉了幾度要扣回來），中間的公車圖示保持正向
                val pointer = bus.bearing?.let { MapMarker("${bus.pin.plate}.pointer", at, busMarker.pointer, rotation = (it - camera.bearing).toFloat() - 180, sort = i * 2f) }
                    ?: MapMarker("${bus.pin.plate}.ring", at, busMarker.ring, sort = i * 2f)
                listOf(pointer, MapMarker(bus.pin.plate, at, busMarker.bus, sort = i * 2f + 1, label = "公車 ${bus.pin.plate}"))
            },
        )
    }

    // MARK: 地圖動作

    private var lastBearing = controller.camera.bearing

    private fun cameraMoved() {
        // 縮放中：比例差太多才重畫，停下來後再換算成剛好的大小
        updateUnit(tolerance = 0.3)
        if (abs(controller.camera.bearing - lastBearing) > 1) {
            lastBearing = controller.camera.bearing
            step(force = true)
        }
    }

    private fun cameraSettled() {
        updateUnit(tolerance = 0.01)
        updateLabels()
    }

    /** 點地圖上的站點（圓點附近 22 內）：定位到這一站 */
    private fun tapped(at: Offset) {
        val camera = controller.camera
        content.stops.map { it to (camera.project(displayPoint(it)) - at).getDistance() }.filter { it.second <= 22 }.minByOrNull { it.second }?.let { onSelectStop(it.first) }
    }

    companion object {
        const val ORDER_METRO = 10
        const val ORDER_ROUTE = 20

        /** 站點圓點的大小 */
        const val STOP_DOT = 14f

        /** 區間車沒停的站：小一點、淺色外圈 */
        const val UNSERVED_DOT = 11f

        /** 區間車另外繞行的路段：細線 */
        const val DETOUR_WIDTH = 4f
        val detourColor = Color(0.85f, 0.35f, 0.19f)

        /** 不在路線上的車滑到新位置花幾秒 */
        const val GLIDE = 0.6

        /** 淺色路段：主題色混白色（不用半透明，線段接頭重疊處才不會變深）。混白的比例太高在地圖上會太淡看不清楚 */
        fun lightColor(accent: Color): Color = Color.White.copy(alpha = 0.32f).compositeOver(accent)

        fun dotImage(color: Color, size: Float) = MapImage("stop.${color.hexString}.$size", Size(size, size)) { canvas ->
            val r = size / 2
            canvas.drawCircle(r, r, r, fillPaint(color))
            canvas.drawCircle(r, r, r - 2.5f, fillPaint(Color.White))
        }
    }
}

/**
 * 公車目前位置：外框的尖端指向行駛方向，中間的公車圖示不論怎麼轉都保持正向。
 * 位置對齊外框圓圈的中心。
 */
class BusPinMarker(private val context: Context, private val color: Color = defaultColor) {
    /** 白色圓底加上尖端朝下（180°）的外框 */
    val pointer = MapImage("bus.pointer.${color.hexString}", Size(POINTER, POINTER)) { canvas ->
        val r = POINTER / 2
        // 白色外光：深色地圖或路線上也看得清楚
        canvas.drawCircle(r, r, HEAD / 2 + 0.6f, fillPaint(Color.White.copy(alpha = 0.55f)))
        canvas.drawCircle(r, r, INNER / 2 + 1, fillPaint(Color.White))
        draw(canvas, R.drawable.bus_pin_pointer, Rect(0f, 0f, POINTER, POINTER))
    }

    /** 不知道方向時只有圓圈 */
    val ring = MapImage("bus.ring.${color.hexString}", Size(HEAD + 2, HEAD + 2)) { canvas ->
        val r = HEAD / 2 + 1
        val line = (HEAD - INNER) / 2
        canvas.drawCircle(r, r, r, fillPaint(Color.White))
        canvas.drawCircle(r, r, HEAD / 2 - line / 2, strokePaint(color, line))
    }

    val bus = MapImage("bus.icon.${color.hexString}", Size(BUS_WIDTH, BUS_HEIGHT)) { canvas -> draw(canvas, R.drawable.bus_pin_bus, Rect(0f, 0f, BUS_WIDTH, BUS_HEIGHT)) }

    private fun draw(canvas: android.graphics.Canvas, @DrawableRes id: Int, rect: Rect) {
        val drawable: Drawable = ContextCompat.getDrawable(context, id)?.mutate() ?: return
        drawable.setTint(color.toArgb())
        // 圖形以整數為單位排版：放大 100 倍再縮回來
        canvas.save()
        canvas.scale(0.01f, 0.01f)
        drawable.setBounds((rect.left * 100).toInt(), (rect.top * 100).toInt(), (rect.right * 100).toInt(), (rect.bottom * 100).toInt())
        drawable.isFilterBitmap = true
        drawable.draw(canvas)
        canvas.restore()
    }

    companion object {
        val defaultColor = Color(59, 125, 196)

        /** 圖示尺寸（由圖檔拆出來時的比例決定，外框直徑 22） */
        const val HEAD = 22f
        const val POINTER = 60.16f
        const val INNER = 17.23f
        const val BUS_WIDTH = 10.15f
        const val BUS_HEIGHT = 12.17f
    }
}
