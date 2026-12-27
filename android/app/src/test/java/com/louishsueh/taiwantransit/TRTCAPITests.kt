package com.louishsueh.taiwantransit

import com.louishsueh.taiwantransit.feature.metro.MetroStationSheet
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
import kotlin.math.*
import kotlinx.coroutines.*
import kotlinx.serialization.serializer
import okhttp3.Interceptor
import okhttp3.OkHttpClient
import okhttp3.Protocol
import okhttp3.Response
import okhttp3.ResponseBody.Companion.toResponseBody
import okio.Buffer
import org.junit.*

/// 臺北捷運公司 API：SOAP 回應解析、列車到站對應到內建路網
class TRTCAPITests {
    fun trtc(): MetroSystem {
        val net = XCTUnwrap(MetroNetwork.loadBundled())
        return XCTUnwrap(net.systems.firstOrNull { it.id == "TRTC" })
    }

    val envelopeTail = """<?xml version="1.0" encoding="utf-8"?><soap:Envelope xmlns:soap="http://schemas.xmlsoap.org/soap/envelope/"><soap:Body><getTrackInfoResponse xmlns="http://tempuri.org/" /></soap:Body></soap:Envelope>"""

    @Test
    fun testDecodesJSONBeforeSOAPEnvelope(): Unit = runBlocking {
        val body = """[{"TrainNumber":"","StationName":"松山機場站","DestinationName":"南港展覽館站","CountDown":"列車進站","NowDateTime":"2020-09-03 16:16:51"},        {"TrainNumber":"","StationName":"六張犁站","DestinationName":"南港展覽館站","CountDown":"00:32","NowDateTime":"2020-09-03 16:16:51"}]""" + envelopeTail
        val tracks = TRTCClient.decode<List<TRTCRaw.Track>>( body)
        XCTAssertEqual(tracks.map { it.StationName }, listOf("松山機場站", "六張犁站"))
        XCTAssertEqual(tracks.lastOrNull()?.CountDown, "00:32")
    }

    @Test
    fun testWrongPasswordBecomesReadableError(): Unit = runBlocking {
        val body = "\"您的帳號或密碼錯誤!\"" + envelopeTail
        XCTAssertThrowsError { TRTCClient.decode<List<TRTCRaw.Track>>( body) }.let { error ->
            XCTAssertEqual(error as? TransitError, TransitError.Service("臺北捷運 API 帳號或密碼錯誤。"))
        }
    }

    @Test
    fun testEnvelopeEscapesCredentials(): Unit = runBlocking {
        val xml = (TRTCClient.envelope("getTrackInfo", mapOf("userName" to "a&b", "passWord" to "<p>"))).toString()
        XCTAssertTrue(xml.contains("""<getTrackInfo xmlns="http://tempuri.org/"><passWord>&lt;p&gt;</passWord><userName>a&amp;b</userName></getTrackInfo>"""))
        XCTAssertTrue(xml.startsWith("""<?xml version="1.0" encoding="utf-8"?>"""))
        val empty = (TRTCClient.envelope("GetStationList", emptyMap())).toString()
        XCTAssertTrue(empty.contains("""<GetStationList xmlns="http://tempuri.org/" />"""))
    }

    // MARK: 帳號密碼

    /** 在設定頁輸入的帳號密碼：去掉前後空白存進手機；不完整或 null 時清除 */
    @Test
    fun testCredentialsAreSavedAndCleared() {
        val defaults = MemoryStore()
        fun saved() = TRTCCredentialsStore.saved(defaults)?.let { it.username to it.password }
        XCTAssertNil(saved())
        TRTCCredentialsStore.save(TRTCCredentials(" member ", "p&w\n"), defaults)
        XCTAssertEqual(saved(), "member" to "p&w")
        TRTCCredentialsStore.save(TRTCCredentials("member", " "), defaults)
        XCTAssertNil(saved())
        TRTCCredentialsStore.save(TRTCCredentials("member", "p"), defaults)
        TRTCCredentialsStore.save(null, defaults)
        XCTAssertNil(saved())
    }

    /** 自己建置的版本把內建的帳密在手機裡也留一份，之後更新成沒有內建的公開版時照樣能用；和使用者自己填的分開存 */
    @Test
    fun testBundledCredentialsAreKeptForLaterVersions() {
        val defaults = MemoryStore()
        XCTAssertNil(TRTCCredentialsStore.keepBundled(null, defaults))
        TRTCCredentialsStore.save(TRTCCredentials("typed", "own"), defaults)
        XCTAssertEqual(TRTCCredentialsStore.keepBundled(TRTCCredentials("bundled", "old"), defaults)?.password, "old")
        TRTCCredentialsStore.keepBundled(TRTCCredentials("bundled", "new"), defaults)
        XCTAssertEqual(TRTCCredentialsStore.keepBundled(null, defaults)?.password, "new")
        XCTAssertEqual(TRTCCredentialsStore.saved(defaults)?.username, "typed")
    }

    /** 「測試連線」要用剛輸入的帳號密碼實際查一次，不能用原本的帳號密碼或快取 */
    @Test
    fun testVerifyAsksTheServerWithTypedCredentials(): Unit = runBlocking {
        val bodies = ArrayList<String>()
        var reply = "[]$envelopeTail"
        val server = Interceptor { chain ->
            bodies += Buffer().also { chain.request().body!!.writeTo(it) }.readUtf8()
            Response.Builder().request(chain.request()).protocol(Protocol.HTTP_1_1).code(200).message("").body(reply.toResponseBody()).build()
        }
        val client = TRTCClient(OkHttpClient.Builder().addInterceptor(server).build(), { TRTCCredentials("saved", "old") })
        client.trackInfo()
        val typed = TRTCCredentials("typed", "new")
        client.verify(typed)
        XCTAssertEqual(bodies.size, 2)
        XCTAssertTrue("<passWord>old</passWord><userName>saved</userName>" in bodies[0])
        XCTAssertTrue("<passWord>new</passWord><userName>typed</userName>" in bodies[1])

        reply = "\"您的帳號或密碼錯誤!\"$envelopeTail"
        val error = runCatching { client.verify(typed) }.exceptionOrNull()
        XCTAssertEqual(error as? TransitError, TransitError.Service("臺北捷運 API 帳號或密碼錯誤。"))
    }

    @Test
    fun testCountdownMinutes(): Unit = runBlocking {
        XCTAssertEqual(MetroLiveService.countdownMinutes("列車進站"), 0)
        XCTAssertEqual(MetroLiveService.countdownMinutes("00:29"), 0)
        XCTAssertEqual(MetroLiveService.countdownMinutes("00:32"), 1)
        XCTAssertEqual(MetroLiveService.countdownMinutes("01:28"), 1)
        XCTAssertEqual(MetroLiveService.countdownMinutes("03:17"), 3)
        XCTAssertNil(MetroLiveService.countdownMinutes(""))
        XCTAssertNil(MetroLiveService.countdownMinutes("--"))
        XCTAssertNil(MetroLiveService.countdownMinutes("資料擷取中"))
    }

    @Test
    fun testTracksMapToStationLinesAndDestinations(): Unit = runBlocking {
        val system = trtc()
        fun st(name: String): MetroStation { return XCTUnwrap(system.stations.firstOrNull { it.name == name }, name) }
        val tracks = listOf(
            TRTCRaw.Track(StationName = "大安站", DestinationName = "動物園站", CountDown = "02:07"),
            TRTCRaw.Track(StationName = "大安站", DestinationName = "象山站", CountDown = "列車進站"),
            TRTCRaw.Track(StationName = "大安森林公園站", DestinationName = "淡水站", CountDown = "01:00"),
            TRTCRaw.Track(StationName = "臺北車站", DestinationName = "南港展覽館站", CountDown = "04:10"))
        val daan = MetroLiveService.trtcArrivals(tracks, st("大安"), system)
        XCTAssertEqual(daan.map { it.lineID }, listOf("BR", "R"))
        XCTAssertEqual(daan.map { it.destination }, listOf("動物園", "象山"))
        XCTAssertEqual(daan.map { it.minutes }, listOf(2, 0))
        // 「大安森林公園」不能被當成「大安」
        XCTAssertFalse(daan.any { it.destination == "淡水" })

        // 臺→台；台北車站往南港展覽館是板南線
        val main = MetroLiveService.trtcArrivals(tracks, st("台北車站"), system)
        XCTAssertEqual(main.map { it.lineID }, listOf("BL"))
        XCTAssertEqual(main.firstOrNull()?.destination, "南港展覽館")
    }

    @Test
    fun testSharedDestinationAtTransferStationSplitsAcrossLines(): Unit = runBlocking {
        val system = trtc()
        val station = XCTUnwrap(system.stations.firstOrNull { it.name == "忠孝復興" })
        // 實際資料：文湖線沒有車次號，板南線有
        val tracks = listOf(
            TRTCRaw.Track(TrainNumber = "229", StationName = "忠孝復興站", DestinationName = "南港展覽館站", CountDown = "列車進站"),
            TRTCRaw.Track(TrainNumber = "", StationName = "忠孝復興站", DestinationName = "南港展覽館站", CountDown = "00:48"),
            TRTCRaw.Track(TrainNumber = "", StationName = "忠孝復興站", DestinationName = "動物園站", CountDown = "列車進站"),
            TRTCRaw.Track(TrainNumber = "220", StationName = "忠孝復興站", DestinationName = "頂埔站", CountDown = "03:00"))
        val arrivals = MetroLiveService.trtcArrivals(tracks, station, system)
        XCTAssertEqual(arrivals.map { it.lineID }, listOf("BL", "BR", "BR", "BL"))
        XCTAssertEqual(MetroLiveService.dedupeLive(arrivals).count, 4)

        // 兩筆都沒有車次號時，仍分給兩條路線
        val unnumbered = tracks.take(2).map { it.copy(TrainNumber = "") }
        XCTAssertEqual((MetroLiveService.trtcArrivals(unnumbered, station, system).map { it.lineID }).toSet(), listOf("BR", "BL"))
    }

    /// 環狀線（新北捷運營運）也在北捷 API 裡；輕軌、三鶯線不在
    @Test
    fun testCircularLineIsCoveredButLightRailIsNot(): Unit = runBlocking {
        val system = trtc()
        fun st(code: String): MetroStation { return XCTUnwrap(system.stations.firstOrNull { it.code == code }, code) }
        XCTAssertTrue(MetroLiveService.isTRTCLive(st("Y14"), system = system))
        XCTAssertTrue(MetroLiveService.isTRTCLive(st("G04"), system = system))
        XCTAssertFalse(MetroLiveService.isTRTCLive(st("LB01"), system = system))
        XCTAssertFalse(MetroLiveService.isTRTCLive(st("V01"), system = system))
        XCTAssertFalse(MetroLiveService.isTRTCLive(st("MK01"), system = system))
        val tracks = listOf(TRTCRaw.Track(StationName = "大坪林站", DestinationName = "新北產業園區站", CountDown = "02:10"))
        XCTAssertEqual(MetroLiveService.trtcArrivals(tracks, st("Y07"), system).map { it.lineID }, listOf("Y"))
    }

    /** 臺中、高雄也有綠線、紅線、橘線，連站碼（R10）與站名（市政府）都有相同的：不能拿臺北的列車來顯示 */
    @Test
    fun testOtherCitiesDoNotUseTheTaipeiAPI() {
        val taipei = trtc()
        for (system in XCTUnwrap(MetroNetwork.loadBundled()).systems) for (station in system.stations) {
            if (system.id == "TRTC") continue
            XCTAssertFalse(MetroLiveService.isCoveredByTRTC(station, system), station.id)
            XCTAssertFalse(MetroLiveService.isTRTCLive(station, system), station.id)
        }
        fun covered(name: String) = MetroLiveService.isCoveredByTRTC(XCTUnwrap(taipei.stations.firstOrNull { it.name == name }, name), taipei)
        XCTAssertTrue(covered("市政府"))
        XCTAssertTrue(covered("新北產業園區"))
        XCTAssertFalse(covered("機場第一航廈"))
        XCTAssertFalse(covered("淡水漁人碼頭"))
    }

    @Test
    fun testDedupeKeepsEarliestPerLineAndDestination(): Unit = runBlocking {
        val a = listOf(
            MetroArrival(lineID = "Y", destination = "大坪林站", minutes = 4),
            MetroArrival(lineID = "Y", destination = "大坪林", minutes = 2),
            MetroArrival(lineID = "Y", destination = "新北產業園區", minutes = 5))
        XCTAssertEqual(MetroLiveService.dedupeLive(a).map { it.minutes }, listOf(2, 5))
    }

    /// 實際抓到的全路網資料（2026-12-09 早上）：每一筆都要能對應到路線與方向
    @Test
    fun testRealSnapshotMapsEveryTrainToALineAndSide(): Unit = runBlocking {
        val system = trtc()
        val tracks = TRTCClient.decode<List<TRTCRaw.Track>>( Fixture.data("trtc_trackinfo.json").decodeToString())
        XCTAssertEqual(tracks.count, 323)
        var total = 0
        for (station in system.uniqueStations) { if (!(MetroLiveService.isTRTCLive(station, system = system)
            || system.stationsNamed(station.name).any { MetroLiveService.isTRTCLive(it, system = system) })) continue;
            for (a in MetroLiveService.trtcArrivals(tracks, station, system)) {
                total += 1
                val line = XCTUnwrap(system.lineForArrival(a.lineID, station), "${station.name} 往 ${a.destination}")
                // 新北投、小碧潭支線只有兩站，判斷不出左右（畫面放到空著的一側，與 TDX 時相同）
                if (!system.isTerminal(station, line) && a.destination !in listOf("新北投", "小碧潭")) {
                    XCTAssertNotNil(system.side(a.destination, station, line), "${station.name} 往 ${a.destination}")
                }
            }
        }
        XCTAssertEqual(total, tracks.count)
    }

    /// 倒數精確到秒：進站時刻 = 資料時間 + 倒數秒數；畫面每秒顯示 mm:ss
    @Test
    fun testArrivalTimeIsExactToTheSecond(): Unit = runBlocking {
        val system = trtc()
        val station = XCTUnwrap(system.stations.firstOrNull { it.name == "大安" })
        val fetchedAt = XCTUnwrap(isoDate("2026-12-09T09:16:53+08:00"))
        val dataTime = XCTUnwrap(isoDate("2026-12-09T09:16:50+08:00"))
        val tracks = listOf(
            TRTCRaw.Track(StationName = "大安站", DestinationName = "動物園站", CountDown = "01:28", NowDateTime = "2026-12-09 09:16:50"),
            TRTCRaw.Track(StationName = "大安站", DestinationName = "象山站", CountDown = "列車進站", NowDateTime = "2026-12-09 09:16:50"),
            TRTCRaw.Track(StationName = "大安站", DestinationName = "淡水站", CountDown = "資料擷取中", NowDateTime = "2026-12-09 09:16:50"))
        val arrivals = MetroLiveService.trtcArrivals(tracks, station, system, fetchedAt)
        XCTAssertEqual(arrivals.map { it.arrival }, listOf(dataTime.adding(88.0), dataTime, null))
        XCTAssertEqual(arrivals.map { it.minutes }, listOf(1, 0, null))

        // 資料時間與手機時間差太多（手機時鐘不準）時，從收到資料的時間開始倒數
        XCTAssertEqual(MetroLiveService.countdownStart("2026-12-09 08:00:00", fetchedAt = fetchedAt), fetchedAt)
        XCTAssertEqual(MetroLiveService.countdownStart("看不懂", fetchedAt = fetchedAt), fetchedAt)
        XCTAssertEqual(MetroLiveService.countdownStart("2026-12-09 09:16:50", fetchedAt = fetchedAt), dataTime)

        // 每秒倒數
        val arrival = dataTime.adding(88.0)
        XCTAssertEqual(MetroStationSheet.countdownSeconds(arrival, dataTime), 88)
        XCTAssertEqual(MetroStationSheet.countdownSeconds(arrival, dataTime.adding(87.7)), 1)
        XCTAssertEqual(MetroStationSheet.countdownSeconds(arrival, dataTime.adding(95.0)), 0)
        XCTAssertEqual(MetroStationSheet.countdownText(88), "01:28")
        XCTAssertEqual(MetroStationSheet.countdownText(5), "00:05")
        XCTAssertEqual(MetroStationSheet.countdownText(0), "進站")

        // 同樣「1 分」的兩班車依秒數排序
        val a = MetroArrival(lineID = "BL", destination = "頂埔", minutes = 1, arrival = dataTime.adding(80.0))
        val b = MetroArrival(lineID = "BL", destination = "亞東醫院", minutes = 1, arrival = dataTime.adding(40.0))
        XCTAssertTrue(b.isSooner(a, dataTime))
    }

    // MARK: - 車廂擁擠度（2026-12-09 09:43 同一時間抓的真實資料）

    @Test
    fun testDecodesAllThreeCrowdingFormats(): Unit = runBlocking {
        // 高運量：JSON 接在 SOAP 封套前面
        val ex = TRTCClient.decode<List<TRTCRow>>( Fixture.data("trtc_carweight_ex.txt").decodeToString())
        val high = TRTCClient.highCapacityCrowding(ex)
        XCTAssertGreaterThan(high.count, 50)
        XCTAssertTrue(high.values.all { it.count == 6 && it.all { level -> level in 1..4 } })
        // 板南線：JSON 陣列再包成字串
        val bl = TRTCClient.decode<List<TRTCRow>>( Fixture.data("trtc_carweight_bl.txt").decodeToString())
        XCTAssertEqual(TRTCClient.carLevels(XCTUnwrap(bl.firstOrNull())).count, 6)
        // 文湖線：JSON 放在 SOAP 的 Result 欄位裡，每班車有好幾筆記錄
        val br = TRTCClient.decodeResult(serializer<List<TRTCRow>>(), "getCarWeightBRInfo", Fixture.data("trtc_carweight_br.txt").decodeToString())
        val wenhu = TRTCClient.wenhuCrowding(br)
        XCTAssertEqual(wenhu.count, (br.mapNotNull { it["TrainNumber"]?.value }).toSet().count)
        XCTAssertTrue(wenhu.all { it.cars.count == 4 })
        // 同一班車只留最新一筆：35,6 從葫洲（BR21）往動物園方向
        val t = XCTUnwrap(wenhu.firstOrNull { it.trainNumber == "35,6" })
        XCTAssertEqual(t.stationNumber, 21)
        XCTAssertFalse(t.upward)
    }

    @Test
    fun testCrowdingAttachesToArrivals(): Unit = runBlocking {
        val system = trtc()
        fun st(name: String): MetroStation { return XCTUnwrap(system.stations.firstOrNull { it.name == name }, name) }
        val tracks = TRTCClient.decode<List<TRTCRaw.Track>>( Fixture.data("trtc_trackinfo_crowding.txt").decodeToString())
        val ex = TRTCClient.decode<List<TRTCRow>>( Fixture.data("trtc_carweight_ex.txt").decodeToString())
        val br = TRTCClient.decodeResult(serializer<List<TRTCRow>>(), "getCarWeightBRInfo", Fixture.data("trtc_carweight_br.txt").decodeToString())
        val crowding = TRTCRaw.Crowding(byTrainNumber = TRTCClient.highCapacityCrowding(ex), wenhu = TRTCClient.wenhuCrowding(br))
        val fetchedAt = XCTUnwrap(TRTCClient.parseTime(tracks.first().NowDateTime))
        fun board(name: String): List<MetroArrival> {
            val station = st(name)
            return MetroLiveService.attachCrowding(
                MetroLiveService.trtcArrivals(tracks, station, system, fetchedAt),
                crowding, station, system)
        }

        // 高運量：有車次號的車都對得到 6 節車廂
        for (name in listOf("台北車站", "中正紀念堂", "古亭", "民權西路")) {
            for (a in board(name)) { if (!(a.trainNumber != null)) continue;
                XCTAssertEqual(a.cars?.count, 6, "${name} 往 ${a.destination} 車次 ${a.trainNumber ?: ""}")
            }
        }
        // 文湖線：位置推算明確的對得到 4 節車廂
        val zhongshan = XCTUnwrap(board("中山國中").firstOrNull { it.destination == "南港展覽館" })
        XCTAssertEqual(zhongshan.cars?.count, 4)
        val train = XCTUnwrap(MetroLiveService.wenhuTrain(zhongshan, crowding.wenhu, st("中山國中"), system))
        XCTAssertEqual(train.trainNumber, "201,188")
        // 兩班車推算時間太接近（港墘往南港展覽館差 12 秒）就不顯示，避免對錯車
        XCTAssertNil(XCTUnwrap(board("港墘").firstOrNull { it.destination == "南港展覽館" }).cars)
        // 記錄太舊、推算不到的（萬芳社區往南港展覽館）也不顯示
        XCTAssertNil(XCTUnwrap(board("萬芳社區").firstOrNull { it.destination == "南港展覽館" }).cars)
    }
}
