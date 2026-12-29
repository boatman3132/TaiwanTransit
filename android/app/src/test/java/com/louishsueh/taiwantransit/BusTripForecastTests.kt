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

/// 點選一站後，同一班車到後面各站的時間（BusTripForecast）
class BusTripForecastTests {
    val now = instant(1_800_000_000)
    /// 五站，每站相隔約 450 公尺
    val stops = (0 until 5).map {
        BusStop(id = "S${it}", name = "第${it}站", location = GeoPoint(lat = 25 + (it).toDouble() * 0.004, lon = 121.5), sequence = it)
    }

    fun bus(plate: String, at: Int): BusVehicle {
        val stop = at
        return BusVehicle(plate = plate, direction = 0, location = null, stopID = "S${stop}", isAtStop = false, isAccessible = false, heading = null)
    }

    fun arrivals(seconds: List<Int?>): Map<String, ArrivalState> {
        return seconds.withIndex().associate { (i, s) -> "S$i" to (s?.let(ArrivalState::Seconds) ?: ArrivalState.Unknown) }
    }

    fun forecast(from: Int, arrivals: Map<String, ArrivalState>, vehicles: List<BusVehicle>): BusTripForecast? {
        val stop = from
        return BusTripForecast.create(stops, "S${stop}", arrivals, vehicles, now)
    }

    @Test
    fun testSameBusUsesOfficialTimes(): Unit = runBlocking {
        val f = XCTUnwrap(forecast(from = 1, arrivals(listOf(0, 180, 300, 480, 600)), listOf(bus("A", at = 0))))
        XCTAssertEqual(f.plate, "A")
        XCTAssertFalse(f.isScheduled)
        XCTAssertEqual(f.seconds, mapOf("S1" to 180, "S2" to 300, "S3" to 480, "S4" to 600), "只有點選的站和後面各站")
    }

    @Test
    fun testBusAheadDoesNotMakeLaterStopsEarlier(): Unit = runBlocking {
        // B 車剛離開第 2 站：第 3、4 站的官方時間是 B 車的，不是使用者要搭的 A 車
        val f = XCTUnwrap(forecast(from = 1, arrivals(listOf(0, 180, 300, 60, 180)), listOf(bus("A", at = 0), bus("B", at = 2))))
        XCTAssertEqual(f.plate, "A")
        XCTAssertEqual(f.seconds["S2"], 300)
        val third = XCTUnwrap(f.seconds["S3"])
        val fourth = XCTUnwrap(f.seconds["S4"])
        XCTAssertGreaterThan(third, 330)
        XCTAssertLessThan(third, 600)
        XCTAssertEqual(fourth - third, 120, "之後沿用官方時間的差")
    }

    @Test
    fun testMissingTimesAreFilledInOrder(): Unit = runBlocking {
        val f = XCTUnwrap(forecast(from = 0, arrivals(listOf(60, null, null, 420, 540)), listOf(bus("A", at = 0))))
        val times = (0 until 5).mapNotNull { f.seconds["S${it}"] }
        XCTAssertEqual(times.size, 5)
        XCTAssertEqual(times, times.sorted(), "一站比一站晚")
        XCTAssertEqual(f.seconds["S4"]!! - f.seconds["S3"]!!, 120)
    }

    @Test
    fun testNotDepartedUsesDepartureTime(): Unit = runBlocking {
        val list = arrivals(listOf(null, null, null, null, null)) + ("S0" to ArrivalState.NotDeparted(now.adding(600.0)))
        val f = XCTUnwrap(forecast(from = 0, list, emptyList()))
        XCTAssertTrue(f.isScheduled)
        XCTAssertNil(f.plate)
        XCTAssertEqual(f.seconds["S0"], 600)
        XCTAssertGreaterThan(XCTUnwrap(f.seconds["S4"]), 900)
    }

    /// 點選的站等的是平常不一定會開的班次：標題列要說明
    @Test
    fun testUnsureDeparture(): Unit = runBlocking {
        for (unsure in listOf(true, false)) {
            val scheduled = ScheduledArrival(departure = now.adding(600.0), arrival = now.adding(600.0), origin = "第0站", isUnsure = unsure)
            val list = arrivals(listOf(null, null, null, null, null)) + ("S0" to ArrivalState.Scheduled(scheduled))
            XCTAssertEqual(XCTUnwrap(forecast(from = 0, list, emptyList())).isUnsure, unsure)
        }
        XCTAssertFalse(XCTUnwrap(forecast(from = 1, arrivals(listOf(0, 180, 300, 480, 600)), listOf(bus("A", at = 0)))).isUnsure)
    }

    @Test
    fun testNoBusComing(): Unit = runBlocking {
        XCTAssertNil(forecast(from = 1, mapOf("S1" to ArrivalState.LastBusPassed), emptyList()))
        XCTAssertNil(forecast(from = 1, emptyMap(), listOf(bus("A", at = 0))))
    }

    @Test
    fun testLastStopOnlyHasItself(): Unit = runBlocking {
        XCTAssertEqual(XCTUnwrap(forecast(from = 4, arrivals(listOf(0, 1, 2, 3, 240)), emptyList())).seconds, mapOf("S4" to 240))
    }

    @Test
    fun testText(): Unit = runBlocking {
        XCTAssertEqual(BusTripForecast.text(seconds = 10), "進站中")
        XCTAssertEqual(BusTripForecast.text(seconds = 500), "8 分")
        XCTAssertEqual(BusTripForecast.badgeValue(seconds = 500), MetroBadgeContent.Value("8", "分"))
    }
}
