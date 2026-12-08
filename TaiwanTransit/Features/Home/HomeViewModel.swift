import Foundation
import Observation

@MainActor
@Observable
final class HomeViewModel {
    var arrivals: [ArrivalKey: ArrivalState] = [:]
    var arrivalsError: String?
    var lastUpdated: Date?
    var countdown = 0

    /// 要更新到站時間的收藏。推薦頁看不到到站時間，只更新有設定到站提醒的站牌（沒有提醒就不呼叫 API）；
    /// 收藏群組分頁全部更新。
    nonisolated static func itemsToRefresh(_ all: [FavoriteItem], onRecommend: Bool,
                                           hasReminder: (FavoriteItem) -> Bool) -> [FavoriteItem] {
        onRecommend ? all.filter(hasReminder) : all
    }

    /// 依到站時間排序：最快到站的在最上面；還沒有到站資料、未發車、末班駛離等排在後面。
    /// 到站時間相同時保留使用者自訂的順序。
    nonisolated static func sortedByArrival(_ items: [FavoriteItem],
                                            arrivals: [ArrivalKey: ArrivalState]) -> [FavoriteItem] {
        items.enumerated()
            .sorted { a, b in
                let va = (arrivals[a.element.key] ?? .unknown).sortValue
                let vb = (arrivals[b.element.key] ?? .unknown).sortValue
                return va != vb ? va < vb : a.offset < b.offset
            }
            .map(\.element)
    }

    /// 群組裡同一站（同名站牌）的收藏。
    struct StopSection: Identifiable, Equatable {
        let stopName: String
        /// 依到站時間排序，最快到站在前
        let items: [FavoriteItem]
        var id: String { stopName }
    }

    /// 多站平常只顯示每站最快到站的這幾班，其餘收進「顯示全部」
    nonisolated static let collapsedCount = 5

    /// 依站分段：站的順序照使用者自訂順序裡第一次出現的位置，每站內依到站時間排序。
    nonisolated static func stopSections(_ items: [FavoriteItem],
                                         arrivals: [ArrivalKey: ArrivalState]) -> [StopSection] {
        var order: [String] = []
        var byStop: [String: [FavoriteItem]] = [:]
        for item in items {
            if byStop[item.stopName] == nil { order.append(item.stopName) }
            byStop[item.stopName, default: []].append(item)
        }
        return order.map { StopSection(stopName: $0, items: sortedByArrival(byStop[$0] ?? [], arrivals: arrivals)) }
    }

    /// 更新收藏的到站時間。
    func refreshArrivals(favorites: [FavoriteItem], reminders: ReminderManager) async {
        let refs = favorites.map(\.ref)
        guard !refs.isEmpty else {
            lastUpdated = Date()
            return
        }
        do {
            let result = try await BusProviders.arrivals(for: refs)
            arrivals.merge(result) { _, new in new }
            arrivalsError = nil
            reminders.update(with: result)
        } catch where !error.isCancellation {
            arrivalsError = error.userMessage
        } catch {}
        lastUpdated = Date()
    }

    func runRefreshLoop(interval: Int, favorites: @escaping () -> [FavoriteItem], reminders: ReminderManager) async {
        while !Task.isCancelled {
            await refreshArrivals(favorites: favorites(), reminders: reminders)
            countdown = interval
            while countdown > 0 {
                try? await Task.sleep(nanoseconds: 1_000_000_000)
                if Task.isCancelled { return }
                countdown -= 1
            }
        }
    }
}
