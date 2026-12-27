package com.louishsueh.taiwantransit.model

import kotlin.math.PI
import kotlin.math.abs
import kotlin.math.cos
import kotlin.math.max
import kotlin.math.min
import kotlin.math.sqrt

/**
 * 區間車：名稱是主線加「區」的路線（例如「紅7」的「紅7區」）。
 * 資料裡兩者是各自獨立的路線（代碼、站牌代碼都不同），而且去返程不一定一致
 * （紅7 去程往社子、紅7區 去程往捷運劍潭站），所以要用站序把兩條路線的站對起來。
 */
object ShortTurnRoutes {
    const val suffix = "區"

    /** 同名站牌超過這個距離就不算同一站（避免名稱重複的遠處站牌） */
    const val sameStopDistance = 400.0

    /** 區間車名稱對應的主線名稱（「紅7區」→「紅7」）；名稱不是「…區」回 null */
    fun mainName(name: String): String? =
        if (name.endsWith(suffix) && name.length > suffix.length) name.dropLast(suffix.length) else null

    private data class Key(val source: BusSource, val city: String, val name: String)

    /**
     * 搜尋結果：主線也在清單裡時，拿掉它的區間車（只顯示「紅7」，點進去再一起看「紅7區」）。
     * 只有區間車（例如直接搜尋「紅7區」）時照常顯示。
     */
    fun collapse(routes: List<BusRoute>): List<BusRoute> {
        val names = routes.mapTo(HashSet()) { Key(it.source, it.city, it.name) }
        return routes.filter { r ->
            val main = mainName(r.name) ?: return@filter true
            Key(r.source, r.city, main) !in names
        }
    }

    /** 在路線清單裡找某條主線的區間車（同資料來源、同縣市、名稱為主線加「區」） */
    fun shortTurn(route: BusRoute, candidates: Collection<BusRoute>): BusRoute? {
        val target = route.name + suffix
        return candidates.firstOrNull {
            it.name == target && it.source == route.source && it.city == route.city && it.id != route.id
        }
    }

    /** 主線一個方向與區間車的對應：區間車的哪個方向，以及主線站牌代碼 → 區間車站牌代碼。 */
    data class DirectionMatch(val direction: Int, val stops: Map<String, String>)

    /** 在區間車的各方向中，找和主線這個方向依序相同站最多的那一個（至少 2 站才算）。 */
    fun match(main: RouteDirection, candidates: List<RouteDirection>): DirectionMatch? {
        var best: DirectionMatch? = null
        for (d in candidates) {
            val stops = orderedMatches(main.stops, d.stops)
            if (stops.size >= 2 && stops.size > (best?.stops?.size ?: 0)) best = DirectionMatch(d.direction, stops)
        }
        return best
    }

    /** 兩串站牌依站序比對（最長共同子序列）：對向的同名站順序相反，不會被配到。 */
    fun orderedMatches(main: List<BusStop>, sub: List<BusStop>): Map<String, String> {
        val n = main.size
        val m = sub.size
        if (n == 0 || m == 0) return emptyMap()
        // lcs[i][j]：main[i...] 與 sub[j...] 的最長共同子序列長度
        val lcs = Array(n + 1) { IntArray(m + 1) }
        for (i in n - 1 downTo 0) {
            for (j in m - 1 downTo 0) {
                lcs[i][j] = if (isSameStop(main[i], sub[j])) lcs[i + 1][j + 1] + 1 else max(lcs[i + 1][j], lcs[i][j + 1])
            }
        }
        val result = LinkedHashMap<String, String>()
        var i = 0
        var j = 0
        while (i < n && j < m) {
            if (isSameStop(main[i], sub[j]) && lcs[i][j] == lcs[i + 1][j + 1] + 1) {
                result[main[i].id] = sub[j].id
                i++
                j++
            } else if (lcs[i + 1][j] >= lcs[i][j + 1]) {
                i++
            } else {
                j++
            }
        }
        return result
    }

    /**
     * 同一站位上和這條路線成對的主線／區間車（紅7 ↔ 紅7區），加入收藏時一起加。
     * 同站可能有兩個方向的站牌：行進方向差太多的不算，再依下一站、站牌距離挑最接近的一個。
     */
    fun companion(stop: StationRouteStop, stops: List<StationRouteStop>): StationRouteStop? {
        fun paired(a: BusRoute, b: BusRoute): Boolean {
            if (a.source != b.source || a.city != b.city || a.id == b.id) return false
            return a.name + suffix == b.name || b.name + suffix == a.name
        }
        val candidates = stops.filter { it.id != stop.id && paired(it.route, stop.route) }.filter { c ->
            val h1 = stop.heading ?: return@filter true
            val h2 = c.heading ?: return@filter true
            abs((h1 - h2 + 540) % 360 - 180) <= 90
        }
        fun distance(c: StationRouteStop): Double {
            val a = stop.signLocation ?: return Double.POSITIVE_INFINITY
            val b = c.signLocation ?: return Double.POSITIVE_INFINITY
            return if (a.isValid && b.isValid) a.distance(b) else Double.POSITIVE_INFINITY
        }
        return candidates.minWithOrNull(
            compareBy<StationRouteStop> { if (it.nextStopName != null && it.nextStopName == stop.nextStopName) 0 else 1 }
                .thenBy { distance(it) },
        )
    }

    /** 同站位代碼，或同名且距離不遠 */
    fun isSameStop(a: BusStop, b: BusStop): Boolean {
        if (!a.stationID.isNullOrEmpty() && a.stationID == b.stationID) return true
        if (a.name != b.name) return false
        if (!a.location.isValid || !b.location.isValid) return true
        return a.location.distance(b.location) <= sameStopDistance
    }

    // MARK: - 路線圖：區間車行駛的路段

    /** 主線一個方向的線型，依區間車有沒有行駛切成幾段（地圖上深淺分段用）。 */
    data class MapSegments(
        /** 區間車也有行駛的路段（深色） */
        val covered: List<List<GeoPoint>> = emptyList(),
        /** 只有主線行駛的路段（淺色） */
        val mainOnly: List<List<GeoPoint>> = emptyList(),
        /** 區間車沒走主線、另外繞行的路段（另外畫細線） */
        val detours: List<List<GeoPoint>> = emptyList(),
        /** 區間車有停的主線站牌代碼（沒停的站畫成淺色小點） */
        val servedStopIDs: Set<String> = emptySet(),
    )

    /** 站牌投影到線型上的位置：落在 path[index] → path[index + 1] 這一段的 point */
    data class PathCut(val index: Int, val point: GeoPoint)

    /**
     * 依站序把主線切段：相鄰兩站都有區間車停、而且在區間車上也是相鄰的兩站，這段才算區間車有行駛。
     * 和時刻表一致：右欄是「—」的站，地圖上那一帶就是淺色。
     */
    fun mapSegments(
        mainPath: List<GeoPoint>, mainStops: List<BusStop>,
        subPath: List<GeoPoint>, subStops: List<BusStop>,
        match: Map<String, String>,
    ): MapSegments? {
        val stops = mainStops.filter { it.location.isValid }
        val path = if (mainPath.size >= 2) mainPath else stops.map { it.location }
        if (stops.size < 2 || path.size < 2 || match.isEmpty()) return null

        val subIndex = HashMap<String, Int>()
        subStops.forEachIndexed { i, s -> subIndex.putIfAbsent(s.id, i) }
        val cuts = projectAll(stops.map { it.location }, path)

        // 每一段（第 k 站 → 第 k+1 站）是否有區間車行駛
        val covered = BooleanArray(stops.size - 1)
        val pieces = ArrayList<List<GeoPoint>>(stops.size - 1)
        for (k in 0 until stops.size - 1) {
            val ia = match[stops[k].id]?.let { subIndex[it] }
            val ib = match[stops[k + 1].id]?.let { subIndex[it] }
            covered[k] = ia != null && ib != null && ib == ia + 1
            pieces.add(slice(path, cuts[k], cuts[k + 1]))
        }
        // 第一站之前、最後一站之後的線型併進頭尾兩段
        pieces[0] = path.subList(0, cuts[0].index + 1) + cuts[0].point + pieces[0].drop(1)
        val last = cuts.last()
        if (last.index + 1 < path.size) {
            pieces[pieces.lastIndex] = pieces.last() + path.subList(last.index + 1, path.size)
        }

        // 相鄰同類的段接起來
        val coveredList = ArrayList<List<GeoPoint>>()
        val mainOnly = ArrayList<List<GeoPoint>>()
        var current: MutableList<GeoPoint>? = null
        var currentCovered = false
        fun flush() {
            val c = current ?: return
            if (c.size >= 2) (if (currentCovered) coveredList else mainOnly).add(c)
        }
        pieces.forEachIndexed { k, points ->
            val c = current
            if (c != null && currentCovered == covered[k]) {
                c.addAll(points.drop(1))
            } else {
                flush()
                current = points.toMutableList()
                currentCovered = covered[k]
            }
        }
        flush()
        return MapSegments(
            covered = coveredList,
            mainOnly = mainOnly,
            detours = detours(subPath, subStops, match.values.toSet()),
            servedStopIDs = stops.map { it.id }.filterTo(HashSet()) { match[it] != null },
        )
    }

    /** 區間車有停、但不是主線站牌的那幾站（前後接到最近的共同站）＝另外繞行的路段 */
    fun detours(subPath: List<GeoPoint>, subStops: List<BusStop>, matchedSubIDs: Set<String>): List<List<GeoPoint>> {
        val stops = subStops.filter { it.location.isValid }
        if (stops.size < 2) return emptyList()
        val path = if (subPath.size >= 2) subPath else stops.map { it.location }
        val cuts = projectAll(stops.map { it.location }, path)
        val result = ArrayList<List<GeoPoint>>()
        var i = 0
        while (i < stops.size) {
            if (stops[i].id in matchedSubIDs) { i++; continue }
            var end = i
            while (end + 1 < stops.size && stops[end + 1].id !in matchedSubIDs) end++
            val from = max(i - 1, 0)
            val to = min(end + 1, stops.size - 1)
            if (from < to) result.add(slice(path, cuts[from], cuts[to]))
            i = end + 1
        }
        return result.filter { it.size >= 2 }
    }

    /** 依序把每個點投影到線型上（只往前找，環狀線回到起點附近時不會跳回開頭） */
    fun projectAll(points: List<GeoPoint>, path: List<GeoPoint>): List<PathCut> {
        var start = 0
        return points.map { p -> project(p, path, start).also { start = it.index } }
    }

    /** 線型上（從第 start 段開始）離某點最近的位置 */
    fun project(p: GeoPoint, path: List<GeoPoint>, start: Int = 0): PathCut {
        if (path.size < 2) return PathCut(0, path.firstOrNull() ?: p)
        // 以該點為原點的平面座標（公尺），短距離內夠準
        val kx = 111_320 * cos(p.lat * PI / 180)
        val ky = 110_540.0
        val first = min(start, path.size - 2)
        var best = PathCut(first, path[first])
        var bestDistance = Double.POSITIVE_INFINITY
        for (i in first until path.size - 1) {
            val ax = (path[i].lon - p.lon) * kx
            val ay = (path[i].lat - p.lat) * ky
            val bx = (path[i + 1].lon - p.lon) * kx
            val by = (path[i + 1].lat - p.lat) * ky
            val dx = bx - ax
            val dy = by - ay
            val length2 = dx * dx + dy * dy
            val t = if (length2 > 0) (-(ax * dx + ay * dy) / length2).coerceIn(0.0, 1.0) else 0.0
            val cx = ax + t * dx
            val cy = ay + t * dy
            val d = sqrt(cx * cx + cy * cy)
            if (d < bestDistance) {
                bestDistance = d
                best = PathCut(i, GeoPoint(lat = p.lat + cy / ky, lon = p.lon + cx / kx))
            }
        }
        return best
    }

    /** 線型上兩個投影位置之間的那一段（含兩端） */
    fun slice(path: List<GeoPoint>, a: PathCut, b: PathCut): List<GeoPoint> {
        if (b.index < a.index) return listOf(a.point, b.point)
        val middle = if (b.index > a.index) path.subList(a.index + 1, b.index + 1) else emptyList()
        // 投影點剛好落在線型頂點上時會重複，去掉相鄰的重複點
        val result = ArrayList<GeoPoint>(middle.size + 2)
        result.add(a.point)
        for (p in middle) if (result.last() != p) result.add(p)
        if (result.last() != b.point) result.add(b.point)
        return result
    }
}

/** 路線頁上和主線一起顯示的區間車。 */
class ShortTurnLink private constructor(
    val route: BusRoute,
    /** 主線方向 → 區間車對應的方向與站牌 */
    val matches: Map<Int, ShortTurnRoutes.DirectionMatch>,
    /** 區間車方向 → 主線方向 */
    private val mainDirection: Map<Int, Int>,
    /** 區間車站牌代碼 → 主線站牌代碼 */
    private val mainStop: Map<String, String>,
    /** 區間車站牌代碼 → 站牌（收藏時用區間車自己的站名、位置） */
    private val shortTurnStops: Map<String, BusStop>,
    /** 區間車方向 → 站序與線型（地圖上畫區間車行駛的路段用） */
    val shortTurnDirections: Map<Int, RouteDirection>,
) {
    /** 主線某方向某站在區間車上的站牌與方向（加入收藏時一起加）；區間車沒停這站回 null */
    fun shortTurnStop(direction: Int, mainStopID: String): Pair<BusStop, Int>? {
        val m = matches[direction] ?: return null
        val stop = m.stops[mainStopID]?.let { shortTurnStops[it] } ?: return null
        return stop to m.direction
    }

    /** 主線某方向某站在區間車上的站牌代碼；區間車沒停這站回 null */
    fun shortTurnStopID(direction: Int, mainStopID: String): String? = matches[direction]?.stops?.get(mainStopID)

    /** 這個方向區間車有沒有行駛 */
    fun serves(direction: Int): Boolean = matches[direction] != null

    /**
     * 區間車的公車換成主線的方向與站牌，才能和主線的公車一起畫在地圖、時刻表上
     * （方向對不上主線的公車略過，免得兩個方向都顯示）
     */
    fun mainLineVehicles(list: List<BusVehicle>): List<BusVehicle> = list.mapNotNull { v ->
        val direction = if (v.direction != null) mainDirection[v.direction] ?: return@mapNotNull null else null
        v.copy(direction = direction, stopID = v.stopID?.let { mainStop[it] })
    }

    companion object {
        /** 兩條路線沒有任何方向對得上時回 null */
        fun create(route: BusRoute, main: RouteDetail, shortTurn: RouteDetail): ShortTurnLink? {
            val matches = LinkedHashMap<Int, ShortTurnRoutes.DirectionMatch>()
            for (d in main.directions) ShortTurnRoutes.match(d, shortTurn.directions)?.let { matches[d.direction] = it }
            if (matches.isEmpty()) return null
            val mainDirection = HashMap<Int, Int>()
            val mainStop = HashMap<String, String>()
            for ((mainDir, m) in matches) {
                mainDirection.putIfAbsent(m.direction, mainDir)
                for ((mainID, subID) in m.stops) mainStop.putIfAbsent(subID, mainID)
            }
            return ShortTurnLink(
                route = route,
                matches = matches,
                mainDirection = mainDirection,
                mainStop = mainStop,
                shortTurnStops = shortTurn.directions.flatMap { it.stops }.associateBy { it.id },
                shortTurnDirections = shortTurn.directions.associateBy { it.direction },
            )
        }
    }
}
