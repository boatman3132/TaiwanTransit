import Foundation

/// 不必轉乘、從起點站直接開到終點站的一條路線（同一個方向上，先停起點、後停終點）。
struct DirectBusRoute: Hashable, Identifiable {
    /// 上車的站牌（到站時間看這一個）
    var origin: StationRouteStop
    /// 下車的站牌
    var destination: StationRouteStop
    var id: String { origin.id }
}

/// 起訖站查詢：找出同時經過兩站、而且行駛方向是從起點到終點的公車路線。
enum DirectBusRoutes {
    struct Result: Equatable {
        var routes: [DirectBusRoute] = []
        /// 兩站都有停、但查不到站序而無法判斷方向的路線
        var unresolved: [String] = []
    }

    /// 附近站牌只抓地圖中心這個範圍（公尺）內的站牌
    static let loadRadius: Double = 500
    /// 同名的站牌（馬路兩側、路口四邊）在這個範圍（公尺）內都算同一站
    static let signRadius: Double = 300

    static func search(from: NearbyStation, to: NearbyStation) async throws -> Result {
        let source = from.stops.first?.route.source ?? BusProviders.default.source
        let provider = BusProviders.provider(for: source)
        async let originTask = complete(from, provider: provider)
        async let destinationTask = complete(to, provider: provider)
        let origin = await originTask, destination = await destinationTask
        let shared = sharedRoutes(origin, destination)
        guard !shared.isEmpty else { return Result() }
        let sequences = try await provider.stopSequences(for: shared)
        try Task.checkCancellation()
        return Result(routes: find(from: origin, to: destination, sequences: sequences),
                      unresolved: shared.filter { sequences[$0.id] == nil }.map(\.name))
    }

    /// 站位靠近載入範圍的邊緣時，同名的另一側站牌可能沒抓到：以這一站為中心再查一次，補齊所有站牌
    private static func complete(_ station: NearbyStation, provider: BusProvider) async -> [StationRouteStop] {
        guard station.distance + signRadius > loadRadius,
              let list = try? await provider.nearbyStations(around: station.location, radius: signRadius),
              let full = list.first(where: { $0.name == station.name }) else { return station.stops }
        let known = Set(station.stops.map(\.id))
        return station.stops + full.stops.filter { !known.contains($0.id) }
    }

    /// 兩站都有停的路線（還沒看方向）
    static func sharedRoutes(_ from: [StationRouteStop], _ to: [StationRouteStop]) -> [BusRoute] {
        let destinations = Set(to.map(\.route.id))
        var seen: Set<String> = []
        return from.map(\.route).filter { destinations.contains($0.id) && seen.insert($0.id).inserted }
    }

    /// 站序裡起點在前、終點在後的路線。同一站有好幾個站牌都停時，取搭乘站數最少的一組（離終點最近的上車處）。
    static func find(from: [StationRouteStop], to: [StationRouteStop], sequences: [String: [StopSequence]]) -> [DirectBusRoute] {
        let origins = Dictionary(grouping: from, by: \.route.id)
        let destinations = Dictionary(grouping: to, by: \.route.id)
        return sharedRoutes(from, to).flatMap { route -> [DirectBusRoute] in
            let originStops = lookup(origins[route.id] ?? []), destinationStops = lookup(destinations[route.id] ?? [])
            var best: [Int: (hops: Int, route: DirectBusRoute)] = [:]
            for sequence in sequences[route.id] ?? [] {
                var boarding: (index: Int, stop: StationRouteStop)?
                for (index, id) in sequence.stopIDs.enumerated() {
                    if let start = boarding, var stop = destinationStops[id] {
                        let hops = index - start.index
                        if hops < best[sequence.direction]?.hops ?? .max {
                            var origin = start.stop
                            origin.direction = sequence.direction
                            stop.direction = sequence.direction
                            best[sequence.direction] = (hops, DirectBusRoute(origin: origin, destination: stop))
                        }
                    }
                    if let stop = originStops[id] { boarding = (index, stop) }
                }
            }
            // 同一個上車站牌只列一次
            var seen: Set<String> = []
            return best.sorted { $0.key < $1.key }.map(\.value.route).filter { seen.insert($0.id).inserted }
        }
    }

    private static func lookup(_ stops: [StationRouteStop]) -> [String: StationRouteStop] {
        Dictionary(stops.map { ($0.stopID, $0) }, uniquingKeysWith: { a, _ in a })
    }
}

extension NearbyStation {
    /// 是不是同一站：地圖移動後重新載入時，同名站位的代表站牌（id、位置）會換，所以看站名與距離
    func isSameStation(as other: NearbyStation) -> Bool {
        name == other.name && location.distance(to: other.location) <= DirectBusRoutes.loadRadius
    }
}

/// 附近站牌地圖的「起訖站」選站狀態。
struct StopPairSelection: Equatable {
    enum Role { case from, to }

    private(set) var from: NearbyStation?
    private(set) var to: NearbyStation?
    /// 下一個點到的站要放在哪一邊
    private(set) var active: Role = .from
    /// 點了不能選的站時的說明
    private(set) var note: String?

    var pair: (from: NearbyStation, to: NearbyStation)? {
        guard let from, let to else { return nil }
        return (from, to)
    }

    func role(of station: NearbyStation) -> Role? {
        if from?.isSameStation(as: station) == true { return .from }
        if to?.isSameStation(as: station) == true { return .to }
        return nil
    }

    /// 選這一站；兩站都選好了回 true
    mutating func pick(_ station: NearbyStation) -> Bool {
        let other = active == .from ? to : from
        if other?.isSameStation(as: station) == true {
            note = "起點和終點不能是同一站"
            return false
        }
        note = nil
        if active == .from { from = station } else { to = station }
        active = from == nil ? .from : .to
        return pair != nil
    }

    /// 改成選這一邊
    mutating func activate(_ role: Role) {
        active = role
        note = nil
    }

    mutating func clear(_ role: Role) {
        if role == .from { from = nil } else { to = nil }
        active = role
        note = nil
    }

    mutating func swap() {
        (from, to) = (to, from)
        active = from == nil ? .from : .to
        note = nil
    }
}
