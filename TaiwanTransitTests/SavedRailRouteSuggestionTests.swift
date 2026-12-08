import XCTest
@testable import TaiwanTransit

final class SavedRailRouteSuggestionTests: XCTestCase {
    private let taipei = RailStation(id: "1000", name: "臺北")
    private let hsinchu = RailStation(id: "1210", name: "新竹")
    private let kaohsiung = RailStation(id: "4400", name: "高雄")
    private lazy var coords: [String: GeoPoint] = [
        "1000": GeoPoint(lat: 25.0478, lon: 121.5170),
        "1210": GeoPoint(lat: 24.8016, lon: 120.9716),
        "4400": GeoPoint(lat: 22.6394, lon: 120.3025),
    ]

    private func suggest(_ routes: [SavedRailRoute], near user: GeoPoint?) -> (from: String, to: String)? {
        SavedRailRoutes.suggested(routes, near: user) { self.coords[$0.id] }.map { ($0.from.name, $0.to.name) }
    }

    func testNoRoutes() {
        XCTAssertNil(suggest([], near: coords["1000"]))
    }

    func testWithoutLocationUsesDefault() {
        let routes = [SavedRailRoute(system: .tra, from: taipei, to: hsinchu),
                      SavedRailRoute(system: .tra, from: kaohsiung, to: taipei, isDefault: true)]
        XCTAssertEqual(suggest(routes, near: nil)?.from, "高雄")
    }

    func testPicksRouteStartingNearUser() {
        let routes = [SavedRailRoute(system: .tra, from: taipei, to: kaohsiung, isDefault: true),
                      SavedRailRoute(system: .tra, from: hsinchu, to: taipei)]
        let r = suggest(routes, near: GeoPoint(lat: 24.80, lon: 120.97))
        XCTAssertEqual(r?.from, "新竹")
        XCTAssertEqual(r?.to, "臺北")
    }

    func testReversesWhenNearDestination() {
        let routes = [SavedRailRoute(system: .tra, from: taipei, to: hsinchu, isDefault: true)]
        let r = suggest(routes, near: GeoPoint(lat: 24.80, lon: 120.97))
        XCTAssertEqual(r?.from, "新竹")
        XCTAssertEqual(r?.to, "臺北")
    }

    func testPrefersForwardRouteForSameStation() {
        let routes = [SavedRailRoute(system: .tra, from: hsinchu, to: taipei),
                      SavedRailRoute(system: .tra, from: taipei, to: kaohsiung)]
        let r = suggest(routes, near: coords["1000"])
        XCTAssertEqual(r?.from, "臺北")
        XCTAssertEqual(r?.to, "高雄")
    }

    func testFarFromEveryStationUsesDefault() {
        let routes = [SavedRailRoute(system: .tra, from: taipei, to: hsinchu),
                      SavedRailRoute(system: .tra, from: hsinchu, to: kaohsiung, isDefault: true)]
        // 花蓮：離三站都超過 30 公里
        XCTAssertEqual(suggest(routes, near: GeoPoint(lat: 23.99, lon: 121.60))?.from, "新竹")
    }
}
