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

/// 臺鐵／捷運地圖打開時拉近到使用者附近的車站。
class NearbyCameraTests {
    val user = GeoPoint(lat = 25.0478, lon = 121.5170)          // 臺北車站附近
    val near = GeoPoint(lat = 25.0520, lon = 121.5200)          // 約 550 公尺
    val second = GeoPoint(lat = 25.0420, lon = 121.5080)        // 約 1 公里
    val far = GeoPoint(lat = 22.6394, lon = 120.3027)           // 高雄

    fun contains(r: MapRegion, p: GeoPoint): Boolean {
        return abs(p.lat - r.center.lat) <= r.latitudeDelta / 2 && abs(p.lon - r.center.lon) <= r.longitudeDelta / 2
    }

    @Test
    fun testFramesUserAndNearestStations(): Unit = runBlocking {
        val region = XCTUnwrap(NearbyCamera.region(user = user, stations = listOf(far, second, near), nearest = 2,
                                                       maxDistance = 3_000.0, minSpan = 500.0))
        XCTAssertTrue(contains(region, user))
        XCTAssertTrue(contains(region, near))
        XCTAssertTrue(contains(region, second))
        XCTAssertFalse(contains(region, far), "只框最近的車站，不會縮到全台")
    }

    @Test
    fun testNotNearAnyStationKeepsOldView(): Unit = runBlocking {
        XCTAssertNil(NearbyCamera.region(user = user, stations = listOf(far), nearest = 2, maxDistance = 3_000.0, minSpan = 1_500.0),
                     "附近沒有這個路網的車站時，不拉近")
    }

    @Test
    fun testMinimumSpanAvoidsZoomingInTooFar(): Unit = runBlocking {
        val region = XCTUnwrap(NearbyCamera.region(user = user, stations = listOf(user), nearest = 1, maxDistance = 3_000.0, minSpan = 1_500.0))
        XCTAssertEqual(region.latitudeDelta, 1_500 / 111_000.0, 0.0001)
    }

    @Test
    fun testDefaultScaleCentersOnUser(): Unit = runBlocking {
        val region = XCTUnwrap(NearbyCamera.userRegion(user = user, stations = listOf(near), maxDistance = 3_000.0, span = NearbyCamera.metroSpan))
        XCTAssertEqual(region.center.lat, user.lat, 0.0001)
        XCTAssertEqual(region.latitudeDelta, 11_000 / 111_000.0, 0.005, "捷運預設約 11 公里")
        XCTAssertNil(NearbyCamera.userRegion(user = user, stations = listOf(far), maxDistance = 3_000.0, span = NearbyCamera.metroSpan))
    }

    @Test
    fun testSouthShiftMovesCenterSouth(): Unit = runBlocking {
        val region = XCTUnwrap(NearbyCamera.userRegion(user = user, stations = listOf(near), maxDistance = 3_000.0,
                                                           span = NearbyCamera.traSpan, southShift = 0.12))
        XCTAssertLessThan(region.center.lat, user.lat, "中心往南，使用者顯示在畫面偏上方")
        XCTAssertTrue(contains(region, user))
    }
}
