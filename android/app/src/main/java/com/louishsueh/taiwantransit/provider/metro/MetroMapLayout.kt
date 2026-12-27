package com.louishsueh.taiwantransit.provider.metro

import com.louishsueh.taiwantransit.model.GeoPoint
import java.util.concurrent.ConcurrentHashMap
import kotlin.math.PI
import kotlin.math.abs
import kotlin.math.cos
import kotlin.math.max
import kotlin.math.min
import kotlin.math.sqrt

/**
 * 地圖上車站圓點的位置：每站對齊到所屬路線的中心線；
 * 轉乘站若各線月台相距很近合成一個點，相距較遠則各畫一點並以轉乘連接線相連。
 */
class MetroMapLayout(system: MetroSystem, singleInterchangeDot: Boolean = false) {
    data class Dot(
        /** 第一個成員的站 ID */
        val id: String,
        val name: String,
        val point: GeoPoint,
        /** 這個點所在路線的顏色（多線共用一點時有多個） */
        val lineColors: List<String>,
        /** 站名有多條路線（轉乘站），用轉乘站樣式 */
        val isInterchange: Boolean,
        /** 同名車站的第一個點：顯示站名與時間／票價標籤 */
        val isPrimary: Boolean,
        val stationIDs: List<String>,
    )

    data class Link(val id: String, val points: List<GeoPoint>)

    val dots: List<Dot>
    val links: List<Link>

    fun primaryDot(name: String): Dot? = dots.firstOrNull { it.name == name && it.isPrimary }

    /** 月台很近、畫成同一個點的車站 */
    private class Cluster(id: String, point: GeoPoint, color: String) {
        val ids = arrayListOf(id)
        val points = arrayListOf(point)
        val colors = arrayListOf(color)
        val center: GeoPoint get() = centroid(points)

        fun add(id: String, point: GeoPoint, color: String) {
            ids += id
            points += point
            if (color !in colors) colors += color
        }
    }

    init {
        // 每個車站屬於哪一條路線
        val lineOfStation = HashMap<String, MetroLine>()
        for (line in system.lines) for (branch in line.branches) for (sid in branch) lineOfStation.putIfAbsent(sid, line)

        val dots = ArrayList<Dot>()
        val links = ArrayList<Link>()
        // 依站名分組，月台相近者合併
        val byName = system.stations.groupBy { if (singleInterchangeDot) displayName(it.id, it.name) else it.name }
        for ((name, members) in byName) {
            val lineIDs = members.mapNotNullTo(HashSet()) { lineOfStation[it.id]?.id }
            val isInterchange = lineIDs.size > 1

            val clusters = ArrayList<Cluster>()
            for (st in members) {
                // 每站對齊到所屬路線中心線
                val line = lineOfStation[st.id]
                val p = if (line != null) snap(st.location, line.segments) else st.location
                val color = line?.colorOf(st.id) ?: "#888888"
                val near = clusters.firstOrNull { it.center.distance(p) <= mergeDistance }
                if (near != null) near.add(st.id, p, color) else clusters += Cluster(st.id, p, color)
            }

            if (singleInterchangeDot && isInterchange) {
                val center = centroid(clusters.flatMap { it.points })
                val point = intersection(center, system.lines.filter { it.id in lineIDs }) ?: clusters.first().center
                // 路線沒有經過這個點的月台（例如南港展覽館、十四張各線不相交）：在自己的路線上另畫一個轉乘站圓點，
                // 再用轉乘連接線接到主要的點
                val (joined, separate) = clusters.partition { cluster ->
                    cluster.ids.all { id -> lineOfStation[id]?.let { distance(point, it.segments) <= onLineDistance } ?: true }
                }
                val main = joined.ifEmpty { clusters.take(1) }
                val rest = if (joined.isEmpty()) clusters.drop(1) else separate
                dots += Dot(main[0].ids[0], name, point, main.flatMap { it.colors }.distinct(), true, true, main.flatMap { it.ids })
                for (c in rest) {
                    dots += Dot(c.ids[0], name, c.center, c.colors, true, false, c.ids)
                    links += Link("link-$name-${c.ids[0]}", listOf(point, c.center))
                }
                continue
            }
            clusters.forEachIndexed { i, c -> dots += Dot(c.ids[0], name, c.center, c.colors, isInterchange, i == 0, c.ids) }
            // 多個點時，以轉乘連接線串起（從主要點依最近距離連接）
            if (clusters.size > 1) {
                val remaining = clusters.mapTo(ArrayList()) { it.center }
                val chain = arrayListOf(remaining.removeAt(0))
                while (remaining.isNotEmpty()) {
                    chain += remaining.removeAt(remaining.indices.minBy { remaining[it].distance(chain.last()) })
                }
                links += Link("link-$name", chain)
            }
        }
        this.dots = dots
        this.links = links
    }

    companion object {
        /** 月台距離在此範圍內視為同一個點（公尺） */
        const val mergeDistance = 35.0

        /** 對齊路線時最多移動的距離（公尺），超過表示資料異常、不移動 */
        const val maxSnapDistance = 80.0

        /** 轉乘站合成一點時，點離某線在此距離內（公尺）才算該線經過這個點 */
        const val onLineDistance = 30.0

        fun displayName(stationID: String, name: String): String = if (stationID == "TYMC-A1") "機捷台北車站" else name

        /** 找出車站附近實際相交的線段，避免把遠處的交點當成站點。 */
        private fun intersection(center: GeoPoint, lines: List<MetroLine>): GeoPoint? {
            val radius = 350.0
            val latPadding = radius / 110_540
            val lonPadding = radius / (111_320 * cos(center.lat * PI / 180))
            val nearby = lines.map { line ->
                line.segments.flatMap { path ->
                    path.zipWithNext().filter { (a, b) ->
                        min(a.lat, b.lat) <= center.lat + latPadding && max(a.lat, b.lat) >= center.lat - latPadding &&
                            min(a.lon, b.lon) <= center.lon + lonPadding && max(a.lon, b.lon) >= center.lon - lonPadding
                    }
                }
            }
            val unit = -1e-9..1 + 1e-9
            var best: GeoPoint? = null
            var bestDistance = radius
            for (i in nearby.indices) for (j in i + 1 until nearby.size) {
                for ((a, b) in nearby[i]) for ((c, d) in nearby[j]) {
                    val rx = b.lon - a.lon
                    val ry = b.lat - a.lat
                    val sx = d.lon - c.lon
                    val sy = d.lat - c.lat
                    val dx = c.lon - a.lon
                    val dy = c.lat - a.lat
                    val determinant = rx * sy - ry * sx
                    if (abs(determinant) <= 1e-15) continue
                    val t = (dx * sy - dy * sx) / determinant
                    val u = (dx * ry - dy * rx) / determinant
                    if (t !in unit || u !in unit) continue
                    val point = GeoPoint(a.lat + t * ry, a.lon + t * rx)
                    val distance = center.distance(point)
                    if (distance < bestDistance) {
                        best = point
                        bestDistance = distance
                    }
                }
            }
            return best
        }

        fun centroid(points: List<GeoPoint>): GeoPoint =
            if (points.isEmpty()) GeoPoint(0.0, 0.0) else GeoPoint(points.sumOf { it.lat } / points.size, points.sumOf { it.lon } / points.size)

        /** 點到折線的最短距離（公尺） */
        fun distance(p: GeoPoint, segments: List<List<GeoPoint>>): Double = p.distance(snap(p, segments, Double.POSITIVE_INFINITY))

        /** 把點投影到折線上最近的位置（區域平面近似，台灣範圍誤差可忽略）。 */
        fun snap(p: GeoPoint, segments: List<List<GeoPoint>>, maxMeters: Double = maxSnapDistance): GeoPoint {
            val mPerLat = 110_540.0
            val mPerLon = 111_320.0 * cos(p.lat * PI / 180)
            var bestX = 0.0
            var bestY = 0.0
            var bestD = Double.POSITIVE_INFINITY
            for (seg in segments) {
                for (i in 0 until seg.size - 1) {
                    val ax = (seg[i].lon - p.lon) * mPerLon
                    val ay = (seg[i].lat - p.lat) * mPerLat
                    val dx = (seg[i + 1].lon - p.lon) * mPerLon - ax
                    val dy = (seg[i + 1].lat - p.lat) * mPerLat - ay
                    val len2 = dx * dx + dy * dy
                    val t = if (len2 == 0.0) 0.0 else (-(ax * dx + ay * dy) / len2).coerceIn(0.0, 1.0)
                    val x = ax + t * dx
                    val y = ay + t * dy
                    val d = sqrt(x * x + y * y)
                    if (d < bestD) {
                        bestD = d
                        bestX = x
                        bestY = y
                    }
                }
            }
            return if (bestD == Double.POSITIVE_INFINITY || bestD > maxMeters) p
            else GeoPoint(p.lat + bestY / mPerLat, p.lon + bestX / mPerLon)
        }

        /** 每個路網只計算一次 */
        private val cache = ConcurrentHashMap<String, MetroMapLayout>()

        fun cached(system: MetroSystem, singleInterchangeDot: Boolean = false): MetroMapLayout =
            cache.getOrPut("${system.id}-${system.stations.size}-${system.lines.size}-$singleInterchangeDot") {
                MetroMapLayout(system, singleInterchangeDot)
            }
    }
}
