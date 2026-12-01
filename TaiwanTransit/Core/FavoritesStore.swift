import Foundation
import Observation
import WidgetKit

@Observable
final class FavoritesStore {
    private(set) var data: FavoritesData

    init(data: FavoritesData = FavoritesPersistence.load()) {
        self.data = data
    }

    var groups: [FavoriteGroup] { data.groups }
    var allItems: [FavoriteItem] { data.items }

    func items(in groupID: UUID) -> [FavoriteItem] { data.items(in: groupID) }

    func group(_ id: UUID) -> FavoriteGroup? { data.groups.first { $0.id == id } }

    func groupIDs(containing route: BusRoute, stopID: String) -> Set<UUID> {
        Set(data.items.filter { $0.route.id == route.id && $0.stopID == stopID }.map(\.groupID))
    }

    func isFavorite(route: BusRoute, stopID: String) -> Bool {
        data.items.contains { $0.route.id == route.id && $0.stopID == stopID }
    }

    /// 在指定群組中加入或移除。
    func toggle(route: BusRoute, stopID: String, stopName: String, direction: Int,
                in groupID: UUID = FavoritesData.favoritesGroupID) {
        if let idx = data.items.firstIndex(where: { $0.route.id == route.id && $0.stopID == stopID && $0.groupID == groupID }) {
            data.items.remove(at: idx)
        } else {
            data.items.append(FavoriteItem(id: UUID(), groupID: groupID, route: route, stopID: stopID,
                                           stopName: stopName, direction: direction, addedAt: Date()))
        }
        persist()
    }

    func remove(_ item: FavoriteItem) {
        data.items.removeAll { $0.id == item.id }
        persist()
    }

    func remove(at offsets: IndexSet, in groupID: UUID) {
        let ids = offsets.map { items(in: groupID)[$0].id }
        data.items.removeAll { ids.contains($0.id) }
        persist()
    }

    func move(in groupID: UUID, from source: IndexSet, to destination: Int) {
        var groupItems = items(in: groupID)
        groupItems.move(fromOffsets: source, toOffset: destination)
        data.items = data.items.filter { $0.groupID != groupID } + groupItems
        persist()
    }

    @discardableResult
    func addGroup(name: String, emoji: String?) -> FavoriteGroup {
        let g = FavoriteGroup(id: UUID(), name: name.trimmed.isEmpty ? "新群組" : name.trimmed,
                              emoji: emoji?.trimmed.isEmpty == false ? emoji?.trimmed : nil)
        data.groups.append(g)
        persist()
        return g
    }

    func rename(group id: UUID, to name: String, emoji: String?) {
        guard let idx = data.groups.firstIndex(where: { $0.id == id }) else { return }
        data.groups[idx].name = name.trimmed.isEmpty ? data.groups[idx].name : name.trimmed
        data.groups[idx].emoji = emoji?.trimmed.isEmpty == false ? emoji?.trimmed : nil
        persist()
    }

    /// 至少保留一個群組。
    func deleteGroup(_ id: UUID) {
        guard data.groups.count > 1 else { return }
        data.groups.removeAll { $0.id == id }
        data.items.removeAll { $0.groupID == id }
        persist()
    }

    func moveGroups(from source: IndexSet, to destination: Int) {
        data.groups.move(fromOffsets: source, toOffset: destination)
        persist()
    }

    private func persist() {
        FavoritesPersistence.save(data)
        WidgetCenter.shared.reloadAllTimelines()
    }
}
