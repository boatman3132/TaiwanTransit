package com.louishsueh.taiwantransit.provider

import com.louishsueh.taiwantransit.model.ArrivalKey
import com.louishsueh.taiwantransit.model.ArrivalState
import com.louishsueh.taiwantransit.model.BusRoute
import com.louishsueh.taiwantransit.model.BusSource
import com.louishsueh.taiwantransit.model.BusVehicle
import com.louishsueh.taiwantransit.model.GeoPoint
import com.louishsueh.taiwantransit.model.NearbyStation
import com.louishsueh.taiwantransit.model.RouteDetail
import com.louishsueh.taiwantransit.model.StopArrival
import com.louishsueh.taiwantransit.model.StopRef
import com.louishsueh.taiwantransit.model.StopSequence
import com.louishsueh.taiwantransit.model.keyed
import com.louishsueh.taiwantransit.model.sortValue
import com.louishsueh.taiwantransit.persistence.TDXCredentialsStore
import com.louishsueh.taiwantransit.provider.taipei.TaipeiOpenDataProvider
import com.louishsueh.taiwantransit.provider.tdx.TDXBusProvider
import com.louishsueh.taiwantransit.util.StandardCompare
import kotlinx.coroutines.CancellationException

/** 公車資料來源的共同介面。 */
interface BusProvider {
    val source: BusSource
    suspend fun searchRoutes(keyword: String): List<BusRoute>
    suspend fun routeDetail(route: BusRoute): RouteDetail
    suspend fun arrivals(route: BusRoute): List<StopArrival>
    suspend fun vehicles(route: BusRoute): List<BusVehicle>
    suspend fun nearbyStations(point: GeoPoint, radius: Double): List<NearbyStation>
    suspend fun arrivals(refs: List<StopRef>): List<StopArrival>

    /** 主線的區間車（「紅7」→「紅7區」）；沒有回 null */
    suspend fun shortTurnRoute(route: BusRoute): BusRoute?

    /** 這些路線的站序，以 `BusRoute.id` 查表；同一方向可能有好幾組（子路線）。查不到站序的路線不會列在裡面 */
    suspend fun stopSequences(routes: List<BusRoute>): Map<String, List<StopSequence>>
}

object BusProviders {
    /** 依路線的資料來源取得對應 provider（收藏的路線會記住自己的來源）。 */
    fun provider(source: BusSource): BusProvider = when (source) {
        BusSource.taipeiOpenData -> TaipeiOpenDataProvider.shared
        BusSource.tdx -> TDXBusProvider.shared
    }

    /** 搜尋、附近站牌使用的預設來源：有 TDX 金鑰用 TDX（全台），否則用臺北市開放資料（免金鑰）。 */
    val default: BusProvider
        get() = if (TDXCredentialsStore.hasCredentials) TDXBusProvider.shared else TaipeiOpenDataProvider.shared

    /** 依各路線來源分組查詢到站時間。 */
    suspend fun arrivals(refs: List<StopRef>): Map<ArrivalKey, ArrivalState> {
        val result = HashMap<ArrivalKey, ArrivalState>()
        var firstError: Exception? = null
        for ((source, group) in refs.groupBy { it.route.source }) {
            try {
                for ((key, state) in provider(source).arrivals(group).keyed()) {
                    val existing = result[key]
                    if (existing == null || state.sortValue < existing.sortValue) result[key] = state
                }
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                firstError = firstError ?: e
            }
        }
        if (result.isEmpty()) firstError?.let { throw it }
        return result
    }
}

object RouteSearchRanking {
    /** 完全相符 > 開頭相符 > 包含；同級時名稱短的在前。 */
    fun rank(routes: Collection<BusRoute>, keyword: String): List<BusRoute> {
        val k = keyword.trim().lowercase()
        if (k.isEmpty()) return routes.toList()
        fun score(r: BusRoute): Int {
            val n = r.name.lowercase()
            return if (n == k) 0 else if (n.startsWith(k)) 1 else 2
        }
        return routes.filter { k in it.name.lowercase() }.sortedWith(
            compareBy<BusRoute> { score(it) }
                .thenBy { it.name.length }
                .thenBy(StandardCompare) { it.name }
                .thenBy { it.cityName },
        )
    }
}
