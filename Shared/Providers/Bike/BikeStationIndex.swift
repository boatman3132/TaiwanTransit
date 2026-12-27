import Foundation

/// 公共自行車站點位置的本機索引：全部站點只下載一次、存在手機（7 天更新一次）。
/// 地圖移動、縮放時直接在本機找畫面上的站點，不必呼叫 TDX；只有可借／可還數量需要上網查。
///
/// - 站點分成幾份（TDX：每個縣市一份；臺北開放資料：一份），缺哪份才下載哪份
/// - 超過 7 天：先用舊資料，背景再更新；更新失敗也繼續用舊資料
/// - 下載失敗（網路、請求太頻繁）的那份不會存，下次再試；該縣市沒有資料（404 等）記成空的，7 天內不再查
actor BikeStationIndex {
    static let shared = BikeStationIndex()
    /// 站點位置多久重新下載一次
    static let maxAge: TimeInterval = 7 * 24 * 3600

    struct Snapshot: Codable, Sendable {
        var fetchedAt: Date
        var stations: [BikeStation]
    }

    struct Result: Sendable {
        var stations: [BikeStation]
        /// 還沒有資料（這次下載失敗）的份數
        var missingParts: Int
        var error: Error?
    }

    private let directory: URL
    private let now: @Sendable () -> Date
    private var memory: [String: Snapshot] = [:]
    private var loading: [String: Task<Snapshot, Error>] = [:]

    init(directory: URL = AppGroup.cacheDirectory.appendingPathComponent("BikeStationIndex", isDirectory: true),
         now: @escaping @Sendable () -> Date = { Date() }) {
        self.directory = directory
        self.now = now
    }

    /// 這個資料來源的全部站點：本機有的直接用（舊了背景更新），缺的才下載。
    func stations(from provider: BikeProvider) async -> Result {
        var all: [BikeStation] = []
        var toDownload: [String] = []
        for part in provider.stationParts {
            if let snapshot = cachedSnapshot(part) {
                all += snapshot.stations
                if now().timeIntervalSince(snapshot.fetchedAt) > Self.maxAge, loading[part] == nil {
                    Task { _ = try? await self.refresh(part, provider: provider) }
                }
            } else {
                toDownload.append(part)
            }
        }

        // 缺的幾份同時下載（TDXClient 會排隊控管流量）
        var missing = 0
        var firstError: Error?
        await withTaskGroup(of: Swift.Result<Snapshot, Error>.self) { group in
            for part in toDownload {
                group.addTask {
                    do { return .success(try await self.refresh(part, provider: provider)) } catch { return .failure(error) }
                }
            }
            for await result in group {
                switch result {
                case .success(let snapshot): all += snapshot.stations
                case .failure(let error):
                    missing += 1
                    firstError = firstError ?? error
                }
            }
        }

        var seen = Set<String>()
        return Result(stations: all.filter { seen.insert($0.id).inserted }, missingParts: missing, error: firstError)
    }

    /// 本機有沒有這份資料（測試、除錯用）
    func hasSnapshot(_ part: String) -> Bool { cachedSnapshot(part) != nil }

    /// 這份資料在某點附近有沒有站點；手機裡還沒有這份清單時是 nil（不會下載）
    func hasStations(_ part: String, near point: GeoPoint, radius: Double) -> Bool? {
        cachedSnapshot(part).map { !Self.stations($0.stations, near: point, radius: radius, limit: 1).isEmpty }
    }

    private func refresh(_ part: String, provider: BikeProvider) async throws -> Snapshot {
        if let task = loading[part] { return try await task.value }
        let now = self.now
        let task = Task<Snapshot, Error> {
            do {
                return Snapshot(fetchedAt: now(), stations: try await provider.stations(part: part))
            } catch where Self.isNoData(error) {
                // 這個縣市沒有公共自行車資料：記成空的，7 天內不再查
                return Snapshot(fetchedAt: now(), stations: [])
            }
        }
        loading[part] = task
        defer { loading[part] = nil }
        let snapshot = try await task.value
        memory[part] = snapshot
        save(snapshot, part: part)
        return snapshot
    }

    /// 這份資料不存在（不是暫時失敗）
    nonisolated static func isNoData(_ error: Error) -> Bool {
        switch error as? TransitError {
        case .notFound?: return true
        case .http(let code)?: return code == 400 || code == 404
        default: return false
        }
    }

    // MARK: - 本機查詢

    /// 某點附近的站點（依距離排序，最多 `limit` 站；距離填進 `distance`）。
    nonisolated static func stations(_ all: [BikeStation], near point: GeoPoint, radius: Double, limit: Int) -> [BikeStation] {
        // 先用經緯度範圍快速排除，再算實際距離
        let dLat = radius / 110_540
        let dLon = radius / (111_320 * max(cos(point.lat * .pi / 180), 0.01))
        var result: [BikeStation] = []
        for s in all {
            guard abs(s.location.lat - point.lat) <= dLat, abs(s.location.lon - point.lon) <= dLon else { continue }
            let d = s.location.distance(to: point)
            guard d <= radius else { continue }
            var copy = s
            copy.distance = d
            result.append(copy)
        }
        result.sort { $0.distance < $1.distance }
        return result.count > limit ? Array(result.prefix(limit)) : result
    }

    // MARK: - 存到手機

    private func fileURL(_ part: String) -> URL { directory.appendingPathComponent("\(part).json") }

    private func cachedSnapshot(_ part: String) -> Snapshot? {
        if let snapshot = memory[part] { return snapshot }
        guard let data = try? Data(contentsOf: fileURL(part)),
              let snapshot = try? JSONDecoder().decode(Snapshot.self, from: data) else { return nil }
        memory[part] = snapshot
        return snapshot
    }

    private func save(_ snapshot: Snapshot, part: String) {
        try? FileManager.default.createDirectory(at: directory, withIntermediateDirectories: true)
        guard let data = try? JSONEncoder().encode(snapshot) else { return }
        try? data.write(to: fileURL(part), options: .atomic)
    }
}
