import XCTest
@testable import TaiwanTransit

/// 地圖上的捷運車站編號牌
@MainActor
final class MetroStationBadgeTests: XCTestCase {
    private func content(_ codes: String...) -> MetroBadgeContent {
        MetroBadgeContent(cells: codes.map { .init(code: $0, color: "#E3002C") }, isInterchange: codes.count > 1)
    }

    func testCodeIsSplitIntoTwoLines() {
        XCTAssertEqual(MetroBadgeContent.lines(of: "BL12"), ["BL", "12"])
        XCTAssertEqual(MetroBadgeContent.lines(of: "R01"), ["R", "01"])
        XCTAssertEqual(MetroBadgeContent.lines(of: "R22A"), ["R", "22A"])
        XCTAssertEqual(MetroBadgeContent.lines(of: "103a"), ["103a"])
    }

    func testBadgeKeepsItsSizeWhenShowingTimeOrFare() {
        var badge = content("R10", "BL12")
        let size = MetroBadgeRenderer.size(of: badge, .regular)
        badge.value = .init(top: "25", bottom: "元")
        XCTAssertEqual(MetroBadgeRenderer.size(of: badge, .regular), size)
    }

    func testOverlappingBadgesShrink() {
        let c = content("R10")
        let placed = MetroBadgeController.place([("a", CGPoint(x: 100, y: 100), c), ("b", CGPoint(x: 112, y: 100), c),
                                                 ("c", CGPoint(x: 200, y: 100), c)], size: .regular, avoiding: [])
        XCTAssertEqual(placed["a"]?.size, .regular, "排前面的優先")
        XCTAssertNotEqual(placed["b"]?.size, .regular)
        XCTAssertEqual(placed["c"]?.size, .regular)
    }

    func testEveryBundledStationHasACode() {
        for system in MetroNetwork.loadBundled()?.systems ?? [] {
            for station in system.stations {
                XCTAssertFalse(MetroBadgeContent.lines(of: station.code).isEmpty, station.name)
            }
        }
    }
}
