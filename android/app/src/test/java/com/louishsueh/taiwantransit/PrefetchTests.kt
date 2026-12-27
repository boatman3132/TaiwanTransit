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
import java.time.Instant
import java.util.UUID
import kotlin.math.*

/// 預先下載：要下載哪些資料、高鐵從整天時刻表找起訖站班次。
class PrefetchTests {
    fun route(id: String, source: BusSource = BusSource.tdx): BusRoute {
        return BusRoute(source = source, providerID = id, name = id, departure = "", destination = "",
                 city = "Taipei", cityName = "臺北市", operatorName = "")
    }

    fun favorite(route: BusRoute, stop: String): FavoriteItem {
        return FavoriteItem(id = UUID.randomUUID(), groupID = UUID.randomUUID(), route = route, stopID = stop, stopName = stop, direction = 0, addedAt = Instant.now())
    }

    fun saved(system: RailSystem, from: String, to: String, isDefault: Boolean = false): SavedRailRoute {
        return SavedRailRoute(system = system, from = RailStation(id = from, name = from), to = RailStation(id = to, name = to), isDefault = isDefault)
    }

    @Test
    fun testPlanDedupesFavoriteRoutesAndSkipsTaipeiOpenData(): Unit = runBlocking {
        val favorites = listOf(
            favorite(route("TPE307"), stop = "A"),
            favorite(route("TPE307"), stop = "B"),
            favorite(route("12345", source = BusSource.taipeiOpenData), stop = "C"),
            favorite(route("NWT915"), stop = "D"))
        val plan = TDXPrefetcher.plan(favorites = favorites, cities = listOf(TDXCity.Taipei), savedRail = emptyMap())
        XCTAssertEqual(plan.busRoutes.map { it.providerID }, listOf("TPE307", "NWT915"), "同路線只下載一次；臺北開放資料來源的不必下載")
        XCTAssertEqual(plan.cities, listOf(TDXCity.Taipei))
    }

    @Test
    fun testPlanPutsDefaultRailRouteFirstAndLimitsCount(): Unit = runBlocking {
        val tra = listOf(saved(RailSystem.tra, "1", "2"), saved(RailSystem.tra, "3", "4"), saved(RailSystem.tra, "5", "6"), saved(RailSystem.tra, "7", "8", isDefault = true))
        val plan = TDXPrefetcher.plan(favorites = emptyList(), cities = emptyList(), savedRail = mapOf(RailSystem.tra to tra, RailSystem.thsr to listOf(saved(RailSystem.thsr, "1000", "1070"))))
        XCTAssertEqual(plan.railRoutes.count, TDXPrefetcher.maxRailRoutes + 1)
        XCTAssertEqual(plan.railRoutes.firstOrNull()?.from?.id, "7", "預設路線排第一")
        XCTAssertEqual(plan.railRoutes.lastOrNull()?.system, RailSystem.thsr)
    }

    @Test
    fun testTHSRTripsFromDailyTimetable(): Unit = runBlocking {
        fun stop(id: String, arr: String?, dep: String?): THSRStopTime {
            return THSRStopTime(stationID = id, arrival = arr, departure = dep)
        }
        val south = THSRTrain(trainNo = "803", direction = 0, stops = listOf(
            stop("1000", null, "08:00"), stop("1010", "08:08", "08:10"), stop("1040", "08:50", "08:52"), stop("1070", "09:35", null)), note = null)
        val north = THSRTrain(trainNo = "802", direction = 1, stops = listOf(
            stop("1070", null, "07:00"), stop("1040", "07:45", "07:47"), stop("1000", "08:35", null)), note = "加開")
        val express = THSRTrain(trainNo = "601", direction = 0, stops = listOf(
            stop("1000", null, "07:30"), stop("1070", "09:00", null)), note = null)
        val trips = TDXRailMapper.thsrTrips(listOf(south, north, express), from = "1010", to = "1040")
        XCTAssertEqual(trips.map { it.trainNo }, listOf("803"), "只有停靠起站、且起站在訖站之前的班次")
        XCTAssertEqual(trips.firstOrNull()?.departureTime, "08:10")
        XCTAssertEqual(trips.firstOrNull()?.arrivalTime, "08:50")
        XCTAssertEqual(trips.firstOrNull()?.endingStation, "左營")

        val northTrips = TDXRailMapper.thsrTrips(listOf(south, north, express), from = "1070", to = "1000")
        XCTAssertEqual(northTrips.map { it.trainNo }, listOf("802"))
        XCTAssertEqual(northTrips.firstOrNull()?.note, "加開")

        val both = TDXRailMapper.thsrTrips(listOf(south, north, express), from = "1000", to = "1070")
        XCTAssertEqual(both.map { it.trainNo }, listOf("601", "803"), "依發車時間排序")
    }

    @Test
    fun testTHSRStopNamesAfterStation(): Unit = runBlocking {
        val train = THSRTrain(trainNo = "803", direction = 0, stops = listOf(
            THSRStopTime(stationID = "1000", arrival = null, departure = "08:00"),
            THSRStopTime(stationID = "1010", arrival = "08:08", departure = "08:10"),
            THSRStopTime(stationID = "1040", arrival = "08:50", departure = "08:52"),
            THSRStopTime(stationID = "1070", arrival = "09:35", departure = null)), note = null)
        XCTAssertEqual(train.stopNames(after = "1010"), listOf(THSRLine.name("1040"), "左營"), "只列本站之後的站")
        XCTAssertEqual(train.stopNames(after = "1070"), emptyList<Any>(), "終點站之後沒有站")
        XCTAssertEqual(train.stopNames(after = "9999"), train.stopNames, "不停靠本站時列出全部")
    }
}
