import Foundation

/// 區間車：名稱是主線加「區」的路線（例如「紅7」的「紅7區」）。
/// 資料裡兩者是各自獨立的路線（代碼、站牌代碼都不同），而且去返程不一定一致
/// （紅7 去程往社子、紅7區 去程往捷運劍潭站），所以要用站序把兩條路線的站對起來。
enum ShortTurnRoutes {
    static let suffix = "區"

    /// 同名站牌超過這個距離就不算同一站（避免名稱重複的遠處站牌）
    static let sameStopDistance: Double = 400

    /// 區間車名稱對應的主線名稱（「紅7區」→「紅7」）；名稱不是「…區」回 nil
    static func mainName(of name: String) -> String? {
        guard name.hasSuffix(suffix), name.count > suffix.count else { return nil }
        return String(name.dropLast(suffix.count))
    }

    private struct Key: Hashable {
        var source: BusSource
        var city: String
        var name: String
    }

    /// 搜尋結果：主線也在清單裡時，拿掉它的區間車（只顯示「紅7」，點進去再一起看「紅7區」）。
    /// 只有區間車（例如直接搜尋「紅7區」）時照常顯示。
    static func collapse(_ routes: [BusRoute]) -> [BusRoute] {
        let names = Set(routes.map { Key(source: $0.source, city: $0.city, name: $0.name) })
        return routes.filter { r in
            guard let main = mainName(of: r.name) else { return true }
            return !names.contains(Key(source: r.source, city: r.city, name: main))
        }
    }

    /// 在路線清單裡找某條主線的區間車（同資料來源、同縣市、名稱為主線加「區」）
    static func shortTurn(of route: BusRoute, in candidates: [BusRoute]) -> BusRoute? {
        let target = route.name + suffix
        return candidates.first {
            $0.name == target && $0.source == route.source && $0.city == route.city && $0.id != route.id
        }
    }

    /// 主線一個方向與區間車的對應：區間車的哪個方向，以及主線站牌代碼 → 區間車站牌代碼。
    struct DirectionMatch: Hashable, Sendable {
        var direction: Int
        var stops: [String: String]
    }

    /// 在區間車的各方向中，找和主線這個方向依序相同站最多的那一個（至少 2 站才算）。
    static func match(_ main: RouteDirection, in candidates: [RouteDirection]) -> DirectionMatch? {
        var best: DirectionMatch?
        for d in candidates {
            let stops = orderedMatches(main.stops, d.stops)
            if stops.count >= 2, stops.count > (best?.stops.count ?? 0) {
                best = DirectionMatch(direction: d.direction, stops: stops)
            }
        }
        return best
    }

    /// 兩串站牌依站序比對（最長共同子序列）：對向的同名站順序相反，不會被配到。
    static func orderedMatches(_ main: [BusStop], _ sub: [BusStop]) -> [String: String] {
        let n = main.count, m = sub.count
        guard n > 0, m > 0 else { return [:] }
        // lcs[i][j]：main[i...] 與 sub[j...] 的最長共同子序列長度
        var lcs = Array(repeating: Array(repeating: 0, count: m + 1), count: n + 1)
        for i in stride(from: n - 1, through: 0, by: -1) {
            for j in stride(from: m - 1, through: 0, by: -1) {
                lcs[i][j] = isSameStop(main[i], sub[j]) ? lcs[i + 1][j + 1] + 1 : max(lcs[i + 1][j], lcs[i][j + 1])
            }
        }
        var result: [String: String] = [:]
        var i = 0, j = 0
        while i < n, j < m {
            if isSameStop(main[i], sub[j]), lcs[i][j] == lcs[i + 1][j + 1] + 1 {
                result[main[i].id] = sub[j].id
                i += 1
                j += 1
            } else if lcs[i + 1][j] >= lcs[i][j + 1] {
                i += 1
            } else {
                j += 1
            }
        }
        return result
    }

    /// 同一站位上和這條路線成對的主線／區間車（紅7 ↔ 紅7區），加入收藏時一起加。
    /// 同站可能有兩個方向的站牌：行進方向差太多的不算，再依下一站、站牌距離挑最接近的一個。
    static func companion(of stop: StationRouteStop, in stops: [StationRouteStop]) -> StationRouteStop? {
        func paired(_ a: BusRoute, _ b: BusRoute) -> Bool {
            guard a.source == b.source, a.city == b.city, a.id != b.id else { return false }
            return a.name + suffix == b.name || b.name + suffix == a.name
        }
        let candidates = stops.filter { $0.id != stop.id && paired($0.route, stop.route) }.filter { c in
            guard let h1 = stop.heading, let h2 = c.heading else { return true }
            let diff = abs((h1 - h2 + 540).truncatingRemainder(dividingBy: 360) - 180)
            return diff <= 90
        }
        func distance(_ c: StationRouteStop) -> Double {
            guard let a = stop.signLocation, let b = c.signLocation, a.isValid, b.isValid else { return .infinity }
            return a.distance(to: b)
        }
        return candidates.min { a, b in
            let na = a.nextStopName != nil && a.nextStopName == stop.nextStopName
            let nb = b.nextStopName != nil && b.nextStopName == stop.nextStopName
            if na != nb { return na }
            return distance(a) < distance(b)
        }
    }

    /// 同站位代碼，或同名且距離不遠
    static func isSameStop(_ a: BusStop, _ b: BusStop) -> Bool {
        if let s = a.stationID, !s.isEmpty, s == b.stationID { return true }
        guard a.name == b.name else { return false }
        guard a.location.isValid, b.location.isValid else { return true }
        return a.location.distance(to: b.location) <= sameStopDistance
    }
}

/// 路線頁上和主線一起顯示的區間車。
struct ShortTurnLink: Hashable, Sendable {
    var route: BusRoute
    /// 主線方向 → 區間車對應的方向與站牌
    var matches: [Int: ShortTurnRoutes.DirectionMatch]
    /// 區間車方向 → 主線方向
    private var mainDirection: [Int: Int] = [:]
    /// 區間車站牌代碼 → 主線站牌代碼
    private var mainStop: [String: String] = [:]
    /// 區間車站牌代碼 → 站牌（收藏時用區間車自己的站名、位置）
    private var shortTurnStops: [String: BusStop] = [:]
    /// 區間車方向 → 站序與線型（地圖上畫區間車行駛的路段用）
    private(set) var shortTurnDirections: [Int: RouteDirection] = [:]

    /// 兩條路線沒有任何方向對得上時回 nil
    init?(route: BusRoute, main: RouteDetail, shortTurn: RouteDetail) {
        var matches: [Int: ShortTurnRoutes.DirectionMatch] = [:]
        for d in main.directions {
            if let m = ShortTurnRoutes.match(d, in: shortTurn.directions) { matches[d.direction] = m }
        }
        guard !matches.isEmpty else { return nil }
        self.route = route
        self.matches = matches
        for (mainDir, m) in matches {
            if mainDirection[m.direction] == nil { mainDirection[m.direction] = mainDir }
            for (mainID, subID) in m.stops where mainStop[subID] == nil { mainStop[subID] = mainID }
        }
        for d in shortTurn.directions {
            for s in d.stops { shortTurnStops[s.id] = s }
            shortTurnDirections[d.direction] = d
        }
    }

    /// 主線某方向某站在區間車上的站牌與方向（加入收藏時一起加）；區間車沒停這站回 nil
    func shortTurnStop(direction: Int, mainStopID: String) -> (stop: BusStop, direction: Int)? {
        guard let m = matches[direction], let id = m.stops[mainStopID], let stop = shortTurnStops[id] else { return nil }
        return (stop, m.direction)
    }

    /// 主線某方向某站在區間車上的站牌代碼；區間車沒停這站回 nil
    func shortTurnStopID(direction: Int, mainStopID: String) -> String? {
        matches[direction]?.stops[mainStopID]
    }

    /// 這個方向區間車有沒有行駛
    func serves(direction: Int) -> Bool { matches[direction] != nil }

    /// 區間車的公車換成主線的方向與站牌，才能和主線的公車一起畫在地圖、時刻表上
    /// （方向對不上主線的公車略過，免得兩個方向都顯示）
    func mainLineVehicles(_ list: [BusVehicle]) -> [BusVehicle] {
        list.compactMap { v in
            var copy = v
            if let d = v.direction {
                guard let mapped = mainDirection[d] else { return nil }
                copy.direction = mapped
            }
            copy.stopID = v.stopID.flatMap { mainStop[$0] }
            return copy
        }
    }
}

// MARK: - 路線圖：區間車行駛的路段

extension ShortTurnRoutes {
    /// 主線一個方向的線型，依區間車有沒有行駛切成幾段（地圖上深淺分段用）。
    struct MapSegments: Hashable, Sendable {
        /// 區間車也有行駛的路段（深色）
        var covered: [[GeoPoint]] = []
        /// 只有主線行駛的路段（淺色）
        var mainOnly: [[GeoPoint]] = []
        /// 區間車沒走主線、另外繞行的路段（另外畫細線）
        var detours: [[GeoPoint]] = []
        /// 區間車有停的主線站牌代碼（沒停的站畫成淺色小點）
        var servedStopIDs: Set<String> = []
    }

    /// 站牌投影到線型上的位置：落在 path[index] → path[index + 1] 這一段的 point
    struct PathCut: Hashable {
        var index: Int
        var point: GeoPoint
    }

    /// 依站序把主線切段：相鄰兩站都有區間車停、而且在區間車上也是相鄰的兩站，這段才算區間車有行駛。
    /// 和時刻表一致：右欄是「—」的站，地圖上那一帶就是淺色。
    static func mapSegments(mainPath: [GeoPoint], mainStops: [BusStop],
                            subPath: [GeoPoint], subStops: [BusStop],
                            match: [String: String]) -> MapSegments? {
        let stops = mainStops.filter(\.location.isValid)
        let path = mainPath.count >= 2 ? mainPath : stops.map(\.location)
        guard stops.count >= 2, path.count >= 2, !match.isEmpty else { return nil }

        let subIndex = Dictionary(subStops.enumerated().map { ($1.id, $0) }, uniquingKeysWith: { a, _ in a })
        let cuts = projectAll(stops.map(\.location), onto: path)

        // 每一段（第 k 站 → 第 k+1 站）是否有區間車行駛
        var pieces: [(covered: Bool, points: [GeoPoint])] = []
        for k in 0..<(stops.count - 1) {
            var covered = false
            if let a = match[stops[k].id], let b = match[stops[k + 1].id],
               let ia = subIndex[a], let ib = subIndex[b] {
                covered = ib == ia + 1
            }
            pieces.append((covered, slice(path, from: cuts[k], to: cuts[k + 1])))
        }
        // 第一站之前、最後一站之後的線型併進頭尾兩段
        let head = Array(path[0...cuts[0].index]) + [cuts[0].point]
        pieces[0].points = head + pieces[0].points.dropFirst()
        let last = cuts[cuts.count - 1]
        let tail = last.index + 1 < path.count ? Array(path[(last.index + 1)...]) : []
        pieces[pieces.count - 1].points += tail

        var result = MapSegments()
        result.servedStopIDs = Set(stops.map(\.id).filter { match[$0] != nil })
        // 相鄰同類的段接起來
        var current: (covered: Bool, points: [GeoPoint])?
        func flush() {
            guard let c = current, c.points.count >= 2 else { return }
            if c.covered { result.covered.append(c.points) } else { result.mainOnly.append(c.points) }
        }
        for piece in pieces {
            if current?.covered == piece.covered {
                current?.points += piece.points.dropFirst()
            } else {
                flush()
                current = piece
            }
        }
        flush()
        result.detours = detours(subPath: subPath, subStops: subStops, matchedSubIDs: Set(match.values))
        return result
    }

    /// 區間車有停、但不是主線站牌的那幾站（前後接到最近的共同站）＝另外繞行的路段
    static func detours(subPath: [GeoPoint], subStops: [BusStop], matchedSubIDs: Set<String>) -> [[GeoPoint]] {
        let stops = subStops.filter(\.location.isValid)
        guard stops.count >= 2 else { return [] }
        let path = subPath.count >= 2 ? subPath : stops.map(\.location)
        let cuts = projectAll(stops.map(\.location), onto: path)
        var result: [[GeoPoint]] = []
        var i = 0
        while i < stops.count {
            guard !matchedSubIDs.contains(stops[i].id) else { i += 1; continue }
            var end = i
            while end + 1 < stops.count, !matchedSubIDs.contains(stops[end + 1].id) { end += 1 }
            let from = max(i - 1, 0), to = min(end + 1, stops.count - 1)
            if from < to { result.append(slice(path, from: cuts[from], to: cuts[to])) }
            i = end + 1
        }
        return result.filter { $0.count >= 2 }
    }

    /// 依序把每個點投影到線型上（只往前找，環狀線回到起點附近時不會跳回開頭）
    static func projectAll(_ points: [GeoPoint], onto path: [GeoPoint]) -> [PathCut] {
        var start = 0
        return points.map { p in
            let cut = project(p, onto: path, from: start)
            start = cut.index
            return cut
        }
    }

    /// 線型上（從第 start 段開始）離某點最近的位置
    static func project(_ p: GeoPoint, onto path: [GeoPoint], from start: Int = 0) -> PathCut {
        guard path.count >= 2 else { return PathCut(index: 0, point: path.first ?? p) }
        // 以該點為原點的平面座標（公尺），短距離內夠準
        let kx = 111_320 * cos(p.lat * .pi / 180), ky = 110_540.0
        func xy(_ q: GeoPoint) -> (Double, Double) { ((q.lon - p.lon) * kx, (q.lat - p.lat) * ky) }
        var best = PathCut(index: min(start, path.count - 2), point: path[min(start, path.count - 2)])
        var bestDistance = Double.infinity
        for i in min(start, path.count - 2)..<(path.count - 1) {
            let (ax, ay) = xy(path[i]), (bx, by) = xy(path[i + 1])
            let dx = bx - ax, dy = by - ay
            let length2 = dx * dx + dy * dy
            let t = length2 > 0 ? max(0, min(1, -(ax * dx + ay * dy) / length2)) : 0
            let cx = ax + t * dx, cy = ay + t * dy
            let d = (cx * cx + cy * cy).squareRoot()
            if d < bestDistance {
                bestDistance = d
                best = PathCut(index: i, point: GeoPoint(lat: p.lat + cy / ky, lon: p.lon + cx / kx))
            }
        }
        return best
    }

    /// 線型上兩個投影位置之間的那一段（含兩端）
    static func slice(_ path: [GeoPoint], from a: PathCut, to b: PathCut) -> [GeoPoint] {
        guard b.index >= a.index else { return [a.point, b.point] }
        let middle = b.index > a.index ? Array(path[(a.index + 1)...b.index]) : []
        // 投影點剛好落在線型頂點上時會重複，去掉相鄰的重複點
        var result: [GeoPoint] = []
        for p in [a.point] + middle + [b.point] where result.last != p { result.append(p) }
        return result
    }
}
