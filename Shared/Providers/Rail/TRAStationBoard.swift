import Foundation

/// 臺鐵某一站的一班開出列車（車站時刻表＋即時誤點）
struct StationDeparture: Hashable, Identifiable, Sendable {
    var trainNo: String
    var typeName: String
    var typeCode: String?
    /// 本站開車時間（"HH:mm"）
    var departureTime: String
    /// 終點站
    var destinationID: String?
    var destinationName: String
    /// 0 順行、1 逆行（TDX Direction）
    var direction: Int?
    /// 誤點分鐘數（0 準點；nil 沒有即時資料）
    var delayMinutes: Int?
    /// 山線／海線／成追線（車站時刻表沒有這項，另外從當天全部列車資料對應車次補上）
    var tripLine: String? = nil
    /// 本站停靠月台（例如「1A」「2B」）；只有快到站、月台已確定的列車 TDX 才會給
    var platform: String? = nil

    var id: String { trainNo }

    /// 有誤點時，誤點後的開車時間（準點或沒有誤點資料時為 nil）
    var delayedDepartureTime: String? { TrainTrip.shift(departureTime, by: delayMinutes) }

    /// 轉成班次，給班次詳細頁使用（抵達時間由詳細頁從停靠站補上）
    func trip() -> TrainTrip {
        TrainTrip(trainNo: trainNo, typeName: typeName, typeCode: typeCode,
                  departureTime: departureTime, arrivalTime: "",
                  endingStation: destinationName, note: nil, delayMinutes: delayMinutes, fare: nil,
                  tripLine: tripLine)
    }
}

/// 車站時刻表：排序、篩選「現在之後」的班次。
enum TRAStationBoard {
    /// 凌晨這個時間以前的班次視為前一天晚上開出的延續（例如 00:20 排在 23:50 之後）
    static let serviceDayStartMinute = 3 * 60

    /// 一天中的「營運時間」分鐘數：凌晨 3 點以前加 24 小時
    static func serviceMinutes(_ hhmm: String) -> Int? {
        guard let m = Fmt.minutes(ofDay: hhmm) else { return nil }
        return m < serviceDayStartMinute ? m + 1440 : m
    }

    /// 依開車時間排序（跨午夜的班次排在最後）；同時間依車次
    static func sorted(_ list: [StationDeparture]) -> [StationDeparture] {
        list.sorted {
            let a = serviceMinutes($0.departureTime) ?? .max, b = serviceMinutes($1.departureTime) ?? .max
            if a != b { return a < b }
            return $0.trainNo.localizedStandardCompare($1.trainNo) == .orderedAscending
        }
    }

    /// 實際開車時間（含誤點）的營運分鐘數
    static func expectedMinutes(_ d: StationDeparture) -> Int? {
        serviceMinutes(d.departureTime).map { $0 + max(0, d.delayMinutes ?? 0) }
    }

    /// 現在之後（含誤點後還沒開的）的班次，依實際開車時間（含誤點）排序，最多 limit 班。
    /// nowMinute：現在是午夜起第幾分鐘（台北時間）
    static func upcoming(_ list: [StationDeparture], nowMinute: Int, limit: Int = 30) -> [StationDeparture] {
        // 凌晨 3 點前：今天的時刻表裡跨午夜的班次（00:xx 視為 24:xx）才是接下來的車
        let now = nowMinute < serviceDayStartMinute ? nowMinute + 1440 : nowMinute
        let next = sorted(list)
            .filter { (expectedMinutes($0) ?? -1) >= now }
            // 誤點的車排到實際開車的位置（排序穩定：同時間維持原本順序）
            .enumerated()
            .sorted { (expectedMinutes($0.element) ?? 0, $0.offset) < (expectedMinutes($1.element) ?? 0, $1.offset) }
            .map(\.element)
        // 凌晨 3 點前沒有跨午夜的車了：顯示今天清晨開始的班次
        if next.isEmpty, nowMinute < serviceDayStartMinute {
            return Array(sorted(list).prefix(limit))
        }
        return Array(next.prefix(limit))
    }

    /// 已經開走的班次（實際開車時間在現在之前），依實際開車時間排序，只留最後 limit 班。
    /// 凌晨 3 點前改顯示今天清晨班次時（見 upcoming），沒有「已開走」的車
    static func departed(_ list: [StationDeparture], nowMinute: Int, limit: Int = 20) -> [StationDeparture] {
        let now = nowMinute < serviceDayStartMinute ? nowMinute + 1440 : nowMinute
        let next = upcoming(list, nowMinute: nowMinute, limit: .max)
        let nextIDs = Set(next.map(\.id))
        let past = sorted(list)
            .filter { !nextIDs.contains($0.id) && (expectedMinutes($0) ?? .max) < now }
            .enumerated()
            .sorted { (expectedMinutes($0.element) ?? 0, $0.offset) < (expectedMinutes($1.element) ?? 0, $1.offset) }
            .map(\.element)
        return Array(past.suffix(limit))
    }

    /// 距離開車還有幾分鐘（含誤點）；已過回傳 0
    static func minutesUntil(_ d: StationDeparture, nowMinute: Int) -> Int? {
        guard let t = serviceMinutes(d.departureTime) else { return nil }
        let now = nowMinute < serviceDayStartMinute ? nowMinute + 1440 : nowMinute
        var diff = t + max(0, d.delayMinutes ?? 0) - now
        // 凌晨 3 點前顯示的清晨班次（見 upcoming）
        if diff < -720 { diff += 1440 }
        return max(0, diff)
    }

    // MARK: 依行車方向分欄

    /// 一個行車方向的班次（車站卡片上的一欄）
    struct DirectionGroup: Identifiable, Hashable, Sendable {
        enum Bound: String, Sendable { case north = "北上", south = "南下" }
        /// TDX Direction（0 順行、1 逆行；沒有資料時 -1）；分岔站的支線欄是 100 以上
        var id: Int
        /// 這個方向的終點大多在本站以北／以南時才有（支線、南迴等東西向路段為 nil）
        var bound: Bound?
        /// 今天這個方向最常見的終點（最多兩個），欄位標題用
        var destinations: [String]
        /// 現在之後的班次
        var departures: [StationDeparture]
        /// 已經開走的班次（最早的在前），往上捲才看得到
        var past: [StationDeparture] = []

        /// 欄位標題：「北上」「南下」；沒有南北之分時用「往菁桐」
        var title: String {
            if let bound { return bound.rawValue }
            return destinations.isEmpty ? "其他方向" : "往" + destinations.joined(separator: "・")
        }

        /// 標題下方的終點說明（標題已經是「往○○」時不重複）
        var subtitle: String? {
            guard bound != nil, !destinations.isEmpty else { return nil }
            return "往" + destinations.joined(separator: "・")
        }
    }

    /// 把今天的班次依 TDX Direction 分成（最多）兩欄：接下來的站偏西的在左、偏東的在右；
    /// 東西分不出來時北上在左，再不行順行在左。
    /// - all: 今天本站開出的所有班次（標題依全天資料決定，一整天不會變）
    /// - point: 車站代碼 → 位置，用來判斷終點在本站以北還是以南
    /// - nextLongitude: 終點代碼 → 往那個終點接下來三站的平均經度（判斷東西用；沒有時改用終點位置）
    /// - headingNames: 終點代碼 → 欄位標題的站名（下一站・最近的特等／一等站）；沒有時用最常見的終點
    static func directionGroups(_ all: [StationDeparture], stationID: String, nowMinute: Int, limit: Int = 20,
                                point: (String) -> GeoPoint?,
                                nextLongitude: ((String) -> Double?)? = nil,
                                headingNames: ((String) -> [String])? = nil) -> [DirectionGroup] {
        let byDirection = Dictionary(grouping: all) { $0.direction ?? -1 }
        // 少見的第三種方向（例如缺 Direction 的資料）只留班次最多的兩個
        let keys = byDirection.keys.sorted { (byDirection[$0]!.count, -$0) > (byDirection[$1]!.count, -$1) }.prefix(2)
        let origin = point(stationID)

        // 分岔站（例如中洲、二水）：同一個 Direction 裡、下一站不同的車（支線）另外成一欄
        let parts = splitBranches(keys.map { ($0, byDirection[$0] ?? []) }, headingNames: headingNames)

        func makeGroup(_ id: Int, _ list: [StationDeparture]) -> DirectionGroup {
            DirectionGroup(id: id, bound: origin.flatMap { bound(of: list, from: $0, point: point) },
                           destinations: headingStations(list, headingNames: headingNames),
                           departures: upcoming(list, nowMinute: nowMinute, limit: limit),
                           past: departed(list, nowMinute: nowMinute, limit: limit))
        }
        var main = parts.main.map { makeGroup($0.id, $0.list) }
        var branches = parts.branches.map { makeGroup($0.id, $0.list) }
        // 好幾欄判斷成同一邊（例如分岔站）就不標南北，只寫「往○○」
        let bounds = (main + branches).compactMap(\.bound)
        func clearShared(_ g: DirectionGroup) -> DirectionGroup {
            guard let b = g.bound, bounds.filter({ $0 == b }).count > 1 else { return g }
            var g = g; g.bound = nil; return g
        }
        main = main.map(clearShared)
        branches = branches.map(clearShared)

        // 主線兩欄左右依東西：兩個方向接下來三站的平均經度互相比，偏西的放左欄、偏東的放右欄
        // （例如臺北站：往新竹在左、往基隆在右；屏東站：北上在左、往潮州在右）
        let lists = Dictionary(uniqueKeysWithValues: (parts.main + parts.branches).map { ($0.id, $0.list) })
        let eastward = Dictionary(uniqueKeysWithValues: main.map { g in
            (g.id, origin.flatMap { meanEastward(of: lists[g.id] ?? [], from: $0, point: point, nextLongitude: nextLongitude) })
        })
        let sortedMain = main.sorted { a, b in
            if let ea = eastward[a.id] ?? nil, let eb = eastward[b.id] ?? nil, abs(ea - eb) >= eastWestMinDegrees {
                return ea < eb
            }
            // 東西分不出來（幾乎正南北）時：北上在左
            switch (a.bound, b.bound) {
            case (.north?, _), (_, .south?): return true
            case (.south?, _), (_, .north?): return false
            default: return a.id < b.id
            }
        }
        // 支線欄放在主線兩欄的右邊（往右滑才看得到），班次多的在前
        return sortedMain + branches.sorted { (lists[$0.id]?.count ?? 0, -$0.id) > (lists[$1.id]?.count ?? 0, -$1.id) }
    }

    /// 支線至少要有幾班車才另外成一欄（太少的多半是資料或繞路的特例，併回主線）
    static let branchMinTrains = 3

    /// 依「下一站」把每個 Direction 再分開：班次最多的下一站是這個方向的主線（id 沿用 Direction），
    /// 其他下一站的車夠多、而且不是另一個方向主線的下一站（例如環島繞另一邊的車）才成為支線欄。
    /// headingNames 的第一個名字就是往那個終點的下一站；沒有 headingNames 時不分
    static func splitBranches(_ directions: [(key: Int, list: [StationDeparture])],
                              headingNames: ((String) -> [String])?)
        -> (main: [(id: Int, list: [StationDeparture])], branches: [(id: Int, list: [StationDeparture])]) {
        guard let headingNames else { return (directions.map { ($0.key, $0.list) }, []) }
        func next(_ d: StationDeparture) -> String? { d.destinationID.flatMap { headingNames($0).first } }
        // 每個方向：下一站 → 班次
        let split = directions.map { dir -> (key: Int, byNext: [(name: String?, list: [StationDeparture])]) in
            var order: [String?] = []
            var lists: [String?: [StationDeparture]] = [:]
            for d in dir.list {
                let n = next(d)
                if lists[n] == nil { order.append(n) }
                lists[n, default: []].append(d)
            }
            let parts: [(name: String?, list: [StationDeparture])] = order.map { name in (name, lists[name] ?? []) }
            // 班次多的在前；一樣多時算得出下一站的在前
            let byNext = parts.sorted { a, b in
                if a.list.count != b.list.count { return a.list.count > b.list.count }
                return a.name != nil && b.name == nil
            }
            return (dir.key, byNext)
        }
        let mainNext: Set<String> = Set(split.compactMap { dir -> String? in dir.byNext.first?.name ?? nil })
        var main: [(id: Int, list: [StationDeparture])] = []
        var branches: [(id: Int, list: [StationDeparture])] = []
        for dir in split {
            guard let first = dir.byNext.first else { continue }
            var mainList = first.list
            for (i, part) in dir.byNext.dropFirst().enumerated() {
                if let name = part.name, part.list.count >= branchMinTrains, !mainNext.contains(name) {
                    branches.append((100 + (dir.key + 1) * 10 + i, part.list))
                } else {
                    mainList += part.list
                }
            }
            main.append((dir.key, mainList))
        }
        return (main, branches)
    }

    /// 兩個方向的平均經度差不到這麼多（約 200 公尺）就算分不出東西
    static let eastWestMinDegrees = 0.002

    /// 這個方向的車接下來三站平均在本站以東多少經度（負的是以西）。
    /// 每班車算一次（班次多的路線份量重）；算不出接下來的站時改用終點位置
    static func meanEastward(of list: [StationDeparture], from origin: GeoPoint, point: (String) -> GeoPoint?,
                             nextLongitude: ((String) -> Double?)? = nil) -> Double? {
        let deltas = list.compactMap { d -> Double? in
            guard let dest = d.destinationID else { return nil }
            let lon = nextLongitude?(dest) ?? point(dest)?.lon
            return lon.map { $0 - origin.lon }
        }
        guard !deltas.isEmpty else { return nil }
        return deltas.reduce(0, +) / Double(deltas.count)
    }

    /// 終點至少八成在本站以北（或以南），才算北上／南下。
    /// 南北距離要有東西距離的一半以上（臺中往基隆東西、南北差不多遠也算北上；往菁桐這類東西向支線不算）
    static func bound(of list: [StationDeparture], from origin: GeoPoint, point: (String) -> GeoPoint?) -> DirectionGroup.Bound? {
        var north = 0, south = 0, known = 0
        for d in list {
            guard let id = d.destinationID, let p = point(id) else { continue }
            known += 1
            let dLat = p.lat - origin.lat, dLon = p.lon - origin.lon
            guard abs(dLat) > abs(dLon) * 0.5 else { continue }
            if dLat > 0 { north += 1 } else { south += 1 }
        }
        guard known > 0 else { return nil }
        if Double(north) >= Double(known) * 0.8 { return .north }
        if Double(south) >= Double(known) * 0.8 { return .south }
        return nil
    }

    /// 欄位標題的站名：這個方向最常見的終點往前看（下一站・最近的特等／一等站）；算不出來時用最常見的終點
    static func headingStations(_ list: [StationDeparture], headingNames: ((String) -> [String])?) -> [String] {
        if let headingNames {
            var counts: [String: Int] = [:]
            for id in list.compactMap(\.destinationID) { counts[id, default: 0] += 1 }
            let top = list.compactMap(\.destinationID).first { counts[$0] == counts.values.max() }
            if let top, case let names = headingNames(top), !names.isEmpty { return names }
        }
        return topDestinations(list)
    }

    /// 班次最多的終點（同樣多時取較早出現的），最多 count 個
    static func topDestinations(_ list: [StationDeparture], count: Int = 2) -> [String] {
        var counts: [String: Int] = [:]
        var order: [String] = []
        for d in sorted(list) where !d.destinationName.isEmpty {
            if counts[d.destinationName] == nil { order.append(d.destinationName) }
            counts[d.destinationName, default: 0] += 1
        }
        return Array(order.enumerated()
            .sorted { (counts[$0.element]!, -$0.offset) > (counts[$1.element]!, -$1.offset) }
            .map(\.element)
            .prefix(count))
    }

    /// 台北時間現在是午夜起第幾分鐘
    static func nowMinute(_ date: Date = Date()) -> Int {
        Fmt.minutes(ofDay: Fmt.time(date)) ?? 0
    }

    /// 台北時間現在是午夜起第幾秒
    static func nowSecond(_ date: Date = Date()) -> Int {
        var calendar = Calendar(identifier: .gregorian)
        calendar.timeZone = Fmt.taipeiTimeZone
        let c = calendar.dateComponents([.hour, .minute, .second], from: date)
        return (c.hour ?? 0) * 3600 + (c.minute ?? 0) * 60 + (c.second ?? 0)
    }

    /// 距離開車（含誤點，以開車那一分鐘的 0 秒計）還有幾秒；已過回傳 0
    static func secondsUntil(_ d: StationDeparture, nowSecond: Int) -> Int? {
        guard let t = serviceMinutes(d.departureTime) else { return nil }
        let now = nowSecond < serviceDayStartMinute * 60 ? nowSecond + 86_400 : nowSecond
        var diff = (t + max(0, d.delayMinutes ?? 0)) * 60 - now
        // 凌晨 3 點前顯示的清晨班次（見 upcoming）
        if diff < -43_200 { diff += 86_400 }
        return max(0, diff)
    }

    /// 發車倒數的文字：「X分鐘後」（不滿一分鐘的秒數捨去，超過一小時分鐘數照算，例如 75分鐘後）
    static func countdownText(seconds: Int) -> String {
        "\(max(0, seconds) / 60)分鐘後"
    }

    /// 發車倒數欄要顯示的內容：剩不到 2 分鐘「即將發車」、不到 3 分鐘「進站中」，其餘為「X分鐘後」
    enum Countdown: Equatable {
        case departing
        case arriving
        case time(String)

        init(seconds: Int) {
            switch seconds {
            case ..<120: self = .departing
            case ..<180: self = .arriving
            default: self = .time(TRAStationBoard.countdownText(seconds: seconds))
            }
        }

        var text: String {
            switch self {
            case .departing: return "即將發車"
            case .arriving: return "進站中"
            case .time(let t): return t
            }
        }

        /// 進站中、即將發車（狀態文字，不是「X分鐘後」）
        var isStatus: Bool {
            if case .time = self { return false }
            return true
        }
    }
}

// MARK: - TDX

extension TDXRailRaw {
    /// 當天全部列車，只取車次與山海線（停靠站等其餘欄位不解析）
    struct TRATrainLineList: Decodable { var TrainTimetables: [TRATrainLineInfo]? }
    struct TRATrainLineInfo: Decodable {
        var TrainInfo: Info?
        struct Info: Decodable {
            var TrainNo: String?
            var TripLine: FlexString?
        }
    }

    struct TRAStationTimetableList: Decodable { var StationTimetables: [TRAStationTimetable]? }
    struct TRAStationTimetable: Decodable {
        var StationID: String?
        var Direction: Int?
        var TimeTables: [TRAStationTimetableEntry]?
    }
    struct TRAStationTimetableEntry: Decodable {
        var TrainNo: String?
        var DestinationStationID: String?
        var DestinationStationName: TDXRaw.Name?
        var TrainTypeCode: FlexString?
        var TrainTypeName: TDXRaw.Name?
        var ArrivalTime: String?
        var DepartureTime: String?
    }
}

extension TDXRailMapper {
    /// 車站時刻表 → 本站開出的班次（終點就是本站的列車不算；同車次只留一筆）
    static func stationDepartures(_ list: [TDXRailRaw.TRAStationTimetable], stationID: String,
                                  delays: [String: Int]) -> [StationDeparture] {
        var seen = Set<String>()
        var result: [StationDeparture] = []
        for table in list where table.StationID == nil || table.StationID == stationID {
            for e in table.TimeTables ?? [] {
                guard let no = e.TrainNo?.trimmed, !no.isEmpty, !seen.contains(no),
                      e.DestinationStationID != stationID,
                      let time = (e.DepartureTime ?? e.ArrivalTime).map({ String($0.prefix(5)) }),
                      Fmt.minutes(ofDay: time) != nil else { continue }
                seen.insert(no)
                let typeName = cleanTypeName(e.TrainTypeName?.zh ?? "")
                let destID = e.DestinationStationID
                let destName = e.DestinationStationName?.zh.nonEmpty
                    ?? destID.flatMap { TRANetwork.shared?.station(id: $0)?.name } ?? ""
                result.append(StationDeparture(trainNo: no, typeName: typeName.isEmpty ? "列車" : typeName,
                                               typeCode: e.TrainTypeCode?.value, departureTime: time,
                                               destinationID: destID, destinationName: destName,
                                               direction: table.Direction, delayMinutes: delays[no]))
            }
        }
        return TRAStationBoard.sorted(result)
    }

    /// 當天全部列車 → 車次：山線／海線／成追線（不經山海線的車次不列）
    static func tripLineMap(_ list: [TDXRailRaw.TRATrainLineInfo]) -> [String: String] {
        var map: [String: String] = [:]
        for t in list {
            if let no = t.TrainInfo?.TrainNo?.trimmed, !no.isEmpty, let line = tripLineName(t.TrainInfo?.TripLine?.value) {
                map[no] = line
            }
        }
        return map
    }

    /// 車站即時到離站 → 車次：停靠月台（還沒確定的不列）
    static func platformMap(_ boards: [TDXRailRaw.TRAStationLiveBoard]) -> [String: String] {
        var map: [String: String] = [:]
        for b in boards {
            if let no = b.TrainNo?.trimmed, !no.isEmpty, let p = platformName(b.Platform) { map[no] = p }
        }
        return map
    }

    /// 全台列車即時位置 → 車次：誤點分鐘數
    static func delayMap(_ boards: [TDXRailRaw.TRALiveBoard]) -> [String: Int] {
        var delays: [String: Int] = [:]
        for b in boards {
            if let no = b.TrainNo, let d = b.DelayTime { delays[no] = d }
        }
        return delays
    }
}

extension TDXRailProvider {
    static func traStationTimetablePath(stationID: String) -> String {
        "basic/v3/Rail/TRA/DailyStationTimetable/Today/Station/\(stationID)"
    }

    static let traTodayTrainsPath = "basic/v3/Rail/TRA/DailyTrainTimetable/Today"
}

/// 當天各車次走山線或海線：資料量大（全部列車），一天只下載一次，各車站共用
actor TRATripLineCache {
    static let shared = TRATripLineCache()

    private var day: String?
    private var lines: [String: String] = [:]
    private var loading: Task<[String: String]?, Never>?
    /// 上次下載失敗的時間：資料很大，失敗後一段時間內不再重抓（否則每分鐘更新都會重新下載）
    private var failedAt: Date?
    static let retryAfterFailure: TimeInterval = 10 * 60

    /// 今天已經下載好的對應表（不會觸發下載）
    func cached(day today: String) -> [String: String]? {
        day == today ? lines : nil
    }

    /// 取得今天的對應表；下載失敗回傳 nil（10 分鐘後才再試）
    func lines(day today: String, now: Date = Date(),
               fetch: @escaping @Sendable () async -> [String: String]?) async -> [String: String]? {
        if day == today { return lines }
        if let loading { return await loading.value }
        if let failedAt, now.timeIntervalSince(failedAt) < Self.retryAfterFailure { return nil }
        let task = Task { await fetch() }
        loading = task
        let result = await task.value
        loading = nil
        if let result {
            day = today
            lines = result
            failedAt = nil
        } else {
            failedAt = now
        }
        return result
    }
}
