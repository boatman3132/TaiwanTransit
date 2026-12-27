package com.louishsueh.taiwantransit

import com.louishsueh.taiwantransit.feature.bike.BikeModel
import com.louishsueh.taiwantransit.model.*
import com.louishsueh.taiwantransit.net.*
import com.louishsueh.taiwantransit.persistence.*
import com.louishsueh.taiwantransit.provider.*
import com.louishsueh.taiwantransit.provider.bike.*
import com.louishsueh.taiwantransit.provider.metro.*
import com.louishsueh.taiwantransit.provider.rail.*
import com.louishsueh.taiwantransit.provider.taipei.*
import com.louishsueh.taiwantransit.provider.tdx.*
import com.louishsueh.taiwantransit.provider.timetable.*
import com.louishsueh.taiwantransit.ui.*
import com.louishsueh.taiwantransit.ui.map.MapRegion
import com.louishsueh.taiwantransit.util.*
import java.time.Instant
import kotlin.math.*
import kotlinx.coroutines.*
import org.junit.*

/// YouBike 站點位置存在手機：只下載一次，移動地圖時在本機找站點；即時數量停下 5 秒後才查。
class BikeStationIndexTests {
    /** 假的資料來源：記錄每一份被下載幾次 */
    class FakeProvider(vararg initial: Pair<String, Result<List<BikeStation>>>) : BikeProvider {
        val parts = java.util.concurrent.ConcurrentHashMap(initial.toMap())
        val downloads = java.util.concurrent.ConcurrentHashMap<String, Int>()

        override val stationParts: List<String> get() = parts.keys.sorted()

        override suspend fun stations(part: String): List<BikeStation> {
            downloads.merge(part, 1, Int::plus)
            return parts[part]!!.getOrThrow()
        }

        override suspend fun availability(point: GeoPoint, radius: Double, maxAge: Double): Map<String, BikeAvailability> = emptyMap()
    }

    @get:Rule
    val folder = org.junit.rules.TemporaryFolder()

    fun station(id: String, lat: Double, lon: Double = 121.5170): BikeStation =
        BikeStation.location(id = id, name = id, address = "", location = GeoPoint(lat = lat, lon = lon), capacity = 20, systemName = "YouBike 2.0")

    fun tempDirectory(): java.io.File = folder.newFolder()

    @Test
    fun testDownloadsOnceThenReadsFromDisk(): Unit = runBlocking {
        val dir = tempDirectory()
        val provider = FakeProvider("tdx-Taipei" to Result.success(listOf(station("A", lat = 25.04), station("B", lat = 25.05))),
                                            "tdx-NewTaipei" to Result.success(listOf(station("C", lat = 25.01))))
        val first = BikeStationIndex(directory = dir).stations(provider)
        XCTAssertEqual((first.stations.map { it.id }).toSet(), listOf("A", "B", "C"))
        XCTAssertEqual(provider.downloads, mapOf("tdx-Taipei" to 1, "tdx-NewTaipei" to 1))

        // 重開 App（新的索引、同一個資料夾）：直接讀手機，不再下載
        val second = BikeStationIndex(directory = dir).stations(provider)
        XCTAssertEqual(second.stations.count, 3)
        XCTAssertEqual(provider.downloads, mapOf("tdx-Taipei" to 1, "tdx-NewTaipei" to 1), "已存在手機的站點不會再下載")
        XCTAssertFalse(second.stations.any { it.isAvailabilityKnown }, "站點清單沒有即時數量")
    }

    @Test
    fun testFailedPartIsRetriedNextTime(): Unit = runBlocking {
        val dir = tempDirectory()
        val provider = FakeProvider("tdx-Taipei" to Result.success(listOf(station("A", lat = 25.04))),
                                            "tdx-Taichung" to Result.failure(TransitError.RateLimited))
        val index = BikeStationIndex(directory = dir)
        val first = index.stations(provider)
        XCTAssertEqual(first.stations.map { it.id }, listOf("A"), "下載失敗的那份先略過，其他照常顯示")
        XCTAssertEqual(first.missingParts, 1)

        provider.parts["tdx-Taichung"] = Result.success(listOf(station("T", lat = 24.15, lon = 120.68)))
        val second = index.stations(provider)
        XCTAssertEqual((second.stations.map { it.id }).toSet(), listOf("A", "T"))
        XCTAssertEqual(provider.downloads["tdx-Taipei"], 1, "成功的那份不重複下載")
        XCTAssertEqual(provider.downloads["tdx-Taichung"], 2, "失敗的那份下次再試")
    }

    @Test
    fun testCityWithoutBikesIsStoredAsEmpty(): Unit = runBlocking {
        val dir = tempDirectory()
        val provider = FakeProvider("tdx-PenghuCounty" to Result.failure(TransitError.Http(404)))
        val index = BikeStationIndex(directory = dir)
        val result = index.stations(provider)
        XCTAssertEqual(result.missingParts, 0, "沒有公共自行車的縣市不算失敗")
        index.stations(provider)
        XCTAssertEqual(provider.downloads["tdx-PenghuCounty"], 1, "7 天內不再查")
    }

    @Test
    fun testSkipsCitiesWithoutNearbyStations(): Unit = runBlocking {
        val part = TwinCityYouBike.newTaipeiPart
        val provider = FakeProvider(part to Result.success(listOf(station("banqiao", lat = 25.0143, lon = 121.4634))))
        val index = BikeStationIndex(directory = tempDirectory())
        val taipei = GeoPoint(lat = 25.0516, lon = 121.5497)
        val banqiao = GeoPoint(lat = 25.0140, lon = 121.4630)
        val unknown = OpenDataYouBike.isNeeded(part, taipei, 1_000.0, index)
        XCTAssertTrue(unknown, "還沒有站點清單時照樣下載")
        index.stations(provider)
        val far = OpenDataYouBike.isNeeded(part, taipei, 1_000.0, index)
        val near = OpenDataYouBike.isNeeded(part, banqiao, 1_000.0, index)
        XCTAssertFalse(far, "小巨蛋附近沒有新北的站，不必下載新北的檔案")
        XCTAssertTrue(near)
    }

    @Test
    fun testNearbyStationsAreSortedAndLimited(): Unit = runBlocking {
        val center = GeoPoint(lat = 25.0478, lon = 121.5170)
        val all = listOf(station("far", lat = 25.0700), station("near", lat = 25.0482), station("mid", lat = 25.0520),
                   station("other", lat = 25.0478, lon = 121.5300))
        val within1km = BikeStationIndex.stations(all, center, 1000.0, 10)
        XCTAssertEqual(within1km.map { it.id }, listOf("near", "mid"), "依距離排序，只取 1 公里內")
        XCTAssertEqual(within1km.firstOrNull()!!.distance, 44, 5)
        XCTAssertEqual(BikeStationIndex.stations(all, center, 5000.0, 2).map { it.id }, listOf("near", "mid"))
    }

    // MARK: 什麼時候查即時數量


    @Test
    fun testFetchOnlyWhenMovedOrStale(): Unit = runBlocking {
        val now = Instant.now()
        val here = GeoPoint(lat = 25.0478, lon = 121.5170)
        XCTAssertTrue(BikeModel.needsFetch(here, null, null, now), "第一次要查")
        XCTAssertFalse(BikeModel.needsFetch(GeoPoint(lat = 25.0486, lon = 121.5170), here,
                                            now.adding(-20.0), now),
                       "只是縮放或移動不到 150 公尺、又剛查過，不查")
        XCTAssertTrue(BikeModel.needsFetch(GeoPoint(lat = 25.0600, lon = 121.5170), here,
                                           now.adding(-20.0), now), "移到別的地方要查")
        XCTAssertTrue(BikeModel.needsFetch(here, here,
                                           now.adding(-61.0), now), "超過一分鐘要查")
    }

    @Test
    fun testSameRegionIsNotMovement(): Unit = runBlocking {
        val a = MapRegion(GeoPoint(25.0478, 121.517), 0.01, 0.01)
        val moved = a.copy(center = GeoPoint(25.0488, 121.517))
        val zoomed = a.copy(latitudeDelta = 0.02)
        XCTAssertTrue(BikeModel.isSameRegion(a, a), "停下來時重複回報同一個位置不算移動")
        XCTAssertFalse(BikeModel.isSameRegion(a, moved))
        XCTAssertFalse(BikeModel.isSameRegion(a, zoomed), "縮放也算移動")
    }

    @Test
    fun testZoomedOutUsesDots(): Unit = runBlocking {
        XCTAssertGreaterThan(BikeModel.compactRadius, BikeModel.fetchRadius, "預設縮放（約 1 公里）仍顯示數量")
        XCTAssertGreaterThan(BikeModel.maxVisibleCompact, BikeModel.maxVisible, "小圓點模式可以顯示更多站")
    }

    @Test
    fun testThinningKeepsOnePerCell(): Unit = runBlocking {
        val center = GeoPoint(lat = 25.0470, lon = 121.5170)
        // 三站擠在 20 公尺內（同一個 200 公尺的格子裡）、一站在 1 公里外
        val all = listOf(station("a", lat = 25.04700), station("b", lat = 25.04710), station("c", lat = 25.04720), station("far", lat = 25.0560))
        val sorted = BikeStationIndex.stations(all, center, 5000.0, Int.MAX_VALUE)
        val kept = BikeModel.thinned(sorted, 200.0, 400)
        XCTAssertEqual(kept.size, 2, "擠在同一格的只留一站")
        XCTAssertEqual(kept.lastOrNull()?.id, "far")
    }

    @Test
    fun testThinningCoversWholeScreen(): Unit = runBlocking {
        // 10 公里見方、每 100 公尺一站（約 1 萬站）：小點要分布到畫面邊緣，不能只有中間
        val center = GeoPoint(lat = 25.0478, lon = 121.5170)
        val all = (-50..50).flatMap { r -> (-50..50).map { c -> station("$r,$c", lat = center.lat + r * 0.0009, lon = center.lon + c * 0.001) } }
        val radius = 5000.0
        val inView = BikeStationIndex.stations(all, center, radius, Int.MAX_VALUE)
        val kept = BikeModel.thinned(inView, BikeModel.dotCellMeters(radius), BikeModel.maxVisibleCompact)
        XCTAssertLessThan(kept.size, BikeModel.maxVisibleCompact, "格子本身就限制點數，不會被數量上限從邊緣截掉")
        XCTAssertLessThan(kept.size, inView.size / 20, "小點要稀疏")
        val farthest = kept.map { it.location.distance(center) }.maxOrNull() ?: 0.0
        XCTAssertGreaterThan(farthest, radius * 0.85, "畫面邊緣也有小點")
    }

    @Test
    fun testDotCellIsStableWhileZooming(): Unit = runBlocking {
        XCTAssertEqual(BikeModel.dotCellMeters(5000.0), BikeModel.dotCellMeters(5100.0),
                       "稍微縮放時格子不變，小點不會跳來跳去")
    }

    @Test
    fun testDelaysAndRadius(): Unit = runBlocking {
        XCTAssertEqual(BikeModel.settleDelay, 5, "地圖停下來 5 秒後才查")
        XCTAssertEqual(BikeModel.fetchRadius, 1000, "查地圖中心方圓 1 公里")
    }
}
