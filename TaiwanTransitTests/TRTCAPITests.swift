import XCTest
@testable import TaiwanTransit

/// 臺北捷運公司 API：SOAP 回應解析、列車到站對應到內建路網
final class TRTCAPITests: XCTestCase {
    private func trtc() throws -> MetroSystem {
        let net = try XCTUnwrap(MetroNetwork.loadBundled(bundle: Bundle(for: TaiwanTransitBundleToken.self)))
        return try XCTUnwrap(net.systems.first { $0.id == "TRTC" })
    }

    private let envelopeTail = """
    <?xml version="1.0" encoding="utf-8"?><soap:Envelope xmlns:soap="http://schemas.xmlsoap.org/soap/envelope/"><soap:Body><getTrackInfoResponse xmlns="http://tempuri.org/" /></soap:Body></soap:Envelope>
    """

    func testDecodesJSONBeforeSOAPEnvelope() throws {
        let body = """
        [{"TrainNumber":"","StationName":"松山機場站","DestinationName":"南港展覽館站","CountDown":"列車進站","NowDateTime":"2020-09-03 16:16:51"},\
        {"TrainNumber":"","StationName":"六張犁站","DestinationName":"南港展覽館站","CountDown":"00:32","NowDateTime":"2020-09-03 16:16:51"}]
        """ + envelopeTail
        let tracks = try TRTCClient.decode([TRTCRaw.Track].self, from: Data(body.utf8))
        XCTAssertEqual(tracks.map(\.StationName), ["松山機場站", "六張犁站"])
        XCTAssertEqual(tracks.last?.CountDown, "00:32")
    }

    func testWrongPasswordBecomesReadableError() {
        let body = "\"您的帳號或密碼錯誤!\"" + envelopeTail
        XCTAssertThrowsError(try TRTCClient.decode([TRTCRaw.Track].self, from: Data(body.utf8))) { error in
            XCTAssertEqual(error as? TransitError, .service("臺北捷運 API 帳號或密碼錯誤。"))
        }
    }

    func testEnvelopeEscapesCredentials() {
        let xml = String(decoding: TRTCClient.envelope("getTrackInfo", ["userName": "a&b", "passWord": "<p>"]), as: UTF8.self)
        XCTAssertTrue(xml.contains("<getTrackInfo xmlns=\"http://tempuri.org/\"><passWord>&lt;p&gt;</passWord><userName>a&amp;b</userName></getTrackInfo>"))
        XCTAssertTrue(xml.hasPrefix("<?xml version=\"1.0\" encoding=\"utf-8\"?>"))
        let empty = String(decoding: TRTCClient.envelope("GetStationList", [:]), as: UTF8.self)
        XCTAssertTrue(empty.contains("<GetStationList xmlns=\"http://tempuri.org/\" />"))
    }

    // MARK: 帳號密碼

    /// 在設定頁輸入的帳號密碼：去掉前後空白存進手機；不完整或 nil 時清除
    func testCredentialsAreSavedAndCleared() throws {
        let suite = "TRTCAPITests.credentials"
        let defaults = try XCTUnwrap(UserDefaults(suiteName: suite))
        defer { defaults.removePersistentDomain(forName: suite) }
        XCTAssertNil(TRTCCredentialsStore.saved(in: defaults))
        TRTCCredentialsStore.save(TRTCCredentials(username: " member ", password: "p&w\n"), in: defaults)
        XCTAssertEqual(TRTCCredentialsStore.saved(in: defaults), TRTCCredentials(username: "member", password: "p&w"))
        TRTCCredentialsStore.save(TRTCCredentials(username: "member", password: " "), in: defaults)
        XCTAssertNil(TRTCCredentialsStore.saved(in: defaults))
        TRTCCredentialsStore.save(TRTCCredentials(username: "member", password: "p"), in: defaults)
        TRTCCredentialsStore.save(nil, in: defaults)
        XCTAssertNil(TRTCCredentialsStore.saved(in: defaults))
    }

    /// 「測試連線」要用剛輸入的帳號密碼實際查一次，不能用原本的帳號密碼或快取
    func testVerifyAsksTheServerWithTypedCredentials() async throws {
        MockTRTCServer.reset(reply: "[]" + envelopeTail)
        let config = URLSessionConfiguration.ephemeral
        config.protocolClasses = [MockTRTCServer.self]
        let client = TRTCClient(session: URLSession(configuration: config),
                                credentials: { TRTCCredentials(username: "saved", password: "old") })
        _ = try await client.trackInfo()
        let typed = TRTCCredentials(username: "typed", password: "new")
        try await client.verify(typed)
        XCTAssertEqual(MockTRTCServer.bodies.count, 2)
        XCTAssertTrue(MockTRTCServer.bodies[0].contains("<passWord>old</passWord><userName>saved</userName>"))
        XCTAssertTrue(MockTRTCServer.bodies[1].contains("<passWord>new</passWord><userName>typed</userName>"))

        MockTRTCServer.reset(reply: "\"您的帳號或密碼錯誤!\"" + envelopeTail)
        do {
            try await client.verify(typed)
            XCTFail("密碼錯誤時應該丟出錯誤")
        } catch {
            XCTAssertEqual(error as? TransitError, .service("臺北捷運 API 帳號或密碼錯誤。"))
        }
    }

    func testCountdownMinutes() {
        XCTAssertEqual(MetroLiveService.countdownMinutes("列車進站"), 0)
        XCTAssertEqual(MetroLiveService.countdownMinutes("00:29"), 0)
        XCTAssertEqual(MetroLiveService.countdownMinutes("00:32"), 1)
        XCTAssertEqual(MetroLiveService.countdownMinutes("01:28"), 1)
        XCTAssertEqual(MetroLiveService.countdownMinutes("03:17"), 3)
        XCTAssertNil(MetroLiveService.countdownMinutes(""))
        XCTAssertNil(MetroLiveService.countdownMinutes("--"))
        XCTAssertNil(MetroLiveService.countdownMinutes("資料擷取中"))
    }

    func testTracksMapToStationLinesAndDestinations() throws {
        let system = try trtc()
        func st(_ name: String) throws -> MetroStation { try XCTUnwrap(system.stations.first { $0.name == name }, name) }
        let tracks = [
            TRTCRaw.Track(StationName: "大安站", DestinationName: "動物園站", CountDown: "02:07"),
            TRTCRaw.Track(StationName: "大安站", DestinationName: "象山站", CountDown: "列車進站"),
            TRTCRaw.Track(StationName: "大安森林公園站", DestinationName: "淡水站", CountDown: "01:00"),
            TRTCRaw.Track(StationName: "臺北車站", DestinationName: "南港展覽館站", CountDown: "04:10"),
        ]
        let daan = MetroLiveService.trtcArrivals(tracks, at: try st("大安"), system: system)
        XCTAssertEqual(daan.map(\.lineID), ["BR", "R"])
        XCTAssertEqual(daan.map(\.destination), ["動物園", "象山"])
        XCTAssertEqual(daan.map(\.minutes), [2, 0])
        // 「大安森林公園」不能被當成「大安」
        XCTAssertFalse(daan.contains { $0.destination == "淡水" })

        // 臺→台；台北車站往南港展覽館是板南線
        let main = MetroLiveService.trtcArrivals(tracks, at: try st("台北車站"), system: system)
        XCTAssertEqual(main.map(\.lineID), ["BL"])
        XCTAssertEqual(main.first?.destination, "南港展覽館")
    }

    func testSharedDestinationAtTransferStationSplitsAcrossLines() throws {
        let system = try trtc()
        let station = try XCTUnwrap(system.stations.first { $0.name == "忠孝復興" })
        // 實際資料：文湖線沒有車次號，板南線有
        let tracks = [
            TRTCRaw.Track(TrainNumber: "229", StationName: "忠孝復興站", DestinationName: "南港展覽館站", CountDown: "列車進站"),
            TRTCRaw.Track(TrainNumber: "", StationName: "忠孝復興站", DestinationName: "南港展覽館站", CountDown: "00:48"),
            TRTCRaw.Track(TrainNumber: "", StationName: "忠孝復興站", DestinationName: "動物園站", CountDown: "列車進站"),
            TRTCRaw.Track(TrainNumber: "220", StationName: "忠孝復興站", DestinationName: "頂埔站", CountDown: "03:00"),
        ]
        let arrivals = MetroLiveService.trtcArrivals(tracks, at: station, system: system)
        XCTAssertEqual(arrivals.map(\.lineID), ["BL", "BR", "BR", "BL"])
        XCTAssertEqual(MetroLiveService.dedupeLive(arrivals).count, 4)

        // 兩筆都沒有車次號時，仍分給兩條路線
        let unnumbered = tracks.prefix(2).map { var t = $0; t.TrainNumber = ""; return t }
        XCTAssertEqual(Set(MetroLiveService.trtcArrivals(unnumbered, at: station, system: system).map(\.lineID)), ["BR", "BL"])
    }

    /// 環狀線（新北捷運營運）也在北捷 API 裡；輕軌、三鶯線不在
    func testCircularLineIsCoveredButLightRailIsNot() throws {
        let system = try trtc()
        func st(_ code: String) throws -> MetroStation { try XCTUnwrap(system.stations.first { $0.code == code }, code) }
        XCTAssertTrue(MetroLiveService.isTRTCLive(try st("Y14"), system: system))
        XCTAssertTrue(MetroLiveService.isTRTCLive(try st("G04"), system: system))
        XCTAssertFalse(MetroLiveService.isTRTCLive(try st("LB01"), system: system))
        XCTAssertFalse(MetroLiveService.isTRTCLive(try st("V01"), system: system))
        XCTAssertFalse(MetroLiveService.isTRTCLive(try st("MK01"), system: system))
        let tracks = [TRTCRaw.Track(StationName: "大坪林站", DestinationName: "新北產業園區站", CountDown: "02:10")]
        XCTAssertEqual(MetroLiveService.trtcArrivals(tracks, at: try st("Y07"), system: system).map(\.lineID), ["Y"])
    }

    /// 臺中、高雄也有綠線、紅線、橘線，連站碼（R10）與站名（市政府）都有相同的：不能拿臺北的列車來顯示
    func testOtherCitiesDoNotUseTheTaipeiAPI() throws {
        let net = try XCTUnwrap(MetroNetwork.loadBundled(bundle: Bundle(for: TaiwanTransitBundleToken.self)))
        let taipei = try trtc()
        for system in net.systems where system.id != "TRTC" {
            for station in system.stations {
                XCTAssertFalse(MetroLiveService.isCoveredByTRTC(station, system: system), station.id)
                XCTAssertFalse(MetroLiveService.isTRTCLive(station, system: system), station.id)
            }
        }
        func covered(_ name: String) throws -> Bool {
            MetroLiveService.isCoveredByTRTC(try XCTUnwrap(taipei.stations.first { $0.name == name }, name), system: taipei)
        }
        XCTAssertTrue(try covered("市政府"))
        XCTAssertTrue(try covered("新北產業園區"))
        XCTAssertFalse(try covered("機場第一航廈"))
        XCTAssertFalse(try covered("淡水漁人碼頭"))
    }

    func testDedupeKeepsEarliestPerLineAndDestination() {
        let a = [
            MetroArrival(lineID: "Y", destination: "大坪林站", minutes: 4),
            MetroArrival(lineID: "Y", destination: "大坪林", minutes: 2),
            MetroArrival(lineID: "Y", destination: "新北產業園區", minutes: 5),
        ]
        XCTAssertEqual(MetroLiveService.dedupeLive(a).map(\.minutes), [2, 5])
    }

    /// 實際抓到的全路網資料（2026-12-09 早上）：每一筆都要能對應到路線與方向
    func testRealSnapshotMapsEveryTrainToALineAndSide() throws {
        let system = try trtc()
        let tracks = try TRTCClient.decode([TRTCRaw.Track].self, from: Fixture.data("trtc_trackinfo.json"))
        XCTAssertEqual(tracks.count, 323)
        var total = 0
        for station in system.uniqueStations where MetroLiveService.isTRTCLive(station, system: system)
            || system.stations(named: station.name).contains(where: { MetroLiveService.isTRTCLive($0, system: system) }) {
            for a in MetroLiveService.trtcArrivals(tracks, at: station, system: system) {
                total += 1
                let line = try XCTUnwrap(system.line(forArrivalLineID: a.lineID, at: station), "\(station.name) 往 \(a.destination)")
                // 新北投、小碧潭支線只有兩站，判斷不出左右（畫面放到空著的一側，與 TDX 時相同）
                if !system.isTerminal(station, on: line), !["新北投", "小碧潭"].contains(a.destination) {
                    XCTAssertNotNil(system.side(toward: a.destination, from: station, on: line), "\(station.name) 往 \(a.destination)")
                }
            }
        }
        XCTAssertEqual(total, tracks.count)
    }

    /// 倒數精確到秒：進站時刻 = 資料時間 + 倒數秒數；畫面每秒顯示 mm:ss
    func testArrivalTimeIsExactToTheSecond() throws {
        let system = try trtc()
        let station = try XCTUnwrap(system.stations.first { $0.name == "大安" })
        let fetchedAt = try XCTUnwrap(ISO8601DateFormatter().date(from: "2026-12-09T09:16:53+08:00"))
        let dataTime = try XCTUnwrap(ISO8601DateFormatter().date(from: "2026-12-09T09:16:50+08:00"))
        let tracks = [
            TRTCRaw.Track(StationName: "大安站", DestinationName: "動物園站", CountDown: "01:28", NowDateTime: "2026-12-09 09:16:50"),
            TRTCRaw.Track(StationName: "大安站", DestinationName: "象山站", CountDown: "列車進站", NowDateTime: "2026-12-09 09:16:50"),
            TRTCRaw.Track(StationName: "大安站", DestinationName: "淡水站", CountDown: "資料擷取中", NowDateTime: "2026-12-09 09:16:50"),
        ]
        let arrivals = MetroLiveService.trtcArrivals(tracks, at: station, system: system, fetchedAt: fetchedAt)
        XCTAssertEqual(arrivals.map(\.arrival), [dataTime.addingTimeInterval(88), dataTime, nil])
        XCTAssertEqual(arrivals.map(\.minutes), [1, 0, nil])

        // 資料時間與手機時間差太多（手機時鐘不準）時，從收到資料的時間開始倒數
        XCTAssertEqual(MetroLiveService.countdownStart("2026-12-09 08:00:00", fetchedAt: fetchedAt), fetchedAt)
        XCTAssertEqual(MetroLiveService.countdownStart("看不懂", fetchedAt: fetchedAt), fetchedAt)
        XCTAssertEqual(MetroLiveService.countdownStart("2026-12-09 09:16:50", fetchedAt: fetchedAt), dataTime)

        // 每秒倒數
        let arrival = dataTime.addingTimeInterval(88)
        XCTAssertEqual(MetroStationSheet.countdownSeconds(to: arrival, now: dataTime), 88)
        XCTAssertEqual(MetroStationSheet.countdownSeconds(to: arrival, now: dataTime.addingTimeInterval(87.7)), 1)
        XCTAssertEqual(MetroStationSheet.countdownSeconds(to: arrival, now: dataTime.addingTimeInterval(95)), 0)
        XCTAssertEqual(MetroStationSheet.countdownText(88), "01:28")
        XCTAssertEqual(MetroStationSheet.countdownText(5), "00:05")
        XCTAssertEqual(MetroStationSheet.countdownText(0), "進站")

        // 同樣「1 分」的兩班車依秒數排序
        let a = MetroArrival(lineID: "BL", destination: "頂埔", minutes: 1, arrival: dataTime.addingTimeInterval(80))
        let b = MetroArrival(lineID: "BL", destination: "亞東醫院", minutes: 1, arrival: dataTime.addingTimeInterval(40))
        XCTAssertTrue(b.isSooner(than: a, now: dataTime))
    }

    // MARK: - 車廂擁擠度（2026-12-09 09:43 同一時間抓的真實資料）

    func testDecodesAllThreeCrowdingFormats() throws {
        // 高運量：JSON 接在 SOAP 封套前面
        let ex = try TRTCClient.decode([TRTCRaw.Row].self, from: Fixture.data("trtc_carweight_ex.txt"))
        let high = TRTCClient.highCapacityCrowding(ex)
        XCTAssertGreaterThan(high.count, 50)
        XCTAssertTrue(high.values.allSatisfy { $0.count == 6 && $0.allSatisfy((1...4).contains) })
        // 板南線：JSON 陣列再包成字串
        let bl = try TRTCClient.decode([TRTCRaw.Row].self, from: Fixture.data("trtc_carweight_bl.txt"))
        XCTAssertEqual(TRTCClient.carLevels(try XCTUnwrap(bl.first)).count, 6)
        // 文湖線：JSON 放在 SOAP 的 Result 欄位裡，每班車有好幾筆記錄
        let br = try TRTCClient.decodeResult([TRTCRaw.Row].self, method: "getCarWeightBRInfo", from: Fixture.data("trtc_carweight_br.txt"))
        let wenhu = TRTCClient.wenhuCrowding(br)
        XCTAssertEqual(wenhu.count, Set(br.compactMap { $0["TrainNumber"]?.value }).count)
        XCTAssertTrue(wenhu.allSatisfy { $0.cars.count == 4 })
        // 同一班車只留最新一筆：35,6 從葫洲（BR21）往動物園方向
        let t = try XCTUnwrap(wenhu.first { $0.trainNumber == "35,6" })
        XCTAssertEqual(t.stationNumber, 21)
        XCTAssertFalse(t.upward)
    }

    func testCrowdingAttachesToArrivals() throws {
        let system = try trtc()
        func st(_ name: String) throws -> MetroStation { try XCTUnwrap(system.stations.first { $0.name == name }, name) }
        let tracks = try TRTCClient.decode([TRTCRaw.Track].self, from: Fixture.data("trtc_trackinfo_crowding.txt"))
        let ex = try TRTCClient.decode([TRTCRaw.Row].self, from: Fixture.data("trtc_carweight_ex.txt"))
        let br = try TRTCClient.decodeResult([TRTCRaw.Row].self, method: "getCarWeightBRInfo", from: Fixture.data("trtc_carweight_br.txt"))
        let crowding = TRTCRaw.Crowding(byTrainNumber: TRTCClient.highCapacityCrowding(ex), wenhu: TRTCClient.wenhuCrowding(br))
        let fetchedAt = try XCTUnwrap(TRTCClient.timeFormatter.date(from: try XCTUnwrap(tracks.first?.NowDateTime)))
        func board(_ name: String) throws -> [MetroArrival] {
            let station = try st(name)
            return MetroLiveService.attachCrowding(
                MetroLiveService.trtcArrivals(tracks, at: station, system: system, fetchedAt: fetchedAt),
                crowding: crowding, at: station, system: system)
        }

        // 高運量：有車次號的車都對得到 6 節車廂
        for name in ["台北車站", "中正紀念堂", "古亭", "民權西路"] {
            for a in try board(name) where a.trainNumber != nil {
                XCTAssertEqual(a.cars?.count, 6, "\(name) 往 \(a.destination) 車次 \(a.trainNumber ?? "")")
            }
        }
        // 文湖線：位置推算明確的對得到 4 節車廂
        let zhongshan = try XCTUnwrap(try board("中山國中").first { $0.destination == "南港展覽館" })
        XCTAssertEqual(zhongshan.cars?.count, 4)
        let train = try XCTUnwrap(MetroLiveService.wenhuTrain(for: zhongshan, crowding: crowding.wenhu, at: try st("中山國中"), system: system))
        XCTAssertEqual(train.trainNumber, "201,188")
        // 兩班車推算時間太接近（港墘往南港展覽館差 12 秒）就不顯示，避免對錯車
        XCTAssertNil(try XCTUnwrap(try board("港墘").first { $0.destination == "南港展覽館" }).cars)
        // 記錄太舊、推算不到的（萬芳社區往南港展覽館）也不顯示
        XCTAssertNil(try XCTUnwrap(try board("萬芳社區").first { $0.destination == "南港展覽館" }).cars)
    }
}

/// 假的北捷 API：記下收到的內容，固定回同一個答案
private final class MockTRTCServer: URLProtocol {
    private static let lock = NSLock()
    private static var _bodies: [String] = []
    private static var _reply = ""

    static func reset(reply: String) { lock.withLock { _bodies = []; _reply = reply } }
    static var bodies: [String] { lock.withLock { _bodies } }

    override class func canInit(with request: URLRequest) -> Bool { true }
    override class func canonicalRequest(for request: URLRequest) -> URLRequest { request }

    override func startLoading() {
        guard let url = request.url else { return }
        var body = request.httpBody ?? Data()
        if let stream = request.httpBodyStream {
            stream.open()
            var buffer = [UInt8](repeating: 0, count: 4096)
            while case let n = stream.read(&buffer, maxLength: buffer.count), n > 0 { body.append(buffer, count: n) }
            stream.close()
        }
        let reply: String = Self.lock.withLock {
            Self._bodies.append(String(decoding: body, as: UTF8.self))
            return Self._reply
        }
        client?.urlProtocol(self, didReceive: HTTPURLResponse(url: url, statusCode: 200, httpVersion: "HTTP/1.1", headerFields: nil)!, cacheStoragePolicy: .notAllowed)
        client?.urlProtocol(self, didLoad: Data(reply.utf8))
        client?.urlProtocolDidFinishLoading(self)
    }

    override func stopLoading() {}
}
