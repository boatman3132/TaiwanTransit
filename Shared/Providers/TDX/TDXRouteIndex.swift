import Foundation

/// 公車路線本機索引：每個縣市的完整路線清單只下載一次、存在本機（7 天更新一次），
/// 搜尋路線、附近站牌補路線資料都直接在本機查，不必每打一個字就呼叫 TDX。
///
/// - 第一次搜尋某縣市時下載（每縣市 1 次 API）；進入搜尋頁時會先在背景預先下載。
/// - 超過 7 天：先用舊清單回應，背景再更新；下載失敗也繼續用舊清單。
actor TDXRouteIndex {
    static let shared = TDXRouteIndex()
    /// 路線清單多久重新下載一次
    static let maxAge: TimeInterval = 7 * 24 * 3600
    /// 只取搜尋與顯示需要的欄位，檔案小很多
    static let selectFields = "RouteUID,RouteName,DepartureStopNameZh,DestinationStopNameZh,City,Operators,"
        + "TicketPriceDescriptionZh,FareBufferZoneDescriptionZh,RouteMapImageUrl"

    struct Snapshot: Codable, Sendable {
        var fetchedAt: Date
        var routes: [BusRoute]
    }

    struct Status: Sendable, Equatable {
        var city: TDXCity
        var routeCount: Int
        var fetchedAt: Date
    }

    typealias Downloader = @Sendable (TDXCity) async throws -> [BusRoute]

    private let directory: URL
    private let download: Downloader
    private let now: @Sendable () -> Date
    private var memory: [TDXCity: Snapshot] = [:]
    private var loading: [TDXCity: Task<Snapshot, Error>] = [:]

    init(directory: URL = AppGroup.cacheDirectory.appendingPathComponent("BusRouteIndex", isDirectory: true),
         download: @escaping Downloader = TDXRouteIndex.downloadPreferringOpenData,
         now: @escaping @Sendable () -> Date = { Date() }) {
        self.directory = directory
        self.download = download
        self.now = now
    }

    /// 雙北的路線清單改用臺北市資料大平台的公車動態檔案（不佔 TDX 流量），其他縣市或開放資料失敗時才查 TDX。
    static let downloadPreferringOpenData: Downloader = { city in
        if let routes = try? await TwinCityBus.routes(in: city), !routes.isEmpty { return routes }
        return try await downloadFromTDX(city)
    }

    /// 從 TDX 下載某縣市的全部路線。
    static let downloadFromTDX: Downloader = { city in
        let raw: [TDXRaw.Route] = try await TDXClient.shared.get("basic/v2/Bus/Route/\(city.busPathComponent)",
                                                                  query: ["$select": selectFields])
        return raw.map { TDXMapper.route($0, fallbackCity: city) }
    }

    // MARK: - 查詢

    /// 某縣市的全部路線（本機有就不呼叫 API）。
    func routes(in city: TDXCity) async throws -> [BusRoute] {
        if let snapshot = cachedSnapshot(city) {
            if now().timeIntervalSince(snapshot.fetchedAt) > Self.maxAge, loading[city] == nil {
                // 舊了：先回舊資料，背景更新（失敗就繼續用舊的）
                Task { _ = try? await self.refresh(city) }
            }
            return snapshot.routes
        }
        return try await refresh(city).routes
    }

    /// 在這些縣市的路線中搜尋名稱（完全相符 > 開頭相符 > 包含）。
    func search(_ keyword: String, in cities: [TDXCity], limit: Int = 150) async throws -> [BusRoute] {
        let k = keyword.trimmed
        guard !k.isEmpty else { return [] }
        var all: [BusRoute] = []
        var firstError: Error?
        await withTaskGroup(of: Result<[BusRoute], Error>.self) { group in
            for city in cities {
                group.addTask {
                    do { return .success(try await self.routes(in: city)) } catch { return .failure(error) }
                }
            }
            for await result in group {
                switch result {
                case .success(let list): all.append(contentsOf: list)
                case .failure(let e): firstError = firstError ?? e
                }
            }
        }
        if all.isEmpty, let firstError { throw firstError }
        var seen = Set<String>()
        let unique = all.filter { seen.insert($0.id).inserted }
        return Array(RouteSearchRanking.rank(unique, keyword: k).prefix(limit))
    }

    /// 背景預先下載（例如進入搜尋頁時），之後打字搜尋就不會再等網路。
    func prepare(_ cities: [TDXCity]) async {
        for city in cities {
            _ = try? await routes(in: city)
        }
    }

    // MARK: - 下載與儲存

    /// 強制重新下載某縣市（同時多個呼叫只會下載一次）。
    @discardableResult
    func refresh(_ city: TDXCity) async throws -> Snapshot {
        if let pending = loading[city] { return try await pending.value }
        let task = Task { () -> Snapshot in
            let routes = try await self.download(city)
            return Snapshot(fetchedAt: self.now(), routes: routes)
        }
        loading[city] = task
        do {
            let snapshot = try await task.value
            loading[city] = nil
            // 下載到空清單多半是暫時性問題，不覆蓋原本的資料
            if !snapshot.routes.isEmpty || cachedSnapshot(city) == nil {
                memory[city] = snapshot
                write(snapshot, for: city)
            }
            return memory[city] ?? snapshot
        } catch {
            loading[city] = nil
            throw error
        }
    }

    /// 已下載的縣市（設定頁顯示用）。
    func statuses() -> [Status] {
        TDXCity.allCases.compactMap { city in
            cachedSnapshot(city).map { Status(city: city, routeCount: $0.routes.count, fetchedAt: $0.fetchedAt) }
        }
    }

    /// 本機路線資料大小（bytes）。
    func diskBytes() -> Int {
        let files = (try? FileManager.default.contentsOfDirectory(at: directory, includingPropertiesForKeys: [.fileSizeKey])) ?? []
        return files.reduce(0) { $0 + ((try? $1.resourceValues(forKeys: [.fileSizeKey]))?.fileSize ?? 0) }
    }

    /// 刪除本機路線資料（下次搜尋時重新下載）。
    func removeAll() {
        memory.removeAll()
        try? FileManager.default.removeItem(at: directory)
    }

    private func cachedSnapshot(_ city: TDXCity) -> Snapshot? {
        if let s = memory[city] { return s }
        guard let data = try? Data(contentsOf: fileURL(city)),
              let s = try? JSONDecoder().decode(Snapshot.self, from: data) else { return nil }
        memory[city] = s
        return s
    }

    private func write(_ snapshot: Snapshot, for city: TDXCity) {
        try? FileManager.default.createDirectory(at: directory, withIntermediateDirectories: true)
        guard let data = try? JSONEncoder().encode(snapshot) else { return }
        try? data.write(to: fileURL(city), options: .atomic)
    }

    private func fileURL(_ city: TDXCity) -> URL {
        directory.appendingPathComponent("\(city.rawValue).json")
    }
}
