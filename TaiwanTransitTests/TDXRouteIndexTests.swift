import XCTest
@testable import TaiwanTransit

/// 公車路線本機索引：下載一次後都在本機搜尋、存到磁碟、過期背景更新、下載失敗用舊資料。
final class TDXRouteIndexTests: XCTestCase {
    private var directory: URL!

    override func setUp() {
        super.setUp()
        directory = FileManager.default.temporaryDirectory
            .appendingPathComponent("TDXRouteIndexTests-\(UUID().uuidString)", isDirectory: true)
    }

    override func tearDown() {
        try? FileManager.default.removeItem(at: directory)
        super.tearDown()
    }

    private static func route(_ name: String, city: TDXCity = .Taipei) -> BusRoute {
        BusRoute(source: .tdx, providerID: "\(city.uidPrefix)\(name)", name: name, departure: "", destination: "",
                 city: city.rawValue, cityName: city.zhName, operatorName: "")
    }

    private static let taipei = ["307", "1307", "307區", "紅5", "藍1"].map { route($0) }
    private static let newTaipei = ["307", "藍1"].map { route($0, city: .NewTaipei) }

    private func makeIndex(_ counter: DownloadCounter, delay: TimeInterval = 0,
                           failing: Set<TDXCity> = [],
                           now: @escaping @Sendable () -> Date = { Date() }) -> TDXRouteIndex {
        TDXRouteIndex(directory: directory, download: { city in
            counter.increment(city)
            if delay > 0 { try await Task.sleep(nanoseconds: UInt64(delay * 1_000_000_000)) }
            if failing.contains(city) { throw TransitError.rateLimited }
            return city == .NewTaipei ? Self.newTaipei : Self.taipei
        }, now: now)
    }

    func testSearchDownloadsOnceThenStaysLocal() async throws {
        let counter = DownloadCounter()
        let index = makeIndex(counter)
        let first = try await index.search("307", in: [.Taipei])
        XCTAssertEqual(first.map(\.name), ["307", "307區", "1307"], "完全相符 > 開頭相符 > 包含")
        _ = try await index.search("30", in: [.Taipei])
        _ = try await index.search("紅", in: [.Taipei])
        XCTAssertEqual(counter.count(.Taipei), 1, "同一縣市只下載一次")
    }

    func testIndexIsSavedOnDisk() async throws {
        let counter = DownloadCounter()
        _ = try await makeIndex(counter).search("307", in: [.Taipei])
        // 模擬 App 重開：新的索引物件直接讀本機檔案
        let reopened = makeIndex(counter)
        let result = try await reopened.search("藍", in: [.Taipei])
        XCTAssertEqual(result.map(\.name), ["藍1"])
        XCTAssertEqual(counter.count(.Taipei), 1)
        let statuses = await reopened.statuses()
        XCTAssertEqual(statuses.map(\.city), [.Taipei])
        XCTAssertEqual(statuses.first?.routeCount, Self.taipei.count)
    }

    func testConcurrentSearchesShareOneDownload() async throws {
        let counter = DownloadCounter()
        let index = makeIndex(counter, delay: 0.2)
        try await withThrowingTaskGroup(of: [BusRoute].self) { group in
            for q in ["3", "30", "307"] { group.addTask { try await index.search(q, in: [.Taipei]) } }
            for try await _ in group {}
        }
        XCTAssertEqual(counter.count(.Taipei), 1)
    }

    func testStaleIndexIsServedThenRefreshedInBackground() async throws {
        let counter = DownloadCounter()
        _ = try await makeIndex(counter).search("307", in: [.Taipei])
        let later = Date().addingTimeInterval(TDXRouteIndex.maxAge + 3600)
        let index = makeIndex(counter, now: { later })
        let result = try await index.search("307", in: [.Taipei])
        XCTAssertFalse(result.isEmpty, "過期也先回舊資料")
        for _ in 0..<50 where counter.count(.Taipei) < 2 { try await Task.sleep(nanoseconds: 20_000_000) }
        XCTAssertEqual(counter.count(.Taipei), 2, "背景重新下載一次")
    }

    func testFailedDownloadKeepsOldIndex() async throws {
        let counter = DownloadCounter()
        _ = try await makeIndex(counter).search("307", in: [.Taipei])
        let failing = makeIndex(counter, failing: [.Taipei])
        do {
            try await failing.refresh(.Taipei)
            XCTFail("應該丟出錯誤")
        } catch {}
        let result = try await failing.search("紅", in: [.Taipei])
        XCTAssertEqual(result.map(\.name), ["紅5"])
    }

    func testOneFailingCityDoesNotHideOthers() async throws {
        let counter = DownloadCounter()
        let index = makeIndex(counter, failing: [.NewTaipei])
        let result = try await index.search("307", in: [.Taipei, .NewTaipei])
        XCTAssertTrue(result.allSatisfy { $0.city == TDXCity.Taipei.rawValue })
        XCTAssertFalse(result.isEmpty)

        let allFailing = makeIndex(DownloadCounter(), failing: [.NewTaipei])
        do {
            _ = try await allFailing.search("307", in: [.NewTaipei])
            XCTFail("全部縣市都失敗時應該丟出錯誤")
        } catch {
            XCTAssertEqual(error as? TransitError, .rateLimited)
        }
    }

    func testSearchMergesCitiesAndLimitsResults() async throws {
        let index = makeIndex(DownloadCounter())
        let result = try await index.search("307", in: [.Taipei, .NewTaipei])
        XCTAssertEqual(result.filter { $0.name == "307" }.count, 2, "雙北各一條 307")
        let limited = try await index.search("307", in: [.Taipei, .NewTaipei], limit: 2)
        XCTAssertEqual(limited.count, 2)
        let empty = try await index.search("  ", in: [.Taipei])
        XCTAssertTrue(empty.isEmpty)
    }
}

private final class DownloadCounter: @unchecked Sendable {
    private let lock = NSLock()
    private var counts: [TDXCity: Int] = [:]
    func increment(_ city: TDXCity) { lock.withLock { counts[city, default: 0] += 1 } }
    func count(_ city: TDXCity) -> Int { lock.withLock { counts[city] ?? 0 } }
}
