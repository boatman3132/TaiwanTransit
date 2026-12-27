import Foundation
import MapKit

/// 行程中的一段
struct BikeTripLeg: Identifiable, Equatable, Sendable {
    enum Kind: Equatable, Sendable {
        /// 步行到借車站
        case walkToBike(BikeStation)
        /// 騎車到還車站
        case ride(from: BikeStation, to: BikeStation)
        /// 步行到目的地
        case walkToDestination
    }

    let id = UUID()
    var kind: Kind
    var route: NavRoute
    /// 這段的終點（站點或目的地本身；路線會停在離它最近的路上）
    var target: GeoPoint

    /// 這段要去的站點
    var station: BikeStation? {
        switch kind {
        case .walkToBike(let s): return s
        case .ride(_, let to): return to
        case .walkToDestination: return nil
        }
    }

    /// 這站還能不能用（借車站要有車，還車站要有空位）
    func isUsable(_ s: BikeStation) -> Bool {
        switch kind {
        case .walkToBike: return BikeTripPlanner.Need.bike.isMet(by: s)
        case .ride: return BikeTripPlanner.Need.dock.isMet(by: s)
        case .walkToDestination: return true
        }
    }

    /// 換上最新的站點數量
    mutating func update(station: BikeStation) {
        switch kind {
        case .walkToBike: kind = .walkToBike(station)
        case .ride(let from, _): kind = .ride(from: from, to: station)
        case .walkToDestination: break
        }
    }

    static func walk(to station: BikeStation, route: NavRoute) -> BikeTripLeg {
        BikeTripLeg(kind: .walkToBike(station), route: route.arriving("抵達借車站「\(station.name)」"), target: station.location)
    }

    static func ride(from: BikeStation, to: BikeStation, route: NavRoute) -> BikeTripLeg {
        BikeTripLeg(kind: .ride(from: from, to: to), route: route.arriving("抵達還車站「\(to.name)」"), target: to.location)
    }

    static func walk(to place: PlaceResult, route: NavRoute) -> BikeTripLeg {
        BikeTripLeg(kind: .walkToDestination, route: route.arriving("抵達「\(place.name)」"), target: place.location)
    }
}

/// 步行 → 騎車 → 步行的整趟行程
struct BikeTripPlan: Identifiable, Equatable, Sendable {
    let id = UUID()
    var destination: PlaceResult
    var legs: [BikeTripLeg]
    /// 全程走路反而比較快時的路線
    var walkInstead: NavRoute?

    var duration: TimeInterval { legs.reduce(0) { $0 + $1.route.duration } }
    var distance: Double { legs.reduce(0) { $0 + $1.route.length } }
    var usesBike: Bool { legs.contains { $0.route.mode == .ride } }

    /// 全程走路的行程
    static func walking(to place: PlaceResult, route: NavRoute) -> BikeTripPlan {
        BikeTripPlan(destination: place, legs: [.walk(to: place, route: route)])
    }
}

enum BikeTripError: LocalizedError, Equatable {
    case noLocation, tooFar, noBikes, noDocks, noAvailability, noRoute

    var errorDescription: String? {
        switch self {
        case .noLocation: return "需要目前位置才能導航，請到「設定」允許搭車通使用定位。"
        case .tooFar: return "目的地太遠了（超過 \(Int(BikeTripPlanner.maxDistance / 1000)) 公里），沒辦法規劃路線。"
        case .noBikes: return "你附近的站點目前都沒有車可以借。"
        case .noDocks: return "目的地附近的站點目前都沒有空位可以還車。"
        case .noAvailability: return "暫時查不到站點的即時數量，請稍後再試。"
        case .noRoute: return "找不到可以走的路線，請稍後再試。"
        }
    }
}

/// 路線查詢（正式用 Apple 地圖；測試時換成假的）
protocol DirectionsProvider: Sendable {
    func route(from: GeoPoint, to: GeoPoint, mode: TravelMode) async throws -> NavRoute
}

/// Apple 地圖的步行／單車路線（MapKit，免金鑰；全臺有公共自行車的縣市都有單車路線）
struct AppleDirections: DirectionsProvider {
    func route(from: GeoPoint, to: GeoPoint, mode: TravelMode) async throws -> NavRoute {
        let request = MKDirections.Request()
        request.source = Self.item(from)
        request.destination = Self.item(to)
        request.transportType = mode == .ride ? .cycling : .walking
        guard let route = try await MKDirections(request: request).calculate().routes.first else { throw BikeTripError.noRoute }
        return NavRoute(mode: mode, segments: route.steps.map { ($0.instructions, Self.points($0.polyline)) },
                        duration: route.expectedTravelTime)
    }

    private static func item(_ p: GeoPoint) -> MKMapItem {
        if #available(iOS 26.0, *) {
            return MKMapItem(location: CLLocation(latitude: p.lat, longitude: p.lon), address: nil)
        }
        return MKMapItem(placemark: MKPlacemark(coordinate: p.coordinate))
    }

    private static func points(_ line: MKPolyline) -> [GeoPoint] {
        var coords = [CLLocationCoordinate2D](repeating: CLLocationCoordinate2D(), count: line.pointCount)
        line.getCoordinates(&coords, range: NSRange(location: 0, length: line.pointCount))
        return coords.map(GeoPoint.init)
    }
}

/// 規劃「走到最近有車的站 → 騎到離目的地最近有空位的站 → 走到目的地」。
/// 站點用剛查到的即時數量挑；`maxAge` 放寬時可以先用幾分鐘內的數量挑（不必等下載），再用 `refreshed` 確認。
struct BikeTripPlanner: Sendable {
    enum Need: Sendable {
        case bike, dock

        func isMet(by s: BikeStation) -> Bool {
            s.isActive && s.isAvailabilityKnown && (self == .bike ? s.availableBikes : s.emptyDocks) > 0
        }
    }

    /// 直線距離超過這麼遠就不規劃
    static let maxDistance: Double = 30_000
    /// 先找 1 公里內，沒有再找 3 公里內（TDX 的附近查詢上限是 1 公里，更遠只有開放資料的縣市查得到）
    static let searchRadii: [Double] = [1_000, 3_000]
    /// 直線距離最近的幾站裡，比較實際步行距離（隔著河、鐵路時，直線最近的不一定最好走）
    static let candidates = 3
    /// 直線距離在這以內時，順便比較直接走路會不會更快
    static let walkComparison: Double = 2_500

    var directions: DirectionsProvider = AppleDirections()
    /// 全部站點的位置
    var stations: @Sendable () async -> [BikeStation] = { await BikeStationIndex.shared.stations(from: BikeProviders.default).stations }
    /// 某點附近的即時數量（最後一個參數：幾秒內下載過的可以直接用）
    var availability: @Sendable (GeoPoint, Double, TimeInterval) async throws -> [String: BikeAvailability] = {
        try await BikeProviders.default.availability(around: $0, radius: $1, maxAge: $2)
    }

    /// 整趟行程。`noBikes`／`noDocks`：已經知道不能借／不能還的站
    func plan(from origin: GeoPoint, to place: PlaceResult, noBikes: Set<String> = [], noDocks: Set<String> = [],
              maxAge: TimeInterval = BikeDataAge.live) async throws -> BikeTripPlan {
        let direct = origin.distance(to: place.location)
        guard direct <= Self.maxDistance else { throw BikeTripError.tooFar }
        let all = await stations()
        async let walking = direct <= Self.walkComparison
            ? try? directions.route(from: origin, to: place.location, mode: .walk) : nil
        async let borrowing = nearest(.bike, to: origin, in: all, excluding: noBikes, maxAge: maxAge)
        async let returning = nearest(.dock, to: place.location, in: all, excluding: noDocks, maxAge: maxAge)
        let (borrow, giveBack) = try await (borrowing, returning)
        let walk = await walking
        // 借、還是同一站：騎車沒有意義，直接走過去
        if borrow.station.id == giveBack.station.id {
            let route: NavRoute
            if let walk { route = walk } else { route = try await self.route(from: origin, to: place.location, mode: .walk) }
            return .walking(to: place, route: route)
        }
        let ride = try await route(from: borrow.station.location, to: giveBack.station.location, mode: .ride)
        var plan = BikeTripPlan(destination: place, legs: [
            .walk(to: borrow.station, route: borrow.route),
            .ride(from: borrow.station, to: giveBack.station, route: ride),
            .walk(to: place, route: giveBack.route),
        ])
        if let walk, walk.duration <= plan.duration { plan.walkInstead = walk }
        return plan
    }

    /// 某一站最新的即時數量（查不到是 nil）
    func latest(_ station: BikeStation) async -> BikeStation? {
        guard let counts = try? await availability(station.location, 300, BikeDataAge.live)[station.id] else { return nil }
        return station.applying(counts)
    }

    /// 用最新的數量確認行程裡的借車站、還車站：都還能用就只更新數量；沒車／沒空位就重新挑站。
    /// 查不到最新數量時照原本的。
    func refreshed(_ plan: BikeTripPlan, from origin: GeoPoint) async throws -> BikeTripPlan {
        var plan = plan
        var noBikes: Set<String> = [], noDocks: Set<String> = []
        let fresh = await withTaskGroup(of: (Int, BikeStation?).self) { group in
            for (i, leg) in plan.legs.enumerated() {
                if let station = leg.station { group.addTask { (i, await latest(station)) } }
            }
            return await group.reduce(into: [Int: BikeStation]()) { $0[$1.0] = $1.1 }
        }
        for (i, station) in fresh {
            if !plan.legs[i].isUsable(station) {
                if case .walkToBike = plan.legs[i].kind { noBikes.insert(station.id) } else { noDocks.insert(station.id) }
            }
            plan.legs[i].update(station: station)
        }
        guard !noBikes.isEmpty || !noDocks.isEmpty else { return plan }
        return try await self.plan(from: origin, to: plan.destination, noBikes: noBikes, noDocks: noDocks)
    }

    /// 全程步行（站點卡片的「步行前往」）
    func planWalk(from origin: GeoPoint, to place: PlaceResult) async throws -> BikeTripPlan {
        guard origin.distance(to: place.location) <= Self.maxDistance else { throw BikeTripError.tooFar }
        return .walking(to: place, route: try await route(from: origin, to: place.location, mode: .walk))
    }

    /// 已經在騎車：從目前位置改騎到另一個還車站，再走到目的地
    func planReturn(from here: GeoPoint, borrowedAt: BikeStation, to place: PlaceResult, noDocks: Set<String>) async throws -> [BikeTripLeg] {
        let giveBack = try await nearest(.dock, to: place.location, in: await stations(), excluding: noDocks, maxAge: BikeDataAge.live)
        let ride = try await route(from: here, to: giveBack.station.location, mode: .ride)
        return [.ride(from: borrowedAt, to: giveBack.station, route: ride), .walk(to: place, route: giveBack.route)]
    }

    func route(from: GeoPoint, to: GeoPoint, mode: TravelMode) async throws -> NavRoute {
        do { return try await directions.route(from: from, to: to, mode: mode) } catch where !error.isCancellation { throw BikeTripError.noRoute }
    }

    /// 離 `point` 步行最近、借得到車（或還得了車）的站，以及步行路線（借車：走到站；還車：從站走到目的地）
    private func nearest(_ need: Need, to point: GeoPoint, in all: [BikeStation],
                         excluding: Set<String>, maxAge: TimeInterval) async throws -> (station: BikeStation, route: NavRoute) {
        var sawCounts = false
        for radius in Self.searchRadii {
            let counts: [String: BikeAvailability]
            do { counts = try await availability(point, radius, maxAge) } catch where !error.isCancellation { continue }
            let known = BikeStationIndex.stations(all, near: point, radius: radius, limit: .max)
                .compactMap { s in counts[s.id].map { s.applying($0) } }
            if !known.isEmpty { sawCounts = true }
            let usable = known.filter { need.isMet(by: $0) && !excluding.contains($0.id) }
            guard !usable.isEmpty else { continue }
            // 幾個候選站同時查步行路線，取最短的
            let options = await withTaskGroup(of: (station: BikeStation, route: NavRoute)?.self) { group in
                for s in usable.prefix(Self.candidates) {
                    group.addTask { [directions] in
                        let ends = need == .bike ? (point, s.location) : (s.location, point)
                        return (try? await directions.route(from: ends.0, to: ends.1, mode: .walk)).map { (s, $0) }
                    }
                }
                return await group.reduce(into: [(station: BikeStation, route: NavRoute)]()) { if let o = $1 { $0.append(o) } }
            }
            let best = options.min { $0.route.length < $1.route.length }
            try Task.checkCancellation()
            guard let best else { throw BikeTripError.noRoute }
            return best
        }
        guard sawCounts else { throw BikeTripError.noAvailability }
        throw need == .bike ? BikeTripError.noBikes : BikeTripError.noDocks
    }
}
