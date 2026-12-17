import Foundation

/// 內建臺鐵路網（路線線型與車站；資料來源 © OpenStreetMap contributors，ODbL）。
/// 車站 id 即 TDX 臺鐵車站代碼（4 碼），可直接用於時刻查詢。
struct TRANetwork: Decodable, Sendable {
    struct Line: Decodable, Identifiable, Hashable, Sendable {
        var id: String
        var name: String
        var color: String
        /// 幹線（縱貫、山線、海線、宜蘭、北迴、臺東、南迴、屏東）；其餘為支線
        var main: Bool
        var path: [[[Double]]]

        var segments: [[GeoPoint]] {
            path.map { seg in seg.compactMap { $0.count >= 2 ? GeoPoint(lat: $0[0], lon: $0[1]) : nil } }
        }
    }

    struct Station: Decodable, Identifiable, Hashable, Sendable {
        var id: String
        var name: String
        var lat: Double
        var lon: Double
        /// 主要車站（圓點較大、搜尋時排前面、轉乘優先）。地圖縮小時留哪些站看 `grade`（見 `StationTier`）
        var major: Bool
        /// 車站等級：0 特等、1 一等、2 二等、3 三等、4 簡易、5 招呼
        var grade: Int?
        /// 對齊到路線中心線後的位置（資料建置時預先計算）
        var dlat: Double?
        var dlon: Double?

        var location: GeoPoint { GeoPoint(lat: lat, lon: lon) }
        var mapPoint: GeoPoint? { dlat.flatMap { la in dlon.map { GeoPoint(lat: la, lon: $0) } } }
        var railStation: RailStation { RailStation(id: id, name: name, city: nil) }
    }

    var source: String
    var lines: [Line]
    var stations: [Station]

    static func loadBundled(bundle: Bundle = .main) -> TRANetwork? {
        guard let url = bundle.url(forResource: "tra_network", withExtension: "json"),
              let data = try? Data(contentsOf: url) else { return nil }
        return try? JSONDecoder().decode(TRANetwork.self, from: data)
    }

    /// App 內共用一份（解析一次）
    static let shared: TRANetwork? = loadBundled(bundle: Bundle(for: TaiwanTransitBundleToken.self)) ?? loadBundled()

    func station(id: String) -> Station? { stations.first { $0.id == id } }

    /// 站名搜尋（「台」「臺」視為相同）
    func search(_ query: String) -> [Station] {
        let q = Self.normalize(query.trimmed)
        guard !q.isEmpty else { return [] }
        return stations
            .filter { Self.normalize($0.name).contains(q) || $0.id.hasPrefix(q) }
            .sorted { a, b in
                let pa = Self.normalize(a.name).hasPrefix(q), pb = Self.normalize(b.name).hasPrefix(q)
                if pa != pb { return pa }
                if a.major != b.major { return a.major }
                return a.name.count < b.name.count
            }
    }

    static func normalize(_ s: String) -> String { s.replacingOccurrences(of: "台", with: "臺") }

    func nearest(to point: GeoPoint) -> Station? {
        stations.min { $0.location.distance(to: point) < $1.location.distance(to: point) }
    }

    /// 經過此站（200 公尺內）的路線
    func lines(serving station: Station) -> [Line] {
        lines.filter { line in
            MetroMapLayout.snap(station.location, to: line.segments, maxMeters: .infinity).distance(to: station.location) <= 200
        }
    }

    /// 車站對齊到最近路線中心線後的位置（地圖顯示用）。
    /// 先找出真正最近的路線（不限距離），距離在 80 公尺內才移動，否則保留原位置。
    func displayPoint(of station: Station) -> GeoPoint {
        var best = station.location
        var bestD = Double.infinity
        for line in lines {
            let p = MetroMapLayout.snap(station.location, to: line.segments, maxMeters: .infinity)
            let d = p.distance(to: station.location)
            if d < bestD { bestD = d; best = p }
        }
        return bestD <= MetroMapLayout.maxSnapDistance ? best : station.location
    }

    /// 所有車站的顯示位置：優先用資料中預先算好的位置，缺值才即時計算
    static let sharedDisplayPoints: [String: GeoPoint] = {
        guard let network = shared else { return [:] }
        var map: [String: GeoPoint] = [:]
        for st in network.stations { map[st.id] = st.mapPoint ?? network.displayPoint(of: st) }
        return map
    }()

    /// 估算兩站間鐵路距離（示範資料用）：優先沿路網計算，找不到路徑時用直線距離×1.25
    func estimatedRailKm(from a: String, to b: String) -> Double? {
        guard let s1 = station(id: a), let s2 = station(id: b) else { return nil }
        if let km = path(from: a, to: b)?.last?.km { return km }
        return s1.location.distance(to: s2.location) / 1000 * 1.25
    }
}
