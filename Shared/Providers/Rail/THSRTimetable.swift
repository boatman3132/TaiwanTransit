import Foundation

// MARK: - 高鐵路線與車站

struct THSRStation: Hashable, Identifiable, Sendable {
    var id: String
    var name: String
    var location: GeoPoint
}

enum THSRLine {
    /// 南下順序（南港 → 左營）
    static let stations: [THSRStation] = [
        THSRStation(id: "0990", name: "南港", location: GeoPoint(lat: 25.0533, lon: 121.6072)),
        THSRStation(id: "1000", name: "台北", location: GeoPoint(lat: 25.0478, lon: 121.5170)),
        THSRStation(id: "1010", name: "板橋", location: GeoPoint(lat: 25.0141, lon: 121.4637)),
        THSRStation(id: "1020", name: "桃園", location: GeoPoint(lat: 25.0129, lon: 121.2150)),
        THSRStation(id: "1030", name: "新竹", location: GeoPoint(lat: 24.8079, lon: 121.0402)),
        THSRStation(id: "1035", name: "苗栗", location: GeoPoint(lat: 24.6053, lon: 120.8253)),
        THSRStation(id: "1040", name: "台中", location: GeoPoint(lat: 24.1123, lon: 120.6157)),
        THSRStation(id: "1043", name: "彰化", location: GeoPoint(lat: 23.8740, lon: 120.5745)),
        THSRStation(id: "1047", name: "雲林", location: GeoPoint(lat: 23.7364, lon: 120.4163)),
        THSRStation(id: "1050", name: "嘉義", location: GeoPoint(lat: 23.4593, lon: 120.3237)),
        THSRStation(id: "1060", name: "台南", location: GeoPoint(lat: 22.9250, lon: 120.2856)),
        THSRStation(id: "1070", name: "左營", location: GeoPoint(lat: 22.6872, lon: 120.3076)),
    ]

    static func index(of stationID: String) -> Int? { stations.firstIndex { $0.id == stationID } }

    static func name(of stationID: String) -> String {
        stations.first { $0.id == stationID }?.name ?? stationID
    }

    /// 兩站之間（含兩端）依行駛方向排列的所有車站
    static func segment(from a: String, to b: String) -> [String] {
        guard let i = index(of: a), let j = index(of: b) else { return [] }
        let ids = stations.map(\.id)
        return i <= j ? Array(ids[i...j]) : Array(ids[j...i].reversed())
    }

    /// 車種判斷：起訖間每站都停＝站；只停 6 站以內＝直達；其餘＝跳站
    static func classify(stopIDs: [String]) -> THSRTrainKind {
        guard let first = stopIDs.first, let last = stopIDs.last else { return .allStop }
        let segment = segment(from: first, to: last)
        if Set(segment).isSubset(of: Set(stopIDs)) { return .allStop }
        return stopIDs.count <= 6 ? .express : .semiExpress
    }

    static func nearest(to point: GeoPoint) -> THSRStation {
        stations.min { $0.location.distance(to: point) < $1.location.distance(to: point) } ?? stations[1]
    }
}

enum THSRTrainKind: String, Hashable, Sendable {
    case express, semiExpress, allStop

    /// 圓章上的字
    var badge: String {
        switch self {
        case .express: return "直"
        case .semiExpress: return "跳"
        case .allStop: return "站"
        }
    }

    var title: String {
        switch self {
        case .express: return "直達車"
        case .semiExpress: return "跳站車"
        case .allStop: return "每站停靠"
        }
    }

    var colorHex: String {
        switch self {
        case .express: return "#F2545B"
        case .semiExpress: return "#F06A1D"
        case .allStop: return "#3949AB"
        }
    }
}

// MARK: - 班次

struct THSRStopTime: Hashable, Identifiable, Sendable {
    var stationID: String
    var arrival: String?
    var departure: String?
    var id: String { stationID }
    var stationName: String { THSRLine.name(of: stationID) }
    /// 本站時間：有發車時間用發車時間，否則用到站時間（終點站）
    var time: String? { departure ?? arrival }
}

struct THSRTrain: Hashable, Identifiable, Sendable {
    var trainNo: String
    /// 0 = 南下（下行），1 = 北上（上行）
    var direction: Int
    var stops: [THSRStopTime]
    var note: String?

    var id: String { trainNo }
    var isSouthbound: Bool { direction == 0 }
    var originName: String { stops.first?.stationName ?? "" }
    var destinationName: String { stops.last?.stationName ?? "" }
    var stopNames: [String] { stops.map(\.stationName) }
    /// 某站之後還會停靠的站（不含該站；該站不在停靠站中時回傳全部）
    func stopNames(after stationID: String) -> [String] {
        guard let i = stops.firstIndex(where: { $0.stationID == stationID }) else { return stopNames }
        return stops[(i + 1)...].map(\.stationName)
    }
    var kind: THSRTrainKind { THSRLine.classify(stopIDs: stops.map(\.stationID)) }

    func stop(at stationID: String) -> THSRStopTime? { stops.first { $0.stationID == stationID } }

    /// 起訖站間所有車站（含不停靠的），供詳細頁顯示「通過」
    var fullSegment: [String] {
        guard let a = stops.first?.stationID, let b = stops.last?.stationID else { return [] }
        return THSRLine.segment(from: a, to: b)
    }
}

/// 某站時刻表上的一筆
struct THSRBoardEntry: Hashable, Identifiable, Sendable {
    var train: THSRTrain
    var time: String
    /// 本站為終點（只有到站時間）
    var isTerminating: Bool
    var id: String { train.trainNo }
}

enum THSRBoard {
    /// 某站所有班次（兩個方向依時間交錯排列）
    static func entries(at stationID: String, trains: [THSRTrain]) -> [THSRBoardEntry] {
        trains.compactMap { train -> THSRBoardEntry? in
            guard let stop = train.stop(at: stationID), let time = stop.time else { return nil }
            let terminating = train.stops.last?.stationID == stationID
            return THSRBoardEntry(train: train, time: String(time.prefix(5)), isTerminating: terminating)
        }
        .sorted {
            let a = Fmt.minutes(ofDay: $0.time) ?? 0, b = Fmt.minutes(ofDay: $1.time) ?? 0
            return a == b ? $0.train.trainNo < $1.train.trainNo : a < b
        }
    }
}

// MARK: - 資料來源

protocol THSRTimetableProvider: Sendable {
    var isDemo: Bool { get }
    func trains(on date: Date) async throws -> [THSRTrain]
}

enum THSRTimetableProviders {
    static func provider(demo: Bool) -> THSRTimetableProvider {
        demo ? DemoTHSRTimetableProvider() : TDXTHSRTimetableProvider()
    }
}

enum TDXTHSRRaw {
    struct DailyTimetable: Decodable {
        var DailyTrainInfo: TrainInfo
        var StopTimes: [StopTime]?
    }
    struct TrainInfo: Decodable {
        var TrainNo: String
        var Direction: Int?
        var Note: TDXRaw.Name?
    }
    struct StopTime: Decodable {
        var StopSequence: Int?
        var StationID: String
        var ArrivalTime: String?
        var DepartureTime: String?
    }
}

enum TDXTHSRMapper {
    static func trains(_ raw: [TDXTHSRRaw.DailyTimetable]) -> [THSRTrain] {
        raw.compactMap { t -> THSRTrain? in
            let stops = (t.StopTimes ?? [])
                .sorted { ($0.StopSequence ?? 0) < ($1.StopSequence ?? 0) }
                .map { THSRStopTime(stationID: $0.StationID, arrival: $0.ArrivalTime.map { String($0.prefix(5)) },
                                    departure: $0.DepartureTime.map { String($0.prefix(5)) }) }
            guard stops.count >= 2 else { return nil }
            // 方向缺值時依起訖站判斷
            var direction = t.DailyTrainInfo.Direction ?? 0
            if t.DailyTrainInfo.Direction == nil,
               let a = THSRLine.index(of: stops.first!.stationID), let b = THSRLine.index(of: stops.last!.stationID) {
                direction = a < b ? 0 : 1
            }
            // 起站沒有到站時間、終點沒有發車時間
            var fixed = stops
            if fixed[0].departure == nil { fixed[0].departure = fixed[0].arrival }
            fixed[0].arrival = nil
            if fixed[fixed.count - 1].arrival == nil { fixed[fixed.count - 1].arrival = fixed[fixed.count - 1].departure }
            fixed[fixed.count - 1].departure = nil
            let note = t.DailyTrainInfo.Note?.zh
            return THSRTrain(trainNo: t.DailyTrainInfo.TrainNo, direction: direction, stops: fixed,
                             note: note?.isEmpty == false ? note : nil)
        }
    }
}

/// 快取每天的時刻表
actor THSRTimetableCache {
    static let shared = THSRTimetableCache()
    private var cache: [String: [THSRTrain]] = [:]

    func trains(on date: Date, using provider: THSRTimetableProvider) async throws -> [THSRTrain] {
        let key = "\(provider.isDemo ? "demo" : "tdx")-\(Fmt.apiDate(date))"
        if let c = cache[key] { return c }
        let value = try await provider.trains(on: date)
        cache[key] = value
        return value
    }
}

final class TDXTHSRTimetableProvider: THSRTimetableProvider, @unchecked Sendable {
    let isDemo = false

    func trains(on date: Date) async throws -> [THSRTrain] {
        let raw: [TDXTHSRRaw.DailyTimetable] = try await TDXClient.shared.get(
            "basic/v2/Rail/THSR/DailyTimetable/TrainDate/\(Fmt.apiDate(date))")
        return TDXTHSRMapper.trains(raw)
    }
}

/// 示範班表：依實際站間行駛時間產生（非真實班次，未設定 TDX 金鑰時預覽介面用）。
final class DemoTHSRTimetableProvider: THSRTimetableProvider, @unchecked Sendable {
    let isDemo = true

    /// 南下相鄰站間行駛分鐘（南港→台北 … 台南→左營）
    static let runMinutes = [7, 7, 13, 11, 11, 11, 10, 9, 10, 15, 12]

    /// 停靠模式（南下方向的車站索引）
    static let patterns: [(kind: THSRTrainKind, stops: [Int], base: Int)] = [
        (.express, [0, 1, 2, 6, 11], 100),
        (.semiExpress, [0, 1, 2, 3, 4, 6, 9, 10, 11], 600),
        (.allStop, Array(0...11), 800),
        (.express, [0, 1, 2, 6, 10, 11], 1200),
        (.semiExpress, [0, 1, 2, 3, 4, 6, 7, 9, 10, 11], 650),
        (.allStop, Array(0...6), 1500),
    ]

    func trains(on date: Date) async throws -> [THSRTrain] {
        Self.generate()
    }

    static func generate() -> [THSRTrain] {
        var trains: [THSRTrain] = []
        var counters: [Int: Int] = [:]
        for direction in [0, 1] {
            var minute = 6 * 60 + (direction == 0 ? 15 : 0)
            var i = 0
            while minute <= 22 * 60 {
                let pattern = patterns[i % patterns.count]
                if let train = make(pattern: pattern, direction: direction, startMinute: minute, counters: &counters) {
                    trains.append(train)
                }
                minute += 15
                i += 1
            }
        }
        return trains
    }

    private static func make(pattern: (kind: THSRTrainKind, stops: [Int], base: Int), direction: Int,
                             startMinute: Int, counters: inout [Int: Int]) -> THSRTrain? {
        let all = THSRLine.stations
        let stopSet = Set(pattern.stops)
        // 北上時反向行駛
        let order: [Int] = direction == 0 ? Array(pattern.stops.min()!...pattern.stops.max()!)
                                          : Array((pattern.stops.min()!...pattern.stops.max()!).reversed())
        var stops: [THSRStopTime] = []
        var clock = startMinute
        for (k, idx) in order.enumerated() {
            if k > 0 {
                let prev = order[k - 1]
                clock += runMinutes[min(prev, idx)]
            }
            guard stopSet.contains(idx) else { continue }
            let isFirst = stops.isEmpty
            let isLast = k == order.count - 1
            let arrival = isFirst ? nil : hhmm(clock)
            let departure = isLast ? nil : hhmm(isFirst ? clock : clock + 1)
            if !isFirst && !isLast { clock += 1 }
            stops.append(THSRStopTime(stationID: all[idx].id, arrival: arrival, departure: departure))
        }
        guard clock < 24 * 60, stops.count >= 2 else { return nil }
        // 車次：南下奇數、北上偶數
        let n = counters[pattern.base, default: 0]
        counters[pattern.base] = n + 1
        let number = pattern.base + n * 2 + (direction == 0 ? 1 : 2)
        return THSRTrain(trainNo: String(number),
                         direction: direction, stops: stops, note: nil)
    }

    private static func hhmm(_ minutes: Int) -> String {
        String(format: "%02d:%02d", (minutes / 60) % 24, minutes % 60)
    }
}
