package com.louishsueh.taiwantransit.provider.tdx

import com.louishsueh.taiwantransit.model.BusRoute
import com.louishsueh.taiwantransit.persistence.AppGroup
import com.louishsueh.taiwantransit.provider.RouteSearchRanking
import com.louishsueh.taiwantransit.provider.taipei.TwinCityBus
import com.louishsueh.taiwantransit.util.DataScope
import com.louishsueh.taiwantransit.util.InstantSerializer
import com.louishsueh.taiwantransit.util.TransitJson
import com.louishsueh.taiwantransit.util.attempt
import com.louishsueh.taiwantransit.util.directoryBytes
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

/**
 * 公車路線本機索引：每個縣市的完整路線清單只下載一次、存在本機（7 天更新一次），
 * 搜尋路線、附近站牌補路線資料都直接在本機查，不必每打一個字就呼叫 TDX。
 *
 * - 第一次搜尋某縣市時下載（每縣市 1 次 API）；進入搜尋頁時會先在背景預先下載。
 * - 超過 7 天：先用舊清單回應，背景再更新；下載失敗也繼續用舊清單。
 */
class TDXRouteIndex(
    private val directory: File = File(AppGroup.cacheDirectory, "BusRouteIndex"),
    private val download: suspend (TDXCity) -> List<BusRoute> = ::downloadPreferringOpenData,
    private val now: () -> Instant = Instant::now,
) {
    @Serializable
    data class Snapshot(
        @Serializable(with = InstantSerializer::class) val fetchedAt: Instant,
        val routes: List<BusRoute>,
    )

    data class Status(val city: TDXCity, val routeCount: Int, val fetchedAt: Instant)

    private val lock = Any()
    private val memory = HashMap<TDXCity, Snapshot>()
    private val loading = HashMap<TDXCity, Deferred<Snapshot>>()

    // MARK: - 查詢

    /** 某縣市的全部路線（本機有就不呼叫 API）。 */
    suspend fun routes(city: TDXCity): List<BusRoute> {
        val snapshot = cachedSnapshot(city) ?: return refresh(city).routes
        if (now().timeIntervalSince(snapshot.fetchedAt) > maxAge && synchronized(lock) { loading[city] == null }) {
            // 舊了：先回舊資料，背景更新（失敗就繼續用舊的）
            DataScope.launch { attempt { refresh(city) } }
        }
        return snapshot.routes
    }

    /** 在這些縣市的路線中搜尋名稱（完全相符 > 開頭相符 > 包含）。 */
    suspend fun search(keyword: String, cities: List<TDXCity>, limit: Int = 150): List<BusRoute> {
        val k = keyword.trim()
        if (k.isEmpty()) return emptyList()
        val results = coroutineScope {
            cities.map { city ->
                async {
                    try {
                        Result.success(routes(city))
                    } catch (e: CancellationException) {
                        throw e
                    } catch (e: Exception) {
                        Result.failure(e)
                    }
                }
            }.awaitAll()
        }
        val all = results.flatMap { it.getOrNull() ?: emptyList() }
        if (all.isEmpty()) results.firstNotNullOfOrNull { it.exceptionOrNull() }?.let { throw it }
        return RouteSearchRanking.rank(all.distinctBy { it.id }, k).take(limit)
    }

    /** 背景預先下載（例如進入搜尋頁時），之後打字搜尋就不會再等網路。 */
    suspend fun prepare(cities: List<TDXCity>) {
        for (city in cities) attempt { routes(city) }
    }

    // MARK: - 下載與儲存

    /** 強制重新下載某縣市（同時多個呼叫只會下載一次）。 */
    suspend fun refresh(city: TDXCity): Snapshot {
        val task = synchronized(lock) {
            loading[city]?.takeIf { !it.isCompleted } ?: DataScope.async(start = CoroutineStart.LAZY) {
                val snapshot = Snapshot(now(), download(city))
                // 下載到空清單多半是暫時性問題，不覆蓋原本的資料
                val existing = cachedSnapshot(city)
                if (snapshot.routes.isNotEmpty() || existing == null) {
                    synchronized(lock) { memory[city] = snapshot }
                    write(snapshot, city)
                    snapshot
                } else {
                    existing
                }
            }.also { loading[city] = it }
        }
        try {
            return task.await()
        } finally {
            synchronized(lock) { if (task.isCompleted && loading[city] === task) loading.remove(city) }
        }
    }

    /** 已下載的縣市（設定頁顯示用）。 */
    suspend fun statuses(): List<Status> = TDXCity.entries.mapNotNull { city ->
        cachedSnapshot(city)?.let { Status(city, it.routes.size, it.fetchedAt) }
    }

    /** 本機路線資料大小（bytes）。 */
    suspend fun diskBytes(): Long = withContext(Dispatchers.IO) { directory.directoryBytes() }

    /** 刪除本機路線資料（下次搜尋時重新下載）。 */
    suspend fun removeAll() {
        synchronized(lock) { memory.clear() }
        withContext(Dispatchers.IO) { directory.deleteRecursively() }
    }

    private suspend fun cachedSnapshot(city: TDXCity): Snapshot? {
        synchronized(lock) { memory[city] }?.let { return it }
        val snapshot = withContext(Dispatchers.IO) {
            val file = file(city)
            if (!file.exists()) null
            else attempt { file.inputStream().buffered().use { TransitJson.decodeFromStream<Snapshot>(it) } }
        } ?: return null
        return synchronized(lock) { memory.getOrPut(city) { snapshot } }
    }

    private suspend fun write(snapshot: Snapshot, city: TDXCity) = withContext(Dispatchers.IO) {
        attempt { file(city).writeAtomically(TransitJson.encodeToString(Snapshot.serializer(), snapshot).toByteArray()) }
        Unit
    }

    private fun file(city: TDXCity) = File(directory, "${city.name}.json")

    companion object {
        val shared: TDXRouteIndex by lazy { TDXRouteIndex() }

        /** 路線清單多久重新下載一次 */
        const val maxAge = 7.0 * 24 * 3600

        /** 只取搜尋與顯示需要的欄位，檔案小很多 */
        const val selectFields = "RouteUID,RouteName,DepartureStopNameZh,DestinationStopNameZh,City,Operators," +
            "TicketPriceDescriptionZh,FareBufferZoneDescriptionZh,RouteMapImageUrl"

        /** 雙北的路線清單改用臺北市資料大平台的公車動態檔案（不佔 TDX 流量），其他縣市或開放資料失敗時才查 TDX。 */
        suspend fun downloadPreferringOpenData(city: TDXCity): List<BusRoute> {
            attempt { TwinCityBus.routes(city) }?.takeIf { it.isNotEmpty() }?.let { return it }
            return downloadFromTDX(city)
        }

        /** 從 TDX 下載某縣市的全部路線。 */
        suspend fun downloadFromTDX(city: TDXCity): List<BusRoute> =
            TDXClient.shared.get<List<TDXRaw.Route>>("basic/v2/Bus/Route/${city.busPathComponent}", mapOf("\$select" to selectFields))
                .map { TDXMapper.route(it, fallbackCity = city) }
    }
}
