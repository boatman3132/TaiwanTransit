package com.louishsueh.taiwantransit.ui.map

import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Rect
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Color
import com.louishsueh.taiwantransit.model.GeoPoint
import com.louishsueh.taiwantransit.provider.metro.MetroNetwork
import com.louishsueh.taiwantransit.provider.rail.AlishanNetwork
import com.louishsueh.taiwantransit.provider.rail.THSRNetwork
import com.louishsueh.taiwantransit.provider.rail.TRANetwork
import com.louishsueh.taiwantransit.ui.colorHex
import com.louishsueh.taiwantransit.ui.colorLine
import kotlin.math.abs
import kotlin.math.hypot
import kotlin.math.ln
import kotlin.math.max
import kotlin.math.min

/**
 * 鐵路線：鐵道地圖常見的「細黑框＋兩色相間」樣式（臺鐵黑白、高鐵橘白）。
 *
 * 線寬、相間長度、往旁邊平移的距離都以螢幕點數計算，縮放地圖時看起來一樣粗。
 * 每個轉折點可以帶一個平移比例（0～1）：跟另一條鐵路共用路廊的路段（例如高鐵與臺鐵在台北地下段）
 * 往行進方向左側平移 `shift`，兩條線就並排顯示、不會互相蓋住；比例在路段兩端漸變，線不會突然跳開。
 */
class Railway(
    segments: List<List<GeoPoint>>, val width: Float, val color: Color,
    /** 每個點的平移比例（0：在原位，1：平移 `shift`）；空的就是都不平移 */
    private val shifts: List<List<Double>> = emptyList(),
    /** 共用路廊時往左平移多少（dp） */
    private val shift: Float = 0f,
) {
    private val segments = segments.map { seg -> seg.map { MapPoint(it) } }
    val moves: Boolean = shift != 0f && shifts.any { list -> list.any { it > 0 } }

    /** 不平移時的線（或平移的比例都是 0） */
    val original: MapLines by lazy { MapLines(this.segments.map { seg -> MapLine(seg.map { it.geo }, color, width) }) }

    /** 一個螢幕點等於 `unit` 個地圖點時的線 */
    fun lines(unit: Double): MapLines {
        if (!moves) return original
        val distance = shift * unit
        return MapLines(
            segments.mapIndexed { i, pts ->
                val ratios = shifts.getOrNull(i)
                MapLine(
                    pts.mapIndexed { j, p ->
                        val f = ratios?.getOrNull(j) ?: 0.0
                        if (f <= 0) return@mapIndexed p.geo
                        // 前後兩點的方向當切線，往左手邊（地圖點座標 y 向下）平移
                        val a = pts[max(j - 1, 0)]
                        val b = pts[min(j + 1, pts.size - 1)]
                        val dx = b.x - a.x
                        val dy = b.y - a.y
                        val len = hypot(dx, dy)
                        if (len <= 0) p.geo else MapPoint(p.x + dy / len * distance * f, p.y - dx / len * distance * f).geo
                    },
                    color, width,
                )
            },
        )
    }
}

/** 把鐵路線畫在一張地圖上；有平移的線在縮放後重新換算 */
class RailwayLayer(private val controller: MapController, private val id: String, private val order: Int, private val rail: Railway) {
    private var unit = 0.0

    /** 地圖移動中（`settled` 是 false）只有比例差得夠多才重算 */
    fun update(settled: Boolean) {
        val now = controller.camera.unit
        if (unit > 0) {
            if (!rail.moves) return
            if (abs(ln(now / unit)) <= (if (settled) 0.001 else 0.08)) return
        }
        unit = now
        controller.setRailway(id, order, rail.lines(now), rail.width, rail.color)
    }

    fun remove() {
        controller.remove(id)
        unit = 0.0
    }
}

/** 大眾運輸圖層（App 內建路網，只建立一次） */
object TransitMapLayers {
    /** 捷運路線 */
    val metroLines: MapLines by lazy {
        MapLines(
            MetroNetwork.loadBundled()?.systems.orEmpty().flatMap { system ->
                system.lines.flatMap { line ->
                    line.styledPaths.flatMap { path ->
                        val color = colorLine(path.color)
                        path.segments.filter { it.size >= 2 }.map { MapLine(it, color, MetroMapStyle.lineWidth) }
                    }
                }
            },
        )
    }

    private val traColor = Color(0.1f, 0.1f, 0.1f)

    private fun tra(main: Boolean): Railway =
        Railway(TRANetwork.shared?.lines.orEmpty().filter { it.main == main }.flatMap { it.segments }, if (main) 5f else 4f, traColor)

    /** 臺鐵：單色的細線（附近站牌地圖用） */
    val plainTRALines: List<MapLine> by lazy {
        TRANetwork.shared?.lines.orEmpty().flatMap { line ->
            line.segments.filter { it.size >= 2 }.map { MapLine(it, colorHex(line.color), if (line.main) 3.5f else 2.5f) }
        }
    }

    /** 臺鐵：支線細一點、幹線畫在支線上面 */
    val traRailways: List<Railway> by lazy { listOf(tra(main = false), tra(main = true)) }

    /** 阿里山林業鐵路（762 mm 窄軌）：線寬同臺鐵支線。平移 5，跟臺鐵幹線（線寬 5）並排、中間留一點縫 */
    private val alishan: Railway by lazy { AlishanNetwork.shared.let { Railway(it.segments, 4f, colorHex(AlishanNetwork.color), it.shifts, 5f) } }

    /** 線寬 5：平移 5.5，跟臺鐵幹線剛好並排、中間留一點縫 */
    private val hsr: Railway by lazy { THSRNetwork.shared.let { Railway(it.segments, 5f, colorHex(THSRNetwork.color), it.shifts, 5.5f) } }

    /**
     * 大眾運輸地圖的鐵路線：臺鐵黑白相間、高鐵橘白相間、阿里山林業鐵路紅白相間（見 `Railway`）。
     * 高鐵跟臺鐵共用路廊的路段（台北地下段、新竹、苗栗、台南、左營）、林鐵出嘉義站的一小段畫在臺鐵旁邊，兩條線並排
     */
    val railways: List<Railway> by lazy { traRailways + alishan + hsr }

    /** 先在背景把路網整理好，第一次打開地圖才不會卡 */
    fun prepare() {
        metroLines.json
        for (rail in traRailways) rail.original.json
        TransitStationMark.all
    }
}

/** 捷運、臺鐵、高鐵的編號牌與站名（YouBike、公車路線、大眾運輸地圖共用） */
object TransitNameLayout {
    /** `marks` 記下牌子在畫面上的高度（站名放在它下面）；`rects` 是站名、出口要避開的範圍 */
    class Badges(val markers: List<MapMarker>, val marks: List<TransitStationMark>, val rects: List<Rect>, val placed: Map<String, MetroBadgeLayout.Placement>) {
        companion object {
            val none = Badges(emptyList(), emptyList(), emptyList(), emptyMap())
        }
    }

    /** 放好捷運車站的編號牌 */
    fun badges(camera: MapCamera, marks: List<TransitStationMark>, size: MetroBadgeSize, avoiding: List<Rect> = emptyList()): Badges {
        val items = marks.mapNotNull { it.badgeItem }
        return sized(marks, items, MetroBadgeLayout.layout(camera, items, size, avoiding), null)
    }

    /** 大眾運輸地圖：規則同捷運頁——整個路網的站碼都放得下才顯示，否則全部是圓點，再縮小就只留進出站人數多的車站（`showsCodes` 是 false） */
    fun badgesAllOrDots(camera: MapCamera, marks: List<TransitStationMark>, showsCodes: Boolean): Badges {
        val items = marks.mapNotNull { it.badgeItem }
        return sized(marks, items, MetroBadgeLayout.allOrDots(camera, items, showsCodes), MetroMapStyle.lineWidth)
    }

    /** `hiddenHeight`：沒畫牌子的車站，站名離車站點多遠（null 時照圓點大小） */
    private fun sized(marks: List<TransitStationMark>, items: List<MetroBadgeLayout.Item>, placed: Map<String, MetroBadgeLayout.Placement>, hiddenHeight: Float?): Badges = Badges(
        MetroBadgeLayout.markers(placed, items),
        marks.map { if (it.badge == null) it else it.copy(badgeHeight = placed[it.id]?.rect?.height ?: hiddenHeight ?: it.size) },
        // 內縮 1：站名剛好貼在自己的牌子下面，不算壓到
        placed.values.map { it.rect.insetBy(1f, 1f) }, placed,
    )

    /** `fixed` 一定顯示，`others` 太擠時會收掉一些（見 `StationNameLayout.declutter`） */
    class Names(val fixed: List<MapMarker>, val others: List<MapMarker>) {
        /** @param required 其他一定顯示、站名不能靠太近的標示 */
        fun shown(camera: MapCamera, required: List<Rect> = emptyList()): List<MapMarker> =
            fixed + StationNameLayout.declutter(camera, others, required + fixed.map { rectAround(camera.project(it.point) + it.offset, it.image.size) })
    }

    /**
     * 站名。
     *
     * @param fixed 顯示出口的車站（標示 ID → 站名中心相對車站點的位移），站名一定顯示在這個位置
     * （見 `StationExitLayer.placeNames`）；其他站名依 `StationNameLayout` 挑選，並避開 `avoiding`
     * @param movesKeyNames 站名正下方放不下時改放旁邊（大眾運輸地圖，同捷運頁）
     */
    fun names(
        camera: MapCamera, region: MapRegion, marks: List<TransitStationMark>, look: StationNameStyle.Look, fixed: Map<String, Offset> = emptyMap(),
        avoiding: List<Rect> = emptyList(), movesKeyNames: Boolean = false, badges: Badges = Badges.none,
    ): Names {
        fun marker(id: String, name: String, point: GeoPoint, offset: Offset) = MapMarker(id, point, StationNameStyle.image(name, look), offset, label = name)
        val always = ArrayList<MapMarker>()
        if (fixed.isNotEmpty()) for (mark in marks) fixed[mark.id]?.let { always += marker(mark.id, mark.name, mark.point, it) }
        var candidates = marks.filter { it.showsName && it.id !in fixed }.map { if (movesKeyNames) it.tieredNameCandidate else it.nameCandidate }
        val taken = ArrayList(avoiding)
        if (movesKeyNames) {
            // 正下方被擋住時改放四周找得到空位的地方（國外車站很多，只有大站這樣排）；編號牌挪開過的車站，站名跟著牌子走
            val (first, others) = candidates.partition { it.isKey || it.priority != null }
            candidates = others
            val names = StationNameLayout.placeAround(
                first, region, camera.bounds, taken, badge = { c -> badges.placed[c.id]?.rect?.size ?: Size(c.dotSize, c.dotSize) },
                shift = { c -> badges.placed[c.id]?.offset ?: Offset.Zero }, project = camera::project,
            )
            for (name in names) {
                always += marker(name.candidate.id, name.candidate.name, name.candidate.point, name.offset)
                taken.add(name.rect)
            }
        }
        val others = StationNameLayout.place(candidates, region, avoiding = taken, project = camera::project)
            .map { marker(it.id, it.name, it.point, Offset(0f, StationNameStyle.centerOffset(it.name, it.dotSize))) }
        return Names(always, others)
    }
}

/** 放大到車站時的站名位置：另外避開畫面上的車站圓點（捷運編號牌的範圍由呼叫端放在 `avoiding`） */
fun StationExitLayer.placeNames(avoiding: List<Rect>, marks: List<TransitStationMark>, camera: MapCamera): Map<String, StationExitLayer.NamePlace> {
    if (!isShown) return emptyMap()
    val dots = marks.filter { it.badge == null }.map { rectAround(camera.project(it.point), Size(it.size, it.size)) }.filter { camera.bounds.contains(it.center) }
    return placeNames(avoiding + dots)
}
