package com.louishsueh.taiwantransit.provider.tdx

import com.louishsueh.taiwantransit.model.ArrivalKey
import com.louishsueh.taiwantransit.model.BusStop
import com.louishsueh.taiwantransit.model.GeoPoint
import com.louishsueh.taiwantransit.model.StationDirectionGrouping
import com.louishsueh.taiwantransit.persistence.AppGroup
import com.louishsueh.taiwantransit.util.InstantSerializer
import com.louishsueh.taiwantransit.util.TransitJson
import com.louishsueh.taiwantransit.util.attempt
import com.louishsueh.taiwantransit.util.directoryBytes
import com.louishsueh.taiwantransit.util.timeIntervalSince
import com.louishsueh.taiwantransit.util.writeAtomically
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import kotlinx.serialization.Serializable
import kotlinx.serialization.builtins.MapSerializer
import kotlinx.serialization.builtins.serializer
import kotlinx.serialization.json.decodeFromStream
import java.io.File
import java.time.Instant

/** 公車在某站的行進資訊（方向、方位角、下一站），附近站牌依行進方向分組用。 */
data class StopTravel(val direction: Int, val heading: Double?, val nextStopName: String?)

/**
 * 雙北以外路線的站序本機存放：附近站牌頁需要知道每條路線在這一站往哪個方向開。
 *
 * 各縣市政府沒有提供免金鑰、持續更新的站序開放資料（臺中需申請、高雄已下架、其他縣市的開放資料其實是轉載 TDX），
 * 所以這裡向 TDX 查，但盡量少查：
 * - 只查這個站位用得到的路線，一次請求最多 25 條（`RouteUID eq … or …`），只取需要的欄位
 * - 查過的路線存在手機 7 天，附近其他站牌有同一條路線就不再查
 * - 有了站序就知道每條路線在這站的去返程，原本為了補方向而查的即時到站請求可以省掉
 */
class TDXStopSequenceStore(
    private val directory: File = File(AppGroup.cacheDirectory, "BusStopSequences"),
    private val fetch: suspend (TDXCity, List<String>) -> List<TDXRaw.StopOfRoute> = ::fetchFromTDX,
    private val now: () -> Instant = Instant::now,
) {
    @Serializable
    data class RouteSequence(val direction: Int, val stops: List<BusStop>)

    @Serializable
    data class Entry(
        @Serializable(with = InstantSerializer::class) val fetchedAt: Instant,
        /** 同一方向可能有多條子路線，各自一組站序；查無資料的路線存空清單，避免一直重查 */
        val sequences: List<RouteSequence>,
    )

    private val mutex = Mutex()
    private val memory = HashMap<TDXCity, Map<String, Entry>>()

    // MARK: - 查詢

    /** 這些路線的站序（本機有且未過期就不呼叫 API；查詢失敗時用舊資料，沒有就略過）。 */
    suspend fun entries(routeUIDs: Set<String>, city: TDXCity): Map<String, Entry> {
        val stored = mutex.withLock { load(city) }
        val missing = routeUIDs.filter { uid ->
            val e = stored[uid]
            e == null || now().timeIntervalSince(e.fetchedAt) > maxAge
        }.sorted()
        val fetched = HashMap<String, Entry>()
        for (chunk in missing.chunked(chunkSize)) {
            val raw = attempt { fetch(city, chunk) } ?: continue
            fetched += entries(raw, chunk, now())
        }
        val all = if (fetched.isEmpty()) stored else mutex.withLock {
            (load(city) + fetched).also {
                memory[city] = it
                write(it, city)
            }
        }
        return all.filterKeys { it in routeUIDs }
    }

    /** 每個 (路線, 站牌) 的行進資訊。 */
    suspend fun travel(stops: List<TDXRaw.StationStop>, city: TDXCity): Map<ArrivalKey, StopTravel> {
        val entries = entries(stops.mapTo(HashSet()) { it.RouteUID }, city)
        val result = HashMap<ArrivalKey, StopTravel>()
        for (s in stops) {
            val travel = entries[s.RouteUID]?.let { travel(s.StopUID, it) } ?: continue
            result[ArrivalKey(s.RouteUID, s.StopUID)] = travel
        }
        return result
    }

    // MARK: - 儲存

    /** 本機站序資料大小（bytes）。 */
    suspend fun diskBytes(): Long = withContext(Dispatchers.IO) { directory.directoryBytes() }

    suspend fun removeAll() = mutex.withLock {
        memory.clear()
        withContext(Dispatchers.IO) { directory.deleteRecursively() }
        Unit
    }

    private suspend fun load(city: TDXCity): Map<String, Entry> = memory.getOrPut(city) {
        withContext(Dispatchers.IO) {
            val file = file(city)
            if (!file.exists()) null
            else attempt { file.inputStream().buffered().use { TransitJson.decodeFromStream(serializer, it) } }
        } ?: emptyMap()
    }

    private suspend fun write(entries: Map<String, Entry>, city: TDXCity) = withContext(Dispatchers.IO) {
        attempt { file(city).writeAtomically(TransitJson.encodeToString(serializer, entries).toByteArray()) }
        Unit
    }

    private fun file(city: TDXCity) = File(directory, "${city.name}.json")

    companion object {
        val shared: TDXStopSequenceStore by lazy { TDXStopSequenceStore() }
        const val maxAge = 7.0 * 24 * 3600
        const val chunkSize = 25
        const val selectFields = "RouteUID,SubRouteUID,Direction,Stops"
        private val serializer = MapSerializer(String.serializer(), Entry.serializer())

        suspend fun fetchFromTDX(city: TDXCity, routeUIDs: List<String>): List<TDXRaw.StopOfRoute> {
            val filter = TDXMapper.orFilter(routeUIDs.map { "RouteUID eq ${TDXClient.literal(it)}" })
            return TDXClient.shared.get(
                "basic/v2/Bus/StopOfRoute/${city.busPathComponent}",
                mapOf("\$filter" to filter, "\$select" to selectFields),
            )
        }

        // MARK: - 純函式

        /** TDX 回應 → 每條路線的站序；有要求但沒回來的路線記成空的。 */
        fun entries(raw: List<TDXRaw.StopOfRoute>, requested: List<String>, at: Instant): Map<String, Entry> {
            val sequences = LinkedHashMap<String, MutableList<RouteSequence>>()
            for (uid in requested) sequences[uid] = ArrayList()
            for (sor in raw) {
                if (sor.Stops.isEmpty()) continue
                sequences.getOrPut(sor.RouteUID) { ArrayList() }.add(RouteSequence(sor.Direction ?: 0, sor.busStops()))
            }
            return sequences.mapValues { Entry(at, it.value) }
        }

        /** 在路線站序中找這個站牌：取包含它的最長站序（主線優先於區間子路線）。 */
        fun travel(stopUID: String, entry: Entry): StopTravel? {
            val (seq, index) = entry.sequences
                .map { seq -> seq to seq.stops.indexOfFirst { it.id == stopUID } }
                .filter { it.second >= 0 }
                .maxByOrNull { it.first.stops.size } ?: return null
            val info = StationDirectionGrouping.travelInfo(seq.stops, index)
            return StopTravel(seq.direction, info.heading, info.next)
        }
    }
}

/** TDX 站序 → 依序的站牌 */
internal fun TDXRaw.StopOfRoute.busStops(): List<BusStop> = Stops.sortedBy { it.StopSequence ?: 0 }.map { s ->
    BusStop(
        id = s.StopUID, name = s.StopName.zh, location = s.StopPosition?.point ?: GeoPoint(0.0, 0.0),
        sequence = s.StopSequence ?: 0, stationID = s.StationID,
    )
}
