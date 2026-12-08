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

    /// 「最愛」群組（依名稱找；可能不存在）。
    var defaultGroup: FavoriteGroup? { data.defaultGroup }

    func isInDefaultGroup(route: BusRoute, stopID: String) -> Bool {
        guard let id = data.defaultGroup?.id else { return false }
        return groupIDs(containing: route, stopID: stopID).contains(id)
    }

    /// 要收藏的一個站牌（路線＋站牌＋方向）。
    struct Entry: Hashable {
        var route: BusRoute
        var stopID: String
        var stopName: String
        var direction: Int
        var location: GeoPoint? = nil
    }

    /// 快速收藏（♡）：在「最愛」群組中加入或移除；沒有「最愛」群組時會新建一個。
    /// `companions`：要跟著一起加入／移除的站牌（例如同站的區間車）。
    func toggleInDefaultGroup(route: BusRoute, stopID: String, stopName: String, direction: Int,
                              location: GeoPoint? = nil, companions: [Entry] = []) {
        let groupID = data.ensureDefaultGroup()
        toggle(route: route, stopID: stopID, stopName: stopName, direction: direction, location: location,
               companions: companions, in: groupID)
    }

    /// 在指定群組中加入或移除。主站牌已在群組裡就連同 `companions` 一起移除，否則一起加入（已加過的不重複）。
    func toggle(route: BusRoute, stopID: String, stopName: String, direction: Int,
                location: GeoPoint? = nil, companions: [Entry] = [], in groupID: UUID) {
        let main = Entry(route: route, stopID: stopID, stopName: stopName, direction: direction, location: location)
        let all = [main] + companions
        func matches(_ item: FavoriteItem, _ e: Entry) -> Bool {
            item.groupID == groupID && item.route.id == e.route.id && item.stopID == e.stopID
        }
        if data.items.contains(where: { matches($0, main) }) {
            data.items.removeAll { item in all.contains { matches(item, $0) } }
        } else {
            for e in all where !data.items.contains(where: { matches($0, e) }) {
                data.items.append(FavoriteItem(id: UUID(), groupID: groupID, route: e.route, stopID: e.stopID,
                                               stopName: e.stopName, direction: e.direction, addedAt: Date(),
                                               location: e.location?.isValid == true ? e.location : nil))
            }
        }
        persist()
    }

    /// 補上站牌位置（同一路線、同一站牌的所有收藏）。
    func setLocation(_ point: GeoPoint, for item: FavoriteItem) {
        guard point.isValid else { return }
        var changed = false
        for i in data.items.indices where data.items[i].route.id == item.route.id
            && data.items[i].stopID == item.stopID && data.items[i].location == nil {
            data.items[i].location = point
            changed = true
        }
        if changed { persist() }
    }

    func remove(_ item: FavoriteItem) {
        data.items.removeAll { $0.id == item.id }
        persist()
    }

    func move(in groupID: UUID, from source: IndexSet, to destination: Int) {
        var groupItems = items(in: groupID)
        groupItems.move(fromOffsets: source, toOffset: destination)
        data.items = data.items.filter { $0.groupID != groupID } + groupItems
        persist()
    }

    /// 調整群組裡站牌（同名站）的上下順序：同一站的路線整批一起移動，站內路線順序不變。
    /// 首頁多站群組的站順序就是各站在群組裡第一次出現的順序（見 `HomeViewModel.stopSections`）。
    func moveStops(in groupID: UUID, from source: IndexSet, to destination: Int) {
        let groupItems = items(in: groupID).movingStops(fromOffsets: source, toOffset: destination)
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

extension Array where Element == FavoriteItem {
    /// 依第一次出現的順序列出站名（同名站牌視為同一站）
    var stopNamesInOrder: [String] {
        var seen = Set<String>()
        return compactMap { seen.insert($0.stopName).inserted ? $0.stopName : nil }
    }

    /// 把站（依 `stopNamesInOrder` 的位置）整批移動後的收藏順序：每站的路線排在一起，站內順序不變。
    func movingStops(fromOffsets source: IndexSet, toOffset destination: Int) -> [FavoriteItem] {
        var names = stopNamesInOrder
        names.move(fromOffsets: source, toOffset: destination)
        let byStop = Dictionary(grouping: self, by: \.stopName)
        return names.flatMap { byStop[$0] ?? [] }
    }
}
