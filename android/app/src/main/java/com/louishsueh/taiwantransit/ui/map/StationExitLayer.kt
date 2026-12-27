package com.louishsueh.taiwantransit.ui.map

import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Rect
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Color
import com.louishsueh.taiwantransit.model.GeoPoint
import com.louishsueh.taiwantransit.model.StationExit
import com.louishsueh.taiwantransit.model.StationExitData
import com.louishsueh.taiwantransit.model.StationExitPlan
import com.louishsueh.taiwantransit.model.StationFootprint
import com.louishsueh.taiwantransit.model.UndergroundMall
import kotlin.math.ceil
import kotlin.math.max

/**
 * 地圖放大到車站時畫的「站體（大廳＋通道）＋出口標示」，捷運路線圖、YouBike 地圖、大眾運輸地圖共用這一份，
 * 三張地圖共用出口的顯示比例尺與樣式，可個別關閉站體圖層：
 *
 * - 放大到每點 `metersPerPoint` 公尺以內時出現，縮小就收起來
 * - 站體：官方輪廓用亮黃底、紅實線或虛線；推算的站體用黃底橘框
 * - 出口：紅字「出口1」；畫面上任兩個「出口N」會重疊時，全部改寫圈號（①②③），不會兩種寫法混在一起
 * - 地下街出口：紫色圓點與編號，按出口座標顯示；擠的時候跟車站出口一起改寫圈號
 * - 站名：一定顯示，先放在車站點正中間（站體上），會壓到出口文字或其他標示就往周圍找最近的空位
 *
 * 使用方式（每張地圖一個）：地圖停下來時呼叫 `update()`，再用 `placeNames(avoiding)` 決定有站體的車站站名放哪裡。
 * 畫出站體時（`isShown`）車站自己的圓點、編號牌要收起來。
 *
 * @param level 出口標示的層級（YouBike 站點等標示要蓋在出口上面時，用比這個大的層級）
 * @param bodyOrder 站體在線條圖層裡的順序：路線上面
 */
class StationExitLayer(
    private val controller: MapController, val stations: List<Station>, private val showsStationBody: Boolean = true, showsUndergroundMalls: Boolean = true,
    private val level: Int = MapLevel.exit, private val bodyOrder: Int = 60,
) {
    /** 地圖上一個有站體資料的車站 */
    class Station(
        /** 地圖上站名標示的 ID（同名車站的主要圓點） */
        val nameID: String,
        /** 地圖上顯示的站名 */
        val name: String,
        /** 車站點（站體以這裡為中心） */
        val point: GeoPoint,
        val plan: StationExitPlan,
    )

    /** 站名的位置：中心相對車站點的位移、在畫面上的範圍 */
    class NamePlace(val offset: Offset, val rect: Rect)

    private class Exit(val id: String, val exit: StationExit, val station: String, val mallShortName: String?) {
        /** TalkBack 念出來的名稱 */
        val title: String
            get() = if (mallShortName != null) "$station ${exit.ref} 號出口" else "${station}站 ${exit.ref}" + if (isNumbered(exit.ref)) " 號出口" else ""

        fun label(compact: Boolean): String {
            if (mallShortName == null) return text(exit.ref, compact)
            // 跟車站出口同一套縮寫：純數字編號平常寫「東區街9」，擠的時候改圈號（⑨，紫色跟紅色的車站出口分得開）
            if (exit.ref.toIntOrNull() == null) return exit.ref
            return if (compact) text(exit.ref, compact = true) else "$mallShortName${exit.ref}"
        }
    }

    var isShown = false
        private set
    private var isBodyDrawn = false
    private val malls: List<Exit> = if (!showsUndergroundMalls) emptyList() else UndergroundMall.bundled.flatMapIndexed { m, mall ->
        mall.exits.mapIndexed { i, exit -> Exit("mall.$m.$i", exit, mall.name, mall.shortName) }
    }
    private val stationExits: List<List<Exit>> = stations.mapIndexed { s, station -> station.plan.exits.mapIndexed { i, exit -> Exit("exit.$s.$i", exit, station.name, null) } }

    /**
     * 地圖停下來時呼叫：依比例尺顯示／隱藏站體與出口，再決定出口文字的寫法。
     * `enabled` 為 false（例如 YouBike 地圖的「標準」模式沒有畫車站）時一律收起來。
     * 回傳出口文字在畫面上的範圍（站名要避開）
     */
    fun update(enabled: Boolean = true): List<Rect> {
        val camera = controller.camera
        isShown = enabled && (stations.isNotEmpty() || malls.isNotEmpty()) && camera.metersPerPoint <= metersPerPoint
        updateBody()
        if (!isShown) {
            controller.setMarkers("exits", level, emptyList())
            return emptyList()
        }
        // 只放畫面（往外多半個畫面）裡的出口；地下街可橫跨多站，依各出口本身的座標判斷
        val near = camera.bounds.insetBy(-camera.size.width / 2, -camera.size.height / 2)
        val exits = stations.indices.filter { near.contains(camera.project(stations[it].point)) }.flatMap { stationExits[it] } +
            malls.filter { near.contains(camera.project(it.exit.location)) }
        // 用「出口1」寫會有任兩個重疊時，全部改寫圈號（①②③），同一個畫面不會兩種寫法混在一起
        val points = exits.map { camera.project(it.exit.location) }
        val area = camera.bounds.insetBy(-60f, -60f)
        val full = exits.indices.map { contentRect(points[it], exits[it].label(compact = false)).insetBy(-1f, 0f) }.filter { area.intersects(it) }
        val compact = full.indices.any { i -> (i + 1 until full.size).any { j -> full[i].intersects(full[j]) } }
        val labels = exits.map { it.label(compact) }
        controller.setMarkers(
            "exits", level,
            exits.indices.map { i ->
                val rect = contentRect(Offset.Zero, labels[i])
                MapMarker(exits[i].id, exits[i].exit.location, image(labels[i], isMall = exits[i].mallShortName != null), rect.center, label = exits[i].title)
            },
        )
        return exits.indices.map { contentRect(points[it], labels[it]) }
    }

    /**
     * 畫出站體的車站：站名一定要顯示，位置自己找——先放在車站點正中間（站體上），
     * 會壓到出口文字或其他標示時，再往下、上、右、左、斜角一圈一圈往外找空位；都找不到就放正中間。
     * 回傳每個車站（`Station.nameID`）的站名位置；沒有畫出站體時是空的
     */
    fun placeNames(avoiding: List<Rect>): Map<String, NamePlace> {
        if (!isShown) return emptyMap()
        val camera = controller.camera
        val result = HashMap<String, NamePlace>()
        val taken = ArrayList(avoiding)
        val area = camera.bounds.insetBy(-60f, -60f)
        for (station in stations) {
            val p = camera.project(station.point)
            if (!area.contains(p)) continue
            val size = StationNameStyle.labelSize(station.name)
            fun isFree(o: Offset): Boolean {
                val r = rectAround(p + o, size).insetBy(-2f, -1f)
                return taken.none { it.intersects(r) }
            }
            var offset = Offset.Zero
            if (!isFree(offset)) {
                search@ for (ring in 1..6) for (d in directions) {
                    val o = Offset(d.x * (size.width / 2 + 6) * ring, d.y * (size.height + 2) * ring)
                    if (isFree(o)) {
                        offset = o
                        break@search
                    }
                }
            }
            val rect = rectAround(p + offset, size)
            taken.add(rect)
            result[station.nameID] = NamePlace(offset, rect)
        }
        return result
    }

    // MARK: 站體

    /** 站體：先畫一層外框色、稍粗的形狀，再把同樣的形狀用底色蓋上去，大廳和通道合成一塊，只留外圍的框線 */
    private class Body(stations: List<Station>) {
        private val shapes = stations.flatMap { it.plan.concourses + it.plan.passages }
        private val footprints = stations.flatMap { it.plan.footprints }
        val outlineAreas = shapes.map { MapArea(listOf(it), outline) }
        val outlineLines = MapLines(shapes.map { MapLine(it + it[0], outline, 3f) })
        val fills = shapes.map { MapArea(listOf(it), fill) } + footprints.map { MapArea(listOf(it.ring), officialFill) }
        val solid = MapLines(footprints.flatMap { it.lines(StationFootprint.Edge.solid) }.map { MapLine(it, officialBorder, 1.25f) })
        val dashed = MapLines(footprints.flatMap { it.lines(StationFootprint.Edge.dashed) }.map { MapLine(it, officialBorder, 1.25f) })
    }

    private val body: Body? by lazy { if (showsStationBody) Body(stations) else null }

    private fun updateBody() {
        if (isShown == isBodyDrawn || !showsStationBody) return
        isBodyDrawn = isShown
        val body = body ?: return
        if (isShown) {
            controller.setAreas("exits.outline", bodyOrder, body.outlineAreas)
            controller.setLines("exits.outlineLines", bodyOrder + 1, body.outlineLines)
            controller.setAreas("exits.fill", bodyOrder + 2, body.fills)
            controller.setLines("exits.solid", bodyOrder + 3, body.solid, MapLineStyle(round = false))
            controller.setLines("exits.dashed", bodyOrder + 4, body.dashed, MapLineStyle(round = false, dash = 5f to 4f))
        } else {
            for (id in listOf("outline", "outlineLines", "fill", "solid", "dashed")) controller.remove("exits.$id")
        }
    }

    /** 不再使用這一組車站（換路網）時呼叫 */
    fun remove() {
        isShown = false
        updateBody()
        controller.remove("exits")
    }

    companion object {
        /** 放大到每點幾公尺以內時畫站體（手機直式寬約 1.2 公里，大約看得到相鄰的一兩站） */
        const val metersPerPoint = 3.0

        private val directions = listOf(
            Offset(0f, 1f), Offset(0f, -1f), Offset(1f, 0f), Offset(-1f, 0f), Offset(1f, 1f), Offset(-1f, 1f), Offset(1f, -1f), Offset(-1f, -1f),
        )

        // 站體與出口的配色：大廳、通道用黃底橘框（同捷運站內的車站位置圖），出口文字用紅字
        private val fill = Color(1f, 0.82f, 0.24f)
        private val outline = Color(0.86f, 0.52f, 0.05f)
        private val officialFill = Color(1f, 0.84f, 0f)
        private val officialBorder = Color(0.89f, 0.08f, 0.06f)
        private val textColor = Color(0.84f, 0.12f, 0.10f)
        private val mallColor = Color(0.44f, 0.21f, 0.64f)

        private val font = MapFont(13f, 800)
        private const val DOT = 8f
        private const val DOT_GAP = 2f
        private const val LABEL_HEIGHT = 18f

        /** 從地圖上的車站點找出有站體資料的車站 */
        fun stations(marks: List<TransitStationMark>): List<Station> = marks.mapNotNull { m ->
            val key = m.exitKey.takeIf { m.showsName } ?: return@mapNotNull null
            val data = StationExitData.bundledByKey[key] ?: return@mapNotNull null
            Station(m.id, m.name, m.point, StationExitPlan(data, m.point))
        }

        /** 這個鍵的車站有沒有站體資料（決定車站圓點要不要另外放一組） */
        fun hasExits(key: String?): Boolean = key != null && key in StationExitData.bundledByKey

        private val numbered = Regex("^[A-Za-z]?[0-9]{1,2}[A-Za-z]?$")

        /** 出口是編號（「1」「M3」「2A」）還是名稱（臺鐵「前站」「後站出口」） */
        fun isNumbered(ref: String): Boolean = numbered.matches(ref)

        /**
         * 編號：「出口1」，擠的時候縮寫成圈號數字（③），跟旁邊的「出口2」才不會連成「出口23」；沒有圈號的編號（如 M3）照原樣。
         * 名稱（臺鐵「前站」）兩種情況都照原名
         */
        fun text(ref: String, compact: Boolean): String {
            if (!isNumbered(ref)) return ref
            if (!compact) return "出口$ref"
            val n = ref.toIntOrNull() ?: return ref
            return if (n in 1..20) (0x2460 + n - 1).toChar().toString() else ref
        }

        private fun labelWidth(text: String): Float = ceil(MapText.width(text, font)) + 4

        /** 地圖座標對齊圓心，避讓範圍包含文字和圓點。 */
        fun contentRect(at: Offset, text: String): Rect {
            val width = max(labelWidth(text), DOT)
            return Rect(at.x - width / 2, at.y - DOT / 2 - DOT_GAP - LABEL_HEIGHT, at.x + width / 2, at.y + DOT / 2)
        }

        /** 出口圓點置於座標上，紅字或圈號顯示在圓點上方 */
        private fun image(text: String, isMall: Boolean): MapImage {
            val rect = contentRect(Offset.Zero, text)
            return MapImage("exit.${if (isMall) "m" else "s"}.$text", Size(rect.width, rect.height)) { canvas ->
                val x = rect.width / 2
                val color = if (isMall) mallColor else textColor
                val baseline = LABEL_HEIGHT / 2 + font.size * 0.365f
                MapText.drawHalo(canvas, text, x, baseline, font, Color.White, font.size * 0.22f)
                MapText.draw(canvas, text, x, baseline, font, color)
                val y = rect.height - DOT / 2
                canvas.drawCircle(x, y, DOT / 2, fillPaint(Color.White))
                canvas.drawCircle(x, y, DOT / 2 - 1, fillPaint(color))
            }
        }
    }
}
