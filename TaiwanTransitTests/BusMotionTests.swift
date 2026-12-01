import XCTest
import MapKit
@testable import TaiwanTransit

/// 公車沿路線推算位置（BusMotionModel）
final class BusMotionTests: XCTestCase {
    /// 一條往北的直線路線，約 5.5 公里
    private let route = RoutePath(path: [GeoPoint(lat: 25.00, lon: 121.5), GeoPoint(lat: 25.05, lon: 121.5)])!
    private let t0 = Date(timeIntervalSince1970: 1_800_000_000)

    /// 路線上離起點 `meters` 公尺的位置
    private func point(_ meters: Double) -> GeoPoint {
        GeoPoint(route.point(at: meters / route.metersPerMapPoint).coordinate)
    }

    private func pin(_ meters: Double, at time: Date?, speed: Double? = nil) -> RouteDetailViewModel.BusPin {
        RouteDetailViewModel.BusPin(plate: "123-AB", location: point(meters), bearing: nil, updatedAt: time, speed: speed)
    }

    private func s(_ model: BusMotionModel, _ seconds: Double) -> Double {
        model.distanceAlongRoute(of: "123-AB", at: t0.addingTimeInterval(seconds))!
    }

    func testFirstFixMovesForwardWithReportedSpeedAndAccountsForDataAge() {
        let model = BusMotionModel(path: route, horizon: 20)
        // GPS 時間比現在早 10 秒，車速 36 km/h（10 m/s）
        let onRoute = model.update([pin(1_000, at: t0.addingTimeInterval(-10), speed: 36)], now: t0)
        XCTAssertEqual(onRoute, ["123-AB"])
        XCTAssertEqual(s(model, 0), 1_100, accuracy: 5)
        XCTAssertEqual(s(model, 5), 1_150, accuracy: 5)
    }

    func testKeepsMovingSmoothlyAcrossUpdatesWhenEstimateIsRight() {
        let model = BusMotionModel(path: route, horizon: 20)
        model.update([pin(1_000, at: t0, speed: 36)], now: t0)
        let before = s(model, 20)
        // 20 秒後實際開了 200 公尺：和推算一致，不應該跳
        model.update([pin(1_200, at: t0.addingTimeInterval(20))], now: t0.addingTimeInterval(20))
        XCTAssertEqual(s(model, 20), before, accuracy: 1)
        XCTAssertEqual(s(model, 30), 1_300, accuracy: 10)
    }

    func testSlowsDownInsteadOfJumpingBackWhenAhead() {
        let model = BusMotionModel(path: route, horizon: 20)
        model.update([pin(1_000, at: t0, speed: 36)], now: t0)
        let shown = s(model, 20)                       // 畫面上約 1,200 m
        // 實際上車子塞住了，只開到 1,050 m
        model.update([pin(1_050, at: t0.addingTimeInterval(20))], now: t0.addingTimeInterval(20))
        XCTAssertEqual(s(model, 20), shown, accuracy: 1, "不會跳回去")
        XCTAssertGreaterThanOrEqual(s(model, 30), shown, "不會倒退")
        XCTAssertLessThan(s(model, 30) - shown, 50, "要明顯放慢等實際位置追上")
    }

    func testSpeedsUpWhenBehind() {
        let model = BusMotionModel(path: route, horizon: 20)
        model.update([pin(1_000, at: t0, speed: 18)], now: t0)   // 5 m/s → 畫面上 20 秒後約 1,100 m
        let shown = s(model, 20)
        // 實際上開了 400 公尺（20 m/s）
        model.update([pin(1_400, at: t0.addingTimeInterval(20))], now: t0.addingTimeInterval(20))
        XCTAssertEqual(s(model, 20), shown, accuracy: 1, "不會直接跳過去")
        let speedShown = (s(model, 30) - s(model, 20)) / 10
        XCTAssertGreaterThan(speedShown, 12.5, "要比估計的平均速度（12.5 m/s）快，才追得上")
        // 下次更新時（再 20 秒）追到應該在的位置：1,400 + 12.5 × 20 = 1,650 m
        XCTAssertEqual(s(model, 40), 1_650, accuracy: 60, "大致追上；追趕速度有上限，剩下的差距下一次更新再修正")
    }

    func testStoppedBusDoesNotRunAway() {
        let model = BusMotionModel(path: route, horizon: 20)
        model.update([pin(1_000, at: t0, speed: 0)], now: t0)
        XCTAssertEqual(s(model, 60), 1_000, accuracy: 1)
    }

    func testStopsExtrapolatingWhenDataStops() {
        let model = BusMotionModel(path: route, horizon: 20)
        model.update([pin(1_000, at: t0, speed: 36)], now: t0)
        // 最多推算到 2 × 20 + 10 = 50 秒，之後停住
        XCTAssertEqual(s(model, 50), 1_500, accuracy: 10)
        XCTAssertEqual(s(model, 300), s(model, 50), accuracy: 1)
    }

    func testOffRouteBusIsNotDeadReckoned() {
        let model = BusMotionModel(path: route, horizon: 20)
        // 路線東邊約 500 公尺
        let far = GeoPoint(lat: 25.02, lon: 121.505)
        let p = RouteDetailViewModel.BusPin(plate: "X", location: far, bearing: 90, updatedAt: t0, speed: 30)
        XCTAssertTrue(model.update([p], now: t0).isEmpty)
        XCTAssertNil(model.state(of: "X", at: t0))
    }

    func testBearingFollowsRoute() {
        let state = BusMotionModel(path: route, horizon: 20)
        state.update([pin(1_000, at: t0, speed: 36)], now: t0)
        XCTAssertEqual(state.state(of: "123-AB", at: t0)!.bearing!, 0, accuracy: 0.5, "往北")
    }

    func testParsesBusDataTimes() {
        let taipei = BusDataTime.parse("2026-11-29 12:53:56")
        let iso = BusDataTime.parse("2026-11-29T12:53:56+08:00")
        XCTAssertNotNil(taipei)
        XCTAssertEqual(taipei, iso)
    }
}
