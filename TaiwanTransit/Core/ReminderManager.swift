import Foundation
import Observation
import UserNotifications

/// 到站提醒：依預估到站時間排程本機通知，App 每次更新到站時間時重新排程。
@Observable
final class ReminderManager {
    struct Reminder: Hashable, Identifiable {
        var route: BusRoute
        var stopID: String
        var stopName: String
        var direction: Int
        var leadMinutes: Int
        var id: String { "\(route.id)#\(stopID)" }
    }

    private(set) var active: [String: Reminder] = [:]
    var lastMessage: String?

    func isActive(route: BusRoute, stopID: String) -> Bool {
        active["\(route.id)#\(stopID)"] != nil
    }

    func cancel(route: BusRoute, stopID: String) {
        let id = "\(route.id)#\(stopID)"
        active[id] = nil
        UNUserNotificationCenter.current().removePendingNotificationRequests(withIdentifiers: [id])
    }

    /// 設定提醒；回傳要顯示給使用者的訊息。
    @MainActor
    func set(route: BusRoute, stopID: String, stopName: String, direction: Int, leadMinutes: Int,
             current state: ArrivalState?) async -> String {
        let center = UNUserNotificationCenter.current()
        let granted = (try? await center.requestAuthorization(options: [.alert, .sound])) ?? false
        guard granted else { return "請到「設定」開啟本 App 的通知權限，才能使用到站提醒。" }
        let reminder = Reminder(route: route, stopID: stopID, stopName: stopName, direction: direction, leadMinutes: leadMinutes)
        active[reminder.id] = reminder
        guard let seconds = state?.secondsValue else {
            return "已設定提醒：公車目前尚未發車，發車後會依到站時間通知你（需保持 App 開啟）。"
        }
        schedule(reminder, etaSeconds: seconds)
        if seconds <= leadMinutes * 60 {
            return "公車即將到站！"
        }
        return "將在公車到站前約 \(leadMinutes) 分鐘通知你。"
    }

    /// 以最新到站時間重新排程。
    func update(with arrivals: [ArrivalKey: ArrivalState]) {
        for reminder in active.values {
            let key = ArrivalKey(routeProviderID: reminder.route.providerID, stopID: reminder.stopID)
            guard let seconds = arrivals[key]?.secondsValue else { continue }
            schedule(reminder, etaSeconds: seconds)
        }
    }

    private func schedule(_ r: Reminder, etaSeconds: Int) {
        let content = UNMutableNotificationContent()
        content.title = "\(r.route.name) 即將到站"
        let minutes = max(0, etaSeconds / 60)
        content.body = minutes <= r.leadMinutes
            ? "\(r.route.headsign(direction: r.direction))・\(r.stopName) 公車快到了，準備上車！"
            : "\(r.route.headsign(direction: r.direction))・\(r.stopName) 約 \(r.leadMinutes) 分鐘後到站"
        content.sound = .default
        let fireIn = max(1, TimeInterval(etaSeconds - r.leadMinutes * 60))
        let trigger = UNTimeIntervalNotificationTrigger(timeInterval: fireIn, repeats: false)
        let request = UNNotificationRequest(identifier: r.id, content: content, trigger: trigger)
        let center = UNUserNotificationCenter.current()
        center.removePendingNotificationRequests(withIdentifiers: [r.id])
        center.add(request)
        if fireIn <= 1 {
            // 已送出「即將到站」通知，提醒結束
            active[r.id] = nil
        }
    }
}
