import Foundation

enum ArrivalTone: Hashable, Sendable {
    /// 進站中（紅）
    case arriving
    /// 將到站（綠）
    case approaching
    /// 一般分鐘數（灰）
    case normal
    /// 未發車、末班駛離等（淡灰）
    case inactive
}

struct ArrivalDisplay: Hashable, Sendable {
    var text: String
    var unit: String?
    var tone: ArrivalTone
    /// 上面多一行小字，標明不是即時資料（「尚未發車」）
    var note: String? = nil
    /// 平常不一定會開的班次：外框畫成虛線
    var isUnsure = false
}

extension ScheduledArrival {
    /// 倒數幾分鐘到站。推算的時間沒有準到能說「進站中」，最少是 1 分
    func minutesLeft(now: Date) -> Int { max(1, Int(arrival.timeIntervalSince(now)) / 60) }
}

extension ArrivalState {
    /// 60 秒內顯示「進站中」，180 秒內顯示「將到站」。
    static let arrivingThreshold = 60
    static let approachingThreshold = 180

    var display: ArrivalDisplay { display(now: Date()) }

    /// `marksUnsure`：平常不一定會開的班次要不要標出來（路線頁與站牌頁才標，收藏與小工具維持「尚未發車」）
    func display(now: Date, marksUnsure: Bool = false) -> ArrivalDisplay {
        switch self {
        case .seconds(let s):
            if s < Self.arrivingThreshold { return ArrivalDisplay(text: "進站中", unit: nil, tone: .arriving) }
            if s < Self.approachingThreshold { return ArrivalDisplay(text: "將到站", unit: nil, tone: .approaching) }
            return ArrivalDisplay(text: "\(s / 60)", unit: "分", tone: .normal)
        case .notDeparted(let date):
            if let date, date > now {
                return ArrivalDisplay(text: Fmt.time(date), unit: nil, tone: .normal)
            }
            return ArrivalDisplay(text: "未發車", unit: nil, tone: .inactive)
        case .scheduled(let s):
            let isUnsure = marksUnsure && s.isUnsure
            return ArrivalDisplay(text: "預估\(s.minutesLeft(now: now))分", unit: nil, tone: .normal,
                                  note: isUnsure ? "不一定開" : "尚未發車", isUnsure: isUnsure)
        case .noStop:
            return ArrivalDisplay(text: "不停靠", unit: nil, tone: .inactive)
        case .lastBusPassed:
            return ArrivalDisplay(text: "末班駛離", unit: nil, tone: .inactive)
        case .notOperating:
            return ArrivalDisplay(text: "未營運", unit: nil, tone: .inactive)
        case .unknown:
            return ArrivalDisplay(text: "--", unit: nil, tone: .inactive)
        }
    }

    /// 排序用：越快到站越小。
    var sortValue: Int {
        switch self {
        case .seconds(let s): return s
        case .notDeparted(let date):
            if let date { return 100_000 + max(0, Int(date.timeIntervalSinceNow)) }
            return 200_000
        // 有預計到站時間，就和即時到站的車一起依時間排
        case .scheduled(let s): return max(0, Int(s.arrival.timeIntervalSinceNow))
        case .noStop: return 300_000
        case .lastBusPassed: return 400_000
        case .notOperating: return 500_000
        case .unknown: return 600_000
        }
    }

    var secondsValue: Int? {
        if case .seconds(let s) = self { return s }
        return nil
    }

    /// 還有車會來：有預估時間，或還沒發車
    var isRunning: Bool {
        switch self {
        case .seconds, .notDeparted, .scheduled: return true
        case .noStop, .lastBusPassed, .notOperating, .unknown: return false
        }
    }

    /// 依時刻表推算的班次（還沒發車）
    var scheduledValue: ScheduledArrival? {
        if case .scheduled(let s) = self { return s }
        return nil
    }

    /// 「17:20 發車」：還沒發車、推算得出來的班次，列在路線名稱旁邊；其他狀態回 nil
    func departureText(now: Date = Date()) -> String? {
        guard let s = scheduledValue, s.departure > now else { return nil }
        return "\(Fmt.time(s.departure)) 發車"
    }

    /// 給語音、無障礙與通知使用的完整描述。
    var spokenText: String { spokenText(now: Date()) }

    func spokenText(now: Date, marksUnsure: Bool = false) -> String {
        if let s = scheduledValue {
            return [departureText(now: now) ?? "尚未發車", "預估 \(s.minutesLeft(now: now)) 分鐘後到站",
                    marksUnsure && s.isUnsure ? "這班車平常不一定會開" : nil].compactMap { $0 }.joined(separator: "，")
        }
        let d = display(now: now)
        if let unit = d.unit { return "\(d.text) \(unit)鐘" }
        return d.text
    }
}
