import SwiftUI

/// 內建阿里山林業鐵路路線線型與車站（`alishan_network.json`，資料來源 © OpenStreetMap contributors，ODbL；
/// 由 `tools/forest-railway/build_alishan_railway.py` 產生）。
/// 本線 嘉義－阿里山，以及神木線、沼平線、祝山線；車站顯示位置對齊到路線中心線上。
struct AlishanNetwork: Sendable {
    struct Station: Sendable {
        let name: String
        let location: GeoPoint
        /// 主要車站（嘉義、竹崎、奮起湖、阿里山）：圓點較大
        let major: Bool
    }

    /// 林鐵紅
    static let color = Color(hex: "#C8161D")
    /// 嘉義站與臺鐵共站：地圖上沿用臺鐵嘉義站，不另畫林鐵車站
    static let sharedWithTRA: Set<String> = ["嘉義"]

    let segments: [[GeoPoint]]
    /// 每個點跟臺鐵共用路廊的程度（0：獨立路線，1：與臺鐵同一路廊，畫在臺鐵旁邊；資料建置時預先算好）
    let shifts: [[Double]]
    let stations: [Station]

    private struct File: Decodable {
        struct Station: Decodable {
            var name: String
            var lat: Double
            var lon: Double
            var major: Bool?
        }
        var path: [[[Double]]]
        var stations: [Station]
    }

    static let shared: AlishanNetwork = {
        let bundle = Bundle(for: TaiwanTransitBundleToken.self)
        guard let url = bundle.url(forResource: "alishan_network", withExtension: "json")
                ?? Bundle.main.url(forResource: "alishan_network", withExtension: "json"),
              let data = try? Data(contentsOf: url),
              let file = try? JSONDecoder().decode(File.self, from: data) else {
            return AlishanNetwork(segments: [], shifts: [], stations: [])
        }
        let points = file.path.map { seg in seg.filter { $0.count >= 2 } }
        let segments = points.map { seg in seg.map { GeoPoint(lat: $0[0], lon: $0[1]) } }
        let shifts = points.map { seg in seg.map { $0.count >= 3 ? $0[2] : 0 } }
        let stations = file.stations.map { st in
            Station(name: st.name,
                    location: MetroMapLayout.snap(GeoPoint(lat: st.lat, lon: st.lon), to: segments, maxMeters: 150),
                    major: st.major ?? false)
        }
        return AlishanNetwork(segments: segments, shifts: shifts, stations: stations)
    }()
}
