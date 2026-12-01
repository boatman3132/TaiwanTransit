import XCTest
@testable import TaiwanTransit

/// YouBike 查詢失敗時改用上一次的資料，不會整批變成 0。
final class BikeHistoryTests: XCTestCase {
    private let center = GeoPoint(lat: 25.0478, lon: 121.5170)

    private func station(_ id: String, bikes: Int, docks: Int, known: Bool = true, lat: Double = 25.0480) -> BikeStation {
        BikeStation(id: id, name: id, address: "", location: GeoPoint(lat: lat, lon: 121.5170), distance: 0,
                    availableBikes: bikes, generalBikes: nil, electricBikes: nil, emptyDocks: docks, capacity: 30,
                    isActive: true, updatedAt: nil, systemName: "YouBike 2.0", isAvailabilityKnown: known)
    }

    func testTDXMissingAvailabilityIsUnknownNotZero() throws {
        let raw = TDXRaw.BikeStation(StationUID: "TPE1", StationName: TDXRaw.Name(Zh_tw: "臺北車站", En: nil),
                                     StationPosition: TDXRaw.Position(PositionLon: 121.517, PositionLat: 25.048),
                                     StationAddress: nil, BikesCapacity: 30, ServiceType: 2)
        // 站點清單只有位置；這站沒有查到即時數量時要標成未知，而不是 0 台
        let mapped = try XCTUnwrap(TDXBikeProvider.station(raw))
        XCTAssertFalse(mapped.isAvailabilityKnown, "可借可還查不到時要標成未知，而不是 0 台")
        XCTAssertNil(TDXBikeProvider.availability([])[mapped.id])
    }

    func testUnknownStationsUseLastKnownCounts() {
        var history = BikeHistory()
        let earlier = Date().addingTimeInterval(-120)
        history.record([station("A", bikes: 7, docks: 12), station("B", bikes: 3, docks: 20)], at: earlier)
        // 這次 A 查不到、B 有查到、C 查不到也沒有紀錄
        let merged = history.apply(to: [station("A", bikes: 0, docks: 0, known: false),
                                         station("B", bikes: 5, docks: 18),
                                         station("C", bikes: 0, docks: 0, known: false)])
        XCTAssertEqual(merged[0].availableBikes, 7)
        XCTAssertEqual(merged[0].emptyDocks, 12)
        XCTAssertEqual(merged[0].cachedAt, earlier, "標上那次查詢的時間")
        XCTAssertEqual(merged[1].availableBikes, 5, "這次有查到的用新的")
        XCTAssertNil(merged[1].cachedAt)
        XCTAssertFalse(merged[2].isAvailabilityKnown, "沒有紀錄的維持未知，不顯示成 0")
    }

    func testUnknownCountsAreNotRecorded() {
        var history = BikeHistory()
        history.record([station("A", bikes: 7, docks: 12)], at: Date())
        history.record([station("A", bikes: 0, docks: 0, known: false)], at: Date())
        let merged = history.apply(to: [station("A", bikes: 0, docks: 0, known: false)])
        XCTAssertEqual(merged[0].availableBikes, 7, "查不到的那次不能蓋掉上一次的數量")
    }

    func testWholeQueryFailureShowsNearbyHistory() {
        var history = BikeHistory()
        history.record([station("near", bikes: 4, docks: 9), station("far", bikes: 1, docks: 1, lat: 25.10)], at: Date())
        let fallback = history.stations(near: center, radius: 800)
        XCTAssertEqual(fallback.map(\.id), ["near"])
        XCTAssertNotNil(fallback.first?.cachedAt)
        XCTAssertEqual(fallback.first?.availableBikes, 4)
    }

    func testOldHistoryIsDropped() {
        var history = BikeHistory()
        history.record([station("A", bikes: 7, docks: 12)], at: Date().addingTimeInterval(-BikeHistory.maxAge - 60))
        history.prune(now: Date())
        XCTAssertTrue(history.entries.isEmpty)
    }

    func testSavedOnDisk() throws {
        let url = FileManager.default.temporaryDirectory.appendingPathComponent("BikeHistory-\(UUID().uuidString).json")
        defer { try? FileManager.default.removeItem(at: url) }
        var history = BikeHistory()
        history.record([station("A", bikes: 7, docks: 12)], at: Date())
        history.save(to: url)
        let loaded = BikeHistory.load(from: url)
        XCTAssertEqual(loaded.entries["A"]?.station.availableBikes, 7)
    }
}
