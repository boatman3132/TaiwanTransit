import Foundation

/// 點選一站後：下一班抵達這站的公車，接著到後面各站還要多久。
///
/// 官方資料每一站只給「最快到站的那一班」的時間。從點選的站往後看，同一班車的時間會一站比一站久；
/// 遇到前面還有另一班車時，後面的站顯示的就變成那一班，時間會突然變短。這裡把它接回同一班車：
/// - 兩站之間沒有別的車：用兩站官方時間的差（等於官方對這一班的預估）
/// - 中間換成前一班車：那一小段用距離推算，之後繼續用官方時間的差（前一班車開這段路要多久，這一班也差不多）
struct BusTripForecast: Equatable {
    var originStopID: String
    /// 這一班的車牌（還沒發車或查不到時為 nil）
    var plate: String?
    /// 還沒發車，依時刻表推算
    var isScheduled: Bool
    /// 這一班平常不一定會開
    var isUnsure = false
    /// 站牌 ID → 幾秒後到（點選的站與後面各站）
    var seconds: [String: Int]

    /// 沒有足夠資料時假設的平均速度（公尺／秒，約 16 km/h，含停站）
    static let defaultSpeed = 4.5
    /// 兩站的官方時間差換算成速度超過這個值（公尺／秒，約 90 km/h），表示不是同一班車
    static let maxSpeed = 25.0

    /// 一站的資料：離現在幾秒到站（沒有車時為 nil）
    private static func seconds(_ state: ArrivalState?, now: Date) -> Int? {
        switch state {
        case .seconds(let s): return max(s, 0)
        case .scheduled(let s): return max(Int(s.arrival.timeIntervalSince(now)), 0)
        case .notDeparted(let date): return date.flatMap { $0 > now ? Int($0.timeIntervalSince(now)) : nil }
        default: return nil
        }
    }

    /// `stops` 依行駛順序；`vehicles` 是這個方向上的公車。這一站沒有車會來時回 nil
    init?(stops: [BusStop], originStopID: String, arrivals: [String: ArrivalState], vehicles: [BusVehicle], now: Date = Date()) {
        guard let origin = stops.firstIndex(where: { $0.id == originStopID }),
              let first = Self.seconds(arrivals[originStopID], now: now) else { return nil }
        self.originStopID = originStopID
        if case .seconds = arrivals[originStopID] { isScheduled = false } else { isScheduled = true }
        isUnsure = arrivals[originStopID]?.scheduledValue?.isUnsure ?? false

        let eta = stops.map { Self.seconds(arrivals[$0.id], now: now) }
        let index = Dictionary(stops.enumerated().map { ($0.element.id, $0.offset) }, uniquingKeysWith: { a, _ in a })
        let buses = vehicles.compactMap { bus in bus.stopID.flatMap { index[$0] }.map { (bus: bus, index: $0) } }
        // 快到了的車已經列在這一站；還很久才到的話，列在這一站的是剛離開的前一班
        let next = buses.filter { $0.index < origin || ($0.index == origin && first < 90) }.max { $0.index < $1.index }
        plate = isScheduled ? nil : next?.bus.plate
        /// 剛離開這些站的是前面的另一班車
        let occupied = Set(buses.filter { $0.bus.plate != next?.bus.plate && $0.index >= origin }.map(\.index))

        func distance(_ a: Int, _ b: Int) -> Double {
            guard stops[a].location.isValid, stops[b].location.isValid else { return 400 }
            // 直線距離比實際路線短一點
            return stops[a].location.distance(to: stops[b].location) * 1.2
        }
        /// 兩站官方時間的差，是同一班車時才有
        func official(_ a: Int, _ b: Int) -> Int? {
            guard let x = eta[a], let y = eta[b], !(a..<b).contains(where: occupied.contains) else { return nil }
            let delta = y - x
            guard delta >= 0 else { return delta > -20 ? 0 : nil }
            return distance(a, b) / Double(max(delta, 1)) <= Self.maxSpeed || delta == 0 && distance(a, b) < 300 ? delta : nil
        }

        // 這條路線目前的平均速度：有官方時間差的路段加起來算
        var metres = 0.0, time = 0.0
        for i in stops.indices.dropLast() {
            guard let d = official(i, i + 1), d > 0 else { continue }
            metres += distance(i, i + 1)
            time += Double(d)
        }
        let speed = time >= 120 ? min(max(metres / time, 2), 20) : Self.defaultSpeed

        var result = [originStopID: first]
        var total = Double(first)
        var known = origin      // 上一個有官方時間的站
        var totalAtKnown = total
        for i in stops.indices.dropFirst(origin + 1) {
            if let delta = official(known, i) {
                total = max(totalAtKnown + Double(delta), total)
            } else {
                total += distance(i - 1, i) / speed
            }
            if eta[i] != nil {
                known = i
                totalAtKnown = total
            }
            if result[stops[i].id] == nil { result[stops[i].id] = Int(total.rounded()) }
        }
        seconds = result
    }

    /// 「5 分」；不到一分鐘寫「進站中」
    static func text(seconds: Int) -> String {
        seconds < ArrivalState.arrivingThreshold ? "進站中" : "\(seconds / 60) 分"
    }

    /// 地圖上方框裡的兩行字
    static func badgeValue(seconds: Int) -> MetroBadgeContent.Value {
        seconds < ArrivalState.arrivingThreshold ? .init(top: "進", bottom: "站") : .init(top: "\(seconds / 60)", bottom: "分")
    }
}
