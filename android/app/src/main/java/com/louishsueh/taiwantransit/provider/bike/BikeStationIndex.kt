package com.louishsueh.taiwantransit.provider.bike

import com.louishsueh.taiwantransit.model.GeoPoint
import com.louishsueh.taiwantransit.net.TransitError
import com.louishsueh.taiwantransit.persistence.AppGroup
import com.louishsueh.taiwantransit.util.DataScope
import com.louishsueh.taiwantransit.util.InstantSerializer
import com.louishsueh.taiwantransit.util.TransitJson
import com.louishsueh.taiwantransit.util.attempt
import com.louishsueh.taiwantransit.util.timeIntervalSince
import com.louishsueh.taiwantransit.util.writeAtomically
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.Deferred
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import kotlinx.serialization.Serializable
import kotlinx.serialization.json.decodeFromStream
import java.io.File
import java.time.Instant
import kotlin.math.PI
import kotlin.math.abs
import kotlin.math.cos
import kotlin.math.max

/**
 * 公共自行車站點位置的本機索引：全部站點只下載一次、存在手機（7 天更新一次）。
 * 地圖移動、縮放時直接在本機找畫面上的站點，不必呼叫 TDX；只有可借／可還數量需要上網查。
 *
 * - 站點分成幾份（TDX：每個縣市一份；臺北開放資料：一份），缺哪份才下載哪份
 * - 超過 7 天：先用舊資料，背景再更新；更新失敗也繼續用舊資料
 * - 下載失敗（網路、請求太頻繁）的那份不會存，下次再試；該縣市沒有資料（404 等）記成空的，7 天內不再查
 */
class BikeStationIndex(
    private val directory: File = File(AppGroup.cacheDirectory, "BikeStationIndex"),
    private val now: () -> Instant = Instant::now,
) {
    @Serializable
    class Snapshot(
        @Serializable(with = InstantSerializer::class) val fetchedAt: Instant,
        val stations: List<BikeStation>,
    )

    class Result(
        val stations: List<BikeStation>,
        /** 還沒有資料（這次下載失敗）的份數 */
        val missingParts: Int,
        val error: Exception?,
    )

    private val lock = Any()
    private val memory = HashMap<String, Snapshot>()
    private val loading = HashMap<String, Deferred<Snapshot>>()

    /** 這個資料來源的全部站點：本機有的直接用（舊了背景更新），缺的才下載。 */
    suspend fun stations(provider: BikeProvider): Result {
        val all = ArrayList<BikeStation>()
        val toDownload = ArrayList<String>()
        for (part in provider.stationParts) {
            val snapshot = cachedSnapshot(part)
            if (snapshot == null) {
                toDownload += part
                continue
            }
            all += snapshot.stations
            if (now().timeIntervalSince(snapshot.fetchedAt) > maxAge && synchronized(lock) { loading[part] == null }) {
                DataScope.launch { attempt { refresh(part, provider) } }
            }
        }

        // 缺的幾份同時下載（TDXClient 會排隊控管流量）
        val results = coroutineScope {
            toDownload.map { part ->
                async {
                    try {
                        refresh(part, provider) to null
                    } catch (e: CancellationException) {
                        throw e
                    } catch (e: Exception) {
                        null to e
                    }
                }
            }.awaitAll()
        }
        for ((snapshot, _) in results) if (snapshot != null) all += snapshot.stations
        return Result(
            stations = all.distinctBy { it.id },
            missingParts = results.count { it.first == null },
            error = results.firstNotNullOfOrNull { it.second },
        )
    }

    /** 本機有沒有這份資料（測試、除錯用） */
    suspend fun hasSnapshot(part: String): Boolean = cachedSnapshot(part) != null

    /** 這份資料在某點附近有沒有站點；手機裡還沒有這份清單時是 null（不會下載） */
    suspend fun hasStations(part: String, point: GeoPoint, radius: Double): Boolean? =
        cachedSnapshot(part)?.let { stations(it.stations, point, radius, 1).isNotEmpty() }

    private suspend fun refresh(part: String, provider: BikeProvider): Snapshot {
        val task = synchronized(lock) {
            loading[part]?.takeIf { !it.isCompleted } ?: DataScope.async(start = CoroutineStart.LAZY) {
                val stations = try {
                    provider.stations(part)
                } catch (e: TransitError) {
                    // 這個縣市沒有公共自行車資料：記成空的，7 天內不再查
                    if (!isNoData(e)) throw e
                    emptyList()
                }
                val snapshot = Snapshot(now(), stations)
                synchronized(lock) { memory[part] = snapshot }
                save(snapshot, part)
                snapshot
            }.also { loading[part] = it }
        }
        try {
            return task.await()
        } finally {
            synchronized(lock) { if (task.isCompleted && loading[part] === task) loading.remove(part) }
        }
    }

    // MARK: - 存到手機

    private fun file(part: String) = File(directory, "$part.json")

    private suspend fun cachedSnapshot(part: String): Snapshot? {
        synchronized(lock) { memory[part] }?.let { return it }
        val snapshot = withContext(Dispatchers.IO) {
            val file = file(part)
            if (!file.exists()) null
            else attempt { file.inputStream().buffered().use { TransitJson.decodeFromStream<Snapshot>(it) } }
        } ?: return null
        return synchronized(lock) { memory.getOrPut(part) { snapshot } }
    }

    private suspend fun save(snapshot: Snapshot, part: String) = withContext(Dispatchers.IO) {
        attempt { file(part).writeAtomically(TransitJson.encodeToString(Snapshot.serializer(), snapshot).toByteArray()) }
        Unit
    }

    companion object {
        val shared: BikeStationIndex by lazy { BikeStationIndex() }

        /** 站點位置多久重新下載一次 */
        const val maxAge = 7.0 * 24 * 3600

        /** 這份資料不存在（不是暫時失敗） */
        fun isNoData(error: Throwable): Boolean = when (error) {
            is TransitError.NotFound -> true
            is TransitError.Http -> error.code == 400 || error.code == 404
            else -> false
        }

        // MARK: - 本機查詢

        /** 某點附近的站點（依距離排序，最多 `limit` 站；距離填進 `distance`）。 */
        fun stations(all: List<BikeStation>, point: GeoPoint, radius: Double, limit: Int): List<BikeStation> {
            // 先用經緯度範圍快速排除，再算實際距離
            val dLat = radius / 110_540
            val dLon = radius / (111_320 * max(cos(point.lat * PI / 180), 0.01))
            val found = ArrayList<Pair<BikeStation, Double>>()
            for (s in all) {
                if (abs(s.location.lat - point.lat) > dLat || abs(s.location.lon - point.lon) > dLon) continue
                val d = s.location.distance(point)
                if (d <= radius) found += s to d
            }
            found.sortBy { it.second }
            return found.take(limit).map { (s, d) -> s.copy(distance = d) }
        }
    }
}
