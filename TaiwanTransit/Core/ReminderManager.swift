import Foundation
import Observation
import UserNotifications

/// 到站提醒：依預估到站時間排程本機通知，App 每次更新到站時間時重新排程。
///
/// 兩種模式：
/// - 單次：公車到站前 N 分鐘通知一次。
/// - 持續：公車進入 N 分鐘內後，每分鐘通知一次，直到進站。
@Observable
final class ReminderManager {
    struct Reminder: Hashable, Identifiable {
        var route: BusRoute
        var stopID: String
        var stopName: String
        var direction: Int
        var leadMinutes: Int
        /// N 分鐘內每分鐘持續提醒
        var continuous: Bool = false
        var id: String { "\(route.id)#\(stopID)" }
    }

    /// 持續提醒兩則通知之間至少間隔多久（避免每次更新到站時間都立刻再發一則）
    static let minGap: TimeInterval = 50

    private(set) var active: [String: Reminder] = [:]
    var lastMessage: String?
    /// 每個提醒目前排定的通知（識別碼 → 預計發送時間）
    private var planned: [String: [String: Date]] = [:]
    /// 每個提醒最近一則已送出通知的時間
    private var lastFired: [String: Date] = [:]

    func isActive(route: BusRoute, stopID: String) -> Bool {
        active["\(route.id)#\(stopID)"] != nil
    }

    func reminder(route: BusRoute, stopID: String) -> Reminder? {
        active["\(route.id)#\(stopID)"]
    }

    func cancel(route: BusRoute, stopID: String) {
        let id = "\(route.id)#\(stopID)"
        active[id] = nil
        clearPending(id)
        lastFired[id] = nil
    }

    /// 設定提醒；回傳要顯示給使用者的訊息。
    @MainActor
    func set(route: BusRoute, stopID: String, stopName: String, direction: Int, leadMinutes: Int,
             continuous: Bool = false, current state: ArrivalState?) async -> String {
        let center = UNUserNotificationCenter.current()
        let granted = (try? await center.requestAuthorization(options: [.alert, .sound])) ?? false
        guard granted else { return "請到「設定」開啟本 App 的通知權限，才能使用到站提醒。" }
        let reminder = Reminder(route: route, stopID: stopID, stopName: stopName, direction: direction,
                                leadMinutes: leadMinutes, continuous: continuous)
        clearPending(reminder.id)
        lastFired[reminder.id] = nil
        active[reminder.id] = reminder
        guard let seconds = state?.secondsValue else {
            return "已設定提醒：公車目前尚未發車，發車後會依到站時間通知你（需保持 App 開啟）。"
        }
        schedule(reminder, etaSeconds: seconds)
        if continuous {
            return seconds <= leadMinutes * 60
                ? "公車已在 \(leadMinutes) 分鐘內，進站前每分鐘提醒你。"
                : "公車進入 \(leadMinutes) 分鐘內後，每分鐘提醒你一次，直到進站。"
        }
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
        if r.continuous {
            scheduleContinuous(r, etaSeconds: etaSeconds)
        } else {
            scheduleOnce(r, etaSeconds: etaSeconds)
        }
    }

    private func scheduleOnce(_ r: Reminder, etaSeconds: Int) {
        let minutes = max(0, etaSeconds / 60)
        let body = minutes <= r.leadMinutes
            ? "\(r.route.headsign(direction: r.direction))・\(r.stopName) 公車快到了，準備上車！"
            : "\(r.route.headsign(direction: r.direction))・\(r.stopName) 約 \(r.leadMinutes) 分鐘後到站"
        let fireIn = max(1, TimeInterval(etaSeconds - r.leadMinutes * 60))
        clearPending(r.id)
        add(id: r.id, notificationID: r.id, title: "\(r.route.name) 即將到站", body: body, fireIn: fireIn)
        if fireIn <= 1 {
            // 已送出「即將到站」通知，提醒結束
            active[r.id] = nil
            planned[r.id] = nil
        }
    }

    /// 進入 N 分鐘內後，每個整分鐘點（剩 k 分鐘，k = N…1）各發一則；
    /// 已經在 N 分鐘內時，先立即發一則目前剩餘時間。
    private func scheduleContinuous(_ r: Reminder, etaSeconds: Int) {
        let now = Date()
        // 先前排定、時間已過的通知視為已送出
        if let past = planned[r.id]?.values.filter({ $0 <= now }).max() {
            lastFired[r.id] = max(lastFired[r.id] ?? .distantPast, past)
        }
        clearPending(r.id)

        var fires: [(fireIn: TimeInterval, minutesLeft: Int)] = []
        if etaSeconds <= r.leadMinutes * 60 {
            fires.append((1, max(0, etaSeconds / 60)))
        }
        for k in stride(from: r.leadMinutes, through: 1, by: -1) {
            let fireIn = TimeInterval(etaSeconds - k * 60)
            if fireIn > 1 { fires.append((fireIn, k)) }
        }

        // 與上一則（或彼此）間隔太近的略過
        var last = lastFired[r.id]
        var plan: [String: Date] = [:]
        for fire in fires {
            let date = now.addingTimeInterval(fire.fireIn)
            if let last, date.timeIntervalSince(last) < Self.minGap { continue }
            let notificationID = "\(r.id)#\(fire.minutesLeft)"
            let body = fire.minutesLeft <= 0
                ? "\(r.route.headsign(direction: r.direction))・\(r.stopName) 公車即將進站，準備上車！"
                : "\(r.route.headsign(direction: r.direction))・\(r.stopName) 約 \(fire.minutesLeft) 分鐘後進站"
            add(id: r.id, notificationID: notificationID, title: "\(r.route.name) 即將進站", body: body, fireIn: fire.fireIn)
            plan[notificationID] = date
            last = date
        }
        planned[r.id] = plan

        if etaSeconds < 60 {
            // 已到最後一分鐘：這則送出後提醒結束
            active[r.id] = nil
            planned[r.id] = nil
            lastFired[r.id] = nil
        }
    }

    private func add(id: String, notificationID: String, title: String, body: String, fireIn: TimeInterval) {
        let content = UNMutableNotificationContent()
        content.title = title
        content.body = body
        content.sound = .default
        content.threadIdentifier = id
        let trigger = UNTimeIntervalNotificationTrigger(timeInterval: max(1, fireIn), repeats: false)
        UNUserNotificationCenter.current().add(UNNotificationRequest(identifier: notificationID, content: content, trigger: trigger))
    }

    /// 移除這個提醒所有尚未送出的通知（單次與持續模式的識別碼都清掉）。
    private func clearPending(_ id: String) {
        var ids = [id]
        ids += (0...AppSettings.reminderMinuteRange.upperBound).map { "\(id)#\($0)" }
        ids += planned[id]?.keys.map { $0 } ?? []
        UNUserNotificationCenter.current().removePendingNotificationRequests(withIdentifiers: ids)
        planned[id] = nil
    }
}
