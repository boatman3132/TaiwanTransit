import XCTest
@testable import TaiwanTransit

/// 用假的網路層驗證 TDXClient 的流量控管：Token 共用、請求合併、快取、429 重試、排隊間隔。
final class TDXClientTests: XCTestCase {
    private let creds = TDXCredentials(clientID: "id", clientSecret: "secret")

    override func setUp() {
        super.setUp()
        MockTDXServer.reset()
    }

    private func makeClient(tokenStore: TDXTokenStore = .memoryOnly,
                            _ tweak: (inout TDXClient.Configuration) -> Void = { _ in }) -> TDXClient {
        var config = TDXClient.Configuration()
        config.minInterval = 0.01
        config.backoff = 0.01
        tweak(&config)
        let sessionConfig = URLSessionConfiguration.ephemeral
        sessionConfig.protocolClasses = [MockTDXServer.self]
        let c = creds
        return TDXClient(session: URLSession(configuration: sessionConfig), configuration: config,
                         credentials: { c }, tokenStore: tokenStore)
    }

    // MARK: - Token

    func testConcurrentRequestsShareOneToken() async throws {
        MockTDXServer.tokenDelay = 0.2
        let client = makeClient()
        try await withThrowingTaskGroup(of: [Int].self) { group in
            for i in 0..<5 {
                group.addTask { try await client.get("basic/v2/Bus/Route/City/Taipei", query: ["$top": "\(i)"]) }
            }
            for try await _ in group {}
        }
        XCTAssertEqual(MockTDXServer.tokenCalls, 1, "同時 5 個請求只該取一次 Token")
        XCTAssertEqual(MockTDXServer.apiPaths.count, 5)
    }

    func testStoredTokenIsReusedAcrossClients() async throws {
        let box = TokenBox()
        let store = TDXTokenStore(load: { box.token }, save: { box.token = $0 })
        let _: [Int] = try await makeClient(tokenStore: store).get("basic/v2/a")
        // 模擬 App 重開或小工具：新的 client 直接沿用存起來的 Token
        let _: [Int] = try await makeClient(tokenStore: store).get("basic/v2/b")
        XCTAssertEqual(MockTDXServer.tokenCalls, 1)
        XCTAssertEqual(box.token?.value, "tok")
    }

    func testUnauthorizedRefreshesTokenOnce() async throws {
        MockTDXServer.onAPI { _, n in n == 1 ? .init(status: 401) : .init(body: "[1]") }
        let value: [Int] = try await makeClient().get("basic/v2/a")
        XCTAssertEqual(value, [1])
        XCTAssertEqual(MockTDXServer.tokenCalls, 2)
    }

    // MARK: - 合併與快取

    func testIdenticalRequestsAreMergedAndCached() async throws {
        MockTDXServer.apiDelay = 0.2
        let client = makeClient()
        try await withThrowingTaskGroup(of: [Int].self) { group in
            for _ in 0..<3 { group.addTask { try await client.get("basic/v2/Bus/Route/City/Taipei") } }
            for try await _ in group {}
        }
        XCTAssertEqual(MockTDXServer.apiPaths.count, 1, "同時相同的請求只送一次")
        let _: [Int] = try await client.get("basic/v2/Bus/Route/City/Taipei")
        XCTAssertEqual(MockTDXServer.apiPaths.count, 1, "路線資料在快取期間內不再呼叫 API")
    }

    func testCachePolicyRules() {
        XCTAssertEqual(TDXCachePolicy.rule(forPath: "basic/v2/Bus/EstimatedTimeOfArrival/City/Taipei/307"), TDXCachePolicy.realtime)
        XCTAssertEqual(TDXCachePolicy.rule(forPath: "basic/v2/Bus/RealTimeNearStop/City/Taipei/307"), TDXCachePolicy.realtime)
        XCTAssertEqual(TDXCachePolicy.rule(forPath: "basic/v2/Rail/Metro/LiveBoard/TRTC"), TDXCachePolicy.liveBoard)
        XCTAssertEqual(TDXCachePolicy.rule(forPath: "basic/v3/Rail/TRA/TrainLiveBoard"), TDXCachePolicy.liveBoard)
        XCTAssertEqual(TDXCachePolicy.rule(forPath: "advanced/v2/Bike/Availability/NearBy"), TDXCachePolicy.bikeAvailability)
        XCTAssertEqual(TDXCachePolicy.rule(forPath: "basic/v3/Rail/TRA/DailyTrainTimetable/OD/1000/to/4400/2026-11-29"), TDXCachePolicy.dailyTimetable)
        XCTAssertEqual(TDXCachePolicy.rule(forPath: "basic/v2/Rail/THSR/DailyTimetable/TrainDate/2026-11-29"), TDXCachePolicy.dailyTimetable)
        XCTAssertEqual(TDXCachePolicy.rule(forPath: "basic/v2/Bus/StopOfRoute/City/Taipei/307"), TDXCachePolicy.staticData)
        XCTAssertEqual(TDXCachePolicy.rule(forPath: "basic/v3/Rail/TRA/ODFare/1000/to/4400"), TDXCachePolicy.staticData)
        XCTAssertLessThan(TDXCachePolicy.realtime.ttl, Double(AppSettings.refreshOptions.min() ?? 10), "即時資料快取要短於最短自動更新間隔")
    }

    func testCachePolicyPersistence() {
        XCTAssertTrue(TDXCachePolicy.rule(forPath: "basic/v2/Bus/StopOfRoute/City/Taipei/307").persist, "站序存手機")
        XCTAssertTrue(TDXCachePolicy.rule(forPath: "basic/v3/Rail/TRA/Station").persist, "車站清單存手機")
        XCTAssertTrue(TDXCachePolicy.rule(forPath: "basic/v2/Rail/THSR/DailyTimetable/TrainDate/2026-11-30").persist)
        XCTAssertFalse(TDXCachePolicy.rule(forPath: "basic/v2/Bus/EstimatedTimeOfArrival/City/Taipei").persist, "即時資料不存")
        XCTAssertEqual(TDXCachePolicy.rule(forPath: "basic/v3/Rail/TRA/DailyTrainTimetable/Today/TrainNo/123"), TDXCachePolicy.today,
                       "網址沒有日期的「今天」時刻表不存手機，避免隔天沿用")
        XCTAssertEqual(TDXCachePolicy.rule(forPath: "advanced/v2/Bus/Station/NearBy"), TDXCachePolicy.nearby)
        XCTAssertEqual(TDXCachePolicy.rule(forPath: "advanced/v2/Bike/Availability/NearBy"), TDXCachePolicy.bikeAvailability)
    }

    // MARK: - 存到手機

    func testStaticResponsesSurviveRestart() async throws {
        let dir = FileManager.default.temporaryDirectory.appendingPathComponent("TDXDisk-\(UUID().uuidString)")
        defer { try? FileManager.default.removeItem(at: dir) }
        MockTDXServer.onAPI { _, _ in .init(body: "[5]") }
        let first: [Int] = try await makeClient { $0.diskDirectory = dir }.get("basic/v2/Bus/StopOfRoute/City/Taipei/307")
        let _: [Int] = try await makeClient { $0.diskDirectory = dir }.get("basic/v2/Bus/EstimatedTimeOfArrival/City/Taipei/307")
        // 模擬 App 重開：新的 client 讀手機上的檔案
        let reopened = makeClient { $0.diskDirectory = dir }
        let again: [Int] = try await reopened.get("basic/v2/Bus/StopOfRoute/City/Taipei/307")
        let _: [Int] = try await reopened.get("basic/v2/Bus/EstimatedTimeOfArrival/City/Taipei/307")
        XCTAssertEqual(first, [5])
        XCTAssertEqual(again, [5])
        XCTAssertEqual(MockTDXServer.apiPaths.filter { $0.contains("StopOfRoute") }.count, 1, "站序重開後不再呼叫 API")
        XCTAssertEqual(MockTDXServer.apiPaths.filter { $0.contains("EstimatedTimeOfArrival") }.count, 2, "到站時間不存手機")
        let usage = await reopened.diskUsage()
        XCTAssertEqual(usage.files, 1)
        await reopened.clearCache()
        let cleared = await reopened.diskUsage()
        XCTAssertEqual(cleared.files, 0)
    }

    // MARK: - 背景預先下載

    func testForegroundRequestsGoBeforeBackground() async throws {
        let client = makeClient {
            $0.minInterval = 0.3
            $0.backgroundInterval = 0.3
        }
        let background = Task {
            try await TDXRequestPriority.$isBackground.withValue(true) {
                let _: [Int] = try await client.get("basic/v2/bg1")
                let _: [Int] = try await client.get("basic/v2/bg2")
            }
        }
        try await Task.sleep(nanoseconds: 100_000_000)
        let _: [Int] = try await client.get("basic/v2/fg")
        try await background.value
        let order = MockTDXServer.apiPaths.map { $0.components(separatedBy: "/").last ?? "" }
        XCTAssertEqual(order, ["bg1", "fg", "bg2"], "使用者正在等的請求先送")
    }

    // MARK: - 429

    func testRetriesAfter429() async throws {
        MockTDXServer.onAPI { _, n in n == 1 ? .init(status: 429) : .init(body: "[1]") }
        let value: [Int] = try await makeClient().get("basic/v2/a")
        XCTAssertEqual(value, [1])
        XCTAssertEqual(MockTDXServer.apiPaths.count, 2)
    }

    func testHonorsRetryAfterHeader() async throws {
        MockTDXServer.onAPI { _, n in n == 1 ? .init(status: 429, headers: ["Retry-After": "0.3"]) : .init(body: "[1]") }
        let start = Date()
        let _: [Int] = try await makeClient().get("basic/v2/a")
        XCTAssertGreaterThanOrEqual(Date().timeIntervalSince(start), 0.28)
    }

    func testRateLimitedWithoutCacheThrows() async {
        MockTDXServer.onAPI { _, _ in .init(status: 429) }
        let client = makeClient { $0.maxRetries = 1 }
        do {
            let _: [Int] = try await client.get("basic/v2/a")
            XCTFail("應該丟出 rateLimited")
        } catch {
            XCTAssertEqual(error as? TransitError, .rateLimited)
        }
        XCTAssertEqual(MockTDXServer.apiPaths.count, 2)
    }

    func testStaleDataIsUsedWhenRateLimited() async throws {
        MockTDXServer.onAPI { _, n in n == 1 ? .init(body: "[7]") : .init(status: 429) }
        let client = makeClient {
            $0.maxRetries = 1
            $0.cacheRule = { _ in .init(ttl: 0, staleLimit: 60) }
        }
        let first: [Int] = try await client.get("basic/v2/a")
        let second: [Int] = try await client.get("basic/v2/a")
        XCTAssertEqual(first, [7])
        XCTAssertEqual(second, [7], "額度用完時先回不太舊的資料")
    }

    func testLongRetryAfterFailsFastWithoutHammering() async {
        MockTDXServer.onAPI { _, _ in .init(status: 429, headers: ["Retry-After": "120"]) }
        let client = makeClient()
        let start = Date()
        for path in ["basic/v2/a", "basic/v2/b"] {
            do {
                let _: [Int] = try await client.get(path)
                XCTFail("應該丟出 rateLimited")
            } catch {
                XCTAssertEqual(error as? TransitError, .rateLimited)
            }
        }
        XCTAssertLessThan(Date().timeIntervalSince(start), 2, "不該真的等 120 秒")
        XCTAssertEqual(MockTDXServer.apiPaths.count, 1, "暫停期間其他請求不該再送出")
    }

    // MARK: - 排隊

    func testRequestsAreSpacedOut() async throws {
        let client = makeClient { $0.minInterval = 0.1 }
        try await withThrowingTaskGroup(of: [Int].self) { group in
            for i in 0..<4 { group.addTask { try await client.get("basic/v2/p\(i)") } }
            for try await _ in group {}
        }
        let times = MockTDXServer.apiTimes.sorted()
        XCTAssertEqual(times.count, 4)
        for (a, b) in zip(times, times.dropFirst()) {
            XCTAssertGreaterThanOrEqual(b.timeIntervalSince(a), 0.09)
        }
    }

    func testCancelledQueuedRequestIsNotSent() async throws {
        let client = makeClient { $0.minInterval = 0.5 }
        let a = Task { () -> [Int] in try await client.get("basic/v2/first") }
        try await Task.sleep(nanoseconds: 50_000_000)
        let b = Task { () -> [Int] in try await client.get("basic/v2/second") }
        try await Task.sleep(nanoseconds: 50_000_000)
        b.cancel()
        _ = try await a.value
        try await Task.sleep(nanoseconds: 700_000_000)
        XCTAssertFalse(MockTDXServer.apiPaths.contains { $0.hasSuffix("/second") }, "排隊中取消的請求不該送出")
    }

    func testPacer() {
        var pacer = TDXRequestPacer(minInterval: 0.25)
        let t0 = Date(timeIntervalSince1970: 1000)
        XCTAssertEqual(pacer.reserve(now: t0), t0)
        XCTAssertEqual(pacer.reserve(now: t0), t0.addingTimeInterval(0.25))
        XCTAssertEqual(pacer.reserve(now: t0), t0.addingTimeInterval(0.5))
        pacer.pause(until: t0.addingTimeInterval(5))
        XCTAssertEqual(pacer.reserve(now: t0.addingTimeInterval(1)), t0.addingTimeInterval(5))
        XCTAssertEqual(pacer.reserve(now: t0.addingTimeInterval(10)), t0.addingTimeInterval(10))
    }

    func testRetryAfterParsing() {
        func response(_ value: String) -> HTTPURLResponse {
            HTTPURLResponse(url: URL(string: "https://example.com")!, statusCode: 429, httpVersion: nil,
                            headerFields: ["Retry-After": value])!
        }
        XCTAssertEqual(TDXClient.retryAfter(response("3")), 3)
        XCTAssertNil(TDXClient.retryAfter(response("abc")))
        let date = response("Sun, 01 Jan 2040 00:00:00 GMT")
        XCTAssertGreaterThan(TDXClient.retryAfter(date) ?? 0, 3600)
    }
}

private final class TokenBox: @unchecked Sendable {
    private let lock = NSLock()
    private var _token: TDXToken?
    var token: TDXToken? {
        get { lock.withLock { _token } }
        set { lock.withLock { _token = newValue } }
    }
}

/// 假的 TDX 伺服器：Token 端點固定回 "tok"，資料端點依 onAPI 決定回應。
final class MockTDXServer: URLProtocol {
    struct Reply {
        var status = 200
        var body = "[]"
        var headers: [String: String] = [:]
    }

    private static let lock = NSLock()
    private static var _tokenCalls = 0
    private static var _api: [(path: String, at: Date)] = []
    private static var _handler: (String, Int) -> Reply = { _, _ in Reply() }
    private static var _tokenDelay: TimeInterval = 0
    private static var _apiDelay: TimeInterval = 0

    static func reset() {
        lock.withLock {
            _tokenCalls = 0
            _api = []
            _handler = { _, _ in Reply() }
            _tokenDelay = 0
            _apiDelay = 0
        }
    }

    /// handler(路徑, 這個路徑第幾次被呼叫)
    static func onAPI(_ handler: @escaping (String, Int) -> Reply) { lock.withLock { _handler = handler } }
    static var tokenDelay: TimeInterval {
        get { lock.withLock { _tokenDelay } }
        set { lock.withLock { _tokenDelay = newValue } }
    }
    static var apiDelay: TimeInterval {
        get { lock.withLock { _apiDelay } }
        set { lock.withLock { _apiDelay = newValue } }
    }
    static var tokenCalls: Int { lock.withLock { _tokenCalls } }
    static var apiPaths: [String] { lock.withLock { _api.map(\.path) } }
    static var apiTimes: [Date] { lock.withLock { _api.map(\.at) } }

    override class func canInit(with request: URLRequest) -> Bool { true }
    override class func canonicalRequest(for request: URLRequest) -> URLRequest { request }

    override func startLoading() {
        guard let url = request.url else { return }
        let (reply, delay): (Reply, TimeInterval) = Self.lock.withLock {
            if url.path.hasSuffix("openid-connect/token") {
                Self._tokenCalls += 1
                return (Reply(body: #"{"access_token":"tok","expires_in":86400}"#), Self._tokenDelay)
            }
            Self._api.append((url.path, Date()))
            let n = Self._api.filter { $0.path == url.path }.count
            return (Self._handler(url.path, n), Self._apiDelay)
        }
        let deliver: () -> Void = { [weak self] in
            guard let self else { return }
            let response = HTTPURLResponse(url: url, statusCode: reply.status, httpVersion: "HTTP/1.1", headerFields: reply.headers)!
            self.client?.urlProtocol(self, didReceive: response, cacheStoragePolicy: .notAllowed)
            self.client?.urlProtocol(self, didLoad: Data(reply.body.utf8))
            self.client?.urlProtocolDidFinishLoading(self)
        }
        if delay > 0 {
            DispatchQueue.global().asyncAfter(deadline: .now() + delay, execute: deliver)
        } else {
            deliver()
        }
    }

    override func stopLoading() {}
}
