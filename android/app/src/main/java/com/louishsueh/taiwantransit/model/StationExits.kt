package com.louishsueh.taiwantransit.model

import com.louishsueh.taiwantransit.persistence.AppResources
import com.louishsueh.taiwantransit.provider.metro.MetroNetwork
import kotlinx.serialization.Serializable
import kotlin.math.PI
import kotlin.math.cos
import kotlin.math.max
import kotlin.math.min
import kotlin.math.sqrt

/** 車站出口（座標依車站採用營運單位、TDX 或 OpenStreetMap）。 */
@Serializable
data class StationExit(
    /** 出口編號（「1」「2」「M3」…） */
    val ref: String,
    val lat: Double,
    val lon: Double,
    /** 出口通往的地標（目前地圖上不顯示） */
    val to: String? = null,
) {
    val id: String get() = ref
    val location: GeoPoint get() = GeoPoint(lat, lon)
}

/** 地下街出入口按商場分組，與各車站的站體及通道資料獨立。 */
@Serializable
class UndergroundMall(val name: String, val shortName: String, val exits: List<StationExit>) {
    @Serializable
    private class Dataset(val malls: List<UndergroundMall>)

    companion object {
        val bundled: List<UndergroundMall> by lazy { AppResources.json<Dataset>("underground_mall_exits.json")?.malls ?: emptyList() }
    }
}

/** 一個車站的站體與出口（捷運、臺鐵、高鐵共用同一種格式） */
@Serializable
data class StationExits(
    /** 哪一種車站：捷運用路網 ID（`MetroSystem.id`，合併前的，如「TRTC」）；臺鐵「TRA」；高鐵「THSR」 */
    val system: String,
    /** 站名（同路網資料裡的站名；高鐵不加「高鐵」） */
    val name: String,
    /** 各月台的中心線兩端 [[lat, lon], [lat, lon]]：每個月台沿它的方向畫一塊大廳（轉乘站各線月台方向不同時有好幾個） */
    val platforms: List<List<List<Double>>>? = null,
    val exits: List<StationExit>,
    val footprints: List<StationFootprint>? = null,
) {
    /** 對應地圖上車站的鍵（`system|name`） */
    val key: String get() = key(system, name)

    companion object {
        fun key(system: String, name: String): String = "$system|$name"
    }
}

/** 經地理校準的位置圖輪廓。第 i 個線型對應頂點 i 到下一點（最後一點接回第一點）。 */
@Serializable
data class StationFootprint(val ring: List<GeoPoint>, val edges: List<Edge>) {
    @Serializable
    enum class Edge { solid, dashed, open }

    val isValid: Boolean get() = ring.size >= 3 && ring.size == edges.size && ring.all { it.isValid }

    /** 把連續同線型的邊串成折線，讓虛線在轉角連續；開口只填色。 */
    fun lines(style: Edge): List<List<GeoPoint>> {
        if (!isValid) return emptyList()
        if (edges.all { it == style }) return listOf(ring + ring[0])
        return edges.indices.mapNotNull { i ->
            if (edges[i] != style || edges[(i + edges.size - 1) % edges.size] == style) return@mapNotNull null
            val line = arrayListOf(ring[i])
            var j = i
            do {
                j = (j + 1) % edges.size
                line += ring[j]
            } while (edges[j] == style)
            line
        }
    }
}

/**
 * 內建的車站站體與出口資料（`station_exits.json`）。
 * 之後新增捷運、臺鐵、高鐵車站時只要加資料，三張地圖（捷運路線圖、YouBike 地圖、大眾運輸地圖）都會自動畫出來。
 */
@Serializable
class StationExitData(val source: String, val stations: List<StationExits>) {
    companion object {
        val bundled: StationExitData? by lazy { AppResources.json("station_exits.json") }

        /** 內建資料以 `system|name` 查車站 */
        val bundledByKey: Map<String, StationExits> by lazy {
            HashMap<String, StationExits>().also { map -> bundled?.stations?.forEach { map.putIfAbsent(it.key, it) } }
        }

        /** 捷運站 ID → 原本的路網 ID：合併的路網（台北捷運＋機捷）裡分辨同名的車站（兩個「台北車站」、兩個「三重」） */
        val metroSystemByStationID: Map<String, String> by lazy {
            MetroNetwork.loadBundled(merged = false)?.systems?.flatMap { system -> system.stations.map { it.id to system.id } }?.toMap() ?: emptyMap()
        }

        /** 捷運路線圖上一個車站點對應的資料鍵；沒有站體資料時是 null */
        fun metroKey(stationIDs: List<String>, name: String, system: String): String? {
            val origin = stationIDs.firstNotNullOfOrNull { metroSystemByStationID[it] } ?: system
            return StationExits.key(origin, name).takeIf { it in bundledByKey }
        }
    }
}

/**
 * 地圖放大到單一車站時畫的「車站大廳＋出口通道」（都是經緯度多邊形，跟著地圖縮放）。
 *
 * - 大廳：每個月台一塊，沿月台方向的長方形，橫向移到地圖上的車站點（路線圖的線型跟實際月台會差幾公尺，對齊車站點看起來才一致；
 *   轉乘站的各月台因此都通過車站點，十字、T 字交會），長度涵蓋月台與接到這塊大廳的出口
 * - 通道：從離出口最近的大廳上的點，拉一條直的通道到出口
 */
class StationExitPlan(station: StationExits, center: GeoPoint) {
    val name: String = station.name
    val exits: List<StationExit> = station.exits
    val footprints: List<StationFootprint> = (station.footprints ?: emptyList()).filter { it.isValid }
    val concourses: List<List<GeoPoint>>
    val passages: List<List<GeoPoint>>

    /** 以車站點為原點的平面座標（公尺），x 向東、y 向北 */
    private data class Vec(val x: Double, val y: Double) {
        operator fun plus(o: Vec) = Vec(x + o.x, y + o.y)
        operator fun minus(o: Vec) = Vec(x - o.x, y - o.y)
        operator fun times(k: Double) = Vec(x * k, y * k)
        operator fun div(k: Double) = Vec(x / k, y / k)
        infix fun dot(o: Vec) = x * o.x + y * o.y
        val length: Double get() = sqrt(x * x + y * y)
        val normal: Vec get() = Vec(-y, x)
    }

    /** 一塊大廳：通過原點（車站點）、方向 `axis`，範圍 `lo..hi`（沿 axis 的公尺數） */
    private class Body(val axis: Vec, val lo: Double, val hi: Double) {
        /** 大廳上離 p 最近的點（往內縮 2 公尺，跟大廳重疊、接縫才不會露出來） */
        fun nearest(p: Vec): Vec {
            val half = concourseWidth / 2
            val t = min(max(p dot axis, lo + 2), hi - 2)
            val s = min(max(p dot axis.normal, -half + 2), half - 2)
            return axis * t + axis.normal * s
        }
    }

    init {
        if (footprints.isNotEmpty()) {
            concourses = emptyList()
            passages = emptyList()
        } else {
            val mPerLat = 110_540.0
            val mPerLon = 111_320.0 * cos(center.lat * PI / 180)
            fun local(g: GeoPoint) = Vec((g.lon - center.lon) * mPerLon, (g.lat - center.lat) * mPerLat)
            fun geo(v: Vec) = GeoPoint(center.lat + v.y / mPerLat, center.lon + v.x / mPerLon)
            val points = station.exits.map { local(it.location) }

            // 各月台的方向與範圍（沒有月台資料時，用最遠的兩個出口連線的方向）
            val platforms = (station.platforms ?: emptyList()).mapNotNull { platform ->
                val ends = platform.filter { it.size >= 2 }.map { local(GeoPoint(it[0], it[1])) }
                if (ends.size < 2 || (ends[1] - ends[0]).length <= 1) return@mapNotNull null
                val axis = (ends[1] - ends[0]).let { it / it.length }
                val t0 = ends[0] dot axis
                val t1 = ends[1] dot axis
                Body(axis, min(t0, t1), max(t0, t1))
            }.ifEmpty {
                val axis = farthestPair(points)?.let { (a, b) -> (b - a) / (b - a).length } ?: Vec(0.0, 1.0)
                listOf(Body(axis, 0.0, 0.0))
            }

            // 每個出口接到最近的那塊大廳；大廳長度延伸到涵蓋接到它的出口，最多比月台長 `maxExtension`
            val owner = points.map { p -> platforms.indices.minBy { (p - platforms[it].nearest(p)).length } }
            val bodies = platforms.mapIndexed { i, b ->
                val projections = points.filterIndexed { k, _ -> owner[k] == i }.map { it dot b.axis }
                Body(
                    axis = b.axis,
                    lo = max(min(b.lo, (projections.minOrNull() ?: b.lo) - endMargin), b.lo - maxExtension),
                    hi = min(max(b.hi, (projections.maxOrNull() ?: b.hi) + endMargin), b.hi + maxExtension),
                )
            }
            val half = concourseWidth / 2
            concourses = bodies.map { b ->
                val side = b.axis.normal * half
                listOf(b.axis * b.lo + side, b.axis * b.hi + side, b.axis * b.hi - side, b.axis * b.lo - side).map { geo(it) }
            }
            // 通道：所有大廳上離出口最近的點 → 出口
            passages = points.mapNotNull { p ->
                val start = bodies.map { it.nearest(p) }.minBy { (p - it).length }
                if ((p - start).length <= 1) null else rectangle(start, p, passageWidth).map { geo(it) }
            }
        }
    }

    companion object {
        /** 大廳寬度（公尺） */
        const val concourseWidth = 26.0

        /** 通道寬度（公尺） */
        const val passageWidth = 7.0

        /** 大廳最多比月台長出多少（公尺），避免很遠的出口把大廳拉得太長 */
        const val maxExtension = 60.0

        /** 大廳兩端比最外側的出口再多出一點（公尺） */
        const val endMargin = 4.0

        private fun farthestPair(points: List<Vec>): Pair<Vec, Vec>? {
            var best: Pair<Vec, Vec>? = null
            var bestDistance = 1.0
            for (i in points.indices) for (j in i + 1 until points.size) {
                val d = (points[j] - points[i]).length
                if (d > bestDistance) {
                    best = points[i] to points[j]
                    bestDistance = d
                }
            }
            return best
        }

        /** 從 a 到 b、寬 `width` 的長方形（b 端多延伸半個寬度，通道末端蓋得到出口標誌底下） */
        private fun rectangle(a: Vec, b: Vec, width: Double): List<Vec> {
            val d = (b - a).let { it / it.length }
            val n = d.normal * (width / 2)
            val end = b + d * (width / 2)
            return listOf(a + n, end + n, end - n, a - n)
        }
    }
}
