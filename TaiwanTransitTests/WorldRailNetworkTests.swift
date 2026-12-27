import XCTest
import MapKit
@testable import TaiwanTransit

/// 內建的日本、韓國、中國鐵路路網
final class WorldRailNetworkTests: XCTestCase {
    private func network(_ country: TransitMapCountry) throws -> WorldRailNetwork {
        try XCTUnwrap(WorldRailNetwork.loadBundled(country), "\(country.title)路網載入失敗")
    }

    private func station(_ name: String, in n: WorldRailNetwork) throws -> WorldRailNetwork.Station {
        try XCTUnwrap(n.stations.first { $0.name == name }, "找不到 \(name)")
    }

    func testDecodesGooglePolyline() {
        // Google 文件的範例
        let points = WorldRailNetwork.decodePolyline("_p~iF~ps|U_ulLnnqC_mqNvxq`@")
        XCTAssertEqual(points.map(\.lat), [38.5, 40.7, 43.252])
        XCTAssertEqual(points.map(\.lon), [-120.2, -120.95, -126.453])
    }

    func testJapanHasAllShinkansenAndMainLines() throws {
        let n = try network(.japan)
        let shinkansen = n.lines.filter { $0.kind == .highspeed }
        XCTAssertEqual(Set(shinkansen.map(\.name)), ["東海道新幹線", "山陽新幹線", "東北新幹線", "上越新幹線", "北陸新幹線",
                                                    "北海道新幹線", "九州新幹線", "西九州新幹線"])
        XCTAssertEqual(n.lines.count, 29)
        let tokaido = try XCTUnwrap(n.lines.first { $0.id == "JP-HSR-TOKAIDO" })
        // 實際長度 515.4 km
        XCTAssertEqual(tokaido.lengthKm, 515.4, accuracy: 2)
        XCTAssertEqual(tokaido.sequences.map(\.count), [17])
        XCTAssertEqual(tokaido.sequences[0].first.map { n.stations[$0].name }, "東京")
        XCTAssertEqual(tokaido.sequences[0].last.map { n.stations[$0].name }, "新大阪")
    }

    func testNeighborsFollowStationOrder() throws {
        let n = try network(.japan)
        let nagoya = try station("名古屋", in: n)
        let stops = n.stops(at: nagoya)
        let tokaido = try XCTUnwrap(stops.first)
        XCTAssertEqual(tokaido.line.name, "東海道新幹線", "高速鐵路排最前面")
        XCTAssertEqual(tokaido.previous.map(\.name), ["三河安城"])
        XCTAssertEqual(tokaido.next.map(\.name), ["岐阜羽島"])
        XCTAssertTrue(stops.contains { $0.line.name == "中央本線" })
        // 東京是起站：沒有前一站
        let tokyo = try station("東京", in: n)
        XCTAssertEqual(n.stops(at: tokyo).first { $0.line.id == "JP-HSR-TOKAIDO" }?.previous.count, 0)
    }

    func testSearchAcceptsTraditionalLocalAndEnglishNames() throws {
        let n = try network(.japan)
        for query in ["新橫濱", "新横浜", "Shin-Yokohama", "shin yokohama", "新橫濱站", "新横浜駅"] {
            XCTAssertEqual(n.search(query).first?.name, "新橫濱", query)
        }
        XCTAssertTrue(n.search("  ").isEmpty)
        XCTAssertTrue(n.search("不存在的車站").isEmpty)
    }

    /// 韓國：三條高速線；站間營業距離取自 SR 公開資料
    func testKoreaLines() throws {
        let n = try network(.korea)
        XCTAssertEqual(Set(n.lines.filter { $0.kind == .highspeed }.map(\.name)), ["京釜高速線", "湖南高速線", "水西平澤高速線"])
        XCTAssertEqual(n.lines.count, 16)
        XCTAssertEqual(n.stations.count, 295)
        let honam = try XCTUnwrap(n.lines.first { $0.name == "湖南高速線" })
        XCTAssertEqual(honam.lengthKm, 182.4, accuracy: 3)
        let gyeongbu = try XCTUnwrap(n.lines.first { $0.name == "京釜線" })
        XCTAssertEqual(gyeongbu.lengthKm, 441.7, accuracy: 5)
        XCTAssertEqual(gyeongbu.sequences.first?.first.map { n.stations[$0].name }, "首爾")
        XCTAssertEqual(gyeongbu.sequences.first?.last.map { n.stations[$0].name }, "釜山")
        // 五松是京釜、湖南高速線與忠北線的交會站
        let osong = try station("五松", in: n)
        XCTAssertEqual(Set(n.stops(at: osong).map(\.line.name)), ["京釜高速線", "湖南高速線", "忠北線"])
        // 高速線與一般鐵路共用的車站只有一筆
        let iksan = try station("益山", in: n)
        XCTAssertEqual(Set(n.stops(at: iksan).map(\.line.name)), ["湖南高速線", "湖南線", "全羅線", "長項線"])
        XCTAssertEqual(n.stations.filter { $0.name == "釜山" }.count, 1)
        for (query, name) in [("首爾", "首爾"), ("서울역", "首爾"), ("Gangneung", "江陵"), ("安東", "安東")] {
            XCTAssertEqual(n.search(query).first?.name, name, query)
        }
        for query in ["釜山", "부산", "부산역", "Busan", "釜山站"] {
            XCTAssertEqual(n.search(query).first?.name, "釜山", query)
        }
    }

    /// 每一站都在所屬路線上、序列裡的位置都有效、座標在該國範圍內
    func testEveryStationSitsOnItsLines() throws {
        let bounds: [TransitMapCountry: (lat: ClosedRange<Double>, lon: ClosedRange<Double>)] =
            [.japan: (30...46, 128...146), .korea: (34...38.7, 126...130), .china: (17...54, 73...135)]
        for (country, box) in bounds {
            let n = try network(country)
            XCTAssertFalse(n.source.isEmpty)
            XCTAssertEqual(Set(n.stations.map(\.id)).count, n.stations.count)
            for line in n.lines {
                XCTAssertFalse(line.segments.isEmpty, line.name)
                XCTAssertTrue(line.segments.allSatisfy { $0.count >= 2 }, line.name)
                XCTAssertTrue(line.segments.joined().allSatisfy { box.lat.contains($0.lat) && box.lon.contains($0.lon) }, line.name)
                for seq in line.sequences {
                    XCTAssertTrue(seq.allSatisfy(n.stations.indices.contains), line.name)
                    for i in seq {
                        let p = n.stations[i].location
                        let d = MetroMapLayout.snap(p, to: line.segments, maxMeters: .infinity).distance(to: p)
                        XCTAssertLessThan(d, 300, "\(line.name) \(n.stations[i].name) 離路線 \(Int(d)) 公尺")
                    }
                }
            }
            XCTAssertTrue(n.stations.allSatisfy { !n.stops(at: $0).isEmpty }, "有車站不屬於任何路線")
        }
    }

    @MainActor
    func testMapContentCoversWholeNetwork() throws {
        for country in TransitMapCountry.allCases where country != .taiwan {
            let n = try network(country)
            let content = TransitMapContent(network: n)
            XCTAssertEqual(content.marks.count, n.stations.count)
            XCTAssertEqual(content.dotGroups.reduce(0) { $0 + $1.marks.count }, n.stations.count)
            XCTAssertFalse(content.lines.isEmpty)
            let r = content.boundary
            XCTAssertTrue(n.stations.allSatisfy {
                abs($0.location.lat - r.center.latitude) <= r.span.latitudeDelta / 2
                    && abs($0.location.lon - r.center.longitude) <= r.span.longitudeDelta / 2
            })
        }
    }

    /// 放大時只畫經過畫面的路段；離開畫面再回來會分成兩段
    func testRailwayDrawsOnlyVisibleRuns() throws {
        // 往東 100 公里、折回來，每 1 公里一點
        let out = (0...100).map { GeoPoint(lat: 35, lon: 135 + Double($0) * 0.011) }
        let back = (0...100).map { GeoPoint(lat: 35.2, lon: 136.1 - Double($0) * 0.011) }
        let overlay = RailwayOverlay(segments: [(out + back).map { ($0, 0) }], width: 5, dashColor: .red, outlineColor: .red)
        let line = try XCTUnwrap(overlay.lines.first)
        let a = MKMapPoint(CLLocationCoordinate2D(latitude: 35.3, longitude: 135.5))
        let b = MKMapPoint(CLLocationCoordinate2D(latitude: 34.9, longitude: 135.6))
        let clip = MKMapRect(x: a.x, y: a.y, width: b.x - a.x, height: b.y - a.y)
        let runs = RailwayRenderer.visibleRuns(of: line, in: clip, unit: 1, shifted: false)
        XCTAssertEqual(runs.count, 2)
        XCTAssertLessThan(runs.map(\.count).reduce(0, +), 30)
        // 縮小到整條線只有幾百點長：整條畫
        let wide = RailwayRenderer.visibleRuns(of: line, in: clip, unit: line.distances[201] / 300, shifted: false)
        XCTAssertEqual(wide, [0...201])
    }
}
