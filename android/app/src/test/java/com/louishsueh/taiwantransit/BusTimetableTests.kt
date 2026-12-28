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

/// 未發車時依公告時刻表推算發車與到站時間。
class BusTimetableTests {
    /// 2026-12-14（星期一）的某個時間
    fun at(hhmm: String, day: String = "2026-12-14"): Instant {
        return isoDate("${day}T${hhmm}:00+08:00")!!
    }

    /// 各小時的行車時間倍率：平日中午 0.88，其他都是 1
    val pace = "#pace\t" + (0 until 24).map { if (it == 12) "0.88" else "1"}.joinToString(",") +
        ";" + List(24) { "1" }.joinToString(",")

    fun store(vararg lines: String): BusTimetableStore {
        return BusTimetableStore(data = (listOf("#date\t2026-12-14", "#holidays\t+20261225 -20270206", pace) + lines).joinToString("\n").toByteArray())
    }

    /// 去程 4 站（每段 60、120、120 秒），返程 3 站（每段 100 秒），終點停 60 秒
    fun route(body: String): BusTimetableStore {
        return store("""TPE1	{"s":[[1,2,3,4],[5,6,7]],"t":[[60,120,120],[100,100]],"g":60,"o":["甲站","丁站"],${body}}""")
    }

    val allWaiting: Map<Int, ArrivalState> = ((1..7).map { Pair(it, ArrivalState.NotDeparted(null)) }).toMap()

    fun scheduled(states: Map<Int, ArrivalState>, stop: Int): ScheduledArrival {
        return XCTUnwrap(states[stop]?.scheduledValue, "第 ${stop} 站沒有推算結果")
    }

    /// 使用者的例子：12:00 從端點站發車，第三站加上行車時間
    @Test
    fun testNextDepartureAndArrival(): Unit = runBlocking {
        val s = route(""""w":{"p":[{"d":0,"t":[660,720,780]}]}""")
        // 17:20 是尖峰，行車時間就是基準值；這裡用 17 點多的班次驗證
        val evening = route(""""w":{"p":[{"d":0,"t":[1040,1060]}]}""")
        val result = evening.fillIn(allWaiting, uid = "TPE1", now = at("17:10"))
        XCTAssertEqual(scheduled(result, 1).departure, at("17:20"))
        XCTAssertEqual(scheduled(result, 1).arrival, at("17:20"))
        XCTAssertEqual(scheduled(result, 1).origin, "甲站")
        XCTAssertEqual(scheduled(result, 3).arrival, at("17:23"))

        // 12:00 離峰：行車時間比尖峰短
        val noon = scheduled(s.fillIn(allWaiting, uid = "TPE1", now = at("11:50")), 3)
        XCTAssertEqual(noon.departure, at("12:00"))
        XCTAssertEqual(noon.arrival.timeIntervalSince(at("12:00")), 180 * 0.88, 1)
        // 12:02:38 到站：11:50 看是倒數 12 分；時間到了還沒發車，最少顯示 1 分
        XCTAssertEqual(ArrivalState.Scheduled(noon).display(now = at("11:50")), ArrivalDisplay(text = "預估12分", unit = null, tone = ArrivalTone.normal, note = "尚未發車"))
        XCTAssertEqual(ArrivalState.Scheduled(noon).display(now = at("12:05")).text, "預估1分")
    }

    /// 各段在各時段的行車時間：開到 18 點以後的那一段就換成 18 點的；沒有紀錄的方向用平均值
    @Test
    fun testRideTimesByPeriod(): Unit = runBlocking {
        XCTAssertEqual(BusTimetable.rideSeconds('#'), 5.0, 0.001)
        XCTAssertEqual(BusTimetable.rideSeconds('}'), 1500.0, 0.001)
        // 反斜線跳過，前後兩個字元是相鄰的兩級
        XCTAssertEqual(BusTimetable.rideSeconds(']') / BusTimetable.rideSeconds('['), 300.0.pow(1.0 / 89), 0.0001)

        // 17 點是時段 1，其他是時段 0；依序是平日 0、平日 1、假日 0、假日 1，每段 J＝60.9 秒、U＝123.2 秒
        val bands = "#bands\t" + (0 until 24).joinToString(",") { if (it == 17) "1" else "0" }
        val s = store(bands, """TPE1	{"s":[[1,2,3,4],[5,6,7]],"t":[[60,120,120],[100,100]],"r":["JJJUUU######",""],"g":60,"o":["甲站","丁站"],"w":{"p":[{"d":0,"t":[1077]}]},"h":{"p":[{"d":0,"t":[1077]}]}}""")
        val result = s.fillIn(allWaiting, uid = "TPE1", now = at("17:50"))
        XCTAssertEqual(scheduled(result, 3).arrival.timeIntervalSince(at("17:57")), 246.4, 0.5)
        XCTAssertEqual(scheduled(result, 4).arrival.timeIntervalSince(at("17:57")), 307.3, 0.5)
        XCTAssertEqual(scheduled(result, 6).arrival.timeIntervalSince(at("17:57")), 307.3 + 60 + 100, 0.5)
        val holiday = s.fillIn(allWaiting, uid = "TPE1", now = at("17:50", day = "2026-12-19"))
        XCTAssertEqual(scheduled(holiday, 4).arrival.timeIntervalSince(at("17:57", day = "2026-12-19")), 15.0, 0.1)
    }

    /// 返程沒有自己的班表：去程全程＋終點停留之後接著開
    @Test
    fun testReturnContinuesFromOutbound(): Unit = runBlocking {
        val result = route(""""w":{"p":[{"d":0,"t":[1040]}]}""").fillIn(allWaiting, uid = "TPE1", now = at("17:10"))
        val stop = scheduled(result, 6)
        XCTAssertEqual(stop.departure, at("17:20"))
        XCTAssertEqual(stop.origin, "甲站")
        XCTAssertEqual(stop.arrival.timeIntervalSince(stop.departure), 300 + 60 + 100, 1)
        XCTAssertEqual(ArrivalState.Scheduled(stop).display().note, "尚未發車")
    }

    /// 返程有自己的班表就用返程的；去程標明單程時不接返程
    @Test
    fun testReturnTimetableAndOneWay(): Unit = runBlocking {
        val both = route(""""w":{"p":[{"d":0,"t":[1040]},{"d":1,"t":[1050]}]}""").fillIn(allWaiting, uid = "TPE1", now = at("17:10"))
        XCTAssertEqual(scheduled(both, 5).departure, at("17:30"))
        XCTAssertEqual(scheduled(both, 5).origin, "丁站")
        XCTAssertEqual(scheduled(both, 5).basis, ScheduledArrival.Basis.timetable)
        val oneWay = route(""""w":{"p":[{"d":0,"half":1,"t":[1040]}]}""").fillIn(allWaiting, uid = "TPE1", now = at("17:10"))
        XCTAssertNotNil(oneWay[4]?.scheduledValue)
        XCTAssertEqual(oneWay[5], ArrivalState.NotDeparted(null))
    }

    /// 從中途站發車的班次，前面的站不會有這班車
    @Test
    fun testDepartureFromMiddleStop(): Unit = runBlocking {
        val result = route(""""w":{"p":[{"d":0,"i":1,"n":"乙站","t":[1040]},{"d":0,"t":[1055]}]}""")
            .fillIn(allWaiting, uid = "TPE1", now = at("17:10"))
        XCTAssertEqual(scheduled(result, 1).departure, at("17:35"))
        XCTAssertEqual(scheduled(result, 2).departure, at("17:20"))
        XCTAssertEqual(scheduled(result, 2).origin, "乙站")
    }

    /// 前一班已經開走（後面的站有即時預估）：起站要看再下一班
    @Test
    fun testSkipsRunAlreadyOnTheRoad(): Unit = runBlocking {
        val s = route(""""w":{"p":[{"d":0,"t":[1040,1060]}]}""")
        val states = allWaiting.toMutableMap()
        states[3] = ArrivalState.Seconds(120)   // 17:21 時，17:20 開的車再 2 分鐘到第 3 站
        states[4] = ArrivalState.Seconds(240)
        val result = s.fillIn(states, uid = "TPE1", now = at("17:21"))
        XCTAssertEqual(scheduled(result, 1).departure, at("17:40"))
        XCTAssertEqual(result[3], ArrivalState.Seconds(120), "官方有預估就不動")
    }

    /// 剛過發車時間、車還沒動：到站時間從現在起算
    @Test
    fun testLateDeparture(): Unit = runBlocking {
        val result = route(""""w":{"p":[{"d":0,"t":[1040,1060]}]}""").fillIn(allWaiting, uid = "TPE1", now = at("17:22"))
        XCTAssertEqual(scheduled(result, 3).departure, at("17:20"))
        XCTAssertEqual(scheduled(result, 3).arrival, at("17:25"))
        XCTAssertNil(ArrivalState.Scheduled(scheduled(result, 3)).departureText(now = at("17:22")))
    }

    @Test
    fun testHolidayAndWeekdayLimits(): Unit = runBlocking {
        val s = route(""""w":{"p":[{"d":0,"w":[4],"t":[600]},{"d":0,"t":[660]}]},"h":{"p":[{"d":0,"t":[720]}]}""")
        fun next(day: String): Instant { return scheduled(s.fillIn(allWaiting, uid = "TPE1", now = at("09:00", day = day)), 1).departure }
        XCTAssertEqual(next("2026-12-14"), at("11:00"), "星期一沒有只開星期五的班次")
        XCTAssertEqual(next("2026-12-18"), at("10:00", day = "2026-12-18"))
        XCTAssertEqual(next("2026-12-19"), at("12:00", day = "2026-12-19"), "星期六用假日班表")
        XCTAssertEqual(next("2026-12-25"), at("12:00", day = "2026-12-25"), "行憲紀念日是星期五，用假日班表")
        XCTAssertEqual(next("2027-02-06"), at("11:00", day = "2027-02-06"), "補班的星期六用平日班表")
    }

    /// 跨午夜的末班車（00:05）屬於前一天的班表
    @Test
    fun testAfterMidnight(): Unit = runBlocking {
        val s = route(""""w":{"p":[{"d":0,"t":[1410,1445]}]}""")
        XCTAssertEqual(scheduled(s.fillIn(allWaiting, uid = "TPE1", now = at("23:50")), 1).departure, at("00:05", day = "2026-12-15"))
        XCTAssertEqual(scheduled(s.fillIn(allWaiting, uid = "TPE1", now = at("00:01", day = "2026-12-15")), 1).departure,
                       at("00:05", day = "2026-12-15"))
        XCTAssertEqual(s.fillIn(allWaiting, uid = "TPE1", now = at("00:30", day = "2026-12-13"))[1], ArrivalState.NotDeparted(null), "假日沒有班次")
    }

    /// 只公告班距、也沒有歷史紀錄：首班前是首班車，之後用班距推算，不會只顯示未發車
    @Test
    fun testHeadwayRoute(): Unit = runBlocking {
        val s = route(""""w":{"p":[{"d":0,"t":[1260,1290,1320]}],"k":[["p",10,14],["o",15,20]],"f":330,"l":1320}""")
        val first = scheduled(s.fillIn(allWaiting, uid = "TPE1", now = at("05:00")), 1)
        XCTAssertEqual(first.departure, at("05:30"))
        XCTAssertEqual(first.basis, ScheduledArrival.Basis.timetable)
        XCTAssertEqual(s.headwayText(uid = "TPE1", now = at("14:00")), "15–20 分")
        XCTAssertEqual(s.headwayText(uid = "TPE1", now = at("08:00")), "10–14 分")
        // 路上沒有車：不知道等了多久，當成等到一半（平均 17.5 分的一半）
        val idle = scheduled(s.fillIn(allWaiting, uid = "TPE1", now = at("14:00")), 1)
        XCTAssertEqual(idle.basis, ScheduledArrival.Basis.estimate)
        XCTAssertEqual(idle.departure.timeIntervalSince(at("14:00")), 8.75 * 60, 1)
        XCTAssertEqual(ArrivalState.Scheduled(idle).display().note, "尚未發車")
        // 上一班 13:56 開走（去程第 4 站離起站 5 分，還有 1 分到）：接著用班距
        val moving = allWaiting.toMutableMap()
        moving[4] = ArrivalState.Seconds(60)
        val next = scheduled(s.fillIn(moving, uid = "TPE1", now = at("14:00")), 1)
        XCTAssertEqual(next.departure.timeIntervalSince(at("13:56")), 17.5 * 1.15 * 60, 1)
        // 晚上是固定班次
        val night = scheduled(s.fillIn(allWaiting, uid = "TPE1", now = at("21:05")), 1)
        XCTAssertEqual(night.departure, at("21:30"))
        XCTAssertEqual(night.basis, ScheduledArrival.Basis.timetable)
    }

    /// 路上車輛的預估時間每次更新都差一點：推算的下一班發車時間不跟著跳（557 08:26 → 08:28 → 08:29）
    @Test
    fun testShownDepartureStaysPut(): Unit = runBlocking {
        val s = route(""""w":{"k":[["o",15,20]],"f":330,"l":1320}""")
        fun departure(eta: Map<Int, Int>, now: Instant): Instant {
            val states = allWaiting.toMutableMap()
            for ((stop, seconds) in eta) { states[stop] = ArrivalState.Seconds(seconds) }
            return scheduled(s.fillIn(states, uid = "TPE1", now = now), 1).departure
        }
        // 上一班 13:56 開走：下一班 13:56 + 20.125 分
        val shown = departure(mapOf(4 to 60), at("14:00"))
        XCTAssertEqual(shown.timeIntervalSince(at("13:56")), 17.5 * 1.15 * 60, 1)
        // 同一台車的預估多了一分多鐘：上一班看起來晚了一分多開，下一班時間不變
        XCTAssertEqual(departure(mapOf(4 to 140), at("14:00").adding(20.0)), shown)
        // 真的開走了（起站下一站有車）：換成再下一班
        val after = departure(mapOf(2 to 20, 3 to 140, 4 to 260), shown.adding(40.0))
        XCTAssertGreaterThan(after.timeIntervalSince(shown), 10 * 60)
    }

    /// 上次顯示的發車時間什麼時候不再沿用
    @Test
    fun testKeepsShownDeparture(): Unit = runBlocking {
        val shown = at("08:26")
        XCTAssertTrue(BusTimetable.keepsShown(shown, at("08:29"), at("08:21"), at("08:20")))
        XCTAssertFalse(BusTimetable.keepsShown(shown, at("08:31"), at("08:21"), at("08:20")), "差太多")
        // 過了發車時間還沒開：先維持原本的時間（畫面顯示「已到發車時間」），不會每次更新都往後推兩分鐘
        XCTAssertTrue(BusTimetable.keepsShown(shown, at("08:29"), at("08:21"), at("08:27")))
        XCTAssertFalse(BusTimetable.keepsShown(shown, at("08:31"), at("08:21"), at("08:29")), "晚太久了")
        XCTAssertFalse(BusTimetable.keepsShown(shown, at("08:29"), at("08:25"), at("08:27")), "這班已經開走")
    }

    /// 尖峰 6–8 分一班、另外列了幾個固定時刻：那只是其中幾班，中間還有班距車
    @Test
    fun testFixedTripsAmongFrequentBuses(): Unit = runBlocking {
        val s = route(""""w":{"p":[{"d":0,"t":[1018,1052]}],"k":[["p",6,8]],"f":330}""")
        val next = scheduled(s.fillIn(allWaiting, uid = "TPE1", now = at("17:10")), 1)
        XCTAssertLessThan(next.departure, at("17:20"))
    }

    /// 只公告班距，但過去幾天都固定 14:05、14:15、14:35 開：用這個規律
    @Test
    fun testUsualDepartures(): Unit = runBlocking {
        val s = route(""""w":{"k":[["a",10,20]],"f":330,"a":[[845,855,875],[850,870]]}""")
        val next = scheduled(s.fillIn(allWaiting, uid = "TPE1", now = at("14:10")), 3)
        XCTAssertEqual(next.basis, ScheduledArrival.Basis.history)
        XCTAssertEqual(next.departure, at("14:15"))
        XCTAssertEqual(next.arrival, at("14:18"))
        XCTAssertEqual(next.origin, "甲站")
        // 返程用返程自己的規律，不是等去程的車
        val back = scheduled(s.fillIn(allWaiting, uid = "TPE1", now = at("14:20")), 6)
        XCTAssertEqual(back.departure, at("14:30"))
        XCTAssertEqual(back.origin, "丁站")
        XCTAssertEqual(ArrivalState.Scheduled(next).departureText(now = at("14:10")), "14:15 發車")
    }

    /// 今天的上一班和平常對不上：用上一班加平常的班距。早該開了還沒開：當成馬上開
    @Test
    fun testUsualDeparturesOffSchedule(): Unit = runBlocking {
        val usual = listOf("14:00", "14:10", "14:20", "14:30").map { at(it) }
        XCTAssertNil(BusTimetable.offScheduleStart(usual, lastStart = at("14:10"), now = at("14:12")), "對得上就照常態時刻")
        XCTAssertEqual(BusTimetable.offScheduleStart(usual, lastStart = at("14:15"), now = at("14:16")), at("14:25"))
        val s = route(""""w":{"a":[[840,850,860,870],[]]}""")
        XCTAssertEqual(scheduled(s.fillIn(allWaiting, uid = "TPE1", now = at("14:12")), 1).departure, at("14:14"))
        XCTAssertEqual(s.fillIn(allWaiting, uid = "TPE1", now = at("14:40"))[1], ArrivalState.NotDeparted(null))
    }

    /// 平常固定從中途站發車的班次：前面的站等下一班從起站開的
    @Test
    fun testUsualDepartureFromMiddleStop(): Unit = runBlocking {
        val s = route(""""w":{"k":[["a",10,20]],"f":330,"a":[[870],[]],"b":[{"d":0,"i":2,"n":"丙站","t":[855]}]}""")
        val result = s.fillIn(allWaiting, uid = "TPE1", now = at("14:05"))
        XCTAssertEqual(scheduled(result, 3).departure, at("14:15"))
        XCTAssertEqual(scheduled(result, 3).origin, "丙站")
        XCTAssertEqual(scheduled(result, 3).basis, ScheduledArrival.Basis.history)
        XCTAssertEqual(scheduled(result, 4).arrival, at("14:17"))
        for (stop in listOf(1, 2)) {
            XCTAssertEqual(scheduled(result, stop).departure, at("14:30"))
            XCTAssertEqual(scheduled(result, stop).origin, "甲站")
        }
    }

    /// 公告從中途站發車的班次：到站時間用平常實際開的時間；和起站開的班次比，先到的才是下一班
    @Test
    fun testPublishedDepartureFromMiddleStop(): Unit = runBlocking {
        val late = route(""""w":{"p":[{"d":0,"i":1,"n":"乙站","t":[1040]}],"b":[{"d":0,"i":1,"n":"乙站","t":[1042]}]}""")
            .fillIn(allWaiting, uid = "TPE1", now = at("17:10"))
        XCTAssertEqual(late[1], ArrivalState.NotDeparted(null), "起站沒有這班車")
        XCTAssertEqual(scheduled(late, 2).arrival, at("17:20"))
        XCTAssertEqual(scheduled(late, 3).arrival, at("17:24"))
        // 17:20 從起站開的車 17:23 才到第 3 站，17:21 從第 3 站開的先到
        val both = route(""""w":{"p":[{"d":0,"t":[1040]},{"d":0,"i":2,"n":"丙站","t":[1041]}]}""")
            .fillIn(allWaiting, uid = "TPE1", now = at("17:10"))
        XCTAssertEqual(scheduled(both, 2).departure, at("17:20"))
        XCTAssertEqual(scheduled(both, 3).departure, at("17:21"))
        XCTAssertEqual(scheduled(both, 4).arrival, at("17:23"))
    }

    /// 平常不一定會開的班次：推算照舊，路線頁與站牌頁標「不一定開」，收藏與小工具維持「尚未發車」
    @Test
    fun testUnsureDepartures(): Unit = runBlocking {
        // 公告班次：17:20 不一定開、17:40 平常都有
        val fixed = route(""""w":{"p":[{"d":0,"t":[1040,1060],"u":[1040]}]}""")
        val first = fixed.fillIn(allWaiting, uid = "TPE1", now = at("17:10"))
        XCTAssertTrue(scheduled(first, 3).isUnsure)
        XCTAssertEqual(scheduled(first, 3).arrival, at("17:23"))
        XCTAssertTrue(scheduled(first, 6).isUnsure, "接著開的返程也一樣")
        XCTAssertFalse(scheduled(fixed.fillIn(allWaiting, uid = "TPE1", now = at("17:30")), 3).isUnsure)

        val state = ArrivalState.Scheduled(scheduled(first, 3))
        XCTAssertEqual(state.display(now = at("17:10"), marksUnsure = true),
                       ArrivalDisplay(text = "預估13分", unit = null, tone = ArrivalTone.normal, note = "不一定開", isUnsure = true))
        XCTAssertEqual(state.display(now = at("17:10")), ArrivalDisplay(text = "預估13分", unit = null, tone = ArrivalTone.normal, note = "尚未發車"))
        XCTAssertEqual(state.spokenText(now = at("17:10"), marksUnsure = true), "17:20 發車，預估 13 分鐘後到站，這班車平常不一定會開")
        XCTAssertEqual(state.spokenText(now = at("17:10")), "17:20 發車，預估 13 分鐘後到站")

        // 常態發車時刻：從起站開的寫在 u，從中途站開的寫在自己那一筆
        val usual = route(""""w":{"k":[["a",10,20]],"f":330,"a":[[870],[]],"u":[[870],[]],"b":[{"d":0,"i":2,"n":"丙站","t":[855]}]}""")
            .fillIn(allWaiting, uid = "TPE1", now = at("14:05"))
        XCTAssertTrue(scheduled(usual, 1).isUnsure)
        XCTAssertFalse(scheduled(usual, 3).isUnsure)
        val middle = route(""""w":{"k":[["a",10,20]],"f":330,"a":[[870],[]],"b":[{"d":0,"i":2,"n":"丙站","t":[855],"u":[855]}]}""")
            .fillIn(allWaiting, uid = "TPE1", now = at("14:05"))
        XCTAssertFalse(scheduled(middle, 1).isUnsure)
        XCTAssertTrue(scheduled(middle, 3).isUnsure)
    }

    /// 公告的返程班次平常都沒開（資料裡留空的）：不能改成等去程的車開過來
    @Test
    fun testReturnWithoutActualTrips(): Unit = runBlocking {
        val result = route(""""w":{"p":[{"d":0,"t":[1040]},{"d":1,"t":[]}]}""").fillIn(allWaiting, uid = "TPE1", now = at("17:10"))
        XCTAssertNotNil(result[4]?.scheduledValue)
        XCTAssertEqual(result[5], ArrivalState.NotDeparted(null))
    }

    /// 有公告時刻：發車時間寫公告的，到站時間用平常實際開的時間（17:20 的班次平常 17:22 才開）
    @Test
    fun testPublishedDepartureUsuallyLate(): Unit = runBlocking {
        val s = route(""""w":{"p":[{"d":0,"t":[1040]}],"a":[[1042],[]]}""")
        val result = s.fillIn(allWaiting, uid = "TPE1", now = at("17:10"))
        XCTAssertEqual(scheduled(result, 1).arrival, at("17:20"))
        XCTAssertEqual(scheduled(result, 3).departure, at("17:20"))
        XCTAssertEqual(scheduled(result, 3).arrival, at("17:25"))
        XCTAssertEqual(scheduled(result, 3).basis, ScheduledArrival.Basis.timetable)
    }

    /// 同一班還沒發車的車，後面的站不會比前面的站早到（557：20:18 發車）。
    /// 同一個時間點看，倒數分鐘數也一樣由小到大。
    @Test
    fun testCountdownNeverDecreasesAlongTheRoute(): Unit = runBlocking {
        val timetable = XCTUnwrap(BusTimetableStore.shared.timetable(uid = "TPE17333"))
        val waiting = ((timetable.stops.flatten()).toSet().map { Pair(it, ArrivalState.NotDeparted(null) as ArrivalState) }).toMap()
        for (minute in 6 * 60 until 23 * 60 step 7) {
            val now = at("00:00").adding((minute).toDouble() * 60)
            val result = timetable.predictions(states = waiting, now = now, calendar = BusTimetableStore.shared.calendar)
            for (stops in timetable.stops) {
                val arrivals = stops.mapNotNull { result[it] }
                XCTAssertEqual(arrivals.map { it.arrival }, arrivals.map { it.arrival }.sorted(), "${minute} 分")
                for (later in listOf(0.0, 25.0, 61.0)) {
                    val minutes = arrivals.map { it.minutesLeft(now = now.adding(later)) }
                    XCTAssertEqual(minutes, minutes.sorted(), "${minute} 分")
                }
            }
        }
        XCTAssertNotNil(timetable.predictions(states = waiting, now = at("20:02"), calendar = BusTimetableStore.shared.calendar)[timetable.stops[0][0]])
    }

    /// 已發車、有官方狀態、沒有時刻表的路線都維持原樣
    @Test
    fun testLeavesOtherStatesAlone(): Unit = runBlocking {
        val s = route(""""w":{"p":[{"d":0,"t":[1040]}]}""")
        val states: Map<Int, ArrivalState> = mapOf(1 to ArrivalState.LastBusPassed, 2 to ArrivalState.NotOperating, 3 to ArrivalState.NoStop, 4 to ArrivalState.Seconds(30))
        XCTAssertEqual(s.fillIn(states, uid = "TPE1", now = at("17:10")), states)
        XCTAssertEqual(s.fillIn(allWaiting, uid = "TPE999", now = at("17:10")), allWaiting)
        XCTAssertEqual(s.fillIn(allWaiting, uid = "TPE1", now = at("18:00")), allWaiting, "今天沒有班次了")
    }

    /// 排序：推算的班次和即時到站的車一起依時間排，沒有時間的「未發車」在後面
    @Test
    fun testSortOrder(): Unit = runBlocking {
        val soon = ArrivalState.Scheduled(ScheduledArrival(departure = Instant.now().adding(60), arrival = Instant.now().adding(300), origin = ""))
        XCTAssertLessThan(ArrivalState.Seconds(120).sortValue, soon.sortValue)
        XCTAssertLessThan(soon.sortValue, ArrivalState.Seconds(1440).sortValue)
        XCTAssertLessThan(soon.sortValue, ArrivalState.NotDeparted(null).sortValue)
    }

    // MARK: 內建檔

    @Test
    fun testBundledTimetable(): Unit = runBlocking {
        val s = BusTimetableStore.shared
        XCTAssertFalse(s.updatedOn.isEmpty())
        XCTAssertTrue(s.calendar.daysOff.contains(20261225))
        // 0東：平日 25 班（含 2 班狗狗友善公車），首班 06:00、末班 21:30
        val east = XCTUnwrap(s.timetable(uid = "TPE10841"))
        val times = XCTUnwrap(east.weekday?.trips?.firstOrNull()?.times)
        XCTAssertEqual(times.count, 25)
        XCTAssertEqual(times.firstOrNull(), 360)
        XCTAssertEqual(times.lastOrNull(), 1290)
        XCTAssertEqual(east.stops.count, 2)
        XCTAssertEqual(east.stops[0].count, east.segments[0].count + 1)
        XCTAssertEqual(s.calendar.hourlyPace.map { it.count }, listOf(24, 24))
        // 307 只公告班距，一天的常態發車時刻有上百班
        val line307 = XCTUnwrap(s.timetable(uid = "TPE16111"))
        XCTAssertGreaterThan(line307.weekday?.usual?.firstOrNull()?.count ?: 0, 100)
        // 788海科館：公告把往返的時刻寫在一起，去程不能有返程的 07:00、11:00、15:30
        val line788 = XCTUnwrap(s.timetable(uid = "NWT17501")?.weekday?.trips)
        XCTAssertEqual(line788.filter { it.direction == 0 }.map { it.times }, listOf(listOf(500, 740, 1015)))
        XCTAssertEqual(line788.filter { it.direction == 1 }.map { it.times }, listOf(listOf(420, 660, 930)))
        // 789區返程大多從第 24 站發車；551 平日第一班也不從起站開
        val line789 = XCTUnwrap(s.timetable(uid = "NWT17865")?.weekday)
        XCTAssertTrue((line789.trips ?: emptyList()).any { it.direction == 1 && it.startIndex == 23 && it.startName == "北基大仁街" })
        XCTAssertGreaterThan(line789.usualMiddle?.firstOrNull { it.direction == 1 && it.startIndex == 23 }?.times?.count ?: 0, 4)
        val line551 = XCTUnwrap(s.timetable(uid = "TPE11114")?.weekday?.trips)
        XCTAssertEqual(line551.firstOrNull { it.times.contains(330) }?.startIndex, 5)
        // 每段都有平日、假日各時段的行車時間
        XCTAssertEqual(s.calendar.rideBands.count, 24)
        val periods = s.calendar.rideBands.max() + 1
        XCTAssertEqual(line307.rides?.map { it.length }, line307.segments.map { it.count * periods * 2 })
        // 225：爬蟲把路線號碼當成 02:25 的班次，內建檔不能有
        val line225 = XCTUnwrap(s.timetable(uid = "TPE10443"))
        XCTAssertFalse((line225.weekday?.trips ?: emptyList()).any { it.times.contains(145) })
    }
}
