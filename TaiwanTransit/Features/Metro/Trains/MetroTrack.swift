import MapKit

/// 列車行駛的軌道：一條路線的一個分支，依站序把線型接成一條路徑，並記下每站在路徑上的位置。
struct MetroTrack: Sendable {
    let id: String
    let lineID: String
    let lineName: String
    /// 列車顏色（支線用支線色）
    let color: String
    /// 依分支順序的站碼、站名
    let codes: [String]
    let names: [String]
    let path: RoutePath
    /// 每站離起點多遠（公尺）
    let stationMeters: [Double]

    /// 頭尾同一站的環狀線（高雄輕軌）
    var isLoop: Bool { codes.count > 2 && codes.first == codes.last }

    /// - Parameter loopStart: 環狀線從這個站碼開始排（時刻表的終點站），列車才不會跨過頭尾
    init?(line: MetroLine, branch: [String], system: MetroSystem, loopStart: String? = nil) {
        var branch = branch
        let byID = Dictionary(system.stations.map { ($0.id, $0) }, uniquingKeysWith: { a, _ in a })
        if branch.count > 2, branch.first == branch.last, let loopStart,
           let i = branch.firstIndex(where: { byID[$0]?.code == loopStart }) {
            branch = Array(branch[i..<(branch.count - 1)]) + Array(branch[...i])
        }
        let stations = branch.compactMap { byID[$0] }
        guard stations.count >= 2, stations.count == branch.count else { return nil }

        let graph = MetroTrackGraph(segments: line.segments, stations: stations.map(\.location))
        var points: [MKMapPoint] = []
        var ends: [Int] = [0]
        for i in 0..<(stations.count - 1) {
            let leg = graph.path(from: i, to: i + 1)
            // 前一段的終點就是這一段的起點：重複的點留著也沒有影響
            points += leg
            ends.append(points.count - 1)
        }
        guard let path = RoutePath(points: points) else { return nil }
        id = "\(system.id)|\(line.id)|\(stations[0].code)-\(stations[stations.count - 1].code)"
        lineID = line.id
        lineName = line.name
        let own = Set(branch)
        color = line.branchLines?.first { $0.stations.contains(where: own.contains) }?.color ?? line.color
        codes = stations.map(\.code)
        names = stations.map(\.name)
        self.path = path
        stationMeters = ends.map { path.cumulative[$0] * path.metersPerMapPoint }
    }
}

/// 一條路線的線型圖：線型常分成好幾段（幹線、支線、環狀線的缺口），把相接的段落連起來，再找兩站之間沿著軌道的最短路徑。
private struct MetroTrackGraph {
    private var points: [MKMapPoint] = []
    private var edges: [[(to: Int, cost: Double)]] = []
    /// 每站接到軌道上的節點
    private var stationNodes: [[(node: Int, cost: Double)]] = []
    private let locations: [MKMapPoint]

    /// 兩段線型的端點相距這麼近就視為相接（公尺）
    private static let joinDistance = 60.0
    /// 車站離軌道比最近的那段再遠這麼多以內，也接上去（轉乘、分岔站在兩段線型上）
    private static let stationSlack = 40.0

    init(segments: [[GeoPoint]], stations: [GeoPoint]) {
        let segs = segments.filter { $0.count >= 2 }.map { $0.map { MKMapPoint($0.coordinate) } }
        locations = stations.map { MKMapPoint($0.coordinate) }
        let m = MKMetersPerMapPointAtLatitude(stations.first?.lat ?? 25)

        struct Hit { var edge: Int; var t: Double; var point: MKMapPoint; var distance: Double }
        func project(_ p: MKMapPoint, on seg: [MKMapPoint]) -> Hit {
            var best = Hit(edge: 0, t: 0, point: seg[0], distance: .infinity)
            for i in 0..<(seg.count - 1) {
                let a = seg[i], b = seg[i + 1]
                let dx = b.x - a.x, dy = b.y - a.y, len2 = dx * dx + dy * dy
                let t = len2 > 0 ? min(max(((p.x - a.x) * dx + (p.y - a.y) * dy) / len2, 0), 1) : 0
                let q = MKMapPoint(x: a.x + dx * t, y: a.y + dy * t)
                let d = hypot(p.x - q.x, p.y - q.y) * m
                if d < best.distance { best = Hit(edge: i, t: t, point: q, distance: d) }
            }
            return best
        }

        // 要加進線型裡的點：車站的投影、其他段落的端點
        enum Owner { case station(Int), end(segment: Int, last: Bool) }
        var inserts: [[(hit: Hit, owner: Owner)]] = Array(repeating: [], count: segs.count)
        for (i, p) in locations.enumerated() {
            let hits = segs.map { project(p, on: $0) }
            let nearest = hits.map(\.distance).min() ?? 0
            for (k, hit) in hits.enumerated() where hit.distance <= nearest + Self.stationSlack {
                inserts[k].append((hit, .station(i)))
            }
        }
        for (k, seg) in segs.enumerated() {
            for last in [false, true] {
                for (other, target) in segs.enumerated() where other != k {
                    let hit = project(last ? seg[seg.count - 1] : seg[0], on: target)
                    if hit.distance <= Self.joinDistance { inserts[other].append((hit, .end(segment: k, last: last))) }
                }
            }
        }

        var points: [MKMapPoint] = [], edges: [[(to: Int, cost: Double)]] = []
        func add(_ p: MKMapPoint) -> Int {
            points.append(p)
            edges.append([])
            return points.count - 1
        }
        func connect(_ a: Int, _ b: Int) {
            let cost = hypot(points[a].x - points[b].x, points[a].y - points[b].y)
            edges[a].append((b, cost))
            edges[b].append((a, cost))
        }
        var stationNodes: [[(node: Int, cost: Double)]] = Array(repeating: [], count: stations.count)
        var firstNode: [Int] = [], lastNode: [Int] = []
        var joins: [(node: Int, segment: Int, last: Bool)] = []
        for (k, seg) in segs.enumerated() {
            let sorted = inserts[k].sorted { ($0.hit.edge, $0.hit.t) < ($1.hit.edge, $1.hit.t) }
            var next = 0
            var previous: Int?
            for i in seg.indices {
                let node = add(seg[i])
                if let previous { connect(previous, node) }
                previous = node
                if i == 0 { firstNode.append(node) }
                while next < sorted.count, sorted[next].hit.edge == i {
                    let inserted = add(sorted[next].hit.point)
                    connect(previous!, inserted)
                    previous = inserted
                    switch sorted[next].owner {
                    case .station(let s): stationNodes[s].append((inserted, sorted[next].hit.distance / m))
                    case .end(let segment, let last): joins.append((inserted, segment, last))
                    }
                    next += 1
                }
            }
            lastNode.append(previous!)
        }
        self.points = points
        self.edges = edges
        self.stationNodes = stationNodes
        for join in joins {
            let end = join.last ? lastNode[join.segment] : firstNode[join.segment]
            let cost = hypot(points[join.node].x - points[end].x, points[join.node].y - points[end].y)
            self.edges[join.node].append((end, cost))
            self.edges[end].append((join.node, cost))
        }
    }

    /// 沿著軌道從第 a 站到第 b 站；線型沒有相連時直接連成直線
    func path(from a: Int, to b: Int) -> [MKMapPoint] {
        let targets = Dictionary(stationNodes[b].map { ($0.node, $0.cost) }, uniquingKeysWith: min)
        var cost = Array(repeating: Double.infinity, count: points.count)
        var previous = Array(repeating: -1, count: points.count)
        var done = Array(repeating: false, count: points.count)
        for start in stationNodes[a] { cost[start.node] = min(cost[start.node], start.cost) }
        while let node = points.indices.lazy.filter({ !done[$0] && cost[$0] < .infinity }).min(by: { cost[$0] < cost[$1] }) {
            done[node] = true
            for edge in edges[node] where cost[node] + edge.cost < cost[edge.to] {
                cost[edge.to] = cost[node] + edge.cost
                previous[edge.to] = node
            }
        }
        guard let end = targets.filter({ cost[$0.key] < .infinity }).min(by: { cost[$0.key] + $0.value < cost[$1.key] + $1.value })?.key else {
            return [locations[a], locations[b]]
        }
        var result = [points[end]]
        var node = end
        while previous[node] >= 0 {
            node = previous[node]
            result.append(points[node])
        }
        if result.count == 1 { result.append(result[0]) }
        return result.reversed()
    }
}
