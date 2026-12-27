import Foundation

/// 各縣市政府免金鑰的 YouBike 2.0 即時開放資料（站點位置與即時數量都在同一個檔案），不經過 TDX。
///
/// | 縣市 | 來源 | 更新 |
/// |---|---|---|
/// | 臺北、新北 | 見 `TwinCityYouBike` | 1／5 分鐘 |
/// | 桃園 | 桃園市政府資料開放平台（data.gov.tw 28228） | 即時 |
/// | 臺中 | 臺中市政府資料開放平台（data.gov.tw 136781） | 10 分鐘 |
/// | 高雄 | 高雄市政府開放資料 API（data.gov.tw 173477） | 1 分鐘 |
///
/// 新竹市只有每年更新一次的站點清單、其他縣市沒有自己的即時資料，仍查 TDX。
/// 站點代碼一律 `ybk-<sno>`，各縣市的 sno 開頭不同（臺北 5001、新北 5002、桃園 5003、臺中 5006、高雄 5012）不會重複。
enum OpenDataYouBike {
    /// 縣市範圍：地圖不在附近就不下載那份資料。取自 2026-12 各縣市站點的實際範圍再往外約 3 公里；
    /// 新站點超出範圍時只是那一站不更新數量（站點清單仍會顯示），之後調整範圍即可。
    struct Region: Sendable {
        let minLat: Double, maxLat: Double, minLon: Double, maxLon: Double

        /// 以 point 為中心、半徑 radius 公尺的圓是否碰到這個範圍
        func covers(_ point: GeoPoint, radius: Double) -> Bool {
            let dLat = radius / 111_000
            let dLon = radius / (111_000 * max(0.2, cos(point.lat * .pi / 180)))
            return point.lat + dLat >= minLat && point.lat - dLat <= maxLat
                && point.lon + dLon >= minLon && point.lon - dLon <= maxLon
        }
    }

    /// 有自己即時開放資料的縣市（雙北另外處理）
    struct Feed: Sendable {
        let city: TDXCity
        let part: String
        let url: URL
        /// 一個或多個矩形（縣市形狀不規則時分成幾塊，避免涵蓋到鄰近縣市）
        let regions: [Region]

        func covers(_ point: GeoPoint, radius: Double) -> Bool {
            regions.contains { $0.covers(point, radius: radius) }
        }
    }

    static let taoyuan = Feed(
        city: .Taoyuan, part: "tao-youbike",
        url: URL(string: "https://opendata.tycg.gov.tw/api/dataset/5ca2bfc7-9ace-4719-88ae-4034b9a5a55c/resource/08274d61-edbe-419d-8fcc-7a643831283d/download")!,
        regions: [Region(minLat: 24.76, maxLat: 25.15, minLon: 120.99, maxLon: 121.44)])
    static let taichung = Feed(
        city: .Taichung, part: "txg-youbike",
        url: URL(string: "https://newdatacenter.taichung.gov.tw/api/v1/no-auth/resource.download?rid=bf0fee92-9980-418c-a095-2eacf2eb49f6")!,
        regions: [Region(minLat: 23.99, maxLat: 24.46, minLon: 120.47, maxLon: 121.04)])
    static let kaohsiung = Feed(
        city: .Kaohsiung, part: "khh-youbike",
        url: URL(string: "https://openapi.kcg.gov.tw/Api/Service/Get/b4dd9c40-9027-4125-8666-06bef1756092")!,
        regions: [
            Region(minLat: 22.44, maxLat: 22.95, minLon: 120.14, maxLon: 120.62),
            // 北邊只有甲仙一站，單獨一塊，免得涵蓋到臺南
            Region(minLat: 23.05, maxLat: 23.11, minLon: 120.55, maxLon: 120.62),
        ])

    static let feeds = [taoyuan, taichung, kaohsiung]
    /// 雙北的範圍（含邊界緩衝）
    static let twinCity = Region(minLat: 24.60, maxLat: 25.35, minLon: 121.25, maxLon: 122.05)

    /// 走開放資料、不查 TDX 的縣市
    static let cities: Set<TDXCity> = Set(TwinCityBus.cities + feeds.map(\.city))
    /// 站點位置分成哪幾份（雙北兩份＋各縣市一份）
    static let parts: [String] = TwinCityYouBike.parts + feeds.map(\.part)

    static func feed(part: String) -> Feed? { feeds.first { $0.part == part } }

    // MARK: - 查詢

    static func stations(part: String) async throws -> [BikeStation] {
        if TwinCityYouBike.parts.contains(part) { return try await TwinCityYouBike.stations(part: part) }
        guard let feed = feed(part: part) else { throw TransitError.notFound }
        return try await OpenYouBikeCache.stations(feed).compactMap(location)
    }

    /// 某點附近的即時數量：只下載附近有站點的縣市；各縣市分開查，一邊失敗不影響其他（全部失敗才丟錯）。
    /// `maxAge`：幾秒內下載過的檔案可以直接用。
    /// 不在任何有開放資料的縣市附近時回空的。
    static func availability(around point: GeoPoint, radius: Double,
                             maxAge: TimeInterval = BikeDataAge.live) async throws -> [String: BikeAvailability] {
        var feeds: [Feed] = []
        for feed in Self.feeds where feed.covers(point, radius: radius) {
            if await isNeeded(feed.part, around: point, radius: radius) { feeds.append(feed) }
        }
        let useTwinCity = twinCity.covers(point, radius: radius)
        var result: [String: BikeAvailability] = [:]
        var firstError: Error?
        if useTwinCity {
            do { result.merge(try await TwinCityYouBike.availability(around: point, radius: radius, maxAge: maxAge)) { a, _ in a } }
            catch { firstError = error }
        }
        await withTaskGroup(of: Result<[String: BikeAvailability], Error>.self) { group in
            for feed in feeds {
                group.addTask {
                    do {
                        let raw = try await OpenYouBikeCache.stations(feed, maxAge: maxAge)
                        return .success(availability(raw, around: point, radius: radius))
                    } catch { return .failure(error) }
                }
            }
            for await r in group {
                switch r {
                case .success(let a): result.merge(a) { a, _ in a }
                case .failure(let e): firstError = firstError ?? e
                }
            }
        }
        if result.isEmpty, let firstError { throw firstError }
        return result
    }

    /// 要不要下載這一份：手機裡的站點清單說這份在範圍內一站都沒有，就不必抓
    /// （縣市範圍是方形，在臺北市中心也會碰到新北的範圍）。還沒有站點清單時照抓。
    static func isNeeded(_ part: String, around point: GeoPoint, radius: Double,
                         index: BikeStationIndex = .shared) async -> Bool {
        await index.hasStations(part, near: point, radius: radius) ?? true
    }

    /// 這個點附近有沒有開放資料可查（有的話就不必問 TDX）
    static func covers(_ point: GeoPoint, radius: Double) -> Bool {
        twinCity.covers(point, radius: radius) || feeds.contains { $0.covers(point, radius: radius) }
    }

    // MARK: - 轉換（純函式）

    private static let timeFormatter: DateFormatter = {
        let f = DateFormatter()
        f.locale = Locale(identifier: "en_US_POSIX")
        f.timeZone = Fmt.taipeiTimeZone
        f.dateFormat = "yyyyMMddHHmmss"
        return f
    }()

    /// 三種包法：直接是陣列（臺中）、`{"retVal":[…]}`（桃園）、`{"data":{"retVal":[…]}}`（高雄）
    static func decode(_ data: Data) throws -> [OpenYouBikeRaw.Station] {
        if let list = try? HTTPClient.decode([OpenYouBikeRaw.Station].self, from: data) { return list }
        if let wrapped = try? HTTPClient.decode(OpenYouBikeRaw.Wrapped.self, from: data),
           let list = wrapped.retVal ?? wrapped.data?.retVal {
            return list
        }
        throw TransitError.badResponse
    }

    static func location(_ s: OpenYouBikeRaw.Station) -> BikeStation? {
        guard let p = s.point else { return nil }
        return .location(id: "ybk-\(s.sno.value)", name: BikeProviders.cleanName(s.sna ?? s.sno.value),
                         address: s.ar?.trimmed ?? "", location: p, capacity: s.tot?.int, systemName: "YouBike 2.0")
    }

    static func availability(_ raw: [OpenYouBikeRaw.Station], around point: GeoPoint, radius: Double) -> [String: BikeAvailability] {
        var result: [String: BikeAvailability] = [:]
        for s in raw {
            guard let p = s.point, p.distance(to: point) <= radius else { continue }
            result["ybk-\(s.sno.value)"] = BikeAvailability(
                availableBikes: s.sbi?.int ?? 0,
                generalBikes: s.sbi_detail?.yb2,
                electricBikes: s.sbi_detail?.eyb,
                emptyDocks: s.bemp?.int ?? 0,
                isActive: (s.act?.value ?? "1") == "1",
                updatedAt: s.mday.flatMap { timeFormatter.date(from: $0) })
        }
        return result
    }
}

/// 各縣市 YouBike 2.0 開放資料共同格式（欄位名稱與 YouBike 官方一致；型別、`sbi_detail` 寫法各縣市不同）。
enum OpenYouBikeRaw {
    struct Wrapped: Decodable {
        struct Inner: Decodable { var retVal: [Station]? }
        var retVal: [Station]?
        var data: Inner?
    }

    struct Station: Decodable {
        var sno: FlexString
        var sna: String?
        var ar: String?
        var act: FlexString?
        var tot: FlexString?
        var sbi: FlexString?
        var bemp: FlexString?
        var lat: FlexString?
        var lng: FlexString?
        var mday: String?
        var sbi_detail: Detail?

        var point: GeoPoint? {
            let p = GeoPoint(lat: lat?.double ?? 0, lon: lng?.double ?? 0)
            return p.isValid ? p : nil
        }
    }

    /// 可借車輛細分：`{"yb2":"14","eyb":"9"}`（桃園、高雄）或 `"4,0"`（臺中，依序 2.0、2.0E）
    struct Detail: Decodable, Hashable {
        var yb2: Int?
        var eyb: Int?

        private enum Keys: String, CodingKey { case yb2, eyb }

        init(yb2: Int?, eyb: Int?) {
            self.yb2 = yb2
            self.eyb = eyb
        }

        init(from decoder: Decoder) throws {
            if let c = try? decoder.container(keyedBy: Keys.self) {
                yb2 = (try? c.decode(FlexString.self, forKey: .yb2))?.int
                eyb = (try? c.decode(FlexString.self, forKey: .eyb))?.int
                return
            }
            let s = (try? decoder.singleValueContainer().decode(String.self)) ?? ""
            let parts = s.split(separator: ",").map { Int($0.trimmingCharacters(in: .whitespaces)) }
            yb2 = parts.first ?? nil
            eyb = parts.count > 1 ? parts[1] : nil
        }
    }
}

/// 即時數量多新才可以用（秒）
enum BikeDataAge {
    /// 地圖、確認站點：整份檔案 30 秒內重用
    static let live: TimeInterval = 30
    /// 規劃路線：3 分鐘內的數量先拿來挑站，不必等下載；挑好後再用最新的確認（見 `BikeNavigator`）
    static let recent: TimeInterval = 180
}

/// 一份開放資料檔案的記憶體快取：還夠新就重用；同時多個請求只下載一次
/// （規劃路線時，地圖、借車站、還車站會同時要同一個檔案，各抓一份會互搶頻寬）。
actor OpenDataFileCache<Value: Sendable> {
    private let load: @Sendable () async throws -> Value
    private let now: @Sendable () -> Date
    private var cached: (date: Date, value: Value)?
    private var task: Task<Value, Error>?

    init(now: @escaping @Sendable () -> Date = { Date() }, load: @escaping @Sendable () async throws -> Value) {
        self.now = now
        self.load = load
    }

    /// `maxAge`：幾秒內下載過的可以直接用
    func value(maxAge: TimeInterval = BikeDataAge.live) async throws -> Value {
        if let cached, now().timeIntervalSince(cached.date) < maxAge { return cached.value }
        if let task { return try await task.value }
        let task = Task { [load] in try await load() }
        self.task = task
        defer { self.task = nil }
        let value = try await task.value
        cached = (now(), value)
        return value
    }
}

/// 桃園、臺中、高雄各一份
enum OpenYouBikeCache {
    private static let files = Dictionary(uniqueKeysWithValues: OpenDataYouBike.feeds.map { feed in
        (feed.part, OpenDataFileCache { try OpenDataYouBike.decode(try await HTTPClient.get(feed.url)) })
    })

    static func stations(_ feed: OpenDataYouBike.Feed, maxAge: TimeInterval = BikeDataAge.live) async throws -> [OpenYouBikeRaw.Station] {
        guard let file = files[feed.part] else { throw TransitError.notFound }
        return try await file.value(maxAge: maxAge)
    }
}
