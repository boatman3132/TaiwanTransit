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

/// 以真實臺北市開放資料（307 路線子集）驗證解析邏輯。
class TaipeiOpenDataTests {
    fun loadStatic(): TPStaticData {
        return TPParser.buildStatic(routeData = Fixture.data("tp_route.json"),
                                 stopData = Fixture.data("tp_stop.json"),
                                 locationData = Fixture.data("tp_location.json"))
    }

    @Test
    fun testStaticDataBuild(): Unit = runBlocking {
        val data = loadStatic()
        val route = XCTUnwrap(data.routes[16111])
        XCTAssertEqual(route.name, "307")
        XCTAssertEqual(route.departure, "板橋")
        XCTAssertEqual(route.destination, "撫遠街")
        XCTAssertEqual(route.source, BusSource.taipeiOpenData)
        XCTAssertTrue(route.details.any { it.title == "營運業者" })
        // 兩個方向，站序遞增
        val dirs = XCTUnwrap(data.stopsByRoute[16111])
        XCTAssertEqual((dirs.keys).toSet(), listOf(0, 1))
        for ((_, stops) in dirs) {
            XCTAssertGreaterThan(stops.count, 30)
            XCTAssertEqual(stops.map { it.sequence }, stops.map { it.sequence }.sorted())
            XCTAssertTrue(stops.all { it.location.isValid })
        }
        // 車輛 RouteID 可能是 pathAttributeId
        XCTAssertEqual(data.routeIDForVehicle(157462), 16111)
        XCTAssertEqual(data.routeIDForVehicle(16111), 16111)
        XCTAssertNil(data.routeIDForVehicle(1))
    }

    @Test
    fun testEstimatesParsing(): Unit = runBlocking {
        val map = TPParser.parseEstimates(Fixture.data("tp_estimate.json"))
        val route = XCTUnwrap(map[16111])
        XCTAssertFalse(route.isEmpty())
        XCTAssertEqual(TPParser.estimateState("143"), ArrivalState.Seconds(143))
        XCTAssertEqual(TPParser.estimateState("-1"), ArrivalState.NotDeparted(null))
        XCTAssertEqual(TPParser.estimateState("-2"), ArrivalState.NoStop)
        XCTAssertEqual(TPParser.estimateState("-3"), ArrivalState.LastBusPassed)
        XCTAssertEqual(TPParser.estimateState("-4"), ArrivalState.NotOperating)
        XCTAssertEqual(TPParser.estimateState("x"), ArrivalState.Unknown)
    }

    @Test
    fun testVehicles(): Unit = runBlocking {
        val data = loadStatic()
        val buses = HTTPClient.decode<TPRaw.Envelope<TPRaw.Bus>>( Fixture.data("tp_bus.json")).BusInfo
        val events = HTTPClient.decode<TPRaw.Envelope<TPRaw.BusEvent>>( Fixture.data("tp_event.json")).BusInfo
        val vehicles = TaipeiOpenDataProvider.vehicles(16111, data, buses, events)
        XCTAssertFalse(vehicles.isEmpty())
        // 每台車都能對應到該路線上的站牌
        val allStopIDs = (data.stopsByRoute[16111]!!.values.flatMap { it.map { it.id } }).toSet()
        for (v in vehicles) {
            val sid = XCTUnwrap(v.stopID, "車輛 ${v.plate} 沒有對應站牌")
            XCTAssertTrue(allStopIDs.contains(sid), "${v.plate} 的站牌 ${sid} 不在路線上")
        }
        XCTAssertTrue(vehicles.any { it.isAtStop })
        XCTAssertTrue(vehicles.any { it.stopTime != null }, "混合預估需要進出站時間")
    }

    @Test
    fun testNearbyStations(): Unit = runBlocking {
        val data = loadStatic()
        // 以 307 路線上任一站為中心
        val anyStop = XCTUnwrap(data.stopsByRoute[16111]?.get(0)?.get(10))
        val stations = TaipeiOpenDataProvider.nearby(point = anyStop.location, radius = 300.0, data = data)
        XCTAssertFalse(stations.isEmpty())
        XCTAssertEqual(stations.map { it.distance }, stations.map { it.distance }.sorted())
        val first = XCTUnwrap(stations.firstOrNull())
        XCTAssertLessThan(first.distance, 50)
        XCTAssertTrue(first.stops.any { it.route.name == "307" })
    }

    @Test
    fun testYouBikeMapping(): Unit = runBlocking {
        val raw = HTTPClient.decode<List<YouBikeRaw.Station>>( Fixture.data("youbike.json"))
        val center = GeoPoint(lat = 25.02605, lon = 121.5436)
        val stations = TaipeiYouBikeProvider.map(raw, center, 2000.0)
        val first = XCTUnwrap(stations.firstOrNull())
        XCTAssertEqual(first.name, "捷運科技大樓站")
        XCTAssertLessThan(first.distance, 5)
        XCTAssertNotNil(first.capacity)
    }
}
