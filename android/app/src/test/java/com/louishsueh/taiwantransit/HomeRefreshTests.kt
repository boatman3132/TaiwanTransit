package com.louishsueh.taiwantransit

import com.louishsueh.taiwantransit.core.*
import com.louishsueh.taiwantransit.feature.bike.*
import com.louishsueh.taiwantransit.feature.bike.navigation.*
import com.louishsueh.taiwantransit.feature.home.*
import com.louishsueh.taiwantransit.feature.metro.*
import com.louishsueh.taiwantransit.feature.metro.trains.*
import com.louishsueh.taiwantransit.feature.nearby.*
import com.louishsueh.taiwantransit.feature.rail.*
import com.louishsueh.taiwantransit.feature.route.*
import com.louishsueh.taiwantransit.feature.search.*
import com.louishsueh.taiwantransit.feature.settings.*
import com.louishsueh.taiwantransit.feature.station.*
import com.louishsueh.taiwantransit.feature.transitmap.*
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
import com.louishsueh.taiwantransit.ui.components.*
import com.louishsueh.taiwantransit.ui.map.*
import com.louishsueh.taiwantransit.util.*
import com.louishsueh.taiwantransit.widget.*
import kotlinx.coroutines.*
import org.junit.*
import kotlin.math.*

/// 公車路線動態：定位到使用者附近最近的站牌。
class NearestBusStopTests {
    fun stop(id: String, lat: Double, lon: Double): BusStop {
        return BusStop(id = id, name = id, location = GeoPoint(lat = lat, lon = lon), sequence = 0, stationID = null)
    }

    @Test
    fun testPicksNearestStopWithinRange(): Unit = runBlocking {
        val dir = RouteDirection(direction = 0, headsign = "往故宮", stops = listOf(
            stop("A", 25.060, 121.490), stop("B", 25.090, 121.520), stop("C", 25.100, 121.548)), shape = emptyList())
        val user = GeoPoint(lat = 25.0905, lon = 121.5195)
        XCTAssertEqual(RouteDetailViewModel.nearestStop(dir, user)?.id, "B")
    }

    @Test
    fun testFarAwayUserGetsNoStop(): Unit = runBlocking {
        val dir = RouteDirection(direction = 0, headsign = "", stops = listOf(stop("A", 25.060, 121.490)), shape = emptyList())
        XCTAssertNil(RouteDetailViewModel.nearestStop(dir, GeoPoint(lat = 22.63, lon = 120.30)), "人在高雄時不定位")
    }
}

/// 公車路線動態：換方向時維持已定位的站（換成對向的同一站）。
class DirectionSwitchFocusTests {
    fun stop(id: String, name: String, lat: Double, lon: Double): BusStop {
        return BusStop(id = id, name = name, location = GeoPoint(lat = lat, lon = lon), sequence = 0, stationID = null)
    }

    val outbound = RouteDirection(direction = 0, headsign = "往撫遠街", stops = listOf(
        BusStop(id = "o1", name = "新月橋", location = GeoPoint(lat = 25.0200, lon = 121.4600), sequence = 1, stationID = null),
        BusStop(id = "o2", name = "板橋國中", location = GeoPoint(lat = 25.0250, lon = 121.4650), sequence = 2, stationID = null),
        BusStop(id = "o3", name = "港尾", location = GeoPoint(lat = 25.0300, lon = 121.4700), sequence = 3, stationID = null)), shape = emptyList())

    val inbound = RouteDirection(direction = 1, headsign = "往板橋", stops = listOf(
        BusStop(id = "i1", name = "港尾", location = GeoPoint(lat = 25.0301, lon = 121.4702), sequence = 1, stationID = null),
        BusStop(id = "i2", name = "板橋國中(對面)", location = GeoPoint(lat = 25.0251, lon = 121.4652), sequence = 2, stationID = null),
        BusStop(id = "i3", name = "新月橋", location = GeoPoint(lat = 25.0201, lon = 121.4601), sequence = 3, stationID = null)), shape = emptyList())

    @Test
    fun testSameNameStopIsTheCounterpart(): Unit = runBlocking {
        XCTAssertEqual(RouteDetailViewModel.counterpart(outbound.stops[0], inbound)?.id, "i3")
        XCTAssertEqual(RouteDetailViewModel.counterpart(outbound.stops[2], inbound)?.id, "i1")
    }

    @Test
    fun testNearbyStopWhenNameDiffers(): Unit = runBlocking {
        XCTAssertEqual(RouteDetailViewModel.counterpart(outbound.stops[1], inbound)?.id, "i2", "名稱不同時找附近的對向站")
    }

    @Test
    fun testSameStationIDWins(): Unit = runBlocking {
        val a = BusStop(id = "a", name = "甲", location = GeoPoint(lat = 25.0, lon = 121.5), sequence = 1, stationID = "S1")
        val dir = RouteDirection(direction = 1, headsign = "", stops = listOf(
            BusStop(id = "x", name = "甲", location = GeoPoint(lat = 25.1, lon = 121.6), sequence = 1, stationID = "S9"),
            BusStop(id = "y", name = "乙", location = GeoPoint(lat = 25.0, lon = 121.5), sequence = 2, stationID = "S1")), shape = emptyList())
        XCTAssertEqual(RouteDetailViewModel.counterpart(a, dir)?.id, "y")
    }

    @Test
    fun testNoCounterpartFarAway(): Unit = runBlocking {
        val far = stop("f", "不存在的站", 25.20, 121.60)
        XCTAssertNil(RouteDetailViewModel.counterpart(far, inbound))
    }

    @Test
    fun testSwitchingDirectionKeepsTheSelectedStop(): Unit = runBlocking {
        val route = BusRoute(source = BusSource.taipeiOpenData, providerID = "307", name = "307", departure = "板橋", destination = "撫遠街",
                             city = "Taipei", cityName = "臺北市", operatorName = "")
        val model = RouteDetailViewModel(route, null, null)
        model.detail = RouteDetail(route = route, directions = listOf(outbound, inbound))
        model.focusStopID = "o1"

        model.selectDirection(1, userLocation = null)
        XCTAssertEqual(model.directionIndex, 1)
        XCTAssertEqual(model.focusStopID, "i3", "換到返程後仍定位在新月橋")

        model.switchDirection(userLocation = null)
        XCTAssertEqual(model.directionIndex, 0)
        XCTAssertEqual(model.focusStopID, "o1", "換回去程後回到原本的新月橋")
    }

    @Test
    fun testSwitchingWithoutSelectionUsesNearestStopToUser(): Unit = runBlocking {
        val route = BusRoute(source = BusSource.taipeiOpenData, providerID = "307", name = "307", departure = "板橋", destination = "撫遠街",
                             city = "Taipei", cityName = "臺北市", operatorName = "")
        val model = RouteDetailViewModel(route, null, null)
        model.detail = RouteDetail(route = route, directions = listOf(outbound, inbound))

        model.selectDirection(1, userLocation = GeoPoint(lat = 25.0302, lon = 121.4703))
        XCTAssertEqual(model.focusStopID, "i1")
    }
}

/// 地圖上的公車：指針尖端的行駛方向。
class BusTravelBearingTests {
    fun stop(id: String, lat: Double, lon: Double): BusStop {
        return BusStop(id = id, name = id, location = GeoPoint(lat = lat, lon = lon), sequence = 0, stationID = null)
    }

    @Test
    fun testGeoBearing(): Unit = runBlocking {
        val o = GeoPoint(lat = 25.0, lon = 121.5)
        XCTAssertEqual(o.bearing(to = GeoPoint(lat = 25.01, lon = 121.5)), 0, 0.5, "往北")
        XCTAssertEqual(o.bearing(to = GeoPoint(lat = 25.0, lon = 121.51)), 90, 0.5, "往東")
        XCTAssertEqual(o.bearing(to = GeoPoint(lat = 24.99, lon = 121.5)), 180, 0.5, "往南")
        XCTAssertEqual(o.bearing(to = GeoPoint(lat = 25.0, lon = 121.49)), 270, 0.5, "往西")
    }

    /// 往東走、到中間轉往北的路線
    val stops = listOf(
        BusStop(id = "A", name = "A", location = GeoPoint(lat = 25.000, lon = 121.500), sequence = 1, stationID = null),
        BusStop(id = "B", name = "B", location = GeoPoint(lat = 25.000, lon = 121.505), sequence = 2, stationID = null),
        BusStop(id = "C", name = "C", location = GeoPoint(lat = 25.000, lon = 121.510), sequence = 3, stationID = null),
        BusStop(id = "D", name = "D", location = GeoPoint(lat = 25.005, lon = 121.510), sequence = 4, stationID = null),
        BusStop(id = "E", name = "E", location = GeoPoint(lat = 25.010, lon = 121.510), sequence = 5, stationID = null))
    val shape = listOf(GeoPoint(lat = 25.000, lon = 121.500), GeoPoint(lat = 25.000, lon = 121.510), GeoPoint(lat = 25.010, lon = 121.510))

    @Test
    fun testBearingFollowsRouteShape(): Unit = runBlocking {
        val dir = RouteDirection(direction = 0, headsign = "", stops = stops, shape = shape)
        val path = RouteDetailViewModel.orientedPath(dir)
        val east = RouteDetailViewModel.travelBearing(GeoPoint(lat = 25.0001, lon = 121.503), null, null,
                                                      path, stops)
        XCTAssertEqual(east ?: -1.0, 90, 1, "東西向那段要朝東")
        val north = RouteDetailViewModel.travelBearing(GeoPoint(lat = 25.006, lon = 121.5101), null, null,
                                                       path, stops)
        XCTAssertEqual(north ?: -1.0, 0, 1, "轉彎後那段要朝北")
    }

    @Test
    fun testReversedShapeIsOrientedByStops(): Unit = runBlocking {
        // TDX 線型點序和行駛方向相反時，要倒過來
        val dir = RouteDirection(direction = 0, headsign = "", stops = stops, shape = shape.reversed())
        val path = RouteDetailViewModel.orientedPath(dir)
        XCTAssertEqual(path.firstOrNull(), shape.firstOrNull())
        val east = RouteDetailViewModel.travelBearing(GeoPoint(lat = 25.0001, lon = 121.503), null, null,
                                                      path, stops)
        XCTAssertEqual(east ?: -1.0, 90, 1)
    }

    @Test
    fun testFallsBackToNextStopThenHeading(): Unit = runBlocking {
        // 離線型太遠（或沒有線型）：改用公車所在站往下一站的方向
        val far = GeoPoint(lat = 25.05, lon = 121.55)
        val byStop = RouteDetailViewModel.travelBearing(far, "C", 200.0, shape, stops)
        XCTAssertEqual(byStop ?: -1.0, 0, 1, "C → D 朝北")
        val byHeading = RouteDetailViewModel.travelBearing(far, null, 200.0, emptyList(), stops)
        XCTAssertEqual(byHeading, 200, "最後才用車機方位角")
    }
}
