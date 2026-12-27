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
    /// 預計進站時刻（北捷 API 精確到秒，畫面每秒倒數）；TDX 只有分鐘數時為 nil
    var arrival: Date? = nil
    /// 北捷車次號（文湖線沒有）
    var trainNumber: String? = nil
    /// 各車廂擁擠度（1 舒適、2 正常、3 略擠、4 擁擠，依 1 號車起排）；沒有資料時為 nil
    var cars: [Int]? = nil
    var id: String { "\(lineID)-\(destination)-\(trainType?.rawValue ?? 0)" }

    /// 距離進站還有幾秒（有精確時刻用時刻，否則用分鐘數）；沒有資料時為 nil
    func secondsUntilArrival(from now: Date) -> TimeInterval? {
        if let arrival { return arrival.timeIntervalSince(now) }
        return minutes.map { TimeInterval($0 * 60) }
    }

    /// 比另一班早到（同樣以現在為基準；精確時刻優先）
    func isSooner(than other: MetroArrival, now: Date = Date()) -> Bool {
        (secondsUntilArrival(from: now) ?? .infinity) < (other.secondsUntilArrival(from: now) ?? .infinity)
    }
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
        var RouteID: String?
        var LineID: String?
        var StationID: String?
        var Direction: FlexString?
        /// TDX 的欄位名稱就是這樣拼（Staion）
        var DestinationStaionID: String?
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

/// 捷運票價、進站動態。臺北捷運的進站動態與旅程時間用北捷 API；票價、時刻表與其他營運單位用 TDX（需金鑰）。
enum MetroLiveService {
    /// 兩站的票價明細。合併路網中起訖站可能分屬不同營運單位（例如台北車站同時是臺北捷運與機捷站），
    /// 先找起訖站共同的營運單位；沒有共同營運單位時回傳 nil（需分段購票）。
    static func fares(from: MetroStation, to: MetroStation, system: MetroSystem) async throws -> (fares: [MetroFare], travelMinutes: Int?)? {
        guard let pair = commonOperatorPair(from: from, to: to, system: system) else { return nil }
        let filter = "OriginStationID eq \(TDXClient.literal(pair.from.code)) and DestinationStationID eq \(TDXClient.literal(pair.to.code))"
        let raw: [TDXMetroRaw.ODFare] = try await TDXClient.shared.get("basic/v2/Rail/Metro/ODFare/\(pair.from.tdxOperator)", query: ["$filter": filter])
        // 官方時間只算到同一營運單位的車站；起訖站在另一個台北車站時加上走過去的時間
        let walk = walkMinutes(from: from, boarding: pair.from, alighting: pair.to, to: to, system: system)
        return (mapFares(raw), walk.flatMap { walk in raw.first?.TravelTime.map { $0 + walk } })
    }

    /// 官方時間以外要加的走路時間；從 `from` 走去另一個台北車站上車不是最快的走法時，官方時間不適用，回傳 nil
    static func walkMinutes(from: MetroStation, boarding: MetroStation, alighting: MetroStation, to: MetroStation, system: MetroSystem) -> Int? {
        let before = MetroTiming.walkMinutes(from: from, to: boarding)
        if before > 0, MetroRouter.journey(in: system, from: from, to: to)?.startsWithWalk != true { return nil }
        return before + MetroTiming.walkMinutes(from: alighting, to: to)
    }

    static func commonOperatorPair(from: MetroStation, to: MetroStation, system: MetroSystem) -> (from: MetroStation, to: MetroStation)? {
        // 先用所選的那個台北車站（機捷或北捷），再用另一個
        func sorted(_ station: MetroStation) -> [MetroStation] {
            let all = system.stations(named: station.name)
            return all.filter { $0.placeName == station.placeName } + all.filter { $0.placeName != station.placeName }
        }
        let origins = sorted(from)
        let targets = sorted(to)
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

    /// 從某站出發到所有車站的票價（站名 → 元）與官方旅行時間（站 ID → 分鐘），起點跨營運單位時分別查詢後合併。
    /// 起點是另一個台北車站（機捷／北捷）時，時間加上走過去的時間。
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
                let walk = MetroTiming.walkMinutes(from: origin, to: o)
                for (name, value) in part.minutes {
                    let named = system.stations(named: name)
                    let own = named.filter { $0.tdxOperator == o.tdxOperator }
                    for station in own.isEmpty ? named : own {
                        minutes[station.id] = min(minutes[station.id] ?? .max, value + walk)
                    }
                }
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
    /// 即時進站資料通常只有最快進站的那班，其他目的地用車站時刻表（TDX，有金鑰時）推算補上。
    static func stationBoard(at station: MetroStation, system: MetroSystem, now: Date = Date()) async throws -> [MetroArrival] {
        async let live = liveBoard(at: station, system: system)
        async let scheduled = timetableBoard(at: station, system: system, now: now)
        let liveResult = try? await live
        let scheduledResult = TDXCredentialsStore.hasCredentials ? try? await scheduled : nil
        if liveResult == nil && scheduledResult == nil {
            // 兩個都失敗：拋出即時資料的錯誤給畫面顯示
            return try await liveBoard(at: station, system: system)
        }
        return merge(live: liveResult ?? [], scheduled: scheduledResult ?? [])
    }

    /// 這站有北捷 API 涵蓋的路線，而且北捷 API 帳密已設定。
    static func usesTRTCAPI(at station: MetroStation, system: MetroSystem) -> Bool {
        TRTCClient.shared.isConfigured && isCoveredByTRTC(station, system: system)
    }

    /// 這站有北捷 API 涵蓋的路線。臺中、高雄也有綠線、紅線、橘線（連站碼都有相同的），所以要先看是哪個路網。
    static func isCoveredByTRTC(_ station: MetroStation, system: MetroSystem) -> Bool {
        system.id == trtcSystemID && system.lines(serving: station).contains { trtcLiveLineIDs.contains($0.id) }
    }

    /// 臺北捷運的路網（與機捷合併後也是這個 ID）
    static let trtcSystemID = "TRTC"

    /// 北捷 API 列車到站資訊涵蓋的路線（含新北捷運營運的環狀線；不含輕軌、三鶯線、貓纜）
    static let trtcLiveLineIDs: Set<String> = ["BR", "R", "G", "O", "BL", "Y"]

    /// 站碼是否在北捷 API 涵蓋的路線上
    static func isTRTCLive(_ station: MetroStation, system: MetroSystem) -> Bool {
        system.id == trtcSystemID
            && system.lines.contains { trtcLiveLineIDs.contains($0.id) && $0.branches.contains { $0.contains(station.id) } }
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
        return result.sorted { $0.isSooner(than: $1) }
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
    /// 北捷 API 涵蓋的路線（北捷各線與環狀線）用列車到站資訊，其他路線（機捷、輕軌、三鶯線）照舊用 TDX。
    static func liveBoard(at station: MetroStation, system: MetroSystem) async throws -> [MetroArrival] {
        let trtc = usesTRTCAPI(at: station, system: system)
        let tdxCodes = system.stations(named: station.name).filter { !trtc || !isTRTCLive($0, system: system) }
        let byOperator = Dictionary(grouping: tdxCodes, by: \.tdxOperator)
        var result: [MetroArrival] = []
        var firstError: Error?
        if trtc {
            do {
                async let crowdingResult = TRTCClient.shared.crowdingInfo()
                let snapshot = try await TRTCClient.shared.trackInfo()
                var arrivals = trtcArrivals(snapshot.tracks, at: station, system: system, fetchedAt: snapshot.fetchedAt)
                // 擁擠度抓不到不影響進站動態
                if let crowding = try? await crowdingResult {
                    arrivals = attachCrowding(arrivals, crowding: crowding, at: station, system: system)
                }
                result += arrivals
            } catch {
                firstError = error
            }
        }
        for (op, codes) in byOperator.sorted(by: { $0.key < $1.key }) {
            // 沒有 TDX 金鑰時，北捷 API 涵蓋不到的營運單位就略過（有北捷資料時不算錯誤）
            if trtc && !TDXCredentialsStore.hasCredentials { continue }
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
        return dedupeLive(result).sorted { $0.isSooner(than: $1) }
    }

    /// 同一路線、同一目的地只留最快的一班（北捷 API 與 TDX 都有資料時會重複）
    static func dedupeLive(_ arrivals: [MetroArrival]) -> [MetroArrival] {
        var best: [String: MetroArrival] = [:]
        var order: [String] = []
        for a in arrivals {
            let key = "\(a.lineID)|\(normalizedStationName(a.destination))"
            if let b = best[key] {
                if a.isSooner(than: b) { best[key] = a }
            } else {
                best[key] = a
                order.append(key)
            }
        }
        return order.compactMap { best[$0] }
    }

    // MARK: - 北捷 API 旅程時間

    /// 北捷 API 的兩站旅程時間（分鐘）。轉乘站有多個站碼時，用第一個在北捷車站清單裡的站碼；
    /// 起訖站不在北捷路網（例如機捷、輕軌）時回傳 nil。
    static func trtcTravelMinutes(from: MetroStation, to: MetroStation, system: MetroSystem) async throws -> Int? {
        guard TRTCClient.shared.isConfigured, system.id == trtcSystemID else { return nil }
        let list = Set(try await TRTCClient.shared.stationList().compactMap(\.SCODE))
        guard let a = system.stations(named: from.name).first(where: { list.contains($0.code) }),
              let b = system.stations(named: to.name).first(where: { list.contains($0.code) }),
              let route = try await TRTCClient.shared.route(fromCode: a.code, toCode: b.code) else { return nil }
        guard let walk = walkMinutes(from: from, boarding: a, alighting: b, to: to, system: system) else { return nil }
        return route.Time?.int.flatMap { $0 > 0 ? $0 + walk : nil }
    }

    // MARK: - 北捷 API 列車到站

    /// 「松山機場站」「臺北車站」→ 與內建路網比對用的站名（去掉結尾的「站」、臺→台）
    static func normalizedStationName(_ name: String) -> String {
        var n = name.trimmingCharacters(in: .whitespacesAndNewlines).replacingOccurrences(of: "臺", with: "台")
        if n.hasSuffix("站") && n.count > 2 { n.removeLast() }
        return n
    }

    /// 北捷列車到站資訊中、這一站的列車。北捷資料沒有路線代碼，以「同時經過本站與目的地站」的路線推斷。
    /// 忠孝復興往南港展覽館板南線、文湖線都有：文湖線（無人駕駛）沒有車次號，有車次號的歸其他路線。
    /// - Parameter fetchedAt: 收到資料的時間；資料時間（NowDateTime）與它相差不大時，以資料時間加倒數秒數算進站時刻。
    static func trtcArrivals(_ tracks: [TRTCRaw.Track], at station: MetroStation, system: MetroSystem,
                             fetchedAt: Date = Date()) -> [MetroArrival] {
        let here = normalizedStationName(station.name)
        let lines = system.lines(serving: station).filter { trtcLiveLineIDs.contains($0.id) }
        var result: [MetroArrival] = []
        // 每個目的地已分配過的路線
        var used: [String: Set<String>] = [:]
        for t in tracks {
            guard let name = t.StationName, normalizedStationName(name) == here,
                  let dest = t.DestinationName?.trimmingCharacters(in: .whitespaces), !dest.isEmpty else { continue }
            let target = normalizedStationName(dest)
            let candidates = lines.filter { line in
                line.branches.joined().contains { id in system.station(id).map { normalizedStationName($0.name) == target } ?? false }
            }
            let line: MetroLine?
            if candidates.count > 1 {
                let numbered = !(t.TrainNumber ?? "").trimmingCharacters(in: .whitespaces).isEmpty
                let preferred = candidates.filter { ($0.id == wenhuLineID) != numbered }
                let free = { (ls: [MetroLine]) in ls.first { !(used[target]?.contains($0.id) ?? false) } }
                line = free(preferred) ?? free(candidates) ?? preferred.first ?? candidates.first
            } else {
                line = candidates.first
            }
            if let line { used[target, default: []].insert(line.id) }
            let seconds = countdownSeconds(t.CountDown)
            result.append(MetroArrival(lineID: line?.id ?? "",
                                       destination: system.stations.first { normalizedStationName($0.name) == target }?.name ?? dest,
                                       minutes: seconds.map { ($0 + 30) / 60 },
                                       arrival: seconds.map { countdownStart(t.NowDateTime, fetchedAt: fetchedAt).addingTimeInterval(TimeInterval($0)) },
                                       trainNumber: t.TrainNumber.flatMap { $0.trimmed.isEmpty ? nil : $0.trimmed }))
        }
        return result
    }

    static let wenhuLineID = "BR"

    // MARK: - 車廂擁擠度

    /// 文湖線每站平均行駛＋停站秒數（由北捷擁擠度資料中同一班車相鄰兩站的記錄時間算出，中位數約 104 秒）
    static let wenhuSecondsPerStation: TimeInterval = 104
    /// 推算的進站時刻與北捷到站時刻最多差幾秒才算同一班車
    static let wenhuMatchTolerance: TimeInterval = 75
    /// 最接近的兩班車推算結果至少要差幾秒，否則分不出是哪班車，不顯示
    static let wenhuMatchMargin: TimeInterval = 30

    /// 把擁擠度掛到進站列車上：高運量用車次號對應；文湖線用位置推算。
    static func attachCrowding(_ arrivals: [MetroArrival], crowding: TRTCRaw.Crowding,
                               at station: MetroStation, system: MetroSystem) -> [MetroArrival] {
        arrivals.map { a in
            var a = a
            if a.lineID == wenhuLineID {
                a.cars = wenhuTrain(for: a, crowding: crowding.wenhu, at: station, system: system)?.cars
            } else if let number = a.trainNumber {
                a.cars = crowding.byTrainNumber[number]
            }
            return a
        }
    }

    /// 文湖線：找出「最近一次記錄的位置＋到本站的行車時間」最接近北捷進站時刻的那班車。
    /// 北捷文湖線擁擠度約幾分鐘才更新一次，所以用記錄時間往後推算，而不是看目前位置。
    static func wenhuTrain(for arrival: MetroArrival, crowding trains: [TRTCRaw.WenhuTrain],
                           at station: MetroStation, system: MetroSystem) -> TRTCRaw.WenhuTrain? {
        func brNumber(_ name: String) -> Int? {
            let key = normalizedStationName(name)
            return system.stations.first { $0.code.hasPrefix(wenhuLineID) && normalizedStationName($0.name) == key }
                .flatMap { Int($0.code.dropFirst(wenhuLineID.count)) }
        }
        guard let expected = arrival.arrival,
              let here = brNumber(station.name),
              let target = brNumber(arrival.destination), target != here else { return nil }
        let upward = target > here
        let ranked = trains
            .filter { $0.upward == upward }
            .compactMap { t -> (train: TRTCRaw.WenhuTrain, error: TimeInterval)? in
                let stations = upward ? here - t.stationNumber : t.stationNumber - here
                guard stations >= 0 else { return nil }
                let eta = t.updated.addingTimeInterval(TimeInterval(stations) * wenhuSecondsPerStation)
                return (t, abs(eta.timeIntervalSince(expected)))
            }
            .sorted { $0.error < $1.error }
        guard let best = ranked.first, best.error <= wenhuMatchTolerance else { return nil }
        if ranked.count > 1, ranked[1].error - best.error < wenhuMatchMargin { return nil }
        return best.train
    }

    /// 「01:28」→ 88 秒；「列車進站」→ 0；「資料擷取中」等其他文字 → nil
    static func countdownSeconds(_ text: String?) -> Int? {
        guard let text = text?.trimmingCharacters(in: .whitespaces), !text.isEmpty else { return nil }
        if text.contains("進站") || text.contains("到站") { return 0 }
        let parts = text.split(separator: ":").map { Int($0.trimmingCharacters(in: .whitespaces)) }
        guard parts.count == 2, let m = parts[0], let sec = parts[1] else { return nil }
        return m * 60 + sec
    }

    /// 四捨五入到分鐘（排序、10 分鐘內篩選用）
    static func countdownMinutes(_ text: String?) -> Int? {
        countdownSeconds(text).map { ($0 + 30) / 60 }
    }

    /// 倒數的起點：北捷資料時間（臺北時間）與收到資料的時間相差 2 分鐘內時用資料時間（比較準），
    /// 否則（手機時鐘不準、格式看不懂）用收到資料的時間。
    static func countdownStart(_ nowDateTime: String?, fetchedAt: Date) -> Date {
        guard let text = nowDateTime, let date = trackTimeFormatter.date(from: text),
              abs(date.timeIntervalSince(fetchedAt)) <= 120 else { return fetchedAt }
        return date
    }

    private static let trackTimeFormatter: DateFormatter = {
        let f = DateFormatter()
        f.locale = Locale(identifier: "en_US_POSIX")
        f.timeZone = TimeZone(identifier: "Asia/Taipei")
        f.dateFormat = "yyyy-MM-dd HH:mm:ss"
        return f
    }()
}
