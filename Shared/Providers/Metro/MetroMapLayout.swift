import Foundation

/// 地圖上車站圓點的位置：每站對齊到所屬路線的中心線；
/// 轉乘站若各線月台相距很近合成一個點，相距較遠則各畫一點並以轉乘連接線相連。
struct MetroMapLayout: Sendable {
    struct Dot: Identifiable, Hashable, Sendable {
        /// 第一個成員的站 ID
        var id: String
        var name: String
        var point: GeoPoint
        /// 這個點所在路線的顏色（多線共用一點時有多個）
        var lineColors: [String]
        /// 站名有多條路線（轉乘站），用轉乘站樣式
        var isInterchange: Bool
        /// 同名車站的第一個點：顯示站名與時間／票價標籤
        var isPrimary: Bool
        var stationIDs: [String]
    }

    struct Link: Identifiable, Hashable, Sendable {
        var id: String
        var points: [GeoPoint]
    }

    var dots: [Dot]
    var links: [Link]

    /// 月台距離在此範圍內視為同一個點（公尺）
    static let mergeDistance = 35.0
    /// 對齊路線時最多移動的距離（公尺），超過表示資料異常、不移動
    static let maxSnapDistance = 80.0

    func primaryDot(named name: String) -> Dot? {
        dots.first { $0.name == name && $0.isPrimary }
    }

    static func displayName(stationID: String, name: String) -> String {
        stationID == "TYMC-A1" ? "機捷台北車站" : name
    }

    init(system: MetroSystem, singleInterchangeDot: Bool = false) {
        // 每個車站屬於哪一條路線
        var lineOfStation: [String: MetroLine] = [:]
        for line in system.lines {
            for branch in line.branches {
                for sid in branch where lineOfStation[sid] == nil { lineOfStation[sid] = line }
            }
        }

        // 1. 每站對齊到所屬路線中心線
        var snapped: [String: GeoPoint] = [:]
        for st in system.stations {
            if let line = lineOfStation[st.id] {
                snapped[st.id] = Self.snap(st.location, to: line.segments)
            } else {
                snapped[st.id] = st.location
            }
        }

        // 2. 依站名分組，月台相近者合併
        var dots: [Dot] = []
        var links: [Link] = []
        var order: [String] = []
        var byName: [String: [MetroStation]] = [:]
        for st in system.stations {
            let name = singleInterchangeDot ? Self.displayName(stationID: st.id, name: st.name) : st.name
            if byName[name] == nil { order.append(name) }
            byName[name, default: []].append(st)
        }
        for name in order {
            let members = byName[name] ?? []
            let lineIDs = Set(members.compactMap { lineOfStation[$0.id]?.id })
            let isInterchange = lineIDs.count > 1

            var clusters: [(ids: [String], points: [GeoPoint], colors: [String])] = []
            for st in members {
                let p = snapped[st.id] ?? st.location
                let color = lineOfStation[st.id]?.color(of: st.id) ?? "#888888"
                if let i = clusters.firstIndex(where: { Self.centroid($0.points).distance(to: p) <= Self.mergeDistance }) {
                    clusters[i].ids.append(st.id)
                    clusters[i].points.append(p)
                    if !clusters[i].colors.contains(color) { clusters[i].colors.append(color) }
                } else {
                    clusters.append(([st.id], [p], [color]))
                }
            }
            if singleInterchangeDot, isInterchange, let first = clusters.first {
                let points = clusters.flatMap(\.points)
                let lines = system.lines.filter { lineIDs.contains($0.id) }
                let center = Self.centroid(points)
                let point = Self.intersection(near: center, of: lines) ?? Self.centroid(first.points)
                // 路線沒有經過這個點的月台（例如南港展覽館、十四張各線不相交）：在自己的路線上另畫一個轉乘站圓點，
                // 再用轉乘連接線接到主要的點
                func passes(_ cluster: (ids: [String], points: [GeoPoint], colors: [String])) -> Bool {
                    cluster.ids.allSatisfy { id in
                        guard let line = lineOfStation[id] else { return true }
                        return Self.distance(from: point, to: line.segments) <= Self.onLineDistance
                    }
                }
                let joined = clusters.filter(passes)
                let separate = clusters.filter { !passes($0) }
                let main = joined.isEmpty ? [first] : joined
                let rest = joined.isEmpty ? Array(clusters.dropFirst()) : separate
                var colors: [String] = []
                for color in main.flatMap(\.colors) where !colors.contains(color) { colors.append(color) }
                dots.append(Dot(id: main[0].ids[0], name: name, point: point, lineColors: colors,
                                isInterchange: true, isPrimary: true, stationIDs: main.flatMap(\.ids)))
                for c in rest {
                    let p = Self.centroid(c.points)
                    dots.append(Dot(id: c.ids[0], name: name, point: p, lineColors: c.colors,
                                    isInterchange: true, isPrimary: false, stationIDs: c.ids))
                    links.append(Link(id: "link-\(name)-\(c.ids[0])", points: [point, p]))
                }
                continue
            }
            for (i, c) in clusters.enumerated() {
                dots.append(Dot(id: c.ids[0], name: name, point: Self.centroid(c.points), lineColors: c.colors,
                                isInterchange: isInterchange, isPrimary: i == 0, stationIDs: c.ids))
            }
            // 3. 多個點時，以轉乘連接線串起（從主要點依最近距離連接）
            if clusters.count > 1 {
                var remaining = clusters.map { Self.centroid($0.points) }
                var chain = [remaining.removeFirst()]
                while !remaining.isEmpty {
                    let last = chain.last!
                    let idx = remaining.indices.min { remaining[$0].distance(to: last) < remaining[$1].distance(to: last) }!
                    chain.append(remaining.remove(at: idx))
                }
                links.append(Link(id: "link-\(name)", points: chain))
            }
        }
        self.dots = dots
        self.links = links
    }

    /// 找出車站附近實際相交的線段，避免把遠處的交點當成站點。
    private static func intersection(near center: GeoPoint, of lines: [MetroLine]) -> GeoPoint? {
        let radius = 350.0
        let latPadding = radius / 110_540
        let lonPadding = radius / (111_320 * cos(center.lat * .pi / 180))
        let nearby = lines.map { line in
            line.segments.flatMap { path in
                zip(path, path.dropFirst()).filter { a, b in
                    min(a.lat, b.lat) <= center.lat + latPadding && max(a.lat, b.lat) >= center.lat - latPadding
                        && min(a.lon, b.lon) <= center.lon + lonPadding && max(a.lon, b.lon) >= center.lon - lonPadding
                }
            }
        }
        var best: GeoPoint?
        var bestDistance = radius
        for i in nearby.indices {
            for j in nearby.indices.dropFirst(i + 1) {
                for (a, b) in nearby[i] {
                    for (c, d) in nearby[j] {
                        let r = SIMD2(b.lon - a.lon, b.lat - a.lat)
                        let s = SIMD2(d.lon - c.lon, d.lat - c.lat)
                        let delta = SIMD2(c.lon - a.lon, c.lat - a.lat)
                        let determinant = r.x * s.y - r.y * s.x
                        guard abs(determinant) > 1e-15 else { continue }
                        let t = (delta.x * s.y - delta.y * s.x) / determinant
                        let u = (delta.x * r.y - delta.y * r.x) / determinant
                        guard (-1e-9...1 + 1e-9).contains(t), (-1e-9...1 + 1e-9).contains(u) else { continue }
                        let point = GeoPoint(lat: a.lat + t * r.y, lon: a.lon + t * r.x)
                        let distance = center.distance(to: point)
                        if distance < bestDistance {
                            best = point
                            bestDistance = distance
                        }
                    }
                }
            }
        }
        return best
    }

    static func centroid(_ points: [GeoPoint]) -> GeoPoint {
        guard !points.isEmpty else { return GeoPoint(lat: 0, lon: 0) }
        let lat = points.map(\.lat).reduce(0, +) / Double(points.count)
        let lon = points.map(\.lon).reduce(0, +) / Double(points.count)
        return GeoPoint(lat: lat, lon: lon)
    }

    /// 轉乘站合成一點時，點離某線在此距離內（公尺）才算該線經過這個點
    static let onLineDistance = 30.0

    /// 點到折線的最短距離（公尺）
    static func distance(from p: GeoPoint, to segments: [[GeoPoint]]) -> Double {
        let q = snap(p, to: segments, maxMeters: .infinity)
        return p.distance(to: q)
    }

    /// 把點投影到折線上最近的位置（區域平面近似，台灣範圍誤差可忽略）。
    static func snap(_ p: GeoPoint, to segments: [[GeoPoint]], maxMeters: Double = maxSnapDistance) -> GeoPoint {
        let mPerLat = 110_540.0
        let mPerLon = 111_320.0 * cos(p.lat * .pi / 180)
        func local(_ g: GeoPoint) -> (x: Double, y: Double) { ((g.lon - p.lon) * mPerLon, (g.lat - p.lat) * mPerLat) }
        var best: (x: Double, y: Double)?
        var bestD = Double.infinity
        for seg in segments where seg.count >= 2 {
            for i in 0..<(seg.count - 1) {
                let a = local(seg[i]), b = local(seg[i + 1])
                let dx = b.x - a.x, dy = b.y - a.y
                let len2 = dx * dx + dy * dy
                let t = len2 == 0 ? 0 : max(0, min(1, -(a.x * dx + a.y * dy) / len2))
                let q = (x: a.x + t * dx, y: a.y + t * dy)
                let d = (q.x * q.x + q.y * q.y).squareRoot()
                if d < bestD { bestD = d; best = q }
            }
        }
        guard let q = best, bestD <= maxMeters else { return p }
        return GeoPoint(lat: p.lat + q.y / mPerLat, lon: p.lon + q.x / mPerLon)
    }

    /// 每個路網只計算一次
    @MainActor private static var cache: [String: MetroMapLayout] = [:]

    @MainActor static func cached(for system: MetroSystem, singleInterchangeDot: Bool = false) -> MetroMapLayout {
        let key = "\(system.id)-\(system.stations.count)-\(system.lines.count)-\(singleInterchangeDot)"
        if let c = cache[key] { return c }
        let layout = MetroMapLayout(system: system, singleInterchangeDot: singleInterchangeDot)
        cache[key] = layout
        return layout
    }
}
