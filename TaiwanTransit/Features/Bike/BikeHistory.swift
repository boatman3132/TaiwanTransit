import Foundation

/// 各站上一次成功查到的可借車輛／可還空位。
/// 查詢失敗（例如 TDX 請求太頻繁）時先顯示這些資料，不會整批變成 0；存在手機裡，重開 App 也能先顯示。
struct BikeHistory: Codable, Equatable {
    struct Entry: Codable, Equatable {
        var station: BikeStation
        /// App 查到這筆資料的時間
        var fetchedAt: Date
    }

    /// 超過這麼久的資料就不再拿來顯示
    static let maxAge: TimeInterval = 24 * 3600
    /// 最多記住幾站（保留最新的）
    static let maxEntries = 800

    private(set) var entries: [String: Entry] = [:]

    /// 記下這次查到數量的站點（數量未知的不記）
    mutating func record(_ stations: [BikeStation], at date: Date) {
        for s in stations where s.isAvailabilityKnown && s.cachedAt == nil {
            entries[s.id] = Entry(station: s, fetchedAt: date)
        }
        prune(now: date)
    }

    /// 併入另一份紀錄（背景更新存的檔案）：同一站留比較新的
    mutating func merge(_ other: BikeHistory) {
        entries.merge(other.entries) { $0.fetchedAt >= $1.fetchedAt ? $0 : $1 }
    }

    /// 這次數量未知的站點改用上一次的數量（標上 cachedAt）；沒有紀錄的維持未知
    func apply(to stations: [BikeStation], now: Date = Date()) -> [BikeStation] {
        stations.map { s in
            guard !s.isAvailabilityKnown, let e = entries[s.id], now.timeIntervalSince(e.fetchedAt) < Self.maxAge else { return s }
            var merged = s
            merged.availableBikes = e.station.availableBikes
            merged.generalBikes = e.station.generalBikes
            merged.electricBikes = e.station.electricBikes
            merged.emptyDocks = e.station.emptyDocks
            merged.isActive = e.station.isActive
            merged.updatedAt = e.station.updatedAt
            merged.isAvailabilityKnown = true
            merged.cachedAt = e.fetchedAt
            return merged
        }
    }

    /// 整批查詢失敗時：這附近上一次查到的站點（依距離排序）
    func stations(near point: GeoPoint, radius: Double, limit: Int = 40, now: Date = Date()) -> [BikeStation] {
        entries.values.compactMap { e -> BikeStation? in
            guard now.timeIntervalSince(e.fetchedAt) < Self.maxAge else { return nil }
            let d = e.station.location.distance(to: point)
            guard d <= radius else { return nil }
            var s = e.station
            s.distance = d
            s.cachedAt = e.fetchedAt
            return s
        }
        .sorted { $0.distance < $1.distance }
        .prefix(limit)
        .map { $0 }
    }

    mutating func prune(now: Date) {
        entries = entries.filter { now.timeIntervalSince($0.value.fetchedAt) < Self.maxAge }
        guard entries.count > Self.maxEntries else { return }
        let keep = entries.sorted { $0.value.fetchedAt > $1.value.fetchedAt }.prefix(Self.maxEntries)
        entries = Dictionary(uniqueKeysWithValues: keep.map { ($0.key, $0.value) })
    }

    // MARK: - 存到手機

    static var fileURL: URL { AppGroup.cacheDirectory.appendingPathComponent("BikeHistory.json") }

    static func load(from url: URL = fileURL) -> BikeHistory {
        guard let data = try? Data(contentsOf: url),
              var history = try? JSONDecoder().decode(BikeHistory.self, from: data) else { return BikeHistory() }
        history.prune(now: Date())
        return history
    }

    func save(to url: URL = BikeHistory.fileURL) {
        guard let data = try? JSONEncoder().encode(self) else { return }
        try? data.write(to: url, options: .atomic)
    }
}
