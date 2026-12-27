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

/// 公車線平行移到捷運線旁邊（RouteLanes）
class RouteLanesTests {
    val south = GeoPoint(lat = 25.00, lon = 121.5)
    val north = GeoPoint(lat = 25.02, lon = 121.5)
    val metro = MetroSegmentIndex(lines = listOf(listOf(south, north)))
    /// 兩條線中心要隔多遠（地圖點）
    val target = 400.0
    val metroX = MapPoint(south).x

    fun lanes(path: List<GeoPoint>): RouteLanes {
        return RouteLanes(route = RoutePath(path)!!, metro = metro)
    }

    @Test
    fun testBusLineOnTopOfMetroMovesToTheRightOfTravel(): Unit = runBlocking {
        for (p in lanes(listOf(south, north)).displayPath(target = target)) {
            XCTAssertEqual(p.x - metroX, target, 1, "往北開：移到東側")
        }
        for (p in lanes(listOf(north, south)).displayPath(target = target)) {
            XCTAssertEqual(p.x - metroX, -target, 1, "往南開：移到西側，去回程分在捷運線兩邊")
        }
    }

    @Test
    fun testAlreadySeparatedLineStaysPut(): Unit = runBlocking {
        // 馬路在捷運線東邊約 30 公尺；放大到本來就分得開時不移
        val path = listOf(GeoPoint(lat = 25.00, lon = 121.5003), GeoPoint(lat = 25.02, lon = 121.5003))
        val x = MapPoint(path[0]).x
        val lanes = lanes(path)
        for (p in lanes.displayPath(target = 50.0)) { XCTAssertEqual(p.x, x, 1.0) }
        // 縮小後才補足到需要的距離
        for (p in lanes.displayPath(target = target)) { XCTAssertEqual(p.x - metroX, target, 1) }
    }

    @Test
    fun testCrossingMetroDoesNotMove(): Unit = runBlocking {
        val path = listOf(GeoPoint(lat = 25.01, lon = 121.49), GeoPoint(lat = 25.01, lon = 121.51))
        XCTAssertTrue(lanes(path).isEmpty)
    }

    @Test
    fun testReturnsToTheRoadAfterLeavingMetro(): Unit = runBlocking {
        // 捷運到 25.02 為止，公車繼續往北 2 公里
        val end = GeoPoint(lat = 25.04, lon = 121.5)
        val path = lanes(listOf(south, end)).displayPath(target = target)
        XCTAssertEqual(path.firstOrNull()!!.x - metroX, target, 1)
        XCTAssertEqual(path.lastOrNull()!!.x, metroX, 1)
        // 漸漸回到原位，不會突然折一大段
        for ((a, b) in (path).zip(path.drop(1))) {
            XCTAssertLessThan(abs(a.x - b.x), target * 0.5)
        }
    }

    @Test
    fun testBundledNetworkSeparatesBus46OnXinyiRoad(): Unit = runBlocking {
        // 信義路五段：捷運淡水信義線（象山站附近）地面上的馬路
        val lines = (MetroNetwork.loadBundled()?.systems ?: emptyList()).flatMap { it.lines }.flatMap { it.segments }
        XCTAssertFalse(lines.isEmpty())
        val path = listOf(GeoPoint(lat = 25.03298, lon = 121.5640), GeoPoint(lat = 25.03290, lon = 121.5695))
        XCTAssertFalse(RouteLanes(route = RoutePath(path)!!).isEmpty)
    }
}
