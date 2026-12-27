package com.louishsueh.taiwantransit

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
import com.louishsueh.taiwantransit.util.*
import kotlinx.coroutines.*
import org.junit.*
import java.time.Instant
import kotlin.math.*

/// 桃園、臺中、高雄 YouBike 2.0 開放資料（樣本取自 2026-12-01 的實際回應，只留兩站）
class OpenDataYouBikeTests {

    /// 桃園：`{"retVal":[…]}`，act 有時是數字，sbi_detail 是物件
    val taoyuan = """{"retCode":1,"updated_at":"2026-12-01 12:40:47","retVal":[
 {"scity":"桃園市","sna":"YouBike2.0_君臨公園","sarea":"八德區","ar":"忠勇六街1號對面人行道","sno":"500301001","tot":"44","sbi":"23",
  "mday":"20261201124004","lat":"24.964524","lng":"121.305469","bemp":"21","act":1,"sbi_detail":{"yb2":"14","eyb":"9"}},
 {"scity":"桃園市","sna":"YouBike2.0_大和公園","sarea":"八德區","ar":"銀和街31號對面公園","sno":"500301002","tot":"30","sbi":"5",
  "mday":"20261201124004","lat":"24.95","lng":"121.30","bemp":"25","act":"0","sbi_detail":{"yb2":"5","eyb":"0"}}]}"""

    /// 臺中：直接是陣列，sbi_detail 是 "2.0 台數,2.0E 台數"
    val taichung = """[{"scity":"台中市","sna":"YouBike2.0_綠川東中山路口","sarea":"中區","ar":"綠川東街\/中山路口(東側)","sno":"500601001","tot":"16","sbi":"4",
  "mday":"20261201123904","lat":"24.13785","lng":"120.68337","bemp":"12","act":"1","sbi_detail":"3,1"},
 {"scity":"台中市","sna":"YouBike2.0_沒有座標","sno":"500601999","tot":"10","sbi":"0","lat":"","lng":"","act":"1","sbi_detail":""}]"""

    /// 高雄：`{"data":{"retVal":[…]}}`
    val kaohsiung = """{"contentType":"application/json","isImage":false,"data":{"retCode":1,"updated_at":"2026-12-01 12:39:39","retVal":[
 {"scity":"高雄市","sna":"YouBike2.0_捷運美麗島站(10號出口)","sarea":"新興區","ar":"中山一路168號前方","sno":"501201001","tot":"23","sbi":"0",
  "mday":"20261201123904","lat":"22.63213","lng":"120.30212","bemp":"0","act":"0","sbi_detail":{"yb2":"0","eyb":"0"}},
 {"scity":"高雄市","sna":"YouBike2.0_捷運美麗島站(2號出口)","sarea":"新興區","ar":"中山一路83號旁停車場前方","sno":"501201002","tot":"40","sbi":"19",
  "mday":"20261201123904","lat":"22.63035","lng":"120.3021","bemp":"21","act":"1","sbi_detail":{"yb2":"18","eyb":"1"}}]}}"""

    @Test
    fun testDecodesAllThreeWrappers(): Unit = runBlocking {
        XCTAssertEqual(OpenDataYouBike.decode(taoyuan.toByteArray()).count, 2)
        XCTAssertEqual(OpenDataYouBike.decode(taichung.toByteArray()).count, 2)
        XCTAssertEqual(OpenDataYouBike.decode(kaohsiung.toByteArray()).count, 2)
        XCTAssertThrowsError { OpenDataYouBike.decode("""{"error":"x"}""".toByteArray()) }
    }

    @Test
    fun testTaoyuanStationsAndAvailability(): Unit = runBlocking {
        val raw = OpenDataYouBike.decode(taoyuan.toByteArray())
        val stations = raw.mapNotNull(OpenDataYouBike::location)
        XCTAssertEqual(stations.map { it.id }, listOf("ybk-500301001", "ybk-500301002"))
        XCTAssertEqual(stations[0].name, "君臨公園")
        XCTAssertEqual(stations[0].capacity, 44)
        XCTAssertTrue(BikeProviders.isOpenData(stationID = stations[0].id), "查即時數量不必經過 TDX")

        val all = OpenDataYouBike.availability(raw, stations[0].location, 5000.0)
        val a = XCTUnwrap(all["ybk-500301001"])
        XCTAssertEqual(a.availableBikes, 23)
        XCTAssertEqual(a.generalBikes, 14)
        XCTAssertEqual(a.electricBikes, 9)
        XCTAssertEqual(a.emptyDocks, 21)
        XCTAssertTrue(a.isActive, "act 是數字 1")
        XCTAssertNotNil(a.updatedAt)
        XCTAssertEqual(all["ybk-500301002"]?.isActive, false)
    }

    @Test
    fun testTaichungDetailStringAndMissingCoordinates(): Unit = runBlocking {
        val raw = OpenDataYouBike.decode(taichung.toByteArray())
        XCTAssertEqual(raw.mapNotNull(OpenDataYouBike::location).map { it.id }, listOf("ybk-500601001"), "沒有座標的站略過")
        val a = XCTUnwrap(OpenDataYouBike.availability(raw, GeoPoint(lat = 24.13785, lon = 120.68337), 100.0)["ybk-500601001"])
        XCTAssertEqual(a.generalBikes, 3)
        XCTAssertEqual(a.electricBikes, 1)
    }

    @Test
    fun testKaohsiungOnlyStationsInRadius(): Unit = runBlocking {
        val raw = OpenDataYouBike.decode(kaohsiung.toByteArray())
        val near = OpenDataYouBike.availability(raw, GeoPoint(lat = 22.63213, lon = 120.30212), 50.0)
        XCTAssertEqual((near.keys).toList(), listOf("ybk-501201001"))
    }

    @Test
    fun testOnlyNearbyCitiesAreDownloaded(): Unit = runBlocking {
        val taichungStation = GeoPoint(lat = 24.1372, lon = 120.6869)
        XCTAssertEqual(OpenDataYouBike.feeds.filter { it.covers(taichungStation, radius = 1000.0) }.map { it.city }, listOf(TDXCity.Taichung))
        XCTAssertFalse(OpenDataYouBike.twinCity.covers(taichungStation, radius = 1000.0))

        val kaohsiung = GeoPoint(lat = 22.6312, lon = 120.3021)
        XCTAssertEqual(OpenDataYouBike.feeds.filter { it.covers(kaohsiung, radius = 1000.0) }.map { it.city }, listOf(TDXCity.Kaohsiung))

        // 桃園與新北交界（鶯歌／八德）：兩邊都下載
        val border = GeoPoint(lat = 24.955, lon = 121.33)
        XCTAssertTrue(OpenDataYouBike.twinCity.covers(border, radius = 1000.0))
        XCTAssertTrue(OpenDataYouBike.taoyuan.covers(border, radius = 1000.0))

        // 臺南、新竹：沒有開放資料，交給 TDX
        XCTAssertFalse(OpenDataYouBike.covers(GeoPoint(lat = 22.9971, lon = 120.2127), radius = 1000.0))
        XCTAssertFalse(OpenDataYouBike.covers(GeoPoint(lat = 24.8015, lon = 120.9718), radius = 1000.0))
    }

    @Test
    fun testCitiesWithOpenDataSkipTDXStationLists(): Unit = runBlocking {
        val parts = TDXBikeProvider().stationParts
        for (city in listOf(TDXCity.Taoyuan, TDXCity.Taichung, TDXCity.Kaohsiung, TDXCity.Taipei, TDXCity.NewTaipei)) {
            XCTAssertFalse(parts.contains(TDXBikeProvider.partPrefix + city.name), "${city} 不應從 TDX 下載")
        }
        XCTAssertTrue(parts.contains("tao-youbike"))
        XCTAssertTrue(parts.contains("txg-youbike"))
        XCTAssertTrue(parts.contains("khh-youbike"))
        XCTAssertTrue(parts.contains("tdx-Hsinchu"))
    }

    // MARK: 下載

    class Recorder {
        private val counter = java.util.concurrent.atomic.AtomicInteger()
        val count: Int get() = counter.get()
        @Volatile var date: Instant = instant(0)
        @Volatile var failing = false
        fun next(): Int = counter.incrementAndGet()
    }

    @Test
    fun testSameFileIsDownloadedOnceForSimultaneousRequests(): Unit = runBlocking {
        val recorder = Recorder()
        val file = OpenDataFileCache<Int>({ recorder.date }) {
            val n = recorder.next()
            delay(50)
            n
        }
        val values = List(4) { async(Dispatchers.Default) { file.value() } }.awaitAll()
        XCTAssertEqual(values, listOf(1, 1, 1, 1), "地圖、借車站、還車站同時要同一個檔案，只下載一次")

        recorder.date = recorder.date.adding(100.0)
        XCTAssertEqual(file.value(maxAge = BikeDataAge.recent), 1, "規劃路線時 3 分鐘內的可以直接用")
        XCTAssertEqual(file.value(), 2, "要最新的就重新下載")
    }

    @Test
    fun testFailedDownloadIsRetried(): Unit = runBlocking {
        val recorder = Recorder()
        recorder.failing = true
        val file = OpenDataFileCache<Int> {
            if (recorder.failing) throw TransitError.Offline
            recorder.next()
        }
        XCTAssertThrowsError { file.value() }
        recorder.failing = false
        XCTAssertEqual(file.value(), 1, "失敗的不留在快取裡")
    }

    @Test
    fun testNewTaipeiPagesAreJoinedInOrder(): Unit = runBlocking {
        fun page(range: IntRange): ByteArray = range.joinToString(",", "[", "]") { """{"sno":"$it"}""" }.toByteArray()
        suspend fun download(total: Int): Pair<List<NTPCYouBikeRaw.Station>, Int> {
            val recorder = Recorder()
            val list = NTPCYouBikeCache.download { url ->
                recorder.next()
                val n = Regex("[?&]page=(\\d+)").find(url)!!.groupValues[1].toInt()
                page(min(n * 1000, total) until min((n + 1) * 1000, total))
            }
            return Pair(list, recorder.count)
        }
        val (list, requests) = download(total = 1_635)
        XCTAssertEqual(list.map { it.sno!!.value }, (0 until 1_635).map { "$it" })
        XCTAssertEqual(requests, 2)
        val (more, moreRequests) = download(total = 2_300)
        XCTAssertEqual(more.count, 2_300, "以後超過兩頁時繼續往後抓")
        XCTAssertEqual(moreRequests, 3)
    }
}
