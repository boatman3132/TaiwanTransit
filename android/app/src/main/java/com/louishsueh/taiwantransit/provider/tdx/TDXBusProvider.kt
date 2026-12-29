package com.louishsueh.taiwantransit.provider.tdx

import com.louishsueh.taiwantransit.model.ArrivalKey
import com.louishsueh.taiwantransit.model.ArrivalState
import com.louishsueh.taiwantransit.model.BusDataTime
import com.louishsueh.taiwantransit.model.BusRoute
import com.louishsueh.taiwantransit.model.BusSource
import com.louishsueh.taiwantransit.model.BusVehicle
import com.louishsueh.taiwantransit.model.GeoPoint
import com.louishsueh.taiwantransit.model.InfoItem
import com.louishsueh.taiwantransit.model.NearbyStation
import com.louishsueh.taiwantransit.model.RouteDetail
import com.louishsueh.taiwantransit.model.RouteDirection
import com.louishsueh.taiwantransit.model.ShortTurnRoutes
import com.louishsueh.taiwantransit.model.StationRouteStop
import com.louishsueh.taiwantransit.model.StopArrival
import com.louishsueh.taiwantransit.model.StopRef
import com.louishsueh.taiwantransit.model.StopSequence
import com.louishsueh.taiwantransit.net.TransitError
import com.louishsueh.taiwantransit.provider.BusProvider
import com.louishsueh.taiwantransit.provider.taipei.TwinCityBus
import com.louishsueh.taiwantransit.provider.taipei.sortedByRouteName
import com.louishsueh.taiwantransit.util.Fmt
import com.louishsueh.taiwantransit.util.WKT
import com.louishsueh.taiwantransit.util.attempt
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.async
import kotlinx.coroutines.coroutineScope
import java.util.Locale
import kotlin.math.max

/** TDX 資料轉換（純函式，方便單元測試）。 */
object TDXMapper {
    fun route(r: TDXRaw.Route, fallbackCity: TDXCity? = null): BusRoute {
        val city = TDXCity.forUID(r.RouteUID) ?: r.City?.let { TDXCity.named(it) } ?: fallbackCity
        val operators = (r.Operators ?: emptyList()).mapNotNull { it.OperatorName?.zh }.filter { it.isNotEmpty() }
        val details = ArrayList<InfoItem>()
        fun add(title: String, value: String?) {
            val v = value?.trim()
            if (!v.isNullOrEmpty()) details.add(InfoItem(title, v))
        }
        add("營運業者", operators.joinToString("、"))
        add("票價", r.TicketPriceDescriptionZh)
        add("分段緩衝區", r.FareBufferZoneDescriptionZh)
        add("路線圖", r.RouteMapImageUrl)
        return BusRoute(
            source = BusSource.tdx,
            providerID = r.RouteUID,
            name = r.RouteName.zh,
            departure = r.DepartureStopNameZh?.trim() ?: "",
            destination = r.DestinationStopNameZh?.trim() ?: "",
            city = city?.name ?: "",
            cityName = city?.zhName ?: "",
            operatorName = operators.firstOrNull() ?: "",
            details = details,
        )
    }

    fun directions(route: BusRoute, stopOfRoutes: List<TDXRaw.StopOfRoute>, shapes: List<TDXRaw.Shape>): List<RouteDirection> {
        // 同一方向有好幾條子路線時取站數最多的
        val best = HashMap<Int, TDXRaw.StopOfRoute>()
        for (s in stopOfRoutes) {
            if (s.RouteUID != route.providerID) continue
            val d = s.Direction ?: 0
            if ((best[d]?.Stops?.size ?: -1) < s.Stops.size) best[d] = s
        }
        return best.keys.sorted().mapNotNull { d ->
            val sor = best.getValue(d)
            if (sor.Stops.isEmpty()) return@mapNotNull null
            val stops = sor.busStops()
            val sameDirection = shapes.filter { (it.Direction ?: d) == d }
            val wkt = (sameDirection.firstOrNull { it.SubRouteUID == null || it.SubRouteUID == sor.SubRouteUID }
                ?: sameDirection.firstOrNull())?.Geometry
            val shape = wkt?.let { WKT.parsePoints(it) } ?: emptyList()
            RouteDirection(
                direction = d, headsign = headsign(route, d, stops.last().name), stops = stops,
                shape = if (shape.size >= 2) shape else stops.map { it.location }.filter { it.isValid },
            )
        }
    }

    /** 路線沒有起訖站名時，用該方向最後一站 */
    fun headsign(route: BusRoute, direction: Int, lastStop: String): String =
        if ((direction == 0 && route.destination.isEmpty()) || (direction == 1 && route.departure.isEmpty())) "往$lastStop"
        else route.headsign(direction)

    fun state(e: TDXRaw.ETA): ArrivalState = when (e.StopStatus ?: 0) {
        0 -> e.EstimateTime?.let { ArrivalState.Seconds(max(0, it)) } ?: ArrivalState.NotDeparted(Fmt.parseISO(e.NextBusTime))
        1 -> ArrivalState.NotDeparted(Fmt.parseISO(e.NextBusTime))
        2 -> ArrivalState.NoStop
        3 -> ArrivalState.LastBusPassed
        4 -> ArrivalState.NotOperating
        else -> ArrivalState.Unknown
    }

    fun arrivals(list: List<TDXRaw.ETA>): List<StopArrival> = list.mapNotNull { e ->
        StopArrival(e.RouteUID ?: return@mapNotNull null, e.StopUID ?: return@mapNotNull null, e.Direction, state(e))
    }

    fun vehicles(a1: List<TDXRaw.A1>, a2: List<TDXRaw.A2>): List<BusVehicle> {
        fun plate(raw: String?): String? = raw?.trim()?.takeIf { it.isNotEmpty() && it != "-1" }
        val result = HashMap<String, BusVehicle>()
        for (e in a2) {
            val plate = plate(e.PlateNumb) ?: continue
            result[plate] = BusVehicle(
                plate = plate, direction = e.Direction, location = null, stopID = e.StopUID,
                isAtStop = e.A2EventType == 1, isAccessible = false, heading = null,
            )
        }
        for (b in a1) {
            val plate = plate(b.PlateNumb) ?: continue
            val v = result[plate] ?: BusVehicle(
                plate = plate, direction = b.Direction, location = null, stopID = null,
                isAtStop = false, isAccessible = false, heading = null,
            )
            result[plate] = v.copy(
                location = b.BusPosition?.point,
                heading = b.Azimuth,
                speed = b.Speed,
                updatedAt = BusDataTime.parse(b.GPSTime),
                direction = v.direction ?: b.Direction,
            )
        }
        return result.values.sortedBy { it.plate }
    }

    /** 把站位資料轉成附近站牌；方向與起訖站需另外由路線、到站資料補上。 */
    fun stations(
        raw: List<TDXRaw.Station>, point: GeoPoint, routes: Map<String, BusRoute>,
        directions: Map<ArrivalKey, Int>, travel: Map<ArrivalKey, StopTravel> = emptyMap(),
    ): List<NearbyStation> {
        val grouped = LinkedHashMap<String, NearbyStation>()
        val sorted = raw.mapNotNull { s -> s.StationPosition?.point?.let { Triple(s, it, it.distance(point)) } }.sortedBy { it.third }
        for ((s, p, distance) in sorted) {
            val stops = (s.Stops ?: emptyList()).map { st ->
                val route = routes[st.RouteUID] ?: BusRoute(
                    source = BusSource.tdx, providerID = st.RouteUID, name = st.RouteName?.zh ?: st.RouteUID,
                    departure = "", destination = "", city = TDXCity.forUID(st.RouteUID)?.name ?: "",
                    cityName = TDXCity.forUID(st.RouteUID)?.zhName ?: "", operatorName = "",
                )
                val key = ArrivalKey(st.RouteUID, st.StopUID)
                val t = travel[key]
                StationRouteStop(
                    route = route, stopID = st.StopUID, stopName = st.StopName?.zh ?: s.StationName.zh,
                    // 方向以站序為準（站序裡找得到這個站牌），其次才用即時到站資料的方向
                    direction = t?.direction ?: directions[key] ?: 0,
                    heading = t?.heading, nextStopName = t?.nextStopName, signLocation = p,
                )
            }
            if (stops.isEmpty()) continue
            val name = s.StationName.zh
            val existing = grouped[name]
            grouped[name] = if (existing != null) {
                val known = existing.stops.mapTo(HashSet()) { it.id }
                existing.copy(signCount = existing.signCount + 1, stops = existing.stops + stops.filter { it.id !in known })
            } else {
                NearbyStation(s.StationUID, name, p, distance, 1, stops)
            }
        }
        return grouped.values.map { it.sortedByRouteName() }
    }

    /** 組 OData 的 or 篩選條件。 */
    fun orFilter(clauses: List<String>): String = clauses.joinToString(" or ")
}

/**
 * TDX 公車（全台，需金鑰）。
 *
 * 雙北路線（RouteUID 開頭 TPE、NWT）的站序、到站時間、車輛位置、附近站牌改查臺北市資料大平台的公車動態檔案
 * （`TwinCityBus`），不佔 TDX 流量；開放資料查不到或暫時故障時才退回 TDX。只有路線線型仍向 TDX 取（存在手機 7 天）。
 */
class TDXBusProvider(
    private val client: TDXClient = TDXClient.shared,
    private val index: TDXRouteIndex = TDXRouteIndex.shared,
    private val sequences: TDXStopSequenceStore = TDXStopSequenceStore.shared,
) : BusProvider {
    override val source = BusSource.tdx

    private fun city(route: BusRoute): TDXCity = TDXCity.named(route.city) ?: TDXCity.forUID(route.providerID) ?: TDXCity.Taipei

    private fun filter(route: BusRoute) = mapOf("\$filter" to "RouteUID eq ${TDXClient.literal(route.providerID)}")

    /** 在本機路線索引搜尋（每個縣市的路線清單只下載一次），打字時不再呼叫 TDX。 */
    override suspend fun searchRoutes(keyword: String): List<BusRoute> = index.search(keyword, TDXCitySettings.load())

    /** 區間車在同縣市的本機路線索引裡找（不呼叫 API） */
    override suspend fun shortTurnRoute(route: BusRoute): BusRoute? {
        val list = attempt { index.routes(city(route)) } ?: return null
        return ShortTurnRoutes.shortTurn(route, list)
    }

    override suspend fun routeDetail(route: BusRoute): RouteDetail {
        val path = "${city(route).busPathComponent}/${TDXClient.segment(route.name)}"
        attempt { TwinCityBus.routeDetail(route) }?.let { (detail, needsShape) ->
            // 站序與路線軌跡都用開放資料；只有開放資料缺軌跡的路線才向 TDX 補，再查不到就用站牌連線
            if (!needsShape) return detail
            val shapes = attempt { client.get<List<TDXRaw.Shape>>("basic/v2/Bus/Shape/$path", filter(route)) } ?: emptyList()
            return RouteDetail(route, applyShapes(shapes, detail.directions))
        }
        return coroutineScope {
            val shapes = async { attempt { client.get<List<TDXRaw.Shape>>("basic/v2/Bus/Shape/$path", filter(route)) } ?: emptyList() }
            val stops = client.get<List<TDXRaw.StopOfRoute>>("basic/v2/Bus/StopOfRoute/$path", filter(route))
            val directions = TDXMapper.directions(route, stops, shapes.await())
            if (directions.isEmpty()) throw TransitError.NotFound
            RouteDetail(route, directions)
        }
    }

    override suspend fun arrivals(route: BusRoute): List<StopArrival> {
        attempt { TwinCityBus.arrivals(route) }?.let { return it }
        return TDXMapper.arrivals(
            client.get("basic/v2/Bus/EstimatedTimeOfArrival/${city(route).busPathComponent}/${TDXClient.segment(route.name)}", filter(route)),
        )
    }

    override suspend fun vehicles(route: BusRoute): List<BusVehicle> {
        attempt { TwinCityBus.vehicles(route) }?.let { return it }
        val path = "${city(route).busPathComponent}/${TDXClient.segment(route.name)}"
        return coroutineScope {
            val a1 = async { attempt { client.get<List<TDXRaw.A1>>("basic/v2/Bus/RealTimeByFrequency/$path", filter(route)) } ?: emptyList() }
            val a2 = async { attempt { client.get<List<TDXRaw.A2>>("basic/v2/Bus/RealTimeNearStop/$path", filter(route)) } ?: emptyList() }
            TDXMapper.vehicles(a1.await(), a2.await())
        }
    }

    override suspend fun nearbyStations(point: GeoPoint, radius: Double): List<NearbyStation> {
        // 在雙北：直接用開放資料的站位（TDX 查附近站牌一次要好幾個請求）
        TwinCityBus.nearbyStations(point, radius).takeIf { it.isNotEmpty() }?.let { return it }
        val stations = client.get<List<TDXRaw.Station>>(
            "advanced/v2/Bus/Station/NearBy",
            mapOf("\$spatialFilter" to spatialFilter(point, radius), "\$top" to "40"),
        )
        // 補路線起訖站與方向（依縣市分批查詢）
        val routes = HashMap<String, BusRoute>()
        val directions = HashMap<ArrivalKey, Int>()
        val travel = HashMap<ArrivalKey, StopTravel>()
        for ((city, stops) in stations.flatMap { it.Stops ?: emptyList() }.groupBy { TDXCity.forUID(it.RouteUID) ?: TDXCity.Taipei }) {
            val wanted = stops.mapTo(HashSet()) { it.RouteUID }
            // 先用本機路線索引；索引裡沒有的（例如新路線）才呼叫 API
            attempt { index.routes(city) }?.forEach { r -> if (r.providerID in wanted) routes[r.providerID] = r }
            for (chunk in (wanted - routes.keys).sorted().chunked(25)) {
                val filter = TDXMapper.orFilter(chunk.map { "RouteUID eq ${TDXClient.literal(it)}" })
                attempt { client.get<List<TDXRaw.Route>>("basic/v2/Bus/Route/${city.busPathComponent}", mapOf("\$filter" to filter)) }
                    ?.forEach { r -> routes[r.RouteUID] = TDXMapper.route(r, fallbackCity = city) }
            }
            // 站序（存手機 7 天）：行進方向、下一站，也順便得到去返程
            val found = sequences.travel(stops, city)
            for ((key, value) in found) travel.putIfAbsent(key, value)
            // 站序裡找不到的站牌才用即時到站資料補方向
            val unresolved = stops.filter { ArrivalKey(it.RouteUID, it.StopUID) !in found }.map { it.StopUID }.distinct().sorted()
            for (chunk in unresolved.chunked(25)) {
                val filter = TDXMapper.orFilter(chunk.map { "StopUID eq ${TDXClient.literal(it)}" })
                val raw = attempt {
                    client.get<List<TDXRaw.ETA>>(
                        "basic/v2/Bus/EstimatedTimeOfArrival/${city.busPathComponent}",
                        mapOf("\$filter" to filter, "\$select" to "RouteUID,StopUID,Direction"),
                    )
                } ?: continue
                for (e in raw) directions[ArrivalKey(e.RouteUID ?: continue, e.StopUID ?: continue)] = e.Direction ?: continue
            }
        }
        return TDXMapper.stations(stations, point, routes, directions, travel)
    }

    override suspend fun arrivals(refs: List<StopRef>): List<StopArrival> {
        // 雙北站牌先查開放資料，查不到的才問 TDX
        val (found, rest) = TwinCityBus.arrivals(refs)
        if (rest.isEmpty()) return found
        val result = ArrayList(found)
        var firstError: Exception? = null
        for ((city, list) in rest.groupBy { city(it.route) }) {
            for (chunk in list.chunked(20)) {
                val filter = TDXMapper.orFilter(
                    chunk.map { "(RouteUID eq ${TDXClient.literal(it.route.providerID)} and StopUID eq ${TDXClient.literal(it.stopID)})" },
                )
                try {
                    result += TDXMapper.arrivals(
                        client.get("basic/v2/Bus/EstimatedTimeOfArrival/${city.busPathComponent}", mapOf("\$filter" to filter)),
                    )
                } catch (e: CancellationException) {
                    throw e
                } catch (e: Exception) {
                    firstError = firstError ?: e
                }
            }
        }
        if (result.isEmpty()) firstError?.let { throw it }
        return result
    }

    /** 雙北路線用開放資料的站序，其他縣市用本機存的 TDX 站序（7 天內查過的路線不再呼叫 API） */
    override suspend fun stopSequences(routes: List<BusRoute>): Map<String, List<StopSequence>> {
        val result = HashMap<String, List<StopSequence>>()
        val rest = ArrayList<BusRoute>()
        for (route in routes) {
            val open = attempt { TwinCityBus.stopSequences(route) }
            if (open != null) result[route.id] = open else rest += route
        }
        for ((city, list) in rest.groupBy { city(it) }) {
            val entries = sequences.entries(list.mapTo(HashSet()) { it.providerID }, city)
            for (route in list) {
                val found = entries[route.providerID]?.sequences.orEmpty().ifEmpty { null } ?: continue
                result[route.id] = found.map { s -> StopSequence(s.direction, s.stops.map { it.id }) }
            }
        }
        return result
    }

    companion object {
        val shared: TDXBusProvider by lazy { TDXBusProvider() }

        fun spatialFilter(point: GeoPoint, radius: Double): String =
            String.format(Locale.US, "nearby(%.6f, %.6f, %d)", point.lat, point.lon, radius.toInt())

        /** 把 TDX 線型套到開放資料的站序上（同方向、至少兩點才用） */
        fun applyShapes(shapes: List<TDXRaw.Shape>, directions: List<RouteDirection>): List<RouteDirection> = directions.map { d ->
            val points = shapes.firstOrNull { (it.Direction ?: d.direction) == d.direction }?.Geometry?.let { WKT.parsePoints(it) }
            if (points != null && points.size >= 2) d.copy(shape = points) else d
        }
    }
}
