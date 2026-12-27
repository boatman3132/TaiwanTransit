package com.louishsueh.taiwantransit.ui.map

import android.os.SystemClock
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableDoubleStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.toArgb
import com.louishsueh.taiwantransit.core.LocationManager
import com.louishsueh.taiwantransit.model.GeoPoint
import kotlin.math.PI
import kotlin.math.abs
import kotlin.math.floor
import kotlin.math.log2
import kotlin.math.tan
import kotlin.math.pow
import kotlin.math.roundToInt
import org.maplibre.android.camera.CameraPosition
import org.maplibre.android.camera.CameraUpdateFactory
import org.maplibre.android.geometry.LatLng
import org.maplibre.android.geometry.LatLngBounds
import org.maplibre.android.gestures.MoveGestureDetector
import org.maplibre.android.maps.MapLibreMap
import org.maplibre.android.maps.Style
import org.maplibre.android.style.expressions.Expression
import org.maplibre.android.style.layers.CircleLayer
import org.maplibre.android.style.layers.FillLayer
import org.maplibre.android.style.layers.Layer
import org.maplibre.android.style.layers.LineLayer
import org.maplibre.android.style.layers.Property
import org.maplibre.android.style.layers.PropertyFactory.*
import org.maplibre.android.style.layers.PropertyFactory.iconAllowOverlap
import org.maplibre.android.style.layers.PropertyFactory.iconIgnorePlacement
import org.maplibre.android.style.layers.PropertyFactory.iconImage
import org.maplibre.android.style.layers.PropertyFactory.iconPadding
import org.maplibre.android.style.layers.PropertyFactory.symbolPlacement
import org.maplibre.android.style.layers.PropertyFactory.symbolSpacing
import org.maplibre.android.style.layers.SymbolLayer
import org.maplibre.android.style.layers.TransitionOptions
import org.maplibre.android.style.sources.GeoJsonOptions
import org.maplibre.android.style.sources.GeoJsonSource

/** 標示的上下順序（數字大的在上面，同 iOS 的 `zPriority`） */
object MapLevel {
    const val userLocation = 0
    const val name = 100
    const val badge = 200
    const val badgeSelected = 250
    const val exit = 280
    const val train = 300
    const val bike = 500
    const val busStop = 600
    const val busStopName = 620
    const val busStopBadge = 650
    const val bus = 900

    /** 車站、站牌的名稱與徽章：底圖的路名、公路盾牌碰到時讓開，縣市與行政區名不讓（會移動的車輛、目前位置不算，不然底圖文字會一直閃） */
    internal fun hidesBaseLabels(level: Int) = level == name || level == badge || level == badgeSelected || level in busStop..busStopBadge
}

/** 地圖上的一個標示：一張圖，中心放在 `point` 再移動 `offset`（dp） */
data class MapMarker(
    val id: String,
    val point: GeoPoint,
    val image: MapImage,
    val offset: Offset = Offset.Zero,
    /** 順時針旋轉（度） */
    val rotation: Float = 0f,
    val alpha: Float = 1f,
    /** 同一層裡數字大的在上面 */
    val sort: Float = 0f,
    /** 圖縮放幾倍（連續變化的大小用；固定的大小直接畫成那麼大的圖） */
    val scale: Float = 1f,
    /** TalkBack 念出來的內容；null：只是裝飾，不念 */
    val label: String? = null,
)

/** 一條折線 */
class MapLine(val points: List<GeoPoint>, val color: Color, val width: Float)

/** 固定不變的一組線（路網）：資料只整理一次，每張地圖共用 */
class MapLines(val lines: List<MapLine>) {
    internal val json: String by lazy {
        GeoJson.collection(lines.size) { i, out ->
            val l = lines[i]
            out.line(l.points).property("c", l.color).property("w", l.width).property("s", i.toFloat())
        }
    }
}

/** 線的畫法；`dash` 是實線、間隔的長度（dp），放大縮小時長度不變 */
data class MapLineStyle(val round: Boolean = true, val dash: Pair<Float, Float>? = null, val alpha: Float = 1f)

/** 一個圓點（站點）：外徑 `diameter`，外圈寬 `ring`、顏色 `ringColor` */
class MapDot(val point: GeoPoint, val diameter: Float, val fill: Color, val ringColor: Color, val ring: Float, val sort: Float = 0f)

/** 一塊面（車站範圍） */
class MapArea(val rings: List<List<GeoPoint>>, val color: Color)

/** 「目前位置」鈕的狀態：不跟著、跟著位置、跟著位置並轉到面向的方向 */
enum class MapTracking { none, follow, followWithHeading }

/**
 * 一張地圖：記住「應該畫什麼」，地圖元件準備好、換底圖（深色模式、衛星）之後都照著重畫一次。
 * 畫面還沒出現之前就可以設定；所有函式都要在主執行緒呼叫。
 */
class MapController(initial: MapRegion) {
    /** 被狀態列、分頁列擋住的範圍；`setRegion` 等會避開 */
    var insets = MapInsets()

    /** 目前的鏡頭（移動中也一直更新） */
    var camera: MapCamera = MapCamera.fitting(initial, Size(390f, 844f))
        private set

    /** 地圖停下來時的鏡頭：排站名、標示用 */
    var settledCamera by mutableStateOf(camera)
        private set

    /** 地圖旋轉的角度（指北針用） */
    var bearing by mutableDoubleStateOf(0.0)
        private set

    /** 使用者正在縮放地圖，以及一個螢幕點等於多少公尺（比例尺用；只在縮放時更新） */
    var isZooming by mutableStateOf(false)
        private set
    var metersPerPoint by mutableDoubleStateOf(camera.metersPerPoint)
        private set

    var tracking by mutableStateOf(MapTracking.none)

    var onCameraMove: (() -> Unit)? = null
    var onCameraIdle: (() -> Unit)? = null

    /** 手指一放開就算點到（標示用） */
    var onTap: ((Offset) -> Unit)? = null

    /** 確定不是點兩下之後才算（空白處用） */
    var onConfirmedTap: ((Offset) -> Unit)? = null
    var onLongPress: ((Offset) -> Unit)? = null

    /** 使用者開始拖曳、縮放地圖 */
    var onGesture: (() -> Unit)? = null

    /** 使用者拖曳地圖：停止跟隨目前位置（縮放、旋轉不會，同 MapKit） */
    internal var onUserGesture: (() -> Unit)? = null

    /** 地圖還不知道自己多大時收到的移動要求：知道大小之後再算 */
    private var pending: ((Size) -> MapCamera)? = { MapCamera.fitting(initial, it, insets) }
    private var map: MapLibreMap? = null
    private var style: Style? = null
    private var density = 1f
    private var dpi = 160
    private val overlays = LinkedHashMap<String, Overlay>()

    /** 已經放進樣式的圖片 */
    private val images = HashSet<String>()

    /** 目前看得到的範圍（扣掉被擋住的部分） */
    val region: MapRegion get() = camera.region(insets)
    val isReady: Boolean get() = style != null

    // MARK: 鏡頭

    /** 移動地圖，讓整個 `region` 都看得到，並避開四周的 `padding`（另外加在 `insets` 之外）；`northUp`：同時轉回北方在上 */
    fun setRegion(region: MapRegion, animated: Boolean, padding: MapInsets = MapInsets(), milliseconds: Int = 400, northUp: Boolean = false) =
        setRegion(region, animated, milliseconds, northUp) { padding }

    /** `padding` 依畫面大小決定：剛打開地圖時還不知道畫面多大，知道了才會算 */
    fun setRegion(region: MapRegion, animated: Boolean, milliseconds: Int = 400, northUp: Boolean = false, padding: (Size) -> MapInsets) {
        go(animated, milliseconds) { size, bearing -> MapCamera.fitting(region, size, insets + padding(size), if (northUp) 0.0 else bearing) }
    }

    /** 移動地圖，讓 `point` 出現在畫面左右的正中間、離頂端 `y` 的地方；`unit`：一個螢幕點等於多少地圖點 */
    fun place(point: GeoPoint, y: Float, unit: Double, animated: Boolean, milliseconds: Int = 400) {
        val zoom = log2(MapPoint.worldSize / (MapCamera.TILE * unit)).coerceIn(0.0, 20.0)
        go(animated, milliseconds) { size, bearing -> MapCamera(point, zoom, bearing, size).placing(point, Offset(size.width / 2, y)) }
    }

    private fun go(animated: Boolean, milliseconds: Int, target: (Size, Double) -> MapCamera) {
        if (map == null || !hasSize) {
            if (!hasSize) pending = { target(it, 0.0) }
            camera = target(camera.size, camera.bearing)
            settledCamera = camera
            return
        }
        move(target(camera.size, camera.bearing), animated, milliseconds)
    }

    /** 移動鏡頭；`animated` 時在 `milliseconds` 內平順移過去 */
    fun move(to: MapCamera, animated: Boolean, milliseconds: Int = 400) {
        val map = map
        if (map == null) {
            camera = to.copy(size = camera.size)
            settledCamera = camera
            return
        }
        val update = CameraUpdateFactory.newCameraPosition(to.position)
        destination = if (animated) to to SystemClock.uptimeMillis() + milliseconds else null
        if (animated) map.easeCamera(update, milliseconds) else map.moveCamera(update)
    }

    /** 正在平順移過去的地方，以及什麼時候會到 */
    private var destination: Pair<MapCamera, Long>? = null

    /** 目前的鏡頭；還在移動時是移動結束後的鏡頭 */
    private val upcoming: MapCamera get() = destination?.takeIf { SystemClock.uptimeMillis() < it.second }?.first ?: camera

    /** 跟著目前位置：`heading` 不是 null 時也轉到面向的方向；第一次按定位鈕時離太遠會先拉近 */
    internal fun follow(point: GeoPoint, heading: Double?, zoomsIn: Boolean) {
        // 正在轉回北方或拉近時：從移動結束後的樣子算起，不要打斷到一半
        val camera = upcoming
        val near = MapCamera.zoom(MapControlStyle.followMetersPerPoint, point.lat)
        val zoom = if (zoomsIn) maxOf(camera.zoom, near) else camera.zoom
        val target = camera.copy(zoom = zoom, bearing = heading ?: camera.bearing).centered(point, insets + followPadding)
        val turned = heading != null && abs(LocationManager.angleDelta(camera.bearing, heading)) > 1
        val moved = (target.project(camera.center) - Offset(target.size.width / 2, target.size.height / 2)).getDistance()
        if (moved < 0.5f && !turned && abs(zoom - camera.zoom) < 0.01) return
        move(target, animated = true, milliseconds = if (zoomsIn) 600 else if (moved < 0.5f) 200 else 600)
    }

    /** 地圖能不能移到 `point`；在臺灣看日本地圖時到不了目前位置，就跟隨不了 */
    internal fun canReach(point: GeoPoint) = bounds?.contains(point) ?: true

    /** 跟隨時要多讓開的範圍（下方的浮動卡片） */
    var followPadding = MapInsets()

    /** 轉回北方在上 */
    fun resetNorth() = move(upcoming.copy(bearing = 0.0), animated = true, milliseconds = 300)

    private var zoomRange: ClosedFloatingPointRange<Double> = 0.0..20.0
    private var bounds: MapRegion? = null

    /** 限制可以縮放、移動的範圍（同 iOS 的 `cameraZoomRange`、`cameraBoundary`） */
    fun limit(zoom: ClosedFloatingPointRange<Double>, bounds: MapRegion? = null) {
        // 重新設定限制會打斷正在進行的移動，沒有改變就不要動
        if (zoom == zoomRange && bounds == this.bounds) return
        zoomRange = zoom
        this.bounds = bounds
        applyLimits()
    }

    private var distances: Pair<ClosedFloatingPointRange<Double>, MapRegion>? = null

    /** 同上，但用鏡頭離地幾公尺來限制（同 iOS）：鏡頭在 d 公尺高時，畫面由上到下看得到 2·d·tan 15° */
    fun limitDistance(range: ClosedFloatingPointRange<Double>, bounds: MapRegion) {
        distances = range to bounds
        applyDistances()
    }

    private fun applyDistances() {
        val (range, bounds) = distances ?: return
        if (!hasSize) return
        fun zoom(distance: Double) = MapCamera.zoom(2 * distance * tan(PI / 12) / camera.size.height, bounds.center.lat).coerceIn(0.0, 20.0)
        limit(zoom(range.endInclusive)..zoom(range.start), bounds)
    }

    private fun applyLimits() {
        val map = map ?: return
        map.setMinZoomPreference(zoomRange.start)
        map.setMaxZoomPreference(zoomRange.endInclusive)
        map.setLatLngBoundsForCameraTarget(bounds?.let { LatLngBounds.from(it.north, it.east, it.south, it.west) })
    }

    // MARK: 和地圖元件連接（`MapCanvas` 呼叫）

    private var hasSize = false

    internal fun resize(size: Size, density: Float, dpi: Int) {
        this.density = density
        this.dpi = dpi
        if (size == camera.size && hasSize) return
        hasSize = true
        camera = camera.copy(size = size)
        applyDistances()
        applyPending()
        settledCamera = camera
    }

    /** 建立地圖元件時的鏡頭位置 */
    internal val initialPosition: CameraPosition get() = camera.position

    private fun applyPending() {
        val target = pending?.invoke(camera.size) ?: return
        pending = null
        camera = target
        map?.moveCamera(CameraUpdateFactory.newCameraPosition(target.position))
    }

    internal fun attach(map: MapLibreMap) {
        this.map = map
        applyLimits()
        map.moveCamera(CameraUpdateFactory.newCameraPosition(camera.position))
        map.addOnCameraMoveListener { cameraMoved(map) }
        map.addOnCameraIdleListener { settled(map) }
        rotation = MapRotation.install(map, onBegin = { onGesture?.invoke() }) {
            // 還在拖曳或縮放：等那個手勢結束
            val gestures = map.gesturesManager
            if (!gestures.moveGestureDetector.isInProgress && !gestures.standardScaleGestureDetector.isInProgress) settled(map)
        }
        map.addOnCameraMoveStartedListener { reason ->
            if (reason == MapLibreMap.OnCameraMoveStartedListener.REASON_API_GESTURE) onGesture?.invoke()
        }
        map.addOnMoveListener(object : MapLibreMap.OnMoveListener {
            override fun onMoveBegin(detector: MoveGestureDetector) {
                if (detector.pointersCount < 2) onUserGesture?.invoke()
            }

            override fun onMove(detector: MoveGestureDetector) = Unit
            override fun onMoveEnd(detector: MoveGestureDetector) = Unit
        })
    }

    private var rotation: MapRotation? = null

    /** 地圖停下來了 */
    private fun settled(map: MapLibreMap) {
        if (this.map !== map) return
        cameraMoved(map)
        isZooming = false
        settledCamera = camera
        onCameraIdle?.invoke()
        onLabelsChange?.invoke()
    }

    /** 手指又放到地圖上 */
    internal fun touched() {
        rotation?.stop()
        destination = null
    }

    internal fun detach() {
        map = null
        rotation?.stop()
        rotation = null
        style = null
        images.clear()
    }

    private fun cameraMoved(map: MapLibreMap) {
        val position = map.cameraPosition
        val target = position.target ?: return
        val new = MapCamera(GeoPoint(target.latitude, target.longitude), position.zoom, position.bearing, camera.size)
        if (new == camera) return
        if (abs(new.zoom - camera.zoom) > 1e-4) {
            metersPerPoint = new.metersPerPoint
            isZooming = destination.let { it == null || SystemClock.uptimeMillis() >= it.second }
        }
        camera = new
        if (abs(bearing - new.bearing) > 0.05) bearing = new.bearing
        updateDashes()
        onCameraMove?.invoke()
    }

    /** 樣式要重新載入：舊樣式不能再碰 */
    internal fun styleWillChange() {
        style = null
        images.clear()
    }

    /** 樣式載入完成：把應該有的東西全部加回去 */
    internal fun styleLoaded(style: Style) {
        this.style = style
        images.clear()
        style.transition = TransitionOptions(0, 0, false)
        for (overlay in overlays.values) add(overlay, style)
        updateDashes(force = true)
    }

    // MARK: 要畫的東西

    private enum class Group { lines, markers }

    /** 一份資料加上用它畫的圖層；`space`：讓底圖文字避開用的圖層 */
    private class Overlay(
        val id: String, val group: Group, val order: Float, val build: () -> List<Layer>, val space: (() -> Layer)?,
        var data: String, var images: List<MapImage> = emptyList(), var dash: DashedLayer? = null, var smooth: Float = 0.375f,
    ) {
        var source: GeoJsonSource? = null
        var layerIDs: List<String> = emptyList()
        var spaceID: String? = null
    }

    /** 虛線、點線的圖層；`update` 設定間隔（第二個參數：MapLibre 目前把間隔放大了幾倍，見 `updateDashes`） */
    private class DashedLayer(val layerID: String, val update: (Layer, Float) -> Unit) {
        var step = Int.MIN_VALUE

        companion object {
            /** 實線、間隔的長度（dp）換成以線寬 `width` 為單位 */
            fun line(layerID: String, dash: Pair<Float, Float>, width: Float) = DashedLayer(layerID) { layer, scale ->
                layer.setProperties(lineDasharray(arrayOf(dash.first / (width * scale), dash.second / (width * scale))))
            }
        }
    }

    private fun set(
        id: String, group: Group, order: Float, data: String, images: List<MapImage> = emptyList(), dash: DashedLayer? = null, space: (() -> Layer)? = null,
        build: () -> List<Layer>,
    ) {
        val old = overlays[id]
        if (old != null && old.order == order) {
            if (old.data == data) return
            old.data = data
            old.images = images
            val style = style ?: return
            addImages(images, style)
            old.source?.setGeoJson(data)
            return
        }
        remove(id)
        val overlay = Overlay(id, group, order, build, space, data, images, dash)
        overlays[id] = overlay
        style?.let {
            add(overlay, it)
            updateDashes(force = true)
        }
    }

    fun remove(id: String) {
        val overlay = overlays.remove(id) ?: return
        updateLabels(id, overlay.order, emptyList())
        val style = style ?: return
        for (layer in overlay.layerIDs) style.removeLayer(layer)
        overlay.spaceID?.let { style.removeLayer(it) }
        overlay.source?.let { style.removeSource(it) }
    }

    private fun add(overlay: Overlay, style: Style) {
        addImages(overlay.images, style)
        val source = GeoJsonSource(overlay.id, GeoJsonOptions().withMaxZoom(17).withTolerance(overlay.smooth).withBuffer(64))
        source.setGeoJson(overlay.data)
        style.addSource(source)
        overlay.source = source
        // 加在同組裡「順序比它大」的第一個圖層下面，沒有的話就在最上面
        val above = overlays.values.filter { it !== overlay && it.group == overlay.group && it.order > overlay.order && it.source != null && style.getSource(it.id) != null }
            .minByOrNull { it.order }?.layerIDs?.firstOrNull()
            ?: if (overlay.group == Group.lines) BaseMapStyle.ANCHOR_LINES else BaseMapStyle.ANCHOR_TOP
        val layers = overlay.build()
        for (layer in layers) style.addLayerBelow(layer, above)
        overlay.layerIDs = layers.map { it.id }
        overlay.spaceID = overlay.space?.invoke()?.also { style.addLayerBelow(it, BaseMapStyle.ANCHOR_SPACE) }?.id
        overlay.dash?.step = Int.MIN_VALUE
    }

    private fun addImages(list: List<MapImage>, style: Style) {
        for (image in list) if (images.add(image.key)) style.addImage(image.key, image.bitmap(density, dpi))
        if (images.size > MAX_IMAGES) {
            val used = overlays.values.flatMapTo(HashSet()) { o -> o.images.map { it.key } }
            for (key in images.toList()) if (key !in used) {
                style.removeImage(key)
                images.remove(key)
            }
        }
    }

    // MARK: 標示

    /** 有說明文字的標示，下層在前（給 TalkBack 用，見 `MarkerAccessibility`） */
    private val labelled = java.util.TreeMap<Float, Pair<String, List<MapMarker>>>()
    internal val accessibleMarkers: List<Pair<String, MapMarker>>
        get() = labelled.values.flatMap { (layer, markers) -> markers.sortedBy { it.sort }.map { "$layer/${it.id}" to it } }

    /** 有說明文字的標示換了，或地圖移動後位置變了 */
    internal var onLabelsChange: (() -> Unit)? = null

    private fun updateLabels(layer: String, order: Float, markers: List<MapMarker>) {
        val new = if (markers.any { it.label != null }) markers.filter { it.label != null } else emptyList()
        val old = labelled[order]?.takeIf { it.first == layer }?.second.orEmpty()
        if (new.isEmpty()) {
            if (old.isEmpty()) return
            labelled.remove(order)
        } else {
            labelled[order] = layer to new
        }
        if (new.size != old.size || new.indices.any { new[it].label != old[it].label }) onLabelsChange?.invoke()
    }

    /** 換掉這一層的全部標示；`mapAligned`：跟著地圖一起旋轉（指向路線方向的箭頭） */
    fun setMarkers(id: String, level: Int, markers: List<MapMarker>, mapAligned: Boolean = false, order: Float = level.toFloat()) {
        updateLabels(id, order, markers)
        val data = GeoJson.collection(markers.size) { i, out ->
            val m = markers[i]
            // 位移會跟著圖一起縮放，先除回來
            out.point(m.point).property("i", m.image.key).property("o", m.offset / m.scale).property("r", m.rotation).property("a", m.alpha).property("s", m.sort).property("z", m.scale)
        }
        val seen = HashSet<String>()
        fun layer(name: String, blocks: Boolean) = SymbolLayer("$id.$name", id).withProperties(
            iconImage(Expression.get("i")),
            iconOffset(Expression.raw("""["array","number",2,["get","o"]]""")),
            iconRotate(Expression.get("r")),
            iconSize(Expression.get("z")),
            // 完全透明的圖層 MapLibre 不會排版，也就擋不住底圖文字
            iconOpacity(if (blocks) Expression.literal(0.001f) else Expression.get("a")),
            symbolSortKey(Expression.get("s")),
            iconAllowOverlap(true), iconIgnorePlacement(!blocks), iconPadding(0f),
            iconRotationAlignment(if (mapAligned) Property.ICON_ROTATION_ALIGNMENT_MAP else Property.ICON_ROTATION_ALIGNMENT_VIEWPORT),
            iconPitchAlignment(Property.ICON_PITCH_ALIGNMENT_VIEWPORT),
        )
        val space = if (MapLevel.hidesBaseLabels(level)) ({ layer("space", blocks = true) }) else null
        set(id, Group.markers, order, data, markers.mapNotNull { m -> m.image.takeIf { seen.add(it.key) } }, space = space) { listOf(layer("layer", blocks = false)) }
    }

    // MARK: 線、圓點、面

    fun setLines(id: String, order: Int, lines: List<MapLine>, style: MapLineStyle = MapLineStyle()) = setLines(id, order, MapLines(lines), style)

    fun setLines(id: String, order: Int, lines: MapLines, style: MapLineStyle = MapLineStyle()) {
        val layerID = "$id.layer"
        // 虛線的長度以線寬為單位，同一組的線要一樣粗
        val dash = style.dash?.let { DashedLayer.line(layerID, it, lines.lines.firstOrNull()?.width ?: 1f) }
        set(id, Group.lines, order.toFloat(), lines.json, dash = dash) {
            listOf(
                LineLayer(layerID, id).withProperties(
                    lineColor(Expression.toColor(Expression.get("c"))),
                    lineWidth(Expression.get("w")),
                    lineSortKey(Expression.get("s")),
                    lineOpacity(style.alpha),
                    lineCap(if (style.round) Property.LINE_CAP_ROUND else Property.LINE_CAP_BUTT),
                    lineJoin(Property.LINE_JOIN_ROUND),
                ),
            )
        }
    }

    /** 沿著線排的圓點（步行路線）：直徑 `diameter`、間隔 `spacing`（dp）。MapLibre 的圓頭虛線大小不一，所以用圖示排 */
    fun setDottedLine(id: String, order: Int, points: List<GeoPoint>, color: Color, diameter: Float, spacing: Float) {
        val layerID = "$id.layer"
        val dot = MapImage("dot.${color.hexString}.$diameter", Size(diameter + 1, diameter + 1)) { canvas ->
            canvas.drawCircle(diameter / 2 + 0.5f, diameter / 2 + 0.5f, diameter / 2, fillPaint(color))
        }
        val data = GeoJson.collection(1) { _, out -> out.line(points).property("i", dot.key) }
        set(id, Group.lines, order.toFloat(), data, listOf(dot), DashedLayer(layerID) { layer, scale -> layer.setProperties(symbolSpacing(spacing / scale)) }) {
            listOf(
                SymbolLayer(layerID, id).withProperties(
                    symbolPlacement(Property.SYMBOL_PLACEMENT_LINE), symbolSpacing(spacing), iconImage(Expression.get("i")),
                    iconAllowOverlap(true), iconIgnorePlacement(true), iconPadding(0f),
                ),
            )
        }
    }

    /** 鐵路線：細外框＋兩色相間（臺鐵黑白、高鐵橘白）。外框、白底、色段三層疊起來 */
    fun setRailway(id: String, order: Int, lines: MapLines, width: Float, color: Color) {
        val inner = width - 2
        fun layer(name: String, w: Float, c: Color, cap: String) = LineLayer("$id.$name", id).withProperties(
            lineColor(c.toArgb()), lineWidth(w), lineCap(cap), lineJoin(Property.LINE_JOIN_ROUND),
        )
        set(id, Group.lines, order.toFloat(), lines.json, dash = DashedLayer.line("$id.dash", RAILWAY_DASH to RAILWAY_DASH, inner)) {
            listOf(
                layer("outline", width, color, Property.LINE_CAP_ROUND), layer("white", inner, Color.White, Property.LINE_CAP_ROUND),
                layer("dash", inner, color, Property.LINE_CAP_BUTT),
            )
        }
    }

    fun setDots(id: String, order: Int, dots: List<MapDot>) {
        val data = GeoJson.collection(dots.size) { i, out ->
            val d = dots[i]
            out.point(d.point).property("c", d.fill).property("k", d.ringColor).property("w", d.ring).property("r", d.diameter / 2 - d.ring).property("s", d.sort)
        }
        set(id, Group.lines, order.toFloat(), data) {
            listOf(
                CircleLayer("$id.layer", id).withProperties(
                    circleColor(Expression.toColor(Expression.get("c"))),
                    circleRadius(Expression.get("r")),
                    circleStrokeColor(Expression.toColor(Expression.get("k"))),
                    circleStrokeWidth(Expression.get("w")),
                    circleSortKey(Expression.get("s")),
                    circlePitchAlignment(Property.CIRCLE_PITCH_ALIGNMENT_VIEWPORT),
                ),
            )
        }
    }

    fun setAreas(id: String, order: Int, areas: List<MapArea>) {
        val data = GeoJson.collection(areas.size) { i, out -> out.polygon(areas[i].rings).property("c", areas[i].color) }
        set(id, Group.lines, order.toFloat(), data) {
            listOf(FillLayer("$id.layer", id).withProperties(fillColor(Expression.toColor(Expression.get("c"))), fillAntialias(true)))
        }
    }

    /** 虛線：MapLibre 的長度會在整數縮放級之間放大一倍，這裡反過來縮回去，看起來才一直一樣長 */
    private fun updateDashes(force: Boolean = false) {
        val style = style ?: return
        val step = ((camera.zoom - floor(camera.zoom)) * 8).roundToInt()
        for (overlay in overlays.values) {
            val dash = overlay.dash ?: continue
            if (!force && dash.step == step) continue
            val layer = style.getLayer(dash.layerID) ?: continue
            dash.step = step
            dash.update(layer, 2.0.pow(step / 8.0).toFloat())
        }
    }

    companion object {
        private const val MAX_IMAGES = 600

        /** 鐵路線每一段相間的長度 */
        private const val RAILWAY_DASH = 7f
    }
}

internal operator fun MapInsets.plus(o: MapInsets) = MapInsets(left + o.left, top + o.top, right + o.right, bottom + o.bottom)

internal val MapCamera.position: CameraPosition
    get() = CameraPosition.Builder().target(LatLng(center.lat, center.lon)).zoom(zoom).bearing(bearing).tilt(0.0).build()

/** 直接組出 GeoJSON 文字（比先建立一堆物件快，也好比對有沒有改變） */
internal object GeoJson {
    fun collection(count: Int, build: (Int, Writer) -> Unit): String {
        val out = Writer(StringBuilder(64 + count * 160))
        out.text.append("""{"type":"FeatureCollection","features":[""")
        for (i in 0 until count) {
            if (i > 0) out.text.append(',')
            out.begin()
            build(i, out)
            out.end()
        }
        out.text.append("]}")
        return out.text.toString()
    }

    class Writer(val text: StringBuilder) {
        private var hasProperty = false

        fun begin() {
            hasProperty = false
            text.append("""{"type":"Feature","geometry":""")
        }

        fun end() {
            if (!hasProperty) text.append(""","properties":{""")
            text.append("}}")
        }

        fun point(p: GeoPoint): Writer {
            text.append("""{"type":"Point","coordinates":""")
            coordinate(p)
            text.append('}')
            return this
        }

        fun line(points: List<GeoPoint>): Writer {
            text.append("""{"type":"LineString","coordinates":""")
            coordinates(points)
            text.append('}')
            return this
        }

        fun polygon(rings: List<List<GeoPoint>>): Writer {
            text.append("""{"type":"Polygon","coordinates":[""")
            rings.forEachIndexed { i, ring ->
                if (i > 0) text.append(',')
                coordinates(if (ring.isNotEmpty() && ring.first() != ring.last()) ring + ring.first() else ring)
            }
            text.append("]}")
            return this
        }

        private fun coordinates(points: List<GeoPoint>) {
            text.append('[')
            points.forEachIndexed { i, p ->
                if (i > 0) text.append(',')
                coordinate(p)
            }
            text.append(']')
        }

        private fun coordinate(p: GeoPoint) {
            text.append('[')
            number(p.lon)
            text.append(',')
            number(p.lat)
            text.append(']')
        }

        /** 小數 7 位（約 1 公分） */
        private fun number(value: Double) {
            val n = Math.round(value * 1e7)
            if (n < 0) text.append('-')
            val a = abs(n)
            text.append(a / 10_000_000).append('.')
            val fraction = (a % 10_000_000).toString()
            repeat(7 - fraction.length) { text.append('0') }
            text.append(fraction)
        }

        private fun key(name: String) {
            text.append(if (hasProperty) "," else ""","properties":{""").append('"').append(name).append("\":")
            hasProperty = true
        }

        fun property(name: String, value: String): Writer {
            key(name)
            text.append('"')
            for (c in value) when (c) {
                '"' -> text.append("\\\"")
                '\\' -> text.append("\\\\")
                '\n' -> text.append("\\n")
                else -> text.append(c)
            }
            text.append('"')
            return this
        }

        fun property(name: String, value: Float): Writer {
            key(name)
            text.append(value)
            return this
        }

        fun property(name: String, value: Offset): Writer {
            key(name)
            text.append('[').append(value.x).append(',').append(value.y).append(']')
            return this
        }

        fun property(name: String, value: Color): Writer = property(name, value.css)
    }
}
