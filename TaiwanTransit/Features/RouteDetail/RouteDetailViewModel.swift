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
        do {
            let d = try await provider.routeDetail(for: route)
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
        async let arrivalsTask = provider.arrivals(for: route)
        async let vehiclesTask = provider.vehicles(for: route)
        do {
            let list = try await arrivalsTask
            var map: [String: ArrivalState] = [:]
            for a in list where a.routeProviderID == route.providerID {
                if let existing = map[a.stopID], existing.sortValue <= a.state.sortValue { continue }
                map[a.stopID] = a.state
            }
            arrivals = map
            arrivalError = nil
            reminders?.update(with: list.keyed())
        } catch where !error.isCancellation {
            arrivalError = error.userMessage
        } catch {}
        if let v = try? await vehiclesTask { vehicles = v }
        lastUpdated = Date()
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
