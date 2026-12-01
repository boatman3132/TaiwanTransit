import Foundation

/// TDX API 原始格式（欄位一律寬鬆解析，缺欄位不致整批失敗）。
enum TDXRaw {
    struct TokenResponse: Decodable {
        var access_token: String
        var expires_in: Int?
    }

    struct Name: Decodable, Hashable {
        var Zh_tw: String?
        var En: String?
        var zh: String { (Zh_tw ?? En ?? "").trimmed }
    }

    struct Position: Decodable, Hashable {
        var PositionLon: Double?
        var PositionLat: Double?
        var point: GeoPoint? {
            guard let lat = PositionLat, let lon = PositionLon else { return nil }
            let p = GeoPoint(lat: lat, lon: lon)
            return p.isValid ? p : nil
        }
    }

    // MARK: Bus

    struct Operator: Decodable {
        var OperatorName: Name?
    }

    struct Route: Decodable {
        var RouteUID: String
        var RouteName: Name
        var DepartureStopNameZh: String?
        var DestinationStopNameZh: String?
        var Operators: [Operator]?
        var City: String?
        var TicketPriceDescriptionZh: String?
        var FareBufferZoneDescriptionZh: String?
        var RouteMapImageUrl: String?
    }

    struct Stop: Decodable {
        var StopUID: String
        var StopName: Name
        var StopSequence: Int?
        var StopPosition: Position?
        var StationID: String?
    }

    struct StopOfRoute: Decodable {
        var RouteUID: String
        var SubRouteUID: String?
        var Direction: Int?
        var Stops: [Stop]
    }

    struct Shape: Decodable {
        var RouteUID: String?
        var SubRouteUID: String?
        var Direction: Int?
        var Geometry: String?
    }

    struct ETA: Decodable {
        var StopUID: String?
        var RouteUID: String?
        var Direction: Int?
        var EstimateTime: Int?
        var StopStatus: Int?
        var NextBusTime: String?
        var PlateNumb: String?
    }

    struct A1: Decodable {
        var PlateNumb: String?
        var RouteUID: String?
        var Direction: Int?
        var BusPosition: Position?
        var Azimuth: Double?
        var Speed: Double?
        var GPSTime: String?
        var DutyStatus: Int?
    }

    struct A2: Decodable {
        var PlateNumb: String?
        var RouteUID: String?
        var Direction: Int?
        var StopUID: String?
        var A2EventType: Int?
    }

    struct StationStop: Decodable {
        var StopUID: String
        var StopName: Name?
        var RouteUID: String
        var RouteName: Name?
    }

    struct Station: Decodable {
        var StationUID: String
        var StationName: Name
        var StationPosition: Position?
        var Stops: [StationStop]?
    }

    // MARK: Bike

    struct BikeStation: Decodable {
        var StationUID: String
        var StationName: Name
        var StationPosition: Position?
        var StationAddress: Name?
        var BikesCapacity: Int?
        var ServiceType: Int?
    }

    struct BikeAvailabilityDetail: Decodable {
        var GeneralBikes: Int?
        var ElectricBikes: Int?
    }

    struct BikeAvailability: Decodable {
        var StationUID: String
        var ServiceStatus: Int?
        var AvailableRentBikes: Int?
        var AvailableReturnBikes: Int?
        var AvailableRentBikesDetail: BikeAvailabilityDetail?
        var UpdateTime: String?
    }
}

/// TDX 縣市代碼。
enum TDXCity: String, CaseIterable, Codable, Hashable, Identifiable, Sendable {
    case Taipei, NewTaipei, Taoyuan, Taichung, Tainan, Kaohsiung
    case Keelung, Hsinchu, HsinchuCounty, MiaoliCounty, ChanghuaCounty, NantouCounty
    case YunlinCounty, ChiayiCounty, Chiayi, PingtungCounty, YilanCounty, HualienCounty
    case TaitungCounty, KinmenCounty, PenghuCounty, LienchiangCounty
    case InterCity

    var id: String { rawValue }

    var zhName: String {
        switch self {
        case .Taipei: return "臺北市"
        case .NewTaipei: return "新北市"
        case .Taoyuan: return "桃園市"
        case .Taichung: return "臺中市"
        case .Tainan: return "臺南市"
        case .Kaohsiung: return "高雄市"
        case .Keelung: return "基隆市"
        case .Hsinchu: return "新竹市"
        case .HsinchuCounty: return "新竹縣"
        case .MiaoliCounty: return "苗栗縣"
        case .ChanghuaCounty: return "彰化縣"
        case .NantouCounty: return "南投縣"
        case .YunlinCounty: return "雲林縣"
        case .ChiayiCounty: return "嘉義縣"
        case .Chiayi: return "嘉義市"
        case .PingtungCounty: return "屏東縣"
        case .YilanCounty: return "宜蘭縣"
        case .HualienCounty: return "花蓮縣"
        case .TaitungCounty: return "臺東縣"
        case .KinmenCounty: return "金門縣"
        case .PenghuCounty: return "澎湖縣"
        case .LienchiangCounty: return "連江縣"
        case .InterCity: return "公路客運"
        }
    }

    /// TDX UID 前綴（例如 TPE10723 → Taipei）
    var uidPrefix: String {
        switch self {
        case .Taipei: return "TPE"
        case .NewTaipei: return "NWT"
        case .Taoyuan: return "TAO"
        case .Taichung: return "TXG"
        case .Tainan: return "TNN"
        case .Kaohsiung: return "KHH"
        case .Keelung: return "KEE"
        case .Hsinchu: return "HSZ"
        case .HsinchuCounty: return "HSQ"
        case .MiaoliCounty: return "MIA"
        case .ChanghuaCounty: return "CHA"
        case .NantouCounty: return "NAN"
        case .YunlinCounty: return "YUN"
        case .ChiayiCounty: return "CYQ"
        case .Chiayi: return "CYI"
        case .PingtungCounty: return "PIF"
        case .YilanCounty: return "ILA"
        case .HualienCounty: return "HUA"
        case .TaitungCounty: return "TTT"
        case .KinmenCounty: return "KIN"
        case .PenghuCounty: return "PEN"
        case .LienchiangCounty: return "LIE"
        case .InterCity: return "THB"
        }
    }

    init?(uid: String) {
        let prefix = String(uid.prefix(3)).uppercased()
        guard let match = TDXCity.allCases.first(where: { $0.uidPrefix == prefix }) else { return nil }
        self = match
    }

    /// 公車 API 路徑片段：City/Taipei 或 InterCity
    var busPathComponent: String {
        self == .InterCity ? "InterCity" : "City/\(rawValue)"
    }

    static let defaultSelection: [TDXCity] = [.Taipei, .NewTaipei, .InterCity]
}

enum TDXCitySettings {
    private static let key = "tdx.cities"

    static func load() -> [TDXCity] {
        let raw = AppGroup.defaults.stringArray(forKey: key) ?? []
        let cities = raw.compactMap(TDXCity.init(rawValue:))
        return cities.isEmpty ? TDXCity.defaultSelection : cities
    }

    static func save(_ cities: [TDXCity]) {
        AppGroup.defaults.set(cities.map(\.rawValue), forKey: key)
    }
}
