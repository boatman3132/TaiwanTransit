import Foundation

/// 雙北公車分流：有 TDX 金鑰時，臺北市（TPE）、新北市（NWT）路線的即時到站、車輛位置、站序、附近站牌、路線清單
/// 改查臺北市資料大平台（Data.Taipei）的公車動態檔案，不佔 TDX 流量。
/// 開放資料查不到（新路線、代碼對不上、平台故障）時回 nil，由呼叫端退回 TDX。
///
/// TDX 的路線、站牌代碼＝業管機關簡碼＋原系統代碼（臺北 307：RouteUID `TPE16111` ↔ 開放資料 route Id `16111`；
/// 站牌 `TPE` + StopID），所以兩邊可以直接互相轉換，收藏的 TDX 路線也能直接用。
enum TwinCityBus {
    struct Target {
        let city: TDXCity
        let store: TaipeiOpenDataStore
        let id: Int
    }

    /// 有開放資料可以分流的縣市
    static let cities: [TDXCity] = [.Taipei, .NewTaipei]

    static func store(for city: TDXCity) -> TaipeiOpenDataStore? {
        switch city {
        case .Taipei: return .shared
        case .NewTaipei: return .newTaipei
        default: return nil
        }
    }

    /// "TPE16111" → (臺北市, 16111)；不是雙北的代碼回 nil
    static func target(uid: String) -> Target? {
        guard let city = TDXCity(uid: uid), let store = store(for: city),
              let id = Int(uid.dropFirst(city.uidPrefix.count)) else { return nil }
        return Target(city: city, store: store, id: id)
    }

    /// "TPE123" → 123（前綴不符回 nil）
    static func rawID(_ uid: String, city: TDXCity) -> Int? {
        guard uid.uppercased().hasPrefix(city.uidPrefix) else { return nil }
        return Int(uid.dropFirst(city.uidPrefix.count))
    }

    // MARK: - 格式轉換

    /// 開放資料的路線 → TDX 格式（收藏、搜尋結果與 TDX 來源一致）
    static func tdxRoute(_ r: BusRoute, city: TDXCity) -> BusRoute {
        var route = r
        route.source = .tdx
        route.providerID = city.uidPrefix + r.providerID
        route.city = city.rawValue
        route.cityName = city.zhName
        return route
    }

    static func tdxStation(_ s: NearbyStation, city: TDXCity) -> NearbyStation {
        var station = s
        station.id = "\(city.uidPrefix)-\(s.id)"
        station.stops = s.stops.map { stop in
            var copy = stop
            copy.route = tdxRoute(stop.route, city: city)
            copy.stopID = city.uidPrefix + stop.stopID
            return copy
        }
        return station
    }

    /// 開放資料的站序 → TDX 格式（站牌代碼加前綴）；沒有這條路線回 nil
    static func directions(for route: BusRoute, target t: Target, data: TPStaticData) -> [RouteDirection]? {
        guard let dirs = data.stopsByRoute[t.id] else { return nil }
        let prefix = t.city.uidPrefix
        let result = dirs.keys.sorted().compactMap { dir -> RouteDirection? in
            guard let stops = dirs[dir], !stops.isEmpty else { return nil }
            let mapped = stops.map { s -> BusStop in
                var copy = s
                copy.id = prefix + s.id
                return copy
            }
            var headsign = route.headsign(direction: dir)
            if (dir == 0 && route.destination.isEmpty) || (dir == 1 && route.departure.isEmpty), let last = mapped.last {
                headsign = "往\(last.name)"
            }
            return RouteDirection(direction: dir, headsign: headsign, stops: mapped,
                                  shape: mapped.map(\.location).filter(\.isValid))
        }
        return result.isEmpty ? nil : result
    }

    /// 同名站位合併（臺北、新北兩份資料各自有站位，同一個路口會各出現一次）
    static func merge(_ list: [NearbyStation], limit: Int = 30) -> [NearbyStation] {
        var grouped: [String: NearbyStation] = [:]
        var order: [String] = []
        for s in list.sorted(by: { $0.distance < $1.distance }) {
            if var existing = grouped[s.name] {
                existing.signCount += s.signCount
                let known = Set(existing.stops.map(\.id))
                existing.stops.append(contentsOf: s.stops.filter { !known.contains($0.id) })
                grouped[s.name] = existing
            } else {
                grouped[s.name] = s
                order.append(s.name)
            }
        }
        return order.prefix(limit).compactMap { name in
            guard var s = grouped[name] else { return nil }
            s.stops.sort { $0.route.name.localizedStandardCompare($1.route.name) == .orderedAscending }
            return s
        }
    }

    // MARK: - 查詢（nil＝開放資料沒有，請改查 TDX）

    /// 某縣市的全部路線（TDX 格式），給 `TDXRouteIndex` 用
    static func routes(in city: TDXCity) async throws -> [BusRoute]? {
        guard let store = store(for: city) else { return nil }
        let data = try await store.loadStatic()
        guard !data.routes.isEmpty else { return nil }
        return data.routes.values.map { tdxRoute($0, city: city) }
    }

    /// 站序與路線軌跡都用開放資料。`needsShape` 為 true 表示有方向找不到軌跡（目前只用站牌連線），
    /// 呼叫端可以再向 TDX 補線型。
    static func routeDetail(for route: BusRoute) async throws -> (detail: RouteDetail, needsShape: Bool)? {
        guard let t = target(uid: route.providerID) else { return nil }
        async let shapesTask = try? t.store.loadShapes()
        let data = try await t.store.loadStatic()
        guard let directions = directions(for: route, target: t, data: data) else { return nil }
        let applied = applyShapes(await shapesTask?[t.id], to: directions)
        return (RouteDetail(route: route, directions: applied.directions), applied.missing)
    }

    /// 把開放資料的路線軌跡套到站序上（方向對得上、至少兩點才用）。
    /// `missing` 表示還有方向沒有軌跡。
    static func applyShapes(_ shapes: [Int: [GeoPoint]]?, to directions: [RouteDirection])
        -> (directions: [RouteDirection], missing: Bool) {
        var missing = false
        let result = directions.map { d -> RouteDirection in
            var copy = d
            if let points = shapes?[d.direction], points.count >= 2 {
                copy.shape = points
            } else {
                missing = true
            }
            return copy
        }
        return (result, missing)
    }

    /// 只要站序（不載入路線軌跡）
    static func stopSequences(for route: BusRoute) async throws -> [StopSequence]? {
        guard let t = target(uid: route.providerID) else { return nil }
        return directions(for: route, target: t, data: try await t.store.loadStatic())?
            .map { StopSequence(direction: $0.direction, stopIDs: $0.stops.map(\.id)) }
    }

    static func arrivals(for route: BusRoute) async throws -> [StopArrival]? {
        guard let t = target(uid: route.providerID) else { return nil }
        let estimates = try await t.store.loadEstimates()
        if let byStop = estimates[t.id], !byStop.isEmpty {
            let prefix = t.city.uidPrefix
            return BusTimetableStore.shared.fillIn(byStop, uid: route.providerID).map { sid, state in
                StopArrival(routeProviderID: route.providerID, stopID: prefix + String(sid), direction: nil, state: state)
            }
        }
        // 這時段沒有任何預估：路線確實存在就照實回空的，不必再問 TDX
        let data = try await t.store.loadStatic()
        return data.routes[t.id] != nil ? [] : nil
    }

    static func vehicles(for route: BusRoute) async throws -> [BusVehicle]? {
        guard let t = target(uid: route.providerID) else { return nil }
        let data = try await t.store.loadStatic()
        guard data.routes[t.id] != nil else { return nil }
        async let busesTask = t.store.loadBuses()
        async let eventsTask = t.store.loadEvents()
        let buses = (try? await busesTask) ?? []
        let events = (try? await eventsTask) ?? []
        let prefix = t.city.uidPrefix
        return TaipeiOpenDataProvider.vehicles(routeID: t.id, data: data, buses: buses, events: events).map { v in
            var copy = v
            copy.stopID = v.stopID.map { prefix + $0 }
            return copy
        }
    }

    /// 收藏站牌的到站時間：開放資料查得到的直接回，其餘（不是雙北、代碼對不上、平台故障）放在 `rest` 交給 TDX。
    /// 只讀即時到站檔，不載入站牌靜態資料（小工具記憶體有限）。
    static func arrivals(for refs: [StopRef]) async -> (found: [StopArrival], rest: [StopRef]) {
        var found: [StopArrival] = []
        var rest: [StopRef] = []
        let byCity = Dictionary(grouping: refs, by: { target(uid: $0.route.providerID)?.city })
        for (city, list) in byCity {
            guard let city, let store = store(for: city), let estimates = try? await store.loadEstimates() else {
                rest += list
                continue
            }
            var states: [Int: [Int: ArrivalState]] = [:]
            for rid in Set(list.compactMap { rawID($0.route.providerID, city: city) }) {
                guard let byStop = estimates[rid] else { continue }
                states[rid] = BusTimetableStore.shared.fillIn(byStop, uid: city.uidPrefix + String(rid))
            }
            for ref in list {
                if let rid = rawID(ref.route.providerID, city: city), let sid = rawID(ref.stopID, city: city),
                   let state = states[rid]?[sid] {
                    found.append(StopArrival(routeProviderID: ref.route.providerID, stopID: ref.stopID,
                                             direction: ref.direction, state: state))
                } else {
                    rest.append(ref)
                }
            }
        }
        return (found, rest)
    }

    /// 雙北的附近站牌（TDX 格式）；兩份資料都沒有站位（不在雙北、平台故障）時回空陣列
    static func nearbyStations(around point: GeoPoint, radius: Double) async -> [NearbyStation] {
        var all: [NearbyStation] = []
        for city in cities {
            guard let store = store(for: city), let data = try? await store.loadStatic() else { continue }
            all += TaipeiOpenDataProvider.nearby(point: point, radius: radius, data: data)
                .map { tdxStation($0, city: city) }
        }
        return merge(all)
    }
}

// MARK: - 雙北 YouBike 2.0 開放資料

/// 新北市資料開放平台（data.ntpc.gov.tw）YouBike 2.0 即時資料原始格式。
enum NTPCYouBikeRaw {
    struct Station: Decodable {
        var sno: FlexString
        var sna: String?
        var ar: String?
        var act: FlexString?
        var tot_quantity: FlexString?
        var sbi_quantity: FlexString?
        var bemp: FlexString?
        var yb2_quantity: FlexString?
        var eyb_quantity: FlexString?
        var lat: FlexString?
        var lng: FlexString?
        var mday: String?
    }
}

/// 新北市 YouBike 2.0（新北市資料開放平台，免金鑰，分頁下載，每頁 1000 站）。
enum NTPCYouBikeCache {
    static let datasetURL = URL(string: "https://data.ntpc.gov.tw/api/datasets/010e5b15-3823-4b20-b401-b1cf000550c5/json")!
    static let pageSize = 1000
    /// 最多下載幾頁（目前約 1,600 站，2 頁）
    static let maxPages = 6

    static func pageURL(_ page: Int) -> URL {
        var c = URLComponents(url: datasetURL, resolvingAgainstBaseURL: false)!
        c.queryItems = [URLQueryItem(name: "page", value: String(page)), URLQueryItem(name: "size", value: String(pageSize))]
        return c.url!
    }

    private static let file = OpenDataFileCache { try await download { try await HTTPClient.get($0) } }

    static func stations(maxAge: TimeInterval = BikeDataAge.live) async throws -> [NTPCYouBikeRaw.Station] {
        try await file.value(maxAge: maxAge)
    }

    /// 前兩頁同時下載（目前剛好兩頁），第二頁也滿了才繼續往後抓
    static func download(get: @escaping @Sendable (URL) async throws -> Data) async throws -> [NTPCYouBikeRaw.Station] {
        @Sendable func load(_ page: Int) async throws -> [NTPCYouBikeRaw.Station] {
            try HTTPClient.decode([NTPCYouBikeRaw.Station].self, from: try await get(pageURL(page)))
        }
        async let first = load(0)
        async let second = load(1)
        var last = try await second
        var all = try await first + last
        var page = 2
        while last.count == pageSize, page < maxPages {
            last = try await load(page)
            all += last
            page += 1
        }
        return all
    }
}

/// 雙北 YouBike：臺北市資料大平台（一個檔案）＋新北市資料開放平台（分頁），站點位置與即時數量都不經過 TDX。
/// 站點代碼一律 `ybk-<sno>`（兩市的 sno 不重複：臺北 5001…、新北 5002…）。
enum TwinCityYouBike {
    static let taipeiPart = "taipei-youbike"
    static let newTaipeiPart = "ntpc-youbike"
    static let parts = [taipeiPart, newTaipeiPart]

    private static let ntpcTimeFormatter: DateFormatter = {
        let f = DateFormatter()
        f.locale = Locale(identifier: "en_US_POSIX")
        f.timeZone = Fmt.taipeiTimeZone
        f.dateFormat = "yyyyMMdd'T'HHmmss"
        return f
    }()

    static func stations(part: String) async throws -> [BikeStation] {
        switch part {
        case taipeiPart:
            return try await TaipeiYouBikeProvider.locations(YouBikeCache.stations())
        case newTaipeiPart:
            return try await NTPCYouBikeCache.stations().compactMap(location)
        default:
            throw TransitError.notFound
        }
    }

    /// 雙北某點附近的即時數量；兩市分開查，一邊失敗不影響另一邊（兩邊都失敗才丟錯）
    static func availability(around point: GeoPoint, radius: Double,
                             maxAge: TimeInterval = BikeDataAge.live) async throws -> [String: BikeAvailability] {
        let needsTaipei = await OpenDataYouBike.isNeeded(taipeiPart, around: point, radius: radius)
        let needsNewTaipei = await OpenDataYouBike.isNeeded(newTaipeiPart, around: point, radius: radius)
        async let taipeiTask = needsTaipei ? YouBikeCache.stations(maxAge: maxAge) : []
        async let ntpcTask = needsNewTaipei ? NTPCYouBikeCache.stations(maxAge: maxAge) : []
        var result: [String: BikeAvailability] = [:]
        var firstError: Error?
        do {
            for s in TaipeiYouBikeProvider.map(try await taipeiTask, around: point, radius: radius, limit: .max) {
                result[s.id] = BikeAvailability(availableBikes: s.availableBikes, generalBikes: nil, electricBikes: nil,
                                                emptyDocks: s.emptyDocks, isActive: s.isActive, updatedAt: s.updatedAt)
            }
        } catch { firstError = error }
        do {
            result.merge(availability(try await ntpcTask, around: point, radius: radius)) { a, _ in a }
        } catch { firstError = firstError ?? error }
        if result.isEmpty, let firstError { throw firstError }
        return result
    }

    static func location(_ s: NTPCYouBikeRaw.Station) -> BikeStation? {
        let p = GeoPoint(lat: s.lat?.double ?? 0, lon: s.lng?.double ?? 0)
        guard p.isValid else { return nil }
        return .location(id: "ybk-\(s.sno.value)", name: BikeProviders.cleanName(s.sna ?? s.sno.value),
                         address: s.ar?.trimmed ?? "", location: p, capacity: s.tot_quantity?.int, systemName: "YouBike 2.0")
    }

    static func availability(_ raw: [NTPCYouBikeRaw.Station], around point: GeoPoint, radius: Double) -> [String: BikeAvailability] {
        var result: [String: BikeAvailability] = [:]
        for s in raw {
            let p = GeoPoint(lat: s.lat?.double ?? 0, lon: s.lng?.double ?? 0)
            guard p.isValid, p.distance(to: point) <= radius else { continue }
            result["ybk-\(s.sno.value)"] = BikeAvailability(
                availableBikes: s.sbi_quantity?.int ?? 0,
                generalBikes: s.yb2_quantity?.int,
                electricBikes: s.eyb_quantity?.int,
                emptyDocks: s.bemp?.int ?? 0,
                isActive: (s.act?.value ?? "1") == "1",
                updatedAt: s.mday.flatMap { ntpcTimeFormatter.date(from: $0) })
        }
        return result
    }
}
