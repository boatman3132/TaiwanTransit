import XCTest
import MapKit
@testable import TaiwanTransit

/// 臺鐵／捷運地圖打開時拉近到使用者附近的車站。
final class NearbyCameraTests: XCTestCase {
    private let user = GeoPoint(lat: 25.0478, lon: 121.5170)          // 臺北車站附近
    private let near = GeoPoint(lat: 25.0520, lon: 121.5200)          // 約 550 公尺
    private let second = GeoPoint(lat: 25.0420, lon: 121.5080)        // 約 1 公里
    private let far = GeoPoint(lat: 22.6394, lon: 120.3027)           // 高雄

    private func contains(_ r: MKCoordinateRegion, _ p: GeoPoint) -> Bool {
        abs(p.lat - r.center.latitude) <= r.span.latitudeDelta / 2 && abs(p.lon - r.center.longitude) <= r.span.longitudeDelta / 2
    }

    func testFramesUserAndNearestStations() throws {
        let region = try XCTUnwrap(NearbyCamera.region(user: user, stations: [far, second, near], nearest: 2,
                                                       maxDistance: 3_000, minSpan: 500))
        XCTAssertTrue(contains(region, user))
        XCTAssertTrue(contains(region, near))
        XCTAssertTrue(contains(region, second))
        XCTAssertFalse(contains(region, far), "只框最近的車站，不會縮到全台")
    }

    func testNotNearAnyStationKeepsOldView() {
        XCTAssertNil(NearbyCamera.region(user: user, stations: [far], nearest: 2, maxDistance: 3_000, minSpan: 1_500),
                     "附近沒有這個路網的車站時，不拉近")
    }

    func testMinimumSpanAvoidsZoomingInTooFar() throws {
        let region = try XCTUnwrap(NearbyCamera.region(user: user, stations: [user], nearest: 1, maxDistance: 3_000, minSpan: 1_500))
        XCTAssertEqual(region.span.latitudeDelta, 1_500 / 111_000, accuracy: 0.0001)
    }

    func testDefaultScaleCentersOnUser() throws {
        let region = try XCTUnwrap(NearbyCamera.userRegion(user: user, stations: [near], maxDistance: 3_000, span: NearbyCamera.metroSpan))
        XCTAssertEqual(region.center.latitude, user.lat, accuracy: 0.0001)
        XCTAssertEqual(region.span.latitudeDelta, 11_000 / 111_000, accuracy: 0.005, "捷運預設約 11 公里")
        XCTAssertNil(NearbyCamera.userRegion(user: user, stations: [far], maxDistance: 3_000, span: NearbyCamera.metroSpan))
    }

    func testSouthShiftMovesCenterSouth() throws {
        let region = try XCTUnwrap(NearbyCamera.userRegion(user: user, stations: [near], maxDistance: 3_000,
                                                           span: NearbyCamera.traSpan, southShift: 0.12))
        XCTAssertLessThan(region.center.latitude, user.lat, "中心往南，使用者顯示在畫面偏上方")
        XCTAssertTrue(contains(region, user))
    }
}
