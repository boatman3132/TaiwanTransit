import Foundation

/// 公車資料來源。
enum BusSource: String, Codable, Hashable, Sendable {
    /// 臺北市公車動態開放資料（免金鑰）
    case taipeiOpenData
    /// 交通部 TDX 運輸資料流通服務（需金鑰，全台）
    case tdx

    var displayName: String {
        switch self {
        case .taipeiOpenData: return "臺北市開放資料"
        case .tdx: return "TDX 全台資料"
        }
    }
}

/// 路線資訊頁面上的一列資料，例如「營運業者：大都會客運」。
struct InfoItem: Codable, Hashable, Identifiable, Sendable {
    var title: String
    var value: String
    var id: String { title }

    var url: URL? {
        guard value.hasPrefix("http") else { return nil }
        return URL(string: value)
    }
}

/// 公車路線。
struct BusRoute: Codable, Hashable, Identifiable, Sendable {
    var source: BusSource
    /// 資料來源內的路線代碼（臺北開放資料：route Id；TDX：RouteUID）
    var providerID: String
    var name: String
    var departure: String
    var destination: String
    /// TDX 縣市代碼（例如 Taipei、NewTaipei、InterCity）
    var city: String
    var cityName: String
    var operatorName: String
    var details: [InfoItem] = []

    var id: String { "\(source.rawValue):\(providerID)" }

    /// 方向顯示文字，0 = 去程（往終點），1 = 返程（往起點）。
    func headsign(direction: Int) -> String {
        switch direction {
        case 0: return destination.isEmpty ? "去程" : "往\(destination)"
        case 1: return departure.isEmpty ? "返程" : "往\(departure)"
        default: return "環狀線"
        }
    }

    var endpointsText: String {
        if departure.isEmpty && destination.isEmpty { return cityName }
        return "\(departure) ⇄ \(destination)"
    }
}

/// 公車站牌（單一路線、單一方向上的一個站位）。
struct BusStop: Codable, Hashable, Identifiable, Sendable {
    var id: String
    var name: String
    var location: GeoPoint
    var sequence: Int
    var stationID: String?
}

/// 路線的一個行駛方向。
struct RouteDirection: Hashable, Identifiable, Sendable {
    var direction: Int
    var headsign: String
    var stops: [BusStop]
    var shape: [GeoPoint]
    var id: Int { direction }
}

struct RouteDetail: Hashable, Sendable {
    var route: BusRoute
    var directions: [RouteDirection]
}

extension BusStop {
    /// 虛擬站：公車動態系統在國道、快速道路上設的定位點，公車不停靠，例如「國道3號50Km(虛擬站不停靠)」
    var isVirtual: Bool { name.contains("虛擬站") }
}

/// 路線頁略過的站（虛擬站、官方標「不停靠」的站）：記下每一站換成哪一個實際停靠的站。
struct SkippedStops: Hashable, Sendable {
    /// 方向 → 略過的站 ID → 前一個實際停靠的站 ID（前面沒有站就用下一個）
    private(set) var replacements: [Int: [String: String]] = [:]

    /// 拿掉站序裡不停靠的站（預設是虛擬站）；整個方向都不停靠時不動。線型不動：沒有軌跡的路線用站牌連線時，國道上的轉折還是照虛擬站的位置畫。
    static func remove(from detail: RouteDetail, where isSkipped: (BusStop, Int) -> Bool = { stop, _ in stop.isVirtual }) -> (detail: RouteDetail, skipped: SkippedStops) {
        var detail = detail
        var skipped = SkippedStops()
        for i in detail.directions.indices {
            let stops = detail.directions[i].stops
            let direction = detail.directions[i].direction
            let real = stops.filter { !isSkipped($0, direction) }
            guard real.count < stops.count, let first = real.first else { continue }
            var map: [String: String] = [:]
            var previous = first.id
            for stop in stops {
                if isSkipped(stop, direction) { map[stop.id] = previous } else { previous = stop.id }
            }
            skipped.replacements[direction] = map
            detail.directions[i].stops = real
        }
        return (detail, skipped)
    }

    func realStopID(for stopID: String, direction: Int?) -> String {
        if let direction, let id = replacements[direction]?[stopID] { return id }
        return replacements.values.lazy.compactMap { $0[stopID] }.first ?? stopID
    }

    /// 回報在略過的站的公車改列在前一個實際停靠的站（剛離開那一站），時刻表上才看得到這台車
    func relocate(_ vehicles: [BusVehicle]) -> [BusVehicle] {
        guard !replacements.isEmpty else { return vehicles }
        return vehicles.map { bus in
            guard let stopID = bus.stopID else { return bus }
            let real = realStopID(for: stopID, direction: bus.direction)
            guard real != stopID else { return bus }
            var copy = bus
            copy.stopID = real
            copy.isAtStop = false
            return copy
        }
    }
}

/// 預估到站狀態。
enum ArrivalState: Codable, Hashable, Sendable {
    /// 預估秒數
    case seconds(Int)
    /// 尚未發車（可能附下一班發車時間）
    case notDeparted(Date?)
    /// 尚未發車，依公告時刻表推算的班次
    case scheduled(ScheduledArrival)
    /// 交管不停靠
    case noStop
    /// 末班車已過
    case lastBusPassed
    /// 今日未營運
    case notOperating
    /// 無資料
    case unknown
}

struct StopArrival: Hashable, Sendable {
    var routeProviderID: String
    var stopID: String
    var direction: Int?
    var state: ArrivalState
}

/// 路線上的公車。
struct BusVehicle: Hashable, Identifiable, Sendable {
    var plate: String
    var direction: Int?
    var location: GeoPoint?
    /// 公車目前所在（或剛離開）的站牌
    var stopID: String?
    var isAtStop: Bool
    /// 低地板／無障礙車輛
    var isAccessible: Bool
    var heading: Double?
    /// 這筆位置的 GPS 時間（資料可能晚 10～30 秒才拿到，推算目前位置時要扣掉）
    var updatedAt: Date? = nil
    /// 車機回報的瞬間速度（公里／小時）
    var speed: Double? = nil
    /// 車機回報在 `stopID` 這一站進站（`isAtStop`）或離站的時間；只有雙北開放資料才有
    var stopTime: Date? = nil
    var id: String { plate }
}

/// 公車動態資料的時間格式
enum BusDataTime {
    private static let taipei: DateFormatter = {
        let f = DateFormatter()
        f.locale = Locale(identifier: "en_US_POSIX")
        f.timeZone = TimeZone(identifier: "Asia/Taipei")
        f.dateFormat = "yyyy-MM-dd HH:mm:ss"
        return f
    }()
    private static let iso = ISO8601DateFormatter()

    /// 臺北市資料的「2026-11-29 12:53:56」（臺灣時間）或 TDX 的 ISO 8601（2026-11-29T12:53:56+08:00）
    static func parse(_ text: String?) -> Date? {
        guard let text = text?.trimmingCharacters(in: .whitespaces), !text.isEmpty else { return nil }
        if text.contains("T") { return iso.date(from: text) }
        return taipei.date(from: text.replacingOccurrences(of: "/", with: "-"))
    }
}

/// 站位上的一條路線（附近站牌、站牌詳細頁使用）。
struct StationRouteStop: Codable, Hashable, Identifiable, Sendable {
    var route: BusRoute
    var stopID: String
    var stopName: String
    var direction: Int
    /// 公車在此站的行進方位角（度，正北 0、順時針）；由前後站位置推算，沒有站序資料時為 nil
    var heading: Double? = nil
    /// 下一站名稱（終點站為 nil）
    var nextStopName: String? = nil
    /// 實體站牌位置（同名站位合併後，用來分辨馬路兩側的站牌）
    var signLocation: GeoPoint? = nil
    var id: String { "\(route.id)#\(stopID)" }
    var headsign: String { route.headsign(direction: direction) }
    var ref: StopRef { StopRef(route: route, stopID: stopID, direction: direction) }
}

/// 附近站位（同名站牌合併）。
struct NearbyStation: Hashable, Identifiable, Sendable {
    var id: String
    var name: String
    var location: GeoPoint
    var distance: Double
    /// 合併的實體站牌數
    var signCount: Int
    var stops: [StationRouteStop]
}

/// 路線一個方向依序停靠的站牌代碼（起訖站查詢用來判斷先到哪一站）。
struct StopSequence: Hashable, Sendable {
    var direction: Int
    var stopIDs: [String]
}

/// 查詢到站時間用的參照（路線 + 站牌 + 方向）。
struct StopRef: Codable, Hashable, Sendable {
    var route: BusRoute
    var stopID: String
    var direction: Int
}

/// 到站時間查表用 key。
struct ArrivalKey: Hashable, Sendable {
    var routeProviderID: String
    var stopID: String
}

extension Array where Element == StopArrival {
    /// 以 (路線, 站牌) 建立查表；同站多筆（子路線）時取最早到站。
    func keyed() -> [ArrivalKey: ArrivalState] {
        var map: [ArrivalKey: ArrivalState] = [:]
        for a in self {
            let k = ArrivalKey(routeProviderID: a.routeProviderID, stopID: a.stopID)
            if let existing = map[k], existing.sortValue <= a.state.sortValue { continue }
            map[k] = a.state
        }
        return map
    }
}
