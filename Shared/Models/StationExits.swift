import Foundation

/// 車站出口（座標依車站採用營運單位、TDX 或 OpenStreetMap）。
struct StationExit: Decodable, Hashable, Sendable, Identifiable {
    /// 出口編號（「1」「2」「M3」…）
    var ref: String
    var lat: Double
    var lon: Double
    /// 出口通往的地標（目前地圖上不顯示）
    var to: String?

    var id: String { ref }
    var location: GeoPoint { GeoPoint(lat: lat, lon: lon) }
}

/// 地下街出入口按商場分組，與各車站的站體及通道資料獨立。
struct UndergroundMall: Decodable, Sendable {
    let name: String
    let shortName: String
    let exits: [StationExit]

    static let bundled: [UndergroundMall] = {
        struct Dataset: Decodable {
            let malls: [UndergroundMall]
        }
        guard let url = Bundle.main.url(forResource: "underground_mall_exits", withExtension: "json"),
              let data = try? Data(contentsOf: url),
              let dataset = try? JSONDecoder().decode(Dataset.self, from: data) else { return [] }
        return dataset.malls
    }()
}

/// 一個車站的站體與出口（捷運、臺鐵、高鐵共用同一種格式）
struct StationExits: Decodable, Hashable, Sendable {
    /// 哪一種車站：捷運用路網 ID（`MetroSystem.id`，合併前的，如「TRTC」）；臺鐵「TRA」；高鐵「THSR」
    var system: String
    /// 站名（同路網資料裡的站名；高鐵不加「高鐵」）
    var name: String
    /// 各月台的中心線兩端 [[lat, lon], [lat, lon]]：每個月台沿它的方向畫一塊大廳（轉乘站各線月台方向不同時有好幾個）
    var platforms: [[[Double]]]?
    var exits: [StationExit]
    var footprints: [StationFootprint]?

    /// 對應地圖上車站的鍵（`system|name`）
    var key: String { Self.key(system: system, name: name) }
    static func key(system: String, name: String) -> String { "\(system)|\(name)" }
}

/// 經地理校準的位置圖輪廓。第 i 個線型對應頂點 i 到下一點（最後一點接回第一點）。
struct StationFootprint: Decodable, Hashable, Sendable {
    enum Edge: String, Decodable, Sendable { case solid, dashed, open }
    let ring: [GeoPoint]
    let edges: [Edge]

    var isValid: Bool { ring.count >= 3 && ring.count == edges.count && ring.allSatisfy(\.isValid) }

    /// 把連續同線型的邊串成折線，讓虛線在轉角連續；開口只填色。
    func lines(for style: Edge) -> [[GeoPoint]] {
        guard isValid else { return [] }
        if edges.allSatisfy({ $0 == style }) { return [ring + [ring[0]]] }
        return edges.indices.compactMap { i in
            let previous = (i + edges.count - 1) % edges.count
            guard edges[i] == style, edges[previous] != style else { return nil }
            var line = [ring[i]]
            var j = i
            repeat {
                j = (j + 1) % edges.count
                line.append(ring[j])
            } while edges[j] == style
            return line
        }
    }
}

/// 內建的車站站體與出口資料（`station_exits.json`）。
/// 之後新增捷運、臺鐵、高鐵車站時只要加資料，三張地圖（捷運路線圖、YouBike 地圖、大眾運輸地圖）都會自動畫出來。
struct StationExitData: Decodable, Sendable {
    var source: String
    var stations: [StationExits]

    static let bundled: StationExitData? = {
        guard let url = Bundle.main.url(forResource: "station_exits", withExtension: "json"),
              let data = try? Data(contentsOf: url) else { return nil }
        return try? JSONDecoder().decode(StationExitData.self, from: data)
    }()

    /// 內建資料以 `system|name` 查車站
    static let bundledByKey: [String: StationExits] =
        Dictionary((bundled?.stations ?? []).map { ($0.key, $0) }, uniquingKeysWith: { a, _ in a })

    /// 捷運站 ID → 原本的路網 ID：合併的路網（台北捷運＋機捷）裡分辨同名的車站（兩個「台北車站」、兩個「三重」）
    static let metroSystemByStationID: [String: String] = {
        guard let network = MetroNetwork.loadBundled(merged: false) else { return [:] }
        var result: [String: String] = [:]
        for system in network.systems {
            for station in system.stations { result[station.id] = system.id }
        }
        return result
    }()

    /// 捷運路線圖上一個車站點對應的資料鍵；沒有站體資料時是 nil
    static func metroKey(stationIDs: [String], name: String, system: String) -> String? {
        let origin = stationIDs.lazy.compactMap { metroSystemByStationID[$0] }.first ?? system
        let key = StationExits.key(system: origin, name: name)
        return bundledByKey[key] == nil ? nil : key
    }
}

/// 地圖放大到單一車站時畫的「車站大廳＋出口通道」（都是經緯度多邊形，跟著地圖縮放）。
///
/// - 大廳：每個月台一塊，沿月台方向的長方形，橫向移到地圖上的車站點（路線圖的線型跟實際月台會差幾公尺，對齊車站點看起來才一致；
///   轉乘站的各月台因此都通過車站點，十字、T 字交會），長度涵蓋月台與接到這塊大廳的出口
/// - 通道：從離出口最近的大廳上的點，拉一條直的通道到出口
struct StationExitPlan: Sendable {
    var name: String
    var concourses: [[GeoPoint]]
    var passages: [[GeoPoint]]
    var exits: [StationExit]
    let footprints: [StationFootprint]

    /// 大廳寬度（公尺）
    static let concourseWidth = 26.0
    /// 通道寬度（公尺）
    static let passageWidth = 7.0
    /// 大廳最多比月台長出多少（公尺），避免很遠的出口把大廳拉得太長
    static let maxExtension = 60.0
    /// 大廳兩端比最外側的出口再多出一點（公尺）
    static let endMargin = 4.0

    /// 一塊大廳：通過原點（車站點）、方向 `axis`，範圍 `lo...hi`（沿 axis 的公尺數）
    private struct Body {
        var axis: SIMD2<Double>
        var lo: Double
        var hi: Double
        var normal: SIMD2<Double> { [-axis.y, axis.x] }

        /// 大廳上離 p 最近的點（往內縮 2 公尺，跟大廳重疊、接縫才不會露出來）
        func nearest(to p: SIMD2<Double>) -> SIMD2<Double> {
            let half = StationExitPlan.concourseWidth / 2
            let t = min(max(StationExitPlan.dot(p, axis), lo + 2), hi - 2)
            let s = min(max(StationExitPlan.dot(p, normal), -half + 2), half - 2)
            return axis * t + normal * s
        }
    }

    init(station: StationExits, center: GeoPoint) {
        name = station.name
        exits = station.exits
        footprints = (station.footprints ?? []).filter(\.isValid)
        if !footprints.isEmpty {
            concourses = []
            passages = []
            return
        }

        // 以車站點為原點的平面座標（公尺），x 向東、y 向北
        let mPerLat = 110_540.0
        let mPerLon = 111_320.0 * cos(center.lat * .pi / 180)
        func local(_ g: GeoPoint) -> SIMD2<Double> { [(g.lon - center.lon) * mPerLon, (g.lat - center.lat) * mPerLat] }
        func geo(_ v: SIMD2<Double>) -> GeoPoint { GeoPoint(lat: center.lat + v.y / mPerLat, lon: center.lon + v.x / mPerLon) }
        let points = station.exits.map { local($0.location) }

        // 各月台的方向與範圍（沒有月台資料時，用最遠的兩個出口連線的方向）
        var bodies: [Body] = (station.platforms ?? []).compactMap { platform in
            let ends = platform.filter { $0.count >= 2 }.map { local(GeoPoint(lat: $0[0], lon: $0[1])) }
            guard ends.count >= 2, Self.length(ends[1] - ends[0]) > 1 else { return nil }
            let axis = (ends[1] - ends[0]) / Self.length(ends[1] - ends[0])
            let t0 = Self.dot(ends[0], axis), t1 = Self.dot(ends[1], axis)
            return Body(axis: axis, lo: min(t0, t1), hi: max(t0, t1))
        }
        if bodies.isEmpty {
            var axis = SIMD2<Double>(0, 1)
            if let pair = Self.farthestPair(points) { axis = (pair.1 - pair.0) / Self.length(pair.1 - pair.0) }
            bodies = [Body(axis: axis, lo: 0, hi: 0)]
        }

        // 每個出口接到最近的那塊大廳；大廳長度延伸到涵蓋接到它的出口，最多比月台長 `maxExtension`
        let owner = points.map { p in
            bodies.indices.min { Self.length(p - bodies[$0].nearest(to: p)) < Self.length(p - bodies[$1].nearest(to: p)) }!
        }
        bodies = bodies.enumerated().map { i, b in
            let projections = zip(points, owner).filter { $0.1 == i }.map { Self.dot($0.0, b.axis) }
            var body = b
            body.lo = max(min(b.lo, (projections.min() ?? b.lo) - Self.endMargin), b.lo - Self.maxExtension)
            body.hi = min(max(b.hi, (projections.max() ?? b.hi) + Self.endMargin), b.hi + Self.maxExtension)
            return body
        }
        let half = Self.concourseWidth / 2
        concourses = bodies.map { b in
            [b.axis * b.lo + b.normal * half, b.axis * b.hi + b.normal * half,
             b.axis * b.hi - b.normal * half, b.axis * b.lo - b.normal * half].map(geo)
        }

        // 通道：所有大廳上離出口最近的點 → 出口
        passages = points.compactMap { p in
            let start = bodies.map { $0.nearest(to: p) }.min { Self.length(p - $0) < Self.length(p - $1) }!
            guard Self.length(p - start) > 1 else { return nil }
            return Self.rectangle(from: start, to: p, width: Self.passageWidth).map(geo)
        }
    }

    fileprivate static func dot(_ a: SIMD2<Double>, _ b: SIMD2<Double>) -> Double { a.x * b.x + a.y * b.y }
    private static func length(_ v: SIMD2<Double>) -> Double { (v.x * v.x + v.y * v.y).squareRoot() }
    private static func farthestPair(_ points: [SIMD2<Double>]) -> (SIMD2<Double>, SIMD2<Double>)? {
        var best: (SIMD2<Double>, SIMD2<Double>, Double)?
        for i in points.indices {
            for j in points.indices where j > i {
                let d = length(points[j] - points[i])
                if d > (best?.2 ?? 1) { best = (points[i], points[j], d) }
            }
        }
        return best.map { ($0.0, $0.1) }
    }

    /// 從 a 到 b、寬 `width` 的長方形（b 端多延伸半個寬度，通道末端蓋得到出口標誌底下）
    private static func rectangle(from a: SIMD2<Double>, to b: SIMD2<Double>, width: Double) -> [SIMD2<Double>] {
        let d = (b - a) / length(b - a)
        let n = SIMD2<Double>(-d.y, d.x) * (width / 2)
        let end = b + d * (width / 2)
        return [a + n, end + n, end - n, a - n]
    }
}
