package com.louishsueh.taiwantransit.feature.route

import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import com.louishsueh.taiwantransit.core.FavoritesStore
import com.louishsueh.taiwantransit.core.ReminderManager
import com.louishsueh.taiwantransit.model.ArrivalState
import com.louishsueh.taiwantransit.model.BusRoute
import com.louishsueh.taiwantransit.model.BusSource
import com.louishsueh.taiwantransit.model.BusStop
import com.louishsueh.taiwantransit.model.BusVehicle
import com.louishsueh.taiwantransit.model.GeoPoint
import com.louishsueh.taiwantransit.model.RouteDetail
import com.louishsueh.taiwantransit.model.RouteDirection
import com.louishsueh.taiwantransit.model.ShortTurnLink
import com.louishsueh.taiwantransit.model.ShortTurnRoutes
import com.louishsueh.taiwantransit.model.SkippedStops
import com.louishsueh.taiwantransit.model.StopArrival
import com.louishsueh.taiwantransit.model.isRunning
import com.louishsueh.taiwantransit.model.keyed
import com.louishsueh.taiwantransit.model.scheduledValue
import com.louishsueh.taiwantransit.model.sortValue
import com.louishsueh.taiwantransit.net.userMessage
import com.louishsueh.taiwantransit.provider.BusProvider
import com.louishsueh.taiwantransit.provider.BusProviders
import com.louishsueh.taiwantransit.provider.timetable.BusTimetableStore
import com.louishsueh.taiwantransit.provider.timetable.blend
import com.louishsueh.taiwantransit.util.Fmt
import com.louishsueh.taiwantransit.util.attempt
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.async
import kotlinx.coroutines.delay
import kotlinx.coroutines.supervisorScope
import kotlinx.coroutines.withContext
import java.time.Instant
import kotlin.math.PI
import kotlin.math.cos
import kotlin.math.max
import kotlin.math.sqrt

class RouteDetailViewModel(val route: BusRoute, focusStopID: String?, private val initialDirection: Int?) {
    /** 畫面上的站序：不含虛擬站，也不含接下來的班次都不會停的站 */
    var detail by mutableStateOf<RouteDetail?>(null)

    /** 含「不停靠」的站：恢復停靠時才放得回去 */
    var fullDetail: RouteDetail? = null
    var directionIndex by mutableIntStateOf(0)

    /** stopID → 到站狀態 */
    var arrivals by mutableStateOf<Map<String, ArrivalState>>(emptyMap())
    var vehicles by mutableStateOf<List<BusVehicle>>(emptyList())
    var isLoading by mutableStateOf(true)
        private set
    var loadError by mutableStateOf<String?>(null)
        private set
    var arrivalError by mutableStateOf<String?>(null)
        private set
    var countdown by mutableIntStateOf(0)
        private set
    var lastUpdated by mutableStateOf<Instant?>(null)
    var focusStopID by mutableStateOf(focusStopID)

    /** 定位的站變成不停靠、自動換到旁邊的站的次數（畫面用來移動地圖） */
    var unservedFocusMoves by mutableIntStateOf(0)
        private set

    /** 區間車（例如紅7 的紅7區）：時刻表右側另外顯示它的到站時間；沒有區間車時為 null */
    var shortTurn by mutableStateOf<ShortTurnLink?>(null)

    /** 區間車 stopID → 到站狀態 */
    var shortTurnArrivals by mutableStateOf<Map<String, ArrivalState>>(emptyMap())

    /** 主線方向 → 地圖上區間車行駛的路段（深淺分段） */
    var shortTurnSegments by mutableStateOf<Map<Int, ShortTurnRoutes.MapSegments>>(emptyMap())
        private set

    /** 使用者點選了定位的站：顯示下一班到這站與後面各站還要多久（自動定位的站不算） */
    var showsTripForecast by mutableStateOf(false)
        private set

    /** 主線、區間車上一次查到的公車（站牌還沒換掉略過的站），算混合預估用 */
    private var reportedVehicles: List<BusVehicle> = emptyList()
    private var shortTurnReportedVehicles: List<BusVehicle> = emptyList()

    /** 區間車的車牌（推算主線的下一班時不算） */
    private var shortTurnPlates: Set<String> = emptySet()

    /** 主線、區間車略過的虛擬站（地圖與時刻表都不顯示） */
    private var skippedStops = SkippedStops()
    private var shortTurnSkippedStops = SkippedStops()

    /** 接下來的班次都不會停而略過的站 */
    private var unservedStops = SkippedStops()

    private val provider: BusProvider get() = BusProviders.provider(route.source)

    val displayRoute: BusRoute get() = detail?.route ?: route
    val currentDirection: RouteDirection? get() = detail?.directions?.getOrNull(directionIndex)

    /** 時刻表右側區間車那一格要顯示什麼 */
    sealed interface ShortTurnCell {
        /** 到站狀態（null＝還在載入） */
        data class Arrival(val state: ArrivalState?) : ShortTurnCell

        /** 區間車不停這一站 */
        data object NotServed : ShortTurnCell
    }

    /** 收藏這一站時要一起加入的區間車站牌（區間車沒停這站就沒有） */
    fun favoriteCompanions(stop: BusStop): List<FavoritesStore.Entry> {
        val link = shortTurn ?: return emptyList()
        val (sub, direction) = currentDirection?.let { link.shortTurnStop(it.direction, stop.id) } ?: return emptyList()
        return listOf(FavoritesStore.Entry(link.route, sub.id, sub.name, direction, sub.location))
    }

    /** 某方向某站的區間車到站狀態；這條路線沒有區間車時回 null（時刻表只顯示一欄） */
    fun shortTurnCell(stopID: String, direction: Int? = currentDirection?.direction): ShortTurnCell? {
        val link = shortTurn ?: return null
        val subID = link.shortTurnStopID(direction ?: return null, stopID) ?: return ShortTurnCell.NotServed
        return ShortTurnCell.Arrival(shortTurnArrivals[subID] ?: if (lastUpdated == null) null else ArrivalState.Unknown)
    }

    /** 目前方向還沒發車的下一班：「17:20 從內湖發車」，平常不一定會開的加註「（不一定開）」。推算不出來但有公告班距時改說班距，再沒有回 null */
    val nextDepartureText: String?
        get() {
            val dir = currentDirection ?: return null
            val states = dir.stops.mapNotNull { arrivals[it.id] }
            val next = states.mapNotNull { it.scheduledValue }.minByOrNull { it.departure }
            if (next != null) {
                val from = if (next.origin.isEmpty()) "" else "從${next.origin}"
                val verb = if (next.departure > Instant.now()) "發車" else "已到發車時間"
                return "下一班 ${Fmt.time(next.departure)} $from$verb${if (next.isUnsure) "（不一定開）" else ""}"
            }
            if (ArrivalState.NotDeparted(null) !in states) return null
            val uid = if (route.source == BusSource.taipeiOpenData) "TPE${route.providerID}" else route.providerID
            return BusTimetableStore.shared.headwayText(uid)?.let { "下一班尚未發車，公告班距 $it" }
        }

    fun vehicles(stopID: String, direction: Int? = currentDirection?.direction): List<BusVehicle> =
        vehicles.filter { it.stopID == stopID && (it.direction == null || it.direction == direction || direction == 2) }

    /** 點選站牌：定位到這站並顯示下一班到後面各站的時間；再點一次同一站就收起來 */
    fun tapStop(stop: BusStop) {
        showsTripForecast = !(showsTripForecast && focusStopID == stop.id)
        focusStopID = stop.id
    }

    /** 下一班到點選的站與後面各站還要多久；沒有點選、或沒有車會來時為 null */
    val tripForecast: BusTripForecast?
        get() {
            val focus = focusStopID.takeIf { showsTripForecast } ?: return null
            val dir = currentDirection ?: return null
            return BusTripForecast.create(
                dir.stops, focus, arrivals,
                vehicles.filter { it.plate !in shortTurnPlates && (it.direction == null || it.direction == dir.direction || dir.direction == 2) },
            )
        }

    val busPins: List<BusPin>
        get() {
            val dir = currentDirection ?: return emptyList()
            val path = orientedPath(dir)
            return vehicles.mapNotNull { bus ->
                val location = bus.location?.takeIf { it.isValid } ?: return@mapNotNull null
                if (bus.direction != null && bus.direction != dir.direction && dir.direction != 2) return@mapNotNull null
                BusPin(bus.plate, location, travelBearing(location, bus.stopID, bus.heading, path, dir.stops), bus.updatedAt, bus.speed)
            }
        }

    suspend fun load() {
        isLoading = true
        try {
            // 區間車的站序和主線一起下載
            val (main, sub) = supervisorScope {
                val sub = async { shortTurnDetail(route, provider) }
                val main = async { provider.routeDetail(route) }
                main.await() to sub.await()
            }
            val (d, skipped) = SkippedStops.remove(main)
            skippedStops = skipped
            if (sub != null) {
                val (subRoute, fullSubDetail) = sub
                val (subDetail, subSkipped) = SkippedStops.remove(fullSubDetail)
                val link = withContext(Dispatchers.Default) { ShortTurnLink.create(subRoute, d, subDetail) }
                if (link != null) {
                    val segments = withContext(Dispatchers.Default) { mapSegments(d, link) }
                    shortTurn = link
                    shortTurnSkippedStops = subSkipped
                    shortTurnSegments = segments
                }
            }
            fullDetail = d
            focusStopID = focusStopID?.let { skipped.realStopID(it, initialDirection) }
            val focus = focusStopID
            val byFocus = if (focus == null) -1 else d.directions.indexOfFirst { dir -> dir.stops.any { it.id == focus } }
            val byDirection = if (initialDirection == null) -1 else d.directions.indexOfFirst { it.direction == initialDirection }
            directionIndex = if (byFocus >= 0) byFocus else if (byDirection >= 0) byDirection else directionIndex
            detail = d
            loadError = null
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            loadError = e.userMessage
        } finally {
            isLoading = false
        }
    }

    suspend fun refresh(reminders: ReminderManager? = null) = supervisorScope {
        val link = shortTurn
        val arrivalsTask = async { provider.arrivals(route) }
        val vehiclesTask = async { provider.vehicles(route) }
        val subArrivalsTask = async { link?.let { attempt { provider.arrivals(it.route) } } }
        val subVehiclesTask = async { link?.let { attempt { provider.vehicles(it.route) } } }
        // 官方預估先回來：用上一次的公車位置算混合預估；公車位置回來再算一次。這樣畫面不會每次都先跳回官方的時間
        var official: Map<String, ArrivalState>? = null
        var shortTurnOfficial: Map<String, ArrivalState>? = null
        try {
            val list = arrivalsTask.await()
            val states = arrivalMap(list, route.providerID)
            official = states
            arrivals = BusTimetableStore.shared.blend(states, reportedVehicles, route)
            arrivalError = null
            reminders?.update(list.keyed())
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            arrivalError = e.userMessage
        }
        if (link != null) subArrivalsTask.await()?.let {
            val states = arrivalMap(it, link.route.providerID)
            shortTurnOfficial = states
            shortTurnArrivals = BusTimetableStore.shared.blend(states, shortTurnReportedVehicles, link.route)
        }
        hideUnservedStops()
        attempt { vehiclesTask.await() }?.let { all ->
            reportedVehicles = all
            official?.let { arrivals = BusTimetableStore.shared.blend(it, all, route) }
            val v = skippedStops.relocate(all)
            // 區間車的公車也畫上去（換成主線的方向與站牌）
            val extra = if (link == null) emptyList() else subVehiclesTask.await()?.let { subVehicles ->
                shortTurnReportedVehicles = subVehicles
                shortTurnOfficial?.let { shortTurnArrivals = BusTimetableStore.shared.blend(it, subVehicles, link.route) }
                link.mainLineVehicles(shortTurnSkippedStops.relocate(subVehicles))
            }.orEmpty()
            val plates = v.mapTo(HashSet()) { it.plate }
            shortTurnPlates = extra.mapTo(HashSet()) { it.plate } - plates
            vehicles = unservedStops.relocate(v + extra.filter { it.plate !in plates }).sortedBy { it.plate }
        }
        lastUpdated = Instant.now()
    }

    /**
     * 接下來都沒有車會停的站（見 `unservedStopIDs`）從時刻表和地圖拿掉；恢復停靠後，下次更新會放回來。
     * 區間車還會停的站照樣顯示。
     */
    fun hideUnservedStops() {
        val full = fullDetail ?: return
        val unserved = full.directions.associate { it.direction to unservedStopIDs(it.stops, arrivals) }
        val (visible, skipped) = SkippedStops.remove(full) { stop, direction ->
            if (unserved[direction]?.contains(stop.id) != true) return@remove false
            val sub = shortTurn?.shortTurnStopID(direction, stop.id) ?: return@remove true
            shortTurnArrivals[sub]?.let { !it.isRunning && it != ArrivalState.Unknown } ?: false
        }
        unservedStops = skipped
        if (visible == detail) return
        // 定位的站剛好不停靠：改定位到最近的有停靠的站
        val focus = focusStopID
        val dir = visible.directions.getOrNull(directionIndex)
        val old = full.directions.getOrNull(directionIndex)?.stops?.firstOrNull { it.id == focus }
        if (focus != null && dir != null && old != null && dir.stops.none { it.id == focus }) {
            val near = if (old.location.isValid) nearestStop(dir, old.location) else null
            focusStopID = near?.id ?: skipped.realStopID(focus, dir.direction)
            unservedFocusMoves += 1
        }
        detail = visible
    }

    /** 目前方向的地圖分段；沒有區間車（或這個方向區間車沒開）時為 null，整條線照原樣畫 */
    val currentShortTurnSegments: ShortTurnRoutes.MapSegments? get() = currentDirection?.let { shortTurnSegments[it.direction] }

    suspend fun run(reminders: ReminderManager, interval: Int = refreshInterval) {
        if (detail == null) load()
        if (detail == null) return
        while (true) {
            val started = System.nanoTime()
            refresh(reminders)
            // 從開始查詢那一刻算起，查詢花的時間也算在間隔裡
            countdown = max(interval - ((System.nanoTime() - started) / 1_000_000_000).toInt(), 1)
            while (countdown > 0) {
                delay(1_000)
                countdown -= 1
            }
        }
    }

    /**
     * 換方向時維持定位：已選的站換成另一個方向上的同一站；
     * 原本沒有選站（或另一個方向沒有這站）時，改定位到使用者附近最近的站。
     */
    fun selectDirection(index: Int, userLocation: GeoPoint?) {
        val d = detail ?: return
        if (index !in d.directions.indices || index == directionIndex) return
        val focus = focusStopID(index, userLocation)
        directionIndex = index
        focusStopID = focus
    }

    /** 換到 `index` 方向後要定位的站（不改變目前狀態；左右滑時先用它畫出另一個方向的列表） */
    fun focusStopID(inDirection: Int, userLocation: GeoPoint?): String? {
        val dir = detail?.directions?.getOrNull(inDirection) ?: return null
        val selected = currentDirection?.stops?.firstOrNull { it.id == focusStopID }
        if (selected != null) counterpart(selected, dir)?.let { return it.id }
        return userLocation?.let { nearestStop(dir, it) }?.id
    }

    fun switchDirection(userLocation: GeoPoint?) {
        val d = detail ?: return
        if (d.directions.size > 1) selectDirection((directionIndex + 1) % d.directions.size, userLocation)
    }

    companion object {
        /** 到站時間與公車位置每 20 秒更新一次 */
        const val refreshInterval = 20

        /** 使用者附近（這個距離內）有站牌才自動定位到最近的站 */
        const val nearbyStopDistance = 2_000.0

        /** 對向站牌的最遠距離（同名站找不到時，用位置找對面的站） */
        const val counterpartDistance = 600.0

        /** 主線的區間車與它的站序；沒有區間車或載入失敗回 null（不影響主線） */
        private suspend fun shortTurnDetail(route: BusRoute, provider: BusProvider): Pair<BusRoute, RouteDetail>? {
            val sub = attempt { provider.shortTurnRoute(route) } ?: return null
            return attempt { provider.routeDetail(sub) }?.let { it.route to it }
        }

        /** 每個主線方向各算一次（線型投影比較花時間，不要每次重畫都算） */
        fun mapSegments(main: RouteDetail, link: ShortTurnLink): Map<Int, ShortTurnRoutes.MapSegments> {
            val result = HashMap<Int, ShortTurnRoutes.MapSegments>()
            for (dir in main.directions) {
                val m = link.matches[dir.direction] ?: continue
                val sub = link.shortTurnDirections[m.direction] ?: continue
                ShortTurnRoutes.mapSegments(orientedPath(dir), dir.stops, orientedPath(sub), sub.stops, m.stops)?.let { result[dir.direction] = it }
            }
            return result
        }

        /** stopID → 到站狀態（同站多筆取最早） */
        fun arrivalMap(list: List<StopArrival>, routeProviderID: String): Map<String, ArrivalState> {
            val map = HashMap<String, ArrivalState>()
            for (a in list) {
                if (a.routeProviderID != routeProviderID) continue
                val existing = map[a.stopID]
                if (existing != null && existing.sortValue <= a.state.sortValue) continue
                map[a.stopID] = a.state
            }
            return map
        }

        /**
         * 某方向接下來的班次都不會停的站：
         * - 不停靠（改道、施工等）
         * - 今日未營運，但同方向其他站有車（例如暫時裁撤的站）
         * - 末班駛離，但前面的站還有車要來：後面的班次不繞這一段。例如北環幹線只有尖峰繞士科路、建民里。
         *   用 2026-12-02～12-11 平日晚上的進出站紀錄查過，這種站之後都沒有車再停。
         * 末班車已經開過去的站（前面沒有車要來）不算，照樣顯示「末班駛離」。
         */
        fun unservedStopIDs(stops: List<BusStop>, arrivals: Map<String, ArrivalState>): Set<String> {
            val isRunning = stops.any { arrivals[it.id]?.isRunning == true }
            val result = HashSet<String>()
            var busComing = false
            for (stop in stops) {
                val state = arrivals[stop.id] ?: continue
                if (state.isRunning) busComing = true
                if (state == ArrivalState.NoStop || (state == ArrivalState.NotOperating && isRunning) || (state == ArrivalState.LastBusPassed && busComing)) {
                    result.add(stop.id)
                }
            }
            return result
        }

        /** 路線線型，依行駛方向排好（TDX 線型的點序不一定和行駛方向相同，用站序判斷，反了就倒過來）。 */
        fun orientedPath(direction: RouteDirection): List<GeoPoint> {
            val path = direction.shape.filter { it.isValid }
            val stops = direction.stops.map { it.location }.filter { it.isValid }
            if (path.size < 2 || stops.size < 2) return path
            // 取路線中段的兩站（避開環狀線起訖站重疊），比較它們在線型上的位置
            val a = stops[stops.size / 4]
            val b = stops[max(stops.size * 3 / 4, stops.size / 4 + 1)]
            fun nearestIndex(p: GeoPoint): Int = path.indices.minByOrNull { path[it].distance(p) } ?: 0
            return if (nearestIndex(a) > nearestIndex(b)) path.asReversed() else path
        }

        /**
         * 公車所在位置的行駛方向：
         * 1. 依行駛方向排好的線型上，離公車最近那一段的走向（300 公尺內）
         * 2. 沒有線型時：公車所在站往下一站的方向
         * 3. 都沒有時：車機回報的方位角
         */
        fun travelBearing(point: GeoPoint, stopID: String?, heading: Double?, path: List<GeoPoint>, stops: List<BusStop>): Double? {
            nearestSegmentBearing(path, point, 300.0)?.let { return it }
            val i = if (stopID == null) -1 else stops.indexOfFirst { it.id == stopID }
            if (i >= 0) {
                if (i + 1 < stops.size && stops[i].location.isValid && stops[i + 1].location.isValid) return stops[i].location.bearing(stops[i + 1].location)
                if (i > 0 && stops[i - 1].location.isValid && stops[i].location.isValid) return stops[i - 1].location.bearing(stops[i].location)
            }
            return heading
        }

        /** 線型上離某點最近的一段（公尺內）的走向 */
        fun nearestSegmentBearing(path: List<GeoPoint>, point: GeoPoint, maxDistance: Double): Double? {
            if (path.size < 2) return null
            // 以該點為原點的平面座標（公尺），短距離內夠準
            val kx = 111_320 * cos(point.lat * PI / 180)
            val ky = 110_540.0
            var best = Double.POSITIVE_INFINITY
            var index = -1
            for (i in 0 until path.size - 1) {
                val ax = (path[i].lon - point.lon) * kx
                val ay = (path[i].lat - point.lat) * ky
                val dx = (path[i + 1].lon - point.lon) * kx - ax
                val dy = (path[i + 1].lat - point.lat) * ky - ay
                val length2 = dx * dx + dy * dy
                if (length2 <= 0.01) continue
                val t = (-(ax * dx + ay * dy) / length2).coerceIn(0.0, 1.0)
                val cx = ax + t * dx
                val cy = ay + t * dy
                val d = sqrt(cx * cx + cy * cy)
                if (d < best) {
                    best = d
                    index = i
                }
            }
            if (index < 0 || best > maxDistance) return null
            return path[index].bearing(path[index + 1])
        }

        /** 某方向上離使用者最近的站牌（太遠回傳 null） */
        fun nearestStop(direction: RouteDirection, point: GeoPoint, within: Double = nearbyStopDistance): BusStop? =
            direction.stops.filter { it.location.isValid }.map { it to it.location.distance(point) }.filter { it.second <= within }.minByOrNull { it.second }?.first

        /** 另一個方向上的「同一站」：同站位代碼 → 同名（多個同名取最近）→ 附近的站。 */
        fun counterpart(stop: BusStop, direction: RouteDirection, within: Double = counterpartDistance): BusStop? {
            if (!stop.stationID.isNullOrEmpty()) direction.stops.firstOrNull { it.stationID == stop.stationID }?.let { return it }
            val sameName = direction.stops.filter { it.name == stop.name }
            if (sameName.size == 1) return sameName[0]
            if (sameName.size > 1) {
                if (!stop.location.isValid) return sameName[0]
                return sameName.minByOrNull { it.location.distance(stop.location) }
            }
            if (!stop.location.isValid) return null
            return nearestStop(direction, stop.location, within)
        }
    }
}
