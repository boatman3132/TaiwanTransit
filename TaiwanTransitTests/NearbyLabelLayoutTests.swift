import XCTest
@testable import TaiwanTransit

final class NearbyLabelLayoutTests: XCTestCase {
    private let size = CGSize(width: 100, height: NearbyLabelLayout.labelHeight)

    private func item(_ id: String, _ x: CGFloat, _ y: CGFloat) -> NearbyLabelLayout.Item {
        NearbyLabelLayout.Item(id: id, point: CGPoint(x: x, y: y), size: size)
    }

    private func rect(_ i: NearbyLabelLayout.Item, _ sides: [String: NearbyLabelLayout.Side]) -> CGRect {
        NearbyLabelLayout.labelRect(at: i.point, size: i.size, side: sides[i.id]!)
    }

    func testFarApartStationsKeepLabelOnTop() {
        let items = [item("a", 100, 300), item("b", 300, 600)]
        let sides = NearbyLabelLayout.place(items)
        XCTAssertEqual(sides["a"], .top)
        XCTAssertEqual(sides["b"], .top)
    }

    func testCloseStationsMoveLabelsApart() {
        // 兩個站點只差 20pt：第二個標籤不能和第一個重疊，也不能蓋住第一個站點
        let a = item("a", 200, 300), b = item("b", 220, 310)
        let sides = NearbyLabelLayout.place([a, b])
        XCTAssertEqual(sides.count, 2, "每個站位都要有標籤")
        XCTAssertFalse(rect(a, sides).intersects(rect(b, sides)))
        let pinA = CGRect(x: 200 - 12, y: 300 - 12, width: 24, height: 24)
        XCTAssertFalse(rect(b, sides).intersects(pinA))
    }

    func testCrowdedStationsAllStillGetLabels() {
        let items = (0..<8).map { item("s\($0)", 200 + CGFloat($0 % 3) * 5, 300 + CGFloat($0) * 4) }
        XCTAssertEqual(NearbyLabelLayout.place(items).count, 8)
    }

    func testNamesAvoidCoveredAreasAndScreenEdges() {
        let screen = CGRect(x: 0, y: 0, width: 400, height: 800)
        let searchBar = CGRect(x: 0, y: 0, width: 400, height: 150)
        // 站點貼著搜尋列下緣：站名不能放上方（會被搜尋列蓋住）
        let a = item("a", 200, 160)
        // 站點靠右邊緣：站名不能放右邊（超出畫面）
        let b = item("b", 390, 500)
        let sides = NearbyLabelLayout.place([a, b], bounds: screen, obstacles: [searchBar])
        XCTAssertFalse(rect(a, sides).intersects(searchBar))
        XCTAssertTrue(screen.contains(rect(b, sides)))
    }

    func testOffsetPlacesNameNextToPin() {
        // 站名在上方時，站名底部貼著圖示上緣（中間留 gap）
        let top = NearbyLabelLayout.labelRect(at: .zero, size: size, side: .top)
        XCTAssertEqual(top.maxY, -(NearbyLabelLayout.pinSize / 2 + NearbyLabelLayout.gap), accuracy: 0.01)
        XCTAssertEqual(top.midX, 0, accuracy: 0.01)
        let right = NearbyLabelLayout.labelRect(at: .zero, size: size, side: .right)
        XCTAssertEqual(right.minX, NearbyLabelLayout.pinSize / 2 + NearbyLabelLayout.gap, accuracy: 0.01)
        XCTAssertEqual(right.midY, 0, accuracy: 0.01)
    }
}
