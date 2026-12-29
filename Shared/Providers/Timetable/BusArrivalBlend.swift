import Foundation

// 混合預估：官方預估和「最近一台還沒到的車，照歷史行車時間還要多久」加權平均，比單看官方準。
//
// 數值用 tools/bus-collector 收集的進出站紀錄校準：2026-12-15、16 定權重，12-22～27 驗證。
// 誤差 1 分鐘內的比例（平日）：1–5 分 61% → 72%，5–15 分 42% → 47%；15 分以上幾乎沒差。

/// 一台車最後回報的進站或離站（公車動態的進出站檔）
struct BusAtStop: Hashable, Sendable {
    /// 站牌代碼（開放資料的 StopID）
    var stopID: Int
    /// 進站或離站的時間
    var time: Date
    /// true＝在站上（`time` 是進站時間）；false＝已離站（`time` 是離站時間）
    var isAtStop: Bool
}

extension BusTimetable {
    /// 這麼久沒有新的進出站回報，就不拿這台車推算
    static let reportLimit: TimeInterval = 20 * 60
    /// 平均停站多久。各段行車時間是進站到進站，只知道離站時間時要扣掉
    static let dwell: TimeInterval = 35
    /// 官方預估在這個範圍內才混合：快到了看官方的，太久以後的兩邊都不準
    static let blendRange = 60...3600
    /// 官方預估幾秒 → 我們推算的占多少（中間的值用內插）
    static let blendWeights: [(seconds: Double, weight: Double)] = [(180, 0.6), (300, 0.55), (600, 0.5), (1200, 0.5), (1800, 0.45), (3600, 0.35)]

    /// 每一站：最近一台還沒到這站的車，照歷史行車時間還要幾秒。同方向前面沒有車的站沒有值。
    func rideTimes(buses: [BusAtStop], now: Date, calendar: ServiceCalendar) -> [Int: TimeInterval] {
        var latest: [Int: BusAtStop] = [:]
        for bus in buses where now.timeIntervalSince(bus.time) < Self.reportLimit {
            if let other = latest[bus.stopID], other.time >= bus.time { continue }
            latest[bus.stopID] = bus
        }
        guard !latest.isEmpty else { return [:] }
        let pace = calendar.pace(at: now)
        var result: [Int: TimeInterval] = [:]
        for d in stops.indices {
            /// 最近一台車幾點到（目前看的這一站）
            var arrival: Date?
            for (i, stop) in stops[d].enumerated() {
                if i > 0, let previous = arrival {
                    arrival = previous.addingTimeInterval(Double(segments[d][i - 1]) * pace)
                }
                if let arrival { result[stop] = max(arrival.timeIntervalSince(now), 0) }
                // 還停在起站的車不知道幾點開，不能推算
                if let bus = latest[stop], !(i == 0 && bus.isAtStop) {
                    arrival = bus.isAtStop || i == 0 ? bus.time : bus.time.addingTimeInterval(-Self.dwell)
                }
            }
        }
        return result
    }

    /// 官方預估 `official` 秒、我們推算 `ride` 秒 → 混合後的秒數
    static func blend(official: Int, ride: TimeInterval) -> Int {
        let seconds = Double(official)
        // 差太多通常不是同一台車（官方還沒算到，或那台車不會開到這站）：照官方的
        guard blendRange.contains(official), abs(ride - seconds) <= 180 + 0.25 * seconds else { return official }
        var weight = blendWeights[0].weight
        for (a, b) in zip(blendWeights, blendWeights.dropFirst()) where seconds > a.seconds {
            weight = a.weight + (b.weight - a.weight) * min((seconds - a.seconds) / (b.seconds - a.seconds), 1)
        }
        return Int((seconds + (ride - seconds) * weight).rounded())
    }
}

extension BusTimetableStore {
    /// 路線頁用：把官方預估換成混合預估。沒有時刻表的路線（雙北以外）、沒有進出站時間的車（TDX）、
    /// 前面沒有車的站都維持官方的。
    /// - Parameters:
    ///   - arrivals: 站牌 ID → 官方到站狀態
    ///   - vehicles: 這條路線的公車，`stopID` 要是車機回報的那一站（還沒換掉略過的站）
    func blend(_ arrivals: [String: ArrivalState], vehicles: [BusVehicle], route: BusRoute, now: Date = Date()) -> [String: ArrivalState] {
        // TDX 的代碼有縣市前綴（TPE16111），臺北市開放資料沒有
        let prefix = route.source == .tdx ? String(route.providerID.prefix(3)) : ""
        func number(_ id: String) -> Int? { id.hasPrefix(prefix) ? Int(id.dropFirst(prefix.count)) : nil }
        let buses = vehicles.compactMap { bus -> BusAtStop? in
            guard let time = bus.stopTime, let stop = bus.stopID.flatMap(number) else { return nil }
            return BusAtStop(stopID: stop, time: time, isAtStop: bus.isAtStop)
        }
        guard !buses.isEmpty, let timetable = timetable(uid: prefix.isEmpty ? "TPE\(route.providerID)" : route.providerID) else { return arrivals }
        let rides = timetable.rideTimes(buses: buses, now: now, calendar: calendar)
        var result = arrivals
        for (id, state) in arrivals {
            guard let official = state.secondsValue, let ride = number(id).flatMap({ rides[$0] }) else { continue }
            result[id] = .seconds(BusTimetable.blend(official: official, ride: ride))
        }
        return result
    }
}
