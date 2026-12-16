import MapKit
import simd

/// 公車路線和捷運路線走同一條路時，讓公車線平行移到捷運線旁邊，兩條線都看得到。
///
/// 捷運線固定不動。公車線上每一點先記下：離捷運線多遠、往哪一側移（建立時算一次）；
/// 實際要移多少由「兩條線中心至少隔幾個螢幕點」決定，所以縮放地圖後重新換算即可：
/// 放大到馬路本來就分得開時不會多移，縮小時也不會疊在一起。
/// 預設移到行駛方向的右側（台灣靠右行駛），去回程走同一條路時會分在捷運線兩邊。
struct RouteLanes: Sendable {
    /// 離捷運線這麼近（公尺）、方向又差不多，才算走在同一條路上
    static let corridor = 45.0
    /// 方向差在 30 度內算平行
    static let minCosine = 0.866
    /// 平行不到這個長度（公尺）的不移（只是穿過路口）
    static let minRun = 90.0
    /// 中間斷開不到這個長度（公尺）的算同一段
    static let maxGap = 120.0
    /// 離開捷運線後，在這段距離（公尺）內漸漸回到原本的路上
    static let exitLength = 120.0
    /// 兩條線中心至少隔幾個螢幕點：捷運線半寬＋縫隙＋公車線半寬
    static let separation = Double(MetroMapStyle.lineWidth) / 2 + 1.5 + Double(RouteArrowStyle.lineWidth) / 2

    /// 線上一點要怎麼移
    struct Offset: Sendable {
        /// 往哪個方向移（單位向量，地圖點座標）
        var normal = SIMD2<Double>(0, 0)
        /// 目前在捷運線那一側多遠（地圖點；負值表示在另一側）
        var distance = 0.0
        /// 0：不移、1：移到完全分開
        var weight = 0.0

        /// 兩線至少隔 `target` 地圖點時要移多少
        func shift(target: Double) -> SIMD2<Double> {
            weight > 0 ? normal * (weight * max(target - distance, 0)) : .zero
        }
    }

    let route: RoutePath
    /// 路線切成小段後每個點離起點多遠（地圖點）
    let stations: [Double]
    let offsets: [Offset]

    var isEmpty: Bool { !offsets.contains { $0.weight > 0 } }

    init(route: RoutePath, metro: MetroSegmentIndex = .shared) {
        self.route = route
        let m = route.metersPerMapPoint
        let step = max(25 / m, route.total / 6_000)
        // 原本的轉折點都保留，長的線段再切細
        var s: [Double] = []
        for i in 0..<(route.cumulative.count - 1) {
            let a = route.cumulative[i], b = route.cumulative[i + 1]
            guard b > a else { continue }
            let n = max(Int(((b - a) / step).rounded(.up)), 1)
            for k in 0..<n { s.append(a + (b - a) * Double(k) / Double(n)) }
        }
        s.append(route.total)
        stations = s
        offsets = Self.offsets(route: route, stations: s, metro: metro)
    }

    private struct Match {
        /// 捷運線在行駛方向上的單位向量
        var direction: SIMD2<Double>
        /// 在捷運線右側多遠（地圖點）
        var right: Double
        var foot: SIMD2<Double>
    }

    private static func offsets(route: RoutePath, stations: [Double], metro: MetroSegmentIndex) -> [Offset] {
        var result = [Offset](repeating: Offset(), count: stations.count)
        let m = route.metersPerMapPoint
        let points = stations.map { SIMD2(route.point(at: $0).x, route.point(at: $0).y) }
        guard points.count >= 2 else { return result }

        // 1. 每個點找最近、方向差不多的捷運線段
        let matches: [Match?] = points.indices.map { i in
            let d = points[min(i + 1, points.count - 1)] - points[max(i - 1, 0)]
            let len = simd_length(d)
            guard len > 0, let hit = metro.nearest(to: points[i], direction: d / len,
                                                   within: corridor / m, minCosine: minCosine) else { return nil }
            let right = SIMD2(-hit.direction.y, hit.direction.x)
            return Match(direction: hit.direction, right: simd_dot(points[i] - hit.foot, right), foot: hit.foot)
        }

        // 2. 連續的點合成一段（中間短暫斷開的接起來）
        var runs: [ClosedRange<Int>] = []
        for i in matches.indices where matches[i] != nil {
            if let last = runs.last, (stations[i] - stations[last.upperBound]) * m <= maxGap {
                runs[runs.count - 1] = last.lowerBound...i
            } else {
                runs.append(i...i)
            }
        }
        runs = runs.filter { (stations[$0.upperBound] - stations[$0.lowerBound]) * m >= minRun }

        for (index, run) in runs.enumerated() {
            let inside = run.compactMap { matches[$0] }
            // 3. 整段移到同一側：明顯在捷運線左邊的就往左，其他一律往右
            let mean = inside.map(\.right).reduce(0, +) / Double(inside.count) * m
            let side: Double = mean < -12 ? -1 : 1
            func offset(_ match: Match) -> Offset {
                Offset(normal: SIMD2(-match.direction.y, match.direction.x) * side, distance: match.right * side, weight: 1)
            }
            var previous = run.lowerBound
            for i in run {
                guard let match = matches[i] else { continue }
                result[i] = offset(match)
                // 斷開的地方由兩端內插
                if i - previous > 1 {
                    let a = result[previous], b = result[i]
                    for k in (previous + 1)..<i {
                        let t = (stations[k] - stations[previous]) / max(stations[i] - stations[previous], 1e-9)
                        let n = a.normal * (1 - t) + b.normal * t
                        let len = simd_length(n)
                        result[k] = Offset(normal: len > 1e-6 ? n / len : b.normal, distance: a.distance * (1 - t) + b.distance * t, weight: 1)
                    }
                }
                previous = i
            }
            // 4. 兩端離開捷運線的路段：轉往同一側時自然離遠；直走（捷運線轉走）時漸漸回到原位；轉往另一側時直接穿過去
            func fade(from end: Int, through limit: Int, by step: Int) {
                guard let match = matches[end] else { return }
                let base = result[end]
                var i = end + step
                while step > 0 ? i <= limit : i >= limit {
                    let travelled = abs(stations[i] - stations[end]) * m
                    let distance = simd_dot(points[i] - match.foot, base.normal)
                    guard travelled < exitLength, distance > min(base.distance, 0) - 8 / m else { break }
                    result[i] = Offset(normal: base.normal, distance: distance, weight: min(1, 1.25 * (1 - travelled / exitLength)))
                    i += step
                }
            }
            let next = index + 1 < runs.count ? (run.upperBound + runs[index + 1].lowerBound) / 2 : points.count - 1
            let before = index > 0 ? (runs[index - 1].upperBound + run.lowerBound) / 2 + 1 : 0
            fade(from: run.upperBound, through: next, by: 1)
            fade(from: run.lowerBound, through: before, by: -1)
        }
        return smoothed(result)
    }

    /// 前後各一點平均，轉彎處比較順
    private static func smoothed(_ list: [Offset]) -> [Offset] {
        guard list.count > 2 else { return list }
        var result = list
        for i in 1..<(list.count - 1) where list[i].weight > 0 && list[i - 1].weight > 0 && list[i + 1].weight > 0 {
            let n = list[i - 1].normal + list[i].normal * 2 + list[i + 1].normal
            let len = simd_length(n)
            if len > 1 { result[i].normal = n / len }
            result[i].distance = (list[i - 1].distance + list[i].distance * 2 + list[i + 1].distance) / 4
        }
        return result
    }

    /// 路線上離起點 `s` 的地方要移多少
    func shift(at s: Double, target: Double) -> SIMD2<Double> {
        guard let last = stations.last, last > 0 else { return .zero }
        var lo = 0, hi = stations.count - 1
        while hi - lo > 1 {
            let mid = (lo + hi) / 2
            if stations[mid] <= s { lo = mid } else { hi = mid }
        }
        let length = stations[hi] - stations[lo]
        let t = length > 0 ? min(max((s - stations[lo]) / length, 0), 1) : 0
        return offsets[lo].shift(target: target) * (1 - t) + offsets[hi].shift(target: target) * t
    }

    /// 路線上離起點 `s` 的位置（已移到捷運線旁邊）
    func point(at s: Double, target: Double) -> MKMapPoint {
        route.point(at: s).moved(by: shift(at: s, target: target))
    }

    /// 整條路線移好後的線型
    func displayPath(target: Double) -> [MKMapPoint] {
        isEmpty ? route.points : stations.map { point(at: $0, target: target) }
    }

    /// 路線的某一段（依序的點）對應到路線上的距離；離路線太遠（另外繞行的路）回 nil
    /// `start`：路線繞回同一條路時，從離起點多遠的地方開始找
    func locate(_ part: [GeoPoint], after start: Double = 0) -> [Double]? {
        let slack = 5 / route.metersPerMapPoint
        var hint = start
        var result: [Double] = []
        for p in part {
            let hit = route.project(MKMapPoint(p.coordinate), near: hint, slack: slack)
            guard hit.distance <= slack * 2 else { return nil }
            result.append(hit.s)
            hint = hit.s
        }
        return result
    }

    /// 路線 `from`～`to` 之間移好後的線型
    func displayPath(from: Double, to: Double, target: Double) -> [MKMapPoint] {
        let inside = stations.filter { $0 > from && $0 < to }
        return ([from] + inside + [to]).map { point(at: $0, target: target) }
    }
}

extension MKMapPoint {
    func moved(by v: SIMD2<Double>) -> MKMapPoint { MKMapPoint(x: x + v.x, y: y + v.y) }
}

/// 全部捷運線段，依位置分格，快速找出某一點附近的線段
struct MetroSegmentIndex: Sendable {
    private struct Segment {
        var a: SIMD2<Double>
        var b: SIMD2<Double>
    }
    private struct Cell: Hashable {
        var x: Int
        var y: Int
    }
    /// 一格的邊長（地圖點，約 150 公尺）
    private static let cellSize = 1_100.0
    private var segments: [Segment] = []
    private var cells: [Cell: [Int]] = [:]

    /// App 內建的捷運路網
    static let shared = MetroSegmentIndex(lines: (MetroNetwork.loadBundled()?.systems ?? [])
        .flatMap(\.lines).flatMap(\.segments))

    init(lines: [[GeoPoint]]) {
        for line in lines {
            let points = line.map { MKMapPoint($0.coordinate) }
            for (p, q) in zip(points, points.dropFirst()) where p.x != q.x || p.y != q.y {
                let index = segments.count
                segments.append(Segment(a: SIMD2(p.x, p.y), b: SIMD2(q.x, q.y)))
                for x in Self.cell(min(p.x, q.x))...Self.cell(max(p.x, q.x)) {
                    for y in Self.cell(min(p.y, q.y))...Self.cell(max(p.y, q.y)) {
                        cells[Cell(x: x, y: y), default: []].append(index)
                    }
                }
            }
        }
    }

    private static func cell(_ v: Double) -> Int { Int((v / cellSize).rounded(.down)) }

    /// `radius` 內、方向和 `direction` 差不多的最近線段：垂足、線段方向（已轉成和 `direction` 同向）
    func nearest(to p: SIMD2<Double>, direction: SIMD2<Double>, within radius: Double, minCosine: Double)
        -> (foot: SIMD2<Double>, direction: SIMD2<Double>)? {
        var best: (distance: Double, foot: SIMD2<Double>, direction: SIMD2<Double>)?
        for x in Self.cell(p.x - radius)...Self.cell(p.x + radius) {
            for y in Self.cell(p.y - radius)...Self.cell(p.y + radius) {
                for i in cells[Cell(x: x, y: y)] ?? [] {
                    let d = segments[i].b - segments[i].a
                    let length = simd_length(d)
                    let unit = d / length
                    let cosine = simd_dot(unit, direction)
                    guard abs(cosine) >= minCosine else { continue }
                    let t = min(max(simd_dot(p - segments[i].a, unit), 0), length)
                    let foot = segments[i].a + unit * t
                    let distance = simd_length(p - foot)
                    if distance <= radius, distance < (best?.distance ?? .infinity) {
                        best = (distance, foot, cosine < 0 ? -unit : unit)
                    }
                }
            }
        }
        return best.map { ($0.foot, $0.direction) }
    }
}
