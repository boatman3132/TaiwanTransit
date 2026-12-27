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

class SavedRailRouteSuggestionTests {
    val taipei = RailStation(id = "1000", name = "臺北")
    val hsinchu = RailStation(id = "1210", name = "新竹")
    val kaohsiung = RailStation(id = "4400", name = "高雄")
    val coords: Map<String, GeoPoint> = mapOf(
        "1000" to GeoPoint(lat = 25.0478, lon = 121.5170),
        "1210" to GeoPoint(lat = 24.8016, lon = 120.9716),
        "4400" to GeoPoint(lat = 22.6394, lon = 120.3025))

    fun suggest(routes: List<SavedRailRoute>, near: GeoPoint?): Pair<String, String>? {
        val user = near
        return SavedRailRoutes.suggested(routes, user) { coords[it.id] }?.let { Pair(it.first.name, it.second.name) }
    }

    @Test
    fun testNoRoutes(): Unit = runBlocking {
        XCTAssertNil(suggest(emptyList(), near = coords["1000"]))
    }

    @Test
    fun testWithoutLocationUsesDefault(): Unit = runBlocking {
        val routes = listOf(SavedRailRoute(system = RailSystem.tra, from = taipei, to = hsinchu),
                      SavedRailRoute(system = RailSystem.tra, from = kaohsiung, to = taipei, isDefault = true))
        XCTAssertEqual(suggest(routes, near = null)?.first, "高雄")
    }

    @Test
    fun testPicksRouteStartingNearUser(): Unit = runBlocking {
        val routes = listOf(SavedRailRoute(system = RailSystem.tra, from = taipei, to = kaohsiung, isDefault = true),
                      SavedRailRoute(system = RailSystem.tra, from = hsinchu, to = taipei))
        val r = suggest(routes, near = GeoPoint(lat = 24.80, lon = 120.97))
        XCTAssertEqual(r?.first, "新竹")
        XCTAssertEqual(r?.second, "臺北")
    }

    @Test
    fun testReversesWhenNearDestination(): Unit = runBlocking {
        val routes = listOf(SavedRailRoute(system = RailSystem.tra, from = taipei, to = hsinchu, isDefault = true))
        val r = suggest(routes, near = GeoPoint(lat = 24.80, lon = 120.97))
        XCTAssertEqual(r?.first, "新竹")
        XCTAssertEqual(r?.second, "臺北")
    }

    @Test
    fun testPrefersForwardRouteForSameStation(): Unit = runBlocking {
        val routes = listOf(SavedRailRoute(system = RailSystem.tra, from = hsinchu, to = taipei),
                      SavedRailRoute(system = RailSystem.tra, from = taipei, to = kaohsiung))
        val r = suggest(routes, near = coords["1000"])
        XCTAssertEqual(r?.first, "臺北")
        XCTAssertEqual(r?.second, "高雄")
    }

    @Test
    fun testFarFromEveryStationUsesDefault(): Unit = runBlocking {
        val routes = listOf(SavedRailRoute(system = RailSystem.tra, from = taipei, to = hsinchu),
                      SavedRailRoute(system = RailSystem.tra, from = hsinchu, to = kaohsiung, isDefault = true))
        // 花蓮：離三站都超過 30 公里
        XCTAssertEqual(suggest(routes, near = GeoPoint(lat = 23.99, lon = 121.60))?.first, "新竹")
    }
}
