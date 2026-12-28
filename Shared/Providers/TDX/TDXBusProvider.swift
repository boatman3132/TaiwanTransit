import Foundation

/// TDX 資料轉換（純函式，方便單元測試）。
enum TDXMapper {
    static func route(_ r: TDXRaw.Route, fallbackCity: TDXCity? = nil) -> BusRoute {
        let city = TDXCity(uid: r.RouteUID) ?? r.City.flatMap(TDXCity.init(rawValue:)) ?? fallbackCity
        let operators = (r.Operators ?? []).compactMap { $0.OperatorName?.zh }.filter { !$0.isEmpty }
        var details: [InfoItem] = []
        if !operators.isEmpty { details.append(InfoItem(title: "營運業者", value: operators.joined(separator: "、"))) }
        if let t = r.TicketPriceDescriptionZh?.trimmed, !t.isEmpty { details.append(InfoItem(title: "票價", value: t)) }
        if let b = r.FareBufferZoneDescriptionZh?.trimmed, !b.isEmpty { details.append(InfoItem(title: "分段緩衝區", value: b)) }
        if let u = r.RouteMapImageUrl?.trimmed, !u.isEmpty { details.append(InfoItem(title: "路線圖", value: u)) }
        return BusRoute(
            source: .tdx,
            providerID: r.RouteUID,
            name: r.RouteName.zh,
            departure: r.DepartureStopNameZh?.trimmed ?? "",
            destination: r.DestinationStopNameZh?.trimmed ?? "",
            city: city?.rawValue ?? "",
            cityName: city?.zhName ?? "",
            operatorName: operators.first ?? "",
            details: details
        )
    }

    static func directions(route: BusRoute, stopOfRoutes: [TDXRaw.StopOfRoute], shapes: [TDXRaw.Shape]) -> [RouteDirection] {
        var best: [Int: TDXRaw.StopOfRoute] = [:]
        for s in stopOfRoutes where s.RouteUID == route.providerID {
            let d = s.Direction ?? 0
            if (best[d]?.Stops.count ?? -1) < s.Stops.count { best[d] = s }
        }
        return best.keys.sorted().compactMap { d -> RouteDirection? in
            guard let sor = best[d], !sor.Stops.isEmpty else { return nil }
            let stops = sor.Stops
                .sorted { ($0.StopSequence ?? 0) < ($1.StopSequence ?? 0) }
                .map { s in
                    BusStop(id: s.StopUID, name: s.StopName.zh, location: s.StopPosition?.point ?? GeoPoint(lat: 0, lon: 0),
                            sequence: s.StopSequence ?? 0, stationID: s.StationID)
                }
            let shapeWKT = shapes.first(where: { ($0.Direction ?? d) == d && ($0.SubRouteUID == nil || $0.SubRouteUID == sor.SubRouteUID) })?.Geometry
                ?? shapes.first(where: { ($0.Direction ?? d) == d })?.Geometry
            let shape = shapeWKT.map(WKT.parsePoints) ?? []
            var headsign = route.headsign(direction: d)
            if (d == 0 && route.destination.isEmpty) || (d == 1 && route.departure.isEmpty), let last = stops.last {
                headsign = "往\(last.name)"
            }
            return RouteDirection(direction: d, headsign: headsign, stops: stops,
                                  shape: shape.count >= 2 ? shape : stops.map(\.location).filter(\.isValid))
        }
    }

    static func state(_ e: TDXRaw.ETA) -> ArrivalState {
        switch e.StopStatus ?? 0 {
        case 0:
            if let t = e.EstimateTime { return .seconds(max(0, t)) }
            return .notDeparted(Fmt.parseISO(e.NextBusTime))
        case 1: return .notDeparted(Fmt.parseISO(e.NextBusTime))
        case 2: return .noStop
        case 3: return .lastBusPassed
        case 4: return .notOperating
        default: return .unknown
        }
    }

    static func arrivals(_ list: [TDXRaw.ETA]) -> [StopArrival] {
        list.compactMap { e in
            guard let stop = e.StopUID, let route = e.RouteUID else { return nil }
            return StopArrival(routeProviderID: route, stopID: stop, direction: e.Direction, state: state(e))
        }
    }

    static func vehicles(a1: [TDXRaw.A1], a2: [TDXRaw.A2]) -> [BusVehicle] {
        var result: [String: BusVehicle] = [:]
        for e in a2 {
            guard let plate = e.PlateNumb?.trimmed, !plate.isEmpty, plate != "-1" else { continue }
            result[plate] = BusVehicle(plate: plate, direction: e.Direction, location: nil, stopID: e.StopUID,
                                       isAtStop: e.A2EventType == 1, isAccessible: false, heading: nil)
        }
        for b in a1 {
            guard let plate = b.PlateNumb?.trimmed, !plate.isEmpty, plate != "-1" else { continue }
            var v = result[plate] ?? BusVehicle(plate: plate, direction: b.Direction, location: nil, stopID: nil,
                                                isAtStop: false, isAccessible: false, heading: nil)
            v.location = b.BusPosition?.point
            v.heading = b.Azimuth
            v.speed = b.Speed
            v.updatedAt = BusDataTime.parse(b.GPSTime)
            if v.direction == nil { v.direction = b.Direction }
            result[plate] = v
        }
        return result.values.sorted { $0.plate < $1.plate }
    }

    /// 把站位資料轉成附近站牌；方向與起訖站需另外由路線、到站資料補上。
    static func stations(_ raw: [TDXRaw.Station], around point: GeoPoint, routes: [String: BusRoute],
                         directions: [ArrivalKey: Int], travel: [ArrivalKey: StopTravel] = [:]) -> [NearbyStation] {
        var grouped: [String: NearbyStation] = [:]
        var order: [String] = []
        let sorted = raw.compactMap { s -> (TDXRaw.Station, GeoPoint, Double)? in
            guard let p = s.StationPosition?.point else { return nil }
            return (s, p, p.distance(to: point))
        }.sorted { $0.2 < $1.2 }
        for (s, p, dist) in sorted {
            let stops: [StationRouteStop] = (s.Stops ?? []).compactMap { st in
                let route = routes[st.RouteUID] ?? BusRoute(
                    source: .tdx, providerID: st.RouteUID, name: st.RouteName?.zh ?? st.RouteUID,
                    departure: "", destination: "", city: TDXCity(uid: st.RouteUID)?.rawValue ?? "",
                    cityName: TDXCity(uid: st.RouteUID)?.zhName ?? "", operatorName: "")
                let key = ArrivalKey(routeProviderID: st.RouteUID, stopID: st.StopUID)
                let t = travel[key]
                // 方向以站序為準（站序裡找得到這個站牌），其次才用即時到站資料的方向
                let dir = t?.direction ?? directions[key] ?? 0
                return StationRouteStop(route: route, stopID: st.StopUID, stopName: st.StopName?.zh ?? s.StationName.zh,
                                        direction: dir, heading: t?.heading, nextStopName: t?.nextStopName, signLocation: p)
            }
            guard !stops.isEmpty else { continue }
            let name = s.StationName.zh
            if var existing = grouped[name] {
                existing.signCount += 1
                let known = Set(existing.stops.map(\.id))
                existing.stops.append(contentsOf: stops.filter { !known.contains($0.id) })
                grouped[name] = existing
            } else {
                grouped[name] = NearbyStation(id: s.StationUID, name: name, location: p, distance: dist, signCount: 1, stops: stops)
                order.append(name)
            }
        }
        return order.compactMap { name in
            guard var s = grouped[name] else { return nil }
            s.stops.sort { $0.route.name.localizedStandardCompare($1.route.name) == .orderedAscending }
            return s
        }
    }

    /// 組 OData 的 or 篩選條件。
    static func orFilter(_ clauses: [String]) -> String {
        clauses.joined(separator: " or ")
    }
}

/// TDX 公車（全台，需金鑰）。
///
/// 雙北路線（RouteUID 開頭 TPE、NWT）的站序、到站時間、車輛位置、附近站牌改查臺北市資料大平台的公車動態檔案
/// （`TwinCityBus`），不佔 TDX 流量；開放資料查不到或暫時故障時才退回 TDX。只有路線線型仍向 TDX 取（存在手機 7 天）。
final class TDXBusProvider: BusProvider, @unchecked Sendable {
    static let shared = TDXBusProvider()
    let source: BusSource = .tdx
    private let client: TDXClient
    private let index: TDXRouteIndex
    private let sequences: TDXStopSequenceStore

    init(client: TDXClient = .shared, index: TDXRouteIndex = .shared, sequences: TDXStopSequenceStore = .shared) {
        self.client = client
        self.index = index
        self.sequences = sequences
    }

    private func city(of route: BusRoute) -> TDXCity {
        TDXCity(rawValue: route.city) ?? TDXCity(uid: route.providerID) ?? .Taipei
    }

    /// 在本機路線索引搜尋（每個縣市的路線清單只下載一次），打字時不再呼叫 TDX。
    func searchRoutes(_ keyword: String) async throws -> [BusRoute] {
        try await index.search(keyword, in: TDXCitySettings.load())
    }

    /// 區間車在同縣市的本機路線索引裡找（不呼叫 API）
    func shortTurnRoute(for route: BusRoute) async -> BusRoute? {
        guard let list = try? await index.routes(in: city(of: route)) else { return nil }
        return ShortTurnRoutes.shortTurn(of: route, in: list)
    }

    func routeDetail(for route: BusRoute) async throws -> RouteDetail {
        let c = city(of: route)
        let name = TDXClient.segment(route.name)
        let filter = "RouteUID eq \(TDXClient.literal(route.providerID))"
        if let open = try? await TwinCityBus.routeDetail(for: route) {
            // 站序與路線軌跡都用開放資料；只有開放資料缺軌跡的路線才向 TDX 補，再查不到就用站牌連線
            guard open.needsShape else { return open.detail }
            let shapes: [TDXRaw.Shape] = (try? await client.get("basic/v2/Bus/Shape/\(c.busPathComponent)/\(name)",
                                                                query: ["$filter": filter])) ?? []
            return RouteDetail(route: route, directions: Self.applyShapes(shapes, to: open.detail.directions))
        }
        async let stopsTask: [TDXRaw.StopOfRoute] = client.get("basic/v2/Bus/StopOfRoute/\(c.busPathComponent)/\(name)", query: ["$filter": filter])
        async let shapesTask: [TDXRaw.Shape] = client.get("basic/v2/Bus/Shape/\(c.busPathComponent)/\(name)", query: ["$filter": filter])
        let stops = try await stopsTask
        let shapes = (try? await shapesTask) ?? []
        let directions = TDXMapper.directions(route: route, stopOfRoutes: stops, shapes: shapes)
        guard !directions.isEmpty else { throw TransitError.notFound }
        return RouteDetail(route: route, directions: directions)
    }

    /// 雙北路線用開放資料的站序，其他縣市用本機存的 TDX 站序（7 天內查過的路線不再呼叫 API）
    func stopSequences(for routes: [BusRoute]) async throws -> [String: [StopSequence]] {
        var result: [String: [StopSequence]] = [:]
        var rest: [BusRoute] = []
        for route in routes {
            if let open = try? await TwinCityBus.stopSequences(for: route) {
                result[route.id] = open
            } else {
                rest.append(route)
            }
        }
        for (city, list) in Dictionary(grouping: rest, by: { city(of: $0) }) {
            let entries = await sequences.entries(for: Set(list.map(\.providerID)), city: city)
            for route in list {
                guard let found = entries[route.providerID]?.sequences, !found.isEmpty else { continue }
                result[route.id] = found.map { StopSequence(direction: $0.direction, stopIDs: $0.stops.map(\.id)) }
            }
        }
        return result
    }

    /// 把 TDX 線型套到開放資料的站序上（同方向、至少兩點才用）
    static func applyShapes(_ shapes: [TDXRaw.Shape], to directions: [RouteDirection]) -> [RouteDirection] {
        directions.map { d in
            var copy = d
            if let wkt = shapes.first(where: { ($0.Direction ?? d.direction) == d.direction })?.Geometry {
                let points = WKT.parsePoints(wkt)
                if points.count >= 2 { copy.shape = points }
            }
            return copy
        }
    }

    func arrivals(for route: BusRoute) async throws -> [StopArrival] {
        if let open = try? await TwinCityBus.arrivals(for: route) { return open }
        let c = city(of: route)
        let raw: [TDXRaw.ETA] = try await client.get(
            "basic/v2/Bus/EstimatedTimeOfArrival/\(c.busPathComponent)/\(TDXClient.segment(route.name))",
            query: ["$filter": "RouteUID eq \(TDXClient.literal(route.providerID))"])
        return TDXMapper.arrivals(raw)
    }

    func vehicles(for route: BusRoute) async throws -> [BusVehicle] {
        if let open = try? await TwinCityBus.vehicles(for: route) { return open }
        let c = city(of: route)
        let name = TDXClient.segment(route.name)
        let filter = ["$filter": "RouteUID eq \(TDXClient.literal(route.providerID))"]
        async let a1Task: [TDXRaw.A1] = client.get("basic/v2/Bus/RealTimeByFrequency/\(c.busPathComponent)/\(name)", query: filter)
        async let a2Task: [TDXRaw.A2] = client.get("basic/v2/Bus/RealTimeNearStop/\(c.busPathComponent)/\(name)", query: filter)
        let a1 = (try? await a1Task) ?? []
        let a2 = (try? await a2Task) ?? []
        return TDXMapper.vehicles(a1: a1, a2: a2)
    }

    func nearbyStations(around point: GeoPoint, radius: Double) async throws -> [NearbyStation] {
        // 在雙北：直接用開放資料的站位（TDX 查附近站牌一次要好幾個請求）
        let open = await TwinCityBus.nearbyStations(around: point, radius: radius)
        if !open.isEmpty { return open }
        let spatial = String(format: "nearby(%.6f, %.6f, %d)", point.lat, point.lon, Int(radius))
        let stations: [TDXRaw.Station] = try await client.get("advanced/v2/Bus/Station/NearBy",
                                                                query: ["$spatialFilter": spatial, "$top": "40"])
        // 補路線起訖站與方向（依縣市分批查詢）
        let stationStops = stations.flatMap { $0.Stops ?? [] }
        let byCity = Dictionary(grouping: stationStops, by: { TDXCity(uid: $0.RouteUID) ?? .Taipei })
        var routes: [String: BusRoute] = [:]
        var directions: [ArrivalKey: Int] = [:]
        var travel: [ArrivalKey: StopTravel] = [:]
        for (city, stops) in byCity {
            let wanted = Set(stops.map(\.RouteUID))
            // 先用本機路線索引；索引裡沒有的（例如新路線）才呼叫 API
            if let list = try? await index.routes(in: city) {
                for r in list where wanted.contains(r.providerID) { routes[r.providerID] = r }
            }
            let routeUIDs = wanted.subtracting(routes.keys).sorted()
            for chunk in routeUIDs.chunked(into: 25) {
                let filter = TDXMapper.orFilter(chunk.map { "RouteUID eq \(TDXClient.literal($0))" })
                if let raw: [TDXRaw.Route] = try? await client.get("basic/v2/Bus/Route/\(city.busPathComponent)", query: ["$filter": filter]) {
                    for r in raw { routes[r.RouteUID] = TDXMapper.route(r, fallbackCity: city) }
                }
            }
            // 站序（存手機 7 天）：行進方向、下一站，也順便得到去返程
            let found = await sequences.travel(for: stops.map { ($0.RouteUID, $0.StopUID) }, city: city)
            travel.merge(found) { a, _ in a }
            // 站序裡找不到的站牌才用即時到站資料補方向
            let unresolved = stops.filter { found[ArrivalKey(routeProviderID: $0.RouteUID, stopID: $0.StopUID)] == nil }
            let stopUIDs = Array(Set(unresolved.map(\.StopUID))).sorted()
            for chunk in stopUIDs.chunked(into: 25) {
                let filter = TDXMapper.orFilter(chunk.map { "StopUID eq \(TDXClient.literal($0))" })
                if let raw: [TDXRaw.ETA] = try? await client.get("basic/v2/Bus/EstimatedTimeOfArrival/\(city.busPathComponent)",
                                                                  query: ["$filter": filter, "$select": "RouteUID,StopUID,Direction"]) {
                    for e in raw {
                        if let r = e.RouteUID, let s = e.StopUID, let d = e.Direction {
                            directions[ArrivalKey(routeProviderID: r, stopID: s)] = d
                        }
                    }
                }
            }
        }
        return TDXMapper.stations(stations, around: point, routes: routes, directions: directions, travel: travel)
    }

    func arrivals(for refs: [StopRef]) async throws -> [StopArrival] {
        // 雙北站牌先查開放資料，查不到的才問 TDX
        let (found, rest) = await TwinCityBus.arrivals(for: refs)
        guard !rest.isEmpty else { return found }
        let byCity = Dictionary(grouping: rest, by: { city(of: $0.route) })
        var result: [StopArrival] = found
        var firstError: Error?
        for (city, list) in byCity {
            for chunk in list.chunked(into: 20) {
                let filter = TDXMapper.orFilter(chunk.map {
                    "(RouteUID eq \(TDXClient.literal($0.route.providerID)) and StopUID eq \(TDXClient.literal($0.stopID)))"
                })
                do {
                    let raw: [TDXRaw.ETA] = try await client.get("basic/v2/Bus/EstimatedTimeOfArrival/\(city.busPathComponent)",
                                                                  query: ["$filter": filter])
                    result.append(contentsOf: TDXMapper.arrivals(raw))
                } catch {
                    firstError = firstError ?? error
                }
            }
        }
        if result.isEmpty, let firstError { throw firstError }
        return result
    }
}

extension Array {
    func chunked(into size: Int) -> [[Element]] {
        guard size > 0 else { return [self] }
        return stride(from: 0, to: count, by: size).map { Array(self[$0..<Swift.min($0 + size, count)]) }
    }
}
