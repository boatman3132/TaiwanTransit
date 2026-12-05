import Foundation

/// 打開 App 時依目前位置決定要顯示哪一個收藏群組。
///
/// 每個群組取「收藏最多條路線的那個站」當代表站（同一個群組通常是同一站的不同路線），
/// 離使用者最近、且在 `maxDistance` 內的代表站所屬群組就是使用者可能正在等車的地方。
enum HomeGroupLocator {
    /// 代表站離使用者超過這個距離就不自動切換（公尺）
    static let maxDistance: Double = 1_000

    /// 群組的代表站：站名出現最多次的站（同名站牌視為同一站）；次數相同時取清單中較前面的。
    nonisolated static func mainStop(of items: [FavoriteItem]) -> FavoriteItem? {
        var counts: [String: Int] = [:]
        for item in items { counts[item.stopName, default: 0] += 1 }
        guard let best = counts.values.max() else { return nil }
        return items.first { counts[$0.stopName] == best }
    }

    /// 代表站最靠近 `point`（且在 `maxDistance` 內）的群組。
    nonisolated static func nearestGroup(_ stops: [(groupID: UUID, location: GeoPoint)], to point: GeoPoint,
                                         maxDistance: Double = maxDistance) -> UUID? {
        stops
            .map { (id: $0.groupID, distance: $0.location.distance(to: point)) }
            .filter { $0.distance <= maxDistance }
            .min { $0.distance < $1.distance }?
            .id
    }

    /// 代表站的位置：先用收藏時記下的位置（同名站的任一筆都可以），沒有的話查路線站序。
    static func location(ofMainStop main: FavoriteItem, in items: [FavoriteItem]) async -> GeoPoint? {
        if let saved = items.first(where: { $0.stopName == main.stopName && $0.location?.isValid == true })?.location {
            return saved
        }
        guard let detail = try? await BusProviders.provider(for: main.route.source).routeDetail(for: main.route) else {
            return nil
        }
        let stops = detail.directions.flatMap(\.stops)
        return stops.first { $0.id == main.stopID && $0.location.isValid }?.location
    }
}
