import MapKit
import XCTest
@testable import TaiwanTransit

/// 地圖縮小時留下哪些車站（`StationTier`）
final class StationTierTests: XCTestCase {
    func testZoomingOutOnlyRemovesStations() {
        for limits in [StationTierLimits.metro, .tra, .hsr, .alishan] {
            let details = stride(from: 1.0, through: 1_000, by: 1).map(limits.detail(atMetersPerPoint:))
            XCTAssertEqual(details.first, .all)
            XCTAssertEqual(details.last, .linesOnly)
            XCTAssertEqual(details, details.sorted(by: >), "縮小時級別只會越來越少")
        }
    }

    func testEachLevelKeepsTheRightTiers() {
        func shown(_ detail: StationDetail) -> [StationTier] { [.regular, .important, .primary].filter(detail.shows) }
        XCTAssertEqual(shown(.all), [.regular, .important, .primary])
        XCTAssertEqual(shown(.important), [.important, .primary])
        XCTAssertEqual(shown(.primary), [.primary])
        XCTAssertEqual(shown(.linesOnly), [])
    }

    func testTRATiersFollowStationGrades() throws {
        let stations = try XCTUnwrap(TRANetwork.shared).stations
        XCTAssertTrue(stations.allSatisfy { $0.grade != nil }, "每一站都要有等級")
        XCTAssertEqual(Set(stations.filter { $0.tier == .primary }.map(\.name)), ["臺北", "臺中", "高雄", "花蓮"])
        let first = Set(stations.filter { $0.tier == .important }.map(\.name))
        XCTAssertEqual(first.count, 28)
        XCTAssertTrue(first.isSuperset(of: ["基隆", "板橋", "新竹", "嘉義", "臺南", "宜蘭", "臺東"]))
    }

    func testHSRTiersFollowStoppingPatterns() {
        func names(_ tier: StationTier) -> Set<String> { Set(THSRNetwork.shared.stations.filter { $0.tier == tier }.map(\.name)) }
        XCTAssertEqual(names(.primary), ["南港", "台北", "板橋", "台中", "左營"], "直達車停靠站")
        XCTAssertEqual(names(.important), ["桃園", "新竹", "嘉義", "台南"], "跳站車多停的站")
        XCTAssertEqual(names(.regular), ["苗栗", "彰化", "雲林"])
    }

    func testMetroTiersFollowRidershipWithinEachNetwork() throws {
        let systems = try XCTUnwrap(MetroNetwork.loadBundled()).systems
        for system in systems {
            let names = Dictionary(grouping: system.stations, by: \.name)
            let primary = names.filter { MetroRidership.shared.tier(of: $0.value[0].id) == .primary }
            XCTAssertEqual(primary.count, Int((Double(names.count) * 0.1).rounded(.up)), system.name)
            for stations in names.values {
                XCTAssertEqual(Set(stations.map { MetroRidership.shared.tier(of: $0.id) }).count, 1, "轉乘站各線要同一級")
            }
        }
        for id in ["TRTC-R10", "TRTC-BL12", "TRTC-BL11", "TRTC-BL18", "TYMC-A1"] {
            XCTAssertEqual(MetroRidership.shared.tier(of: id), .primary, id)
        }
        XCTAssertEqual(MetroRidership.shared.tier(of: "TRTC-MK04"), .regular)
    }

    func testRidershipRankingSumsToSameStation() throws {
        let system = try XCTUnwrap(MetroNetwork.loadBundled()?.systems.first { $0.id == "TMRT" })
        let counts = Dictionary(uniqueKeysWithValues: system.stations.enumerated().map { ($1.id, $0) })
        let ridership = MetroRidership(daily: counts, systems: [system])
        XCTAssertEqual(ridership.tier(of: system.stations.last!.id), .primary)
        XCTAssertEqual(ridership.tier(of: system.stations.first!.id), .regular)
    }

    // MARK: 站名排版

    private let region = MKCoordinateRegion(center: CLLocationCoordinate2D(latitude: 25.0, longitude: 121.5),
                                            span: MKCoordinateSpan(latitudeDelta: 0.1, longitudeDelta: 0.1))
    private func project(_ p: GeoPoint) -> CGPoint? { CGPoint(x: (p.lon - 121.5) * 10_000, y: (25.0 - p.lat) * 10_000) }
    private func candidate(_ id: String, lon: Double, priority: Double) -> StationNameLayout.Candidate {
        StationNameLayout.Candidate(id: id, name: "站名\(id)", point: GeoPoint(lat: 25, lon: lon), dotSize: 11, isKey: true, priority: priority)
    }

    func testBusierStationWinsOverCloserStation() {
        let near = candidate("near", lon: 121.5, priority: 1), busy = candidate("busy", lon: 121.5005, priority: 2)
        XCTAssertEqual(StationNameLayout.place([near, busy], in: region, project: project).map(\.id), ["busy"])
    }

    func testBlockedNameMovesBesideTheStation() {
        let a = candidate("A", lon: 121.5, priority: 2), b = candidate("B", lon: 121.502, priority: 1)
        let placed = StationNameLayout.placeAround([b, a], in: region, bounds: .infinite, avoiding: [],
                                                   badge: { CGSize(width: $0.dotSize, height: $0.dotSize) }, project: project)
        XCTAssertEqual(placed.map(\.candidate.id), ["A", "B"])
        XCTAssertEqual(placed[0].offset.x, 0)
        XCTAssertGreaterThan(placed[0].offset.y, 0, "優先的站名在圓點正下方")
        XCTAssertFalse(placed[0].rect.intersects(placed[1].rect))
    }

    /// 台北車站的字不能蓋掉旁邊的西門；真的太擠時收起來的是人少的站，而且不會留下沒有站名的圓點
    func testThinningKeepsTheBusiestStations() {
        func thin(_ list: [StationNameLayout.Candidate]) -> [String: CGPoint] {
            Dictionary(uniqueKeysWithValues: StationNameLayout.placeAround(
                list, in: region, bounds: .infinite, avoiding: [], badge: { CGSize(width: $0.dotSize, height: $0.dotSize) },
                claimsBadge: { _ in true }, project: project).map { ($0.candidate.id, $0.offset) })
        }
        let main = candidate("A", lon: 121.5, priority: 3)
        let below = StationNameLayout.Candidate(id: "B", name: "站名B", point: GeoPoint(lat: 24.998, lon: 121.5), dotSize: 11,
                                                isKey: true, priority: 2)
        let placed = thin([main, below])
        XCTAssertEqual(Set(placed.keys), ["A", "B"])
        XCTAssertNotEqual(placed["A"]?.x == 0 && (placed["A"]?.y ?? 0) > 0, true, "正下方是 B 的圓點，要換位置")
        XCTAssertEqual(Set(thin([main, candidate("C", lon: 121.5005, priority: 1)]).keys), ["A"], "圓點疊在一起時留人多的")
    }
}
