import Foundation

enum RailSystem: String, Codable, Hashable, CaseIterable, Identifiable, Sendable {
    case tra
    case thsr

    var id: String { rawValue }

    var displayName: String {
        switch self {
        case .tra: return "臺鐵"
        case .thsr: return "高鐵"
        }
    }

    var title: String { "\(displayName)時刻查詢" }
}

struct RailStation: Codable, Hashable, Identifiable, Sendable {
    var id: String
    var name: String
    var city: String?
}

struct RailFare: Hashable, Identifiable, Sendable {
    var label: String
    var price: Int
    var id: String { label }
}

/// 列車在某站的到站／發車時間
struct TrainStop: Hashable, Sendable {
    var stationID: String
    var name: String
    var arrival: String?
    var departure: String?

    /// 本站時間：有發車時間用發車時間，否則用到站時間（終點站）
    var time: String? { departure ?? arrival }
}

/// 列車目前位置（TDX 列車即時位置）
struct TrainLivePosition: Hashable, Sendable {
    var stationID: String
    var stationName: String
    /// 0 進站中、1 在站上、2 已離站
    var status: Int
    var delayMinutes: Int

    var statusText: String {
        switch status {
        case 0: return "進站中"
        case 1: return "停靠中"
        default: return "已離站"
        }
    }
}

/// 一班列車的完整停靠站（班次詳細頁使用）
struct TrainRun: Hashable, Sendable {
    var stops: [TrainStop]
    var live: TrainLivePosition?
    /// 上車站的停靠月台（例如「2」「3A」）；只有快到站的列車 TDX 才會給，還沒確定時為 nil
    var platform: String? = nil
}

struct TrainTrip: Hashable, Identifiable, Sendable {
    var trainNo: String
    var typeName: String
    var typeCode: String?
    var departureTime: String
    var arrivalTime: String
    var endingStation: String
    var note: String?
    var delayMinutes: Int?
    var fare: Int?
    var wheelchair: Bool = false
    var bike: Bool = false
    var dining: Bool = false
    /// 停靠站（查詢結果附帶；詳細頁會再補齊整條路線）
    var stops: [TrainStop] = []
    var startingStation: String?
    /// 山線／海線／成追線
    var tripLine: String?

    var id: String { trainNo }

    var durationMinutes: Int? {
        guard let d = Fmt.minutes(ofDay: departureTime), let a = Fmt.minutes(ofDay: arrivalTime) else { return nil }
        return a >= d ? a - d : a + 24 * 60 - d
    }

    /// 是否為對號列車（自強、莒光、普悠瑪、太魯閣、高鐵）
    var isReserved: Bool {
        let reservedKeywords = ["自強", "莒光", "普悠瑪", "太魯閣", "高鐵", "觀光"]
        return reservedKeywords.contains { typeName.contains($0) }
    }

    /// 準點時顯示「準點」；誤點時不另外標示（時間直接改成誤點後的時間，依晚幾分鐘上色）
    var delayText: String? {
        guard let d = delayMinutes, d <= 0 else { return nil }
        return "準點"
    }

    /// 有誤點時，誤點後的發車／抵達時間（準點或沒有誤點資料時為 nil）
    var delayedDepartureTime: String? { Self.shift(departureTime, by: delayMinutes) }
    var delayedArrivalTime: String? { Self.shift(arrivalTime, by: delayMinutes) }

    /// "23:50" 晚 15 分 → "00:05"；沒有誤點回傳 nil
    static func shift(_ time: String, by minutes: Int?) -> String? {
        guard let m = minutes, m > 0, let t = Fmt.minutes(ofDay: time) else { return nil }
        let v = (t + m) % 1440
        return String(format: "%02d:%02d", v / 60, v % 60)
    }
}

/// 常用路線（起訖站）。
struct SavedRailRoute: Codable, Hashable, Identifiable, Sendable {
    var system: RailSystem
    var from: RailStation
    var to: RailStation
    var isDefault: Bool = false
    var id: String { "\(system.rawValue):\(from.id)>\(to.id)" }
}

/// 常用路線的儲存位置（臺鐵、高鐵各一份）。
enum SavedRailRoutes {
    static func key(_ system: RailSystem) -> String { "rail.saved.\(system.rawValue)" }

    static func load(_ system: RailSystem) -> [SavedRailRoute] {
        guard let data = AppGroup.appDefaults.data(forKey: key(system)) else { return [] }
        return (try? JSONDecoder().decode([SavedRailRoute].self, from: data)) ?? []
    }

    static func save(_ routes: [SavedRailRoute], for system: RailSystem) {
        AppGroup.appDefaults.set(try? JSONEncoder().encode(routes), forKey: key(system))
    }

    /// 依使用者目前位置挑一條常用路線放進查詢欄：起點或終點離使用者最近的那條；
    /// 最近的是終點就反過來（例如人在公司附近，帶出回家的方向）。
    /// 沒有位置、找不到車站座標，或最近的車站也超過 `maxDistance`（公尺）時，用預設路線（沒有預設就用第一條）。
    /// 同樣近時：起點是這一站的優先，再來是預設路線，最後依清單順序。
    static func suggested(_ routes: [SavedRailRoute], near user: GeoPoint?, maxDistance: Double = 30_000,
                          location: (RailStation) -> GeoPoint?) -> (from: RailStation, to: RailStation)? {
        let fallback = (routes.first(where: \.isDefault) ?? routes.first).map { (from: $0.from, to: $0.to) }
        guard let user else { return fallback }
        typealias Option = (from: RailStation, to: RailStation, distance: Double, reversed: Bool, isDefault: Bool, index: Int)
        var options: [Option] = []
        for (i, r) in routes.enumerated() {
            if let p = location(r.from) {
                options.append((r.from, r.to, p.distance(to: user), false, r.isDefault, i))
            }
            if let p = location(r.to) {
                options.append((r.to, r.from, p.distance(to: user), true, r.isDefault, i))
            }
        }
        let best = options.min { a, b in
            if abs(a.distance - b.distance) > 1 { return a.distance < b.distance }
            if a.reversed != b.reversed { return !a.reversed }
            if a.isDefault != b.isDefault { return a.isDefault }
            return a.index < b.index
        }
        guard let best, best.distance <= maxDistance else { return fallback }
        return (best.from, best.to)
    }
}

protocol RailProvider: Sendable {
    var system: RailSystem { get }
    var isDemo: Bool { get }
    func stations() async throws -> [RailStation]
    func trips(from: RailStation, to: RailStation, date: Date) async throws -> [TrainTrip]
    func fares(from: RailStation, to: RailStation) async throws -> [RailFare]
    /// 班次詳細：整條路線的停靠站與目前位置
    func trainRun(for trip: TrainTrip, from: RailStation, to: RailStation, date: Date) async throws -> TrainRun
    /// 某站今天開出的班次（車站時刻表，附即時誤點；依開車時間排序）
    func stationDepartures(at station: RailStation) async throws -> [StationDeparture]
    /// 分階段載入某站的班次：先給只有時刻表的資料（很快就能先顯示最近幾班），再陸續補上誤點、山線／海線
    func stationDepartureStages(at station: RailStation) -> AsyncThrowingStream<StationDepartureUpdate, Error>
}

/// 分階段載入車站時刻表的其中一步
struct StationDepartureUpdate: Sendable {
    enum Stage: Int, Comparable, Sendable {
        /// 只有時刻表（還沒有誤點）
        case timetable
        /// 加上即時誤點
        case live
        /// 全部完成（含山線／海線）
        case complete

        static func < (a: Stage, b: Stage) -> Bool { a.rawValue < b.rawValue }
    }

    var stage: Stage
    var departures: [StationDeparture]
}

extension RailProvider {
    /// 沒有分階段的資料來源：一次給完整結果
    func stationDepartureStages(at station: RailStation) -> AsyncThrowingStream<StationDepartureUpdate, Error> {
        AsyncThrowingStream { continuation in
            let task = Task {
                do {
                    let list = try await stationDepartures(at: station)
                    continuation.yield(StationDepartureUpdate(stage: .complete, departures: list))
                    continuation.finish()
                } catch {
                    continuation.finish(throwing: error)
                }
            }
            continuation.onTermination = { _ in task.cancel() }
        }
    }
}

enum RailProviders {
    static func provider(for system: RailSystem, demo: Bool) -> RailProvider {
        if demo { return DemoRailProvider(system: system) }
        return TDXRailProvider(system: system)
    }

    /// 內建常用車站（未設定 TDX 金鑰時的示範與預設值；有金鑰時會改用 TDX 完整清單）。
    static func builtinStations(for system: RailSystem) -> [RailStation] {
        switch system {
        case .tra:
            return [
                ("0900", "基隆"), ("0990", "松山"), ("1000", "臺北"), ("1010", "萬華"), ("1020", "板橋"),
                ("1080", "桃園"), ("1100", "中壢"), ("1210", "新竹"), ("3160", "苗栗"), ("3300", "臺中"),
                ("3360", "彰化"), ("4080", "嘉義"), ("4220", "臺南"), ("4400", "高雄"), ("5000", "屏東"),
                ("7000", "花蓮"), ("7190", "宜蘭"), ("6000", "臺東"),
            ].map { RailStation(id: $0.0, name: $0.1, city: nil) }
        case .thsr:
            return [
                ("0990", "南港"), ("1000", "台北"), ("1010", "板橋"), ("1020", "桃園"), ("1030", "新竹"),
                ("1035", "苗栗"), ("1040", "台中"), ("1043", "彰化"), ("1047", "雲林"), ("1050", "嘉義"),
                ("1060", "台南"), ("1070", "左營"),
            ].map { RailStation(id: $0.0, name: $0.1, city: nil) }
        }
    }
}
