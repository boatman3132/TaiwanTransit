package com.louishsueh.taiwantransit.provider.taipei

import com.louishsueh.taiwantransit.model.ArrivalState
import com.louishsueh.taiwantransit.model.BusDataTime
import com.louishsueh.taiwantransit.model.BusRoute
import com.louishsueh.taiwantransit.model.BusSource
import com.louishsueh.taiwantransit.model.BusVehicle
import com.louishsueh.taiwantransit.model.GeoPoint
import com.louishsueh.taiwantransit.model.NearbyStation
import com.louishsueh.taiwantransit.model.RouteDetail
import com.louishsueh.taiwantransit.model.RouteDirection
import com.louishsueh.taiwantransit.model.ShortTurnRoutes
import com.louishsueh.taiwantransit.model.StationDirectionGrouping
import com.louishsueh.taiwantransit.model.StationRouteStop
import com.louishsueh.taiwantransit.model.StopArrival
import com.louishsueh.taiwantransit.model.StopRef
import com.louishsueh.taiwantransit.model.StopSequence
import com.louishsueh.taiwantransit.net.HTTPClient
import com.louishsueh.taiwantransit.net.TransitError
import com.louishsueh.taiwantransit.persistence.AppGroup
import com.louishsueh.taiwantransit.provider.BusProvider
import com.louishsueh.taiwantransit.provider.RouteSearchRanking
import com.louishsueh.taiwantransit.provider.timetable.BusTimetableStore
import com.louishsueh.taiwantransit.util.FlexString
import com.louishsueh.taiwantransit.util.SingleFlight
import com.louishsueh.taiwantransit.util.StandardCompare
import com.louishsueh.taiwantransit.util.age
import com.louishsueh.taiwantransit.util.attempt
import com.louishsueh.taiwantransit.util.modifiedAt
import com.louishsueh.taiwantransit.util.writeAtomically
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.async
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.withContext
import java.io.File
import java.time.Instant

/**
 * 下載與快取雙北公車動態開放資料（臺北市資料大平台 Data.Taipei 提供，免金鑰）。
 * 臺北市（`blobbus/`）與新北市（`ntpcbus/`）兩份檔案格式完全相同，各用一個 store。
 */
class TaipeiOpenDataStore(val baseURL: String, val cacheName: String) {
    private class Timed<T>(val value: T) {
        val date: Instant = Instant.now()
        fun isFresh(ttl: Double) = date.age() < ttl
    }

    @Volatile private var staticData: TPStaticData? = null
    @Volatile private var estimates: Timed<Map<Int, Map<Int, ArrivalState>>>? = null

    /** 路線軌跡（約 3 MB 壓縮檔，存磁碟一天；只有開路線頁才讀，小工具不會載入） */
    @Volatile private var shapes: Timed<Map<Int, Map<Int, List<GeoPoint>>>>? = null
    @Volatile private var buses: Timed<List<TPRaw.Bus>>? = null
    @Volatile private var events: Timed<List<TPRaw.BusEvent>>? = null

    private val staticFlight = SingleFlight<TPStaticData>()
    private val estimatesFlight = SingleFlight<Map<Int, Map<Int, ArrivalState>>>()
    private val shapesFlight = SingleFlight<Map<Int, Map<Int, List<GeoPoint>>>>()
    private val busesFlight = SingleFlight<List<TPRaw.Bus>>()
    private val eventsFlight = SingleFlight<List<TPRaw.BusEvent>>()

    private val cacheDir: File get() = File(AppGroup.cacheDirectory, cacheName)

    /** 下載 .gz 檔（不解壓，解析時才邊解壓邊讀）；靜態檔案會存到磁碟，下載失敗時退回舊快取。 */
    suspend fun fetch(name: String, diskTTL: Double?): ByteArray = withContext(Dispatchers.IO) {
        val cacheFile = File(cacheDir, name)
        if (diskTTL != null && (cacheFile.modifiedAt?.age() ?: Double.MAX_VALUE) < diskTTL) {
            attempt { cacheFile.readBytes() }?.let { return@withContext it }
        }
        try {
            val raw = HTTPClient.get(baseURL + name)
            if (diskTTL != null) attempt { cacheFile.writeAtomically(raw) }
            raw
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            if (diskTTL != null && cacheFile.exists()) attempt { cacheFile.readBytes() }?.let { return@withContext it }
            throw e
        }
    }

    suspend fun loadStatic(): TPStaticData {
        staticData?.let { if (it.loadedAt.age() < staticTTL) return it }
        return staticFlight.run {
            coroutineScope {
                val r = async { fetch("GetRoute.gz", staticTTL) }
                val s = async { fetch("GetStop.gz", staticTTL) }
                val l = async { fetch("GetStopLocation.gz", staticTTL) }
                TPParser.buildStatic(r.await(), s.await(), l.await())
            }.also { staticData = it }
        }
    }

    suspend fun loadEstimates(): Map<Int, Map<Int, ArrivalState>> {
        estimates?.let { if (it.isFresh(dynamicTTL)) return it.value }
        return estimatesFlight.run {
            TPParser.parseEstimates(fetch("GetEstimateTime.gz", null)).also { estimates = Timed(it) }
        }
    }

    /** route Id → 方向 → 線型座標 */
    suspend fun loadShapes(): Map<Int, Map<Int, List<GeoPoint>>> {
        shapes?.let { if (it.isFresh(staticTTL)) return it.value }
        return shapesFlight.run { TPParser.parseShapes(fetch("GetBusShape.gz", staticTTL)).also { shapes = Timed(it) } }
    }

    suspend fun loadBuses(): List<TPRaw.Bus> {
        buses?.let { if (it.isFresh(dynamicTTL)) return it.value }
        return busesFlight.run {
            HTTPClient.decode<TPRaw.Envelope<TPRaw.Bus>>(fetch("GetBusData.gz", null)).BusInfo.also { buses = Timed(it) }
        }
    }

    suspend fun loadEvents(): List<TPRaw.BusEvent> {
        events?.let { if (it.isFresh(dynamicTTL)) return it.value }
        return eventsFlight.run {
            HTTPClient.decode<TPRaw.Envelope<TPRaw.BusEvent>>(fetch("GetBusEvent.gz", null)).BusInfo.also { events = Timed(it) }
        }
    }

    companion object {
        /** 動態資料的最短更新間隔（秒） */
        const val dynamicTTL = 15.0

        /** 靜態資料（路線、站牌）快取時間 */
        const val staticTTL = 24.0 * 3600

        /** 臺北市公車動態資訊（臺北市聯營公車） */
        val shared = TaipeiOpenDataStore("https://tcgbusfs.blob.core.windows.net/blobbus/", "TaipeiOpenData")

        /** 新北市公車動態資訊（同一個平台、同樣格式） */
        val newTaipei = TaipeiOpenDataStore("https://tcgbusfs.blob.core.windows.net/ntpcbus/", "NewTaipeiOpenData")
    }
}

/** 臺北市公車開放資料（免金鑰，涵蓋臺北市聯營公車，含大部分雙北共營路線）。 */
class TaipeiOpenDataProvider(private val store: TaipeiOpenDataStore = TaipeiOpenDataStore.shared) : BusProvider {
    override val source = BusSource.taipeiOpenData

    override suspend fun searchRoutes(keyword: String): List<BusRoute> =
        RouteSearchRanking.rank(store.loadStatic().routes.values, keyword).take(120)

    override suspend fun shortTurnRoute(route: BusRoute): BusRoute? {
        val data = attempt { store.loadStatic() } ?: return null
        return ShortTurnRoutes.shortTurn(route, data.routes.values)
    }

    override suspend fun routeDetail(route: BusRoute): RouteDetail = coroutineScope {
        val shapesTask = async { attempt { store.loadShapes() } }
        val data = store.loadStatic()
        val rid = route.providerID.toIntOrNull()
        val dirs = rid?.let { data.stopsByRoute[it] } ?: throw TransitError.NotFound
        val fresh = data.routes[rid] ?: route
        val directions = dirs.keys.sorted().mapNotNull { dir ->
            val stops = dirs[dir].orEmpty()
            if (stops.isEmpty()) null
            else RouteDirection(dir, fresh.headsign(dir), stops, stops.map { it.location }.filter { it.isValid })
        }
        // 有路線軌跡就用軌跡，沒有就維持站牌連線
        RouteDetail(fresh, TwinCityBus.applyShapes(shapesTask.await()?.get(rid), directions).first)
    }

    override suspend fun stopSequences(routes: List<BusRoute>): Map<String, List<StopSequence>> {
        val data = store.loadStatic()
        val result = HashMap<String, List<StopSequence>>()
        for (route in routes) {
            val dirs = route.providerID.toIntOrNull()?.let { data.stopsByRoute[it] } ?: continue
            result[route.id] = dirs.map { (direction, stops) -> StopSequence(direction, stops.map { it.id }) }
        }
        return result
    }

    override suspend fun arrivals(route: BusRoute): List<StopArrival> {
        val rid = route.providerID.toIntOrNull() ?: return emptyList()
        val states = BusTimetableStore.shared.fillIn(store.loadEstimates()[rid] ?: emptyMap(), "TPE$rid")
        return states.map { (stopID, state) -> StopArrival(route.providerID, stopID.toString(), null, state) }
    }

    override suspend fun vehicles(route: BusRoute): List<BusVehicle> {
        val rid = route.providerID.toIntOrNull() ?: return emptyList()
        return liveVehicles(store, rid, store.loadStatic())
    }

    override suspend fun nearbyStations(point: GeoPoint, radius: Double): List<NearbyStation> =
        nearby(point, radius, store.loadStatic())

    override suspend fun arrivals(refs: List<StopRef>): List<StopArrival> {
        val estimates = store.loadEstimates()
        val states = refs.mapNotNull { it.route.providerID.toIntOrNull() }.toSet()
            .associateWith { rid -> BusTimetableStore.shared.fillIn(estimates[rid] ?: emptyMap(), "TPE$rid") }
        return refs.mapNotNull { ref ->
            val rid = ref.route.providerID.toIntOrNull() ?: return@mapNotNull null
            val sid = ref.stopID.toIntOrNull() ?: return@mapNotNull null
            StopArrival(ref.route.providerID, ref.stopID, ref.direction, states[rid]?.get(sid) ?: ArrivalState.Unknown)
        }
    }

    companion object {
        val shared = TaipeiOpenDataProvider()

        /** 車輛位置與進出站事件同時下載；一邊失敗就只用另一邊 */
        suspend fun liveVehicles(store: TaipeiOpenDataStore, rid: Int, data: TPStaticData): List<BusVehicle> = coroutineScope {
            val buses = async { attempt { store.loadBuses() } ?: emptyList() }
            val events = async { attempt { store.loadEvents() } ?: emptyList() }
            vehicles(rid, data, buses.await(), events.await())
        }

        fun vehicles(rid: Int, data: TPStaticData, buses: List<TPRaw.Bus>, events: List<TPRaw.BusEvent>): List<BusVehicle> {
            fun matches(raw: FlexString?): Boolean = raw?.int?.let { data.routeIDForVehicle(it) == rid } ?: false
            fun accessible(raw: FlexString?): Boolean = raw?.value == "1" || raw?.value == "2"

            val result = HashMap<String, BusVehicle>()
            for (e in events) {
                if (!matches(e.RouteID)) continue
                val plate = e.BusID?.value?.trim()
                if (plate.isNullOrEmpty()) continue
                result[plate] = BusVehicle(
                    plate = plate, direction = e.GoBack?.int, location = null, stopID = e.StopID?.value,
                    isAtStop = e.CarOnStop?.value == "1", isAccessible = accessible(e.CarType), heading = null,
                    stopTime = BusDataTime.parse(e.DataTime?.value),
                )
            }
            for (b in buses) {
                if (!matches(b.RouteID)) continue
                val plate = b.BusID?.value?.trim()
                if (plate.isNullOrEmpty()) continue
                val point = GeoPoint(lat = b.Latitude?.double ?: 0.0, lon = b.Longitude?.double ?: 0.0)
                var v = result[plate] ?: BusVehicle(
                    plate = plate, direction = b.GoBack?.int, location = null, stopID = null,
                    isAtStop = false, isAccessible = accessible(b.CarType), heading = null,
                )
                if (v.direction !in 0..1) v = v.copy(direction = b.GoBack?.int)
                v = v.copy(
                    location = if (point.isValid) point else v.location,
                    heading = b.Azimuth?.double?.takeIf { it in 0.0..360.0 } ?: v.heading,
                    speed = b.Speed?.double?.takeIf { it >= 0 && it < 150 } ?: v.speed,
                    updatedAt = BusDataTime.parse(b.DataTime?.value),
                )
                if (v.stopID == null && point.isValid) {
                    val stops = v.direction?.let { data.stopsByRoute[rid]?.get(it) }
                    v = v.copy(stopID = stops?.minByOrNull { it.location.distance(point) }?.id)
                }
                result[plate] = v
            }
            return result.values.sortedBy { it.plate }
        }

        fun nearby(point: GeoPoint, radius: Double, data: TPStaticData, limit: Int = 30): List<NearbyStation> {
            val candidates = data.locations.map { it to it.point.distance(point) }
                .filter { it.second <= radius }
                .sortedBy { it.second }

            // 同名站牌合併（依距離由近到遠）
            val grouped = LinkedHashMap<String, NearbyStation>()
            for ((loc, distance) in candidates) {
                val stops = (data.stopsByLocation[loc.id] ?: emptyList()).mapNotNull { sid ->
                    val meta = data.stopMeta[sid] ?: return@mapNotNull null
                    val route = data.routes[meta.routeID] ?: return@mapNotNull null
                    val stopID = sid.toString()
                    val seq = data.stopsByRoute[meta.routeID]?.get(meta.direction)
                    val i = seq?.indexOfFirst { it.id == stopID } ?: -1
                    val info = if (seq != null && i >= 0) StationDirectionGrouping.travelInfo(seq, i) else null
                    StationRouteStop(
                        route = route, stopID = stopID, stopName = meta.name, direction = meta.direction,
                        heading = info?.heading, nextStopName = info?.next, signLocation = loc.point,
                    )
                }
                if (stops.isEmpty()) continue
                val name = loc.name.ifEmpty { stops.first().stopName }
                val existing = grouped[name]
                if (existing != null) {
                    val known = existing.stops.mapTo(HashSet()) { it.id }
                    grouped[name] = existing.copy(
                        signCount = existing.signCount + 1,
                        stops = existing.stops + stops.filter { it.id !in known },
                    )
                } else {
                    grouped[name] = NearbyStation("tpe-${loc.id}", name, loc.point, distance, 1, stops)
                }
                if (grouped.size >= limit) break
            }
            return grouped.values.map { it.sortedByRouteName() }
        }
    }
}

/** 站位上的路線依名稱排序（307、藍1、藍10…） */
fun NearbyStation.sortedByRouteName(): NearbyStation = copy(stops = stops.sortedWith(compareBy(StandardCompare) { it.route.name }))
