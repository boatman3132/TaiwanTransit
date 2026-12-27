import XCTest
@testable import TaiwanTransit

/// 桃園、臺中、高雄 YouBike 2.0 開放資料（樣本取自 2026-12-01 的實際回應，只留兩站）
final class OpenDataYouBikeTests: XCTestCase {

    /// 桃園：`{"retVal":[…]}`，act 有時是數字，sbi_detail 是物件
    static let taoyuan = #"""
    {"retCode":1,"updated_at":"2026-12-01 12:40:47","retVal":[
     {"scity":"桃園市","sna":"YouBike2.0_君臨公園","sarea":"八德區","ar":"忠勇六街1號對面人行道","sno":"500301001","tot":"44","sbi":"23",
      "mday":"20261201124004","lat":"24.964524","lng":"121.305469","bemp":"21","act":1,"sbi_detail":{"yb2":"14","eyb":"9"}},
     {"scity":"桃園市","sna":"YouBike2.0_大和公園","sarea":"八德區","ar":"銀和街31號對面公園","sno":"500301002","tot":"30","sbi":"5",
      "mday":"20261201124004","lat":"24.95","lng":"121.30","bemp":"25","act":"0","sbi_detail":{"yb2":"5","eyb":"0"}}]}
    """#

    /// 臺中：直接是陣列，sbi_detail 是 "2.0 台數,2.0E 台數"
    static let taichung = #"""
    [{"scity":"台中市","sna":"YouBike2.0_綠川東中山路口","sarea":"中區","ar":"綠川東街\/中山路口(東側)","sno":"500601001","tot":"16","sbi":"4",
      "mday":"20261201123904","lat":"24.13785","lng":"120.68337","bemp":"12","act":"1","sbi_detail":"3,1"},
     {"scity":"台中市","sna":"YouBike2.0_沒有座標","sno":"500601999","tot":"10","sbi":"0","lat":"","lng":"","act":"1","sbi_detail":""}]
    """#

    /// 高雄：`{"data":{"retVal":[…]}}`
    static let kaohsiung = #"""
    {"contentType":"application/json","isImage":false,"data":{"retCode":1,"updated_at":"2026-12-01 12:39:39","retVal":[
     {"scity":"高雄市","sna":"YouBike2.0_捷運美麗島站(10號出口)","sarea":"新興區","ar":"中山一路168號前方","sno":"501201001","tot":"23","sbi":"0",
      "mday":"20261201123904","lat":"22.63213","lng":"120.30212","bemp":"0","act":"0","sbi_detail":{"yb2":"0","eyb":"0"}},
     {"scity":"高雄市","sna":"YouBike2.0_捷運美麗島站(2號出口)","sarea":"新興區","ar":"中山一路83號旁停車場前方","sno":"501201002","tot":"40","sbi":"19",
      "mday":"20261201123904","lat":"22.63035","lng":"120.3021","bemp":"21","act":"1","sbi_detail":{"yb2":"18","eyb":"1"}}]}}
    """#

    func testDecodesAllThreeWrappers() throws {
        XCTAssertEqual(try OpenDataYouBike.decode(Data(Self.taoyuan.utf8)).count, 2)
        XCTAssertEqual(try OpenDataYouBike.decode(Data(Self.taichung.utf8)).count, 2)
        XCTAssertEqual(try OpenDataYouBike.decode(Data(Self.kaohsiung.utf8)).count, 2)
        XCTAssertThrowsError(try OpenDataYouBike.decode(Data(#"{"error":"x"}"#.utf8)))
    }

    func testTaoyuanStationsAndAvailability() throws {
        let raw = try OpenDataYouBike.decode(Data(Self.taoyuan.utf8))
        let stations = raw.compactMap(OpenDataYouBike.location)
        XCTAssertEqual(stations.map(\.id), ["ybk-500301001", "ybk-500301002"])
        XCTAssertEqual(stations[0].name, "君臨公園")
        XCTAssertEqual(stations[0].capacity, 44)
        XCTAssertTrue(BikeProviders.isOpenData(stationID: stations[0].id), "查即時數量不必經過 TDX")

        let all = OpenDataYouBike.availability(raw, around: stations[0].location, radius: 5000)
        let a = try XCTUnwrap(all["ybk-500301001"])
        XCTAssertEqual(a.availableBikes, 23)
        XCTAssertEqual(a.generalBikes, 14)
        XCTAssertEqual(a.electricBikes, 9)
        XCTAssertEqual(a.emptyDocks, 21)
        XCTAssertTrue(a.isActive, "act 是數字 1")
        XCTAssertNotNil(a.updatedAt)
        XCTAssertEqual(all["ybk-500301002"]?.isActive, false)
    }

    func testTaichungDetailStringAndMissingCoordinates() throws {
        let raw = try OpenDataYouBike.decode(Data(Self.taichung.utf8))
        XCTAssertEqual(raw.compactMap(OpenDataYouBike.location).map(\.id), ["ybk-500601001"], "沒有座標的站略過")
        let a = try XCTUnwrap(OpenDataYouBike.availability(raw, around: GeoPoint(lat: 24.13785, lon: 120.68337), radius: 100)["ybk-500601001"])
        XCTAssertEqual(a.generalBikes, 3)
        XCTAssertEqual(a.electricBikes, 1)
    }

    func testKaohsiungOnlyStationsInRadius() throws {
        let raw = try OpenDataYouBike.decode(Data(Self.kaohsiung.utf8))
        let near = OpenDataYouBike.availability(raw, around: GeoPoint(lat: 22.63213, lon: 120.30212), radius: 50)
        XCTAssertEqual(Array(near.keys), ["ybk-501201001"])
    }

    func testOnlyNearbyCitiesAreDownloaded() {
        let taichungStation = GeoPoint(lat: 24.1372, lon: 120.6869)
        XCTAssertEqual(OpenDataYouBike.feeds.filter { $0.covers(taichungStation, radius: 1000) }.map(\.city), [.Taichung])
        XCTAssertFalse(OpenDataYouBike.twinCity.covers(taichungStation, radius: 1000))

        let kaohsiung = GeoPoint(lat: 22.6312, lon: 120.3021)
        XCTAssertEqual(OpenDataYouBike.feeds.filter { $0.covers(kaohsiung, radius: 1000) }.map(\.city), [.Kaohsiung])

        // 桃園與新北交界（鶯歌／八德）：兩邊都下載
        let border = GeoPoint(lat: 24.955, lon: 121.33)
        XCTAssertTrue(OpenDataYouBike.twinCity.covers(border, radius: 1000))
        XCTAssertTrue(OpenDataYouBike.taoyuan.covers(border, radius: 1000))

        // 臺南、新竹：沒有開放資料，交給 TDX
        XCTAssertFalse(OpenDataYouBike.covers(GeoPoint(lat: 22.9971, lon: 120.2127), radius: 1000))
        XCTAssertFalse(OpenDataYouBike.covers(GeoPoint(lat: 24.8015, lon: 120.9718), radius: 1000))
    }

    func testCitiesWithOpenDataSkipTDXStationLists() {
        let parts = TDXBikeProvider().stationParts
        for city in [TDXCity.Taoyuan, .Taichung, .Kaohsiung, .Taipei, .NewTaipei] {
            XCTAssertFalse(parts.contains(TDXBikeProvider.partPrefix + city.rawValue), "\(city) 不應從 TDX 下載")
        }
        XCTAssertTrue(parts.contains("tao-youbike"))
        XCTAssertTrue(parts.contains("txg-youbike"))
        XCTAssertTrue(parts.contains("khh-youbike"))
        XCTAssertTrue(parts.contains("tdx-Hsinchu"))
    }

    // MARK: 下載

    private final class Recorder: @unchecked Sendable {
        private let lock = NSLock()
        private var _count = 0, _date = Date(timeIntervalSince1970: 0), _failing = false
        var count: Int { lock.withLock { _count } }
        var date: Date {
            get { lock.withLock { _date } }
            set { lock.withLock { _date = newValue } }
        }
        var failing: Bool {
            get { lock.withLock { _failing } }
            set { lock.withLock { _failing = newValue } }
        }
        func next() -> Int { lock.withLock { _count += 1; return _count } }
    }

    func testSameFileIsDownloadedOnceForSimultaneousRequests() async throws {
        let recorder = Recorder()
        let file = OpenDataFileCache<Int>(now: { recorder.date }) {
            let n = recorder.next()
            try await Task.sleep(nanoseconds: 50_000_000)
            return n
        }
        let values = try await withThrowingTaskGroup(of: Int.self) { group in
            for _ in 0..<4 { group.addTask { try await file.value() } }
            return try await group.reduce(into: [Int]()) { $0.append($1) }
        }
        XCTAssertEqual(values, [1, 1, 1, 1], "地圖、借車站、還車站同時要同一個檔案，只下載一次")

        recorder.date = recorder.date.addingTimeInterval(100)
        let recent = try await file.value(maxAge: BikeDataAge.recent)
        XCTAssertEqual(recent, 1, "規劃路線時 3 分鐘內的可以直接用")
        let live = try await file.value()
        XCTAssertEqual(live, 2, "要最新的就重新下載")
    }

    func testFailedDownloadIsRetried() async throws {
        let recorder = Recorder()
        recorder.failing = true
        let file = OpenDataFileCache<Int> {
            if recorder.failing { throw TransitError.offline }
            return recorder.next()
        }
        do { _ = try await file.value(); XCTFail("應該失敗") } catch {}
        recorder.failing = false
        let value = try await file.value()
        XCTAssertEqual(value, 1, "失敗的不留在快取裡")
    }

    func testNewTaipeiPagesAreJoinedInOrder() async throws {
        func page(_ range: Range<Int>) -> Data {
            Data(("[" + range.map { "{\"sno\":\"\($0)\"}" }.joined(separator: ",") + "]").utf8)
        }
        func download(total: Int) async throws -> (list: [NTPCYouBikeRaw.Station], requests: Int) {
            let recorder = Recorder()
            let list = try await NTPCYouBikeCache.download { url in
                _ = recorder.next()
                let items = URLComponents(url: url, resolvingAgainstBaseURL: false)?.queryItems
                let n = Int(items?.first { $0.name == "page" }?.value ?? "") ?? 0
                return page(min(n * 1000, total)..<min((n + 1) * 1000, total))
            }
            return (list, recorder.count)
        }
        let now = try await download(total: 1_635)
        XCTAssertEqual(now.list.map(\.sno.value), (0..<1_635).map(String.init))
        XCTAssertEqual(now.requests, 2)
        let more = try await download(total: 2_300)
        XCTAssertEqual(more.list.count, 2_300, "以後超過兩頁時繼續往後抓")
        XCTAssertEqual(more.requests, 3)
    }
}
