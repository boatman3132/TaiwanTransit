package com.louishsueh.taiwantransit.provider.taipei

import com.louishsueh.taiwantransit.model.ArrivalState
import com.louishsueh.taiwantransit.model.BusRoute
import com.louishsueh.taiwantransit.model.BusSource
import com.louishsueh.taiwantransit.model.BusVehicle
import com.louishsueh.taiwantransit.model.GeoPoint
import com.louishsueh.taiwantransit.model.NearbyStation
import com.louishsueh.taiwantransit.model.RouteDetail
import com.louishsueh.taiwantransit.model.RouteDirection
import com.louishsueh.taiwantransit.model.StopArrival
import com.louishsueh.taiwantransit.model.StopRef
import com.louishsueh.taiwantransit.model.StopSequence
import com.louishsueh.taiwantransit.provider.tdx.TDXCity
import com.louishsueh.taiwantransit.provider.tdx.TDXMapper
import com.louishsueh.taiwantransit.provider.timetable.BusTimetableStore
import com.louishsueh.taiwantransit.util.attempt
import kotlinx.coroutines.async
import kotlinx.coroutines.coroutineScope

/**
 * 雙北公車分流：有 TDX 金鑰時，臺北市（TPE）、新北市（NWT）路線的即時到站、車輛位置、站序、附近站牌、路線清單
 * 改查臺北市資料大平台（Data.Taipei）的公車動態檔案，不佔 TDX 流量。
 * 開放資料查不到（新路線、代碼對不上、平台故障）時回 null，由呼叫端退回 TDX。
 *
 * TDX 的路線、站牌代碼＝業管機關簡碼＋原系統代碼（臺北 307：RouteUID `TPE16111` ↔ 開放資料 route Id `16111`；
 * 站牌 `TPE` + StopID），所以兩邊可以直接互相轉換，收藏的 TDX 路線也能直接用。
 */
object TwinCityBus {
    class Target(val city: TDXCity, val store: TaipeiOpenDataStore, val id: Int)

    /** 有開放資料可以分流的縣市 */
    val cities = listOf(TDXCity.Taipei, TDXCity.NewTaipei)

    fun store(city: TDXCity): TaipeiOpenDataStore? = when (city) {
        TDXCity.Taipei -> TaipeiOpenDataStore.shared
        TDXCity.NewTaipei -> TaipeiOpenDataStore.newTaipei
        else -> null
    }

    /** "TPE16111" → (臺北市, 16111)；不是雙北的代碼回 null */
    fun target(uid: String): Target? {
        val city = TDXCity.forUID(uid) ?: return null
        val store = store(city) ?: return null
        return Target(city, store, uid.drop(city.uidPrefix.length).toIntOrNull() ?: return null)
    }

    /** "TPE123" → 123（前綴不符回 null） */
    fun rawID(uid: String, city: TDXCity): Int? =
        if (uid.uppercase().startsWith(city.uidPrefix)) uid.drop(city.uidPrefix.length).toIntOrNull() else null

    // MARK: - 格式轉換

    /** 開放資料的路線 → TDX 格式（收藏、搜尋結果與 TDX 來源一致） */
    fun tdxRoute(r: BusRoute, city: TDXCity): BusRoute = r.copy(
        source = BusSource.tdx, providerID = city.uidPrefix + r.providerID, city = city.name, cityName = city.zhName,
    )

    fun tdxStation(s: NearbyStation, city: TDXCity): NearbyStation = s.copy(
        id = "${city.uidPrefix}-${s.id}",
        stops = s.stops.map { it.copy(route = tdxRoute(it.route, city), stopID = city.uidPrefix + it.stopID) },
    )

    /** 開放資料的站序 → TDX 格式（站牌代碼加前綴）；沒有這條路線回 null */
    fun directions(route: BusRoute, target: Target, data: TPStaticData): List<RouteDirection>? {
        val dirs = data.stopsByRoute[target.id] ?: return null
        val prefix = target.city.uidPrefix
        return dirs.keys.sorted().mapNotNull { dir ->
            val stops = dirs.getValue(dir).map { it.copy(id = prefix + it.id) }
            if (stops.isEmpty()) null
            else RouteDirection(
                direction = dir, headsign = TDXMapper.headsign(route, dir, stops.last().name), stops = stops,
                shape = stops.map { it.location }.filter { it.isValid },
            )
        }.ifEmpty { null }
    }

    /** 同名站位合併（臺北、新北兩份資料各自有站位，同一個路口會各出現一次） */
    fun merge(list: List<NearbyStation>, limit: Int = 30): List<NearbyStation> {
        val grouped = LinkedHashMap<String, NearbyStation>()
        for (s in list.sortedBy { it.distance }) {
            val existing = grouped[s.name]
            grouped[s.name] = if (existing != null) {
                val known = existing.stops.mapTo(HashSet()) { it.id }
                existing.copy(signCount = existing.signCount + s.signCount, stops = existing.stops + s.stops.filter { it.id !in known })
            } else {
                s
            }
        }
        return grouped.values.take(limit).map { it.sortedByRouteName() }
    }

    // MARK: - 查詢（null＝開放資料沒有，請改查 TDX）

    /** 某縣市的全部路線（TDX 格式），給 `TDXRouteIndex` 用 */
    suspend fun routes(city: TDXCity): List<BusRoute>? {
        val data = store(city)?.loadStatic() ?: return null
        return data.routes.values.map { tdxRoute(it, city) }.ifEmpty { null }
    }

    /**
     * 站序與路線軌跡都用開放資料。第二個值為 true 表示有方向找不到軌跡（目前只用站牌連線），
     * 呼叫端可以再向 TDX 補線型。
     */
    suspend fun routeDetail(route: BusRoute): Pair<RouteDetail, Boolean>? {
        val t = target(route.providerID) ?: return null
        return coroutineScope {
            val shapes = async { attempt { t.store.loadShapes() } }
            val directions = directions(route, t, t.store.loadStatic()) ?: return@coroutineScope null
            val (applied, missing) = applyShapes(shapes.await()?.get(t.id), directions)
            RouteDetail(route, applied) to missing
        }
    }

    /**
     * 把開放資料的路線軌跡套到站序上（方向對得上、至少兩點才用）。
     * 第二個值表示還有方向沒有軌跡。
     */
    fun applyShapes(shapes: Map<Int, List<GeoPoint>>?, directions: List<RouteDirection>): Pair<List<RouteDirection>, Boolean> {
        var missing = false
        val result = directions.map { d ->
            val points = shapes?.get(d.direction)
            if (points != null && points.size >= 2) {
                d.copy(shape = points)
            } else {
                missing = true
                d
            }
        }
        return result to missing
    }

    /** 只要站序（不載入路線軌跡） */
    suspend fun stopSequences(route: BusRoute): List<StopSequence>? {
        val t = target(route.providerID) ?: return null
        return directions(route, t, t.store.loadStatic())?.map { d -> StopSequence(d.direction, d.stops.map { it.id }) }
    }

    suspend fun arrivals(route: BusRoute): List<StopArrival>? {
        val t = target(route.providerID) ?: return null
        val byStop = t.store.loadEstimates()[t.id]
        if (!byStop.isNullOrEmpty()) {
            return BusTimetableStore.shared.fillIn(byStop, route.providerID).map { (sid, state) ->
                StopArrival(route.providerID, t.city.uidPrefix + sid, null, state)
            }
        }
        // 這時段沒有任何預估：路線確實存在就照實回空的，不必再問 TDX
        return if (t.store.loadStatic().routes.containsKey(t.id)) emptyList() else null
    }

    suspend fun vehicles(route: BusRoute): List<BusVehicle>? {
        val t = target(route.providerID) ?: return null
        val data = t.store.loadStatic()
        if (!data.routes.containsKey(t.id)) return null
        return TaipeiOpenDataProvider.liveVehicles(t.store, t.id, data).map { v ->
            v.copy(stopID = v.stopID?.let { t.city.uidPrefix + it })
        }
    }

    /**
     * 收藏站牌的到站時間：開放資料查得到的直接回，其餘（不是雙北、代碼對不上、平台故障）放在第二個清單交給 TDX。
     * 只讀即時到站檔，不載入站牌靜態資料（小工具記憶體有限）。
     */
    suspend fun arrivals(refs: List<StopRef>): Pair<List<StopArrival>, List<StopRef>> {
        val found = ArrayList<StopArrival>()
        val rest = ArrayList<StopRef>()
        for ((city, list) in refs.groupBy { target(it.route.providerID)?.city }) {
            val estimates = city?.let { store(it) }?.let { attempt { it.loadEstimates() } }
            if (city == null || estimates == null) {
                rest += list
                continue
            }
            val states = HashMap<Int, Map<Int, ArrivalState>>()
            for (rid in list.mapNotNull { rawID(it.route.providerID, city) }.toSet()) {
                val byStop = estimates[rid] ?: continue
                states[rid] = BusTimetableStore.shared.fillIn(byStop, city.uidPrefix + rid)
            }
            for (ref in list) {
                val state = rawID(ref.route.providerID, city)?.let { states[it] }?.let { byStop -> rawID(ref.stopID, city)?.let { byStop[it] } }
                if (state != null) found += StopArrival(ref.route.providerID, ref.stopID, ref.direction, state) else rest += ref
            }
        }
        return found to rest
    }

    /** 雙北的附近站牌（TDX 格式）；兩份資料都沒有站位（不在雙北、平台故障）時回空清單 */
    suspend fun nearbyStations(point: GeoPoint, radius: Double): List<NearbyStation> = merge(
        cities.flatMap { city ->
            val data = store(city)?.let { attempt { it.loadStatic() } } ?: return@flatMap emptyList()
            TaipeiOpenDataProvider.nearby(point, radius, data).map { tdxStation(it, city) }
        },
    )
}
