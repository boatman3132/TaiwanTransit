import Foundation

struct BikeStation: Codable, Hashable, Identifiable, Sendable {
    var id: String
    var name: String
    var address: String
    var location: GeoPoint
    var distance: Double
    var availableBikes: Int
    var generalBikes: Int?
    var electricBikes: Int?
    var emptyDocks: Int
    var capacity: Int?
    var isActive: Bool
    var updatedAt: Date?
    var systemName: String
    /// 這次有查到可借／可還數量（查詢失敗時為 false，數量不可信，不可當成 0 台）
    var isAvailabilityKnown = true
    /// 數量來自上一次查到的資料時，是那次查詢的時間（nil＝這次剛查到的）
    var cachedAt: Date?
}

/// 某站的即時數量（可借車輛、可還空位）。
struct BikeAvailability: Hashable, Sendable {
    var availableBikes: Int
    var generalBikes: Int?
    var electricBikes: Int?
    var emptyDocks: Int
    var isActive: Bool
    var updatedAt: Date?
}

extension BikeStation {
    /// 只有位置與名稱、還不知道數量的站點（本機站點清單用）
    static func location(id: String, name: String, address: String, location: GeoPoint,
                         capacity: Int?, systemName: String) -> BikeStation {
        BikeStation(id: id, name: name, address: address, location: location, distance: 0,
                    availableBikes: 0, generalBikes: nil, electricBikes: nil, emptyDocks: 0, capacity: capacity,
                    isActive: true, updatedAt: nil, systemName: systemName, isAvailabilityKnown: false)
    }

    /// 填入剛查到的即時數量
    func applying(_ a: BikeAvailability) -> BikeStation {
        var s = self
        s.availableBikes = a.availableBikes
        s.generalBikes = a.generalBikes
        s.electricBikes = a.electricBikes
        s.emptyDocks = a.emptyDocks
        s.isActive = a.isActive
        s.updatedAt = a.updatedAt
        s.isAvailabilityKnown = true
        s.cachedAt = nil
        return s
    }
}

/// 公共自行車資料來源。站點位置很少變動，整份下載後存在手機（見 `BikeStationIndex`）；
/// 只有可借／可還數量需要即時查詢，而且只查地圖中心附近。
protocol BikeProvider: Sendable {
    /// 站點位置分成哪幾份下載（每份分開存在手機，缺哪份才下載哪份）
    var stationParts: [String] { get }
    /// 下載某一份的全部站點（位置、名稱、車位數；不含即時數量）
    func stations(part: String) async throws -> [BikeStation]
    /// 某點方圓 `radius` 公尺內各站的即時數量（站點 id → 數量）
    /// `maxAge`：幾秒內下載過的整市檔案可以直接用（只有開放資料會用到）
    func availability(around point: GeoPoint, radius: Double, maxAge: TimeInterval) async throws -> [String: BikeAvailability]
}

extension BikeProvider {
    func availability(around point: GeoPoint, radius: Double) async throws -> [String: BikeAvailability] {
        try await availability(around: point, radius: radius, maxAge: BikeDataAge.live)
    }
}

enum BikeProviders {
    static var `default`: BikeProvider {
        TDXCredentialsStore.hasCredentials ? TDXBikeProvider() : TaipeiYouBikeProvider.shared
    }

    /// 這個站點的資料來自縣市政府開放資料（`OpenDataYouBike`：雙北、桃園、臺中、高雄，代碼 `ybk-<sno>`），查即時數量不必經過 TDX
    static func isOpenData(stationID: String) -> Bool {
        stationID.hasPrefix("ybk-")
    }

    /// "YouBike2.0_捷運科技大樓站" → "捷運科技大樓站"
    static func cleanName(_ raw: String) -> String {
        var s = raw.trimmed
        for prefix in ["YouBike2.0_", "YouBike1.0_", "YouBike_"] where s.hasPrefix(prefix) {
            s = String(s.dropFirst(prefix.count))
        }
        return s
    }
}

// MARK: - 臺北市 YouBike 2.0（免金鑰）

enum YouBikeRaw {
    struct Station: Decodable {
        var sno: FlexString
        var sna: String?
        var ar: String?
        var act: FlexString?
        var Quantity: FlexString?
        var available_rent_bikes: FlexString?
        var available_return_bikes: FlexString?
        var latitude: FlexString?
        var longitude: FlexString?
        var srcUpdateTime: String?
    }
}

enum YouBikeCache {
    static let url = URL(string: "https://tcgbusfs.blob.core.windows.net/dotapp/youbike/v2/youbike_immediate.json")!
    private static let file = OpenDataFileCache {
        try HTTPClient.decode([YouBikeRaw.Station].self, from: try await HTTPClient.get(url))
    }

    static func stations(maxAge: TimeInterval = BikeDataAge.live) async throws -> [YouBikeRaw.Station] {
        try await file.value(maxAge: maxAge)
    }
}

/// 免金鑰：各縣市政府的 YouBike 2.0 開放資料（雙北、桃園、臺中、高雄，不經過 TDX；見 `OpenDataYouBike`）。
final class TaipeiYouBikeProvider: BikeProvider, @unchecked Sendable {
    static let shared = TaipeiYouBikeProvider()

    private static let timeFormatter: DateFormatter = {
        let f = DateFormatter()
        f.locale = Locale(identifier: "en_US_POSIX")
        f.timeZone = Fmt.taipeiTimeZone
        f.dateFormat = "yyyy-MM-dd HH:mm:ss"
        return f
    }()

    var stationParts: [String] { OpenDataYouBike.parts }

    func stations(part: String) async throws -> [BikeStation] {
        try await OpenDataYouBike.stations(part: part)
    }

    func availability(around point: GeoPoint, radius: Double, maxAge: TimeInterval) async throws -> [String: BikeAvailability] {
        try await OpenDataYouBike.availability(around: point, radius: radius, maxAge: maxAge)
    }

    /// 臺北市檔案 → 只有位置的站點清單
    static func locations(_ raw: [YouBikeRaw.Station]) -> [BikeStation] {
        raw.compactMap { s in
            let p = GeoPoint(lat: s.latitude?.double ?? 0, lon: s.longitude?.double ?? 0)
            guard p.isValid else { return nil }
            return .location(id: "ybk-\(s.sno.value)", name: BikeProviders.cleanName(s.sna ?? s.sno.value),
                             address: s.ar?.trimmed ?? "", location: p, capacity: s.Quantity?.int, systemName: "YouBike 2.0")
        }
    }

    static func map(_ raw: [YouBikeRaw.Station], around point: GeoPoint, radius: Double, limit: Int = 40) -> [BikeStation] {
        raw.compactMap { s -> BikeStation? in
            let p = GeoPoint(lat: s.latitude?.double ?? 0, lon: s.longitude?.double ?? 0)
            guard p.isValid else { return nil }
            let d = p.distance(to: point)
            guard d <= radius else { return nil }
            return BikeStation(
                id: "ybk-\(s.sno.value)",
                name: BikeProviders.cleanName(s.sna ?? s.sno.value),
                address: s.ar?.trimmed ?? "",
                location: p,
                distance: d,
                availableBikes: s.available_rent_bikes?.int ?? 0,
                generalBikes: nil,
                electricBikes: nil,
                emptyDocks: s.available_return_bikes?.int ?? 0,
                capacity: s.Quantity?.int,
                isActive: (s.act?.value ?? "1") == "1",
                updatedAt: s.srcUpdateTime.flatMap { timeFormatter.date(from: $0) },
                systemName: "YouBike 2.0"
            )
        }
        .sorted { $0.distance < $1.distance }
        .prefix(limit)
        .map { $0 }
    }
}

// MARK: - TDX 公共自行車（全台；有開放資料的縣市不查 TDX）

/// 有金鑰時的全台公共自行車。雙北、桃園、臺中、高雄的站點位置與即時數量改查縣市政府開放資料（`OpenDataYouBike`），
/// 不佔 TDX 流量；其他縣市（新竹、苗栗、彰化、嘉義、臺南、屏東、臺東、金門）才查 TDX。
final class TDXBikeProvider: BikeProvider, @unchecked Sendable {
    private let client: TDXClient

    init(client: TDXClient = .shared) {
        self.client = client
    }

    /// 有公共自行車的縣市（有開放資料的走開放資料，其餘每個縣市從 TDX 下載一份站點位置）
    static let bikeCities: [TDXCity] = [
        .Taipei, .NewTaipei, .Taoyuan, .Hsinchu, .HsinchuCounty, .MiaoliCounty, .Taichung, .ChanghuaCounty,
        .Chiayi, .ChiayiCounty, .Tainan, .Kaohsiung, .PingtungCounty, .TaitungCounty, .KinmenCounty,
    ]
    static let partPrefix = "tdx-"
    /// 站點清單只取需要的欄位，檔案小很多
    static let stationFields = "StationUID,StationName,StationPosition,StationAddress,BikesCapacity,ServiceType"
    static let availabilityFields = "StationUID,ServiceStatus,AvailableRentBikes,AvailableReturnBikes,AvailableRentBikesDetail,UpdateTime"

    /// 走開放資料、不查 TDX 的縣市
    static var openDataCities: Set<TDXCity> { OpenDataYouBike.cities }

    var stationParts: [String] {
        OpenDataYouBike.parts + Self.bikeCities.filter { !Self.openDataCities.contains($0) }.map { Self.partPrefix + $0.rawValue }
    }

    func stations(part: String) async throws -> [BikeStation] {
        if OpenDataYouBike.parts.contains(part) { return try await OpenDataYouBike.stations(part: part) }
        let city = part.hasPrefix(Self.partPrefix) ? String(part.dropFirst(Self.partPrefix.count)) : part
        let raw: [TDXRaw.BikeStation] = try await client.get("basic/v2/Bike/Station/City/\(city)",
                                                             query: ["$select": Self.stationFields])
        return raw.compactMap(Self.station)
    }

    /// 先查開放資料（只下載地圖附近縣市的檔案）；附近有開放資料的站點就不查 TDX
    /// （在這些縣市以外，或開放資料暫時查不到時才查 TDX）。
    /// 與沒有開放資料的縣市交界處（例如桃園／新竹），那一側的站點這時不會更新數量，地圖上沿用上一次查到的數量。
    func availability(around point: GeoPoint, radius: Double, maxAge: TimeInterval) async throws -> [String: BikeAvailability] {
        if let open = try? await OpenDataYouBike.availability(around: point, radius: radius, maxAge: maxAge), !open.isEmpty {
            return open
        }
        return try await tdxAvailability(around: point, radius: radius)
    }

    private func tdxAvailability(around point: GeoPoint, radius: Double) async throws -> [String: BikeAvailability] {
        let spatial = String(format: "nearby(%.6f, %.6f, %d)", point.lat, point.lon, Int(radius))
        let raw: [TDXRaw.BikeAvailability] = try await client.get(
            "advanced/v2/Bike/Availability/NearBy",
            query: ["$spatialFilter": spatial, "$select": Self.availabilityFields, "$top": "1000"])
        return Self.availability(raw)
    }

    static func station(_ s: TDXRaw.BikeStation) -> BikeStation? {
        guard let p = s.StationPosition?.point else { return nil }
        return .location(id: s.StationUID, name: BikeProviders.cleanName(s.StationName.zh),
                         address: s.StationAddress?.zh ?? "", location: p, capacity: s.BikesCapacity,
                         systemName: serviceName(s.ServiceType))
    }

    static func availability(_ raw: [TDXRaw.BikeAvailability]) -> [String: BikeAvailability] {
        Dictionary(raw.map { a in
            (a.StationUID, BikeAvailability(availableBikes: a.AvailableRentBikes ?? 0,
                                            generalBikes: a.AvailableRentBikesDetail?.GeneralBikes,
                                            electricBikes: a.AvailableRentBikesDetail?.ElectricBikes,
                                            emptyDocks: a.AvailableReturnBikes ?? 0,
                                            isActive: (a.ServiceStatus ?? 1) == 1,
                                            updatedAt: Fmt.parseISO(a.UpdateTime)))
        }, uniquingKeysWith: { a, _ in a })
    }

    static func serviceName(_ type: Int?) -> String {
        switch type {
        case 1: return "YouBike 1.0"
        case 2: return "YouBike 2.0"
        case 3: return "YouBike 2.0E"
        default: return "公共自行車"
        }
    }
}
