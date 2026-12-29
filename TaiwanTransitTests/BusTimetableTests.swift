import XCTest
@testable import TaiwanTransit

/// 未發車時依公告時刻表推算發車與到站時間。
final class BusTimetableTests: XCTestCase {
    /// 2026-12-14（星期一）的某個時間
    private func at(_ hhmm: String, day: String = "2026-12-14") -> Date {
        ISO8601DateFormatter().date(from: "\(day)T\(hhmm):00+08:00")!
    }

    /// 各小時的行車時間倍率：平日中午 0.88，其他都是 1
    private static let pace = "#pace\t" + (0..<24).map { $0 == 12 ? "0.88" : "1" }.joined(separator: ",")
        + ";" + Array(repeating: "1", count: 24).joined(separator: ",")

    private func store(_ lines: String...) -> BusTimetableStore {
        BusTimetableStore(data: Data((["#date\t2026-12-14", "#holidays\t+20261225 -20270206", Self.pace] + lines).joined(separator: "\n").utf8))
    }

    /// 去程 4 站（每段 60、120、120 秒），返程 3 站（每段 100 秒），終點停 60 秒
    private func route(_ body: String) -> BusTimetableStore {
        store(#"TPE1\#t{"s":[[1,2,3,4],[5,6,7]],"t":[[60,120,120],[100,100]],"g":60,"o":["甲站","丁站"],\#(body)}"#)
    }

    private let allWaiting: [Int: ArrivalState] = Dictionary(uniqueKeysWithValues: (1...7).map { ($0, .notDeparted(nil)) })

    private func scheduled(_ states: [Int: ArrivalState], _ stop: Int, file: StaticString = #filePath, line: UInt = #line) throws -> ScheduledArrival {
        try XCTUnwrap(states[stop]?.scheduledValue, "第 \(stop) 站沒有推算結果", file: file, line: line)
    }

    /// 使用者的例子：12:00 從端點站發車，第三站加上行車時間
    func testNextDepartureAndArrival() throws {
        let s = route(#""w":{"p":[{"d":0,"t":[660,720,780]}]}"#)
        // 17:20 是尖峰，行車時間就是基準值；這裡用 17 點多的班次驗證
        let evening = route(#""w":{"p":[{"d":0,"t":[1040,1060]}]}"#)
        let result = evening.fillIn(allWaiting, uid: "TPE1", now: at("17:10"))
        XCTAssertEqual(try scheduled(result, 1).departure, at("17:20"))
        XCTAssertEqual(try scheduled(result, 1).arrival, at("17:20"))
        XCTAssertEqual(try scheduled(result, 1).origin, "甲站")
        XCTAssertEqual(try scheduled(result, 3).arrival, at("17:23"))

        // 12:00 離峰：行車時間比尖峰短
        let noon = try scheduled(s.fillIn(allWaiting, uid: "TPE1", now: at("11:50")), 3)
        XCTAssertEqual(noon.departure, at("12:00"))
        XCTAssertEqual(noon.arrival.timeIntervalSince(at("12:00")), 180 * 0.88, accuracy: 1)
        // 12:02:38 到站：11:50 看是倒數 12 分；時間到了還沒發車，最少顯示 1 分
        XCTAssertEqual(ArrivalState.scheduled(noon).display(now: at("11:50")), ArrivalDisplay(text: "預估12分", unit: nil, tone: .normal, note: "尚未發車"))
        XCTAssertEqual(ArrivalState.scheduled(noon).display(now: at("12:05")).text, "預估1分")
    }

    /// 各段在各時段的行車時間：開到 18 點以後的那一段就換成 18 點的；沒有紀錄的方向用平均值
    func testRideTimesByPeriod() throws {
        XCTAssertEqual(BusTimetable.rideSeconds(UInt8(ascii: "#")), 5, accuracy: 0.001)
        XCTAssertEqual(BusTimetable.rideSeconds(UInt8(ascii: "}")), 1500, accuracy: 0.001)
        // 反斜線跳過，前後兩個字元是相鄰的兩級
        XCTAssertEqual(BusTimetable.rideSeconds(UInt8(ascii: "]")) / BusTimetable.rideSeconds(UInt8(ascii: "[")), pow(300, 1.0 / 89), accuracy: 0.0001)

        // 17 點是時段 1，其他是時段 0；依序是平日 0、平日 1、假日 0、假日 1，每段 J＝60.9 秒、U＝123.2 秒
        let bands = "#bands\t" + (0..<24).map { $0 == 17 ? "1" : "0" }.joined(separator: ",")
        let s = store(bands, #"TPE1\#t{"s":[[1,2,3,4],[5,6,7]],"t":[[60,120,120],[100,100]],"r":["JJJUUU######",""],"g":60,"o":["甲站","丁站"],"w":{"p":[{"d":0,"t":[1077]}]},"h":{"p":[{"d":0,"t":[1077]}]}}"#)
        let result = s.fillIn(allWaiting, uid: "TPE1", now: at("17:50"))
        XCTAssertEqual(try scheduled(result, 3).arrival.timeIntervalSince(at("17:57")), 246.4, accuracy: 0.5)
        XCTAssertEqual(try scheduled(result, 4).arrival.timeIntervalSince(at("17:57")), 307.3, accuracy: 0.5)
        XCTAssertEqual(try scheduled(result, 6).arrival.timeIntervalSince(at("17:57")), 307.3 + 60 + 100, accuracy: 0.5)
        let holiday = s.fillIn(allWaiting, uid: "TPE1", now: at("17:50", day: "2026-12-19"))
        XCTAssertEqual(try scheduled(holiday, 4).arrival.timeIntervalSince(at("17:57", day: "2026-12-19")), 15, accuracy: 0.1)
    }

    /// 返程沒有自己的班表：去程全程＋終點停留之後接著開
    func testReturnContinuesFromOutbound() throws {
        let result = route(#""w":{"p":[{"d":0,"t":[1040]}]}"#).fillIn(allWaiting, uid: "TPE1", now: at("17:10"))
        let stop = try scheduled(result, 6)
        XCTAssertEqual(stop.departure, at("17:20"))
        XCTAssertEqual(stop.origin, "甲站")
        XCTAssertEqual(stop.arrival.timeIntervalSince(stop.departure), 300 + 60 + 100, accuracy: 1)
        XCTAssertEqual(ArrivalState.scheduled(stop).display.note, "尚未發車")
    }

    /// 返程有自己的班表就用返程的；去程標明單程時不接返程
    func testReturnTimetableAndOneWay() throws {
        let both = route(#""w":{"p":[{"d":0,"t":[1040]},{"d":1,"t":[1050]}]}"#).fillIn(allWaiting, uid: "TPE1", now: at("17:10"))
        XCTAssertEqual(try scheduled(both, 5).departure, at("17:30"))
        XCTAssertEqual(try scheduled(both, 5).origin, "丁站")
        XCTAssertEqual(try scheduled(both, 5).basis, .timetable)
        let oneWay = route(#""w":{"p":[{"d":0,"half":1,"t":[1040]}]}"#).fillIn(allWaiting, uid: "TPE1", now: at("17:10"))
        XCTAssertNotNil(oneWay[4]?.scheduledValue)
        XCTAssertEqual(oneWay[5], .notDeparted(nil))
    }

    /// 從中途站發車的班次，前面的站不會有這班車
    func testDepartureFromMiddleStop() throws {
        let result = route(#""w":{"p":[{"d":0,"i":1,"n":"乙站","t":[1040]},{"d":0,"t":[1055]}]}"#)
            .fillIn(allWaiting, uid: "TPE1", now: at("17:10"))
        XCTAssertEqual(try scheduled(result, 1).departure, at("17:35"))
        XCTAssertEqual(try scheduled(result, 2).departure, at("17:20"))
        XCTAssertEqual(try scheduled(result, 2).origin, "乙站")
    }

    /// 前一班已經開走（後面的站有即時預估）：起站要看再下一班
    func testSkipsRunAlreadyOnTheRoad() throws {
        let s = route(#""w":{"p":[{"d":0,"t":[1040,1060]}]}"#)
        var states = allWaiting
        states[3] = .seconds(120)   // 17:21 時，17:20 開的車再 2 分鐘到第 3 站
        states[4] = .seconds(240)
        let result = s.fillIn(states, uid: "TPE1", now: at("17:21"))
        XCTAssertEqual(try scheduled(result, 1).departure, at("17:40"))
        XCTAssertEqual(result[3], .seconds(120), "官方有預估就不動")
    }

    /// 剛過發車時間、車還沒動：到站時間從現在起算
    func testLateDeparture() throws {
        let result = route(#""w":{"p":[{"d":0,"t":[1040,1060]}]}"#).fillIn(allWaiting, uid: "TPE1", now: at("17:22"))
        XCTAssertEqual(try scheduled(result, 3).departure, at("17:20"))
        XCTAssertEqual(try scheduled(result, 3).arrival, at("17:25"))
        XCTAssertNil(ArrivalState.scheduled(try scheduled(result, 3)).departureText(now: at("17:22")))
    }

    func testHolidayAndWeekdayLimits() throws {
        let s = route(#""w":{"p":[{"d":0,"w":[4],"t":[600]},{"d":0,"t":[660]}]},"h":{"p":[{"d":0,"t":[720]}]}"#)
        func next(_ day: String) throws -> Date { try scheduled(s.fillIn(allWaiting, uid: "TPE1", now: at("09:00", day: day)), 1).departure }
        XCTAssertEqual(try next("2026-12-14"), at("11:00"), "星期一沒有只開星期五的班次")
        XCTAssertEqual(try next("2026-12-18"), at("10:00", day: "2026-12-18"))
        XCTAssertEqual(try next("2026-12-19"), at("12:00", day: "2026-12-19"), "星期六用假日班表")
        XCTAssertEqual(try next("2026-12-25"), at("12:00", day: "2026-12-25"), "行憲紀念日是星期五，用假日班表")
        XCTAssertEqual(try next("2027-02-06"), at("11:00", day: "2027-02-06"), "補班的星期六用平日班表")
    }

    /// 跨午夜的末班車（00:05）屬於前一天的班表
    func testAfterMidnight() throws {
        let s = route(#""w":{"p":[{"d":0,"t":[1410,1445]}]}"#)
        XCTAssertEqual(try scheduled(s.fillIn(allWaiting, uid: "TPE1", now: at("23:50")), 1).departure, at("00:05", day: "2026-12-15"))
        XCTAssertEqual(try scheduled(s.fillIn(allWaiting, uid: "TPE1", now: at("00:01", day: "2026-12-15")), 1).departure,
                       at("00:05", day: "2026-12-15"))
        XCTAssertEqual(s.fillIn(allWaiting, uid: "TPE1", now: at("00:30", day: "2026-12-13"))[1], .notDeparted(nil), "假日沒有班次")
    }

    /// 只公告班距、也沒有歷史紀錄：首班前是首班車，之後用班距推算，不會只顯示未發車
    func testHeadwayRoute() throws {
        let s = route(#""w":{"p":[{"d":0,"t":[1260,1290,1320]}],"k":[["p",10,14],["o",15,20]],"f":330,"l":1320}"#)
        let first = try scheduled(s.fillIn(allWaiting, uid: "TPE1", now: at("05:00")), 1)
        XCTAssertEqual(first.departure, at("05:30"))
        XCTAssertEqual(first.basis, .timetable)
        XCTAssertEqual(s.headwayText(uid: "TPE1", now: at("14:00")), "15–20 分")
        XCTAssertEqual(s.headwayText(uid: "TPE1", now: at("08:00")), "10–14 分")
        // 路上沒有車：不知道等了多久，當成等到一半（平均 17.5 分的一半）
        let idle = try scheduled(s.fillIn(allWaiting, uid: "TPE1", now: at("14:00")), 1)
        XCTAssertEqual(idle.basis, .estimate)
        XCTAssertEqual(idle.departure.timeIntervalSince(at("14:00")), 8.75 * 60, accuracy: 1)
        XCTAssertEqual(ArrivalState.scheduled(idle).display.note, "尚未發車")
        // 上一班 13:56 開走（去程第 4 站離起站 5 分，還有 1 分到）：接著用班距
        var moving = allWaiting
        moving[4] = .seconds(60)
        let next = try scheduled(s.fillIn(moving, uid: "TPE1", now: at("14:00")), 1)
        XCTAssertEqual(next.departure.timeIntervalSince(at("13:56")), 17.5 * 1.15 * 60, accuracy: 1)
        // 晚上是固定班次
        let night = try scheduled(s.fillIn(allWaiting, uid: "TPE1", now: at("21:05")), 1)
        XCTAssertEqual(night.departure, at("21:30"))
        XCTAssertEqual(night.basis, .timetable)
    }

    /// 路上車輛的預估時間每次更新都差一點：推算的下一班發車時間不跟著跳（557 08:26 → 08:28 → 08:29）
    func testShownDepartureStaysPut() throws {
        let s = route(#""w":{"k":[["o",15,20]],"f":330,"l":1320}"#)
        func departure(_ eta: [Int: Int], _ now: Date) throws -> Date {
            var states = allWaiting
            for (stop, seconds) in eta { states[stop] = .seconds(seconds) }
            return try scheduled(s.fillIn(states, uid: "TPE1", now: now), 1).departure
        }
        // 上一班 13:56 開走：下一班 13:56 + 20.125 分
        let shown = try departure([4: 60], at("14:00"))
        XCTAssertEqual(shown.timeIntervalSince(at("13:56")), 17.5 * 1.15 * 60, accuracy: 1)
        // 同一台車的預估多了一分多鐘：上一班看起來晚了一分多開，下一班時間不變
        XCTAssertEqual(try departure([4: 140], at("14:00").addingTimeInterval(20)), shown)
        // 真的開走了（起站下一站有車）：換成再下一班
        let after = try departure([2: 20, 3: 140, 4: 260], shown.addingTimeInterval(40))
        XCTAssertGreaterThan(after.timeIntervalSince(shown), 10 * 60)
    }

    /// 上次顯示的發車時間什麼時候不再沿用
    func testKeepsShownDeparture() {
        let shown = at("08:26")
        XCTAssertTrue(BusTimetable.keepsShown(shown, over: at("08:29"), lastStart: at("08:21"), now: at("08:20")))
        XCTAssertFalse(BusTimetable.keepsShown(shown, over: at("08:31"), lastStart: at("08:21"), now: at("08:20")), "差太多")
        // 過了發車時間還沒開：先維持原本的時間（畫面顯示「已到發車時間」），不會每次更新都往後推兩分鐘
        XCTAssertTrue(BusTimetable.keepsShown(shown, over: at("08:29"), lastStart: at("08:21"), now: at("08:27")))
        XCTAssertFalse(BusTimetable.keepsShown(shown, over: at("08:31"), lastStart: at("08:21"), now: at("08:29")), "晚太久了")
        XCTAssertFalse(BusTimetable.keepsShown(shown, over: at("08:29"), lastStart: at("08:25"), now: at("08:27")), "這班已經開走")
    }

    /// 尖峰 6–8 分一班、另外列了幾個固定時刻：那只是其中幾班，中間還有班距車
    func testFixedTripsAmongFrequentBuses() throws {
        let s = route(#""w":{"p":[{"d":0,"t":[1018,1052]}],"k":[["p",6,8]],"f":330}"#)
        let next = try scheduled(s.fillIn(allWaiting, uid: "TPE1", now: at("17:10")), 1)
        XCTAssertLessThan(next.departure, at("17:20"))
    }

    /// 只公告班距，但過去幾天都固定 14:05、14:15、14:35 開：用這個規律
    func testUsualDepartures() throws {
        let s = route(#""w":{"k":[["a",10,20]],"f":330,"a":[[845,855,875],[850,870]]}"#)
        let next = try scheduled(s.fillIn(allWaiting, uid: "TPE1", now: at("14:10")), 3)
        XCTAssertEqual(next.basis, .history)
        XCTAssertEqual(next.departure, at("14:15"))
        XCTAssertEqual(next.arrival, at("14:18"))
        XCTAssertEqual(next.origin, "甲站")
        // 返程用返程自己的規律，不是等去程的車
        let back = try scheduled(s.fillIn(allWaiting, uid: "TPE1", now: at("14:20")), 6)
        XCTAssertEqual(back.departure, at("14:30"))
        XCTAssertEqual(back.origin, "丁站")
        XCTAssertEqual(ArrivalState.scheduled(next).departureText(now: at("14:10")), "14:15 發車")
    }

    /// 今天的上一班和平常對不上：用上一班加平常的班距。早該開了還沒開：當成馬上開
    func testUsualDeparturesOffSchedule() throws {
        let usual = ["14:00", "14:10", "14:20", "14:30"].map { at($0) }
        XCTAssertNil(BusTimetable.offScheduleStart(usual, lastStart: at("14:10"), now: at("14:12")), "對得上就照常態時刻")
        XCTAssertEqual(BusTimetable.offScheduleStart(usual, lastStart: at("14:15"), now: at("14:16")), at("14:25"))
        let s = route(#""w":{"a":[[840,850,860,870],[]]}"#)
        XCTAssertEqual(try scheduled(s.fillIn(allWaiting, uid: "TPE1", now: at("14:12")), 1).departure, at("14:14"))
        XCTAssertEqual(s.fillIn(allWaiting, uid: "TPE1", now: at("14:40"))[1], .notDeparted(nil))
    }

    /// 平常固定從中途站發車的班次：前面的站等下一班從起站開的
    func testUsualDepartureFromMiddleStop() throws {
        let s = route(#""w":{"k":[["a",10,20]],"f":330,"a":[[870],[]],"b":[{"d":0,"i":2,"n":"丙站","t":[855]}]}"#)
        let result = s.fillIn(allWaiting, uid: "TPE1", now: at("14:05"))
        XCTAssertEqual(try scheduled(result, 3).departure, at("14:15"))
        XCTAssertEqual(try scheduled(result, 3).origin, "丙站")
        XCTAssertEqual(try scheduled(result, 3).basis, .history)
        XCTAssertEqual(try scheduled(result, 4).arrival, at("14:17"))
        for stop in [1, 2] {
            XCTAssertEqual(try scheduled(result, stop).departure, at("14:30"))
            XCTAssertEqual(try scheduled(result, stop).origin, "甲站")
        }
    }

    /// 公告從中途站發車的班次：到站時間用平常實際開的時間；和起站開的班次比，先到的才是下一班
    func testPublishedDepartureFromMiddleStop() throws {
        let late = route(#""w":{"p":[{"d":0,"i":1,"n":"乙站","t":[1040]}],"b":[{"d":0,"i":1,"n":"乙站","t":[1042]}]}"#)
            .fillIn(allWaiting, uid: "TPE1", now: at("17:10"))
        XCTAssertEqual(late[1], .notDeparted(nil), "起站沒有這班車")
        XCTAssertEqual(try scheduled(late, 2).arrival, at("17:20"))
        XCTAssertEqual(try scheduled(late, 3).arrival, at("17:24"))
        // 17:20 從起站開的車 17:23 才到第 3 站，17:21 從第 3 站開的先到
        let both = route(#""w":{"p":[{"d":0,"t":[1040]},{"d":0,"i":2,"n":"丙站","t":[1041]}]}"#)
            .fillIn(allWaiting, uid: "TPE1", now: at("17:10"))
        XCTAssertEqual(try scheduled(both, 2).departure, at("17:20"))
        XCTAssertEqual(try scheduled(both, 3).departure, at("17:21"))
        XCTAssertEqual(try scheduled(both, 4).arrival, at("17:23"))
    }

    /// 平常不一定會開的班次：推算照舊，路線頁與站牌頁標「不一定開」，收藏與小工具維持「尚未發車」
    func testUnsureDepartures() throws {
        // 公告班次：17:20 不一定開、17:40 平常都有
        let fixed = route(#""w":{"p":[{"d":0,"t":[1040,1060],"u":[1040]}]}"#)
        let first = fixed.fillIn(allWaiting, uid: "TPE1", now: at("17:10"))
        XCTAssertTrue(try scheduled(first, 3).isUnsure)
        XCTAssertEqual(try scheduled(first, 3).arrival, at("17:23"))
        XCTAssertTrue(try scheduled(first, 6).isUnsure, "接著開的返程也一樣")
        XCTAssertFalse(try scheduled(fixed.fillIn(allWaiting, uid: "TPE1", now: at("17:30")), 3).isUnsure)

        let state = ArrivalState.scheduled(try scheduled(first, 3))
        XCTAssertEqual(state.display(now: at("17:10"), marksUnsure: true),
                       ArrivalDisplay(text: "預估13分", unit: nil, tone: .normal, note: "不一定開", isUnsure: true))
        XCTAssertEqual(state.display(now: at("17:10")), ArrivalDisplay(text: "預估13分", unit: nil, tone: .normal, note: "尚未發車"))
        XCTAssertEqual(state.spokenText(now: at("17:10"), marksUnsure: true), "17:20 發車，預估 13 分鐘後到站，這班車平常不一定會開")
        XCTAssertEqual(state.spokenText(now: at("17:10")), "17:20 發車，預估 13 分鐘後到站")

        // 常態發車時刻：從起站開的寫在 u，從中途站開的寫在自己那一筆
        let usual = route(#""w":{"k":[["a",10,20]],"f":330,"a":[[870],[]],"u":[[870],[]],"b":[{"d":0,"i":2,"n":"丙站","t":[855]}]}"#)
            .fillIn(allWaiting, uid: "TPE1", now: at("14:05"))
        XCTAssertTrue(try scheduled(usual, 1).isUnsure)
        XCTAssertFalse(try scheduled(usual, 3).isUnsure)
        let middle = route(#""w":{"k":[["a",10,20]],"f":330,"a":[[870],[]],"b":[{"d":0,"i":2,"n":"丙站","t":[855],"u":[855]}]}"#)
            .fillIn(allWaiting, uid: "TPE1", now: at("14:05"))
        XCTAssertFalse(try scheduled(middle, 1).isUnsure)
        XCTAssertTrue(try scheduled(middle, 3).isUnsure)
    }

    /// 公告的返程班次平常都沒開（資料裡留空的）：不能改成等去程的車開過來
    func testReturnWithoutActualTrips() {
        let result = route(#""w":{"p":[{"d":0,"t":[1040]},{"d":1,"t":[]}]}"#).fillIn(allWaiting, uid: "TPE1", now: at("17:10"))
        XCTAssertNotNil(result[4]?.scheduledValue)
        XCTAssertEqual(result[5], .notDeparted(nil))
    }

    /// 有公告時刻：發車時間寫公告的，到站時間用平常實際開的時間（17:20 的班次平常 17:22 才開）
    func testPublishedDepartureUsuallyLate() throws {
        let s = route(#""w":{"p":[{"d":0,"t":[1040]}],"a":[[1042],[]]}"#)
        let result = s.fillIn(allWaiting, uid: "TPE1", now: at("17:10"))
        XCTAssertEqual(try scheduled(result, 1).arrival, at("17:20"))
        XCTAssertEqual(try scheduled(result, 3).departure, at("17:20"))
        XCTAssertEqual(try scheduled(result, 3).arrival, at("17:25"))
        XCTAssertEqual(try scheduled(result, 3).basis, .timetable)
    }

    /// 同一班還沒發車的車，後面的站不會比前面的站早到（557：20:18 發車）。
    /// 同一個時間點看，倒數分鐘數也一樣由小到大。
    func testCountdownNeverDecreasesAlongTheRoute() throws {
        let timetable = try XCTUnwrap(BusTimetableStore.shared.timetable(uid: "TPE17333"))
        let waiting = Dictionary(uniqueKeysWithValues: Set(timetable.stops.joined()).map { ($0, ArrivalState.notDeparted(nil)) })
        for minute in stride(from: 6 * 60, to: 23 * 60, by: 7) {
            let now = at("00:00").addingTimeInterval(Double(minute) * 60)
            let result = timetable.predictions(states: waiting, now: now, calendar: BusTimetableStore.shared.calendar)
            for stops in timetable.stops {
                let arrivals = stops.compactMap { result[$0] }
                XCTAssertEqual(arrivals.map(\.arrival), arrivals.map(\.arrival).sorted(), "\(minute) 分")
                for later in [0.0, 25, 61] {
                    let minutes = arrivals.map { $0.minutesLeft(now: now + later) }
                    XCTAssertEqual(minutes, minutes.sorted(), "\(minute) 分")
                }
            }
        }
        XCTAssertNotNil(timetable.predictions(states: waiting, now: at("20:02"), calendar: BusTimetableStore.shared.calendar)[timetable.stops[0][0]])
    }

    /// 已發車、有官方狀態、沒有時刻表的路線都維持原樣
    func testLeavesOtherStatesAlone() {
        let s = route(#""w":{"p":[{"d":0,"t":[1040]}]}"#)
        let states: [Int: ArrivalState] = [1: .lastBusPassed, 2: .notOperating, 3: .noStop, 4: .seconds(30)]
        XCTAssertEqual(s.fillIn(states, uid: "TPE1", now: at("17:10")), states)
        XCTAssertEqual(s.fillIn(allWaiting, uid: "TPE999", now: at("17:10")), allWaiting)
        XCTAssertEqual(s.fillIn(allWaiting, uid: "TPE1", now: at("18:00")), allWaiting, "今天沒有班次了")
    }

    /// 排序：推算的班次和即時到站的車一起依時間排，沒有時間的「未發車」在後面
    func testSortOrder() {
        let soon = ArrivalState.scheduled(ScheduledArrival(departure: Date() + 60, arrival: Date() + 300, origin: ""))
        XCTAssertLessThan(ArrivalState.seconds(120).sortValue, soon.sortValue)
        XCTAssertLessThan(soon.sortValue, ArrivalState.seconds(1440).sortValue)
        XCTAssertLessThan(soon.sortValue, ArrivalState.notDeparted(nil).sortValue)
    }

    // MARK: 內建檔

    func testBundledTimetable() throws {
        let s = BusTimetableStore.shared
        XCTAssertFalse(s.updatedOn.isEmpty)
        XCTAssertTrue(s.calendar.daysOff.contains(20261225))
        // 0東：平日 25 班（含 2 班狗狗友善公車），首班 06:00、末班 21:30
        let east = try XCTUnwrap(s.timetable(uid: "TPE10841"))
        let times = try XCTUnwrap(east.weekday?.trips?.first?.times)
        XCTAssertEqual(times.count, 25)
        XCTAssertEqual(times.first, 360)
        XCTAssertEqual(times.last, 1290)
        XCTAssertEqual(east.stops.count, 2)
        XCTAssertEqual(east.stops[0].count, east.segments[0].count + 1)
        XCTAssertEqual(s.calendar.hourlyPace.map(\.count), [24, 24])
        // 307 只公告班距，一天的常態發車時刻有上百班
        let line307 = try XCTUnwrap(s.timetable(uid: "TPE16111"))
        XCTAssertGreaterThan(line307.weekday?.usual?.first?.count ?? 0, 100)
        // 788海科館：公告把往返的時刻寫在一起，去程不能有返程的 07:00、11:00、15:30
        let line788 = try XCTUnwrap(s.timetable(uid: "NWT17501")?.weekday?.trips)
        XCTAssertEqual(line788.filter { $0.direction == 0 }.map(\.times), [[500, 740, 1015]])
        XCTAssertEqual(line788.filter { $0.direction == 1 }.map(\.times), [[420, 660, 930]])
        // 789區返程大多從第 24 站發車；551 平日第一班也不從起站開
        let line789 = try XCTUnwrap(s.timetable(uid: "NWT17865")?.weekday)
        XCTAssertTrue((line789.trips ?? []).contains { $0.direction == 1 && $0.startIndex == 23 && $0.startName == "北基大仁街" })
        XCTAssertGreaterThan(line789.usualMiddle?.first { $0.direction == 1 && $0.startIndex == 23 }?.times.count ?? 0, 4)
        let line551 = try XCTUnwrap(s.timetable(uid: "TPE11114")?.weekday?.trips)
        XCTAssertEqual(line551.first { $0.times.contains(330) }?.startIndex, 5)
        // 每段都有平日、假日各時段的行車時間
        XCTAssertEqual(s.calendar.rideBands.count, 24)
        let periods = (s.calendar.rideBands.max() ?? 0) + 1
        XCTAssertEqual(line307.rides?.map(\.utf8.count), line307.segments.map { $0.count * periods * 2 })
        // 225：爬蟲把路線號碼當成 02:25 的班次，內建檔不能有
        let line225 = try XCTUnwrap(s.timetable(uid: "TPE10443"))
        XCTAssertFalse((line225.weekday?.trips ?? []).contains { $0.times.contains(145) })
    }
}
