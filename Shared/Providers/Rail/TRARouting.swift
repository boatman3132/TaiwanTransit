import Foundation

/// 臺鐵路網上的車站相鄰關係與最短路徑（示範資料推算停靠站、距離用）。
/// 做法：把每個車站投影到附近的路線線段上，依沿線位置排序後，相鄰車站互相連接。
extension TRANetwork {
    struct Edge: Hashable, Sendable {
        var to: String
        /// 沿線距離（公里）
        var km: Double
    }

    struct PathNode: Hashable, Sendable {
        var stationID: String
        /// 距起點的沿線距離（公里）
        var km: Double
    }

    /// 車站離路線多近才算在這條線上（公尺）
    static let stationOnLineMeters: Double = 150

    /// 線段端點離其他線段多近就視為相連（公尺）；用來接起路網資料中斷開的線段與支線分岐
    static let joinMeters: Double = 300
    /// 端點附近這個距離內有車站時，改接到該車站（公尺）
    static let junctionStationMeters: Double = 1_500

    func buildAdjacency() -> [String: [Edge]] {
        struct Piece {
            var points: [GeoPoint]
            var cumulative: [Double]
            var minLat, maxLat, minLon, maxLon: Double
            func contains(_ p: GeoPoint, pad: Double) -> Bool {
                p.lat >= minLat - pad && p.lat <= maxLat + pad && p.lon >= minLon - pad && p.lon <= maxLon + pad
            }
        }
        var pieces: [Piece] = []
        for line in lines {
            // 資料裡有些線段是「去程接回程」（例如屏東線：高雄→潮州→高雄），在折返處切開，
            // 否則車站依沿線位置排序時會兩趟混在一起，接錯相鄰車站
            for seg in line.segments.flatMap(Self.splitAtReversals) where seg.count >= 2 {
                var cumulative: [Double] = [0]
                for i in 1..<seg.count { cumulative.append(cumulative[i - 1] + seg[i - 1].distance(to: seg[i])) }
                pieces.append(Piece(points: seg, cumulative: cumulative,
                                    minLat: seg.map(\.lat).min()!, maxLat: seg.map(\.lat).max()!,
                                    minLon: seg.map(\.lon).min()!, maxLon: seg.map(\.lon).max()!))
            }
        }
        // 每段的兩個端點當作虛擬節點（id 以 # 開頭，路徑輸出時會略過）
        let endpoints: [(id: String, point: GeoPoint, piece: Int)] = pieces.enumerated().flatMap { k, piece in
            [("#\(k)a", piece.points[0], k), ("#\(k)b", piece.points[piece.points.count - 1], k)]
        }

        var best: [String: [String: Double]] = [:]
        for (k, piece) in pieces.enumerated() {
            var placed: [(id: String, along: Double)] = [("#\(k)a", 0), ("#\(k)b", piece.cumulative.last ?? 0)]
            for st in stations where piece.contains(st.location, pad: 0.003) {
                let p = Self.project(st.location, onto: piece.points, cumulative: piece.cumulative)
                if p.distance <= Self.stationOnLineMeters { placed.append((st.id, p.along)) }
            }
            let stationsOnPiece = placed.filter { !$0.id.hasPrefix("#") }
            for e in endpoints where e.piece != k && piece.contains(e.point, pad: 0.005) {
                let p = Self.project(e.point, onto: piece.points, cumulative: piece.cumulative)
                guard p.distance <= Self.joinMeters else { continue }
                // 支線多在車站分岐：附近有車站就接到車站，否則接在投影位置
                if let st = stationsOnPiece.min(by: { abs($0.along - p.along) < abs($1.along - p.along) }),
                   abs(st.along - p.along) <= Self.junctionStationMeters {
                    let km = max(0.01, (abs(st.along - p.along) + p.distance) / 1000)
                    best[e.id, default: [:]][st.id] = min(best[e.id]?[st.id] ?? .infinity, km)
                    best[st.id, default: [:]][e.id] = min(best[st.id]?[e.id] ?? .infinity, km)
                } else {
                    placed.append((e.id, p.along))
                }
            }
            placed.sort { $0.along < $1.along }
            for (a, b) in zip(placed, placed.dropFirst()) where a.id != b.id {
                let km = max(0.01, (b.along - a.along) / 1000)
                best[a.id, default: [:]][b.id] = min(best[a.id]?[b.id] ?? .infinity, km)
                best[b.id, default: [:]][a.id] = min(best[b.id]?[a.id] ?? .infinity, km)
            }
        }
        return best.mapValues { $0.map { Edge(to: $0.key, km: $0.value) }.sorted { $0.to < $1.to } }
    }

    /// 在線段急轉回頭（轉角超過約 150 度）的地方切開；鐵路不會原地折返，這種點是去回程接在一起的地方
    static func splitAtReversals(_ seg: [GeoPoint]) -> [[GeoPoint]] {
        guard seg.count >= 3 else { return [seg] }
        var pieces: [[GeoPoint]] = []
        var current = [seg[0]]
        for i in 1..<(seg.count - 1) {
            current.append(seg[i])
            let a = seg[i - 1], b = seg[i], c = seg[i + 1]
            let k = cos(b.lat * .pi / 180)
            let v1 = ((b.lon - a.lon) * k, b.lat - a.lat), v2 = ((c.lon - b.lon) * k, c.lat - b.lat)
            let n1 = (v1.0 * v1.0 + v1.1 * v1.1).squareRoot(), n2 = (v2.0 * v2.0 + v2.1 * v2.1).squareRoot()
            guard n1 > 0, n2 > 0 else { continue }
            if (v1.0 * v2.0 + v1.1 * v2.1) / (n1 * n2) < -0.87 {
                pieces.append(current)
                current = [b]
            }
        }
        current.append(seg[seg.count - 1])
        pieces.append(current)
        return pieces
    }

    /// App 內共用一份相鄰關係（第一次使用時建立）
    static let sharedAdjacency: [String: [Edge]] = shared?.buildAdjacency() ?? [:]

    /// 兩站間沿鐵路的最短路徑（含起訖站），找不到時回傳 nil
    func path(from a: String, to b: String, adjacency: [String: [Edge]] = TRANetwork.sharedAdjacency) -> [PathNode]? {
        guard a != b, adjacency[a] != nil, adjacency[b] != nil else { return nil }
        var dist: [String: Double] = [a: 0]
        var prev: [String: String] = [:]
        var done: Set<String> = []
        while let (u, du) = dist.filter({ !done.contains($0.key) }).min(by: { $0.value < $1.value }) {
            if u == b { break }
            done.insert(u)
            for e in adjacency[u] ?? [] where !done.contains(e.to) {
                let nd = du + e.km
                if nd < dist[e.to] ?? .infinity {
                    dist[e.to] = nd
                    prev[e.to] = u
                }
            }
        }
        guard let total = dist[b] else { return nil }
        var ids = [b]
        var cur = b
        while let p = prev[cur] { ids.append(p); cur = p }
        guard ids.last == a else { return nil }
        ids.reverse()
        _ = total
        return ids.filter { !$0.hasPrefix("#") }.map { PathNode(stationID: $0, km: dist[$0] ?? 0) }
    }

    /// 投影到折線上：回傳沿線位置與垂直距離（公尺）
    static func project(_ p: GeoPoint, onto seg: [GeoPoint], cumulative: [Double]) -> (along: Double, distance: Double) {
        let kx = cos(p.lat * .pi / 180) * 111_320.0
        let ky = 110_540.0
        var best = (along: 0.0, distance: Double.infinity)
        for i in 0..<(seg.count - 1) {
            let ax = (seg[i].lon - p.lon) * kx, ay = (seg[i].lat - p.lat) * ky
            let bx = (seg[i + 1].lon - p.lon) * kx, by = (seg[i + 1].lat - p.lat) * ky
            let dx = bx - ax, dy = by - ay
            let len2 = dx * dx + dy * dy
            let t = len2 > 0 ? min(1, max(0, -(ax * dx + ay * dy) / len2)) : 0
            let px = ax + t * dx, py = ay + t * dy
            let d = (px * px + py * py).squareRoot()
            if d < best.distance {
                best = (cumulative[i] + t * (cumulative[i + 1] - cumulative[i]), d)
            }
        }
        return best
    }
}

/// 示範資料：依路網推算列車停靠站與各站時間（不是真實時刻）。
enum DemoTrainStops {
    /// 區間車每站停；區間快、莒光停主要車站與部分車站；自強等對號列車只停主要車站。
    static func make(trip: TrainTrip, from: RailStation, to: RailStation,
                     network: TRANetwork? = TRANetwork.shared,
                     adjacency: [String: [TRANetwork.Edge]] = TRANetwork.sharedAdjacency) -> [TrainStop] {
        let fallback = [
            TrainStop(stationID: from.id, name: from.name, arrival: nil, departure: trip.departureTime),
            TrainStop(stationID: to.id, name: to.name, arrival: trip.arrivalTime, departure: nil),
        ]
        guard let network, let path = network.path(from: from.id, to: to.id, adjacency: adjacency), path.count >= 2,
              let dep = Fmt.minutes(ofDay: trip.departureTime), let duration = trip.durationMinutes,
              let total = path.last?.km, total > 0 else { return fallback }

        let type = trip.typeName
        let stopsEverywhere = type.contains("區間") && !type.contains("快")
        let semiFast = type.contains("快") || type.contains("莒光") || type.contains("復興")
        let chosen = path.enumerated().filter { i, node in
            if i == 0 || i == path.count - 1 || stopsEverywhere { return true }
            if network.station(id: node.stationID)?.major == true { return true }
            return semiFast && i % 3 == 0
        }.map(\.element)

        let intermediate = max(0, chosen.count - 2)
        let dwell = duration > intermediate * 3 ? 1 : 0
        let running = Double(duration - intermediate * dwell)
        var result: [TrainStop] = []
        var lastTime = dep
        for (k, node) in chosen.enumerated() {
            let name = network.station(id: node.stationID)?.name ?? node.stationID
            if k == 0 {
                result.append(TrainStop(stationID: node.stationID, name: name, arrival: nil, departure: trip.departureTime))
                continue
            }
            if k == chosen.count - 1 {
                result.append(TrainStop(stationID: node.stationID, name: name, arrival: trip.arrivalTime, departure: nil))
                continue
            }
            var arr = dep + Int((running * node.km / total).rounded()) + dwell * (k - 1)
            arr = min(max(arr, lastTime), dep + duration - 1)
            let leave = min(arr + dwell, dep + duration - 1)
            lastTime = leave
            result.append(TrainStop(stationID: node.stationID, name: name, arrival: hhmm(arr), departure: hhmm(leave)))
        }
        return result
    }

    static func hhmm(_ minutes: Int) -> String {
        let m = ((minutes % 1440) + 1440) % 1440
        return String(format: "%02d:%02d", m / 60, m % 60)
    }
}

// MARK: - 山線／海線區段

extension TRANetwork {
    /// 山海線分開的區段兩端（竹南、彰化）
    static let mountainSeaJunctions: Set<String> = ["1250", "3360"]

    /// 竹南與彰化之間、只在山線（臺中線）或海線（海岸線）上的車站
    func mountainSeaBranchStations() -> Set<String> {
        Set(stations.filter { st in
            !Self.mountainSeaJunctions.contains(st.id)
                && lines(serving: st).contains { $0.id == "TCL" || $0.id == "WLC" }
        }.map(\.id))
    }

    static let sharedMountainSeaBranch: Set<String> = shared?.mountainSeaBranchStations() ?? []

    /// 從這一站到終點，接下來會不會經過山海線分開的區段（竹南－彰化之間）。
    /// 例如臺北往苗栗、臺北往嘉義會經過；臺北往基隆、臺北往新竹不會。
    /// 以沿鐵路的最短路徑判斷：本站之後的車站中有山線或海線的車站。
    func passesMountainSeaSection(from a: String, to b: String,
                                  adjacency: [String: [Edge]] = TRANetwork.sharedAdjacency,
                                  branch: Set<String> = TRANetwork.sharedMountainSeaBranch) -> Bool {
        guard let path = path(from: a, to: b, adjacency: adjacency) else { return false }
        return path.dropFirst().contains { branch.contains($0.stationID) }
    }
}

/// 「這一站到終點會不會經過山海線區段」的結果（最短路徑要算一下，同一組起訖站只算一次）
enum TRAMountainSeaSection {
    private static let lock = NSLock()
    nonisolated(unsafe) private static var memo: [String: Bool] = [:]

    static func passes(from a: String, to b: String?) -> Bool {
        guard let b, !b.isEmpty, a != b, let network = TRANetwork.shared else { return false }
        let key = "\(a)>\(b)"
        lock.lock()
        if let cached = memo[key] { lock.unlock(); return cached }
        lock.unlock()
        let result = network.passesMountainSeaSection(from: a, to: b)
        lock.lock()
        memo[key] = result
        lock.unlock()
        return result
    }

    /// 要標示的山線／海線：接下來不經過山海線區段就不標
    static func visibleTripLine(_ tripLine: String?, from a: String, to b: String?) -> String? {
        guard let tripLine, TripLineTagRule.isMountainOrSea(tripLine) else { return nil }
        return passes(from: a, to: b) ? tripLine : nil
    }
}

enum TripLineTagRule {
    static func isMountainOrSea(_ tripLine: String) -> Bool { tripLine == "山線" || tripLine == "海線" }
}

// MARK: 接下來幾站（車站卡片左右欄依東西排）

extension TRANetwork {
    /// 從 a 往 b 方向接下來的 count 站（不含 a）；路網上找不到路時空陣列
    func nextStations(from a: String, toward b: String, count: Int = 3,
                      adjacency: [String: [Edge]] = TRANetwork.sharedAdjacency) -> [Station] {
        guard let p = path(from: a, to: b, adjacency: adjacency) else { return [] }
        return p.dropFirst().prefix(count).compactMap { station(id: $0.stationID) }
    }

    /// 從 a 往 b 方向接下來三站的平均經度
    func nextStationsLongitude(from a: String, toward b: String,
                               adjacency: [String: [Edge]] = TRANetwork.sharedAdjacency) -> Double? {
        let next = nextStations(from: a, toward: b, adjacency: adjacency)
        guard !next.isEmpty else { return nil }
        return next.map(\.location.lon).reduce(0, +) / Double(next.count)
    }
}

/// 車站卡片用：「從 a 往 b 接下來三站的平均經度」，每組起訖算一次就記住
enum TRANextStationsHeading {
    private static let lock = NSLock()
    nonisolated(unsafe) private static var memo: [String: Double?] = [:]

    static func longitude(from a: String, toward b: String) -> Double? {
        guard !b.isEmpty, a != b, let network = TRANetwork.shared else { return nil }
        let key = "\(a)>\(b)"
        lock.lock()
        if let cached = memo[key] { lock.unlock(); return cached }
        lock.unlock()
        let result = network.nextStationsLongitude(from: a, toward: b)
        lock.lock()
        memo[key] = result
        lock.unlock()
        return result
    }

    nonisolated(unsafe) private static var namesMemo: [String: [String]] = [:]

    /// 欄位標題的站名（下一站・最近的特等／一等站），見 TRANetwork.headingStationNames
    static func names(from a: String, toward b: String) -> [String] {
        guard !b.isEmpty, a != b, let network = TRANetwork.shared else { return [] }
        let key = "\(a)>\(b)"
        lock.lock()
        if let cached = namesMemo[key] { lock.unlock(); return cached }
        lock.unlock()
        let result = network.headingStationNames(from: a, toward: b)
        lock.lock()
        namesMemo[key] = result
        lock.unlock()
        return result
    }
}

// MARK: 車站等級（車站卡片欄位標題用）

/// 臺鐵特等站、一等站（依維基百科「臺灣鐵路車站等級」，約 2021 年資料）
enum TRAStationClass {
    static let special: Set<String> = ["臺北", "臺中", "高雄", "花蓮"]
    static let first: Set<String> = [
        "基隆", "七堵", "南港", "松山", "萬華", "板橋", "樹林", "桃園", "中壢", "新竹", "竹南",
        "苗栗", "豐原",
        "彰化", "員林", "斗六", "嘉義", "新營", "臺南", "岡山", "新左營",
        "屏東", "潮州",
        "瑞芳", "宜蘭", "蘇澳新",
        "玉里", "臺東",
    ]

    static func isFirstClassOrAbove(_ name: String) -> Bool {
        let n = TRANetwork.normalize(name)
        return special.contains(n) || first.contains(n)
    }
}

extension TRANetwork {
    /// 欄位標題的站名：從 a 往 b 的下一站，加上下一站之後最近的特等／一等站
    /// （下一站本身是特等／一等站也一樣，再往後找下一個）；一路上都沒有時改用終點
    func headingStationNames(from a: String, toward b: String,
                             adjacency: [String: [Edge]] = TRANetwork.sharedAdjacency) -> [String] {
        guard let p = path(from: a, to: b, adjacency: adjacency) else { return [] }
        let names = p.dropFirst().compactMap { station(id: $0.stationID)?.name }
        guard let next = names.first else { return [] }
        let after = names.dropFirst()
        if let major = after.first(where: TRAStationClass.isFirstClassOrAbove) ?? after.last {
            return [next, major]
        }
        return [next]
    }
}
