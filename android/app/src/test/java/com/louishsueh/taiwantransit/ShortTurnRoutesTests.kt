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

class ShortTurnRoutesTests {
    fun route(name: String, id: String? = null, city: String = "Taipei", source: BusSource = BusSource.tdx): BusRoute {
        return BusRoute(source = source, providerID = id ?: "TPE${name}", name = name, departure = "", destination = "",
                 city = city, cityName = "", operatorName = "")
    }

    fun stop(id: String, name: String, lat: Double, station: String? = null): BusStop {
        return BusStop(id = id, name = name, location = GeoPoint(lat = lat, lon = 121.5), sequence = 0, stationID = station)
    }

    @Test
    fun testCollapseHidesShortTurnWhenMainLineListed(): Unit = runBlocking {
        val list = listOf(route("紅7"), route("紅7區"), route("紅70"), route("紅25區"))
        XCTAssertEqual(ShortTurnRoutes.collapse(list).map { it.name }, listOf("紅7", "紅70", "紅25區"),
                       "主線在結果裡才隱藏區間車；只有區間車時照常顯示")
    }

    @Test
    fun testCollapseKeepsNamesThatOnlyEndWithDistrict(): Unit = runBlocking {
        // 「…園區」不是區間車：沒有「五股-內湖科技園」這條主線
        val list = listOf(route("五股-內湖科技園區"), route("307"))
        XCTAssertEqual(ShortTurnRoutes.collapse(list).count, 2)
    }

    @Test
    fun testCollapseRequiresSameCity(): Unit = runBlocking {
        val list = listOf(route("綠1", city = "Taipei"), route("綠1區", city = "NewTaipei"))
        XCTAssertEqual(ShortTurnRoutes.collapse(list).count, 2)
    }

    @Test
    fun testFindShortTurnRoute(): Unit = runBlocking {
        val main = route("紅7")
        val list = listOf(route("紅7"), route("紅70"), route("紅7區", city = "NewTaipei"), route("紅7區", id = "TPE11202"))
        XCTAssertEqual(ShortTurnRoutes.shortTurn(main, list)?.providerID, "TPE11202")
        XCTAssertNil(ShortTurnRoutes.shortTurn(route("307"), list))
    }

    /// 紅7 去程往社子、紅7區 去程往劍潭：要用站序找出方向一致的那一個。
    @Test
    fun testDirectionMatchUsesStopOrderNotDirectionNumber(): Unit = runBlocking {
        val mainOut = RouteDirection(direction = 0, headsign = "往社子", stops = listOf(
            stop("m1", "捷運劍潭站", lat = 25.084),
            stop("m2", "士林國小", lat = 25.088),
            stop("m3", "葫蘆國小", lat = 25.092),
            stop("m4", "社子", lat = 25.096)), shape = emptyList())
        // 區間車兩個方向的站名相同（對向同名站），只有順序不同
        val subToJiantan = RouteDirection(direction = 0, headsign = "往捷運劍潭站", stops = listOf(
            stop("s1", "葫蘆國小", lat = 25.0921),
            stop("s2", "士林國小", lat = 25.0881),
            stop("s3", "捷運劍潭站", lat = 25.0841)), shape = emptyList())
        val subToShezi = RouteDirection(direction = 1, headsign = "往社子", stops = listOf(
            stop("t1", "捷運劍潭站", lat = 25.0839),
            stop("t2", "士林國小", lat = 25.0879),
            stop("t3", "葫蘆國小", lat = 25.0919)), shape = emptyList())
        val m = ShortTurnRoutes.match(mainOut, listOf(subToJiantan, subToShezi))
        XCTAssertEqual(m?.direction, 1)
        XCTAssertEqual(m?.stops, mapOf("m1" to "t1", "m2" to "t2", "m3" to "t3"), "社子站區間車沒停")
    }

    @Test
    fun testSameNameFarAwayIsNotSameStop(): Unit = runBlocking {
        val a = stop("a", "市政府", lat = 25.04)
        val b = stop("b", "市政府", lat = 25.10)
        XCTAssertFalse(ShortTurnRoutes.isSameStop(a, b))
        val c = stop("c", "不同名", lat = 25.04, station = "123")
        val d = stop("d", "改名了", lat = 25.04, station = "123")
        XCTAssertTrue(ShortTurnRoutes.isSameStop(c, d), "同站位代碼就算同一站")
    }

    @Test
    fun testLinkMapsVehiclesToMainLine(): Unit = runBlocking {
        val main = RouteDetail(route = route("紅7"), directions = listOf(
            RouteDirection(direction = 0, headsign = "往社子", stops = listOf(
                stop("m1", "A", lat = 25.00), stop("m2", "B", lat = 25.01), stop("m3", "C", lat = 25.02)), shape = emptyList())))
        val sub = RouteDetail(route = route("紅7區"), directions = listOf(
            RouteDirection(direction = 1, headsign = "往C", stops = listOf(
                stop("s1", "A", lat = 25.00), stop("s2", "B", lat = 25.01)), shape = emptyList()),
            RouteDirection(direction = 0, headsign = "往A", stops = listOf(
                stop("r1", "B", lat = 25.0101), stop("r2", "A", lat = 25.0001)), shape = emptyList())))
        val link = XCTUnwrap(ShortTurnLink.create(sub.route, main, sub))
        XCTAssertEqual(link.shortTurnStopID(direction = 0, mainStopID = "m2"), "s2")
        XCTAssertNil(link.shortTurnStopID(direction = 0, mainStopID = "m3"))

        val buses = listOf(
            BusVehicle(plate = "AAA", direction = 1, location = null, stopID = "s1", isAtStop = true, isAccessible = false, heading = null),
            BusVehicle(plate = "BBB", direction = 0, location = null, stopID = "r1", isAtStop = true, isAccessible = false, heading = null))
        val mapped = link.mainLineVehicles(buses)
        XCTAssertEqual(mapped.map { it.plate }, listOf("AAA"), "方向對不上主線的區間車略過")
        XCTAssertEqual(mapped.firstOrNull()?.direction, 0)
        XCTAssertEqual(mapped.firstOrNull()?.stopID, "m1")
    }

    @Test
    fun testNoLinkWhenNothingMatches(): Unit = runBlocking {
        val main = RouteDetail(route = route("1"), directions = listOf(
            RouteDirection(direction = 0, headsign = "", stops = listOf(stop("m1", "A", lat = 25.0), stop("m2", "B", lat = 25.01)), shape = emptyList())))
        val sub = RouteDetail(route = route("1區"), directions = listOf(
            RouteDirection(direction = 0, headsign = "", stops = listOf(stop("s1", "X", lat = 24.0), stop("s2", "Y", lat = 24.01)), shape = emptyList())))
        XCTAssertNil(ShortTurnLink.create(sub.route, main, sub))
    }

    // MARK: - 收藏時同站一起加入

    fun stationStop(r: BusRoute, id: String, direction: Int, heading: Double?, next: String?): StationRouteStop {
        return StationRouteStop(route = r, stopID = id, stopName = "士林國小", direction = direction, heading = heading,
                         nextStopName = next, signLocation = GeoPoint(lat = 25.09, lon = 121.52))
    }

    @Test
    fun testStationCompanionPicksSameTravelDirection(): Unit = runBlocking {
        val main = route("紅7")
val sub = route("紅7區", id = "TPE11202")
        val mainOut = stationStop(main, "a", direction = 0, heading = 10.0, next = "葫蘆國小")
        val subSame = stationStop(sub, "b", direction = 1, heading = 15.0, next = "葫蘆國小")
        val subOpposite = stationStop(sub, "c", direction = 0, heading = 190.0, next = "捷運劍潭站")
        val other = stationStop(route("紅70"), "d", direction = 0, heading = 10.0, next = "葫蘆國小")
        val all = listOf(mainOut, subSame, subOpposite, other)
        XCTAssertEqual(ShortTurnRoutes.companion(mainOut, all)?.id, subSame.id)
        XCTAssertEqual(ShortTurnRoutes.companion(subSame, all)?.id, mainOut.id, "從區間車收藏也會帶上主線")
        XCTAssertNil(ShortTurnRoutes.companion(other, all))
    }

    @Test
    fun testStationCompanionWithoutHeadingUsesNextStop(): Unit = runBlocking {
        val main = route("紅7")
val sub = route("紅7區", id = "TPE11202")
        val m = stationStop(main, "a", direction = 0, heading = null, next = "葫蘆國小")
        val wrong = stationStop(sub, "c", direction = 0, heading = null, next = "捷運劍潭站")
        val right = stationStop(sub, "b", direction = 1, heading = null, next = "葫蘆國小")
        XCTAssertEqual(ShortTurnRoutes.companion(m, listOf(m, wrong, right))?.id, right.id)
    }

    @Test
    fun testLinkShortTurnStopForFavorites(): Unit = runBlocking {
        val main = RouteDetail(route = route("紅7"), directions = listOf(
            RouteDirection(direction = 0, headsign = "", stops = listOf(
                stop("m1", "A", lat = 25.00), stop("m2", "B", lat = 25.01)), shape = emptyList())))
        val sub = RouteDetail(route = route("紅7區"), directions = listOf(
            RouteDirection(direction = 1, headsign = "", stops = listOf(
                stop("s1", "A", lat = 25.0001), stop("s2", "B", lat = 25.0101)), shape = emptyList())))
        val link = XCTUnwrap(ShortTurnLink.create(sub.route, main, sub))
        val found = XCTUnwrap(link.shortTurnStop(direction = 0, mainStopID = "m2"))
        XCTAssertEqual(found.first.id, "s2")
        XCTAssertEqual(found.second, 1)
    }

    // MARK: - 地圖深淺分段

    /// 一條往北直走的線（每 0.001 度一個點）上的站
    fun line(n: Int): List<GeoPoint> { return (0 until n).map { GeoPoint(lat = 25.0 + (it).toDouble() * 0.001, lon = 121.5) } }
    fun s(id: String, at: Int): BusStop {
        return stop(id, id, lat = 25.0 + at.toDouble() * 0.001) }

    @Test
    fun testMapSegmentsSplitAtShortTurnEnd(): Unit = runBlocking {
        // 主線 A B C D E；區間車只開 A～C
        val mainStops = listOf(s("A", at = 0), s("B", at = 2), s("C", at = 4), s("D", at = 6), s("E", at = 8))
        val subStops = listOf(s("a", at = 0), s("b", at = 2), s("c", at = 4))
        val seg = XCTUnwrap(ShortTurnRoutes.mapSegments(
            mainPath = line(9), mainStops = mainStops, subPath = line(5), subStops = subStops,
            match = mapOf("A" to "a", "B" to "b", "C" to "c")))
        XCTAssertEqual(seg.covered.count, 1)
        XCTAssertEqual(seg.mainOnly.count, 1)
        XCTAssertEqual(seg.covered[0].firstOrNull()?.lat ?: 0, 25.0, 1e-6)
        XCTAssertEqual(seg.covered[0].lastOrNull()?.lat ?: 0, 25.004, 1e-6, "深色到區間車最後一站為止")
        XCTAssertEqual(seg.mainOnly[0].firstOrNull()?.lat ?: 0, 25.004, 1e-6)
        XCTAssertEqual(seg.mainOnly[0].lastOrNull()?.lat ?: 0, 25.008, 1e-6)
        XCTAssertEqual(seg.servedStopIDs, listOf("A", "B", "C"))
        XCTAssertTrue(seg.detours.isEmpty())
    }

    @Test
    fun testMapSegmentsShortTurnInMiddle(): Unit = runBlocking {
        // 區間車只開中段 B～D：頭尾兩段淺色
        val mainStops = listOf(s("A", at = 0), s("B", at = 2), s("C", at = 4), s("D", at = 6), s("E", at = 8))
        val subStops = listOf(s("b", at = 2), s("c", at = 4), s("d", at = 6))
        val seg = XCTUnwrap(ShortTurnRoutes.mapSegments(
            mainPath = line(9), mainStops = mainStops, subPath = emptyList(), subStops = subStops,
            match = mapOf("B" to "b", "C" to "c", "D" to "d")))
        XCTAssertEqual(seg.covered.count, 1)
        XCTAssertEqual(seg.mainOnly.count, 2)
    }

    @Test
    fun testMapSegmentsDetourWhenShortTurnLeavesMainLine(): Unit = runBlocking {
        // 區間車 B → x（主線沒有的站）→ C：主線 B～C 不算區間車有開，另外畫繞行段
        val mainStops = listOf(s("A", at = 0), s("B", at = 2), s("C", at = 4))
        val x = BusStop(id = "x", name = "x", location = GeoPoint(lat = 25.003, lon = 121.51), sequence = 0, stationID = null)
        val subStops = listOf(s("a", at = 0), s("b", at = 2), x, s("c", at = 4))
        val seg = XCTUnwrap(ShortTurnRoutes.mapSegments(
            mainPath = line(5), mainStops = mainStops, subPath = emptyList(), subStops = subStops,
            match = mapOf("A" to "a", "B" to "b", "C" to "c")))
        XCTAssertEqual(seg.covered.count, 1, "A～B 有開")
        XCTAssertEqual(seg.mainOnly.count, 1, "B～C 區間車繞走別條路")
        XCTAssertEqual(seg.detours.count, 1)
        XCTAssertEqual(seg.detours[0].count, 3, "b → x → c")
    }
}
