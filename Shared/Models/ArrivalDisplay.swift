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
}

extension ArrivalState {
    /// 60 秒內顯示「進站中」，180 秒內顯示「將到站」。
    static let arrivingThreshold = 60
    static let approachingThreshold = 180

    var display: ArrivalDisplay {
        switch self {
        case .seconds(let s):
            if s < Self.arrivingThreshold { return ArrivalDisplay(text: "進站中", unit: nil, tone: .arriving) }
            if s < Self.approachingThreshold { return ArrivalDisplay(text: "將到站", unit: nil, tone: .approaching) }
            return ArrivalDisplay(text: "\(s / 60)", unit: "分", tone: .normal)
        case .notDeparted(let date):
            if let date, date > Date() {
                return ArrivalDisplay(text: Fmt.time(date), unit: nil, tone: .normal)
            }
            return ArrivalDisplay(text: "未發車", unit: nil, tone: .inactive)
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

    /// 給語音、無障礙與通知使用的完整描述。
    var spokenText: String {
        let d = display
        if let unit = d.unit { return "\(d.text) \(unit)鐘" }
        return d.text
    }
}
