package com.louishsueh.taiwantransit.feature.route

import com.louishsueh.taiwantransit.model.GeoPoint
import com.louishsueh.taiwantransit.provider.metro.MetroNetwork
import com.louishsueh.taiwantransit.ui.map.MapPoint
import com.louishsueh.taiwantransit.ui.map.MetroMapStyle
import kotlin.math.abs
import kotlin.math.ceil
import kotlin.math.floor
import kotlin.math.hypot
import kotlin.math.max
import kotlin.math.min

/** 平面向量（地圖點） */
data class Vec(val x: Double, val y: Double) {
    operator fun plus(o: Vec) = Vec(x + o.x, y + o.y)
    operator fun minus(o: Vec) = Vec(x - o.x, y - o.y)
    operator fun times(k: Double) = Vec(x * k, y * k)
    fun dot(o: Vec): Double = x * o.x + y * o.y
    val length: Double get() = hypot(x, y)

    companion object {
        val zero = Vec(0.0, 0.0)
    }
}

/**
 * 公車路線和捷運路線走同一條路時，讓公車線平行移到捷運線旁邊，兩條線都看得到。
 *
 * 捷運線固定不動。公車線上每一點先記下：離捷運線多遠、往哪一側移（建立時算一次）；
 * 實際要移多少由「兩條線中心至少隔幾個螢幕點」決定，所以縮放地圖後重新換算即可：
 * 放大到馬路本來就分得開時不會多移，縮小時也不會疊在一起。
 * 預設移到行駛方向的右側（台灣靠右行駛），去回程走同一條路時會分在捷運線兩邊。
 */
class RouteLanes(val route: RoutePath, metro: MetroSegmentIndex = MetroSegmentIndex.shared) {
    /** 線上一點要怎麼移 */
    class Offset(
        /** 往哪個方向移（單位向量，地圖點座標） */
        val normal: Vec = Vec.zero,
        /** 目前在捷運線那一側多遠（地圖點；負值表示在另一側） */
        val distance: Double = 0.0,
        /** 0：不移、1：移到完全分開 */
        val weight: Double = 0.0,
    ) {
        /** 兩線至少隔 `target` 地圖點時要移多少 */
        fun shift(target: Double): Vec = if (weight > 0) normal * (weight * max(target - distance, 0.0)) else Vec.zero
    }

    /** 路線切成小段後每個點離起點多遠（地圖點） */
    val stations: DoubleArray
    val offsets: List<Offset>

    init {
        val step = max(25 / route.metersPerMapPoint, route.total / 6_000)
        // 原本的轉折點都保留，長的線段再切細
        val s = ArrayList<Double>()
        for (i in 0 until route.cumulative.size - 1) {
            val a = route.cumulative[i]
            val b = route.cumulative[i + 1]
            if (b <= a) continue
            val n = max(ceil((b - a) / step).toInt(), 1)
            for (k in 0 until n) s.add(a + (b - a) * k / n)
        }
        s.add(route.total)
        stations = s.toDoubleArray()
        offsets = offsets(route, stations, metro)
    }

    val isEmpty: Boolean = offsets.none { it.weight > 0 }

    private class Match(
        /** 捷運線在行駛方向上的單位向量 */
        val direction: Vec,
        /** 在捷運線右側多遠（地圖點） */
        val right: Double,
        val foot: Vec,
    )

    /** 路線上離起點 `s` 的地方要移多少 */
    fun shift(s: Double, target: Double): Vec {
        if (stations.isEmpty() || stations.last() <= 0) return Vec.zero
        var lo = 0
        var hi = stations.size - 1
        while (hi - lo > 1) {
            val mid = (lo + hi) / 2
            if (stations[mid] <= s) lo = mid else hi = mid
        }
        val length = stations[hi] - stations[lo]
        val t = if (length > 0) ((s - stations[lo]) / length).coerceIn(0.0, 1.0) else 0.0
        return offsets[lo].shift(target) * (1 - t) + offsets[hi].shift(target) * t
    }

    /** 路線上離起點 `s` 的位置（已移到捷運線旁邊） */
    fun pointAt(s: Double, target: Double): MapPoint = route.pointAt(s).moved(shift(s, target))

    /** 整條路線移好後的線型 */
    fun displayPath(target: Double): List<MapPoint> = if (isEmpty) route.points else stations.map { pointAt(it, target) }

    /**
     * 路線的某一段（依序的點）對應到路線上的距離；離路線太遠（另外繞行的路）回 null
     *
     * @param after 路線繞回同一條路時，從離起點多遠的地方開始找
     */
    fun locate(part: List<GeoPoint>, after: Double = 0.0): List<Double>? {
        val slack = 5 / route.metersPerMapPoint
        var hint = after
        val result = ArrayList<Double>(part.size)
        for (p in part) {
            val hit = route.project(MapPoint(p), hint, slack)
            if (hit.distance > slack * 2) return null
            result.add(hit.s)
            hint = hit.s
        }
        return result
    }

    /** 路線 `from`～`to` 之間移好後的線型 */
    fun displayPath(from: Double, to: Double, target: Double): List<MapPoint> {
        val inside = stations.filter { it > from && it < to }
        return (listOf(from) + inside + to).map { pointAt(it, target) }
    }

    companion object {
        /** 離捷運線這麼近（公尺）、方向又差不多，才算走在同一條路上 */
        const val corridor = 45.0

        /** 方向差在 30 度內算平行 */
        const val minCosine = 0.866

        /** 平行不到這個長度（公尺）的不移（只是穿過路口） */
        const val minRun = 90.0

        /** 中間斷開不到這個長度（公尺）的算同一段 */
        const val maxGap = 120.0

        /** 離開捷運線後，在這段距離（公尺）內漸漸回到原本的路上 */
        const val exitLength = 120.0

        /** 兩條線中心至少隔幾個螢幕點：捷運線半寬＋縫隙＋公車線半寬 */
        const val separation = MetroMapStyle.lineWidth / 2.0 + 1.5 + RouteArrowStyle.lineWidth / 2.0

        private fun offsets(route: RoutePath, stations: DoubleArray, metro: MetroSegmentIndex): List<Offset> {
            val result = MutableList(stations.size) { Offset() }
            val m = route.metersPerMapPoint
            val points = stations.map { s -> route.pointAt(s).let { Vec(it.x, it.y) } }
            if (points.size < 2) return result

            // 1. 每個點找最近、方向差不多的捷運線段
            val matches: List<Match?> = points.indices.map { i ->
                val d = points[min(i + 1, points.size - 1)] - points[max(i - 1, 0)]
                val len = d.length
                if (len <= 0) return@map null
                val hit = metro.nearest(points[i], d * (1 / len), corridor / m, minCosine) ?: return@map null
                val right = Vec(-hit.direction.y, hit.direction.x)
                Match(hit.direction, (points[i] - hit.foot).dot(right), hit.foot)
            }

            // 2. 連續的點合成一段（中間短暫斷開的接起來）
            var runs = ArrayList<IntRange>()
            for (i in matches.indices) {
                if (matches[i] == null) continue
                val last = runs.lastOrNull()
                if (last != null && (stations[i] - stations[last.last]) * m <= maxGap) runs[runs.size - 1] = last.first..i else runs.add(i..i)
            }
            runs = runs.filterTo(ArrayList()) { (stations[it.last] - stations[it.first]) * m >= minRun }

            runs.forEachIndexed { index, run ->
                val inside = run.mapNotNull { matches[it] }
                // 3. 整段移到同一側：明顯在捷運線左邊的就往左，其他一律往右
                val mean = inside.sumOf { it.right } / inside.size * m
                val side = if (mean < -12) -1.0 else 1.0
                fun offset(match: Match) = Offset(Vec(-match.direction.y, match.direction.x) * side, match.right * side, 1.0)
                var previous = run.first
                for (i in run) {
                    val match = matches[i] ?: continue
                    result[i] = offset(match)
                    // 斷開的地方由兩端內插
                    if (i - previous > 1) {
                        val a = result[previous]
                        val b = result[i]
                        for (k in previous + 1 until i) {
                            val t = (stations[k] - stations[previous]) / max(stations[i] - stations[previous], 1e-9)
                            val n = a.normal * (1 - t) + b.normal * t
                            val len = n.length
                            result[k] = Offset(if (len > 1e-6) n * (1 / len) else b.normal, a.distance * (1 - t) + b.distance * t, 1.0)
                        }
                    }
                    previous = i
                }
                // 4. 兩端離開捷運線的路段：轉往同一側時自然離遠；直走（捷運線轉走）時漸漸回到原位；轉往另一側時直接穿過去
                fun fade(end: Int, limit: Int, step: Int) {
                    val match = matches[end] ?: return
                    val base = result[end]
                    var i = end + step
                    while (if (step > 0) i <= limit else i >= limit) {
                        val travelled = abs(stations[i] - stations[end]) * m
                        val distance = (points[i] - match.foot).dot(base.normal)
                        if (travelled >= exitLength || distance <= min(base.distance, 0.0) - 8 / m) break
                        result[i] = Offset(base.normal, distance, min(1.0, 1.25 * (1 - travelled / exitLength)))
                        i += step
                    }
                }
                val next = if (index + 1 < runs.size) (run.last + runs[index + 1].first) / 2 else points.size - 1
                val before = if (index > 0) (runs[index - 1].last + run.first) / 2 + 1 else 0
                fade(run.last, next, 1)
                fade(run.first, before, -1)
            }
            return smoothed(result)
        }

        /** 前後各一點平均，轉彎處比較順 */
        private fun smoothed(list: List<Offset>): List<Offset> {
            if (list.size <= 2) return list
            return list.mapIndexed { i, o ->
                if (i == 0 || i == list.size - 1) return@mapIndexed o
                val a = list[i - 1]
                val b = list[i + 1]
                if (o.weight <= 0 || a.weight <= 0 || b.weight <= 0) return@mapIndexed o
                val n = a.normal + o.normal * 2.0 + b.normal
                val len = n.length
                Offset(if (len > 1) n * (1 / len) else o.normal, (a.distance + o.distance * 2 + b.distance) / 4, o.weight)
            }
        }
    }
}

fun MapPoint.moved(by: Vec): MapPoint = MapPoint(x + by.x, y + by.y)

/** 全部捷運線段，依位置分格，快速找出某一點附近的線段 */
class MetroSegmentIndex(lines: List<List<GeoPoint>>) {
    private class Segment(val a: Vec, val b: Vec)

    private val segments = ArrayList<Segment>()
    private val cells = HashMap<Long, MutableList<Int>>()

    init {
        for (line in lines) {
            val points = line.map { MapPoint(it) }
            for (i in 0 until points.size - 1) {
                val p = points[i]
                val q = points[i + 1]
                if (p.x == q.x && p.y == q.y) continue
                val index = segments.size
                segments.add(Segment(Vec(p.x, p.y), Vec(q.x, q.y)))
                for (x in cell(min(p.x, q.x))..cell(max(p.x, q.x))) {
                    for (y in cell(min(p.y, q.y))..cell(max(p.y, q.y))) cells.getOrPut(key(x, y)) { ArrayList() }.add(index)
                }
            }
        }
    }

    class Hit(val foot: Vec, val direction: Vec)

    /** `radius` 內、方向和 `direction` 差不多的最近線段：垂足、線段方向（已轉成和 `direction` 同向） */
    fun nearest(p: Vec, direction: Vec, radius: Double, minCosine: Double): Hit? {
        var best: Hit? = null
        var bestDistance = Double.POSITIVE_INFINITY
        for (x in cell(p.x - radius)..cell(p.x + radius)) {
            for (y in cell(p.y - radius)..cell(p.y + radius)) {
                for (i in cells[key(x, y)] ?: continue) {
                    val a = segments[i].a
                    val d = segments[i].b - a
                    val length = d.length
                    val unit = d * (1 / length)
                    val cosine = unit.dot(direction)
                    if (abs(cosine) < minCosine) continue
                    val t = (p - a).dot(unit).coerceIn(0.0, length)
                    val foot = a + unit * t
                    val distance = (p - foot).length
                    if (distance <= radius && distance < bestDistance) {
                        bestDistance = distance
                        best = Hit(foot, if (cosine < 0) unit * -1.0 else unit)
                    }
                }
            }
        }
        return best
    }

    companion object {
        /** 一格的邊長（地圖點，約 150 公尺） */
        private const val CELL = 1_100.0
        private fun cell(v: Double): Int = floor(v / CELL).toInt()
        private fun key(x: Int, y: Int): Long = (x.toLong() shl 32) or (y.toLong() and 0xFFFFFFFFL)

        /** App 內建的捷運路網 */
        val shared: MetroSegmentIndex by lazy {
            MetroSegmentIndex((MetroNetwork.loadBundled()?.systems ?: emptyList()).flatMap { s -> s.lines.flatMap { it.segments } })
        }
    }
}
