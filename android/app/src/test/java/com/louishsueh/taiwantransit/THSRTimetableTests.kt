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
import kotlin.math.*

class THSRTimetableTests {
    fun ids(names: List<String>): List<String> {
        return names.map { n -> THSRLine.stations.firstOrNull { it.name == n }!!.id }
    }

    /// 以使用者提供的實際班次截圖驗證車種判斷
    @Test
    fun testTrainKindMatchesRealTrains(): Unit = runBlocking {
        XCTAssertEqual(THSRLine.classify(stopIDs = ids(listOf("左營", "台南", "台中", "板橋", "台北", "南港"))), THSRTrainKind.express)       // 1230 直
        XCTAssertEqual(THSRLine.classify(stopIDs = ids(listOf("左營", "台南", "嘉義", "台中", "新竹", "桃園", "板橋", "台北", "南港"))), THSRTrainKind.semiExpress) // 642 跳
        XCTAssertEqual(THSRLine.classify(stopIDs = ids(listOf("南港", "台北", "板橋", "桃園", "新竹", "苗栗", "台中", "彰化", "雲林", "嘉義", "台南", "左營"))), THSRTrainKind.allStop) // 837 站
        XCTAssertEqual(THSRLine.classify(stopIDs = ids(listOf("台中", "苗栗", "新竹", "桃園", "板橋", "台北", "南港"))), THSRTrainKind.allStop) // 1538 站
        XCTAssertEqual(THSRLine.classify(stopIDs = ids(listOf("南港", "台北", "板橋", "桃園", "新竹", "台中", "嘉義", "台南", "左營"))), THSRTrainKind.semiExpress) // 655 跳
        XCTAssertEqual(THSRLine.classify(stopIDs = ids(listOf("南港", "台北", "板橋", "台中", "左營"))), THSRTrainKind.express) // 141 直
        XCTAssertEqual(THSRTrainKind.express.badge, "直")
        XCTAssertEqual(THSRTrainKind.semiExpress.badge, "跳")
        XCTAssertEqual(THSRTrainKind.allStop.badge, "站")
    }

    @Test
    fun testSegmentFollowsDirection(): Unit = runBlocking {
        XCTAssertEqual(THSRLine.segment("1040", "1000").map(THSRLine::name), listOf("台中", "苗栗", "新竹", "桃園", "板橋", "台北"))
        XCTAssertEqual(THSRLine.segment("0990", "1010").count, 3)
    }

    @Test
    fun testTDXDailyTimetableMapping(): Unit = runBlocking {
        val json = """[{"TrainDate":"2026-11-29","DailyTrainInfo":{"TrainNo":"0642","Direction":1,"StartingStationID":"1070","EndingStationID":"0990"},
  "StopTimes":[{"StopSequence":1,"StationID":"1070","StationName":{"Zh_tw":"左營"},"DepartureTime":"13:40"},
               {"StopSequence":2,"StationID":"1060","ArrivalTime":"13:52","DepartureTime":"13:53"},
               {"StopSequence":3,"StationID":"1000","ArrivalTime":"15:01","DepartureTime":"15:02"},
               {"StopSequence":4,"StationID":"0990","ArrivalTime":"15:09"}]},
 {"DailyTrainInfo":{"TrainNo":"0837","Direction":0},
  "StopTimes":[{"StopSequence":2,"StationID":"1000","ArrivalTime":"15:10","DepartureTime":"15:11"},
               {"StopSequence":1,"StationID":"0990","ArrivalTime":"15:03","DepartureTime":"15:03"},
               {"StopSequence":3,"StationID":"1010","ArrivalTime":"15:18","DepartureTime":"15:19"}]},
 {"DailyTrainInfo":{"TrainNo":"9999"},"StopTimes":[{"StationID":"1000"}]}]"""
        val raw = HTTPClient.decode<List<TDXTHSRRaw.DailyTimetable>>( json.toByteArray())
        val trains = TDXTHSRMapper.trains(raw)
        XCTAssertEqual(trains.count, 2) // 只有一站的資料略過
        val north = trains[0]
        XCTAssertFalse(north.isSouthbound)
        XCTAssertEqual(north.originName, "左營")
        XCTAssertEqual(north.destinationName, "南港")
        XCTAssertNil(north.stops.firstOrNull()?.arrival)
        XCTAssertNil(north.stops.lastOrNull()?.departure)
        XCTAssertEqual(north.stop("1000")?.departure, "15:02")
        // 依站序排序；起站到站時間移除
        val south = trains[1]
        XCTAssertEqual(south.stops.map { it.stationID }, listOf("0990", "1000", "1010"))
        XCTAssertNil(south.stops.firstOrNull()?.arrival)
        XCTAssertEqual(south.stops.firstOrNull()?.departure, "15:03")
    }

    @Test
    fun testBoardInterleavesBothDirectionsAndMarksTerminating(): Unit = runBlocking {
        val trains = DemoTHSRTimetableProvider.generate()
        val taipei = THSRBoard.entries("1000", trains)
        XCTAssertTrue(taipei.any { it.train.isSouthbound })
        XCTAssertTrue(taipei.any { !it.train.isSouthbound })
        val minutes = taipei.mapNotNull { Fmt.minutesOfDay(it.time) }
        XCTAssertEqual(minutes, minutes.sorted())
        XCTAssertFalse(taipei.any { it.isTerminating })
        // 南港：北上列車在此終點
        val nangang = THSRBoard.entries("0990", trains)
        XCTAssertTrue(nangang.filter { !it.train.isSouthbound }.all { it.isTerminating })
        XCTAssertTrue(nangang.filter { it.train.isSouthbound }.all { !it.isTerminating })
    }

    @Test
    fun testDemoTimetableIsConsistent(): Unit = runBlocking {
        val trains = DemoTHSRTimetableProvider.generate()
        XCTAssertGreaterThan(trains.count, 100)
        XCTAssertEqual((trains.map { it.trainNo }).toSet().count, trains.count, "車次重複")
        XCTAssertEqual((trains.map { it.kind }).toSet(), listOf(THSRTrainKind.express, THSRTrainKind.semiExpress, THSRTrainKind.allStop))
        for (t in trains) {
            // 南下奇數、北上偶數
            XCTAssertEqual(((t.trainNo).toInt() ?: 0) % 2 == 1, t.isSouthbound, t.trainNo)
            // 時間沿行駛方向遞增
            val times = t.stops.flatMap { listOf(it.arrival, it.departure).mapNotNull { it } }.mapNotNull(Fmt::minutesOfDay)
            XCTAssertEqual(times, times.sorted(), t.trainNo)
            // 停靠順序符合方向
            val idx = t.stops.mapNotNull { THSRLine.index(it.stationID) }
            XCTAssertEqual(idx, if (t.isSouthbound) idx.sorted() else idx.sortedDescending(), t.trainNo)
        }
    }

    @Test
    fun testNearestStation(): Unit = runBlocking {
        XCTAssertEqual(THSRLine.nearest(GeoPoint(lat = 24.14, lon = 120.68)).name, "台中")
        XCTAssertEqual(THSRLine.nearest(GeoPoint.taipeiMainStation).name, "台北")
    }
}
