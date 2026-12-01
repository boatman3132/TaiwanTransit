import Foundation

/// 公車在某站的行進資訊（方向、方位角、下一站），附近站牌依行進方向分組用。
struct StopTravel: Hashable, Sendable {
    var direction: Int
    var heading: Double?
    var nextStopName: String?
}

/// 雙北以外路線的站序本機存放：附近站牌頁需要知道每條路線在這一站往哪個方向開。
///
/// 各縣市政府沒有提供免金鑰、持續更新的站序開放資料（臺中需申請、高雄已下架、其他縣市的開放資料其實是轉載 TDX），
/// 所以這裡向 TDX 查，但盡量少查：
/// - 只查這個站位用得到的路線，一次請求最多 25 條（`RouteUID eq … or …`），只取需要的欄位
/// - 查過的路線存在手機 7 天，附近其他站牌有同一條路線就不再查
/// - 有了站序就知道每條路線在這站的去返程，原本為了補方向而查的即時到站請求可以省掉
actor TDXStopSequenceStore {
    static let shared = TDXStopSequenceStore()
    static let maxAge: TimeInterval = 7 * 24 * 3600
    static let chunkSize = 25
    static let selectFields = "RouteUID,SubRouteUID,Direction,Stops"

    struct RouteSequence: Codable, Hashable, Sendable {
        var direction: Int
        var stops: [BusStop]
    }

    struct Entry: Codable, Hashable, Sendable {
        var fetchedAt: Date
        /// 同一方向可能有多條子路線，各自一組站序；查無資料的路線存空陣列，避免一直重查
        var sequences: [RouteSequence]
    }

    typealias Fetcher = @Sendable (TDXCity, [String]) async throws -> [TDXRaw.StopOfRoute]

    private let directory: URL
    private let fetch: Fetcher
    private let now: @Sendable () -> Date
    private var memory: [TDXCity: [String: Entry]] = [:]

    init(directory: URL = AppGroup.cacheDirectory.appendingPathComponent("BusStopSequences", isDirectory: true),
         fetch: @escaping Fetcher = TDXStopSequenceStore.fetchFromTDX,
         now: @escaping @Sendable () -> Date = { Date() }) {
        self.directory = directory
        self.fetch = fetch
        self.now = now
    }

    static let fetchFromTDX: Fetcher = { city, routeUIDs in
        let filter = TDXMapper.orFilter(routeUIDs.map { "RouteUID eq \(TDXClient.literal($0))" })
        return try await TDXClient.shared.get("basic/v2/Bus/StopOfRoute/\(city.busPathComponent)",
                                              query: ["$filter": filter, "$select": selectFields])
    }

    // MARK: - 查詢

    /// 這些路線的站序（本機有且未過期就不呼叫 API；查詢失敗時用舊資料，沒有就略過）。
    func entries(for routeUIDs: Set<String>, city: TDXCity) async -> [String: Entry] {
        var stored = load(city)
        let missing = routeUIDs.filter { uid in
            guard let e = stored[uid] else { return true }
            return now().timeIntervalSince(e.fetchedAt) > Self.maxAge
        }.sorted()
        if !missing.isEmpty {
            var changed = false
            for chunk in missing.chunked(into: Self.chunkSize) {
                guard let raw = try? await fetch(city, chunk) else { continue }
                let fetched = Self.entries(from: raw, requested: chunk, at: now())
                stored.merge(fetched) { _, new in new }
                changed = true
            }
            if changed {
                memory[city] = stored
                write(stored, for: city)
            }
        }
        return stored.filter { routeUIDs.contains($0.key) }
    }

    /// 每個 (路線, 站牌) 的行進資訊。
    func travel(for stops: [(routeUID: String, stopUID: String)], city: TDXCity) async -> [ArrivalKey: StopTravel] {
        let entries = await entries(for: Set(stops.map(\.routeUID)), city: city)
        var result: [ArrivalKey: StopTravel] = [:]
        for s in stops {
            guard let entry = entries[s.routeUID], let t = Self.travel(stopUID: s.stopUID, in: entry) else { continue }
            result[ArrivalKey(routeProviderID: s.routeUID, stopID: s.stopUID)] = t
        }
        return result
    }

    // MARK: - 純函式

    /// TDX 回應 → 每條路線的站序；有要求但沒回來的路線記成空的。
    static func entries(from raw: [TDXRaw.StopOfRoute], requested: [String], at date: Date) -> [String: Entry] {
        var result: [String: Entry] = [:]
        for uid in requested { result[uid] = Entry(fetchedAt: date, sequences: []) }
        for sor in raw {
            let stops = sor.Stops
                .sorted { ($0.StopSequence ?? 0) < ($1.StopSequence ?? 0) }
                .map { s in
                    BusStop(id: s.StopUID, name: s.StopName.zh, location: s.StopPosition?.point ?? GeoPoint(lat: 0, lon: 0),
                            sequence: s.StopSequence ?? 0, stationID: s.StationID)
                }
            guard !stops.isEmpty else { continue }
            result[sor.RouteUID, default: Entry(fetchedAt: date, sequences: [])]
                .sequences.append(RouteSequence(direction: sor.Direction ?? 0, stops: stops))
        }
        return result
    }

    /// 在路線站序中找這個站牌：取包含它的最長站序（主線優先於區間子路線）。
    static func travel(stopUID: String, in entry: Entry) -> StopTravel? {
        let candidates = entry.sequences.compactMap { seq -> (RouteSequence, Int)? in
            seq.stops.firstIndex(where: { $0.id == stopUID }).map { (seq, $0) }
        }
        guard let (seq, index) = candidates.max(by: { $0.0.stops.count < $1.0.stops.count }) else { return nil }
        let info = StationDirectionGrouping.travelInfo(stops: seq.stops, at: index)
        return StopTravel(direction: seq.direction, heading: info.heading, nextStopName: info.next)
    }

    // MARK: - 儲存

    /// 本機站序資料大小（bytes）。
    func diskBytes() -> Int {
        let files = (try? FileManager.default.contentsOfDirectory(at: directory, includingPropertiesForKeys: [.fileSizeKey])) ?? []
        return files.reduce(0) { $0 + ((try? $1.resourceValues(forKeys: [.fileSizeKey]))?.fileSize ?? 0) }
    }

    func removeAll() {
        memory.removeAll()
        try? FileManager.default.removeItem(at: directory)
    }

    private func load(_ city: TDXCity) -> [String: Entry] {
        if let m = memory[city] { return m }
        let decoded = (try? Data(contentsOf: fileURL(city)))
            .flatMap { try? JSONDecoder().decode([String: Entry].self, from: $0) } ?? [:]
        memory[city] = decoded
        return decoded
    }

    private func write(_ entries: [String: Entry], for city: TDXCity) {
        try? FileManager.default.createDirectory(at: directory, withIntermediateDirectories: true)
        guard let data = try? JSONEncoder().encode(entries) else { return }
        try? data.write(to: fileURL(city), options: .atomic)
    }

    private func fileURL(_ city: TDXCity) -> URL {
        directory.appendingPathComponent("\(city.rawValue).json")
    }
}
