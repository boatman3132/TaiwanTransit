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
    var id: String { "\(lineID)-\(destination)" }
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
