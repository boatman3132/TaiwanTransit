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

class StationDirectionTests {

    fun route(name: String): BusRoute {
        return BusRoute(source = BusSource.tdx, providerID = "TPE${name}", name = name, departure = "甲", destination = "乙",
                 city = "Taipei", cityName = "臺北市", operatorName = "")
    }

    fun stop(name: String, dir: Int = 0, heading: Double? = null, next: String? = null, sign: GeoPoint? = null): StationRouteStop {
        return StationRouteStop(route = route(name), stopID = "${name}-${dir}", stopName = "站", direction = dir,
                         heading = heading, nextStopName = next, signLocation = sign)
    }

    @Test
    fun testCompassNames(): Unit = runBlocking {
        XCTAssertEqual(StationDirectionGrouping.compassName(0.0), "北")
        XCTAssertEqual(StationDirectionGrouping.compassName(359.0), "北")
        XCTAssertEqual(StationDirectionGrouping.compassName(88.0), "東")
        XCTAssertEqual(StationDirectionGrouping.compassName(135.0), "東南")
        XCTAssertEqual(StationDirectionGrouping.compassName(268.0), "西")
        XCTAssertEqual(StationDirectionGrouping.compassName(-45.0), "西北")
    }

    @Test
    fun testSplitsEastAndWestbound(): Unit = runBlocking {
        val stops = listOf(
            stop("307", dir = 0, heading = 85.0, next = "忠孝復興"),
            stop("307", dir = 1, heading = 268.0, next = "忠孝新生"),
            stop("262", dir = 0, heading = 95.0, next = "忠孝復興"),
            stop("232", dir = 1, heading = 80.0, next = "忠孝復興"),
            stop("670", dir = 0, heading = 275.0, next = "忠孝新生"))
        val groups = StationDirectionGrouping.group(stops)
        XCTAssertEqual(groups.map { it.title }, listOf("往東", "往西"))
        XCTAssertEqual((groups[0].stops.map { it.route.name }).toSet(), listOf("307", "262", "232"))
        XCTAssertEqual((groups[1].stops.map { it.route.name }).toSet(), listOf("307", "670"))
        XCTAssertEqual(groups[0].nextStopName, "忠孝復興")
        XCTAssertEqual(groups[1].nextStopName, "忠孝新生")
        // 同一條路線的去、返程分在不同方向
        XCTAssertEqual(groups[0].stops.firstOrNull { it.route.name == "307" }?.direction, 0)
        XCTAssertEqual(groups[1].stops.firstOrNull { it.route.name == "307" }?.direction, 1)
    }

    @Test
    fun testHeadingsAcrossNorthBoundaryStayTogether(): Unit = runBlocking {
        val groups = StationDirectionGrouping.group(listOf(stop("1", heading = 350.0), stop("2", heading = 10.0),
                                                     stop("3", heading = 175.0)))
        XCTAssertEqual(groups.map { it.title }, listOf("往北", "往南"))
        XCTAssertEqual(groups[0].stops.count, 2)
    }

    @Test
    fun testSingleDirectionIsNotSplit(): Unit = runBlocking {
        val groups = StationDirectionGrouping.group(listOf(stop("1", heading = 90.0), stop("2", heading = 100.0)))
        XCTAssertEqual(groups.count, 1)
        XCTAssertEqual(groups[0].stops.count, 2)
    }

    @Test
    fun testFallsBackToSignSideWithoutHeadings(): Unit = runBlocking {
        val north = GeoPoint(lat = 25.04640, lon = 121.5175)
        val south = GeoPoint(lat = 25.04610, lon = 121.5175)
        val groups = StationDirectionGrouping.group(listOf(stop("1", sign = north), stop("2", sign = south),
                                                     stop("3", sign = north)))
        XCTAssertEqual(groups.map { it.title }, listOf("北側站牌", "南側站牌"))
        XCTAssertNil(groups[0].bearing, "依站牌位置分組不知道行進方向，不畫箭頭")
        XCTAssertEqual(groups[0].stops.count, 2)
    }

    @Test
    fun testTravelInfoUsesNextStop(): Unit = runBlocking {
        val stops = listOf(
            BusStop(id = "a", name = "A", location = GeoPoint(lat = 25.0, lon = 121.50), sequence = 1),
            BusStop(id = "b", name = "B", location = GeoPoint(lat = 25.0, lon = 121.51), sequence = 2),
            BusStop(id = "c", name = "C", location = GeoPoint(lat = 25.0, lon = 121.52), sequence = 3))
        val mid = StationDirectionGrouping.travelInfo(stops, 1)
        XCTAssertEqual(mid.heading ?: -1, 90, 1)
        XCTAssertEqual(mid.next, "C")
        val last = StationDirectionGrouping.travelInfo(stops, 2)
        XCTAssertEqual(last.heading ?: -1, 90, 1)
        XCTAssertNil(last.next)
    }

    /// 真實資料：307 去、返程經過同一站位時，應分在不同方向
    @Test
    fun testRealDataSplits307Directions(): Unit = runBlocking {
        val data = TPParser.buildStatic(routeData = Fixture.data("tp_route.json"),
                                            stopData = Fixture.data("tp_stop.json"),
                                            locationData = Fixture.data("tp_location.json"))
        val go = XCTUnwrap(data.stopsByRoute[16111]?.get(0))
        val back = (XCTUnwrap(data.stopsByRoute[16111]?.get(1)).map { it.name }).toSet()
        var checked = 0
        for (s in go.drop(3).dropLast(3)) { if (!(back.contains(s.name))) continue;
            val stations = TaipeiOpenDataProvider.nearby(point = s.location, radius = 150.0, data = data)
            val station = stations.firstOrNull { it.name == s.name } ?: continue

            val mine = station.stops.filter { it.route.providerID == "16111" }
            if (!((mine.map { it.direction }).toSet() == setOf(0, 1))) { continue }

            XCTAssertTrue(station.stops.all { it.heading != null || it.signLocation != null })
            val groups = StationDirectionGrouping.group(station.stops)
            val g0 = groups.firstOrNull { it.stops.any { it.route.providerID == "16111" && it.direction == 0 } }
            val g1 = groups.firstOrNull { it.stops.any { it.route.providerID == "16111" && it.direction == 1 } }
            XCTAssertNotEqual(g0?.id, g1?.id, "${s.name}：307 去返程應分開，groups=${groups.map { it.title }}")
            checked += 1
            if (checked >= 5) { break }
        }
        XCTAssertGreaterThan(checked, 0)
    }

    @Test
    fun testSameDirectionSplitByNextStop(): Unit = runBlocking {
        fun stop(id: String, next: String?): StationRouteStop {
            return StationRouteStop(route = BusRoute(source = BusSource.tdx, providerID = id, name = id, departure = "", destination = "", city = "Taipei", cityName = "", operatorName = ""),
                             stopID = id, stopName = "士林國中", direction = 0, heading = 90.0, nextStopName = next)
        }
        val stops = listOf(stop("1", next = "士林"), stop("2", next = "捷運士林站(中正)"), stop("3", next = "捷運士林站(中正)"),
                     stop("4", next = null), stop("5", next = " 士林 "))
        val groups = StationDirectionGrouping.byNextStop(stops)
        // 路線多的排前面（兩個並列時依名稱），下一站不明放最後；前後空白不影響
        XCTAssertEqual(groups.map { it.nextStopName }, listOf("士林", "捷運士林站(中正)", null))
        XCTAssertEqual(groups.map { it.stops.map { it.stopID } }, listOf(listOf("1", "5"), listOf("2", "3"), listOf("4")))
    }
}
