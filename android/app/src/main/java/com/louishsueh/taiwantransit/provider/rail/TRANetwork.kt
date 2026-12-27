package com.louishsueh.taiwantransit.provider.rail

import com.louishsueh.taiwantransit.model.GeoPoint
import com.louishsueh.taiwantransit.persistence.AppResources
import com.louishsueh.taiwantransit.provider.metro.MetroMapLayout
import com.louishsueh.taiwantransit.util.Fmt
import kotlinx.serialization.Serializable
import kotlinx.serialization.Transient
import java.util.Optional
import java.util.PriorityQueue
import java.util.concurrent.ConcurrentHashMap
import kotlin.math.PI
import kotlin.math.abs
import kotlin.math.cos
import kotlin.math.max
import kotlin.math.min
import kotlin.math.roundToInt
import kotlin.math.sqrt

/**
 * 內建臺鐵路網（路線線型與車站；資料來源 © OpenStreetMap contributors，ODbL）。
 * 車站 id 即 TDX 臺鐵車站代碼（4 碼），可直接用於時刻查詢。
 */
@Serializable
class TRANetwork(val source: String, val lines: List<Line>, val stations: List<Station>) {
    @Serializable
    data class Line(
        val id: String,
        val name: String,
        val color: String,
        /** 幹線（縱貫、山線、海線、宜蘭、北迴、臺東、南迴、屏東）；其餘為支線 */
        val main: Boolean,
        val path: List<List<List<Double>>>,
    ) {
        @Transient
        val segments: List<List<GeoPoint>> = path.map { seg -> seg.mapNotNull { if (it.size >= 2) GeoPoint(it[0], it[1]) else null } }
    }

    @Serializable
    data class Station(
        val id: String,
        val name: String,
        val lat: Double,
        val lon: Double,
        /** 主要車站（圓點較大、搜尋時排前面、轉乘優先）。地圖縮小時留哪些站看 `grade`（見 `StationTier`） */
        val major: Boolean,
        /** 車站等級：0 特等、1 一等、2 二等、3 三等、4 簡易、5 招呼 */
        val grade: Int? = null,
        /** 對齊到路線中心線後的位置（資料建置時預先計算） */
        val dlat: Double? = null,
        val dlon: Double? = null,
    ) {
        val location: GeoPoint get() = GeoPoint(lat, lon)
        val mapPoint: GeoPoint? get() = if (dlat != null && dlon != null) GeoPoint(dlat, dlon) else null
        val railStation: RailStation get() = RailStation(id, name)
    }

    @Transient
    private val byID: Map<String, Station> = HashMap<String, Station>().also { map -> for (s in stations) map.putIfAbsent(s.id, s) }

    fun station(id: String): Station? = byID[id]

    /** 站名搜尋（「台」「臺」視為相同） */
    fun search(query: String): List<Station> {
        val q = normalize(query.trim())
        if (q.isEmpty()) return emptyList()
        return stations.filter { q in normalize(it.name) || it.id.startsWith(q) }
            .sortedWith(
                compareByDescending<Station> { normalize(it.name).startsWith(q) }
                    .thenByDescending { it.major }
                    .thenBy { it.name.length },
            )
    }

    fun nearest(point: GeoPoint): Station? = stations.minByOrNull { it.location.distance(point) }

    /** 經過此站（200 公尺內）的路線 */
    fun linesServing(station: Station): List<Line> = lines.filter { line ->
        MetroMapLayout.snap(station.location, line.segments, Double.POSITIVE_INFINITY).distance(station.location) <= 200
    }

    /**
     * 車站對齊到最近路線中心線後的位置（地圖顯示用）。
     * 先找出真正最近的路線（不限距離），距離在 80 公尺內才移動，否則保留原位置。
     */
    fun displayPoint(station: Station): GeoPoint {
        val best = lines.map { MetroMapLayout.snap(station.location, it.segments, Double.POSITIVE_INFINITY) }
            .minByOrNull { it.distance(station.location) }
        return if (best != null && best.distance(station.location) <= MetroMapLayout.maxSnapDistance) best else station.location
    }

    /** 估算兩站間鐵路距離（示範資料用）：優先沿路網計算，找不到路徑時用直線距離×1.25 */
    fun estimatedRailKm(a: String, b: String): Double? {
        val s1 = station(a) ?: return null
        val s2 = station(b) ?: return null
        return path(a, b)?.lastOrNull()?.km ?: (s1.location.distance(s2.location) / 1000 * 1.25)
    }

    // MARK: - 車站相鄰關係與最短路徑（示範資料推算停靠站、距離用）

    /** 相鄰的車站與沿線距離（公里） */
    data class Edge(val to: String, val km: Double)

    /** 路徑上的車站與距起點的沿線距離（公里） */
    data class PathNode(val stationID: String, val km: Double)

    private class Piece(val points: List<GeoPoint>) {
        val cumulative = DoubleArray(points.size).also { c ->
            for (i in 1 until points.size) c[i] = c[i - 1] + points[i - 1].distance(points[i])
        }
        private val minLat = points.minOf { it.lat }
        private val maxLat = points.maxOf { it.lat }
        private val minLon = points.minOf { it.lon }
        private val maxLon = points.maxOf { it.lon }

        fun contains(p: GeoPoint, pad: Double): Boolean =
            p.lat >= minLat - pad && p.lat <= maxLat + pad && p.lon >= minLon - pad && p.lon <= maxLon + pad
    }

    /** 做法：把每個車站投影到附近的路線線段上，依沿線位置排序後，相鄰車站互相連接。 */
    fun buildAdjacency(): Map<String, List<Edge>> {
        // 資料裡有些線段是「去程接回程」（例如屏東線：高雄→潮州→高雄），在折返處切開，
        // 否則車站依沿線位置排序時會兩趟混在一起，接錯相鄰車站
        val pieces = lines.flatMap { it.segments }.flatMap { splitAtReversals(it) }.filter { it.size >= 2 }.map { Piece(it) }

        // 每段的兩個端點當作虛擬節點（id 以 # 開頭，路徑輸出時會略過）
        class Endpoint(val id: String, val point: GeoPoint, val piece: Int)
        class Placed(val id: String, val along: Double)

        val endpoints = pieces.flatMapIndexed { k, piece ->
            listOf(Endpoint("#${k}a", piece.points.first(), k), Endpoint("#${k}b", piece.points.last(), k))
        }
        val best = HashMap<String, HashMap<String, Double>>()
        fun connect(a: String, b: String, km: Double) {
            best.getOrPut(a) { HashMap() }.merge(b, km) { x, y -> min(x, y) }
            best.getOrPut(b) { HashMap() }.merge(a, km) { x, y -> min(x, y) }
        }
        for ((k, piece) in pieces.withIndex()) {
            val placed = arrayListOf(Placed("#${k}a", 0.0), Placed("#${k}b", piece.cumulative.last()))
            val stationsOnPiece = ArrayList<Placed>()
            for (st in stations) {
                if (!piece.contains(st.location, 0.003)) continue
                val (along, distance) = project(st.location, piece.points, piece.cumulative)
                if (distance <= stationOnLineMeters) stationsOnPiece += Placed(st.id, along)
            }
            placed += stationsOnPiece
            for (e in endpoints) {
                if (e.piece == k || !piece.contains(e.point, 0.005)) continue
                val (along, distance) = project(e.point, piece.points, piece.cumulative)
                if (distance > joinMeters) continue
                // 支線多在車站分岐：附近有車站就接到車站，否則接在投影位置
                val st = stationsOnPiece.minByOrNull { abs(it.along - along) }
                if (st != null && abs(st.along - along) <= junctionStationMeters) {
                    connect(e.id, st.id, max(0.01, (abs(st.along - along) + distance) / 1000))
                } else {
                    placed += Placed(e.id, along)
                }
            }
            placed.sortBy { it.along }
            for ((a, b) in placed.zipWithNext()) {
                if (a.id != b.id) connect(a.id, b.id, max(0.01, (b.along - a.along) / 1000))
            }
        }
        return best.mapValues { (_, edges) -> edges.map { Edge(it.key, it.value) }.sortedBy { it.to } }
    }

    /** 兩站間沿鐵路的最短路徑（含起訖站），找不到時回傳 null */
    fun path(a: String, b: String, adjacency: Map<String, List<Edge>> = sharedAdjacency): List<PathNode>? {
        if (a == b || a !in adjacency || b !in adjacency) return null
        val dist = hashMapOf(a to 0.0)
        val prev = HashMap<String, String>()
        val done = HashSet<String>()
        val queue = PriorityQueue<Pair<String, Double>>(compareBy({ it.second }, { it.first }))
        queue += a to 0.0
        while (queue.isNotEmpty()) {
            val (u, du) = queue.poll()!!
            if (!done.add(u)) continue
            if (u == b) break
            for (e in adjacency[u] ?: emptyList()) {
                if (e.to in done) continue
                val nd = du + e.km
                if (nd < (dist[e.to] ?: Double.POSITIVE_INFINITY)) {
                    dist[e.to] = nd
                    prev[e.to] = u
                    queue += e.to to nd
                }
            }
        }
        if (b !in dist) return null
        val ids = generateSequence(b) { prev[it] }.toList().reversed()
        if (ids.first() != a) return null
        return ids.filter { !it.startsWith("#") }.map { PathNode(it, dist[it] ?: 0.0) }
    }

    // MARK: - 山線／海線區段

    /** 竹南與彰化之間、只在山線（臺中線）或海線（海岸線）上的車站 */
    fun mountainSeaBranchStations(): Set<String> = stations.filter { st ->
        st.id !in mountainSeaJunctions && linesServing(st).any { it.id == "TCL" || it.id == "WLC" }
    }.mapTo(HashSet()) { it.id }

    /**
     * 從這一站到終點，接下來會不會經過山海線分開的區段（竹南－彰化之間）。
     * 例如臺北往苗栗、臺北往嘉義會經過；臺北往基隆、臺北往新竹不會。
     * 以沿鐵路的最短路徑判斷：本站之後的車站中有山線或海線的車站。
     */
    fun passesMountainSeaSection(
        a: String, b: String,
        adjacency: Map<String, List<Edge>> = sharedAdjacency,
        branch: Set<String> = sharedMountainSeaBranch,
    ): Boolean = path(a, b, adjacency)?.drop(1)?.any { it.stationID in branch } ?: false

    // MARK: 接下來幾站（車站卡片左右欄依東西排）

    /** 從 a 往 b 方向接下來的 count 站（不含 a）；路網上找不到路時空清單 */
    fun nextStations(a: String, toward: String, count: Int = 3, adjacency: Map<String, List<Edge>> = sharedAdjacency): List<Station> =
        path(a, toward, adjacency)?.drop(1)?.take(count)?.mapNotNull { station(it.stationID) } ?: emptyList()

    /** 從 a 往 b 方向接下來三站的平均經度 */
    fun nextStationsLongitude(a: String, toward: String, adjacency: Map<String, List<Edge>> = sharedAdjacency): Double? =
        nextStations(a, toward, adjacency = adjacency).map { it.lon }.takeIf { it.isNotEmpty() }?.average()

    /**
     * 欄位標題的站名：從 a 往 b 的下一站，加上下一站之後最近的特等／一等站
     * （下一站本身是特等／一等站也一樣，再往後找下一個）；一路上都沒有時改用終點
     */
    fun headingStationNames(a: String, toward: String, adjacency: Map<String, List<Edge>> = sharedAdjacency): List<String> {
        val names = path(a, toward, adjacency)?.drop(1)?.mapNotNull { station(it.stationID)?.name } ?: return emptyList()
        val next = names.firstOrNull() ?: return emptyList()
        val after = names.drop(1)
        return listOfNotNull(next, after.firstOrNull { TRAStationClass.isFirstClassOrAbove(it) } ?: after.lastOrNull())
    }

    companion object {
        /** 車站離路線多近才算在這條線上（公尺） */
        const val stationOnLineMeters = 150.0

        /** 線段端點離其他線段多近就視為相連（公尺）；用來接起路網資料中斷開的線段與支線分岐 */
        const val joinMeters = 300.0

        /** 端點附近這個距離內有車站時，改接到該車站（公尺） */
        const val junctionStationMeters = 1_500.0

        /** 山海線分開的區段兩端（竹南、彰化） */
        val mountainSeaJunctions = setOf("1250", "3360")

        fun loadBundled(): TRANetwork? = AppResources.json("tra_network.json")

        /** App 內共用一份（解析一次） */
        val shared: TRANetwork? by lazy { loadBundled() }

        /** App 內共用一份相鄰關係（第一次使用時建立） */
        val sharedAdjacency: Map<String, List<Edge>> by lazy { shared?.buildAdjacency() ?: emptyMap() }

        /** 所有車站的顯示位置：優先用資料中預先算好的位置，缺值才即時計算 */
        val sharedDisplayPoints: Map<String, GeoPoint> by lazy {
            val network = shared ?: return@lazy emptyMap()
            network.stations.associate { it.id to (it.mapPoint ?: network.displayPoint(it)) }
        }

        val sharedMountainSeaBranch: Set<String> by lazy { shared?.mountainSeaBranchStations() ?: emptySet() }

        fun normalize(s: String): String = s.replace('台', '臺')

        /** 在線段急轉回頭（轉角超過約 150 度）的地方切開；鐵路不會原地折返，這種點是去回程接在一起的地方 */
        fun splitAtReversals(seg: List<GeoPoint>): List<List<GeoPoint>> {
            if (seg.size < 3) return listOf(seg)
            val pieces = ArrayList<List<GeoPoint>>()
            var current = arrayListOf(seg[0])
            for (i in 1 until seg.size - 1) {
                current += seg[i]
                val a = seg[i - 1]
                val b = seg[i]
                val c = seg[i + 1]
                val k = cos(b.lat * PI / 180)
                val x1 = (b.lon - a.lon) * k
                val y1 = b.lat - a.lat
                val x2 = (c.lon - b.lon) * k
                val y2 = c.lat - b.lat
                val n1 = sqrt(x1 * x1 + y1 * y1)
                val n2 = sqrt(x2 * x2 + y2 * y2)
                if (n1 <= 0 || n2 <= 0) continue
                if ((x1 * x2 + y1 * y2) / (n1 * n2) < -0.87) {
                    pieces += current
                    current = arrayListOf(b)
                }
            }
            current += seg.last()
            pieces += current
            return pieces
        }

        /** 投影到折線上：回傳沿線位置與垂直距離（公尺） */
        fun project(p: GeoPoint, seg: List<GeoPoint>, cumulative: DoubleArray): Pair<Double, Double> {
            val kx = cos(p.lat * PI / 180) * 111_320.0
            val ky = 110_540.0
            var bestAlong = 0.0
            var bestDistance = Double.POSITIVE_INFINITY
            for (i in 0 until seg.size - 1) {
                val ax = (seg[i].lon - p.lon) * kx
                val ay = (seg[i].lat - p.lat) * ky
                val dx = (seg[i + 1].lon - p.lon) * kx - ax
                val dy = (seg[i + 1].lat - p.lat) * ky - ay
                val len2 = dx * dx + dy * dy
                val t = if (len2 > 0) (-(ax * dx + ay * dy) / len2).coerceIn(0.0, 1.0) else 0.0
                val px = ax + t * dx
                val py = ay + t * dy
                val d = sqrt(px * px + py * py)
                if (d < bestDistance) {
                    bestDistance = d
                    bestAlong = cumulative[i] + t * (cumulative[i + 1] - cumulative[i])
                }
            }
            return bestAlong to bestDistance
        }
    }
}

/** 示範資料：依路網推算列車停靠站與各站時間（不是真實時刻）。 */
object DemoTrainStops {
    /** 區間車每站停；區間快、莒光停主要車站與部分車站；自強等對號列車只停主要車站。 */
    fun make(
        trip: TrainTrip, from: RailStation, to: RailStation,
        network: TRANetwork? = TRANetwork.shared,
        adjacency: Map<String, List<TRANetwork.Edge>> = TRANetwork.sharedAdjacency,
    ): List<TrainStop> {
        val fallback = listOf(
            TrainStop(from.id, from.name, null, trip.departureTime),
            TrainStop(to.id, to.name, trip.arrivalTime, null),
        )
        val path = network?.path(from.id, to.id, adjacency)
        val dep = Fmt.minutesOfDay(trip.departureTime)
        val duration = trip.durationMinutes
        if (network == null || path == null || path.size < 2 || dep == null || duration == null) return fallback
        val total = path.last().km
        if (total <= 0) return fallback

        val type = trip.typeName
        val stopsEverywhere = "區間" in type && "快" !in type
        val semiFast = "快" in type || "莒光" in type || "復興" in type
        val chosen = path.filterIndexed { i, node ->
            i == 0 || i == path.lastIndex || stopsEverywhere ||
                network.station(node.stationID)?.major == true || (semiFast && i % 3 == 0)
        }

        val intermediate = max(0, chosen.size - 2)
        val dwell = if (duration > intermediate * 3) 1 else 0
        val running = (duration - intermediate * dwell).toDouble()
        var lastTime: Int = dep
        return chosen.mapIndexed { k, node ->
            val name = network.station(node.stationID)?.name ?: node.stationID
            when (k) {
                0 -> TrainStop(node.stationID, name, null, trip.departureTime)
                chosen.lastIndex -> TrainStop(node.stationID, name, trip.arrivalTime, null)
                else -> {
                    val latest = dep + duration - 1
                    val arr = min(max(dep + (running * node.km / total).roundToInt() + dwell * (k - 1), lastTime), latest)
                    val leave = min(arr + dwell, latest)
                    lastTime = leave
                    TrainStop(node.stationID, name, hhmm(arr), hhmm(leave))
                }
            }
        }
    }

    fun hhmm(minutes: Int): String = Fmt.clock(((minutes % 1440) + 1440) % 1440)
}

/** 「這一站到終點會不會經過山海線區段」的結果（最短路徑要算一下，同一組起訖站只算一次） */
object TRAMountainSeaSection {
    private val memo = ConcurrentHashMap<String, Boolean>()

    fun passes(a: String, b: String?): Boolean {
        if (b.isNullOrEmpty() || a == b) return false
        val network = TRANetwork.shared ?: return false
        return memo.getOrPut("$a>$b") { network.passesMountainSeaSection(a, b) }
    }

    /** 要標示的山線／海線：接下來不經過山海線區段就不標 */
    fun visibleTripLine(tripLine: String?, from: String, to: String?): String? =
        if (tripLine != null && TripLineTagRule.isMountainOrSea(tripLine) && passes(from, to)) tripLine else null
}

object TripLineTagRule {
    fun isMountainOrSea(tripLine: String): Boolean = tripLine == "山線" || tripLine == "海線"
}

/** 車站卡片用：「從 a 往 b 接下來三站的平均經度」，每組起訖算一次就記住 */
object TRANextStationsHeading {
    private val memo = ConcurrentHashMap<String, Optional<Double>>()
    private val namesMemo = ConcurrentHashMap<String, List<String>>()

    fun longitude(a: String, toward: String): Double? {
        if (toward.isEmpty() || a == toward) return null
        val network = TRANetwork.shared ?: return null
        return memo.getOrPut("$a>$toward") { Optional.ofNullable(network.nextStationsLongitude(a, toward)) }.orElse(null)
    }

    /** 欄位標題的站名（下一站・最近的特等／一等站），見 TRANetwork.headingStationNames */
    fun names(a: String, toward: String): List<String> {
        if (toward.isEmpty() || a == toward) return emptyList()
        val network = TRANetwork.shared ?: return emptyList()
        return namesMemo.getOrPut("$a>$toward") { network.headingStationNames(a, toward) }
    }
}

// MARK: 車站等級（車站卡片欄位標題用）

/** 臺鐵特等站、一等站（依維基百科「臺灣鐵路車站等級」，約 2021 年資料） */
object TRAStationClass {
    val special = setOf("臺北", "臺中", "高雄", "花蓮")
    val first = setOf(
        "基隆", "七堵", "南港", "松山", "萬華", "板橋", "樹林", "桃園", "中壢", "新竹", "竹南",
        "苗栗", "豐原",
        "彰化", "員林", "斗六", "嘉義", "新營", "臺南", "岡山", "新左營",
        "屏東", "潮州",
        "瑞芳", "宜蘭", "蘇澳新",
        "玉里", "臺東",
    )

    fun isFirstClassOrAbove(name: String): Boolean = TRANetwork.normalize(name).let { it in special || it in first }
}
