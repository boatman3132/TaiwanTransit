import Foundation

/// 一段路怎麼走
enum TravelMode: Hashable, Sendable {
    case walk, ride
}

/// 導航指示：走到路線上的 `offset`（離這段起點幾公尺）時要做的動作，例如「右轉進入復興南路一段」
struct NavStep: Hashable, Sendable {
    var instruction: String
    var offset: Double
}

/// 一段可以導航的路線：線型、沿路的指示、預估時間。只有純計算，不碰網路與定位。
struct NavRoute: Hashable, Sendable {
    let mode: TravelMode
    let points: [GeoPoint]
    /// 每個點離起點多遠（沿路線，公尺）
    let cumulative: [Double]
    private(set) var steps: [NavStep]
    let duration: TimeInterval

    var length: Double { cumulative.last ?? 0 }

    /// `segments`：依序的每一段線型，以及走完這段後要做的動作（Apple 地圖的 `MKRoute.Step` 就是這樣定義的）
    init(mode: TravelMode, segments: [(instruction: String, points: [GeoPoint])], duration: TimeInterval) {
        var points: [GeoPoint] = []
        var cumulative: [Double] = []
        var steps: [NavStep] = []
        for segment in segments {
            for p in segment.points {
                if let last = points.last {
                    if last == p { continue }
                    cumulative.append(cumulative[cumulative.count - 1] + last.distance(to: p))
                } else {
                    cumulative.append(0)
                }
                points.append(p)
            }
            if !segment.instruction.isEmpty {
                steps.append(NavStep(instruction: segment.instruction, offset: cumulative.last ?? 0))
            }
        }
        self.mode = mode
        self.points = points
        self.cumulative = cumulative
        self.steps = steps
        self.duration = duration
    }

    /// 最後的指示改成 `text`（Apple 只會寫「抵達目的地」，這裡要分清楚是借車站、還車站還是目的地）
    func arriving(_ text: String) -> NavRoute {
        var copy = self
        // 離終點 1 公尺內的指示就是「抵達」
        copy.steps.removeAll { $0.offset >= length - 1 }
        copy.steps.append(NavStep(instruction: text, offset: length))
        return copy
    }

    // MARK: 目前走到哪裡

    struct Position: Equatable, Sendable {
        /// 沿路線走了多遠（公尺）
        var offset: Double
        /// 離路線多遠（公尺）
        var distance: Double
    }

    /// 把定位點對應到路線上。`last` 是上一次走到哪裡：路線來回經過同一條路時，優先留在附近，不會忽然跳到後面。
    func position(of p: GeoPoint, last: Double? = nil) -> Position? {
        guard points.count >= 2 else {
            return points.first.map { Position(offset: 0, distance: $0.distance(to: p)) }
        }
        let kx = 111_320 * cos(p.lat * .pi / 180), ky = 110_540.0
        func local(_ g: GeoPoint) -> (x: Double, y: Double) { ((g.lon - p.lon) * kx, (g.lat - p.lat) * ky) }
        var best: Position?
        var nearby: Position?
        for i in 1..<points.count {
            let a = local(points[i - 1]), b = local(points[i])
            let dx = b.x - a.x, dy = b.y - a.y
            let squared = dx * dx + dy * dy
            let t = squared > 0 ? min(1, max(0, -(a.x * dx + a.y * dy) / squared)) : 0
            let candidate = Position(offset: cumulative[i - 1] + t * (cumulative[i] - cumulative[i - 1]),
                                     distance: hypot(a.x + t * dx, a.y + t * dy))
            if candidate.distance < best?.distance ?? .infinity { best = candidate }
            if let last, candidate.offset >= last - 50, candidate.offset <= last + 300,
               candidate.distance < nearby?.distance ?? .infinity { nearby = candidate }
        }
        guard let best else { return nil }
        if let nearby, nearby.distance <= max(30, best.distance + 10) { return nearby }
        return best
    }

    /// 走到 `offset` 之後的下一個指示（剛經過的、起點的「出發」不算）
    func nextStep(after offset: Double) -> (index: Int, step: NavStep)? {
        if let i = steps.firstIndex(where: { $0.offset > max(offset + 3, 1) }) { return (i, steps[i]) }
        return steps.indices.last.map { ($0, steps[$0]) }
    }

    func remainingDistance(from offset: Double) -> Double { max(0, length - offset) }

    func remainingTime(from offset: Double) -> TimeInterval {
        length > 0 ? duration * remainingDistance(from: offset) / length : 0
    }
}
