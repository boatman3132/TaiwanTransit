import Foundation

struct FavoriteGroup: Codable, Hashable, Identifiable, Sendable {
    var id: UUID
    var name: String
    var emoji: String?

    var title: String { emoji.map { "\(name)\($0)" } ?? name }
}

struct FavoriteItem: Codable, Hashable, Identifiable, Sendable {
    var id: UUID
    var groupID: UUID
    var route: BusRoute
    var stopID: String
    var stopName: String
    var direction: Int
    var addedAt: Date

    var headsign: String { route.headsign(direction: direction) }
    var ref: StopRef { StopRef(route: route, stopID: stopID, direction: direction) }
    var key: ArrivalKey { ArrivalKey(routeProviderID: route.providerID, stopID: stopID) }
}

struct FavoritesData: Codable, Hashable, Sendable {
    var groups: [FavoriteGroup]
    var items: [FavoriteItem]

    static let favoritesGroupID = UUID(uuidString: "6F1B8A4E-0000-4000-8000-000000000001")!
    static let homeGroupID = UUID(uuidString: "6F1B8A4E-0000-4000-8000-000000000002")!

    static var initial: FavoritesData {
        FavoritesData(
            groups: [
                FavoriteGroup(id: favoritesGroupID, name: "最愛", emoji: nil),
                FavoriteGroup(id: homeGroupID, name: "回家", emoji: "🏠"),
            ],
            items: []
        )
    }

    func items(in groupID: UUID) -> [FavoriteItem] {
        items.filter { $0.groupID == groupID }
    }
}

/// 收藏的讀寫（App 與小工具共用）。
enum FavoritesPersistence {
    private static let key = "favorites.v1"

    static func load(from defaults: UserDefaults = AppGroup.defaults) -> FavoritesData {
        guard let data = defaults.data(forKey: key),
              let decoded = try? JSONDecoder().decode(FavoritesData.self, from: data),
              !decoded.groups.isEmpty
        else { return .initial }
        return decoded
    }

    static func save(_ value: FavoritesData, to defaults: UserDefaults = AppGroup.defaults) {
        if let data = try? JSONEncoder().encode(value) {
            defaults.set(data, forKey: key)
        }
    }
}
