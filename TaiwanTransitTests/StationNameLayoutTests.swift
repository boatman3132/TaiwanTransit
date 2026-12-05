import XCTest
import MapKit
@testable import TaiwanTransit

/// 所有地圖共用的站名規則（`StationNameLayout`）
final class StationNameLayoutTests: XCTestCase {
    private let region = MKCoordinateRegion(center: CLLocationCoordinate2D(latitude: 25.0, longitude: 121.5),
                                            span: MKCoordinateSpan(latitudeDelta: 0.1, longitudeDelta: 0.1))

    /// 簡單的投影：經緯度直接換成畫面座標（每 0.001 度 10pt）
    private func project(_ p: GeoPoint) -> CGPoint? {
        CGPoint(x: (p.lon - 121.5) * 10_000, y: (25.0 - p.lat) * 10_000)
    }

    private func candidate(_ id: String, lat: Double, lon: Double, key: Bool = false) -> StationNameLayout.Candidate {
        StationNameLayout.Candidate(id: id, name: "站名\(id)", point: GeoPoint(lat: lat, lon: lon), dotSize: 11, isKey: key)
    }

    func testOverlappingNamesKeepOnlyOne() {
        let a = candidate("A", lat: 25.0, lon: 121.5)
        let b = candidate("B", lat: 25.0, lon: 121.5005)   // 畫面上只差 5pt
        let shown = StationNameLayout.place([a, b], in: region, project: project)
        XCTAssertEqual(shown.map(\.id), ["A"])
    }

    func testKeyStationWinsOverCloserStation() {
        let near = candidate("near", lat: 25.0, lon: 121.5)
        let key = candidate("key", lat: 25.0, lon: 121.5005, key: true)
        let shown = StationNameLayout.place([near, key], in: region, project: project)
        XCTAssertEqual(shown.map(\.id), ["key"])
    }

    func testFarApartNamesAllShow() {
        let names = (0..<5).map { candidate("\($0)", lat: 25.0 - Double($0) * 0.004, lon: 121.5) }
        let shown = StationNameLayout.place(names, in: region, project: project)
        XCTAssertEqual(Set(shown.map(\.id)), Set(names.map(\.id)))
    }

    func testStationsOutsideTheMapAreSkipped() {
        let inside = candidate("in", lat: 25.0, lon: 121.5)
        let outside = candidate("out", lat: 26.0, lon: 121.5)
        let shown = StationNameLayout.place([inside, outside], in: region, project: project)
        XCTAssertEqual(shown.map(\.id), ["in"])
    }

    func testObstaclesHideNames() {
        let a = candidate("A", lat: 25.0, lon: 121.5)
        let blocker = StationNameStyle.rect(name: a.name, dotSize: a.dotSize, at: project(a.point)!)
        let shown = StationNameLayout.place([a], in: region, avoiding: [blocker], project: project)
        XCTAssertTrue(shown.isEmpty)
    }

    func testNameSitsJustBelowTheDot() {
        let rect = StationNameStyle.rect(name: "台北車站", dotSize: 15, at: CGPoint(x: 100, y: 100))
        XCTAssertEqual(rect.minY, 100 + 7.5 + StationNameStyle.gap)
        XCTAssertEqual(rect.midX, 100, accuracy: 0.01)
    }
}
