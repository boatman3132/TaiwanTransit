import XCTest
@testable import TaiwanTransit

/// 混合預估：官方預估和「最近一台車＋歷史行車時間」加權平均。數值要和 Android 的 BusArrivalBlendTests 一致。
final class BusArrivalBlendTests: XCTestCase {
    private let now = ISO8601DateFormatter().date(from: "2026-12-14T17:00:00+08:00")!

    /// 去程 5 站（每段 100、200、200、200 秒）、返程 2 站；17 點的倍率是 1.5，其他是 1
    private let store: BusTimetableStore = {
        let pace = (0..<24).map { $0 == 17 ? "1.5" : "1" }.joined(separator: ",")
        let route = #"TPE1\#t{"s":[[1,2,3,4,5],[6,7]],"t":[[100,200,200,200],[100]],"o":["甲站","戊站"]}"#
        return BusTimetableStore(data: Data("#pace\t\(pace);\(pace)\n\(route)".utf8))
    }()

    private func rides(_ buses: BusAtStop...) throws -> [Int: TimeInterval] {
        try XCTUnwrap(store.timetable(uid: "TPE1")).rideTimes(buses: buses, now: now, calendar: store.calendar)
    }

    private func bus(_ stop: Int, _ secondsAgo: Double, atStop: Bool) -> BusAtStop {
        BusAtStop(stopID: stop, time: now - secondsAgo, isAtStop: atStop)
    }

    func testRideTimes() throws {
        // 60 秒前進第 2 站：到第 3 站 200 × 1.5 − 60 秒，之後每站加 300 秒。已經到的站、返程沒有值
        XCTAssertEqual(try rides(bus(2, 60, atStop: true)), [3: 240, 4: 540, 5: 840])
        // 離站時間要再扣停站 35 秒
        XCTAssertEqual(try rides(bus(2, 60, atStop: false)), [3: 205, 4: 505, 5: 805])
        // 早就該到了：最少 0 秒
        XCTAssertEqual(try rides(bus(2, 500, atStop: true))[3], 0)
    }

    func testRideTimesUseNearestBus() throws {
        // 第 4 站之後看前面那台，之前看後面那台
        XCTAssertEqual(try rides(bus(2, 0, atStop: true), bus(4, 100, atStop: true)), [3: 300, 4: 600, 5: 200])
        // 同一站兩台：看比較晚回報的
        XCTAssertEqual(try rides(bus(2, 100, atStop: true), bus(2, 10, atStop: true))[3], 290)
    }

    func testRideTimesIgnoreWaitingAndStaleBuses() throws {
        XCTAssertEqual(try rides(bus(1, 30, atStop: true)), [:], "停在起站，不知道幾點開")
        XCTAssertEqual(try rides(bus(1, 30, atStop: false))[2], 120, "起站的離站時間就是發車時間，不扣停站")
        XCTAssertEqual(try rides(bus(2, 1200, atStop: true)), [:], "20 分鐘沒有回報")
        XCTAssertEqual(try rides(bus(99, 10, atStop: true)), [:], "不在這條路線上的站")
    }

    func testBlend() {
        XCTAssertEqual(BusTimetable.blend(official: 120, ride: 60), 84)    // 六成看推算
        XCTAssertEqual(BusTimetable.blend(official: 240, ride: 340), 298)  // 180 與 300 秒之間內插：0.575
        XCTAssertEqual(BusTimetable.blend(official: 600, ride: 800), 700)
        XCTAssertEqual(BusTimetable.blend(official: 3600, ride: 3500), 3565)
        // 快到了、太久以後、兩邊差太多：照官方的
        XCTAssertEqual(BusTimetable.blend(official: 59, ride: 0), 59)
        XCTAssertEqual(BusTimetable.blend(official: 3601, ride: 3500), 3601)
        XCTAssertEqual(BusTimetable.blend(official: 400, ride: 680), 549)
        XCTAssertEqual(BusTimetable.blend(official: 400, ride: 681), 400)
    }

    private func route(_ source: BusSource, _ id: String) -> BusRoute {
        BusRoute(source: source, providerID: id, name: "1", departure: "", destination: "", city: "", cityName: "", operatorName: "")
    }

    private func vehicle(_ stop: String, time: Date?) -> BusVehicle {
        BusVehicle(plate: "A", direction: 0, location: nil, stopID: stop, isAtStop: true, isAccessible: false, heading: nil, stopTime: time)
    }

    func testBlendArrivals() {
        let official: [String: ArrivalState] = ["1": .notDeparted(nil), "2": .seconds(500), "3": .seconds(300), "4": .noStop, "5": .seconds(900)]
        let expected: [String: ArrivalState] = ["1": .notDeparted(nil), "2": .seconds(500), "3": .seconds(267), "4": .noStop, "5": .seconds(870)]
        let taipei = store.blend(official, vehicles: [vehicle("2", time: now - 60)], route: route(.taipeiOpenData, "1"), now: now)
        XCTAssertEqual(taipei, expected)
        // TDX 的代碼有縣市前綴，結果一樣
        func prefixed(_ map: [String: ArrivalState]) -> [String: ArrivalState] { Dictionary(uniqueKeysWithValues: map.map { ("TPE" + $0, $1) }) }
        XCTAssertEqual(store.blend(prefixed(official), vehicles: [vehicle("TPE2", time: now - 60)], route: route(.tdx, "TPE1"), now: now), prefixed(expected))
    }

    func testKeepsOfficialWithoutData() {
        let official: [String: ArrivalState] = ["TPE3": .seconds(300)]
        XCTAssertEqual(store.blend(official, vehicles: [vehicle("TPE2", time: nil)], route: route(.tdx, "TPE1"), now: now), official, "車沒有進出站時間")
        XCTAssertEqual(store.blend(official, vehicles: [vehicle("TPE2", time: now)], route: route(.tdx, "TPE9"), now: now), official, "沒有時刻表的路線")
    }
}
