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
