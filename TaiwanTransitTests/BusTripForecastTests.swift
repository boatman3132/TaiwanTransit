import XCTest
@testable import TaiwanTransit

/// 點選一站後，同一班車到後面各站的時間（BusTripForecast）
final class BusTripForecastTests: XCTestCase {
    private let now = Date(timeIntervalSince1970: 1_800_000_000)
    /// 五站，每站相隔約 450 公尺
    private let stops = (0..<5).map {
        BusStop(id: "S\($0)", name: "第\($0)站", location: GeoPoint(lat: 25 + Double($0) * 0.004, lon: 121.5), sequence: $0)
    }

    private func bus(_ plate: String, at stop: Int) -> BusVehicle {
        BusVehicle(plate: plate, direction: 0, location: nil, stopID: "S\(stop)", isAtStop: false, isAccessible: false, heading: nil)
    }

    private func arrivals(_ seconds: [Int?]) -> [String: ArrivalState] {
        Dictionary(uniqueKeysWithValues: seconds.enumerated().map { ("S\($0.offset)", $0.element.map(ArrivalState.seconds) ?? .unknown) })
    }

    private func forecast(from stop: Int, _ arrivals: [String: ArrivalState], _ vehicles: [BusVehicle]) -> BusTripForecast? {
        BusTripForecast(stops: stops, originStopID: "S\(stop)", arrivals: arrivals, vehicles: vehicles, now: now)
    }

    func testSameBusUsesOfficialTimes() throws {
        let f = try XCTUnwrap(forecast(from: 1, arrivals([0, 180, 300, 480, 600]), [bus("A", at: 0)]))
        XCTAssertEqual(f.plate, "A")
        XCTAssertFalse(f.isScheduled)
        XCTAssertEqual(f.seconds, ["S1": 180, "S2": 300, "S3": 480, "S4": 600], "只有點選的站和後面各站")
    }

    func testBusAheadDoesNotMakeLaterStopsEarlier() throws {
        // B 車剛離開第 2 站：第 3、4 站的官方時間是 B 車的，不是使用者要搭的 A 車
        let f = try XCTUnwrap(forecast(from: 1, arrivals([0, 180, 300, 60, 180]), [bus("A", at: 0), bus("B", at: 2)]))
        XCTAssertEqual(f.plate, "A")
        XCTAssertEqual(f.seconds["S2"], 300)
        let third = try XCTUnwrap(f.seconds["S3"]), fourth = try XCTUnwrap(f.seconds["S4"])
        XCTAssertGreaterThan(third, 330)
        XCTAssertLessThan(third, 600)
        XCTAssertEqual(fourth - third, 120, "之後沿用官方時間的差")
    }

    func testMissingTimesAreFilledInOrder() throws {
        let f = try XCTUnwrap(forecast(from: 0, arrivals([60, nil, nil, 420, 540]), [bus("A", at: 0)]))
        let times = (0..<5).compactMap { f.seconds["S\($0)"] }
        XCTAssertEqual(times.count, 5)
        XCTAssertEqual(times, times.sorted(), "一站比一站晚")
        XCTAssertEqual(f.seconds["S4"]! - f.seconds["S3"]!, 120)
    }

    func testNotDepartedUsesDepartureTime() throws {
        var list = arrivals([nil, nil, nil, nil, nil])
        list["S0"] = .notDeparted(now.addingTimeInterval(600))
        let f = try XCTUnwrap(forecast(from: 0, list, []))
        XCTAssertTrue(f.isScheduled)
        XCTAssertNil(f.plate)
        XCTAssertEqual(f.seconds["S0"], 600)
        XCTAssertGreaterThan(try XCTUnwrap(f.seconds["S4"]), 900)
    }

    /// 點選的站等的是平常不一定會開的班次：標題列要說明
    func testUnsureDeparture() throws {
        var list = arrivals([nil, nil, nil, nil, nil])
        for unsure in [true, false] {
            list["S0"] = .scheduled(ScheduledArrival(departure: now + 600, arrival: now + 600, origin: "第0站", isUnsure: unsure))
            XCTAssertEqual(try XCTUnwrap(forecast(from: 0, list, [])).isUnsure, unsure)
        }
        XCTAssertFalse(try XCTUnwrap(forecast(from: 1, arrivals([0, 180, 300, 480, 600]), [bus("A", at: 0)])).isUnsure)
    }

    func testNoBusComing() {
        XCTAssertNil(forecast(from: 1, ["S1": .lastBusPassed], []))
        XCTAssertNil(forecast(from: 1, [:], [bus("A", at: 0)]))
    }

    func testLastStopOnlyHasItself() throws {
        XCTAssertEqual(try XCTUnwrap(forecast(from: 4, arrivals([0, 1, 2, 3, 240]), [])).seconds, ["S4": 240])
    }

    func testText() {
        XCTAssertEqual(BusTripForecast.text(seconds: 10), "進站中")
        XCTAssertEqual(BusTripForecast.text(seconds: 500), "8 分")
        XCTAssertEqual(BusTripForecast.badgeValue(seconds: 500), .init(top: "8", bottom: "分"))
    }
}
