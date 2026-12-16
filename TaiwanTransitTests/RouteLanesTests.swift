import XCTest
import MapKit
@testable import TaiwanTransit

/// 公車線平行移到捷運線旁邊（RouteLanes）
final class RouteLanesTests: XCTestCase {
    private let south = GeoPoint(lat: 25.00, lon: 121.5), north = GeoPoint(lat: 25.02, lon: 121.5)
    private var metro: MetroSegmentIndex { MetroSegmentIndex(lines: [[south, north]]) }
    /// 兩條線中心要隔多遠（地圖點）
    private let target = 400.0
    private var metroX: Double { MKMapPoint(south.coordinate).x }

    private func lanes(_ path: [GeoPoint]) -> RouteLanes {
        RouteLanes(route: RoutePath(path: path)!, metro: metro)
    }

    func testBusLineOnTopOfMetroMovesToTheRightOfTravel() {
        for p in lanes([south, north]).displayPath(target: target) {
            XCTAssertEqual(p.x - metroX, target, accuracy: 1, "往北開：移到東側")
        }
        for p in lanes([north, south]).displayPath(target: target) {
            XCTAssertEqual(p.x - metroX, -target, accuracy: 1, "往南開：移到西側，去回程分在捷運線兩邊")
        }
    }

    func testAlreadySeparatedLineStaysPut() {
        // 馬路在捷運線東邊約 30 公尺；放大到本來就分得開時不移
        let path = [GeoPoint(lat: 25.00, lon: 121.5003), GeoPoint(lat: 25.02, lon: 121.5003)]
        let x = MKMapPoint(path[0].coordinate).x
        let lanes = lanes(path)
        for p in lanes.displayPath(target: 50) { XCTAssertEqual(p.x, x, accuracy: 1) }
        // 縮小後才補足到需要的距離
        for p in lanes.displayPath(target: target) { XCTAssertEqual(p.x - metroX, target, accuracy: 1) }
    }

    func testCrossingMetroDoesNotMove() {
        let path = [GeoPoint(lat: 25.01, lon: 121.49), GeoPoint(lat: 25.01, lon: 121.51)]
        XCTAssertTrue(lanes(path).isEmpty)
    }

    func testReturnsToTheRoadAfterLeavingMetro() {
        // 捷運到 25.02 為止，公車繼續往北 2 公里
        let end = GeoPoint(lat: 25.04, lon: 121.5)
        let path = lanes([south, end]).displayPath(target: target)
        XCTAssertEqual(path.first!.x - metroX, target, accuracy: 1)
        XCTAssertEqual(path.last!.x, metroX, accuracy: 1)
        // 漸漸回到原位，不會突然折一大段
        for (a, b) in zip(path, path.dropFirst()) {
            XCTAssertLessThan(abs(a.x - b.x), target * 0.5)
        }
    }

    func testBundledNetworkSeparatesBus46OnXinyiRoad() {
        // 信義路五段：捷運淡水信義線（象山站附近）地面上的馬路
        let lines = (MetroNetwork.loadBundled()?.systems ?? []).flatMap(\.lines).flatMap(\.segments)
        XCTAssertFalse(lines.isEmpty)
        let path = [GeoPoint(lat: 25.03298, lon: 121.5640), GeoPoint(lat: 25.03290, lon: 121.5695)]
        XCTAssertFalse(RouteLanes(route: RoutePath(path: path)!).isEmpty)
    }
}
