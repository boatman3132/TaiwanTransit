package com.louishsueh.taiwantransit.provider.metro

import com.louishsueh.taiwantransit.model.GeoPoint
import com.louishsueh.taiwantransit.persistence.AppResources
import kotlinx.serialization.Serializable
import kotlinx.serialization.Transient
import java.util.PriorityQueue
import kotlin.math.ceil
import kotlin.math.min
import kotlin.math.roundToInt

/** 內建捷運路網（資料來源：© OpenStreetMap contributors，ODbL）。 */
@Serializable
class MetroNetwork(val source: String, val systems: List<MetroSystem>) {
    /** 顯示用分組：同一組的路網畫在同一張地圖上，並可跨路網計算轉乘。 */
    class DisplayGroup(val id: String, val name: String, val members: List<String>)

    fun merged(): MetroNetwork {
        val result = ArrayList<MetroSystem>()
        val consumed = HashSet<String>()
        for (system in systems) {
            if (system.id in consumed) continue
            val group = displayGroups.firstOrNull { system.id in it.members }
            if (group == null) {
                result += system
                continue
            }
            val members = group.members.mapNotNull { id -> systems.firstOrNull { it.id == id } }
            consumed += members.map { it.id }
            result += MetroSystem(group.id, group.name, members.flatMap { it.lines }, members.flatMap { it.stations })
        }
        return MetroNetwork(source, result)
    }

    companion object {
        val displayGroups = listOf(DisplayGroup("TRTC", "台北捷運・機捷", listOf("TRTC", "TYMC")))

        /** @param merged true 時把可互相轉乘的路網合併成同一張圖（例如臺北捷運＋桃園機場捷運）。 */
        fun loadBundled(merged: Boolean = true): MetroNetwork? =
            AppResources.json<MetroNetwork>("metro_network.json")?.let { if (merged) it.merged() else it }
    }
}

/** 進站動態的左右兩側：往站碼數字較大的一端放右邊（例如淡水信義線往淡水、北投），往較小的一端放左邊。 */
enum class MetroSide { left, right }

@Serializable
data class MetroSystem(val id: String, val name: String, val lines: List<MetroLine>, val stations: List<MetroStation>) {
    @Transient
    private val byID = HashMap<String, MetroStation>().also { map -> for (s in stations) map.putIfAbsent(s.id, s) }

    @Transient
    private val byName = stations.groupBy { it.name }

    fun station(id: String): MetroStation? = byID[id]

    /** 同名車站（轉乘站在不同路線有不同站碼） */
    fun stationsNamed(name: String): List<MetroStation> = byName[name] ?: emptyList()

    fun linesServing(station: MetroStation): List<MetroLine> {
        val ids = stationsNamed(station.name).mapTo(HashSet()) { it.id }
        return lines.filter { line -> line.branches.any { branch -> branch.any { it in ids } } }
    }

    /** 地圖上的轉乘站合併（每個站名一個點） */
    val uniqueStations: List<MetroStation> get() = stations.distinctBy { it.name }

    /** 進站資料的路線代碼（TDX LineID）對應到這一站經過的路線。 */
    fun lineForArrival(lineID: String, station: MetroStation): MetroLine? {
        val candidates = linesServing(station)
        return candidates.firstOrNull { it.id == lineID } ?: candidates.firstOrNull { lineID.startsWith(it.id) }
    }

    /** 在 `line` 上從 `station` 往 `destination` 的列車該放哪一側；找不到目的地時為 null。 */
    fun side(destination: String, station: MetroStation, line: MetroLine): MetroSide? {
        fun normalized(name: String): String = name.trim().let { if (it.endsWith("站") && it.length > 2) it.dropLast(1) else it }
        val target = normalized(destination)
        val here = stationsNamed(station.name).mapTo(HashSet()) { it.id }
        for (branch in line.branches) {
            val i = branch.indexOfFirst { it in here }
            val j = branch.indexOfFirst { id -> station(id)?.let { normalized(it.name) == target } ?: false }
            if (i < 0 || j < 0 || i == j) continue
            // 這條支線上站碼數字遞增的方向（用這一站和相鄰站的站碼判斷）
            val increasing = codeIncreases(branch, i) ?: continue
            return if ((j > i) == increasing) MetroSide.right else MetroSide.left
        }
        return null
    }

    /**
     * `station` 是否為 `line` 的端點站（列車只往一個方向開，例如機場捷運台北車站 A1）。
     * 每條經過這站的支線都以這站為頭或尾才算；環狀支線（頭尾同站）不算。
     */
    fun isTerminal(station: MetroStation, line: MetroLine): Boolean {
        val here = stationsNamed(station.name).mapTo(HashSet()) { it.id }
        val branches = line.branches.filter { branch -> branch.any { it in here } }
        return branches.isNotEmpty() && branches.all { it.first() != it.last() && (it.first() in here || it.last() in here) }
    }

    /** 支線在第 i 站附近，索引變大時站碼數字是否變大。 */
    private fun codeIncreases(branch: List<String>, i: Int): Boolean? {
        fun number(index: Int): Int? = branch.getOrNull(index)?.let { station(it) }?.code?.filter { it.isDigit() }?.toIntOrNull()
        val here = number(i) ?: return null
        number(i + 1)?.let { if (it != here) return it > here }
        number(i - 1)?.let { if (it != here) return here > it }
        return null
    }
}

@Serializable
data class MetroLine(
    val id: String,
    val name: String,
    val color: String,
    val tdxOperator: String,
    val branches: List<List<String>>,
    /** 主線線型（不含 `branchLines`） */
    val path: List<List<List<Double>>>,
    /** 有自己顏色的支線（新北投支線、小碧潭支線） */
    val branchLines: List<BranchLine>? = null,
) {
    /** 支線：營運上屬於這條線，路線圖上用另一個顏色 */
    @Serializable
    data class BranchLine(
        val name: String,
        val color: String,
        /** 只在支線上的車站 */
        val stations: List<String>,
        val path: List<List<List<Double>>>,
    )

    /** 同一個顏色的線型 */
    class StyledPath(val color: String, val segments: List<List<GeoPoint>>)

    /** 依顏色分開的線型：主線在前、支線在後 */
    @Transient
    val styledPaths: List<StyledPath> =
        listOf(StyledPath(color, points(path))) + (branchLines ?: emptyList()).map { StyledPath(it.color, points(it.path)) }

    /** 全部線型（主線＋支線） */
    @Transient
    val segments: List<List<GeoPoint>> = styledPaths.flatMap { it.segments }

    /** 車站在路線圖上的顏色：支線車站用支線色 */
    fun colorOf(stationID: String): String = branchLines?.firstOrNull { stationID in it.stations }?.color ?: color

    private companion object {
        fun points(path: List<List<List<Double>>>): List<List<GeoPoint>> =
            path.map { seg -> seg.mapNotNull { if (it.size >= 2) GeoPoint(it[0], it[1]) else null } }
    }
}

@Serializable
data class MetroStation(
    val id: String,
    val code: String,
    val name: String,
    val lat: Double,
    val lon: Double,
    val tdxOperator: String,
) {
    val location: GeoPoint get() = GeoPoint(lat, lon)

    /** 計算時間時的地點：同名的轉乘站是同一個地點，只有「機捷台北車站」離北捷台北車站很遠，另外算 */
    val placeName: String get() = MetroMapLayout.displayName(id, name)
}

/** 旅程時間估算參數。 */
object MetroTiming {
    /** 每次轉乘（換月台＋候車） */
    const val transferMinutes = 5.0

    /** 機捷台北車站（A1）與北捷台北車站之間：走路、進出站與候車 */
    const val airportTaipeiTransferMinutes = 10.0

    /** 同名的兩個站（不同路線）之間轉乘要多久 */
    fun transferMinutes(a: MetroStation, b: MetroStation): Double =
        if (a.placeName == b.placeName) transferMinutes else airportTaipeiTransferMinutes

    /** 兩個站碼不在同一個地點時要另外加的時間（同一個地點是 0） */
    fun walkMinutes(a: MetroStation, b: MetroStation): Int =
        if (a.name == b.name && a.placeName != b.placeName) airportTaipeiTransferMinutes.toInt() else 0

    /** 每站平均分鐘數：一般捷運約 2 分；桃園機場捷運站距長，普通車約 4 分；貓空纜車約 8 分。 */
    fun minutesPerStop(lineID: String): Double = when (lineID) {
        "A" -> 4.0
        // 貓空纜車：動物園到貓空 3 段約 25 分鐘
        "MK" -> 8.0
        else -> 2.0
    }
}

/** 以內建路網估算旅程（時間最短，含轉乘），不需金鑰。 */
data class MetroJourney(
    val legs: List<Leg>,
    val totalStops: Int,
    val transfers: Int,
    /** 下車後還要走到目的地的分鐘數（例如北捷台北車站 → 機捷台北車站） */
    val transferAfter: Double = 0.0,
) {
    data class Leg(
        val lineID: String,
        val lineName: String,
        val color: String,
        val from: String,
        val to: String,
        val stops: Int,
        /** 搭這段之前轉乘（步行）的分鐘數；從出發站直接上車是 0 */
        val transferBefore: Double = 0.0,
    )

    /** 出發後要先走到另一個台北車站（機捷／北捷）才上車 */
    val startsWithWalk: Boolean get() = (legs.firstOrNull()?.transferBefore ?: transferAfter) > 0

    val estimatedMinutes: Int
        get() = (legs.sumOf { it.stops * MetroTiming.minutesPerStop(it.lineID) + it.transferBefore } + transferAfter).roundToInt()
}

/** 從某站出發到另一站的摘要。 */
data class MetroDestinationInfo(
    val stops: Int,
    val transfers: Int,
    /** 時間最短路線的估計分鐘數 */
    val minutes: Int,
    /** 最短路網距離（公里，依相鄰車站座標累加） */
    val distanceKm: Double,
    /** 最短距離路線經過的路線（用來判斷能否以公式估算票價） */
    val fareLines: Set<String>,
) {
    val estimatedMinutes: Int get() = minutes
}

/** 路網圖：一次算出某站到所有車站的時間與距離（Dijkstra）。 */
class MetroGraph(val system: MetroSystem) {
    data class Node(val stationID: String, val lineID: String)
    class Edge(val to: Node, val isTransfer: Boolean, val km: Double, val minutes: Double)

    private val adjacency = HashMap<Node, MutableList<Edge>>()
    val nodesByName: Map<String, List<Node>>

    /** 地點（見 `MetroStation.placeName`）→ 各路線的節點 */
    val nodesByPlace: Map<String, List<Node>>

    init {
        val byName = LinkedHashMap<String, LinkedHashSet<Node>>()
        val byPlace = LinkedHashMap<String, LinkedHashSet<Node>>()
        for (line in system.lines) {
            val minutes = MetroTiming.minutesPerStop(line.id)
            for (branch in line.branches) {
                for (sid in branch) {
                    val station = system.station(sid) ?: continue
                    byName.getOrPut(station.name) { LinkedHashSet() } += Node(sid, line.id)
                    byPlace.getOrPut(station.placeName) { LinkedHashSet() } += Node(sid, line.id)
                }
                for ((a, b) in branch.zipWithNext()) {
                    val from = system.station(a)
                    val to = system.station(b)
                    val km = if (from != null && to != null) from.location.distance(to.location) / 1000 else 1.5
                    connect(Node(a, line.id), Edge(Node(b, line.id), false, km, minutes))
                    connect(Node(b, line.id), Edge(Node(a, line.id), false, km, minutes))
                }
            }
        }
        for (nodes in byName.values) {
            for (a in nodes) for (b in nodes) {
                if (a == b) continue
                val from = system.station(a.stationID) ?: continue
                val to = system.station(b.stationID) ?: continue
                connect(a, Edge(b, true, 0.0, MetroTiming.transferMinutes(from, to)))
            }
        }
        nodesByName = byName.mapValues { it.value.toList() }
        nodesByPlace = byPlace.mapValues { it.value.toList() }
    }

    private fun connect(from: Node, edge: Edge) {
        adjacency.getOrPut(from) { ArrayList() } += edge
    }

    /** 地點（`MetroStation.placeName`）→ 由 origin 出發的摘要（包含 origin 自己，站數 0）。 */
    fun destinations(origin: MetroStation): Map<String, MetroDestinationInfo> {
        val sources = nodesByPlace[origin.placeName] ?: return emptyMap()
        // 時間：依各線每站分鐘數＋轉乘分鐘（與 MetroRouter.journey 相同）
        val byTime = dijkstra(sources) { it.minutes }
        // 票價：依最短距離
        val byDistance = dijkstra(sources) { it.km }
        val result = HashMap<String, MetroDestinationInfo>()
        for ((name, nodes) in nodesByPlace) {
            val fastest = nodes.mapNotNull { byTime[it] }.minByOrNull { it.cost } ?: continue
            val shortest = nodes.mapNotNull { byDistance[it] }.minByOrNull { it.cost } ?: continue
            result[name] = MetroDestinationInfo(fastest.stops, fastest.transfers, fastest.cost.roundToInt(), shortest.cost, shortest.lines)
        }
        return result
    }

    /**
     * 已知部分車站的官方時間（站 ID → 分鐘）時，到每個地點的時間：官方時間照用，
     * 其他車站從最近的已知車站接著算轉乘與行車（例如到機捷各站＝到台北車站的官方時間＋轉乘＋機捷）。
     */
    fun minutes(origin: MetroStation, official: Map<String, Int>): Map<String, Int> {
        val sources = nodesByPlace[origin.placeName] ?: emptyList()
        val estimates = dijkstra(sources) { it.minutes }
        // 另一個台北車站（機捷／北捷）的營運單位：官方時間要先走過去才適用，有更快的走法時（例如在三重轉乘）不用
        val walkedOperators = system.stationsNamed(origin.name).filter { it.placeName != origin.placeName }.mapTo(HashSet()) { it.tdxOperator }
        val fixed = LinkedHashMap<Node, Double>()
        for (node in nodesByName.values.flatten()) {
            val m = official[node.stationID] ?: continue
            val walked = system.station(node.stationID)?.tdxOperator in walkedOperators
            if (walked && estimates[node]?.startsWithWalk != true) continue
            fixed[node] = m.toDouble()
        }
        for (node in sources) fixed[node] = 0.0
        val best = dijkstra(fixed.keys, fixed) { it.minutes }
        val result = HashMap<String, Int>()
        for ((place, nodes) in nodesByPlace) nodes.mapNotNull { best[it]?.cost }.minOrNull()?.let { result[place] = it.roundToInt() }
        return result
    }

    private class Best(
        val cost: Double, val stops: Int, val transfers: Int, val lines: Set<String>, val startsWithWalk: Boolean = false,
    )

    /** @param startingAt 各起點已經花掉的時間；起點的值固定，不會再被改短 */
    private fun dijkstra(sources: Collection<Node>, startingAt: Map<Node, Double> = emptyMap(), weight: (Edge) -> Double): Map<Node, Best> {
        val best = HashMap<Node, Best>()
        val fixed = sources.toHashSet()
        val done = HashSet<Node>()
        val queue = PriorityQueue<Pair<Node, Double>>(compareBy { it.second })
        for (s in sources) {
            best[s] = Best(startingAt[s] ?: 0.0, 0, 0, emptySet())
            queue += s to best.getValue(s).cost
        }
        while (queue.isNotEmpty()) {
            val current = queue.poll()!!.first
            if (!done.add(current)) continue
            val c = best.getValue(current)
            for (edge in adjacency[current] ?: emptyList()) {
                if (edge.to in done || edge.to in fixed) continue
                val cost = c.cost + weight(edge)
                if (cost >= (best[edge.to]?.cost ?: Double.POSITIVE_INFINITY)) continue
                best[edge.to] = Best(
                    cost = cost,
                    stops = c.stops + if (edge.isTransfer) 0 else 1,
                    transfers = c.transfers + if (edge.isTransfer) 1 else 0,
                    lines = if (edge.isTransfer || edge.to.lineID in c.lines) c.lines else c.lines + edge.to.lineID,
                    startsWithWalk = c.startsWithWalk || (edge.isTransfer && c.stops == 0),
                )
                queue += edge.to to cost
            }
        }
        return best
    }
}

/** 票價估算：官方票價表沒有的輕軌、三鶯線，在未設定 TDX 金鑰時使用（畫面上會標示「估算」）。 */
object MetroFareEstimator {
    /** 臺北捷運單程票：5 公里內 20 元，之後每 3 公里加 5 元，最高 65 元。 */
    fun taipei(distanceKm: Double): Int =
        if (distanceKm <= 5) 20 else min(65, 20 + 5 * ceil((distanceKm - 5) / 3 - 1e-9).toInt())

    /** 適用臺北捷運票價公式的路線（桃園機場捷運票價另計，需 TDX）。 */
    val taipeiFormulaLines = setOf("BR", "R", "G", "O", "BL", "Y", "V", "K", "LB")

    /** 這個路網是否有任何路線可以用公式估算票價 */
    fun supports(system: MetroSystem): Boolean = system.id == "TRTC"

    /** 某趟路線（最短距離經過的路線）能否用公式估算 */
    fun canEstimate(system: MetroSystem, lines: Set<String>): Boolean = supports(system) && taipeiFormulaLines.containsAll(lines)
}

object MetroRouter {
    private data class Node(val stationID: String, val lineID: String)
    private class Edge(val to: Node, val cost: Int)

    /** 時間最短的路線（每站分鐘數依路線，轉乘另加時間）。 */
    fun journey(system: MetroSystem, from: MetroStation, to: MetroStation): MetroJourney? {
        if (from.placeName == to.placeName) return MetroJourney(emptyList(), 0, 0)
        // 成本以 0.1 分鐘為單位的整數
        fun cost(minutes: Double): Int = (minutes * 10).roundToInt()
        val adjacency = HashMap<Node, MutableList<Edge>>()
        val nodesByName = LinkedHashMap<String, LinkedHashSet<Node>>()
        fun connect(a: Node, b: Node, cost: Int) {
            adjacency.getOrPut(a) { ArrayList() } += Edge(b, cost)
        }
        for (line in system.lines) {
            val hop = cost(MetroTiming.minutesPerStop(line.id))
            for (branch in line.branches) {
                for (sid in branch) system.station(sid)?.let { nodesByName.getOrPut(it.name) { LinkedHashSet() } += Node(sid, line.id) }
                for ((a, b) in branch.zipWithNext()) {
                    connect(Node(a, line.id), Node(b, line.id), hop)
                    connect(Node(b, line.id), Node(a, line.id), hop)
                }
            }
        }
        for (nodes in nodesByName.values) {
            for (a in nodes) for (b in nodes) if (a != b) connect(a, b, cost(transferMinutes(system, a, b)))
        }

        // 出發、到達只算同一個地點的月台（機捷台北車站與北捷台北車站分開）
        fun nodesAt(station: MetroStation): List<Node> =
            (nodesByName[station.name] ?: emptySet()).filter { system.station(it.stationID)?.placeName == station.placeName }

        val starts = nodesAt(from)
        val goals = nodesAt(to).toHashSet()
        if (starts.isEmpty() || goals.isEmpty()) return null

        val dist = HashMap<Node, Int>()
        val prev = HashMap<Node, Node>()
        val visited = HashSet<Node>()
        val queue = PriorityQueue<Pair<Node, Int>>(compareBy { it.second })
        for (s in starts) {
            dist[s] = 0
            queue += s to 0
        }
        var found: Node? = null
        while (queue.isNotEmpty()) {
            val current = queue.poll()!!.first
            if (!visited.add(current)) continue
            if (current in goals) {
                found = current
                break
            }
            for (edge in adjacency[current] ?: emptyList()) {
                if (edge.to in visited) continue
                val nd = dist.getValue(current) + edge.cost
                if (nd < (dist[edge.to] ?: Int.MAX_VALUE)) {
                    dist[edge.to] = nd
                    prev[edge.to] = current
                    queue += edge.to to nd
                }
            }
        }
        val path = generateSequence(found ?: return null) { prev[it] }.toList().reversed()

        val legs = ArrayList<MetroJourney.Leg>()
        var legStart = path[0]
        var count = 0
        var transfers = 0
        // 上一段下車之後走了多久
        var walk = 0.0
        for ((a, b) in path.zipWithNext()) {
            if (a.lineID == b.lineID) {
                count += 1
                continue
            }
            if (count > 0) {
                legs += makeLeg(system, legStart, a, count, walk)
                walk = 0.0
            }
            walk += transferMinutes(system, a, b)
            transfers += 1
            legStart = b
            count = 0
        }
        if (count > 0) {
            legs += makeLeg(system, legStart, path.last(), count, walk)
            walk = 0.0
        }
        return MetroJourney(legs, legs.sumOf { it.stops }, transfers, walk)
    }

    private fun transferMinutes(system: MetroSystem, a: Node, b: Node): Double {
        val from = system.station(a.stationID) ?: return MetroTiming.transferMinutes
        val to = system.station(b.stationID) ?: return MetroTiming.transferMinutes
        return MetroTiming.transferMinutes(from, to)
    }

    private fun makeLeg(system: MetroSystem, a: Node, b: Node, stops: Int, transferBefore: Double): MetroJourney.Leg {
        val line = system.lines.firstOrNull { it.id == a.lineID }
        return MetroJourney.Leg(
            lineID = a.lineID, lineName = line?.name ?: a.lineID, color = line?.color ?: "#888888",
            from = system.station(a.stationID)?.placeName ?: "", to = system.station(b.stationID)?.placeName ?: "",
            stops = stops, transferBefore = transferBefore,
        )
    }
}
