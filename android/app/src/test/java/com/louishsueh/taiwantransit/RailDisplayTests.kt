package com.louishsueh.taiwantransit

import com.louishsueh.taiwantransit.feature.rail.DelayedTimeText
import com.louishsueh.taiwantransit.feature.rail.TRAMapFrame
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
import com.louishsueh.taiwantransit.ui.components.ShrinkingRow
import com.louishsueh.taiwantransit.util.*
import kotlin.math.*
import kotlinx.coroutines.*
import org.junit.*

/// 臺鐵車種名稱、高鐵車站時刻表上方站名跟著滑動的位置計算。
class RailDisplayTests {
    @Test
    fun testTrainTypeKeepsModelNumber(): Unit = runBlocking {
        // TDX 實際資料
        XCTAssertEqual(TDXRailMapper.cleanTypeName("自強(3000)(EMU3000 型電車)"), "自強3000")
        XCTAssertEqual(TDXRailMapper.cleanTypeName("自強(推拉式自強號且無自行車車廂)"), "自強")
        XCTAssertEqual(TDXRailMapper.cleanTypeName("自強(商務專開列車)"), "自強")
        XCTAssertEqual(TDXRailMapper.cleanTypeName("普悠瑪(普悠瑪)"), "普悠瑪", "括號裡重複的名稱不要接上去")
        XCTAssertEqual(TDXRailMapper.cleanTypeName("區間快"), "區間快")
        XCTAssertEqual(TDXRailMapper.cleanTypeName("自強（3000）"), "自強3000", "全形括號也一樣")
    }

    @Test
    fun testTRAMapMarginsKeepTheStationAboveTheCard(): Unit = runBlocking {
        // 一般螢幕與字體：上方讓開標題，下方是卡片與查詢列
        val normal = TRAMapFrame.mapMargins(height = 874f, topInset = 62f, panel = 596f)
        XCTAssertEqual(normal.first, 120f)
        XCTAssertEqual(normal.second, 596f)
        // 螢幕較矮（360×640）或字體較大：中間至少留 100，中心在標題列以下、卡片以上
        for ((height, topInset, panel) in listOf(Triple(640f, 24f, 586f), Triple(874f, 62f, 795f), Triple(640f, 24f, 1_300f))) {
            val (top, bottom) = TRAMapFrame.mapMargins(height, topInset, panel)
            XCTAssertGreaterThanOrEqual(height - top - bottom, 100f)
            val center = (top + height - bottom) / 2
            XCTAssertGreaterThan(center, topInset + 46)
            XCTAssertLessThan(center, topInset + 110)
        }
    }

    @Test
    fun testDelayedTimes(): Unit = runBlocking {
        var trip = TrainTrip(trainNo = "123", typeName = "自強", departureTime = "11:59", arrivalTime = "23:50", endingStation = "屏東")
        XCTAssertNil(trip.delayedDepartureTime, "沒有誤點資料")
        trip = trip.copy(delayMinutes = 0)
        XCTAssertNil(trip.delayedDepartureTime, "準點不改時間")
        trip = trip.copy(delayMinutes = 15)
        XCTAssertEqual(trip.delayedDepartureTime, "12:14")
        XCTAssertEqual(trip.delayedArrivalTime, "00:05", "跨過午夜")
    }

    @Test
    fun testPlatformName(): Unit = runBlocking {
        XCTAssertEqual(TDXRailMapper.platformName("02"), "2")
        XCTAssertEqual(TDXRailMapper.platformName("3A"), "3A")
        XCTAssertEqual(TDXRailMapper.platformName("03A"), "3A")
        XCTAssertEqual(TDXRailMapper.platformName("10"), "10")
        XCTAssertNil(TDXRailMapper.platformName("00"), "00 代表還沒確定月台")
        XCTAssertNil(TDXRailMapper.platformName(" "))
        XCTAssertNil(TDXRailMapper.platformName(null))
        val boards = listOf(TDXRailRaw.TRAStationLiveBoard(TrainNo = "133", Platform = "2A"),
                      TDXRailRaw.TRAStationLiveBoard(TrainNo = "1203", Platform = "00"))
        XCTAssertEqual(TDXRailMapper.platformMap(boards), mapOf("133" to "2A"), "月台還沒確定的車次不列")
    }


    @Test
    fun testDelayColorLevels(): Unit = runBlocking {
        XCTAssertEqual(DelayedTimeText.DelayLevel(1), DelayedTimeText.DelayLevel.minor)
        XCTAssertEqual(DelayedTimeText.DelayLevel(2), DelayedTimeText.DelayLevel.minor, "2 分內用原色")
        XCTAssertEqual(DelayedTimeText.DelayLevel(3), DelayedTimeText.DelayLevel.yellow)
        XCTAssertEqual(DelayedTimeText.DelayLevel(5), DelayedTimeText.DelayLevel.yellow)
        XCTAssertEqual(DelayedTimeText.DelayLevel(6), DelayedTimeText.DelayLevel.orange)
        XCTAssertEqual(DelayedTimeText.DelayLevel(9), DelayedTimeText.DelayLevel.orange)
        XCTAssertEqual(DelayedTimeText.DelayLevel(10), DelayedTimeText.DelayLevel.red, "10 分以上紅色")
        XCTAssertEqual(DelayedTimeText.minutes("11:59", "12:14"), 15)
        XCTAssertEqual(DelayedTimeText.minutes("23:58", "00:03"), 5, "跨過午夜")
    }

    @Test
    fun testShrinkingRowScalesEverythingTogether(): Unit = runBlocking {
        val widths = listOf(40f, 30f, 50f)
        XCTAssertEqual(ShrinkingRow.scale(widths, gaps = 8f, available = 200f), 1f)
        XCTAssertEqual(ShrinkingRow.scale(widths, gaps = 8f, available = 128f), 1f, "剛好放得下")
        XCTAssertEqual(ShrinkingRow.scale(widths, gaps = 8f, available = 68f), 0.5f, "間距不縮小")
        XCTAssertEqual(ShrinkingRow.scale(widths, gaps = 8f, available = 5f), 0f)
        XCTAssertEqual(ShrinkingRow.scale(emptyList(), gaps = 0f, available = 0f), 1f)
    }
}
