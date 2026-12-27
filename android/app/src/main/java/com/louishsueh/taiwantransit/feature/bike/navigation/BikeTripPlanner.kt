package com.louishsueh.taiwantransit.feature.bike.navigation

import com.louishsueh.taiwantransit.model.GeoPoint
import com.louishsueh.taiwantransit.provider.bike.BikeAvailability
import com.louishsueh.taiwantransit.provider.bike.BikeDataAge
import com.louishsueh.taiwantransit.provider.bike.BikeProviders
import com.louishsueh.taiwantransit.provider.bike.BikeStation
import com.louishsueh.taiwantransit.provider.bike.BikeStationIndex
import com.louishsueh.taiwantransit.ui.components.PlaceResult
import com.louishsueh.taiwantransit.util.attempt
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.coroutineScope
import java.util.UUID

/** 行程中的一段 */
data class BikeTripLeg(
    val kind: Kind,
    val route: NavRoute,
    /** 這段的終點（站點或目的地本身；路線會停在離它最近的路上） */
    val target: GeoPoint,
    val id: UUID = UUID.randomUUID(),
) {
    sealed interface Kind {
        /** 步行到借車站 */
        data class WalkToBike(val station: BikeStation) : Kind

        /** 騎車到還車站 */
        data class Ride(val from: BikeStation, val to: BikeStation) : Kind

        /** 步行到目的地 */
        data object WalkToDestination : Kind
    }

    /** 這段要去的站點 */
    val station: BikeStation?
        get() = when (kind) {
            is Kind.WalkToBike -> kind.station
            is Kind.Ride -> kind.to
            Kind.WalkToDestination -> null
        }

    /** 這站還能不能用（借車站要有車，還車站要有空位） */
    fun isUsable(s: BikeStation): Boolean = when (kind) {
        is Kind.WalkToBike -> BikeTripPlanner.Need.bike.isMet(s)
        is Kind.Ride -> BikeTripPlanner.Need.dock.isMet(s)
        Kind.WalkToDestination -> true
    }

    /** 換上最新的站點數量 */
    fun updating(station: BikeStation): BikeTripLeg = when (kind) {
        is Kind.WalkToBike -> copy(kind = Kind.WalkToBike(station))
        is Kind.Ride -> copy(kind = Kind.Ride(kind.from, station))
        Kind.WalkToDestination -> this
    }

    companion object {
        fun walk(to: BikeStation, route: NavRoute) =
            BikeTripLeg(Kind.WalkToBike(to), route.arriving("抵達借車站「${to.name}」"), to.location)

        fun ride(from: BikeStation, to: BikeStation, route: NavRoute) =
            BikeTripLeg(Kind.Ride(from, to), route.arriving("抵達還車站「${to.name}」"), to.location)

        fun walk(to: PlaceResult, route: NavRoute) =
            BikeTripLeg(Kind.WalkToDestination, route.arriving("抵達「${to.name}」"), to.location)
    }
}

/** 步行 → 騎車 → 步行的整趟行程 */
data class BikeTripPlan(
    val destination: PlaceResult,
    val legs: List<BikeTripLeg>,
    /** 全程走路反而比較快時的路線 */
    val walkInstead: NavRoute? = null,
    val id: UUID = UUID.randomUUID(),
) {
    val duration: Double get() = legs.sumOf { it.route.duration }
    val distance: Double get() = legs.sumOf { it.route.length }
    val usesBike: Boolean get() = legs.any { it.route.mode == TravelMode.ride }

    companion object {
        /** 全程走路的行程 */
        fun walking(to: PlaceResult, route: NavRoute) = BikeTripPlan(to, listOf(BikeTripLeg.walk(to, route)))
    }
}

enum class BikeTripProblem(val text: String) {
    noLocation("需要目前位置才能導航，請到「設定」允許搭車通使用定位。"),
    tooFar("目的地太遠了（超過 ${(BikeTripPlanner.maxDistance / 1000).toInt()} 公里），沒辦法規劃路線。"),
    noBikes("你附近的站點目前都沒有車可以借。"),
    noDocks("目的地附近的站點目前都沒有空位可以還車。"),
    noAvailability("暫時查不到站點的即時數量，請稍後再試。"),
    noRoute("找不到可以走的路線，請稍後再試。"),
}

class BikeTripError(val problem: BikeTripProblem) : Exception(problem.text)

/** 路線查詢（正式用 OpenStreetMap 的路線服務；測試時換成假的） */
fun interface DirectionsProvider {
    suspend fun route(from: GeoPoint, to: GeoPoint, mode: TravelMode): NavRoute
}

/**
 * 規劃「走到最近有車的站 → 騎到離目的地最近有空位的站 → 走到目的地」。
 * 站點用剛查到的即時數量挑；`maxAge` 放寬時可以先用幾分鐘內的數量挑（不必等下載），再用 `refreshed` 確認。
 */
class BikeTripPlanner(
    private val directions: DirectionsProvider = OSMDirections.shared,
    /** 全部站點的位置 */
    private val stations: suspend () -> List<BikeStation> = { BikeStationIndex.shared.stations(BikeProviders.default).stations },
    /** 某點附近的即時數量（最後一個參數：幾秒內下載過的可以直接用） */
    private val availability: suspend (GeoPoint, Double, Double) -> Map<String, BikeAvailability> = { point, radius, maxAge ->
        BikeProviders.default.availability(point, radius, maxAge)
    },
) {
    enum class Need {
        bike, dock;

        fun isMet(s: BikeStation): Boolean =
            s.isActive && s.isAvailabilityKnown && (if (this == bike) s.availableBikes else s.emptyDocks) > 0
    }

    /** 整趟行程。`noBikes`／`noDocks`：已經知道不能借／不能還的站 */
    suspend fun plan(
        origin: GeoPoint,
        place: PlaceResult,
        noBikes: Set<String> = emptySet(),
        noDocks: Set<String> = emptySet(),
        maxAge: Double = BikeDataAge.live,
    ): BikeTripPlan {
        val direct = origin.distance(place.location)
        if (direct > maxDistance) throw BikeTripError(BikeTripProblem.tooFar)
        val all = stations()
        return coroutineScope {
            val walking = async {
                if (direct <= walkComparison) attempt { directions.route(origin, place.location, TravelMode.walk) } else null
            }
            val borrowing = async { nearest(Need.bike, origin, all, noBikes, maxAge) }
            val returning = async { nearest(Need.dock, place.location, all, noDocks, maxAge) }
            val borrow = borrowing.await()
            val giveBack = returning.await()
            val walk = walking.await()
            // 借、還是同一站：騎車沒有意義，直接走過去
            if (borrow.station.id == giveBack.station.id) {
                return@coroutineScope BikeTripPlan.walking(place, walk ?: route(origin, place.location, TravelMode.walk))
            }
            val ride = route(borrow.station.location, giveBack.station.location, TravelMode.ride)
            val plan = BikeTripPlan(
                place,
                listOf(
                    BikeTripLeg.walk(borrow.station, borrow.route),
                    BikeTripLeg.ride(borrow.station, giveBack.station, ride),
                    BikeTripLeg.walk(place, giveBack.route),
                ),
            )
            if (walk != null && walk.duration <= plan.duration) plan.copy(walkInstead = walk) else plan
        }
    }

    /** 某一站最新的即時數量（查不到是 null） */
    suspend fun latest(station: BikeStation): BikeStation? =
        attempt { availability(station.location, 300.0, BikeDataAge.live)[station.id] }?.let { station.applying(it) }

    /**
     * 用最新的數量確認行程裡的借車站、還車站：都還能用就只更新數量；沒車／沒空位就重新挑站。
     * 查不到最新數量時照原本的。
     */
    suspend fun refreshed(plan: BikeTripPlan, origin: GeoPoint): BikeTripPlan {
        val noBikes = HashSet<String>()
        val noDocks = HashSet<String>()
        val legs = coroutineScope {
            plan.legs.map { leg -> async { leg to leg.station?.let { latest(it) } } }.awaitAll()
        }.map { (leg, station) ->
            if (station == null) return@map leg
            if (!leg.isUsable(station)) (if (leg.kind is BikeTripLeg.Kind.WalkToBike) noBikes else noDocks) += station.id
            leg.updating(station)
        }
        if (noBikes.isEmpty() && noDocks.isEmpty()) return plan.copy(legs = legs)
        return plan(origin, plan.destination, noBikes, noDocks)
    }

    /** 全程步行（站點卡片的「步行前往」） */
    suspend fun planWalk(origin: GeoPoint, place: PlaceResult): BikeTripPlan {
        if (origin.distance(place.location) > maxDistance) throw BikeTripError(BikeTripProblem.tooFar)
        return BikeTripPlan.walking(place, route(origin, place.location, TravelMode.walk))
    }

    /** 已經在騎車：從目前位置改騎到另一個還車站，再走到目的地 */
    suspend fun planReturn(here: GeoPoint, borrowedAt: BikeStation, place: PlaceResult, noDocks: Set<String>): List<BikeTripLeg> {
        val giveBack = nearest(Need.dock, place.location, stations(), noDocks, BikeDataAge.live)
        val ride = route(here, giveBack.station.location, TravelMode.ride)
        return listOf(BikeTripLeg.ride(borrowedAt, giveBack.station, ride), BikeTripLeg.walk(place, giveBack.route))
    }

    suspend fun route(from: GeoPoint, to: GeoPoint, mode: TravelMode): NavRoute =
        attempt { directions.route(from, to, mode) } ?: throw BikeTripError(BikeTripProblem.noRoute)

    private class Option(val station: BikeStation, val route: NavRoute)

    /** 離 `point` 步行最近、借得到車（或還得了車）的站，以及步行路線（借車：走到站；還車：從站走到目的地） */
    private suspend fun nearest(need: Need, point: GeoPoint, all: List<BikeStation>, excluding: Set<String>, maxAge: Double): Option {
        var sawCounts = false
        for (radius in searchRadii) {
            val counts = attempt { availability(point, radius, maxAge) } ?: continue
            val known = BikeStationIndex.stations(all, point, radius, Int.MAX_VALUE).mapNotNull { s -> counts[s.id]?.let { s.applying(it) } }
            if (known.isNotEmpty()) sawCounts = true
            val usable = known.filter { need.isMet(it) && it.id !in excluding }
            if (usable.isEmpty()) continue
            // 幾個候選站同時查步行路線，取最短的
            val options = coroutineScope {
                usable.take(candidates).map { s ->
                    async {
                        val (from, to) = if (need == Need.bike) point to s.location else s.location to point
                        attempt { directions.route(from, to, TravelMode.walk) }?.let { Option(s, it) }
                    }
                }.awaitAll().filterNotNull()
            }
            return options.minByOrNull { it.route.length } ?: throw BikeTripError(BikeTripProblem.noRoute)
        }
        if (!sawCounts) throw BikeTripError(BikeTripProblem.noAvailability)
        throw BikeTripError(if (need == Need.bike) BikeTripProblem.noBikes else BikeTripProblem.noDocks)
    }

    companion object {
        /** 直線距離超過這麼遠就不規劃（公尺） */
        const val maxDistance = 30_000.0

        /** 先找 1 公里內，沒有再找 3 公里內（TDX 的附近查詢上限是 1 公里，更遠只有開放資料的縣市查得到） */
        val searchRadii = listOf(1_000.0, 3_000.0)

        /** 直線距離最近的幾站裡，比較實際步行距離（隔著河、鐵路時，直線最近的不一定最好走） */
        const val candidates = 3

        /** 直線距離在這以內時，順便比較直接走路會不會更快 */
        const val walkComparison = 2_500.0
    }
}
