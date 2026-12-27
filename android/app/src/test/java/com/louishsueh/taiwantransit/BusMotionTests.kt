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
import kotlin.math.*

/// 公車沿路線推算位置（BusMotionModel）
class BusMotionTests {
    /// 一條往北的直線路線，約 5.5 公里
    val route = RoutePath(listOf(GeoPoint(lat = 25.00, lon = 121.5), GeoPoint(lat = 25.05, lon = 121.5)))!!
    val t0 = instant(1_800_000_000)

    /// 路線上離起點 `meters` 公尺的位置
    fun point(meters: Double): GeoPoint {
        return route.pointAt(meters / route.metersPerMapPoint).geo
    }

    fun pin(meters: Double, at: Instant?, speed: Double? = null): BusPin {
        val time = at
        return BusPin(plate = "123-AB", location = point(meters), bearing = null, updatedAt = time, speed = speed)
    }

    fun s(model: BusMotionModel, seconds: Double): Double {
        return model.distanceAlongRoute("123-AB", t0.adding(seconds))!!
    }

    @Test
    fun testFirstFixMovesForwardWithReportedSpeedAndAccountsForDataAge(): Unit = runBlocking {
        val model = BusMotionModel(path = route, horizon = 20.0)
        // GPS 時間比現在早 10 秒，車速 36 km/h（10 m/s）
        val onRoute = model.update(listOf(pin(1_000.0, at = t0.adding(-10.0), speed = 36.0)), now = t0)
        XCTAssertEqual(onRoute, setOf("123-AB"))
        XCTAssertEqual(s(model, 0.0), 1_100, 5)
        XCTAssertEqual(s(model, 5.0), 1_150, 5)
    }

    @Test
    fun testKeepsMovingSmoothlyAcrossUpdatesWhenEstimateIsRight(): Unit = runBlocking {
        val model = BusMotionModel(path = route, horizon = 20.0)
        model.update(listOf(pin(1_000.0, at = t0, speed = 36.0)), now = t0)
        val before = s(model, 20.0)
        XCTAssertEqual(before, 1_150, 5, "最多推算到回報位置前方 150 公尺")
        // 20 秒後實際開了 200 公尺：不應該跳，接下來稍微快一點追上
        model.update(listOf(pin(1_200.0, at = t0.adding(20.0))), now = t0.adding(20.0))
        XCTAssertEqual(s(model, 20.0), before, 1)
        XCTAssertEqual(s(model, 30.0), 1_275, 10)
    }

    @Test
    fun testSlowsDownInsteadOfJumpingBackWhenAhead(): Unit = runBlocking {
        val model = BusMotionModel(path = route, horizon = 20.0)
        model.update(listOf(pin(1_000.0, at = t0, speed = 36.0)), now = t0)
        val shown = s(model, 20.0)                       // 畫面上約 1,150 m
        // 實際上車子塞住了，只開到 1,050 m
        model.update(listOf(pin(1_050.0, at = t0.adding(20.0))), now = t0.adding(20.0))
        XCTAssertEqual(s(model, 20.0), shown, 1, "不會跳回去")
        XCTAssertGreaterThanOrEqual(s(model, 30.0), shown, "不會倒退")
        XCTAssertLessThan(s(model, 30.0) - shown, 50, "要明顯放慢等實際位置追上")
    }

    @Test
    fun testSpeedsUpWhenBehind(): Unit = runBlocking {
        val model = BusMotionModel(path = route, horizon = 20.0)
        model.update(listOf(pin(1_000.0, at = t0, speed = 18.0)), now = t0)   // 5 m/s → 畫面上 20 秒後約 1,100 m
        val shown = s(model, 20.0)
        // 實際上開了 400 公尺（20 m/s）
        model.update(listOf(pin(1_400.0, at = t0.adding(20.0))), now = t0.adding(20.0))
        XCTAssertEqual(s(model, 20.0), shown, 1, "不會直接跳過去")
        val speedShown = (s(model, 30.0) - s(model, 20.0)) / 10
        XCTAssertGreaterThan(speedShown, 12.5, "要比估計的平均速度（12.5 m/s）快，才追得上")
        // 追過最後回報的位置後，最多再往前 150 公尺
        XCTAssertEqual(s(model, 40.0), 1_550, 10)
    }

    @Test
    fun testStoppedBusDoesNotRunAway(): Unit = runBlocking {
        val model = BusMotionModel(path = route, horizon = 20.0)
        model.update(listOf(pin(1_000.0, at = t0, speed = 0.0)), now = t0)
        XCTAssertEqual(s(model, 60.0), 1_000, 1)
    }

    @Test
    fun testStopsExtrapolatingWhenDataStops(): Unit = runBlocking {
        val model = BusMotionModel(path = route, horizon = 20.0)
        model.update(listOf(pin(1_000.0, at = t0, speed = 36.0)), now = t0)
        // 最多推算到回報位置前方 150 公尺，之後停住等新資料
        XCTAssertEqual(s(model, 10.0), 1_100, 5)
        XCTAssertEqual(s(model, 15.0), 1_150, 5)
        XCTAssertEqual(s(model, 300.0), 1_150, 5)
    }

    @Test
    fun testNeverDriftsFarFromReportedPosition(): Unit = runBlocking {
        val model = BusMotionModel(path = route, horizon = 20.0)
        // 開開停停的車：每 20 秒回報一次，畫面上的位置一直都在回報位置前後不遠處
        val reported: List<Double> = listOf(500.0, 800.0, 820.0, 820.0, 1_000.0, 1_250.0, 1_260.0, 1_600.0)
        for ((i, metres) in reported.withIndex()) {
            val t = (i).toDouble() * 20
            model.update(listOf(pin(metres, at = t0.adding(t), speed = 40.0)), now = t0.adding(t))
            for (k in 0 until 20 step 2) {
                XCTAssertLessThanOrEqual(s(model, t + k) - metres, 151, "第 ${i} 筆後 ${k} 秒")
            }
            // 下一筆來之前要已經追上這一筆
            XCTAssertGreaterThanOrEqual(s(model, t + 19.9), metres - 1, "第 ${i} 筆")
        }
    }

    @Test
    fun testJumpsDirectlyWhenTooFarOff(): Unit = runBlocking {
        val model = BusMotionModel(path = route, horizon = 20.0)
        model.update(listOf(pin(1_000.0, at = t0, speed = 36.0)), now = t0)
        // 一下子多了 1 公里（中間斷訊）：直接移過去
        model.update(listOf(pin(2_000.0, at = t0.adding(20.0))), now = t0.adding(20.0))
        XCTAssertEqual(s(model, 20.0), 2_000, 5)
    }

    @Test
    fun testOffRouteBusIsNotDeadReckoned(): Unit = runBlocking {
        val model = BusMotionModel(path = route, horizon = 20.0)
        // 路線東邊約 500 公尺
        val far = GeoPoint(lat = 25.02, lon = 121.505)
        val p = BusPin(plate = "X", location = far, bearing = 90.0, updatedAt = t0, speed = 30.0)
        XCTAssertTrue(model.update(listOf(p), now = t0).isEmpty())
        XCTAssertNil(model.state("X", t0))
    }

    @Test
    fun testBearingFollowsRoute(): Unit = runBlocking {
        val state = BusMotionModel(path = route, horizon = 20.0)
        state.update(listOf(pin(1_000.0, at = t0, speed = 36.0)), now = t0)
        XCTAssertEqual(state.state("123-AB", t0)!!.bearing!!, 0, 0.5, "往北")
    }

    @Test
    fun testParsesBusDataTimes(): Unit = runBlocking {
        val taipei = BusDataTime.parse("2026-11-29 12:53:56")
        val iso = BusDataTime.parse("2026-11-29T12:53:56+08:00")
        XCTAssertNotNil(taipei)
        XCTAssertEqual(taipei, iso)
    }
}
