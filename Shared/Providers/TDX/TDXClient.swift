import CryptoKit
import Foundation
import os

/// 交通部 TDX 運輸資料流通服務 API 用戶端（OAuth2 client credentials）。
///
/// 免費會員有流量限制（資料 API 依金鑰限制每秒次數；取 Token 每個 IP 每分鐘 20 次），所以所有 TDX 請求統一在這裡控管：
/// - Token：同時多個請求只取一次，並存到 App Group，App 重開、小工具都沿用到過期（通常一天）
/// - 排隊：請求平均間隔送出（預設每秒最多 4 次），不會一次湧出；排隊中被取消的請求不會送出
/// - 合併：同一網址同時有多個請求時只送一次
/// - 快取：依資料類型保留回應（即時到站數秒；時刻表數小時、路線站序／線型／車站／票價 7 天，這兩類也存到手機，App 重開仍可用）
/// - 預先下載：在 `TDXRequestPriority.background` 裡發出的請求會讓前景請求先走，且彼此間隔較久
/// - 429：全部請求一起暫停後自動重試；還是失敗時，若有不太舊的資料就先回舊資料
actor TDXClient {
    static let shared: TDXClient = {
        var config = Configuration()
        config.diskDirectory = AppGroup.cacheDirectory.appendingPathComponent("TDXResponses", isDirectory: true)
        return TDXClient(configuration: config)
    }()
    static let apiBase = "https://tdx.transportdata.tw/api/"
    /// 除錯用：記錄實際送出的請求路徑（Console.app 篩選 subsystem 即可看到）
    static let log = Logger(subsystem: "com.louishsueh.TaiwanTransit", category: "TDX")
    static let tokenURL = URL(string: "https://tdx.transportdata.tw/auth/realms/TDXConnect/protocol/openid-connect/token")!
    static let registerURL = URL(string: "https://tdx.transportdata.tw/register")!

    struct Configuration: Sendable {
        /// 兩次資料請求之間的最短間隔（秒）。免費會員約每秒 5 次，保守抓每秒 4 次。
        var minInterval: TimeInterval = 0.25
        /// 遇到 429 最多重試幾次
        var maxRetries = 2
        /// 429 沒附 Retry-After 時的暫停秒數（每次重試加倍）
        var backoff: TimeInterval = 1.5
        /// 要求暫停超過這個秒數就不排隊等，直接回報（或用舊資料）
        var maxWait: TimeInterval = 15
        /// 回應快取的總大小上限（bytes）
        var cacheByteLimit = 20 * 1024 * 1024
        /// 存到手機的回應放這裡（nil = 只放記憶體）
        var diskDirectory: URL?
        /// 手機上回應快取的大小上限（bytes），超過時從最舊的刪
        var diskByteLimit = 60 * 1024 * 1024
        /// 背景預先下載的請求彼此至少間隔幾秒
        var backgroundInterval: TimeInterval = 1.0
        /// 各路徑的快取規則
        var cacheRule: @Sendable (String) -> TDXCachePolicy.Rule = { TDXCachePolicy.rule(forPath: $0) }
    }

    private let session: URLSession
    private let config: Configuration
    private let loadCredentials: @Sendable () -> TDXCredentials?
    private let tokenStore: TDXTokenStore

    init(session: URLSession = HTTPClient.session,
         configuration: Configuration = Configuration(),
         credentials: @escaping @Sendable () -> TDXCredentials? = { TDXCredentialsStore.load() },
         tokenStore: TDXTokenStore = .appGroup) {
        self.session = session
        self.config = configuration
        self.loadCredentials = credentials
        self.tokenStore = tokenStore
        self.pacer = TDXRequestPacer(minInterval: configuration.minInterval)
    }

    // MARK: - Token

    private var token: TDXToken?
    private var tokenLoaded = false
    private var tokenTask: (fingerprint: String, task: Task<TDXToken, Error>)?

    func accessToken(for credentials: TDXCredentials) async throws -> String {
        let fingerprint = TDXToken.fingerprint(credentials)
        if !tokenLoaded {
            token = tokenStore.load()
            tokenLoaded = true
        }
        if let t = token, t.fingerprint == fingerprint, t.expiry > Date().addingTimeInterval(60) {
            return t.value
        }
        // 已經有人在取 Token：等同一個結果，不重複呼叫 Token 端點
        if let pending = tokenTask, pending.fingerprint == fingerprint {
            return try await pending.task.value.value
        }
        let task = Task { try await self.requestToken(credentials, fingerprint: fingerprint) }
        tokenTask = (fingerprint, task)
        do {
            let t = try await task.value
            if tokenTask?.task == task { tokenTask = nil }
            token = t
            tokenStore.save(t)
            return t.value
        } catch {
            if tokenTask?.task == task { tokenTask = nil }
            throw error
        }
    }

    private func requestToken(_ credentials: TDXCredentials, fingerprint: String) async throws -> TDXToken {
        var request = URLRequest(url: Self.tokenURL)
        request.httpMethod = "POST"
        request.setValue("application/x-www-form-urlencoded", forHTTPHeaderField: "Content-Type")
        request.httpBody = Self.formBody([
            "grant_type": "client_credentials",
            "client_id": credentials.clientID,
            "client_secret": credentials.clientSecret,
        ])
        let data: Data
        do {
            // Token 端點的流量限制與資料 API 分開計算，所以不排進資料請求的隊伍
            data = try await perform(request, paced: false)
        } catch TransitError.http(400) {
            throw TransitError.unauthorized
        }
        let raw = try HTTPClient.decode(TDXRaw.TokenResponse.self, from: data)
        return TDXToken(fingerprint: fingerprint, value: raw.access_token,
                        expiry: Date().addingTimeInterval(TimeInterval(raw.expires_in ?? 3600)))
    }

    private func invalidateToken(_ value: String) {
        guard token?.value == value else { return }
        token = nil
        tokenStore.save(nil)
    }

    /// 測試金鑰是否可用（一定會重新取 Token）。
    func verify(_ credentials: TDXCredentials) async throws {
        token = nil
        tokenLoaded = true
        tokenStore.save(nil)
        _ = try await accessToken(for: credentials)
    }

    // MARK: - 資料請求

    func get<T: Decodable>(_ path: String, query: [String: String] = [:], as type: T.Type = T.self) async throws -> T {
        guard let credentials = loadCredentials() else { throw TransitError.needsCredentials }
        guard let url = Self.url(path: path, query: query) else { throw TransitError.badResponse }
        let data = try await cachedData(for: url, rule: config.cacheRule(path), credentials: credentials)
        return try HTTPClient.decode(T.self, from: data)
    }

    private struct CacheEntry {
        let data: Data
        let storedAt: Date
    }

    private struct Inflight {
        let task: Task<Data, Error>
        var waiters: Int
    }

    private var cache: [String: CacheEntry] = [:]
    private var cacheBytes = 0
    private var inflight: [String: Inflight] = [:]

    private func cachedData(for url: URL, rule: TDXCachePolicy.Rule, credentials: TDXCredentials) async throws -> Data {
        let key = url.absoluteString
        if cache[key] == nil, rule.persist, let entry = readDisk(key, staleLimit: rule.staleLimit) {
            insert(entry, for: key)
        }
        if let entry = cache[key], Date().timeIntervalSince(entry.storedAt) < rule.ttl {
            return entry.data
        }
        let task: Task<Data, Error>
        if var existing = inflight[key] {
            existing.waiters += 1
            inflight[key] = existing
            task = existing.task
        } else {
            task = Task { try await self.fetch(url, credentials: credentials) }
            inflight[key] = Inflight(task: task, waiters: 1)
        }
        do {
            let data = try await withTaskCancellationHandler {
                try await task.value
            } onCancel: {
                Task { await self.waiterCancelled(key: key, task: task) }
            }
            if inflight[key]?.task == task { inflight[key] = nil }
            insert(CacheEntry(data: data, storedAt: Date()), for: key)
            if rule.persist { writeDisk(data, for: key) }
            return data
        } catch {
            if inflight[key]?.task == task { inflight[key] = nil }
            // 額度用完時，不太舊的資料總比錯誤訊息有用
            if case TransitError.rateLimited = error, let entry = cache[key],
               Date().timeIntervalSince(entry.storedAt) < rule.staleLimit {
                return entry.data
            }
            throw error
        }
    }

    /// 等待者都取消了（例如搜尋字還在打），還在排隊的請求就不送出。
    private func waiterCancelled(key: String, task: Task<Data, Error>) {
        guard var entry = inflight[key], entry.task == task else { return }
        entry.waiters -= 1
        if entry.waiters <= 0 {
            inflight[key] = nil
            task.cancel()
        } else {
            inflight[key] = entry
        }
    }

    private func insert(_ entry: CacheEntry, for key: String) {
        if let old = cache[key] { cacheBytes -= old.data.count }
        cache[key] = entry
        cacheBytes += entry.data.count
        guard cacheBytes > config.cacheByteLimit else { return }
        // 超過上限：從最舊的開始丟
        for (k, entry) in cache.sorted(by: { $0.value.storedAt < $1.value.storedAt }) {
            guard cacheBytes > config.cacheByteLimit, k != key else { continue }
            cache[k] = nil
            cacheBytes -= entry.data.count
        }
    }

    /// 清掉回應快取（記憶體與手機上的都清）。
    func clearCache() {
        cache.removeAll()
        cacheBytes = 0
        if let dir = config.diskDirectory { try? FileManager.default.removeItem(at: dir) }
    }

    // MARK: - 存到手機

    private var diskWrites = 0

    private func diskURL(for key: String) -> URL? {
        guard let dir = config.diskDirectory else { return nil }
        let name = SHA256.hash(data: Data(key.utf8)).map { String(format: "%02x", $0) }.joined()
        return dir.appendingPathComponent(name)
    }

    private func readDisk(_ key: String, staleLimit: TimeInterval) -> CacheEntry? {
        guard let url = diskURL(for: key),
              let date = (try? url.resourceValues(forKeys: [.contentModificationDateKey]))?.contentModificationDate
        else { return nil }
        guard Date().timeIntervalSince(date) < staleLimit else {
            try? FileManager.default.removeItem(at: url)
            return nil
        }
        return (try? Data(contentsOf: url)).map { CacheEntry(data: $0, storedAt: date) }
    }

    private func writeDisk(_ data: Data, for key: String) {
        guard let dir = config.diskDirectory, let url = diskURL(for: key) else { return }
        try? FileManager.default.createDirectory(at: dir, withIntermediateDirectories: true)
        try? data.write(to: url, options: .atomic)
        diskWrites += 1
        if diskWrites % 25 == 1 { trimDisk() }
    }

    /// 手機上的快取超過上限時，從最舊的開始刪到上限的八成。
    private func trimDisk() {
        guard let dir = config.diskDirectory else { return }
        let keys: [URLResourceKey] = [.contentModificationDateKey, .fileSizeKey]
        let files = (try? FileManager.default.contentsOfDirectory(at: dir, includingPropertiesForKeys: keys)) ?? []
        var entries = files.compactMap { url -> (URL, Date, Int)? in
            guard let v = try? url.resourceValues(forKeys: Set(keys)) else { return nil }
            return (url, v.contentModificationDate ?? .distantPast, v.fileSize ?? 0)
        }
        var total = entries.reduce(0) { $0 + $1.2 }
        guard total > config.diskByteLimit else { return }
        entries.sort { $0.1 < $1.1 }
        for (url, _, size) in entries where total > config.diskByteLimit * 8 / 10 {
            try? FileManager.default.removeItem(at: url)
            total -= size
        }
    }

    /// 手機上已存的回應大小（bytes）與檔案數。
    func diskUsage() -> (bytes: Int, files: Int) {
        guard let dir = config.diskDirectory,
              let files = try? FileManager.default.contentsOfDirectory(at: dir, includingPropertiesForKeys: [.fileSizeKey])
        else { return (0, 0) }
        let bytes = files.reduce(0) { $0 + ((try? $1.resourceValues(forKeys: [.fileSizeKey]))?.fileSize ?? 0) }
        return (bytes, files.count)
    }

    private func fetch(_ url: URL, credentials: TDXCredentials) async throws -> Data {
        var retriedAuth = false
        while true {
            let token = try await accessToken(for: credentials)
            var request = URLRequest(url: url)
            request.setValue("Bearer \(token)", forHTTPHeaderField: "Authorization")
            request.setValue("gzip", forHTTPHeaderField: "Accept-Encoding")
            do {
                return try await perform(request, paced: true)
            } catch TransitError.unauthorized where !retriedAuth {
                // 存起來的 Token 可能已失效（例如金鑰在會員中心重新產生），換新的再試一次
                invalidateToken(token)
                retriedAuth = true
            }
        }
    }

    // MARK: - 排隊與 429 重試

    private var pacer: TDXRequestPacer

    /// 排到自己的時段再送出；遇到 429 依 Retry-After（或倍增的等待時間）暫停後重試。
    private func perform(_ request: URLRequest, paced: Bool) async throws -> Data {
        var attempt = 0
        while true {
            if paced { try await waitForTurn() }
            // 實際送出的請求（快取命中的不會到這裡）；只記路徑，不記金鑰或 Token
            Self.log.debug("TDX GET \(request.url?.path(percentEncoded: false) ?? "", privacy: .public)")
            let (data, http) = try await HTTPClient.response(for: request, session: session)
            if http.statusCode == 429 {
                let wait = Self.retryAfter(http) ?? config.backoff * pow(2, Double(attempt))
                guard attempt < config.maxRetries, wait <= config.maxWait else {
                    if paced { pacer.pause(until: Date().addingTimeInterval(min(wait, 120))) }
                    throw TransitError.rateLimited
                }
                attempt += 1
                if paced {
                    // 整個隊伍一起暫停，其他請求不會在這段時間繼續撞限制
                    pacer.pause(until: Date().addingTimeInterval(wait))
                } else {
                    try await Task.sleep(nanoseconds: UInt64(wait * 1_000_000_000))
                }
                continue
            }
            try HTTPClient.validate(http)
            return data
        }
    }

    /// 前景請求（使用者正在看的畫面）排隊中的數量；背景預先下載會等它們都送出
    private var foregroundQueued = 0
    private var lastSent = Date.distantPast

    private func waitForTurn() async throws {
        let background = TDXRequestPriority.isBackground
        if background {
            // 預先下載：讓使用者正在等的請求先走，且彼此間隔較久，不佔用額度
            while foregroundQueued > 0 || Date().timeIntervalSince(lastSent) < config.backgroundInterval {
                try await Task.sleep(nanoseconds: 200_000_000)
            }
        } else {
            foregroundQueued += 1
        }
        defer { if !background { foregroundQueued -= 1 } }
        while true {
            let now = Date()
            if pacer.pausedUntil.timeIntervalSince(now) > config.maxWait {
                throw TransitError.rateLimited
            }
            let slot = pacer.reserve(now: now)
            let delay = slot.timeIntervalSince(now)
            if delay > 0 { try await Task.sleep(nanoseconds: UInt64(delay * 1_000_000_000)) }
            try Task.checkCancellation()
            // 等待期間如果有別的請求撞到 429，就重新排到暫停之後
            if Date() >= pacer.pausedUntil {
                lastSent = Date()
                return
            }
        }
    }

    /// Retry-After 標頭：秒數或 HTTP 日期。
    static func retryAfter(_ http: HTTPURLResponse) -> TimeInterval? {
        guard let value = http.value(forHTTPHeaderField: "Retry-After")?.trimmingCharacters(in: .whitespaces),
              !value.isEmpty else { return nil }
        if let seconds = TimeInterval(value) { return max(0, seconds) }
        let f = DateFormatter()
        f.locale = Locale(identifier: "en_US_POSIX")
        f.timeZone = TimeZone(identifier: "GMT")
        f.dateFormat = "EEE, dd MMM yyyy HH:mm:ss zzz"
        return f.date(from: value).map { max(0, $0.timeIntervalSinceNow) }
    }

    // MARK: - URL helpers

    static let unreserved: CharacterSet = {
        var set = CharacterSet.alphanumerics
        set.insert(charactersIn: "-._~")
        return set
    }()

    static func formBody(_ params: [String: String]) -> Data? {
        params
            .sorted { $0.key < $1.key }
            .map { "\($0.key)=\($0.value.addingPercentEncoding(withAllowedCharacters: unreserved) ?? "")" }
            .joined(separator: "&")
            .data(using: .utf8)
    }

    /// 路徑中的單一段（例如路線名稱「紅5」）做百分比編碼。
    static func segment(_ s: String) -> String {
        s.addingPercentEncoding(withAllowedCharacters: unreserved) ?? s
    }

    static func url(path: String, query: [String: String]) -> URL? {
        var q = query
        if q["$format"] == nil { q["$format"] = "JSON" }
        let encodedQuery = q
            .sorted { $0.key < $1.key }
            .map { key, value -> String in
                let k = key.addingPercentEncoding(withAllowedCharacters: unreserved.union(CharacterSet(charactersIn: "$"))) ?? key
                let v = value.addingPercentEncoding(withAllowedCharacters: unreserved) ?? value
                return "\(k)=\(v)"
            }
            .joined(separator: "&")
        return URL(string: apiBase + path + "?" + encodedQuery)
    }

    /// OData 字串常值（單引號需重複）。
    static func literal(_ s: String) -> String {
        "'" + s.replacingOccurrences(of: "'", with: "''") + "'"
    }
}

// MARK: - 排隊

/// 背景預先下載：`TDXRequestPriority.$isBackground.withValue(true) { ... }` 裡的請求優先權較低。
enum TDXRequestPriority {
    @TaskLocal static var isBackground = false
}

/// 平均間隔排程：每個請求預約一個送出時間，彼此至少相隔 minInterval；遇到 429 時整個隊伍延後。
struct TDXRequestPacer: Sendable {
    var minInterval: TimeInterval
    private(set) var nextSlot: Date = .distantPast
    private(set) var pausedUntil: Date = .distantPast

    init(minInterval: TimeInterval) {
        self.minInterval = minInterval
    }

    /// 預約下一個可送出的時間。
    mutating func reserve(now: Date) -> Date {
        let slot = max(now, nextSlot, pausedUntil)
        nextSlot = slot.addingTimeInterval(minInterval)
        return slot
    }

    /// 在 until 之前都不再送出。
    mutating func pause(until: Date) {
        pausedUntil = max(pausedUntil, until)
        nextSlot = max(nextSlot, until)
    }
}

// MARK: - 快取規則

enum TDXCachePolicy {
    struct Rule: Equatable, Sendable {
        /// 這段時間內直接用快取，不呼叫 API
        var ttl: TimeInterval
        /// 遇到 429 時，這段時間內的舊資料仍可拿來顯示
        var staleLimit: TimeInterval
        /// 也存到手機（App 重開、隔天都還能用）
        var persist = false
    }

    /// 公車到站、車輛位置：自動更新最短 10 秒，快取短於它，同一輪重複的請求才會合併
    static let realtime = Rule(ttl: 8, staleLimit: 120)
    /// 捷運進站、臺鐵列車位置（全台一份）
    static let liveBoard = Rule(ttl: 20, staleLimit: 180)
    /// 自行車可借可還數量
    static let bikeAvailability = Rule(ttl: 30, staleLimit: 300)
    /// 附近站牌、附近自行車站：座標每次都不同，只放記憶體
    static let nearby = Rule(ttl: 3600, staleLimit: 24 * 3600)
    /// 「今天」的時刻表：網址不含日期，只放記憶體，避免隔天沿用到前一天的資料
    static let today = Rule(ttl: 30 * 60, staleLimit: 6 * 3600)
    /// 指定日期的時刻表
    static let dailyTimetable = Rule(ttl: 3 * 3600, staleLimit: 2 * 24 * 3600, persist: true)
    /// 路線、站序、線型、車站、票價、定期時刻表：很少變動，存手機 7 天
    static let staticData = Rule(ttl: 7 * 24 * 3600, staleLimit: 30 * 24 * 3600, persist: true)

    static func rule(forPath path: String) -> Rule {
        if path.contains("/EstimatedTimeOfArrival") || path.contains("/RealTimeByFrequency")
            || path.contains("/RealTimeNearStop") {
            return realtime
        }
        if path.contains("LiveBoard") { return liveBoard }
        if path.contains("/Bike/Availability") { return bikeAvailability }
        if path.contains("/NearBy") { return nearby }
        if path.contains("/Today") { return today }
        if path.contains("/DailyTrainTimetable") || path.contains("/DailyTimetable") { return dailyTimetable }
        return staticData
    }
}

// MARK: - Token 儲存

struct TDXToken: Codable, Equatable, Sendable {
    /// 金鑰的雜湊（換了金鑰就不沿用舊 Token；不存金鑰本身）
    var fingerprint: String
    var value: String
    var expiry: Date

    static func fingerprint(_ c: TDXCredentials) -> String {
        let digest = SHA256.hash(data: Data("\(c.clientID)\n\(c.clientSecret)".utf8))
        return digest.prefix(12).map { String(format: "%02x", $0) }.joined()
    }
}

/// Token 存在 App Group：App 與小工具共用，重開 App 也不必重取（TDX 取 Token 也有次數限制）。
struct TDXTokenStore: Sendable {
    var load: @Sendable () -> TDXToken?
    var save: @Sendable (TDXToken?) -> Void

    private static let key = "tdx.accessToken"

    static let appGroup = TDXTokenStore(
        load: {
            guard let data = AppGroup.defaults.data(forKey: key) else { return nil }
            return try? JSONDecoder().decode(TDXToken.self, from: data)
        },
        save: { token in
            if let token, let data = try? JSONEncoder().encode(token) {
                AppGroup.defaults.set(data, forKey: key)
            } else {
                AppGroup.defaults.removeObject(forKey: key)
            }
        })

    /// 只放記憶體（測試用）
    static let memoryOnly = TDXTokenStore(load: { nil }, save: { _ in })
}
