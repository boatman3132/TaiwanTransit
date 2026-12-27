package com.louishsueh.taiwantransit.feature.route

import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Color
import com.louishsueh.taiwantransit.model.GeoPoint
import com.louishsueh.taiwantransit.ui.map.MapCamera
import com.louishsueh.taiwantransit.ui.map.MapImage
import com.louishsueh.taiwantransit.ui.map.MapLine
import com.louishsueh.taiwantransit.ui.map.MapMarker
import com.louishsueh.taiwantransit.ui.map.MapPoint
import com.louishsueh.taiwantransit.ui.map.fillPaint
import com.louishsueh.taiwantransit.ui.map.insetBy
import com.louishsueh.taiwantransit.ui.map.intersects
import com.louishsueh.taiwantransit.ui.map.rectAround
import kotlin.math.PI
import kotlin.math.atan2
import kotlin.math.ceil
import kotlin.math.max
import kotlin.math.min
import kotlin.math.roundToInt

/** 路線上指向行駛方向的箭頭紋（＞＞＞＞）的樣式：主題色的粗線，裡面一路排著白色箭頭，箭頭尖端指向公車前進的方向。 */
object RouteArrowStyle {
    /** 底下主題色路線的寬度（dp） */
    const val lineWidth = 10f

    /** 相鄰兩個箭頭的間距（dp） */
    const val spacing = 13.0

    /** 箭頭的半高（往路線兩側各伸出多少，dp） */
    const val halfHeight = 3.5f

    /** 箭頭尖端比兩個尾端往前多少（dp）：約 45 度 */
    const val depth = 3.5f

    /** 箭頭的粗細（沿著路線量，dp） */
    const val thickness = 3.6f

    /** 一次最多畫幾個箭頭：再多表示地圖縮得很小，箭頭小到看不見，不畫 */
    const val maxCount = 20_000

    /** 稀疏路段（只有普通車、沒有區間車的淺色路段）每幾個箭頭只畫一個 */
    const val sparseEvery = 3

    /** 一個箭頭：尖端朝上（跟著路線方向旋轉），路線上的點在圖的正中間 */
    val image = MapImage("route.arrow", Size(8f, 12f)) { canvas ->
        // 六個角（沿線方向 along、側向 side），尖端朝前
        val d = depth
        val k = thickness
        val h = halfHeight
        val path = android.graphics.Path()
        val shape = listOf(-d / 2 to h, -d / 2 + k to h, d / 2 + k to 0f, -d / 2 + k to -h, -d / 2 to -h, d / 2 to 0f)
        shape.forEachIndexed { i, (along, side) -> if (i == 0) path.moveTo(4 + side, 6 - along) else path.lineTo(4 + side, 6 - along) }
        path.close()
        canvas.drawPath(path, fillPaint(Color.White))
    }
}

/**
 * 公車路線的線型：主題色粗線（可分段不同顏色）＋上面一路排著的白色箭頭。
 *
 * 和捷運線走同一條路的地方會移到捷運線旁邊（見 `RouteLanes`）。要移多少依螢幕點數決定，所以地圖縮放後要用新的 `unit` 重新算。
 *
 * @param parts 由下往上畫的線段
 * @param sparse 箭頭畫稀疏一點的路段
 */
class RouteLine(val lanes: RouteLanes, parts: List<Part>, sparse: List<List<GeoPoint>>) {
    class Part(val points: List<GeoPoint>, val color: Color, /** 線寬（dp） */ val width: Float)

    private class Located(val part: Part, val range: ClosedFloatingPointRange<Double>?)

    private val parts: List<Located>
    private val sparseRanges: List<ClosedFloatingPointRange<Double>>

    init {
        /** 同一種線段依行駛順序排：下一段從上一段結束的地方往後找 */
        fun ranges(list: List<List<GeoPoint>>): List<ClosedFloatingPointRange<Double>?> {
            var start = 0.0
            return list.map { points ->
                val s = if (points.size >= 2) lanes.locate(points, start) else null
                if (s == null || s.last() <= s.first()) return@map null
                start = s.last()
                s.first()..s.last()
            }
        }
        val usable = parts.filter { it.points.size >= 2 }
        val located = arrayOfNulls<ClosedFloatingPointRange<Double>>(usable.size)
        for (indices in usable.indices.groupBy { usable[it].color }.values) {
            ranges(indices.map { usable[it].points }).forEachIndexed { i, range -> located[indices[i]] = range }
        }
        this.parts = usable.mapIndexed { i, part -> Located(part, located[i]) }
        sparseRanges = ranges(sparse).filterNotNull()
    }

    /** 兩線中心至少隔多少地圖點（縮得很小時最多 500 公尺，不然線會離馬路太遠） */
    fun target(unit: Double): Double = min(RouteLanes.separation * unit, 500 / lanes.route.metersPerMapPoint)

    /** 一個螢幕點等於 `unit` 個地圖點時要畫的線 */
    fun strokes(unit: Double): List<MapLine> = parts.map { item ->
        val points = if (lanes.isEmpty || item.range == null) item.part.points
        else lanes.displayPath(item.range.start, item.range.endInclusive, target(unit)).map { it.geo }
        MapLine(points, item.part.color, item.part.width)
    }

    /** 某個縮放比例下，箭頭沿著哪條線排、哪些路段排得稀疏 */
    private class Arrows(val path: RoutePath, val sparse: List<ClosedFloatingPointRange<Double>>)

    private fun arrows(unit: Double): Arrows {
        val shifted = if (lanes.isEmpty) null else RoutePath.of(lanes.displayPath(target(unit)))
        shifted ?: return Arrows(lanes.route, sparseRanges)
        // 稀疏路段的範圍換成移好之後的距離
        fun converted(s: Double): Double {
            val i = lanes.stations.indexOfFirst { it >= s }.let { if (it < 0) lanes.stations.size - 1 else it }
            return shifted.cumulative[min(i, shifted.cumulative.size - 1)]
        }
        return Arrows(shifted, sparseRanges.map { r -> converted(r.start).let { a -> a..max(converted(r.endInclusive), a) } })
    }

    /** 畫面附近的白色箭頭。位置只由「離起點多遠」決定，移動地圖時不會跳動 */
    fun arrowMarkers(camera: MapCamera): List<MapMarker> {
        val arrows = arrows(camera.unit)
        val route = arrows.path
        val step = RouteArrowStyle.spacing * camera.unit
        if (route.total / step >= RouteArrowStyle.maxCount) return emptyList()
        val area = camera.bounds.insetBy(-camera.size.width * MARGIN, -camera.size.height * MARGIN)
        val points = route.points
        val shown = points.map { camera.project(it) }
        val result = ArrayList<MapMarker>()
        for (i in 0 until points.size - 1) {
            val a = shown[i]
            val b = shown[i + 1]
            val box = rectAround(Offset((a.x + b.x) / 2, (a.y + b.y) / 2), Size(kotlin.math.abs(a.x - b.x) + 2, kotlin.math.abs(a.y - b.y) + 2))
            if (!box.intersects(area)) continue
            // 第 n 個箭頭在 (n + 0.5) × step 的位置：找出落在這一段 [s0, s1) 裡的
            var s = (ceil(route.cumulative[i] / step - 0.5) + 0.5) * step
            while (s < route.cumulative[i + 1]) {
                val at = s
                s += step
                val n = (at / step - 0.5).roundToInt()
                if (n % RouteArrowStyle.sparseEvery != 0 && arrows.sparse.any { at in it }) continue
                val center = route.pointAt(at)
                if (!area.contains(camera.project(center))) continue
                // 前後各取半個間距算方向，轉彎處的箭頭比較順
                val back = route.pointAt(at - step / 2)
                val ahead = route.pointAt(at + step / 2)
                if (back.distance(ahead) <= 0) continue
                val degrees = atan2(ahead.x - back.x, back.y - ahead.y) * 180 / PI
                result += MapMarker("$n", center.geo, RouteArrowStyle.image, rotation = degrees.toFloat())
            }
        }
        return result
    }

    /** 站點、公車的位置：路線移到捷運線旁邊的路段，跟著一起移。`s`：在路線上離起點多遠 */
    fun shifted(point: MapPoint, s: Double?, unit: Double): MapPoint = if (s == null || lanes.isEmpty) point else point.moved(lanes.shift(s, target(unit)))

    companion object {
        /** 畫面外多算幾個畫面的箭頭 */
        const val MARGIN = 0.5f
    }
}
