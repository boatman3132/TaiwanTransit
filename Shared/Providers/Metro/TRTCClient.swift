import Foundation

/// 臺北捷運公司 API 帳號密碼（由北捷核發給 API 會員）。
struct TRTCCredentials: Hashable, Sendable {
    var username: String
    var password: String

    var isComplete: Bool { !username.trimmed.isEmpty && !password.trimmed.isEmpty }
}

/// 使用者可以在「設定 › 臺北捷運金鑰」填自己的帳密；沒填時用建置時內建的那組。
///
/// 內建的帳密放在 `TaiwanTransit/Resources/TRTCAPI.plist`（不進版本控制，格式見 `tools/trtc-api/TRTCAPI.example.plist`），
/// 內含 `Username`、`Password` 兩個字串。兩個來源都沒有時視為未設定，北捷進站動態改回 TDX。
enum TRTCCredentialsStore {
    static let resourceName = "TRTCAPI"
    private static let usernameKey = "trtc.username"
    private static let passwordKey = "trtc.password"

    static func load(bundle: Bundle = .main) -> TRTCCredentials? {
        guard let url = bundle.url(forResource: resourceName, withExtension: "plist"),
              let data = try? Data(contentsOf: url),
              let dict = try? PropertyListSerialization.propertyList(from: data, format: nil) as? [String: Any],
              let username = dict["Username"] as? String,
              let password = dict["Password"] as? String else { return nil }
        let c = TRTCCredentials(username: username.trimmed, password: password.trimmed)
        return c.isComplete ? c : nil
    }

    /// UI 測試不打北捷 API（畫面維持固定的示範狀態）
    private static let bundled: TRTCCredentials? = AppGroup.isUITesting ? nil : load()

    /// 使用者自己填的帳密
    static func saved(in defaults: UserDefaults = AppGroup.defaults) -> TRTCCredentials? {
        guard let username = defaults.string(forKey: usernameKey), let password = defaults.string(forKey: passwordKey) else { return nil }
        let c = TRTCCredentials(username: username.trimmed, password: password.trimmed)
        return c.isComplete ? c : nil
    }

    /// 存進手機；nil 或不完整時清除
    static func save(_ credentials: TRTCCredentials?, in defaults: UserDefaults = AppGroup.defaults) {
        if let c = credentials, c.isComplete {
            defaults.set(c.username.trimmed, forKey: usernameKey)
            defaults.set(c.password.trimmed, forKey: passwordKey)
        } else {
            defaults.removeObject(forKey: usernameKey)
            defaults.removeObject(forKey: passwordKey)
        }
    }

    /// 實際使用的帳密：自己填的優先
    static var current: TRTCCredentials? { saved() ?? bundled }

    enum Source { case none, builtIn, user }

    static var source: Source { saved() != nil ? .user : bundled != nil ? .builtIn : .none }
}

enum TRTCRaw {
    /// 列車到站資訊（TrackInfo）：全路網每站每個方向最近一班車
    struct Track: Decodable, Hashable, Sendable {
        var TrainNumber: String?
        var StationName: String?
        var DestinationName: String?
        /// 「01:28」（分:秒）或「列車進站」
        var CountDown: String?
        var NowDateTime: String?
    }

    /// 車站代號清單（GetStationList）：路徑查詢用的 SID 與站碼對照
    struct Station: Decodable, Hashable, Sendable {
        var SID: String?
        var SCODE: String?
        var SCNAME: String?
    }

    /// 一次抓到的全路網列車到站資訊
    struct TrackSnapshot: Hashable, Sendable {
        var tracks: [Track]
        /// 收到回應的時間（倒數秒數以這個時間或資料時間為起點）
        var fetchedAt: Date
    }

    /// 車廂擁擠度：1 舒適、2 正常、3 略擠、4 擁擠（每節車廂一個數字，依 1 號車起排）
    struct Crowding: Hashable, Sendable {
        /// 高運量（淡水信義、松山新店、中和新蘆、板南線）：車次號 → 各車廂擁擠度
        var byTrainNumber: [String: [Int]] = [:]
        /// 文湖線：每班車最近一次記錄（北捷到站資料沒有文湖線車次號，靠位置對應）
        var wenhu: [WenhuTrain] = []
    }

    /// 文湖線列車最近一次經過的車站與擁擠度
    struct WenhuTrain: Hashable, Sendable {
        var trainNumber: String
        /// 上行：站碼數字遞增（往南港展覽館）；下行：遞減（往動物園）
        var upward: Bool
        /// 站碼數字（BR10 → 10）
        var stationNumber: Int
        var updated: Date
        var cars: [Int]
    }

    /// 擁擠度 API 每筆資料：欄位名稱各支 API 不同（Cart1L…、Car1…），統一當字串表讀
    typealias Row = [String: FlexString]

    /// 搭乘路徑及旅程時間（GetRecommandRoute）
    struct Route: Decodable, Hashable, Sendable {
        var EntryStationID: String?
        var ExitStationID: String?
        /// 「台北車站-中山-雙連-…」
        var Path: String?
        var Time: FlexString?
        var TransferStations: String?
    }
}

/// 臺北捷運公司 API 用戶端（SOAP）。
///
/// 回應本體是一段 JSON，後面接著空的 SOAP 封套；帳號密碼錯誤時 JSON 是一個字串（例如「您的帳號或密碼錯誤!」）。
/// - 列車到站：一次回傳全路網，快取幾秒供各車站共用，同時多個請求只送一次
/// - 車站代號清單：不需帳密，App 執行期間只抓一次
actor TRTCClient {
    static let shared = TRTCClient()

    /// 北捷 API 的使用規範與會員申請方式
    static let registerURL = URL(string: "https://www.metro.taipei/cp.aspx?n=BDEB860F2BE3E249")!
    static let trackInfoURL = URL(string: "https://api.metro.taipei/metroapi/TrackInfo.asmx")!
    static let routeURL = URL(string: "https://ws.metro.taipei/trtcBeaconBE/RouteControl.asmx")!

    /// 列車到站資訊的快取秒數（北捷每隔數秒更新）
    static let trackInfoTTL: TimeInterval = 10

    private let session: URLSession
    private let loadCredentials: @Sendable () -> TRTCCredentials?
    private let now: @Sendable () -> Date

    init(session: URLSession = HTTPClient.session,
         credentials: @escaping @Sendable () -> TRTCCredentials? = { TRTCCredentialsStore.current },
         now: @escaping @Sendable () -> Date = { Date() }) {
        self.session = session
        self.loadCredentials = credentials
        self.now = now
    }

    nonisolated var isConfigured: Bool { loadCredentials() != nil }

    // MARK: - 列車到站

    private var tracks: TRTCRaw.TrackSnapshot?
    private var tracksTask: Task<TRTCRaw.TrackSnapshot, Error>?

    func trackInfo() async throws -> TRTCRaw.TrackSnapshot {
        if let tracks, now().timeIntervalSince(tracks.fetchedAt) < Self.trackInfoTTL { return tracks }
        if let tracksTask { return try await tracksTask.value }
        guard let c = loadCredentials() else { throw TransitError.needsCredentials }
        let task = Task { try await self.fetchTracks(c) }
        tracksTask = task
        defer { tracksTask = nil }
        let snapshot = try await task.value
        tracks = snapshot
        return snapshot
    }

    /// 測試帳號密碼（設定頁使用）：實際查一次列車到站資訊，帳號或密碼錯誤時丟出錯誤。
    func verify(_ credentials: TRTCCredentials) async throws {
        tracks = try await fetchTracks(credentials)
    }

    private func fetchTracks(_ c: TRTCCredentials) async throws -> TRTCRaw.TrackSnapshot {
        let body = Self.envelope("getTrackInfo", ["userName": c.username, "passWord": c.password])
        let value = try await call(Self.trackInfoURL, body: body, as: [TRTCRaw.Track].self)
        return TRTCRaw.TrackSnapshot(tracks: value, fetchedAt: now())
    }

    // MARK: - 車廂擁擠度

    static let carWeightURL = URL(string: "https://api.metro.taipei/metroapi/CarWeight.asmx")!
    static let carWeightBRURL = URL(string: "https://api.metro.taipei/metroapi/CarWeightBR.asmx")!
    /// 擁擠度快取秒數（北捷約每站更新一次）
    static let crowdingTTL: TimeInterval = 20

    private var crowding: (date: Date, value: TRTCRaw.Crowding)?
    private var crowdingTask: Task<TRTCRaw.Crowding, Error>?

    /// 高運量與文湖線車廂擁擠度；其中一支失敗時仍回傳另一支的資料。
    func crowdingInfo() async throws -> TRTCRaw.Crowding {
        if let crowding, now().timeIntervalSince(crowding.date) < Self.crowdingTTL { return crowding.value }
        if let crowdingTask { return try await crowdingTask.value }
        guard let c = loadCredentials() else { throw TransitError.needsCredentials }
        let auth = ["userName": c.username, "passWord": c.password]
        let task = Task { () throws -> TRTCRaw.Crowding in
            async let high = self.call(Self.carWeightURL, body: Self.envelope("getCarWeightByInfoEx", auth), as: [TRTCRaw.Row].self)
            async let wenhu = self.callResult(Self.carWeightBRURL, method: "getCarWeightBRInfo", body: Self.envelope("getCarWeightBRInfo", auth), as: [TRTCRaw.Row].self)
            var h: [TRTCRaw.Row]?
            var w: [TRTCRaw.Row]?
            var firstError: Error?
            do { h = try await high } catch { firstError = error }
            do { w = try await wenhu } catch { firstError = firstError ?? error }
            if h == nil && w == nil, let firstError { throw firstError }
            return TRTCRaw.Crowding(byTrainNumber: Self.highCapacityCrowding(h ?? []), wenhu: Self.wenhuCrowding(w ?? []))
        }
        crowdingTask = task
        defer { crowdingTask = nil }
        let value = try await task.value
        crowding = (now(), value)
        return value
    }

    /// 「Cart1L」…「Cart6L」或「Car1」…「Car6」依序取出（1~4 以外的值視為沒有資料）
    static func carLevels(_ row: TRTCRaw.Row) -> [Int] {
        var levels: [Int] = []
        for i in 1...8 {
            guard let v = (row["Cart\(i)L"] ?? row["Car\(i)"])?.int else { break }
            levels.append((1...4).contains(v) ? v : 0)
        }
        return levels.contains { $0 > 0 } ? levels : []
    }

    static func highCapacityCrowding(_ rows: [TRTCRaw.Row]) -> [String: [Int]] {
        var result: [String: [Int]] = [:]
        for row in rows {
            guard let number = row["TrainNumber"]?.value.trimmingCharacters(in: .whitespaces), !number.isEmpty else { continue }
            let cars = carLevels(row)
            if !cars.isEmpty { result[number] = cars }
        }
        return result
    }

    /// 文湖線資料含每班車經過最近幾站的記錄，只留每班車最新的一筆。
    static func wenhuCrowding(_ rows: [TRTCRaw.Row]) -> [TRTCRaw.WenhuTrain] {
        var latest: [String: TRTCRaw.WenhuTrain] = [:]
        for row in rows {
            guard let number = row["TrainNumber"]?.value, !number.isEmpty,
                  let direction = row["DU"]?.value, direction == "上行" || direction == "下行",
                  let station = row["StationID"]?.value, station.hasPrefix("BR"),
                  let n = Int(station.dropFirst(2)),
                  let updated = row["UpdateTime"].flatMap({ timeFormatter.date(from: $0.value) }) else { continue }
            let cars = carLevels(row)
            guard !cars.isEmpty else { continue }
            if let old = latest[number], old.updated >= updated { continue }
            latest[number] = TRTCRaw.WenhuTrain(trainNumber: number, upward: direction == "上行", stationNumber: n, updated: updated, cars: cars)
        }
        return latest.values.sorted { $0.trainNumber < $1.trainNumber }
    }

    /// 北捷資料時間「2026-12-09 09:39:06」（臺北時間）
    static let timeFormatter: DateFormatter = {
        let f = DateFormatter()
        f.locale = Locale(identifier: "en_US_POSIX")
        f.timeZone = TimeZone(identifier: "Asia/Taipei")
        f.dateFormat = "yyyy-MM-dd HH:mm:ss"
        return f
    }()

    // MARK: - 路徑及旅程時間

    private var stations: [TRTCRaw.Station]?
    private var stationsTask: Task<[TRTCRaw.Station], Error>?
    private var routes: [String: TRTCRaw.Route] = [:]

    func stationList() async throws -> [TRTCRaw.Station] {
        if let stations { return stations }
        if let stationsTask { return try await stationsTask.value }
        let task = Task { () throws -> [TRTCRaw.Station] in
            try await self.call(Self.routeURL, body: Self.envelope("GetStationList", [:]), as: [TRTCRaw.Station].self)
        }
        stationsTask = task
        defer { stationsTask = nil }
        let value = try await task.value
        stations = value
        return value
    }

    /// 兩站（站碼，例如 BL12、O11）之間的建議路徑與旅程時間；站碼不在北捷清單裡時回傳 nil。
    func route(fromCode: String, toCode: String) async throws -> TRTCRaw.Route? {
        let key = "\(fromCode)>\(toCode)"
        if let cached = routes[key] { return cached }
        guard let c = loadCredentials() else { throw TransitError.needsCredentials }
        let list = try await stationList()
        guard let entry = list.first(where: { $0.SCODE == fromCode })?.SID,
              let exit = list.first(where: { $0.SCODE == toCode })?.SID else { return nil }
        let body = Self.envelope("GetRecommandRoute", [
            "entrySid": entry, "exitSid": exit, "username": c.username, "password": c.password,
        ])
        let route = try await call(Self.routeURL, body: body, as: TRTCRaw.Route.self)
        routes[key] = route
        return route
    }

    // MARK: - SOAP

    private func call<T: Decodable>(_ url: URL, body: Data, as type: T.Type) async throws -> T {
        var request = URLRequest(url: url)
        request.httpMethod = "POST"
        request.setValue("text/xml; charset=utf-8", forHTTPHeaderField: "Content-Type")
        request.httpBody = body
        let (data, http) = try await HTTPClient.response(for: request, session: session)
        try HTTPClient.validate(http)
        return try Self.decode(T.self, from: data)
    }

    /// 結果放在 SOAP 封套的 `<方法Result>` 欄位裡（JSON 經過 XML 跳脫）的 API，例如文湖線擁擠度。
    private func callResult<T: Decodable>(_ url: URL, method: String, body: Data, as type: T.Type) async throws -> T {
        var request = URLRequest(url: url)
        request.httpMethod = "POST"
        request.setValue("text/xml; charset=utf-8", forHTTPHeaderField: "Content-Type")
        request.httpBody = body
        let (data, http) = try await HTTPClient.response(for: request, session: session)
        try HTTPClient.validate(http)
        return try Self.decodeResult(T.self, method: method, from: data)
    }

    static func decodeResult<T: Decodable>(_ type: T.Type, method: String, from data: Data) throws -> T {
        let text = String(decoding: data, as: UTF8.self)
        guard let start = text.range(of: "<\(method)Result>"),
              let end = text.range(of: "</\(method)Result>", range: start.upperBound..<text.endIndex) else {
            // 沒有結果欄位時，可能和其他 API 一樣把 JSON 放在封套前面
            return try decode(T.self, from: data)
        }
        let json = String(text[start.upperBound..<end.lowerBound])
            .replacingOccurrences(of: "&lt;", with: "<")
            .replacingOccurrences(of: "&gt;", with: ">")
            .replacingOccurrences(of: "&quot;", with: "\"")
            .replacingOccurrences(of: "&apos;", with: "'")
            .replacingOccurrences(of: "&amp;", with: "&")
        return try decode(T.self, from: Data(json.utf8))
    }

    /// SOAP 1.1 請求本體；參數依字母排序（北捷不在意順序，排序只為了測試穩定）。
    static func envelope(_ method: String, _ params: [String: String]) -> Data {
        let fields = params.sorted { $0.key < $1.key }
            .map { "<\($0.key)>\(xmlEscaped($0.value))</\($0.key)>" }
            .joined()
        let inner = fields.isEmpty ? "<\(method) xmlns=\"http://tempuri.org/\" />"
            : "<\(method) xmlns=\"http://tempuri.org/\">\(fields)</\(method)>"
        let xml = """
        <?xml version="1.0" encoding="utf-8"?>
        <soap:Envelope xmlns:xsi="http://www.w3.org/2001/XMLSchema-instance" \
        xmlns:xsd="http://www.w3.org/2001/XMLSchema" \
        xmlns:soap="http://schemas.xmlsoap.org/soap/envelope/">\
        <soap:Body>\(inner)</soap:Body></soap:Envelope>
        """
        return Data(xml.utf8)
    }

    static func xmlEscaped(_ s: String) -> String {
        s.replacingOccurrences(of: "&", with: "&amp;")
            .replacingOccurrences(of: "<", with: "&lt;")
            .replacingOccurrences(of: ">", with: "&gt;")
            .replacingOccurrences(of: "\"", with: "&quot;")
            .replacingOccurrences(of: "'", with: "&apos;")
    }

    /// 取出 SOAP 封套前面的 JSON 再解碼；JSON 是字串時代表北捷回報錯誤（例如帳密錯誤）。
    static func decode<T: Decodable>(_ type: T.Type, from data: Data) throws -> T {
        let text = String(decoding: data, as: UTF8.self)
        let json = (text.range(of: "<?xml").map { String(text[..<$0.lowerBound]) } ?? text)
            .trimmingCharacters(in: .whitespacesAndNewlines)
        guard !json.isEmpty else { throw TransitError.badResponse }
        let payload = Data(json.utf8)
        if T.self != String.self, let message = try? JSONDecoder().decode(String.self, from: payload) {
            // 有的 API 把 JSON 陣列再包成字串（例如板南線擁擠度）
            if let inner = try? JSONDecoder().decode(T.self, from: Data(message.utf8)) { return inner }
            if message.contains("帳號") || message.contains("密碼") { throw TransitError.service("臺北捷運 API 帳號或密碼錯誤。") }
            throw TransitError.service("臺北捷運 API：\(message)")
        }
        return try HTTPClient.decode(T.self, from: payload)
    }
}
