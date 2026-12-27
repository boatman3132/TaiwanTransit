package com.louishsueh.taiwantransit.feature.metro.trains

import com.louishsueh.taiwantransit.feature.route.RoutePath
import com.louishsueh.taiwantransit.model.GeoPoint
import com.louishsueh.taiwantransit.provider.metro.MetroLine
import com.louishsueh.taiwantransit.provider.metro.MetroSystem
import com.louishsueh.taiwantransit.ui.map.MapPoint
import java.util.PriorityQueue
import kotlin.math.hypot

/** 列車行駛的軌道：一條路線的一個分支，依站序把線型接成一條路徑，並記下每站在路徑上的位置。 */
class MetroTrack private constructor(
    val id: String,
    val lineID: String,
    val lineName: String,
    /** 列車顏色（支線用支線色） */
    val color: String,
    /** 依分支順序的站碼、站名 */
    val codes: List<String>,
    val names: List<String>,
    val path: RoutePath,
    /** 每站離起點多遠（公尺） */
    val stationMeters: List<Double>,
) {
    /** 頭尾同一站的環狀線（高雄輕軌） */
    val isLoop: Boolean get() = codes.size > 2 && codes.first() == codes.last()

    companion object {
        /** @param loopStart 環狀線從這個站碼開始排（時刻表的終點站），列車才不會跨過頭尾 */
        operator fun invoke(line: MetroLine, branch: List<String>, system: MetroSystem, loopStart: String? = null): MetroTrack? {
            var ids = branch
            if (branch.size > 2 && branch.first() == branch.last() && loopStart != null) {
                val i = branch.indexOfFirst { system.station(it)?.code == loopStart }
                if (i >= 0) ids = branch.subList(i, branch.size - 1) + branch.subList(0, i + 1)
            }
            val stations = ids.mapNotNull { system.station(it) }
            if (stations.size < 2 || stations.size != ids.size) return null

            val graph = MetroTrackGraph(line.segments, stations.map { it.location })
            val points = ArrayList<MapPoint>()
            val ends = arrayListOf(0)
            for (i in 0 until stations.size - 1) {
                // 前一段的終點就是這一段的起點：重複的點留著也沒有影響
                points += graph.path(i, i + 1)
                ends += points.size - 1
            }
            val path = RoutePath.of(points) ?: return null
            val own = ids.toSet()
            return MetroTrack(
                id = "${system.id}|${line.id}|${stations.first().code}-${stations.last().code}",
                lineID = line.id,
                lineName = line.name,
                color = line.branchLines?.firstOrNull { b -> b.stations.any { it in own } }?.color ?: line.color,
                codes = stations.map { it.code },
                names = stations.map { it.name },
                path = path,
                stationMeters = ends.map { path.cumulative[it] * path.metersPerMapPoint },
            )
        }
    }
}

/** 一條路線的線型圖：線型常分成好幾段（幹線、支線、環狀線的缺口），把相接的段落連起來，再找兩站之間沿著軌道的最短路徑。 */
private class MetroTrackGraph(segments: List<List<GeoPoint>>, stations: List<GeoPoint>) {
    private class Edge(val to: Int, val cost: Double)
    private class Hit(val edge: Int, val t: Double, val point: MapPoint, val distance: Double)

    /** 要加進線型裡的點：車站的投影（`station`），或其他段落的端點（`segment`、`last`） */
    private class Insert(val hit: Hit, val station: Int, val segment: Int = -1, val last: Boolean = false)
    private class Join(val node: Int, val segment: Int, val last: Boolean)

    private val points = ArrayList<MapPoint>()
    private val edges = ArrayList<ArrayList<Edge>>()

    /** 每站接到軌道上的節點 */
    private val stationNodes = List(stations.size) { ArrayList<Edge>() }
    private val locations = stations.map { MapPoint(it) }

    init {
        val segs = segments.filter { it.size >= 2 }.map { seg -> seg.map { MapPoint(it) } }
        val m = MapPoint.metersPerPoint(stations.firstOrNull()?.lat ?: 25.0)

        fun project(p: MapPoint, seg: List<MapPoint>): Hit {
            var best = Hit(0, 0.0, seg[0], Double.POSITIVE_INFINITY)
            for (i in 0 until seg.size - 1) {
                val a = seg[i]
                val b = seg[i + 1]
                val dx = b.x - a.x
                val dy = b.y - a.y
                val len2 = dx * dx + dy * dy
                val t = if (len2 > 0) (((p.x - a.x) * dx + (p.y - a.y) * dy) / len2).coerceIn(0.0, 1.0) else 0.0
                val q = MapPoint(a.x + dx * t, a.y + dy * t)
                val d = p.distance(q) * m
                if (d < best.distance) best = Hit(i, t, q, d)
            }
            return best
        }

        val inserts = List(segs.size) { ArrayList<Insert>() }
        locations.forEachIndexed { i, p ->
            val hits = segs.map { project(p, it) }
            val nearest = hits.minOfOrNull { it.distance } ?: 0.0
            hits.forEachIndexed { k, hit -> if (hit.distance <= nearest + STATION_SLACK) inserts[k] += Insert(hit, i) }
        }
        segs.forEachIndexed { k, seg ->
            for (last in listOf(false, true)) segs.forEachIndexed { other, target ->
                if (other == k) return@forEachIndexed
                val hit = project(if (last) seg.last() else seg.first(), target)
                if (hit.distance <= JOIN_DISTANCE) inserts[other] += Insert(hit, -1, k, last)
            }
        }

        val firstNode = ArrayList<Int>()
        val lastNode = ArrayList<Int>()
        val joins = ArrayList<Join>()
        segs.forEachIndexed { k, seg ->
            val sorted = inserts[k].sortedWith(compareBy({ it.hit.edge }, { it.hit.t }))
            var next = 0
            var previous = -1
            for (i in seg.indices) {
                val node = add(seg[i])
                if (previous >= 0) connect(previous, node)
                previous = node
                if (i == 0) firstNode += node
                while (next < sorted.size && sorted[next].hit.edge == i) {
                    val insert = sorted[next]
                    val inserted = add(insert.hit.point)
                    connect(previous, inserted)
                    previous = inserted
                    if (insert.station >= 0) stationNodes[insert.station] += Edge(inserted, insert.hit.distance / m)
                    else joins += Join(inserted, insert.segment, insert.last)
                    next += 1
                }
            }
            lastNode += previous
        }
        for (join in joins) connect(join.node, if (join.last) lastNode[join.segment] else firstNode[join.segment])
    }

    private fun add(p: MapPoint): Int {
        points += p
        edges += ArrayList<Edge>(2)
        return points.size - 1
    }

    private fun connect(a: Int, b: Int) {
        val cost = hypot(points[a].x - points[b].x, points[a].y - points[b].y)
        edges[a] += Edge(b, cost)
        edges[b] += Edge(a, cost)
    }

    /** 沿著軌道從第 a 站到第 b 站；線型沒有相連時直接連成直線 */
    fun path(a: Int, b: Int): List<MapPoint> {
        val cost = DoubleArray(points.size) { Double.POSITIVE_INFINITY }
        val previous = IntArray(points.size) { -1 }
        val done = BooleanArray(points.size)
        val queue = PriorityQueue<Edge>(compareBy { it.cost })
        fun reach(node: Int, value: Double, from: Int) {
            if (value >= cost[node]) return
            cost[node] = value
            previous[node] = from
            queue += Edge(node, value)
        }
        for (start in stationNodes[a]) reach(start.to, start.cost, -1)
        while (true) {
            val node = (queue.poll() ?: break).to
            if (done[node]) continue
            done[node] = true
            for (edge in edges[node]) reach(edge.to, cost[node] + edge.cost, node)
        }
        val end = stationNodes[b].filter { cost[it.to] < Double.POSITIVE_INFINITY }.minByOrNull { cost[it.to] + it.cost }?.to
            ?: return listOf(locations[a], locations[b])
        val result = arrayListOf(points[end])
        var node = end
        while (previous[node] >= 0) {
            node = previous[node]
            result += points[node]
        }
        if (result.size == 1) result += result[0]
        return result.asReversed()
    }

    companion object {
        /** 兩段線型的端點相距這麼近就視為相接（公尺） */
        private const val JOIN_DISTANCE = 60.0

        /** 車站離軌道比最近的那段再遠這麼多以內，也接上去（轉乘、分岔站在兩段線型上） */
        private const val STATION_SLACK = 40.0
    }
}
