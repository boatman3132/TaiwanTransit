import MapKit

/// 依行駛方向排好的路線（地圖點），可以用「離起點多遠」找位置、方向，也可以把座標投影到路線上。
struct RoutePath: Sendable {
    let points: [MKMapPoint]
    /// 每個點從起點算起的累計長度（地圖點）
    let cumulative: [Double]
    /// 路線範圍
    let bounds: MKMapRect
    /// 這條路線附近，一個地圖點等於多少公尺
    let metersPerMapPoint: Double

    var total: Double { cumulative.last ?? 0 }

    init?(path: [GeoPoint]) {
        self.init(points: path.filter(\.isValid).map { MKMapPoint($0.coordinate) })
    }

    init?(points: [MKMapPoint]) {
        guard points.count >= 2 else { return nil }
        var cumulative = [0.0]
        cumulative.reserveCapacity(points.count)
        var rect = MKMapRect.null
        for (i, p) in points.enumerated() {
            if i > 0 {
                cumulative.append(cumulative[i - 1] + hypot(p.x - points[i - 1].x, p.y - points[i - 1].y))
            }
            rect = rect.union(MKMapRect(x: p.x, y: p.y, width: 0, height: 0))
        }
        guard let total = cumulative.last, total > 0 else { return nil }
        self.points = points
        self.cumulative = cumulative
        bounds = rect
        let midLat = MKMapPoint(x: rect.midX, y: rect.midY).coordinate.latitude
        metersPerMapPoint = MKMetersPerMapPointAtLatitude(midLat)
    }

    /// 線型上距離起點 `s` 的位置
    func point(at s: Double) -> MKMapPoint {
        let s = min(max(s, 0), total)
        var lo = 0, hi = cumulative.count - 1
        while hi - lo > 1 {
            let mid = (lo + hi) / 2
            if cumulative[mid] <= s { lo = mid } else { hi = mid }
        }
        let length = cumulative[hi] - cumulative[lo]
        let t = length > 0 ? (s - cumulative[lo]) / length : 0
        return MKMapPoint(x: points[lo].x + (points[hi].x - points[lo].x) * t,
                          y: points[lo].y + (points[hi].y - points[lo].y) * t)
    }

    /// 在 `s` 往前走的方向（度；正北 0、順時針），前後各取 `window` 地圖點
    func bearing(at s: Double, window: Double) -> Double? {
        let a = point(at: s - window), b = point(at: s + window)
        let dx = b.x - a.x, dy = b.y - a.y
        guard hypot(dx, dy) > 0 else { return nil }
        // 地圖點的 y 往南增加
        let degrees = atan2(dx, -dy) * 180 / .pi
        return degrees < 0 ? degrees + 360 : degrees
    }

    /// 把 `p` 投影到路線上：回傳離起點多遠（`s`）與離路線多遠（地圖點）。
    /// 路線繞回同一條路（環狀線、去回程重疊）時，在離路線差不多近（`slack` 內）的幾個位置中，挑最接近 `hint` 的那個。
    func project(_ p: MKMapPoint, near hint: Double?, slack: Double) -> (s: Double, distance: Double) {
        var candidates: [(s: Double, distance: Double)] = []
        candidates.reserveCapacity(points.count - 1)
        var best = Double.infinity
        for i in 0..<(points.count - 1) {
            let a = points[i], b = points[i + 1]
            let dx = b.x - a.x, dy = b.y - a.y
            let len2 = dx * dx + dy * dy
            let t = len2 > 0 ? min(max(((p.x - a.x) * dx + (p.y - a.y) * dy) / len2, 0), 1) : 0
            let d = hypot(p.x - (a.x + dx * t), p.y - (a.y + dy * t))
            candidates.append((cumulative[i] + (cumulative[i + 1] - cumulative[i]) * t, d))
            best = min(best, d)
        }
        let near = candidates.filter { $0.distance <= best + slack }
        if let hint {
            return near.min { abs($0.s - hint) < abs($1.s - hint) } ?? (0, best)
        }
        return near.min { $0.distance < $1.distance } ?? (0, best)
    }
}

/// 讓地圖上的公車沿著路線一直往前開，而不是等到下一筆位置才跳過去。
///
/// 做法（每台車各自計算，距離都是「沿著路線離起點多遠」）：
/// 1. 每筆位置投影到路線上，用前後兩筆的距離差 ÷ GPS 時間差估出平均速度（和前一次的估計各半平滑）；
///    第一筆沒有前一筆可比，先用車機回報的瞬間速度。
/// 2. GPS 時間通常比現在早 10～30 秒：「現在實際的位置」＝ 這筆位置 ＋ 速度 × 資料經過的時間。
/// 3. 收到新位置時，把畫面上的車速調成「下次更新時剛好到達那時候應該在的位置」：
///    畫面上的車跑太前面 → 放慢（最慢停住等，不會倒退）；落後 → 加速追上。差太多才直接移過去。
/// 4. 推算最多只比車機最後回報的位置往前 `maxLead` 公尺，到了就停在那裡等新資料：
///    塞車、等紅燈、停站上下客時，畫面上的車才不會離實際位置太遠。
final class BusMotionModel {
    let path: RoutePath
    /// 下一筆資料大約多久後來（秒）：用來決定修正的快慢
    var horizon: TimeInterval

    /// 離路線超過這個距離（公尺）就不沿路線推算，照原始位置顯示（繞駛、資料錯誤）
    static let maxOffRoute = 80.0
    /// 估計速度上限（公尺／秒，約 108 km/h，國道客運）
    static let maxSpeed = 30.0
    /// 第一筆用車機瞬間速度時的上限（公尺／秒）：瞬間速度不含停站，不要估太快
    static let maxInitialSpeed = 12.0
    /// 畫面上的車落後超過這個距離（公尺）就直接移過去
    static let snapBehind = 400.0
    /// 畫面上的車超前超過這個距離（公尺）就直接移回來
    static let snapAhead = 150.0
    /// 最多推算到最後回報位置前方多遠（公尺）
    static let maxLead = 150.0
    /// 資料超過這麼久（秒）就不再往前推算
    static let maxDataAge = 180.0

    private struct Track {
        /// 最後一筆位置（判斷是不是新資料）
        var location: GeoPoint
        var reportedAt: Date?
        /// 最後一筆位置投影在路線上的位置與 GPS 時間
        var fixS: Double
        var fixTime: Date
        /// 估計的平均速度（地圖點／秒）
        var speed: Double?
        /// 畫面上的車：從 t0 時在 s0，以 v 前進，最遠到 cap
        var s0: Double
        var t0: Date
        var v: Double
        var cap: Double

        func displayS(at now: Date) -> Double {
            min(s0 + v * max(now.timeIntervalSince(t0), 0), max(cap, s0))
        }
    }

    private var tracks: [String: Track] = [:]

    init(path: RoutePath, horizon: TimeInterval) {
        self.path = path
        self.horizon = max(horizon, 5)
    }

    var isEmpty: Bool { tracks.isEmpty }

    /// 收到一批公車位置。回傳在路線上（由這裡推算位置）的車牌；其他的車照原始位置顯示。
    @discardableResult
    func update(_ pins: [RouteDetailViewModel.BusPin], now: Date) -> Set<String> {
        let m = path.metersPerMapPoint
        var onRoute = Set<String>()
        var seen = Set<String>()
        for pin in pins {
            seen.insert(pin.plate)
            let old = tracks[pin.plate]
            // 同一筆資料（重新整理但車子還沒回報新位置）：照原本的推算繼續走
            if let old, old.location == pin.location, old.reportedAt == pin.updatedAt {
                onRoute.insert(pin.plate)
                continue
            }
            let hint = old?.displayS(at: now)
            let proj = path.project(MKMapPoint(pin.location.coordinate), near: hint, slack: 40 / m)
            guard proj.distance * m <= Self.maxOffRoute else {
                tracks[pin.plate] = nil
                continue
            }
            let time = min(pin.updatedAt ?? now, now)
            let age = min(max(now.timeIntervalSince(time), 0), Self.maxDataAge)

            // 平均速度：和上一筆比，沒有上一筆時用車機的瞬間速度
            var speed: Double?
            if let old {
                let dt = time.timeIntervalSince(old.fixTime)
                if dt >= 2, dt <= 300 {
                    let sample = max(proj.s - old.fixS, 0) / dt
                    speed = old.speed.map { 0.5 * $0 + 0.5 * sample } ?? sample
                } else {
                    speed = old.speed
                }
            } else if let kmh = pin.speed {
                speed = min(kmh / 3.6, Self.maxInitialSpeed) / m
            }
            let v = min(speed ?? 0, Self.maxSpeed / m)
            let fresh = now.timeIntervalSince(time) < Self.maxDataAge
            let lead = Self.maxLead / m
            let truthNow = min(proj.s + (fresh ? min(v * age, lead) : 0), path.total)

            var track = Track(location: pin.location, reportedAt: pin.updatedAt, fixS: proj.s, fixTime: time,
                              speed: speed, s0: truthNow, t0: now, v: v, cap: truthNow)
            if let current = hint,
               truthNow - current <= Self.snapBehind / m,
               current - truthNow <= Self.snapAhead / m {
                // 下次更新（horizon 秒後）時剛好到達那時候應該在的位置；不倒退，追趕也有上限
                let target = truthNow + v * horizon
                let maxCatchUp = min(max(v * 2, v + 8 / m), 35 / m)
                track.s0 = current
                track.v = min(max((target - current) / horizon, 0), maxCatchUp)
            }
            // 沒有新資料時最多推算到「下下次更新後再多 10 秒」；停著的車最多追到最後回報的位置
            let limit = fresh ? v * (age + horizon * 2 + 10) : 0
            track.cap = min(proj.s + min(limit, lead), path.total)
            tracks[pin.plate] = track
            onRoute.insert(pin.plate)
        }
        for plate in tracks.keys where !seen.contains(plate) { tracks[plate] = nil }
        return onRoute
    }

    /// 某台車現在在畫面上的位置與行駛方向
    func state(of plate: String, at now: Date) -> (s: Double, point: MKMapPoint, bearing: Double?)? {
        guard let track = tracks[plate] else { return nil }
        let s = track.displayS(at: now)
        return (s, path.point(at: s), path.bearing(at: s, window: 20 / path.metersPerMapPoint))
    }

    /// 某台車現在在路線上的位置（離起點多遠，公尺）：測試用
    func distanceAlongRoute(of plate: String, at now: Date) -> Double? {
        tracks[plate].map { $0.displayS(at: now) * path.metersPerMapPoint }
    }
}
