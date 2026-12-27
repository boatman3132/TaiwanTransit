import XCTest
@testable import TaiwanTransit

/// App 在背景時更新附近 YouBike 站點（BikeBackgroundRefresh）
final class BikeBackgroundRefreshTests: XCTestCase {
    private let here = GeoPoint(lat: 25.0330, lon: 121.5654)
    private let now = Date()
    private var fileURL: URL!

    override func setUp() {
        fileURL = FileManager.default.temporaryDirectory.appendingPathComponent("\(UUID().uuidString).json")
    }

    override func tearDown() { try? FileManager.default.removeItem(at: fileURL) }

    private struct Provider: BikeProvider {
        var counts: [String: Int] = [:]
        var error: Error?
        var stationParts: [String] { [] }
        func stations(part: String) async throws -> [BikeStation] { [] }
        func availability(around point: GeoPoint, radius: Double, maxAge: TimeInterval) async throws -> [String: BikeAvailability] {
            if let error { throw error }
            return counts.mapValues { BikeAvailability(availableBikes: $0, emptyDocks: 5, isActive: true) }
        }
    }

    private func station(_ id: String, metresNorth: Double) -> BikeStation {
        .location(id: id, name: id, address: "", location: GeoPoint(lat: here.lat + metresNorth / 110_540, lon: here.lon),
                  capacity: 20, systemName: "YouBike 2.0")
    }

    func testSavesNearbyStationsForNextLaunch() async throws {
        let stations = [station("near", metresNorth: 200), station("far", metresNorth: 3_000)]
        let count = try await BikeBackgroundRefresh.refresh(around: here, stations: stations, provider: Provider(counts: ["near": 7, "far": 9]),
                                                            fileURL: fileURL, now: now)
        XCTAssertEqual(count, 1, "只更新附近的站")
        let shown = BikeHistory.load(from: fileURL).apply(to: stations, now: now)
        XCTAssertEqual(shown[0].availableBikes, 7)
        XCTAssertFalse(shown[1].isAvailabilityKnown)
    }

    func testFailureKeepsEarlierCounts() async throws {
        let stations = [station("near", metresNorth: 200)]
        _ = try await BikeBackgroundRefresh.refresh(around: here, stations: stations, provider: Provider(counts: ["near": 7]), fileURL: fileURL, now: now)
        do {
            _ = try await BikeBackgroundRefresh.refresh(around: here, stations: stations, provider: Provider(error: TransitError.offline),
                                                        fileURL: fileURL, now: now)
            XCTFail("應該丟出錯誤")
        } catch {}
        XCTAssertEqual(BikeHistory.load(from: fileURL).apply(to: stations, now: now)[0].availableBikes, 7)
    }

    func testRunsAboutEveryHalfHour() {
        XCTAssertTrue(BikeBackgroundRefresh.isDue(last: nil, now: now))
        XCTAssertFalse(BikeBackgroundRefresh.isDue(last: now.addingTimeInterval(-10 * 60), now: now))
        XCTAssertTrue(BikeBackgroundRefresh.isDue(last: now.addingTimeInterval(-30 * 60), now: now))
    }

    func testWiFiOnlyUnlessAllowed() {
        XCTAssertTrue(BikeBackgroundRefresh.canUse(isExpensive: false, isConstrained: false, allowsCellular: false))
        XCTAssertFalse(BikeBackgroundRefresh.canUse(isExpensive: true, isConstrained: false, allowsCellular: false))
        XCTAssertTrue(BikeBackgroundRefresh.canUse(isExpensive: true, isConstrained: false, allowsCellular: true))
        XCTAssertFalse(BikeBackgroundRefresh.canUse(isExpensive: false, isConstrained: true, allowsCellular: true), "低數據模式一律不更新")
    }

    func testMergeKeepsNewerCounts() {
        func history(_ bikes: Int, _ date: Date) -> BikeHistory {
            var s = station("A", metresNorth: 0)
            s = s.applying(BikeAvailability(availableBikes: bikes, emptyDocks: 1, isActive: true))
            var h = BikeHistory()
            h.record([s], at: date)
            return h
        }
        var old = history(1, now.addingTimeInterval(-600))
        old.merge(history(9, now))
        XCTAssertEqual(old.entries["A"]?.station.availableBikes, 9)
        old.merge(history(3, now.addingTimeInterval(-300)))
        XCTAssertEqual(old.entries["A"]?.station.availableBikes, 9, "比較舊的不會蓋掉新的")
    }

    /// 路線查詢框全選時：輸入取代整串、刪除清空
    func testKeypadReplacesSelectedText() {
        XCTAssertEqual(RouteKeypad.inserting("3", into: "46", isAllSelected: true), "3")
        XCTAssertEqual(RouteKeypad.inserting("3", into: "46", isAllSelected: false), "463")
        XCTAssertEqual(RouteKeypad.deleting(from: "46", isAllSelected: true), "")
        XCTAssertEqual(RouteKeypad.deleting(from: "46", isAllSelected: false), "4")
    }
}
