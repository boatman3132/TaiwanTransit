package com.louishsueh.taiwantransit.feature.nearby

import com.louishsueh.taiwantransit.model.BusRoute
import com.louishsueh.taiwantransit.model.NearbyStation
import com.louishsueh.taiwantransit.model.StationRouteStop
import com.louishsueh.taiwantransit.model.StopSequence
import com.louishsueh.taiwantransit.provider.BusProvider
import com.louishsueh.taiwantransit.provider.BusProviders
import com.louishsueh.taiwantransit.util.attempt
import kotlinx.coroutines.async
import kotlinx.coroutines.coroutineScope

/**
 * 不必轉乘、從起點站直接開到終點站的一條路線（同一個方向上，先停起點、後停終點）。
 *
 * @param origin 上車的站牌（到站時間看這一個）
 * @param destination 下車的站牌
 */
data class DirectBusRoute(val origin: StationRouteStop, val destination: StationRouteStop) {
    val id: String get() = origin.id
}

/** 起訖站查詢：找出同時經過兩站、而且行駛方向是從起點到終點的公車路線。 */
object DirectBusRoutes {
    /** @param unresolved 兩站都有停、但查不到站序而無法判斷方向的路線 */
    data class Result(val routes: List<DirectBusRoute> = emptyList(), val unresolved: List<String> = emptyList())

    /** 附近站牌只抓地圖中心這個範圍（公尺）內的站牌 */
    const val loadRadius = 500.0

    /** 同名的站牌（馬路兩側、路口四邊）在這個範圍（公尺）內都算同一站 */
    const val signRadius = 300.0

    suspend fun search(from: NearbyStation, to: NearbyStation): Result = coroutineScope {
        val provider = BusProviders.provider(from.stops.firstOrNull()?.route?.source ?: BusProviders.default.source)
        val originTask = async { complete(from, provider) }
        val destination = complete(to, provider)
        val origin = originTask.await()
        val shared = sharedRoutes(origin, destination)
        if (shared.isEmpty()) return@coroutineScope Result()
        val sequences = provider.stopSequences(shared)
        Result(find(origin, destination, sequences), shared.filter { it.id !in sequences }.map { it.name })
    }

    /** 站位靠近載入範圍的邊緣時，同名的另一側站牌可能沒抓到：以這一站為中心再查一次，補齊所有站牌 */
    private suspend fun complete(station: NearbyStation, provider: BusProvider): List<StationRouteStop> {
        if (station.distance + signRadius <= loadRadius) return station.stops
        val full = attempt { provider.nearbyStations(station.location, signRadius) }?.firstOrNull { it.name == station.name } ?: return station.stops
        val known = station.stops.mapTo(HashSet()) { it.id }
        return station.stops + full.stops.filter { it.id !in known }
    }

    /** 兩站都有停的路線（還沒看方向） */
    fun sharedRoutes(from: List<StationRouteStop>, to: List<StationRouteStop>): List<BusRoute> {
        val destinations = to.mapTo(HashSet()) { it.route.id }
        return from.map { it.route }.filter { it.id in destinations }.distinctBy { it.id }
    }

    /** 站序裡起點在前、終點在後的路線。同一站有好幾個站牌都停時，取搭乘站數最少的一組（離終點最近的上車處）。 */
    fun find(from: List<StationRouteStop>, to: List<StationRouteStop>, sequences: Map<String, List<StopSequence>>): List<DirectBusRoute> {
        val origins = from.groupBy { it.route.id }
        val destinations = to.groupBy { it.route.id }
        return sharedRoutes(from, to).flatMap { route ->
            val originStops = lookup(origins[route.id].orEmpty())
            val destinationStops = lookup(destinations[route.id].orEmpty())
            val best = sortedMapOf<Int, Pair<Int, DirectBusRoute>>()
            for (sequence in sequences[route.id].orEmpty()) {
                var boarding: Pair<Int, StationRouteStop>? = null
                sequence.stopIDs.forEachIndexed { index, id ->
                    val start = boarding
                    val stop = destinationStops[id]
                    if (start != null && stop != null) {
                        val hops = index - start.first
                        if (hops < (best[sequence.direction]?.first ?: Int.MAX_VALUE)) {
                            best[sequence.direction] = hops to DirectBusRoute(
                                start.second.copy(direction = sequence.direction), stop.copy(direction = sequence.direction),
                            )
                        }
                    }
                    originStops[id]?.let { boarding = index to it }
                }
            }
            // 同一個上車站牌只列一次
            best.values.map { it.second }.distinctBy { it.id }
        }
    }

    private fun lookup(stops: List<StationRouteStop>): Map<String, StationRouteStop> {
        val map = HashMap<String, StationRouteStop>()
        for (s in stops) map.putIfAbsent(s.stopID, s)
        return map
    }
}

/** 是不是同一站：地圖移動後重新載入時，同名站位的代表站牌（id、位置）會換，所以看站名與距離 */
fun NearbyStation.isSameStation(other: NearbyStation): Boolean =
    name == other.name && location.distance(other.location) <= DirectBusRoutes.loadRadius

/**
 * 附近站牌地圖的「起訖站」選站狀態。
 *
 * @param active 下一個點到的站要放在哪一邊
 * @param note 點了不能選的站時的說明
 */
data class StopPairSelection(
    val from: NearbyStation? = null, val to: NearbyStation? = null, val active: Role = Role.from, val note: String? = null,
) {
    enum class Role { from, to }

    val pair: Pair<NearbyStation, NearbyStation>?
        get() = if (from != null && to != null) from to to else null

    fun role(station: NearbyStation): Role? = when {
        from?.isSameStation(station) == true -> Role.from
        to?.isSameStation(station) == true -> Role.to
        else -> null
    }

    /** 選這一站 */
    fun pick(station: NearbyStation): StopPairSelection {
        val other = if (active == Role.from) to else from
        if (other?.isSameStation(station) == true) return copy(note = "起點和終點不能是同一站")
        return if (active == Role.from) next(station, to) else next(from, station)
    }

    fun clear(role: Role): StopPairSelection =
        if (role == Role.from) copy(from = null, active = role, note = null) else copy(to = null, active = role, note = null)

    fun swapped(): StopPairSelection = next(to, from)

    /** 要畫的站位：附近站牌，加上已選好、但地圖移走後不在附近清單裡的起訖站 */
    fun shown(stations: List<NearbyStation>): List<NearbyStation> =
        stations + listOfNotNull(from, to).filter { chosen -> stations.none { it.isSameStation(chosen) } }

    private fun next(from: NearbyStation?, to: NearbyStation?) = StopPairSelection(from, to, if (from == null) Role.from else Role.to)
}
