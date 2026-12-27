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

    func testTimeBoxIsTheSameSizeForEveryStation() {
        var interchange = content("R10", "BL12"), normal = content("R09")
        let codeSize = MetroBadgeRenderer.size(of: normal, .regular)
        interchange.value = .init(top: "25", bottom: "元")
        normal.value = .init(top: "3", bottom: "分")
        for size in [MetroBadgeSize.regular, .small] {
            XCTAssertEqual(MetroBadgeRenderer.size(of: interchange, size), MetroBadgeRenderer.size(of: normal, size))
            XCTAssertEqual(MetroBadgeRenderer.image(interchange, size: size).size, MetroBadgeRenderer.image(normal, size: size).size)
        }
        XCTAssertEqual(MetroBadgeRenderer.size(of: normal, .regular), codeSize, "寫時間時框和站碼一樣大")
    }

    private func fit(_ stations: [(x: CGFloat, meters: Double)]) -> [CGPoint]? {
        MetroBadgeController.fitAll(stations.map {
            (CGPoint(x: $0.x, y: 100), GeoPoint(lat: 25, lon: 121.5 + $0.meters / 100_900), content("R10"))
        }, size: .regular)
    }

    func testCodesShowOnlyWhenEveryStationFits() {
        XCTAssertEqual(fit([(0, 0), (40, 1000), (80, 2000)]), [.zero, .zero, .zero])
        XCTAssertNil(fit([(0, 0), (6, 1000), (12, 2000), (18, 3000), (100, 9000)]), "有一站放不下就全部不顯示")
    }

    /// 同一個地方的兩站（十四張的環狀線與安坑輕軌）再怎麼放大都會重疊，要把其中一個挪開
    func testStationsAtTheSamePlaceAreMovedApart() throws {
        let offsets = try XCTUnwrap(fit([(0, 0), (2, 30), (80, 1200)]))
        XCTAssertEqual(offsets[0], .zero)
        XCTAssertGreaterThan(abs(offsets[1].x) + abs(offsets[1].y), 18)
        XCTAssertEqual(offsets[2], .zero)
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
