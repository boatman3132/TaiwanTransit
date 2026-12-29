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
import java.time.Instant
import kotlin.math.*

/// 混合預估：官方預估和「最近一台車＋歷史行車時間」加權平均。數值要和 iOS 的 BusArrivalBlendTests 一致。
class BusArrivalBlendTests {
    val now = isoDate("2026-12-14T17:00:00+08:00")!!

    /// 去程 5 站（每段 100、200、200、200 秒）、返程 2 站；17 點的倍率是 1.5，其他是 1
    val store: BusTimetableStore = run {
        val pace = (0 until 24).joinToString(",") { if (it == 17) "1.5" else "1" }
        val route = "TPE1\t" + """{"s":[[1,2,3,4,5],[6,7]],"t":[[100,200,200,200],[100]],"o":["甲站","戊站"]}"""
        BusTimetableStore("#pace\t${pace};${pace}\n${route}".toByteArray())
    }

    fun rides(vararg buses: BusAtStop): Map<Int, Double> =
        store.timetable("TPE1")!!.rideTimes(buses.toList(), now, store.calendar)

    fun bus(stop: Int, secondsAgo: Double, atStop: Boolean) = BusAtStop(stop, now.adding(-secondsAgo), atStop)

    @Test
    fun testRideTimes() {
        // 60 秒前進第 2 站：到第 3 站 200 × 1.5 − 60 秒，之後每站加 300 秒。已經到的站、返程沒有值
        XCTAssertEqual(rides(bus(2, 60.0, true)), mapOf(3 to 240.0, 4 to 540.0, 5 to 840.0))
        // 離站時間要再扣停站 35 秒
        XCTAssertEqual(rides(bus(2, 60.0, false)), mapOf(3 to 205.0, 4 to 505.0, 5 to 805.0))
        // 早就該到了：最少 0 秒
        XCTAssertEqual(rides(bus(2, 500.0, true))[3], 0.0)
    }

    @Test
    fun testRideTimesUseNearestBus() {
        // 第 4 站之後看前面那台，之前看後面那台
        XCTAssertEqual(rides(bus(2, 0.0, true), bus(4, 100.0, true)), mapOf(3 to 300.0, 4 to 600.0, 5 to 200.0))
        // 同一站兩台：看比較晚回報的
        XCTAssertEqual(rides(bus(2, 100.0, true), bus(2, 10.0, true))[3], 290.0)
    }

    @Test
    fun testRideTimesIgnoreWaitingAndStaleBuses() {
        XCTAssertEqual(rides(bus(1, 30.0, true)), emptyMap<Int, Double>())    // 停在起站，不知道幾點開
        XCTAssertEqual(rides(bus(1, 30.0, false))[2], 120.0)                  // 起站的離站時間就是發車時間，不扣停站
        XCTAssertEqual(rides(bus(2, 1200.0, true)), emptyMap<Int, Double>())  // 20 分鐘沒有回報
        XCTAssertEqual(rides(bus(99, 10.0, true)), emptyMap<Int, Double>())   // 不在這條路線上的站
    }

    @Test
    fun testBlend() {
        XCTAssertEqual(BusArrivalBlend.blend(120, 60.0), 84)    // 六成看推算
        XCTAssertEqual(BusArrivalBlend.blend(240, 340.0), 298)  // 180 與 300 秒之間內插：0.575
        XCTAssertEqual(BusArrivalBlend.blend(600, 800.0), 700)
        XCTAssertEqual(BusArrivalBlend.blend(3600, 3500.0), 3565)
        // 快到了、太久以後、兩邊差太多：照官方的
        XCTAssertEqual(BusArrivalBlend.blend(59, 0.0), 59)
        XCTAssertEqual(BusArrivalBlend.blend(3601, 3500.0), 3601)
        XCTAssertEqual(BusArrivalBlend.blend(400, 680.0), 549)
        XCTAssertEqual(BusArrivalBlend.blend(400, 681.0), 400)
    }

    fun route(source: BusSource, id: String) =
        BusRoute(source = source, providerID = id, name = "1", departure = "", destination = "", city = "", cityName = "", operatorName = "")

    fun vehicle(stop: String, time: Instant?) = BusVehicle(
        plate = "A", direction = 0, location = null, stopID = stop, isAtStop = true, isAccessible = false, heading = null, stopTime = time,
    )

    @Test
    fun testBlendArrivals() {
        val official = mapOf("1" to ArrivalState.NotDeparted(null), "2" to ArrivalState.Seconds(500), "3" to ArrivalState.Seconds(300), "4" to ArrivalState.NoStop, "5" to ArrivalState.Seconds(900))
        val expected = official + mapOf("3" to ArrivalState.Seconds(267), "5" to ArrivalState.Seconds(870))
        val minuteAgo = now.adding(-60.0)
        XCTAssertEqual(store.blend(official, listOf(vehicle("2", minuteAgo)), route(BusSource.taipeiOpenData, "1"), now), expected)
        // TDX 的代碼有縣市前綴，結果一樣
        XCTAssertEqual(
            store.blend(official.mapKeys { "TPE" + it.key }, listOf(vehicle("TPE2", minuteAgo)), route(BusSource.tdx, "TPE1"), now),
            expected.mapKeys { "TPE" + it.key },
        )
    }

    @Test
    fun testKeepsOfficialWithoutData() {
        val official = mapOf("TPE3" to ArrivalState.Seconds(300))
        XCTAssertEqual(store.blend(official, listOf(vehicle("TPE2", null)), route(BusSource.tdx, "TPE1"), now), official)  // 車沒有進出站時間
        XCTAssertEqual(store.blend(official, listOf(vehicle("TPE2", now)), route(BusSource.tdx, "TPE9"), now), official)   // 沒有時刻表的路線
    }
}
