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

class TRANetworkTests {
    fun network(): TRANetwork {
        return XCTUnwrap(TRANetwork.loadBundled(), "內建臺鐵路網載入失敗")
    }

    @Test
    fun testBundledNetworkLoads(): Unit = runBlocking {
        val n = network()
        XCTAssertEqual(n.lines.count, 15)
        XCTAssertEqual((n.lines.filter { it.main }.map { it.id }).toSet(), listOf("WL", "WLC", "TCL", "PTL", "SL", "TTL", "NL", "YL"))
        XCTAssertGreaterThan(n.stations.count, 230)
        // 車站代碼皆為 4 碼且不重複（即 TDX StationID）
        XCTAssertTrue(n.stations.all { it.id.count == 4 && (it.id).toInt() != null })
        XCTAssertEqual((n.stations.map { it.id }).toSet().count, n.stations.count)
        XCTAssertEqual(n.station(id = "0900")?.name, "基隆")
        XCTAssertEqual(n.station(id = "1000")?.name, "臺北")
        XCTAssertEqual(n.station(id = "4340")?.name, "新左營")
        XCTAssertEqual(n.station(id = "7030")?.name, "新城")
        XCTAssertFalse(n.stations.any { it.name.contains("(") || it.name.contains("（") })
    }

    @Test
    fun testBuiltinStationCodesMatchNetwork(): Unit = runBlocking {
        val n = network()
        for (st in RailProviders.builtinStations(RailSystem.tra)) {
            XCTAssertEqual(n.station(id = st.id)?.name, st.name, "內建車站 ${st.name} 代碼 ${st.id} 不符")
        }
    }

    @Test
    fun testPrecomputedMapPointsMatchRuntimeSnapping(): Unit = runBlocking {
        val n = network()
        for (st in n.stations) {
            val pre = XCTUnwrap(st.mapPoint, "${st.name} 缺少預先計算的位置")
            XCTAssertLessThan(pre.distance(to = n.displayPoint(st)), 2, "${st.name} 預先計算位置與即時計算不符")
        }
    }

    @Test
    fun testStationsSitOnLines(): Unit = runBlocking {
        val n = network()
        for (st in n.stations) {
            val p = n.displayPoint(st)
            val onLine = n.lines.any { line ->
                MetroMapLayout.snap(p, line.segments, Double.POSITIVE_INFINITY).distance(to = p) < 1
            }
            XCTAssertTrue(onLine, "${st.name} 沒有對齊在路線上")
            XCTAssertLessThan(p.distance(to = st.location), 80)
        }
    }

    @Test
    fun testSearchTreatsTaiAndTaiAsSame(): Unit = runBlocking {
        val n = network()
        XCTAssertEqual(n.search("台北").firstOrNull()?.name, "臺北")
        XCTAssertEqual(n.search("臺中").firstOrNull()?.name, "臺中")
        XCTAssertTrue(n.search("花蓮").any { it.name == "花蓮" })
        XCTAssertTrue(n.search("").isEmpty())
        XCTAssertEqual(n.search("1000").firstOrNull()?.name, "臺北")
    }

    @Test
    fun testLinesServingStation(): Unit = runBlocking {
        val n = network()
        val taipei = XCTUnwrap(n.station(id = "1000"))
        XCTAssertTrue(n.linesServing(taipei).any { it.id == "WL" })
        val shifen = XCTUnwrap(n.stations.firstOrNull { it.name == "十分" })
        XCTAssertEqual(n.linesServing(shifen).map { it.id }, listOf("PX"))
    }

    // MARK: 路網路徑（示範停靠站）

    fun names(n: TRANetwork, path: List<TRANetwork.PathNode>): List<String> {
        return path.mapNotNull { n.station(id = it.stationID)?.name }
    }

    @Test
    fun testEveryStationReachableFromTaipei(): Unit = runBlocking {
        val n = network()
        val adjacency = n.buildAdjacency()
        val unreachable = n.stations.filter { it.id != "1000" && n.path("1000", it.id, adjacency) == null }
        XCTAssertTrue(unreachable.isEmpty(), "到不了的車站：${unreachable.map { it.name }}")
    }

    @Test
    fun testPathFollowsTracksInOrder(): Unit = runBlocking {
        val n = network()
        val adjacency = n.buildAdjacency()
        val keelung = XCTUnwrap(n.path("1000", "0900", adjacency))
        val kn = names(n, keelung)
        XCTAssertEqual(kn.firstOrNull(), "臺北")
        XCTAssertEqual(kn.lastOrNull(), "基隆")
        val expected = listOf("松山", "南港", "汐止", "七堵", "八堵")
        val positions = expected.mapNotNull { kn.indexOf(it) }
        XCTAssertEqual(positions.count, expected.count, "臺北→基隆 少了車站：${kn}")
        XCTAssertEqual(positions, positions.sorted(), "臺北→基隆 車站順序錯誤：${kn}")
        XCTAssertEqual(XCTUnwrap(keelung.lastOrNull()).km, 28.3, 4)

        val kaohsiung = XCTUnwrap(n.path("1000", "4400", adjacency))
        val gn = names(n, kaohsiung)
        XCTAssertTrue(gn.contains("新竹") && gn.contains("臺南") && gn.contains("嘉義"), "${gn}")
        XCTAssertEqual(XCTUnwrap(kaohsiung.lastOrNull()).km, 371, 30)
        // 沿線距離遞增
        XCTAssertEqual(kaohsiung.map { it.km }, kaohsiung.map { it.km }.sorted())

        val hualien = XCTUnwrap(n.path("1000", "7000", adjacency))
        val hn = names(n, hualien)
        XCTAssertTrue(hn.contains("宜蘭") && hn.contains("蘇澳新"), "${hn}")
        XCTAssertFalse(hn.contains("蘇澳"), "不應繞進蘇澳支線：${hn}")
        XCTAssertEqual(XCTUnwrap(hualien.lastOrNull()).km, 195, 15) // 實際約 195 公里（八堵–蘇澳新–花蓮）

        val shifen = XCTUnwrap(n.stations.firstOrNull { it.name == "十分" })
        val sn = names(n, XCTUnwrap(n.path("1000", shifen.id, adjacency)))
        XCTAssertTrue(sn.contains("三貂嶺"), "${sn}")
        XCTAssertEqual(sn.takeLast(3), listOf("三貂嶺", "大華", "十分"), "平溪線應從三貂嶺分岐：${sn}")

        // 海線：竹南 → 大甲 → 彰化（不應亂接到山線）
        val dajia = XCTUnwrap(n.stations.firstOrNull { it.name == "大甲" })
        val dn = names(n, XCTUnwrap(n.path(dajia.id, "3360", adjacency)))
        XCTAssertTrue(dn.contains("清水") && dn.contains("追分"), "${dn}")
        XCTAssertFalse(dn.contains("臺中"), "${dn}")
    }

    @Test
    fun testDemoTrainStopsByType(): Unit = runBlocking {
        val n = network()
        val adjacency = n.buildAdjacency()
        val taipei = XCTUnwrap(n.station(id = "1000")).railStation
        val keelung = XCTUnwrap(n.station(id = "0900")).railStation
        val kaohsiung = XCTUnwrap(n.station(id = "4400")).railStation

        // 區間車：每站停，時間遞增，頭尾與班次一致
        val local = TrainTrip(trainNo = "1208", typeName = "區間", departureTime = "15:38", arrivalTime = "16:25", endingStation = "基隆")
        val ls = DemoTrainStops.make(trip = local, from = taipei, to = keelung, network = n, adjacency = adjacency)
        val path = XCTUnwrap(n.path("1000", "0900", adjacency))
        XCTAssertEqual(ls.count, path.count)
        XCTAssertEqual(ls.firstOrNull()?.departure, "15:38")
        XCTAssertNil(ls.firstOrNull()?.arrival)
        XCTAssertEqual(ls.lastOrNull()?.arrival, "16:25")
        XCTAssertNil(ls.lastOrNull()?.departure)
        val times = ls.mapNotNull { it.time?.let(Fmt::minutesOfDay) }
        XCTAssertEqual(times.count, ls.count)
        XCTAssertEqual(times, times.sorted(), "停靠時間沒有遞增")

        // 自強：只停主要車站
        val express = TrainTrip(trainNo = "122", typeName = "自強", departureTime = "08:00", arrivalTime = "12:30", endingStation = "高雄")
        val es = DemoTrainStops.make(trip = express, from = taipei, to = kaohsiung, network = n, adjacency = adjacency)
        XCTAssertGreaterThan(es.count, 4)
        XCTAssertLessThan(es.count, XCTUnwrap(n.path("1000", "4400", adjacency)).count / 2)
        for (s in es.drop(1).dropLast(1)) {
            XCTAssertEqual(n.station(id = s.stationID)?.major, true, "${s.name} 不是主要車站")
        }
        val et = es.mapNotNull { it.time?.let(Fmt::minutesOfDay) }
        XCTAssertEqual(et, et.sorted())
    }

    @Test
    fun testTDXStopTimesMapping(): Unit = runBlocking {
        val json = """{"TrainTimetables":[{"TrainInfo":{"TrainNo":"1214","TrainTypeName":{"Zh_tw":"區間","En":"Local"},"TrainTypeCode":"6",
  "StartingStationName":{"Zh_tw":"新竹"},"EndingStationName":{"Zh_tw":"基隆"},"TripLine":0,"BikeFlag":1},
  "StopTimes":[
    {"StopSequence":2,"StationID":"1010","StationName":{"Zh_tw":"萬華"},"ArrivalTime":"16:02","DepartureTime":"16:03"},
    {"StopSequence":1,"StationID":"1020","StationName":{"Zh_tw":"板橋"},"ArrivalTime":"15:55","DepartureTime":"15:56"},
    {"StopSequence":3,"StationID":"1000","StationName":{"Zh_tw":"臺北"},"ArrivalTime":"16:06","DepartureTime":"16:07"},
    {"StopSequence":4,"StationID":"0900","StationName":{"Zh_tw":"基隆"},"ArrivalTime":"16:50","DepartureTime":"16:50"}]}]}"""
        val list = HTTPClient.decode<TDXRailRaw.TRATimetableList>( json.toByteArray())
        val trips = TDXRailMapper.traTrips(list.TrainTimetables ?: emptyList(), from = "1000", to = "0900", delays = mapOf("1214" to 4), fares = mapOf("6" to 41))
        val trip = XCTUnwrap(trips.firstOrNull())
        XCTAssertEqual(trip.departureTime, "16:07")
        XCTAssertEqual(trip.arrivalTime, "16:50")
        XCTAssertEqual(trip.startingStation, "新竹")
        XCTAssertNil(trip.tripLine)
        XCTAssertEqual(trip.stops.map { it.name }, listOf("板橋", "萬華", "臺北", "基隆"))
        XCTAssertEqual(trip.stops.firstOrNull()?.departure, "15:56")

        val live = """{"TrainLiveBoards":[{"TrainNo":"1212","StationID":"1000","TrainStationStatus":1,"DelayTime":3},
  {"TrainNo":"1214","StationID":"1010","StationName":{"Zh_tw":"萬華"},"TrainStationStatus":2,"DelayTime":4}]}"""
        val boards = HTTPClient.decode<TDXRailRaw.TRALiveBoardList>( live.toByteArray())
        val pos = XCTUnwrap(TDXRailMapper.livePosition(boards.TrainLiveBoards ?: emptyList(), trainNo = "1214"))
        XCTAssertEqual(pos.stationName, "萬華")
        XCTAssertEqual(pos.statusText, "已離站")
        XCTAssertEqual(pos.delayMinutes, 4)
        XCTAssertEqual(TDXRailMapper.tripLineName("2"), "海線")
    }

    @Test
    fun testFareMapPicksRegularRouteFare(): Unit = runBlocking {
        // 臺北→高雄：每個車種兩筆（西部幹線 994、繞行東部 1286），應取 994
        val json = """{"ODFares":[
  {"TrainType":11,"Fares":[{"TicketType":1,"FareClass":1,"CabinClass":1,"Price":994},{"TicketType":1,"FareClass":3,"CabinClass":1,"Price":497}]},
  {"TrainType":11,"Fares":[{"TicketType":1,"FareClass":1,"CabinClass":1,"Price":1286},{"TicketType":1,"FareClass":3,"CabinClass":1,"Price":643}]},
  {"TrainType":6,"Fares":[{"TicketType":1,"FareClass":1,"CabinClass":1,"Price":829}]},
  {"TrainType":6,"Fares":[{"TicketType":1,"FareClass":1,"CabinClass":1,"Price":640}]}]}"""
        val raw = HTTPClient.decode<TDXRailRaw.TRAFareList>( json.toByteArray())
        val map = TDXRailMapper.traFareMap(raw.ODFares ?: emptyList())
        XCTAssertEqual(map["11"], 994)
        XCTAssertEqual(map["6"], 640)
    }

    @Test
    fun testDemoTripsUseDistance(): Unit = runBlocking {
        val n = network()
        val taipei = XCTUnwrap(n.station(id = "1000")).railStation
        val kaohsiung = XCTUnwrap(n.station(id = "4400")).railStation
        val banqiao = XCTUnwrap(n.station(id = "1020")).railStation
        val provider = DemoRailProvider(system = RailSystem.tra)
        val far = provider.demoDistanceKm(from = taipei, to = kaohsiung)
        XCTAssertEqual(far, 371, 60) // 實際鐵路距離約 371 公里
        val near = provider.demoDistanceKm(from = taipei, to = banqiao)
        XCTAssertLessThan(near, 15)
        val trips = provider.trips(from = taipei, to = kaohsiung, date = Instant.now())
        val express = XCTUnwrap(trips.firstOrNull { it.typeName == "自強" })
        XCTAssertGreaterThan(express.durationMinutes ?: 0, 200)
        XCTAssertEqual((express.fare ?: 0).toDouble(), 843, 150) // 實際自強號票價 843 元
        val stations = provider.stations()
        XCTAssertEqual(stations.count, n.stations.count)
    }

    @Test
    fun testMountainSeaSection(): Unit = runBlocking {
        val n = network()
        val adjacency = n.buildAdjacency()
        val branch = n.mountainSeaBranchStations()
        fun id(name: String): String { return XCTUnwrap(n.stations.firstOrNull { it.name == name }).id }
        for (name in listOf("苗栗", "豐原", "臺中", "大甲", "沙鹿", "談文", "追分")) {
            XCTAssertTrue(branch.contains(id(name)), name)
        }
        for (name in listOf("竹南", "彰化", "新竹", "嘉義", "臺北")) {
            XCTAssertFalse(branch.contains(id(name)), name)
        }
        fun passes(a: String, b: String): Boolean {
            return n.passesMountainSeaSection(id(a), id(b), adjacency, branch)
        }
        XCTAssertTrue(passes("臺北", "嘉義"))
        XCTAssertTrue(passes("臺北", "苗栗"))
        XCTAssertTrue(passes("彰化", "七堵"))
        XCTAssertTrue(passes("大甲", "臺北"))
        XCTAssertFalse(passes("臺北", "基隆"))
        XCTAssertFalse(passes("臺北", "新竹"))
        XCTAssertFalse(passes("臺北", "竹南"))
        XCTAssertFalse(passes("彰化", "嘉義"))
        XCTAssertFalse(passes("臺北", "花蓮"))
    }

    /// 車站卡片左右欄：接下來三站平均經度偏東的方向放右邊
    @Test
    fun testNextStationsHeadingEastWest(): Unit = runBlocking {
        val n = network()
        val adjacency = n.buildAdjacency()
        fun id(name: String): String { return XCTUnwrap(n.stations.firstOrNull { it.name == name }, name).id }
        fun lon(from: String, to: String): Double {
            return XCTUnwrap(n.nextStationsLongitude(id(from), id(to), adjacency), "${from}→${to}")
        }
        XCTAssertEqual(n.nextStations(id("臺北"), id("基隆"), adjacency = adjacency).count, 3)
        XCTAssertGreaterThan(lon("臺北", "基隆"), lon("臺北", "新竹"), "臺北：往基隆在右")
        XCTAssertGreaterThan(lon("屏東", "潮州"), lon("屏東", "新左營"), "屏東：往潮州在右、北上在左")
        XCTAssertGreaterThan(lon("高雄", "潮州"), lon("高雄", "新左營"), "高雄：往潮州在右、北上在左")
        // 離終點不到三站時，有幾站算幾站
        XCTAssertEqual(n.nextStations(id("七堵"), id("基隆"), adjacency = adjacency).lastOrNull()?.name, "基隆")
    }

    /// 欄位標題：下一站，加上下一站之後最近的特等／一等站
    @Test
    fun testHeadingStationNames(): Unit = runBlocking {
        val n = network()
        val adjacency = n.buildAdjacency()
        fun id(name: String): String { return XCTUnwrap(n.stations.firstOrNull { it.name == name }, name).id }
        fun names(from: String, to: String): List<String> {
            return n.headingStationNames(id(from), id(to), adjacency)
        }
        XCTAssertEqual(names("臺北", "基隆"), listOf("松山", "南港"), "下一站松山是一等站：再往後找南港")
        XCTAssertEqual(names("臺北", "新竹"), listOf("萬華", "板橋"))
        XCTAssertEqual(names("屏東", "潮州"), listOf("歸來", "潮州"))
        XCTAssertEqual(names("屏東", "新左營").lastOrNull(), "高雄")
        XCTAssertEqual(names("八堵", "基隆"), listOf("三坑", "基隆"))
        XCTAssertTrue(TRAStationClass.isFirstClassOrAbove("台北"), "台／臺視為相同")
        XCTAssertFalse(TRAStationClass.isFirstClassOrAbove("鳳山"))
    }
}
