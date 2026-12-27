package com.louishsueh.taiwantransit

import com.louishsueh.taiwantransit.feature.rail.TripLineTag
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
import org.junit.*

/// 臺鐵地圖點車站：車站時刻表的解析、排序與「現在之後」的班次。
class TRAStationBoardTests {
    fun dep(no: String, time: String, delay: Int? = null): StationDeparture {
        return StationDeparture(trainNo = no, typeName = "區間", departureTime = time, destinationName = "基隆", delayMinutes = delay)
    }

    @Test
    fun testSortedPutsAfterMidnightLast(): Unit = runBlocking {
        val list = listOf(dep("3", "00:20"), dep("1", "05:10"), dep("2", "23:50"), dep("4", "12:00"))
        XCTAssertEqual(TRAStationBoard.sorted(list).map { it.trainNo }, listOf("1", "4", "2", "3"), "凌晨 3 點前的班次排在當天最後")
    }

    @Test
    fun testUpcomingFiltersPastTrains(): Unit = runBlocking {
        val list = listOf(dep("1", "08:00"), dep("2", "08:30"), dep("3", "09:00"), dep("4", "07:59"))
        val next = TRAStationBoard.upcoming(list, nowMinute = 8 * 60)
        XCTAssertEqual(next.map { it.trainNo }, listOf("1", "2", "3"), "剛好現在開的車還要顯示，已開走的不顯示")
        XCTAssertEqual(TRAStationBoard.upcoming(list, nowMinute = 8 * 60, limit = 2).map { it.trainNo }, listOf("1", "2"))
    }

    @Test
    fun testDepartedListsPastTrainsInOrder(): Unit = runBlocking {
        val list = listOf(dep("1", "07:50", delay = 15), dep("2", "07:30"), dep("3", "08:30"), dep("4", "07:40", delay = 5), dep("5", "06:00"))
        val past = TRAStationBoard.departed(list, nowMinute = 8 * 60)
        XCTAssertEqual(past.map { it.trainNo }, listOf("5", "2", "4"), "依實際開車時間排；誤點還沒開的 07:50 車不算已開走")
        XCTAssertEqual(TRAStationBoard.departed(list, nowMinute = 8 * 60, limit = 2).map { it.trainNo }, listOf("2", "4"), "只留最近的幾班")
        XCTAssertEqual(TRAStationBoard.departed(list, nowMinute = 60), emptyList<Any>(), "凌晨改顯示清晨班次時，沒有已開走的車")
    }

    @Test
    fun testDelayedTrainStillUpcoming(): Unit = runBlocking {
        val list = listOf(dep("1", "08:00", delay = 10), dep("2", "08:03", delay = 0), dep("3", "08:20"))
        val next = TRAStationBoard.upcoming(list, nowMinute = 8 * 60 + 5)
        XCTAssertEqual(next.map { it.trainNo }, listOf("1", "3"), "誤點 10 分的 08:00 車還沒開；準點的 08:03 已開走")
        XCTAssertEqual(TRAStationBoard.minutesUntil(next[0], nowMinute = 8 * 60 + 5), 5)
        XCTAssertEqual(TRAStationBoard.minutesUntil(next[1], nowMinute = 8 * 60 + 5), 15)
    }

    @Test
    fun testDelayedTrainSortsByActualDeparture(): Unit = runBlocking {
        // 實際資料：09:56 晚 12 分（10:08 開）應排在準點的 09:59 之後
        val list = listOf(dep("3167", "09:56", delay = 12), dep("2174", "09:59", delay = 0), dep("2123", "10:24"))
        XCTAssertEqual(TRAStationBoard.upcoming(list, nowMinute = 9 * 60 + 41).map { it.trainNo }, listOf("2174", "3167", "2123"))
    }

    @Test
    fun testLateNightIncludesAfterMidnightTrains(): Unit = runBlocking {
        val list = listOf(dep("1", "05:00"), dep("2", "23:50"), dep("3", "00:20"))
        XCTAssertEqual(TRAStationBoard.upcoming(list, nowMinute = 23 * 60 + 40).map { it.trainNo }, listOf("2", "3"))
        XCTAssertEqual(TRAStationBoard.minutesUntil(list[2], nowMinute = 23 * 60 + 40), 40, "跨過午夜")
        // 已過午夜：還有跨午夜的 00:20 車
        XCTAssertEqual(TRAStationBoard.upcoming(list, nowMinute = 10).map { it.trainNo }, listOf("3"))
        // 末班都開走了：改列清晨開始的班次
        val early = TRAStationBoard.upcoming(list, nowMinute = 60)
        XCTAssertEqual(early.firstOrNull()?.trainNo, "1")
        XCTAssertEqual(TRAStationBoard.minutesUntil(early[0], nowMinute = 60), 240)
    }

    @Test
    fun testMapsTDXStationTimetable(): Unit = runBlocking {
        val json = """{"StationTimetables":[
  {"StationID":"1000","Direction":0,"TimeTables":[
    {"Sequence":2,"TrainNo":"1234","DestinationStationID":"4400","DestinationStationName":{"Zh_tw":"高雄"},
     "TrainTypeCode":"2","TrainTypeName":{"Zh_tw":"自強(3000)(EMU3000 型電車)"},"ArrivalTime":"10:28","DepartureTime":"10:30"},
    {"Sequence":1,"TrainNo":"4001","DestinationStationID":"1000","DestinationStationName":{"Zh_tw":"臺北"},
     "TrainTypeName":{"Zh_tw":"區間"},"ArrivalTime":"09:00","DepartureTime":"09:00"}
  ]},
  {"StationID":"1000","Direction":1,"TimeTables":[
    {"Sequence":1,"TrainNo":"1111","DestinationStationID":"0900","DestinationStationName":{"Zh_tw":"基隆"},
     "TrainTypeCode":6,"TrainTypeName":{"Zh_tw":"區間"},"ArrivalTime":"08:58","DepartureTime":"09:00:00"},
    {"Sequence":2,"TrainNo":"1234","DepartureTime":"10:30"}
  ]}
]}"""
        val raw = HTTPClient.decode<TDXRailRaw.TRAStationTimetableList>( json.toByteArray())
        val list = TDXRailMapper.stationDepartures(raw.StationTimetables ?: emptyList(), stationID = "1000", delays = mapOf("1234" to 5))
        XCTAssertEqual(list.map { it.trainNo }, listOf("1111", "1234"), "終點是本站的 4001 不算，重複的車次只留一筆，依時間排序")
        XCTAssertEqual(list[0].departureTime, "09:00", "秒數去掉")
        XCTAssertEqual(list[0].direction, 1)
        XCTAssertEqual(list[0].typeCode, "6")
        XCTAssertNil(list[0].delayMinutes)
        XCTAssertEqual(list[1].typeName, "自強3000")
        XCTAssertEqual(list[1].destinationName, "高雄")
        XCTAssertEqual(list[1].delayedDepartureTime, "10:35")

        val trip = list[1].trip()
        XCTAssertEqual(trip.trainNo, "1234")
        XCTAssertEqual(trip.departureTime, "10:30")
        XCTAssertEqual(trip.endingStation, "高雄")
        XCTAssertEqual(trip.delayMinutes, 5)
    }

    // MARK: 依方向分欄

    /// 假想的車站位置：本站在中間，北邊基隆、南邊高雄、東邊菁桐（支線）
    val points: Map<String, GeoPoint> = mapOf(
        "S" to GeoPoint(lat = 24.0, lon = 120.6),
        "N1" to GeoPoint(lat = 25.1, lon = 121.7), "N2" to GeoPoint(lat = 24.8, lon = 121.0),
        "S1" to GeoPoint(lat = 22.6, lon = 120.3), "S2" to GeoPoint(lat = 23.5, lon = 120.4),
        "E1" to GeoPoint(lat = 24.05, lon = 121.4))

    fun dep(no: String, time: String, dir: Int?, to: String, name: String, delay: Int? = null): StationDeparture {
        val dest = to
        return StationDeparture(trainNo = no, typeName = "區間", departureTime = time, destinationID = dest, destinationName = name,
                         direction = dir, delayMinutes = delay)
    }

    @Test
    fun testGroupsSplitByDirectionWestLeft(): Unit = runBlocking {
        val list = listOf(
            dep("1", "08:00", dir = 0, to = "S1", name = "高雄"), dep("2", "08:10", dir = 1, to = "N1", name = "基隆"),
            dep("3", "08:20", dir = 0, to = "S2", name = "嘉義"), dep("4", "08:30", dir = 0, to = "S1", name = "高雄"),
            dep("5", "07:00", dir = 1, to = "N2", name = "新竹"), dep("6", "09:00", dir = 1, to = "N1", name = "基隆"))
        val groups = TRAStationBoard.directionGroups(list, stationID = "S", nowMinute = 8 * 60 + 5, point = { points[it] })
        XCTAssertEqual(groups.count, 2)
        XCTAssertEqual(groups.map { it.bound }, listOf(TRAStationBoard.DirectionGroup.Bound.south, TRAStationBoard.DirectionGroup.Bound.north), "往西（高雄）在左、往東（基隆）在右，不管 Direction 是 0 還是 1")
        XCTAssertEqual(groups.map { it.title }, listOf("南下", "北上"))
        XCTAssertEqual(groups[1].departures.map { it.trainNo }, listOf("2", "6"), "每欄只放同方向、現在之後的車")
        XCTAssertEqual(groups[0].departures.map { it.trainNo }, listOf("3", "4"))
        XCTAssertEqual(groups[0].destinations, listOf("高雄", "嘉義"), "終點依班次多寡")
        XCTAssertEqual(groups[0].subtitle, "往高雄・嘉義")
        XCTAssertEqual(groups[1].subtitle, "往基隆・新竹", "標題依全天班次，已開走的車也算")
    }

    @Test
    fun testBranchLineUsesDestinationTitle(): Unit = runBlocking {
        // 支線：往東的菁桐沒有南北之分，另一邊往北
        val list = listOf(
            dep("1", "08:00", dir = 0, to = "E1", name = "菁桐"), dep("2", "08:10", dir = 1, to = "N1", name = "基隆"),
            dep("3", "08:20", dir = 0, to = "E1", name = "菁桐"))
        val groups = TRAStationBoard.directionGroups(list, stationID = "S", nowMinute = 7 * 60, point = { points[it] })
        XCTAssertEqual(groups.map { it.title }, listOf("往菁桐", "北上"), "基隆比菁桐更東邊，放右欄")
        XCTAssertNil(groups[0].subtitle, "標題已經是「往菁桐」，不重複")
    }

    @Test
    fun testMixedDestinationsHaveNoBound(): Unit = runBlocking {
        // 分岔站：同一方向的車有往北也有往南 → 不標南北
        val list = listOf(
            dep("1", "08:00", dir = 0, to = "N1", name = "基隆"), dep("2", "08:10", dir = 0, to = "S1", name = "高雄"),
            dep("3", "08:20", dir = 1, to = "N1", name = "基隆"))
        val groups = TRAStationBoard.directionGroups(list, stationID = "S", nowMinute = 7 * 60, point = { points[it] })
        XCTAssertEqual(groups.map { it.id }, listOf(0, 1), "平均起來偏西（有往高雄的車）的那欄放左邊")
        XCTAssertNil(groups[0].bound)
        XCTAssertEqual(groups[1].bound, TRAStationBoard.DirectionGroup.Bound.north)
        XCTAssertEqual(groups[0].title, "往基隆・高雄")

        // 兩個方向都沒有南北之分：一樣偏西的在左
        val branch = listOf(dep("1", "08:00", dir = 1, to = "E1", name = "菁桐"), dep("2", "08:10", dir = 0, to = "N1", name = "基隆"),
                      dep("3", "08:20", dir = 0, to = "S1", name = "高雄"))
        val g2 = TRAStationBoard.directionGroups(branch, stationID = "S", nowMinute = 7 * 60, point = { points[it] })
        XCTAssertEqual(g2.map { it.id }, listOf(0, 1))
        XCTAssertEqual(g2.map { it.title }, listOf("往基隆・高雄", "往菁桐"))
    }

    @Test
    fun testNorthLeftWhenEastWestTied(): Unit = runBlocking {
        // 正南北（終點經度和本站一樣）分不出東西：北上在左
        val pts: Map<String, GeoPoint> = mapOf("S" to GeoPoint(lat = 24.0, lon = 121.0), "N" to GeoPoint(lat = 25.0, lon = 121.001), "X" to GeoPoint(lat = 23.0, lon = 121.0))
        val list = listOf(dep("1", "08:00", dir = 0, to = "X", name = "南"), dep("2", "08:10", dir = 1, to = "N", name = "北"))
        val groups = TRAStationBoard.directionGroups(list, stationID = "S", nowMinute = 7 * 60, point = { pts[it] })
        XCTAssertEqual(groups.map { it.bound }, listOf(TRAStationBoard.DirectionGroup.Bound.north, TRAStationBoard.DirectionGroup.Bound.south))
    }

    @Test
    fun testNextStationsDecideEastWest(): Unit = runBlocking {
        // 終點都在西邊（高雄比潮州西），但往潮州接下來的站在東邊：往潮州放右欄
        val pts: Map<String, GeoPoint> = mapOf("S" to GeoPoint(lat = 22.67, lon = 120.49), "N" to GeoPoint(lat = 25.0, lon = 121.5),
                                       "C" to GeoPoint(lat = 22.55, lon = 120.54), "K" to GeoPoint(lat = 22.64, lon = 120.30))
        val list = listOf(dep("1", "08:00", dir = 0, to = "C", name = "潮州"), dep("2", "08:10", dir = 1, to = "K", name = "高雄"))
        val byDestination = TRAStationBoard.directionGroups(list, stationID = "S", nowMinute = 7 * 60, point = { pts[it] })
        XCTAssertEqual(byDestination.map { it.id }, listOf(1, 0))
        val byNext = TRAStationBoard.directionGroups(list, stationID = "S", nowMinute = 7 * 60, point = { pts[it] }, nextLongitude = { dest -> if (dest == "C") 120.52 else 120.46 })
        XCTAssertEqual(byNext.map { it.id }, listOf(1, 0), "往高雄接下來的站偏西：左欄")
        val flipped = TRAStationBoard.directionGroups(list, stationID = "S", nowMinute = 7 * 60, point = { pts[it] }, nextLongitude = { dest -> if (dest == "C") 120.46 else 120.52 })
        XCTAssertEqual(flipped.map { it.id }, listOf(0, 1), "以接下來的站為準，不看終點")
    }

    @Test
    fun testHeadingNamesReplaceDestinations(): Unit = runBlocking {
        val list = listOf(dep("1", "08:00", dir = 0, to = "S1", name = "高雄"), dep("2", "08:10", dir = 0, to = "S2", name = "嘉義"),
                    dep("3", "08:20", dir = 0, to = "S1", name = "高雄"))
        val groups = TRAStationBoard.directionGroups(list, "S", 7 * 60, point = { points[it] }, headingNames = { dest -> if (dest == "S1") listOf("下一站", "一等站") else emptyList() })
        XCTAssertEqual(groups[0].destinations, listOf("下一站", "一等站"), "用最常見的終點（高雄）往前看")
        XCTAssertEqual(groups[0].subtitle, "往下一站・一等站")
    }

    @Test
    fun testBranchTrainsGetTheirOwnColumnOnTheRight(): Unit = runBlocking {
        // 分岔站：Direction 0 裡往菁桐（下一站 B）的車另成一欄，放在主線兩欄右邊
        val list = listOf(
            dep("1", "08:00", dir = 0, to = "S1", name = "高雄"), dep("2", "08:10", dir = 0, to = "S1", name = "高雄"),
            dep("3", "08:20", dir = 0, to = "S2", name = "嘉義"), dep("4", "08:30", dir = 0, to = "S1", name = "高雄"),
            dep("5", "08:05", dir = 0, to = "E1", name = "菁桐"), dep("6", "08:35", dir = 0, to = "E1", name = "菁桐"),
            dep("7", "09:05", dir = 0, to = "E1", name = "菁桐"),
            dep("8", "08:15", dir = 1, to = "N1", name = "基隆"), dep("9", "08:45", dir = 1, to = "N1", name = "基隆"),
            // 環島繞另一邊：Direction 0 但下一站和北上一樣 → 併回 Direction 0 的主線欄
            dep("10", "09:15", dir = 0, to = "N2", name = "新竹"))
        val next: Map<String, List<String>> = mapOf("S1" to listOf("A", "高雄"), "S2" to listOf("A", "嘉義"), "E1" to listOf("B", "菁桐"),
                                        "N1" to listOf("C", "基隆"), "N2" to listOf("C", "新竹"))
        val groups = TRAStationBoard.directionGroups(list, "S", 7 * 60, point = { points[it] }, headingNames = { next[it] ?: emptyList() })
        XCTAssertEqual(groups.count, 3)
        XCTAssertEqual(groups.map { it.destinations }, listOf(listOf("A", "高雄"), listOf("C", "基隆"), listOf("B", "菁桐")), "主線西左東右，支線在最右")
        XCTAssertEqual(groups[0].departures.map { it.trainNo }, listOf("1", "2", "3", "4", "10"))
        XCTAssertEqual(groups[2].departures.map { it.trainNo }, listOf("5", "6", "7"))
        XCTAssertEqual(groups[2].title, "往B・菁桐")

        // 支線班次太少（不到 3 班）就不另成一欄
        val few = list.filter { it.trainNo != "7" }
        XCTAssertEqual(TRAStationBoard.directionGroups(few, "S", 7 * 60, point = { points[it] }, headingNames = { next[it] ?: emptyList() }).count, 2)
    }

    @Test
    fun testTerminalStationHasOneColumnAndEmptyDirectionStays(): Unit = runBlocking {
        val list = listOf(dep("1", "08:00", dir = 1, to = "N1", name = "基隆"), dep("2", "06:00", dir = 0, to = "S1", name = "高雄"))
        val groups = TRAStationBoard.directionGroups(list, stationID = "S", nowMinute = 7 * 60, point = { points[it] })
        XCTAssertEqual(groups.count, 2)
        XCTAssertEqual(groups[0].title, "南下")
        XCTAssertTrue(groups[0].departures.isEmpty(), "這個方向今天已經沒車，欄位還在")
        val terminal = TRAStationBoard.directionGroups(listOf(list[0]), stationID = "S", nowMinute = 7 * 60, point = { points[it] })
        XCTAssertEqual(terminal.count, 1, "終點站只有一個方向")
    }

    @Test
    fun testTripLineCacheWaitsAfterFailure(): Unit = runBlocking {
        val cache = TRATripLineCache()
        val t0 = instant(1_000_000)
        val failed = cache.lines("2026-12-08", t0) { null }
        XCTAssertNil(failed)
        // 失敗後 10 分鐘內不再下載
        val soon = cache.lines("2026-12-08", t0.adding(60.0)) { mapOf("1" to "山線") }
        XCTAssertNil(soon, "剛失敗，不重抓")
        val cachedBefore = cache.cached("2026-12-08")
        XCTAssertNil(cachedBefore)
        val later = cache.lines("2026-12-08", t0.adding(11 * 60)) { mapOf("1" to "山線") }
        XCTAssertEqual(later, mapOf("1" to "山線"))
        val cached = cache.cached("2026-12-08")
        XCTAssertEqual(cached, mapOf("1" to "山線"))
        val otherDay = cache.cached("2026-12-09")
        XCTAssertNil(otherDay, "換日要重新下載")
    }

    @Test
    fun testDemoStagesYieldCompleteList(): Unit = runBlocking {
        val provider = DemoRailProvider(system = RailSystem.tra)
        val stages = mutableListOf<StationDepartureUpdate.Stage>()
        var last: List<StationDeparture> = emptyList()
        provider.stationDepartureStages(RailStation(id = "1000", name = "臺北")).collect { update ->
            stages.add(update.stage)
            last = update.departures
        }
        XCTAssertEqual(stages, listOf(StationDepartureUpdate.Stage.complete), "示範資料一次給完")
        XCTAssertFalse(last.isEmpty())
    }

    @Test
    fun testDemoBoardHasDeparturesBothWays(): Unit = runBlocking {
        val list = DemoRailProvider(system = RailSystem.tra).stationDepartures(RailStation(id = "1000", name = "臺北"))
        XCTAssertFalse(list.isEmpty())
        XCTAssertEqual((list.map { it.destinationName }).toSet(), listOf("高雄", "基隆"))
        XCTAssertEqual(list, TRAStationBoard.sorted(list))
    }

    @Test
    fun testSecondsUntilAndCountdownText(): Unit = runBlocking {
        val list = listOf(
            StationDeparture(trainNo = "1", typeName = "區間", departureTime = "08:10", destinationName = "基隆"),
            StationDeparture(trainNo = "2", typeName = "區間", departureTime = "08:10", destinationName = "基隆", delayMinutes = 3))
        val now = 8 * 3600 + 5 * 60 + 20   // 08:05:20
        XCTAssertEqual(TRAStationBoard.secondsUntil(list[0], nowSecond = now), 280)
        XCTAssertEqual(TRAStationBoard.secondsUntil(list[1], nowSecond = now), 460, "含誤點")
        XCTAssertEqual(TRAStationBoard.secondsUntil(list[0], nowSecond = 8 * 3600 + 11 * 60), 0, "已過")
        XCTAssertEqual(TRAStationBoard.countdownText(seconds = 280), "4分鐘後")
        XCTAssertEqual(TRAStationBoard.countdownText(seconds = 4530), "75分鐘後")
        XCTAssertEqual(TRAStationBoard.countdownText(seconds = 5), "0分鐘後")
    }

    @Test
    fun testCountdownStatus(): Unit = runBlocking {
        XCTAssertEqual(TRAStationBoard.Countdown.of(0).text, "即將發車")
        XCTAssertEqual(TRAStationBoard.Countdown.of(119).text, "即將發車")
        XCTAssertEqual(TRAStationBoard.Countdown.of(120).text, "進站中")
        XCTAssertEqual(TRAStationBoard.Countdown.of(179).text, "進站中")
        XCTAssertEqual(TRAStationBoard.Countdown.of(180).text, "3分鐘後")
        XCTAssertEqual(TRAStationBoard.Countdown.of(239).text, "3分鐘後")
        XCTAssertTrue(TRAStationBoard.Countdown.of(90).isStatus)
        XCTAssertFalse(TRAStationBoard.Countdown.of(300).isStatus)
    }
    @Test
    fun testTripLineMapFromTodayTrains(): Unit = runBlocking {
        val json = """{"TrainTimetables":[
  {"TrainInfo":{"TrainNo":"1153","TripLine":1},"StopTimes":[{"StationID":"1000"}]},
  {"TrainInfo":{"TrainNo":"2185","TripLine":"2"}},
  {"TrainInfo":{"TrainNo":"1152","TripLine":0}},
  {"TrainInfo":{"TrainNo":"408"}}
]}"""
        val list = HTTPClient.decode<TDXRailRaw.TRATrainLineList>( json.toByteArray())
        XCTAssertEqual(TDXRailMapper.tripLineMap(list.TrainTimetables ?: emptyList()), mapOf("1153" to "山線", "2185" to "海線"))
        XCTAssertEqual(TripLineTag.shortName("山線"), "山")
        XCTAssertEqual(TripLineTag.shortName("海線"), "海")
        XCTAssertNil(TripLineTag.shortName("成追線"))
    }
}
