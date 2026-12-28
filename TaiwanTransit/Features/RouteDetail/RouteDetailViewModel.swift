import Foundation
import Observation

@MainActor
@Observable
final class RouteDetailViewModel {
    let route: BusRoute
    /// 畫面上的站序：不含虛擬站，也不含接下來的班次都不會停的站
    var detail: RouteDetail?
    /// 含「不停靠」的站：恢復停靠時才放得回去
    @ObservationIgnored var fullDetail: RouteDetail?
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
    /// 定位的站變成不停靠、自動換到旁邊的站的次數（畫面用來移動地圖）
    private(set) var unservedFocusMoves = 0
    /// 區間車（例如紅7 的紅7區）：時刻表右側另外顯示它的到站時間；沒有區間車時為 nil
    var shortTurn: ShortTurnLink?
    /// 區間車 stopID → 到站狀態
    var shortTurnArrivals: [String: ArrivalState] = [:]
    /// 主線方向 → 地圖上區間車行駛的路段（深淺分段）
    private(set) var shortTurnSegments: [Int: ShortTurnRoutes.MapSegments] = [:]
    /// 使用者點選了定位的站：顯示下一班到這站與後面各站還要多久（自動定位的站不算）
    private(set) var showsTripForecast = false
    /// 主線、區間車上一次查到的公車（站牌還沒換掉略過的站），算混合預估用
    @ObservationIgnored private var reportedVehicles: [BusVehicle] = []
    @ObservationIgnored private var shortTurnReportedVehicles: [BusVehicle] = []
    /// 區間車的車牌（推算主線的下一班時不算）
    private var shortTurnPlates: Set<String> = []
    private let initialDirection: Int?
    /// 主線、區間車略過的虛擬站（地圖與時刻表都不顯示）
    @ObservationIgnored private var skippedStops = SkippedStops()
    @ObservationIgnored private var shortTurnSkippedStops = SkippedStops()
    /// 接下來的班次都不會停而略過的站
    @ObservationIgnored private var unservedStops = SkippedStops()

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
        shortTurnCell(at: stopID, direction: currentDirection?.direction)
    }

    /// 指定方向（左右滑換方向時，先畫出另一個方向的列表）
    func shortTurnCell(at stopID: String, direction: Int?) -> ShortTurnCell? {
        guard let link = shortTurn, let dir = direction else { return nil }
        guard let subID = link.shortTurnStopID(direction: dir, mainStopID: stopID) else { return .notServed }
        return .arrival(shortTurnArrivals[subID] ?? (lastUpdated == nil ? nil : .unknown))
    }

    /// 目前方向還沒發車的下一班：「17:20 從內湖發車」，平常不一定會開的加註「（不一定開）」。推算不出來但有公告班距時改說班距，再沒有回 nil
    var nextDepartureText: String? {
        guard let dir = currentDirection else { return nil }
        let states = dir.stops.compactMap { arrivals[$0.id] }
        let next = states.compactMap(\.scheduledValue).min { $0.departure < $1.departure }
        if let next {
            let from = next.origin.isEmpty ? "" : "從\(next.origin)"
            let verb = next.departure > Date() ? "發車" : "已到發車時間"
            return "下一班 \(Fmt.time(next.departure)) \(from)\(verb)" + (next.isUnsure ? "（不一定開）" : "")
        }
        guard states.contains(.notDeparted(nil)) else { return nil }
        let uid = route.source == .taipeiOpenData ? "TPE\(route.providerID)" : route.providerID
        return BusTimetableStore.shared.headwayText(uid: uid).map { "下一班尚未發車，公告班距 \($0)" }
    }

    func vehicles(at stopID: String) -> [BusVehicle] {
        vehicles(at: stopID, direction: currentDirection?.direction)
    }

    func vehicles(at stopID: String, direction dir: Int?) -> [BusVehicle] {
        return vehicles.filter { $0.stopID == stopID && ($0.direction == nil || $0.direction == dir || dir == 2) }
    }

    /// 點選站牌：定位到這站並顯示下一班到後面各站的時間；再點一次同一站就收起來
    func tapStop(_ stop: BusStop) {
        showsTripForecast = !(showsTripForecast && focusStopID == stop.id)
        focusStopID = stop.id
    }

    /// 下一班到點選的站與後面各站還要多久；沒有點選、或沒有車會來時為 nil
    var tripForecast: BusTripForecast? {
        guard showsTripForecast, let focusStopID, let dir = currentDirection else { return nil }
        return BusTripForecast(stops: dir.stops, originStopID: focusStopID, arrivals: arrivals,
                               vehicles: vehicles.filter {
                                   !shortTurnPlates.contains($0.plate) && ($0.direction == nil || $0.direction == dir.direction || dir.direction == 2)
                               })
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
            let (d, skipped) = SkippedStops.remove(from: try await provider.routeDetail(for: route))
            skippedStops = skipped
            if let (subRoute, fullSubDetail) = await shortTurnTask {
                let (subDetail, subSkipped) = SkippedStops.remove(from: fullSubDetail)
                if let link = ShortTurnLink(route: subRoute, main: d, shortTurn: subDetail) {
                    shortTurn = link
                    shortTurnSkippedStops = subSkipped
                    shortTurnSegments = Self.mapSegments(main: d, link: link)
                }
            }
            fullDetail = d
            detail = d
            focusStopID = focusStopID.map { skipped.realStopID(for: $0, direction: initialDirection) }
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
        // 官方預估先回來：用上一次的公車位置算混合預估；公車位置回來再算一次。這樣畫面不會每次都先跳回官方的時間
        var official: [String: ArrivalState]?
        var shortTurnOfficial: [String: ArrivalState]?
        do {
            let list = try await arrivalsTask
            let states = Self.arrivalMap(list, routeProviderID: route.providerID)
            official = states
            arrivals = BusTimetableStore.shared.blend(states, vehicles: reportedVehicles, route: route)
            arrivalError = nil
            reminders?.update(with: list.keyed())
        } catch where !error.isCancellation {
            arrivalError = error.userMessage
        } catch {}
        if let link, let subList = await subArrivalsTask {
            let states = Self.arrivalMap(subList, routeProviderID: link.route.providerID)
            shortTurnOfficial = states
            shortTurnArrivals = BusTimetableStore.shared.blend(states, vehicles: shortTurnReportedVehicles, route: link.route)
        }
        // 離開頁面、重新開始更新時舊的這一輪會被取消：不要把沒抓到的結果當成剛更新
        guard !Task.isCancelled else { return }
        hideUnservedStops()
        if let all = try? await vehiclesTask {
            reportedVehicles = all
            if let official { arrivals = BusTimetableStore.shared.blend(official, vehicles: all, route: route) }
            let v = skippedStops.relocate(all)
            // 區間車的公車也畫上去（換成主線的方向與站牌）
            var extra: [BusVehicle] = []
            if let link, let subVehicles = await subVehiclesTask {
                shortTurnReportedVehicles = subVehicles
                if let shortTurnOfficial {
                    shortTurnArrivals = BusTimetableStore.shared.blend(shortTurnOfficial, vehicles: subVehicles, route: link.route)
                }
                extra = link.mainLineVehicles(shortTurnSkippedStops.relocate(subVehicles))
            }
            let plates = Set(v.map(\.plate))
            shortTurnPlates = Set(extra.map(\.plate)).subtracting(plates)
            vehicles = unservedStops.relocate(v + extra.filter { !plates.contains($0.plate) }).sorted { $0.plate < $1.plate }
        }
        lastUpdated = Date()
    }

    /// 某方向接下來的班次都不會停的站：
    /// - 不停靠（改道、施工等）
    /// - 今日未營運，但同方向其他站有車（例如暫時裁撤的站）
    /// - 末班駛離，但前面的站還有車要來：後面的班次不繞這一段。例如北環幹線只有尖峰繞士科路、建民里。
    ///   用 2026-12-02～12-11 平日晚上的進出站紀錄查過，這種站之後都沒有車再停。
    /// 末班車已經開過去的站（前面沒有車要來）不算，照樣顯示「末班駛離」。
    nonisolated static func unservedStopIDs(_ stops: [BusStop], arrivals: [String: ArrivalState]) -> Set<String> {
        let isRunning = stops.contains { arrivals[$0.id]?.isRunning == true }
        var result: Set<String> = []
        var busComing = false
        for stop in stops {
            guard let state = arrivals[stop.id] else { continue }
            if state.isRunning { busComing = true }
            if state == .noStop || (state == .notOperating && isRunning) || (state == .lastBusPassed && busComing) {
                result.insert(stop.id)
            }
        }
        return result
    }

    /// 接下來都沒有車會停的站（見 `unservedStopIDs`）從時刻表和地圖拿掉；恢復停靠後，下次更新會放回來。
    /// 區間車還會停的站照樣顯示。
    func hideUnservedStops() {
        guard let full = fullDetail else { return }
        let unserved = Dictionary(full.directions.map { ($0.direction, Self.unservedStopIDs($0.stops, arrivals: arrivals)) },
                                  uniquingKeysWith: { a, _ in a })
        let (visible, skipped) = SkippedStops.remove(from: full) { stop, direction in
            guard unserved[direction]?.contains(stop.id) == true else { return false }
            guard let sub = shortTurn?.shortTurnStopID(direction: direction, mainStopID: stop.id) else { return true }
            return shortTurnArrivals[sub].map { !$0.isRunning && $0 != .unknown } ?? false
        }
        unservedStops = skipped
        guard visible != detail else { return }
        // 定位的站剛好不停靠：改定位到最近的有停靠的站
        if let focus = focusStopID, let dir = visible.directions[safe: directionIndex],
           !dir.stops.contains(where: { $0.id == focus }),
           let old = full.directions[safe: directionIndex]?.stops.first(where: { $0.id == focus }) {
            let near = old.location.isValid ? Self.nearestStop(in: dir, to: old.location) : nil
            focusStopID = near?.id ?? skipped.realStopID(for: focus, direction: dir.direction)
            unservedFocusMoves += 1
        }
        detail = visible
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

    /// 到站時間與公車位置每 20 秒更新一次
    nonisolated static let refreshInterval = 20

    func run(interval: Int = refreshInterval, reminders: ReminderManager) async {
        if detail == nil { await load() }
        guard detail != nil else { return }
        while !Task.isCancelled {
            let started = Date()
            await refresh(reminders: reminders)
            // 從開始查詢那一刻算起，查詢花的時間也算在間隔裡
            countdown = max(interval - Int(Date().timeIntervalSince(started)), 1)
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
        let focus = focusStopID(inDirection: index, userLocation: userLocation)
        directionIndex = index
        focusStopID = focus
    }

    /// 換到 `index` 方向後要定位的站（不改變目前狀態；左右滑時先用它畫出另一個方向的列表）
    func focusStopID(inDirection index: Int, userLocation: GeoPoint?) -> String? {
        guard let dir = detail?.directions[safe: index] else { return nil }
        let selected = currentDirection?.stops.first { $0.id == focusStopID }
        if let selected, let match = Self.counterpart(of: selected, in: dir) {
            return match.id
        } else if let userLocation, let near = Self.nearestStop(in: dir, to: userLocation) {
            return near.id
        }
        return nil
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
