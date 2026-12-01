import XCTest
@testable import TaiwanTransit

/// YouBike 頁：每分鐘自動更新的排程、地圖標記的顏色。
final class BikeRefreshTests: XCTestCase {
    func testRefreshesOneMinuteAfterLastQuery() {
        let now = Date()
        XCTAssertEqual(BikeModel.secondsUntilRefresh(lastAttempt: nil, now: now), 60)
        XCTAssertEqual(BikeModel.secondsUntilRefresh(lastAttempt: now.addingTimeInterval(-50), now: now), 10, accuracy: 0.01)
        XCTAssertEqual(BikeModel.secondsUntilRefresh(lastAttempt: now.addingTimeInterval(-90), now: now), 1,
                       "超過一分鐘（例如剛回到這頁）就馬上更新")
    }

    func testMovingTheMapRestartsTheMinute() {
        let now = Date()
        // 地圖剛移動、重新查詢過：下一次自動更新從那時起算一分鐘
        XCTAssertEqual(BikeModel.secondsUntilRefresh(lastAttempt: now.addingTimeInterval(-5), now: now), 55, accuracy: 0.01)
    }

    func testDockColors() {
        XCTAssertEqual(BikeMarker.dockColor(count: 0, active: true), .etaRed, "沒有空位")
        XCTAssertEqual(BikeMarker.dockColor(count: 2, active: true), .orange)
        XCTAssertEqual(BikeMarker.dockColor(count: 5, active: false), .gray, "暫停營運")
    }
}
