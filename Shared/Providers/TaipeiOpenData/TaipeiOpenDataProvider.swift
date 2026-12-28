import Foundation

/// 下載與快取雙北公車動態開放資料（臺北市資料大平台 Data.Taipei 提供，免金鑰）。
/// 臺北市（`blobbus/`）與新北市（`ntpcbus/`）兩份檔案格式完全相同，各用一個 store。
actor TaipeiOpenDataStore {
    /// 臺北市公車動態資訊（臺北市聯營公車）
    static let shared = TaipeiOpenDataStore(baseURL: URL(string: "https://tcgbusfs.blob.core.windows.net/blobbus/")!,
                                            cacheName: "TaipeiOpenData")
    /// 新北市公車動態資訊（同一個平台、同樣格式）
    static let newTaipei = TaipeiOpenDataStore(baseURL: URL(string: "https://tcgbusfs.blob.core.windows.net/ntpcbus/")!,
                                               cacheName: "NewTaipeiOpenData")

    /// 動態資料的最短更新間隔（秒）
    static let dynamicTTL: TimeInterval = 15
    /// 靜態資料（路線、站牌）快取時間
    static let staticTTL: TimeInterval = 24 * 3600

    nonisolated let baseURL: URL
    nonisolated let cacheName: String

    private var staticData: TPStaticData?
    private var staticTask: Task<TPStaticData, Error>?

    private var estimates: (date: Date, value: [Int: [Int: ArrivalState]])?
    private var estimatesTask: Task<[Int: [Int: ArrivalState]], Error>?

    /// 路線軌跡（約 3 MB 壓縮檔，存磁碟一天；只有開路線頁才讀，小工具不會載入）
    private var shapes: (date: Date, value: [Int: [Int: [GeoPoint]]])?
    private var shapesTask: Task<[Int: [Int: [GeoPoint]]], Error>?

    private var buses: (date: Date, value: [TPRaw.Bus])?
    private var events: (date: Date, value: [TPRaw.BusEvent])?

    init(baseURL: URL, cacheName: String) {
        self.baseURL = baseURL
        self.cacheName = cacheName
    }

    private nonisolated var cacheDir: URL {
        let dir = AppGroup.cacheDirectory.appendingPathComponent(cacheName, isDirectory: true)
        try? FileManager.default.createDirectory(at: dir, withIntermediateDirectories: true)
        return dir
    }

    /// 下載 .gz 檔並解壓；靜態檔案會存到磁碟，下載失敗時退回舊快取。
    nonisolated func fetch(_ name: String, diskTTL: TimeInterval?) async throws -> Data {
        let cacheURL = cacheDir.appendingPathComponent(name)
        if let ttl = diskTTL,
           let attrs = try? FileManager.default.attributesOfItem(atPath: cacheURL.path),
           let modified = attrs[.modificationDate] as? Date,
           Date().timeIntervalSince(modified) < ttl,
           let cached = try? Data(contentsOf: cacheURL),
           let unzipped = try? Gunzip.decompress(cached) {
            return unzipped
        }
        do {
            let raw = try await HTTPClient.get(baseURL.appendingPathComponent(name))
            let unzipped = try Gunzip.decompress(raw)
            if diskTTL != nil { try? raw.write(to: cacheURL, options: .atomic) }
            return unzipped
        } catch {
            if diskTTL != nil, let cached = try? Data(contentsOf: cacheURL), let unzipped = try? Gunzip.decompress(cached) {
                return unzipped
            }
            throw error
        }
    }

    func loadStatic() async throws -> TPStaticData {
        if let s = staticData, Date().timeIntervalSince(s.loadedAt) < Self.staticTTL { return s }
        if let task = staticTask { return try await task.value }
        let task = Task.detached(priority: .userInitiated) { [self] () throws -> TPStaticData in
            async let r = self.fetch("GetRoute.gz", diskTTL: TaipeiOpenDataStore.staticTTL)
            async let s = self.fetch("GetStop.gz", diskTTL: TaipeiOpenDataStore.staticTTL)
            async let l = self.fetch("GetStopLocation.gz", diskTTL: TaipeiOpenDataStore.staticTTL)
            return try TPParser.buildStatic(routeData: try await r, stopData: try await s, locationData: try await l)
        }
        staticTask = task
        defer { staticTask = nil }
        let value = try await task.value
        staticData = value
        return value
    }

    func loadEstimates() async throws -> [Int: [Int: ArrivalState]] {
        if let e = estimates, Date().timeIntervalSince(e.date) < Self.dynamicTTL { return e.value }
        if let task = estimatesTask { return try await task.value }
        let task = Task.detached(priority: .userInitiated) { [self] () throws -> [Int: [Int: ArrivalState]] in
            let data = try await self.fetch("GetEstimateTime.gz", diskTTL: nil)
            return try TPParser.parseEstimates(data)
        }
        estimatesTask = task
        defer { estimatesTask = nil }
        let value = try await task.value
        estimates = (Date(), value)
        return value
    }

    /// route Id → 方向 → 線型座標
    func loadShapes() async throws -> [Int: [Int: [GeoPoint]]] {
        if let s = shapes, Date().timeIntervalSince(s.date) < Self.staticTTL { return s.value }
        if let task = shapesTask { return try await task.value }
        let task = Task.detached(priority: .userInitiated) { [self] () throws -> [Int: [Int: [GeoPoint]]] in
            let data = try await self.fetch("GetBusShape.gz", diskTTL: TaipeiOpenDataStore.staticTTL)
            return try TPParser.parseShapes(data)
        }
        shapesTask = task
        defer { shapesTask = nil }
        let value = try await task.value
        shapes = (Date(), value)
        return value
    }

    func loadBuses() async throws -> [TPRaw.Bus] {
        if let b = buses, Date().timeIntervalSince(b.date) < Self.dynamicTTL { return b.value }
        let data = try await fetch("GetBusData.gz", diskTTL: nil)
        let value = try HTTPClient.decode(TPRaw.Envelope<TPRaw.Bus>.self, from: data).BusInfo
        buses = (Date(), value)
        return value
    }

    func loadEvents() async throws -> [TPRaw.BusEvent] {
        if let e = events, Date().timeIntervalSince(e.date) < Self.dynamicTTL { return e.value }
        let data = try await fetch("GetBusEvent.gz", diskTTL: nil)
        let value = try HTTPClient.decode(TPRaw.Envelope<TPRaw.BusEvent>.self, from: data).BusInfo
        events = (Date(), value)
        return value
    }
}

/// 臺北市公車開放資料（免金鑰，涵蓋臺北市聯營公車，含大部分雙北共營路線）。
final class TaipeiOpenDataProvider: BusProvider, @unchecked Sendable {
    static let shared = TaipeiOpenDataProvider()
    let source: BusSource = .taipeiOpenData
    private let store: TaipeiOpenDataStore

    init(store: TaipeiOpenDataStore = .shared) {
        self.store = store
    }

    func searchRoutes(_ keyword: String) async throws -> [BusRoute] {
        let data = try await store.loadStatic()
        return Array(RouteSearchRanking.rank(Array(data.routes.values), keyword: keyword).prefix(120))
    }

    func shortTurnRoute(for route: BusRoute) async -> BusRoute? {
        guard let data = try? await store.loadStatic() else { return nil }
        return ShortTurnRoutes.shortTurn(of: route, in: Array(data.routes.values))
    }

    func routeDetail(for route: BusRoute) async throws -> RouteDetail {
        async let shapesTask = try? store.loadShapes()
        let data = try await store.loadStatic()
        guard let rid = Int(route.providerID), let dirs = data.stopsByRoute[rid] else { throw TransitError.notFound }
        let fresh = data.routes[rid] ?? route
        let directions = dirs.keys.sorted().compactMap { dir -> RouteDirection? in
            guard let stops = dirs[dir], !stops.isEmpty else { return nil }
            return RouteDirection(direction: dir, headsign: fresh.headsign(direction: dir), stops: stops,
                                  shape: stops.map(\.location).filter(\.isValid))
        }
        // 有路線軌跡就用軌跡，沒有就維持站牌連線
        let applied = TwinCityBus.applyShapes(await shapesTask?[rid], to: directions)
        return RouteDetail(route: fresh, directions: applied.directions)
    }

    func stopSequences(for routes: [BusRoute]) async throws -> [String: [StopSequence]] {
        let data = try await store.loadStatic()
        var result: [String: [StopSequence]] = [:]
        for route in routes {
            guard let rid = Int(route.providerID), let dirs = data.stopsByRoute[rid] else { continue }
            result[route.id] = dirs.map { StopSequence(direction: $0.key, stopIDs: $0.value.map(\.id)) }
        }
        return result
    }

    func arrivals(for route: BusRoute) async throws -> [StopArrival] {
        guard let rid = Int(route.providerID) else { return [] }
        let estimates = try await store.loadEstimates()
        let states = BusTimetableStore.shared.fillIn(estimates[rid] ?? [:], uid: "TPE\(rid)")
        return states.map { stopID, state in
            StopArrival(routeProviderID: route.providerID, stopID: String(stopID), direction: nil, state: state)
        }
    }

    func vehicles(for route: BusRoute) async throws -> [BusVehicle] {
        guard let rid = Int(route.providerID) else { return [] }
        let data = try await store.loadStatic()
        async let busesTask = store.loadBuses()
        async let eventsTask = store.loadEvents()
        let buses = (try? await busesTask) ?? []
        let events = (try? await eventsTask) ?? []
        return Self.vehicles(routeID: rid, data: data, buses: buses, events: events)
    }

    static func vehicles(routeID rid: Int, data: TPStaticData, buses: [TPRaw.Bus], events: [TPRaw.BusEvent]) -> [BusVehicle] {
        func matches(_ raw: FlexString?) -> Bool {
            guard let v = raw?.int else { return false }
            return data.routeID(forVehicleRouteID: v) == rid
        }
        func accessible(_ raw: FlexString?) -> Bool {
            let v = raw?.value ?? ""
            return v == "1" || v == "2"
        }

        var result: [String: BusVehicle] = [:]
        for e in events where matches(e.RouteID) {
            guard let plate = e.BusID?.value.trimmed, !plate.isEmpty else { continue }
            result[plate] = BusVehicle(plate: plate, direction: e.GoBack?.int, location: nil,
                                       stopID: e.StopID?.value, isAtStop: e.CarOnStop?.value == "1",
                                       isAccessible: accessible(e.CarType), heading: nil,
                                       stopTime: BusDataTime.parse(e.DataTime?.value))
        }
        for b in buses where matches(b.RouteID) {
            guard let plate = b.BusID?.value.trimmed, !plate.isEmpty else { continue }
            let point = GeoPoint(lat: b.Latitude?.double ?? 0, lon: b.Longitude?.double ?? 0)
            var v = result[plate] ?? BusVehicle(plate: plate, direction: b.GoBack?.int, location: nil, stopID: nil,
                                                isAtStop: false, isAccessible: accessible(b.CarType), heading: nil)
            if point.isValid { v.location = point }
            if v.direction == nil || !(0...1).contains(v.direction!) { v.direction = b.GoBack?.int }
            if let az = b.Azimuth?.double, az >= 0, az <= 360 { v.heading = az }
            if let speed = b.Speed?.double, speed >= 0, speed < 150 { v.speed = speed }
            v.updatedAt = BusDataTime.parse(b.DataTime?.value)
            if v.stopID == nil, point.isValid, let dir = v.direction, let stops = data.stopsByRoute[rid]?[dir] {
                v.stopID = stops.min(by: { $0.location.distance(to: point) < $1.location.distance(to: point) })?.id
            }
            result[plate] = v
        }
        return result.values.sorted { $0.plate < $1.plate }
    }

    func nearbyStations(around point: GeoPoint, radius: Double) async throws -> [NearbyStation] {
        let data = try await store.loadStatic()
        return Self.nearby(point: point, radius: radius, data: data)
    }

    static func nearby(point: GeoPoint, radius: Double, data: TPStaticData, limit: Int = 30) -> [NearbyStation] {
        let candidates = data.locations
            .map { ($0, $0.point.distance(to: point)) }
            .filter { $0.1 <= radius }
            .sorted { $0.1 < $1.1 }

        var grouped: [String: NearbyStation] = [:]
        var order: [String] = []
        for (loc, dist) in candidates {
            let stops: [StationRouteStop] = (data.stopsByLocation[loc.id] ?? []).compactMap { sid in
                guard let meta = data.stopMeta[sid], let route = data.routes[meta.routeID] else { return nil }
                var stop = StationRouteStop(route: route, stopID: String(sid), stopName: meta.name, direction: meta.direction)
                stop.signLocation = loc.point
                if let seq = data.stopsByRoute[meta.routeID]?[meta.direction],
                   let i = seq.firstIndex(where: { $0.id == stop.stopID }) {
                    let info = StationDirectionGrouping.travelInfo(stops: seq, at: i)
                    stop.heading = info.heading
                    stop.nextStopName = info.next
                }
                return stop
            }
            guard !stops.isEmpty else { continue }
            let name = loc.name.isEmpty ? (stops.first?.stopName ?? "站牌") : loc.name
            if var existing = grouped[name] {
                existing.signCount += 1
                let known = Set(existing.stops.map(\.id))
                existing.stops.append(contentsOf: stops.filter { !known.contains($0.id) })
                grouped[name] = existing
            } else {
                grouped[name] = NearbyStation(id: "tpe-\(loc.id)", name: name, location: loc.point, distance: dist,
                                              signCount: 1, stops: stops)
                order.append(name)
            }
            if order.count >= limit { break }
        }
        return order.compactMap { name in
            guard var s = grouped[name] else { return nil }
            s.stops.sort { $0.route.name.localizedStandardCompare($1.route.name) == .orderedAscending }
            return s
        }
    }

    func arrivals(for refs: [StopRef]) async throws -> [StopArrival] {
        let estimates = try await store.loadEstimates()
        var states: [Int: [Int: ArrivalState]] = [:]
        for rid in Set(refs.compactMap { Int($0.route.providerID) }) {
            states[rid] = BusTimetableStore.shared.fillIn(estimates[rid] ?? [:], uid: "TPE\(rid)")
        }
        return refs.compactMap { ref in
            guard let rid = Int(ref.route.providerID), let sid = Int(ref.stopID) else { return nil }
            let state = states[rid]?[sid] ?? .unknown
            return StopArrival(routeProviderID: ref.route.providerID, stopID: ref.stopID, direction: ref.direction, state: state)
        }
    }
}
