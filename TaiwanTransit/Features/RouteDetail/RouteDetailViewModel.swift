import Foundation
import Observation

@MainActor
@Observable
final class RouteDetailViewModel {
    let route: BusRoute
    var detail: RouteDetail?
    var directionIndex = 0
    /// stopID → 到站狀態
    var arrivals: [String: ArrivalState] = [:]
    var vehicles: [BusVehicle] = []
    var isLoading = true
    var loadError: String?
    var arrivalError: String?
    var countdown = 0
    var lastUpdated: Date?
    var focusStopID: String?
    /// 區間車（例如紅7 的紅7區）：時刻表右側另外顯示它的到站時間；沒有區間車時為 nil
    var shortTurn: ShortTurnLink?
    /// 區間車 stopID → 到站狀態
    var shortTurnArrivals: [String: ArrivalState] = [:]
    /// 主線方向 → 地圖上區間車行駛的路段（深淺分段）
    private(set) var shortTurnSegments: [Int: ShortTurnRoutes.MapSegments] = [:]
    private let initialDirection: Int?

    init(route: BusRoute, focusStopID: String?, direction: Int?) {
        self.route = route
        self.focusStopID = focusStopID
        self.initialDirection = direction
    }

    private var provider: BusProvider { BusProviders.provider(for: route.source) }

    var displayRoute: BusRoute { detail?.route ?? route }

    var currentDirection: RouteDirection? {
        detail?.directions[safe: directionIndex]
    }

    /// 時刻表右側區間車那一格要顯示什麼
    enum ShortTurnCell: Hashable {
        /// 到站狀態（nil＝還在載入）
        case arrival(ArrivalState?)
        /// 區間車不停這一站
        case notServed
    }

    /// 收藏這一站時要一起加入的區間車站牌（區間車沒停這站就沒有）
    func favoriteCompanions(for stop: BusStop) -> [FavoritesStore.Entry] {
        guard let link = shortTurn, let dir = currentDirection?.direction,
              let sub = link.shortTurnStop(direction: dir, mainStopID: stop.id) else { return [] }
        return [FavoritesStore.Entry(route: link.route, stopID: sub.stop.id, stopName: sub.stop.name,
                                     direction: sub.direction, location: sub.stop.location)]
    }

    /// 目前方向某站的區間車到站狀態；這條路線沒有區間車時回 nil（時刻表只顯示一欄）
    func shortTurnCell(at stopID: String) -> ShortTurnCell? {
        guard let link = shortTurn, let dir = currentDirection?.direction else { return nil }
        guard let subID = link.shortTurnStopID(direction: dir, mainStopID: stopID) else { return .notServed }
        return .arrival(shortTurnArrivals[subID] ?? (lastUpdated == nil ? nil : .unknown))
    }

    func vehicles(at stopID: String) -> [BusVehicle] {
        let dir = currentDirection?.direction
        return vehicles.filter { $0.stopID == stopID && ($0.direction == nil || $0.direction == dir || dir == 2) }
    }

    var vehiclesOnMap: [BusVehicle] {
        let dir = currentDirection?.direction
        return vehicles.filter { $0.location != nil && ($0.direction == nil || $0.direction == dir || dir == 2) }
    }

    /// 地圖上的公車：位置與行駛方向。
    struct BusPin: Identifiable, Hashable {
        var plate: String
        var location: GeoPoint
        /// 行駛方向（度；正北為 0、順時針）；算不出來時為 nil
        var bearing: Double?
        /// 這筆位置的 GPS 時間
        var updatedAt: Date? = nil
        /// 車機回報的瞬間速度（公里／小時）
        var speed: Double? = nil
        var id: String { plate }
    }

    var busPins: [BusPin] {
        guard let dir = currentDirection else { return [] }
        let path = Self.orientedPath(of: dir)
        return vehiclesOnMap.compactMap { bus in
            guard let location = bus.location, location.isValid else { return nil }
            let bearing = Self.travelBearing(at: location, stopID: bus.stopID, heading: bus.heading,
                                             path: path, stops: dir.stops)
            return BusPin(plate: bus.plate, location: location, bearing: bearing, updatedAt: bus.updatedAt, speed: bus.speed)
        }
    }

    /// 路線線型，依行駛方向排好（TDX 線型的點序不一定和行駛方向相同，用站序判斷，反了就倒過來）。
    nonisolated static func orientedPath(of direction: RouteDirection) -> [GeoPoint] {
        let path = direction.shape.filter(\.isValid)
        let stops = direction.stops.map(\.location).filter(\.isValid)
        guard path.count >= 2, stops.count >= 2 else { return path }
        // 取路線中段的兩站（避開環狀線起訖站重疊），比較它們在線型上的位置
        let a = stops[stops.count / 4]
        let b = stops[max(stops.count * 3 / 4, stops.count / 4 + 1)]
        func nearestIndex(_ p: GeoPoint) -> Int {
            path.indices.min { path[$0].distance(to: p) < path[$1].distance(to: p) } ?? 0
        }
        return nearestIndex(a) > nearestIndex(b) ? path.reversed() : path
    }

    /// 公車所在位置的行駛方向：
    /// 1. 依行駛方向排好的線型上，離公車最近那一段的走向（300 公尺內）
    /// 2. 沒有線型時：公車所在站往下一站的方向
    /// 3. 都沒有時：車機回報的方位角
    nonisolated static func travelBearing(at point: GeoPoint, stopID: String?, heading: Double?,
                                          path: [GeoPoint], stops: [BusStop]) -> Double? {
        if let bearing = nearestSegmentBearing(path, to: point, within: 300) { return bearing }
        if let stopID, let i = stops.firstIndex(where: { $0.id == stopID }) {
            if i + 1 < stops.count, stops[i].location.isValid, stops[i + 1].location.isValid {
                return stops[i].location.bearing(to: stops[i + 1].location)
            }
            if i > 0, stops[i - 1].location.isValid, stops[i].location.isValid {
                return stops[i - 1].location.bearing(to: stops[i].location)
            }
        }
        return heading
    }

    /// 線型上離某點最近的一段（公尺內）的走向
    nonisolated static func nearestSegmentBearing(_ path: [GeoPoint], to point: GeoPoint, within maxDistance: Double) -> Double? {
        guard path.count >= 2 else { return nil }
        // 以該點為原點的平面座標（公尺），短距離內夠準
        let kx = 111_320 * cos(point.lat * .pi / 180)
        let ky = 110_540.0
        func xy(_ p: GeoPoint) -> (Double, Double) { ((p.lon - point.lon) * kx, (p.lat - point.lat) * ky) }
        var best: (distance: Double, index: Int)?
        for i in 0..<(path.count - 1) {
            let (ax, ay) = xy(path[i]), (bx, by) = xy(path[i + 1])
            let dx = bx - ax, dy = by - ay
            let length2 = dx * dx + dy * dy
            guard length2 > 0.01 else { continue }
            let t = max(0, min(1, -(ax * dx + ay * dy) / length2))
            let cx = ax + t * dx, cy = ay + t * dy
            let d = (cx * cx + cy * cy).squareRoot()
            if best == nil || d < best!.distance { best = (d, i) }
        }
        guard let best, best.distance <= maxDistance else { return nil }
        return path[best.index].bearing(to: path[best.index + 1])
    }

    func load() async {
        isLoading = true
        defer { isLoading = false }
        // 區間車的站序和主線一起下載
        async let shortTurnTask = Self.shortTurnDetail(for: route, provider: provider)
        do {
            let d = try await provider.routeDetail(for: route)
            if let (subRoute, subDetail) = await shortTurnTask,
               let link = ShortTurnLink(route: subRoute, main: d, shortTurn: subDetail) {
                shortTurn = link
                shortTurnSegments = Self.mapSegments(main: d, link: link)
            }
            detail = d
            if let f = focusStopID, let idx = d.directions.firstIndex(where: { $0.stops.contains { $0.id == f } }) {
                directionIndex = idx
            } else if let dir = initialDirection, let idx = d.directions.firstIndex(where: { $0.direction == dir }) {
                directionIndex = idx
            }
            loadError = nil
        } catch where !error.isCancellation {
            loadError = error.userMessage
        } catch {}
    }

    func refresh(reminders: ReminderManager? = nil) async {
        let link = shortTurn
        async let arrivalsTask = provider.arrivals(for: route)
        async let vehiclesTask = provider.vehicles(for: route)
        async let subArrivalsTask = Self.optionalArrivals(for: link?.route, provider: provider)
        async let subVehiclesTask = Self.optionalVehicles(for: link?.route, provider: provider)
        do {
            let list = try await arrivalsTask
            arrivals = Self.arrivalMap(list, routeProviderID: route.providerID)
            arrivalError = nil
            reminders?.update(with: list.keyed())
        } catch where !error.isCancellation {
            arrivalError = error.userMessage
        } catch {}
        if let link, let subList = await subArrivalsTask {
            shortTurnArrivals = Self.arrivalMap(subList, routeProviderID: link.route.providerID)
        }
        if let v = try? await vehiclesTask {
            // 區間車的公車也畫上去（換成主線的方向與站牌）
            var extra: [BusVehicle] = []
            if let link, let subVehicles = await subVehiclesTask { extra = link.mainLineVehicles(subVehicles) }
            let plates = Set(v.map(\.plate))
            vehicles = (v + extra.filter { !plates.contains($0.plate) }).sorted { $0.plate < $1.plate }
        }
        lastUpdated = Date()
    }

    /// 目前方向的地圖分段；沒有區間車（或這個方向區間車沒開）時為 nil，整條線照原樣畫
    var currentShortTurnSegments: ShortTurnRoutes.MapSegments? {
        currentDirection.flatMap { shortTurnSegments[$0.direction] }
    }

    /// 每個主線方向各算一次（線型投影比較花時間，不要每次重畫都算）
    nonisolated static func mapSegments(main: RouteDetail, link: ShortTurnLink) -> [Int: ShortTurnRoutes.MapSegments] {
        var result: [Int: ShortTurnRoutes.MapSegments] = [:]
        for dir in main.directions {
            guard let m = link.matches[dir.direction], let sub = link.shortTurnDirections[m.direction] else { continue }
            result[dir.direction] = ShortTurnRoutes.mapSegments(
                mainPath: orientedPath(of: dir), mainStops: dir.stops,
                subPath: orientedPath(of: sub), subStops: sub.stops, match: m.stops)
        }
        return result
    }

    /// stopID → 到站狀態（同站多筆取最早）
    nonisolated static func arrivalMap(_ list: [StopArrival], routeProviderID: String) -> [String: ArrivalState] {
        var map: [String: ArrivalState] = [:]
        for a in list where a.routeProviderID == routeProviderID {
            if let existing = map[a.stopID], existing.sortValue <= a.state.sortValue { continue }
            map[a.stopID] = a.state
        }
        return map
    }

    /// 主線的區間車與它的站序；沒有區間車或載入失敗回 nil（不影響主線）
    nonisolated private static func shortTurnDetail(for route: BusRoute, provider: BusProvider) async -> (BusRoute, RouteDetail)? {
        guard let sub = await provider.shortTurnRoute(for: route),
              let detail = try? await provider.routeDetail(for: sub) else { return nil }
        return (detail.route, detail)
    }

    nonisolated private static func optionalArrivals(for route: BusRoute?, provider: BusProvider) async -> [StopArrival]? {
        guard let route else { return nil }
        return try? await provider.arrivals(for: route)
    }

    nonisolated private static func optionalVehicles(for route: BusRoute?, provider: BusProvider) async -> [BusVehicle]? {
        guard let route else { return nil }
        return try? await provider.vehicles(for: route)
    }

    func run(interval: Int, reminders: ReminderManager) async {
        if detail == nil { await load() }
        guard detail != nil else { return }
        while !Task.isCancelled {
            await refresh(reminders: reminders)
            countdown = interval
            while countdown > 0 {
                try? await Task.sleep(nanoseconds: 1_000_000_000)
                if Task.isCancelled { return }
                countdown -= 1
            }
        }
    }

    /// 使用者附近（這個距離內）有站牌才自動定位到最近的站
    static let nearbyStopDistance: Double = 2_000

    /// 某方向上離使用者最近的站牌（太遠回傳 nil）
    nonisolated static func nearestStop(in direction: RouteDirection, to point: GeoPoint,
                                        within maxDistance: Double = nearbyStopDistance) -> BusStop? {
        direction.stops
            .filter(\.location.isValid)
            .map { ($0, $0.location.distance(to: point)) }
            .filter { $0.1 <= maxDistance }
            .min { $0.1 < $1.1 }?.0
    }

    /// 換方向時維持定位：已選的站換成另一個方向上的同一站；
    /// 原本沒有選站（或另一個方向沒有這站）時，改定位到使用者附近最近的站。
    func selectDirection(_ index: Int, userLocation: GeoPoint?) {
        guard let d = detail, d.directions.indices.contains(index), index != directionIndex else { return }
        let selected = currentDirection?.stops.first { $0.id == focusStopID }
        directionIndex = index
        guard let dir = currentDirection else { return }
        if let selected, let match = Self.counterpart(of: selected, in: dir) {
            focusStopID = match.id
        } else if let userLocation, let near = Self.nearestStop(in: dir, to: userLocation) {
            focusStopID = near.id
        } else {
            focusStopID = nil
        }
    }

    func switchDirection(userLocation: GeoPoint?) {
        guard let d = detail, d.directions.count > 1 else { return }
        selectDirection((directionIndex + 1) % d.directions.count, userLocation: userLocation)
    }

    /// 對向站牌的最遠距離（同名站找不到時，用位置找對面的站）
    static let counterpartDistance: Double = 600

    /// 另一個方向上的「同一站」：同站位代碼 → 同名（多個同名取最近）→ 附近的站。
    nonisolated static func counterpart(of stop: BusStop, in direction: RouteDirection,
                                        within maxDistance: Double = counterpartDistance) -> BusStop? {
        if let station = stop.stationID, !station.isEmpty,
           let same = direction.stops.first(where: { $0.stationID == station }) {
            return same
        }
        let sameName = direction.stops.filter { $0.name == stop.name }
        if sameName.count == 1 { return sameName[0] }
        if sameName.count > 1 {
            guard stop.location.isValid else { return sameName[0] }
            return sameName.min { $0.location.distance(to: stop.location) < $1.location.distance(to: stop.location) }
        }
        guard stop.location.isValid else { return nil }
        return nearestStop(in: direction, to: stop.location, within: maxDistance)
    }
}
