import XCTest
import MapKit
@testable import TaiwanTransit

/// YouBike 站點位置存在手機：只下載一次，移動地圖時在本機找站點；即時數量停下 5 秒後才查。
final class BikeStationIndexTests: XCTestCase {
    /// 假的資料來源：記錄每一份被下載幾次
    final class FakeProvider: BikeProvider, @unchecked Sendable {
        var parts: [String: Result<[BikeStation], Error>]
        private let lock = NSLock()
        private var _downloads: [String: Int] = [:]
        var downloads: [String: Int] { lock.withLock { _downloads } }

        init(parts: [String: Result<[BikeStation], Error>]) { self.parts = parts }

        var stationParts: [String] { parts.keys.sorted() }

        func stations(part: String) async throws -> [BikeStation] {
            lock.withLock { _downloads[part, default: 0] += 1 }
            return try parts[part]!.get()
        }

        func availability(around point: GeoPoint, radius: Double, maxAge: TimeInterval) async throws -> [String: BikeAvailability] { [:] }
    }

    private func station(_ id: String, lat: Double, lon: Double = 121.5170) -> BikeStation {
        .location(id: id, name: id, address: "", location: GeoPoint(lat: lat, lon: lon), capacity: 20, systemName: "YouBike 2.0")
    }

    private func tempDirectory() -> URL {
        let url = FileManager.default.temporaryDirectory.appendingPathComponent("BikeIndex-\(UUID().uuidString)", isDirectory: true)
        addTeardownBlock { try? FileManager.default.removeItem(at: url) }
        return url
    }

    func testDownloadsOnceThenReadsFromDisk() async {
        let dir = tempDirectory()
        let provider = FakeProvider(parts: ["tdx-Taipei": .success([station("A", lat: 25.04), station("B", lat: 25.05)]),
                                            "tdx-NewTaipei": .success([station("C", lat: 25.01)])])
        let first = await BikeStationIndex(directory: dir).stations(from: provider)
        XCTAssertEqual(Set(first.stations.map(\.id)), ["A", "B", "C"])
        XCTAssertEqual(provider.downloads, ["tdx-Taipei": 1, "tdx-NewTaipei": 1])

        // 重開 App（新的索引、同一個資料夾）：直接讀手機，不再下載
        let second = await BikeStationIndex(directory: dir).stations(from: provider)
        XCTAssertEqual(second.stations.count, 3)
        XCTAssertEqual(provider.downloads, ["tdx-Taipei": 1, "tdx-NewTaipei": 1], "已存在手機的站點不會再下載")
        XCTAssertFalse(second.stations.contains { $0.isAvailabilityKnown }, "站點清單沒有即時數量")
    }

    func testFailedPartIsRetriedNextTime() async {
        let dir = tempDirectory()
        let provider = FakeProvider(parts: ["tdx-Taipei": .success([station("A", lat: 25.04)]),
                                            "tdx-Taichung": .failure(TransitError.rateLimited)])
        let index = BikeStationIndex(directory: dir)
        let first = await index.stations(from: provider)
        XCTAssertEqual(first.stations.map(\.id), ["A"], "下載失敗的那份先略過，其他照常顯示")
        XCTAssertEqual(first.missingParts, 1)

        provider.parts["tdx-Taichung"] = .success([station("T", lat: 24.15, lon: 120.68)])
        let second = await index.stations(from: provider)
        XCTAssertEqual(Set(second.stations.map(\.id)), ["A", "T"])
        XCTAssertEqual(provider.downloads["tdx-Taipei"], 1, "成功的那份不重複下載")
        XCTAssertEqual(provider.downloads["tdx-Taichung"], 2, "失敗的那份下次再試")
    }

    func testCityWithoutBikesIsStoredAsEmpty() async {
        let dir = tempDirectory()
        let provider = FakeProvider(parts: ["tdx-PenghuCounty": .failure(TransitError.http(404))])
        let index = BikeStationIndex(directory: dir)
        let result = await index.stations(from: provider)
        XCTAssertEqual(result.missingParts, 0, "沒有公共自行車的縣市不算失敗")
        _ = await index.stations(from: provider)
        XCTAssertEqual(provider.downloads["tdx-PenghuCounty"], 1, "7 天內不再查")
    }

    func testSkipsCitiesWithoutNearbyStations() async {
        let part = TwinCityYouBike.newTaipeiPart
        let provider = FakeProvider(parts: [part: .success([station("banqiao", lat: 25.0143, lon: 121.4634)])])
        let index = BikeStationIndex(directory: tempDirectory())
        let taipei = GeoPoint(lat: 25.0516, lon: 121.5497), banqiao = GeoPoint(lat: 25.0140, lon: 121.4630)
        let unknown = await OpenDataYouBike.isNeeded(part, around: taipei, radius: 1_000, index: index)
        XCTAssertTrue(unknown, "還沒有站點清單時照樣下載")
        _ = await index.stations(from: provider)
        let far = await OpenDataYouBike.isNeeded(part, around: taipei, radius: 1_000, index: index)
        let near = await OpenDataYouBike.isNeeded(part, around: banqiao, radius: 1_000, index: index)
        XCTAssertFalse(far, "小巨蛋附近沒有新北的站，不必下載新北的檔案")
        XCTAssertTrue(near)
    }

    func testNearbyStationsAreSortedAndLimited() {
        let center = GeoPoint(lat: 25.0478, lon: 121.5170)
        let all = [station("far", lat: 25.0700), station("near", lat: 25.0482), station("mid", lat: 25.0520),
                   station("other", lat: 25.0478, lon: 121.5300)]
        let within1km = BikeStationIndex.stations(all, near: center, radius: 1000, limit: 10)
        XCTAssertEqual(within1km.map(\.id), ["near", "mid"], "依距離排序，只取 1 公里內")
        XCTAssertEqual(within1km.first!.distance, 44, accuracy: 5)
        XCTAssertEqual(BikeStationIndex.stations(all, near: center, radius: 5000, limit: 2).map(\.id), ["near", "mid"])
    }

    // MARK: 什麼時候查即時數量

    func testFetchOnlyWhenMovedOrStale() {
        let now = Date()
        let here = GeoPoint(lat: 25.0478, lon: 121.5170)
        XCTAssertTrue(BikeModel.needsFetch(center: here, lastFetchCenter: nil, lastAttempt: nil, now: now), "第一次要查")
        XCTAssertFalse(BikeModel.needsFetch(center: GeoPoint(lat: 25.0486, lon: 121.5170), lastFetchCenter: here,
                                            lastAttempt: now.addingTimeInterval(-20), now: now),
                       "只是縮放或移動不到 150 公尺、又剛查過，不查")
        XCTAssertTrue(BikeModel.needsFetch(center: GeoPoint(lat: 25.0600, lon: 121.5170), lastFetchCenter: here,
                                           lastAttempt: now.addingTimeInterval(-20), now: now), "移到別的地方要查")
        XCTAssertTrue(BikeModel.needsFetch(center: here, lastFetchCenter: here,
                                           lastAttempt: now.addingTimeInterval(-61), now: now), "超過一分鐘要查")
    }

    func testSameRegionIsNotMovement() {
        let a = MKCoordinateRegion(center: CLLocationCoordinate2D(latitude: 25.0478, longitude: 121.517),
                                   span: MKCoordinateSpan(latitudeDelta: 0.01, longitudeDelta: 0.01))
        var moved = a
        moved.center.latitude += 0.001
        var zoomed = a
        zoomed.span.latitudeDelta = 0.02
        XCTAssertTrue(BikeModel.isSameRegion(a, a), "停下來時重複回報同一個位置不算移動")
        XCTAssertFalse(BikeModel.isSameRegion(a, moved))
        XCTAssertFalse(BikeModel.isSameRegion(a, zoomed), "縮放也算移動")
    }

    func testZoomedOutUsesDots() {
        XCTAssertGreaterThan(BikeModel.compactRadius, BikeModel.fetchRadius, "預設縮放（約 1 公里）仍顯示數量")
        XCTAssertGreaterThan(BikeModel.maxVisibleCompact, BikeModel.maxVisible, "小圓點模式可以顯示更多站")
    }

    func testThinningKeepsOnePerCell() {
        let center = GeoPoint(lat: 25.0470, lon: 121.5170)
        // 三站擠在 20 公尺內（同一個 200 公尺的格子裡）、一站在 1 公里外
        let all = [station("a", lat: 25.04700), station("b", lat: 25.04710), station("c", lat: 25.04720), station("far", lat: 25.0560)]
        let sorted = BikeStationIndex.stations(all, near: center, radius: 5000, limit: .max)
        let kept = BikeModel.thinned(sorted, cellMeters: 200, limit: 400)
        XCTAssertEqual(kept.count, 2, "擠在同一格的只留一站")
        XCTAssertEqual(kept.last?.id, "far")
    }

    func testThinningCoversWholeScreen() {
        // 10 公里見方、每 100 公尺一站（約 1 萬站）：小點要分布到畫面邊緣，不能只有中間
        let center = GeoPoint(lat: 25.0478, lon: 121.5170)
        var all: [BikeStation] = []
        for r in -50...50 { for c in -50...50 {
            all.append(station("\(r),\(c)", lat: center.lat + Double(r) * 0.0009, lon: center.lon + Double(c) * 0.001))
        } }
        let radius = 5000.0
        let inView = BikeStationIndex.stations(all, near: center, radius: radius, limit: .max)
        let kept = BikeModel.thinned(inView, cellMeters: BikeModel.dotCellMeters(viewRadius: radius), limit: BikeModel.maxVisibleCompact)
        XCTAssertLessThan(kept.count, BikeModel.maxVisibleCompact, "格子本身就限制點數，不會被數量上限從邊緣截掉")
        XCTAssertLessThan(kept.count, inView.count / 20, "小點要稀疏")
        let farthest = kept.map { $0.location.distance(to: center) }.max() ?? 0
        XCTAssertGreaterThan(farthest, radius * 0.85, "畫面邊緣也有小點")
    }

    func testDotCellIsStableWhileZooming() {
        XCTAssertEqual(BikeModel.dotCellMeters(viewRadius: 5000), BikeModel.dotCellMeters(viewRadius: 5100),
                       "稍微縮放時格子不變，小點不會跳來跳去")
    }

    func testDelaysAndRadius() {
        XCTAssertEqual(BikeModel.settleDelay, 5, "地圖停下來 5 秒後才查")
        XCTAssertEqual(BikeModel.fetchRadius, 1000, "查地圖中心方圓 1 公里")
    }
}
