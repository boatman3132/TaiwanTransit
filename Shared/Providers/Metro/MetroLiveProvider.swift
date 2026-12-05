import Foundation

struct MetroFare: Hashable, Identifiable, Sendable {
    var label: String
    var price: Int
    var id: String { label }
}

struct MetroArrival: Hashable, Identifiable, Sendable {
    var lineID: String
    var destination: String
    var minutes: Int?
    /// true：即時進站資料；false：依車站時刻表推算
    var isLive = true
    /// 車種（機場捷運：普通車／直達車）；時刻表沒有分車種時為 nil
    var trainType: MetroTrainType? = nil
    /// 時刻表上的開車時間（有車種的路線直接顯示時間）
    var departure: Date? = nil
    var id: String { "\(lineID)-\(destination)-\(trainType?.rawValue ?? 0)" }
}

/// 機場捷運車種（TDX TrainType：1 普通車、2 直達車）
enum MetroTrainType: Int, Hashable, Sendable {
    case commuter = 1
    case express = 2

    var title: String {
        switch self {
        case .commuter: return "普通車"
        case .express: return "直達車"
        }
    }
}

enum TDXMetroRaw {
    struct ODFare: Decodable {
        var OriginStationID: String?
        var DestinationStationID: String?
        var Fares: [Fare]?
        var TravelTime: Int?
    }
    struct Fare: Decodable {
        var TicketType: FlexString?
        var FareClass: FlexString?
        var Price: Int?
    }
    struct LiveBoard: Decodable {
        var LineID: String?
        var LineNo: String?
        var StationID: String?
        var TripHeadSign: String?
        var DestinationStationName: TDXRaw.Name?
        var EstimateTime: Int?
    }
    /// 車站時刻表（每個目的地、每種營運日一筆）
    struct StationTimeTable: Decodable {
        var LineID: String?
        var StationID: String?
        var Direction: FlexString?
        var DestinationStationName: TDXRaw.Name?
        var Timetables: [StationTime]?
        var ServiceDay: ServiceDay?
    }
    struct StationTime: Decodable {
        var ArrivalTime: String?
        var DepartureTime: String?
        var TrainType: FlexString?
    }
    struct ServiceDay: Decodable {
        var Monday: FlexString?
        var Tuesday: FlexString?
        var Wednesday: FlexString?
        var Thursday: FlexString?
        var Friday: FlexString?
        var Saturday: FlexString?
        var Sunday: FlexString?

        /// weekday：1 = 星期日 … 7 = 星期六（同 Calendar）
        func runs(onWeekday weekday: Int) -> Bool {
            let flag = [Sunday, Monday, Tuesday, Wednesday, Thursday, Friday, Saturday][(weekday - 1) % 7]
            guard let v = flag?.value.lowercased() else { return true }
            return v == "1" || v == "true"
        }
    }
}

/// 捷運票價、進站動態（TDX，需金鑰）。
enum MetroLiveService {
    /// 兩站的票價明細。合併路網中起訖站可能分屬不同營運單位（例如台北車站同時是臺北捷運與機捷站），
    /// 先找起訖站共同的營運單位；沒有共同營運單位時回傳 nil（需分段購票）。
    static func fares(from: MetroStation, to: MetroStation, system: MetroSystem) async throws -> (fares: [MetroFare], travelMinutes: Int?)? {
        guard let pair = commonOperatorPair(from: from, to: to, system: system) else { return nil }
        let filter = "OriginStationID eq \(TDXClient.literal(pair.from.code)) and DestinationStationID eq \(TDXClient.literal(pair.to.code))"
        let raw: [TDXMetroRaw.ODFare] = try await TDXClient.shared.get("basic/v2/Rail/Metro/ODFare/\(pair.from.tdxOperator)", query: ["$filter": filter])
        return (mapFares(raw), raw.first?.TravelTime)
    }

    static func commonOperatorPair(from: MetroStation, to: MetroStation, system: MetroSystem) -> (from: MetroStation, to: MetroStation)? {
        let origins = system.stations(named: from.name)
        let targets = system.stations(named: to.name)
        for o in origins {
            if let t = targets.first(where: { $0.tdxOperator == o.tdxOperator }) { return (o, t) }
        }
        return nil
    }

    /// 起點站所屬的每個營運單位各一個站碼（例如台北車站：TRTC 的 BL12、TYMC 的 A1）。
    static func originsByOperator(_ origin: MetroStation, system: MetroSystem) -> [MetroStation] {
        var seen = Set<String>()
        return system.stations(named: origin.name).filter { seen.insert($0.tdxOperator).inserted }
    }

    /// 從某站出發到所有車站的票價與旅行時間（站名 → 值），起點跨營運單位時分別查詢後合併。
    static func odFromOrigin(_ origin: MetroStation, system: MetroSystem) async throws -> (fares: [String: Int], minutes: [String: Int]) {
        var fares: [String: Int] = [:]
        var minutes: [String: Int] = [:]
        var firstError: Error?
        for o in originsByOperator(origin, system: system) {
            do {
                let raw: [TDXMetroRaw.ODFare] = try await TDXClient.shared.get(
                    "basic/v2/Rail/Metro/ODFare/\(o.tdxOperator)",
                    query: ["$filter": "OriginStationID eq \(TDXClient.literal(o.code))"])
                let part = mapOrigin(raw, system: system, operator: o.tdxOperator)
                fares.merge(part.fares) { min($0, $1) }
                minutes.merge(part.minutes) { min($0, $1) }
            } catch {
                firstError = firstError ?? error
            }
        }
        if fares.isEmpty && minutes.isEmpty, let firstError { throw firstError }
        return (fares, minutes)
    }

    static func mapOrigin(_ raw: [TDXMetroRaw.ODFare], system: MetroSystem, operator op: String) -> (fares: [String: Int], minutes: [String: Int]) {
        var fares: [String: Int] = [:]
        var minutes: [String: Int] = [:]
        for od in raw {
            guard let code = od.DestinationStationID,
                  let station = system.stations.first(where: { $0.code == code && $0.tdxOperator == op })
                    ?? system.stations.first(where: { $0.code == code }) else { continue }
            if let price = preferredPrice(od.Fares) {
                fares[station.name] = min(fares[station.name] ?? .max, price)
            }
            if let t = od.TravelTime, t > 0 {
                minutes[station.name] = min(minutes[station.name] ?? .max, t)
            }
        }
        return (fares, minutes)
    }

    /// 成人單程票優先，其次成人最低價，再其次任何最低價。
    static func preferredPrice(_ fares: [TDXMetroRaw.Fare]?) -> Int? {
        let all = fares ?? []
        let adult = all.filter { ($0.FareClass?.value ?? "1") == "1" }
        return adult.first(where: { $0.TicketType?.value == "1" })?.Price
            ?? adult.compactMap(\.Price).min()
            ?? all.compactMap(\.Price).min()
    }

    static func mapFares(_ raw: [TDXMetroRaw.ODFare]) -> [MetroFare] {
        var result: [MetroFare] = []
        for f in raw.first?.Fares ?? [] {
            guard let price = f.Price else { continue }
            let ticket: String
            switch f.TicketType?.value ?? "" {
            case "1": ticket = "單程票"
            case "2": ticket = "來回票"
            case "3": ticket = "電子票證"
            case "4": ticket = "回數票"
            case "5": ticket = "定期票"
            default: ticket = "票卡"
            }
            let who: String
            switch f.FareClass?.value ?? "" {
            case "1": who = "成人"
            case "2": who = "學生"
            case "3": who = "孩童"
            case "4": who = "敬老"
            case "5": who = "愛心"
            case "6": who = "愛心孩童"
            case "7": who = "愛心優待"
            case "8": who = "軍警"
            case "9": who = "其他"
            case "10": who = "臺北市兒童"
            default: who = "一般"
            }
            let label = "\(ticket)・\(who)"
            if !result.contains(where: { $0.label == label }) { result.append(MetroFare(label: label, price: price)) }
        }
        return result
    }

    /// 車站看板：每個目的地下一班車還有幾分鐘。
    /// 即時進站資料通常只有最快進站的那班，其他目的地用車站時刻表推算補上。
    static func stationBoard(at station: MetroStation, system: MetroSystem, now: Date = Date()) async throws -> [MetroArrival] {
        async let live = liveBoard(at: station, system: system)
        async let scheduled = timetableBoard(at: station, system: system, now: now)
        let liveResult = try? await live
        let scheduledResult = try? await scheduled
        if liveResult == nil && scheduledResult == nil {
            // 兩個都失敗：拋出即時資料的錯誤給畫面顯示
            return try await liveBoard(at: station, system: system)
        }
        return merge(live: liveResult ?? [], scheduled: scheduledResult ?? [])
    }

    /// 同一目的地以即時資料為準；時刻表補上即時資料沒有的目的地。依分鐘數排序。
    /// 有分車種的時刻表（機場捷運）例外：時刻表有車種與開車時間，以時刻表為準。
    static func merge(live: [MetroArrival], scheduled: [MetroArrival]) -> [MetroArrival] {
        func key(_ name: String) -> String {
            var n = name.trimmingCharacters(in: .whitespaces)
            if n.hasSuffix("站") { n.removeLast() }
            return n
        }
        var result: [MetroArrival] = []
        var seen = Set<String>()
        let typed = scheduled.filter { $0.trainType != nil }
        for a in typed { seen.insert(key(a.destination)); result.append(a) }
        for a in live where seen.insert(key(a.destination)).inserted { result.append(a) }
        for a in scheduled where a.trainType == nil && seen.insert(key(a.destination)).inserted { result.append(a) }
        return result.sorted { ($0.minutes ?? 999) < ($1.minutes ?? 999) }
    }

    private static func timetableBoard(at station: MetroStation, system: MetroSystem, now: Date) async throws -> [MetroArrival] {
        let byOperator = Dictionary(grouping: system.stations(named: station.name), by: \.tdxOperator)
        var raw: [TDXMetroRaw.StationTimeTable] = []
        var firstError: Error?
        for (op, codes) in byOperator.sorted(by: { $0.key < $1.key }) {
            let filter = codes.map { "StationID eq \(TDXClient.literal($0.code))" }.joined(separator: " or ")
            do {
                raw += try await TDXClient.shared.get("basic/v2/Rail/Metro/StationTimeTable/\(op)", query: ["$filter": filter])
            } catch {
                firstError = firstError ?? error
            }
        }
        if raw.isEmpty, let firstError { throw firstError }
        return nextDepartures(raw, now: now)
    }

    /// 營運日從凌晨 4 點起算（00:30 的末班車算前一天）
    static let serviceDayStartHour = 4

    /// 依車站時刻表算每個目的地下一班車還有幾分鐘（今天已收班的目的地不列出）。
    static func nextDepartures(_ raw: [TDXMetroRaw.StationTimeTable], now: Date) -> [MetroArrival] {
        var calendar = Calendar(identifier: .gregorian)
        calendar.timeZone = TimeZone(identifier: "Asia/Taipei")!
        let parts = calendar.dateComponents([.hour, .minute, .weekday], from: now)
        var nowMinutes = (parts.hour ?? 0) * 60 + (parts.minute ?? 0)
        var weekday = parts.weekday ?? 1
        if (parts.hour ?? 0) < serviceDayStartHour {
            nowMinutes += 24 * 60
            weekday = weekday == 1 ? 7 : weekday - 1
        }

        // 開車時間 = 現在這一分鐘 + 相差分鐘數
        let minuteStart = calendar.dateInterval(of: .minute, for: now)?.start ?? now

        var best: [String: MetroArrival] = [:]
        for table in raw where table.ServiceDay?.runs(onWeekday: weekday) ?? true {
            guard let dest = table.DestinationStationName?.zh, !dest.isEmpty else { continue }
            // 每個車種各取下一班（沒有分車種的路線只會有一組）
            var nextByType: [Int: Int] = [:]
            for t in table.Timetables ?? [] {
                guard let m = minutesOfDay(t.DepartureTime ?? t.ArrivalTime), m >= nowMinutes else { continue }
                let type = t.TrainType?.int ?? 0
                nextByType[type] = min(nextByType[type] ?? .max, m)
            }
            for (type, next) in nextByType {
                let wait = next - nowMinutes
                let arrival = MetroArrival(lineID: table.LineID ?? "", destination: dest, minutes: wait, isLive: false,
                                           trainType: MetroTrainType(rawValue: type),
                                           departure: minuteStart.addingTimeInterval(TimeInterval(wait * 60)))
                if (best[arrival.id]?.minutes ?? .max) > wait { best[arrival.id] = arrival }
            }
        }
        return best.values.sorted { ($0.minutes ?? 999) < ($1.minutes ?? 999) }
    }

    /// 「HH:mm」→ 營運日內的分鐘數（凌晨 4 點前算到前一天的 24 點之後）
    static func minutesOfDay(_ text: String?) -> Int? {
        guard let text else { return nil }
        let p = text.split(separator: ":").compactMap { Int($0) }
        guard p.count >= 2 else { return nil }
        let m = p[0] * 60 + p[1]
        return p[0] < serviceDayStartHour ? m + 24 * 60 : m
    }

    /// 進站動態；轉乘站跨營運單位時分別查詢後合併。
    static func liveBoard(at station: MetroStation, system: MetroSystem) async throws -> [MetroArrival] {
        let byOperator = Dictionary(grouping: system.stations(named: station.name), by: \.tdxOperator)
        var result: [MetroArrival] = []
        var firstError: Error?
        for (op, codes) in byOperator.sorted(by: { $0.key < $1.key }) {
            let filter = codes.map { "StationID eq \(TDXClient.literal($0.code))" }.joined(separator: " or ")
            do {
                let raw: [TDXMetroRaw.LiveBoard] = try await TDXClient.shared.get("basic/v2/Rail/Metro/LiveBoard/\(op)", query: ["$filter": filter])
                result += raw.map {
                    MetroArrival(lineID: $0.LineID ?? $0.LineNo ?? "",
                                 destination: $0.DestinationStationName?.zh ?? $0.TripHeadSign ?? "",
                                 minutes: $0.EstimateTime)
                }
            } catch {
                firstError = firstError ?? error
            }
        }
        if result.isEmpty, let firstError { throw firstError }
        return result.sorted { ($0.minutes ?? 999) < ($1.minutes ?? 999) }
    }
}
