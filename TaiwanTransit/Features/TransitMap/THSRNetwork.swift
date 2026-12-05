import SwiftUI

/// 內建高鐵路線線型（`thsr_network.json`，資料來源 © OpenStreetMap contributors，ODbL）。
/// 車站沿用 `THSRLine.stations`，顯示位置對齊到路線中心線上。
struct THSRNetwork: Sendable {
    struct Station: Sendable {
        let id: String
        let name: String
        /// 對齊到路線中心線後的位置（地圖顯示用）
        let location: GeoPoint
    }

    /// 高鐵橘
    static let color = Color(hex: "#E46D1F")

    let segments: [[GeoPoint]]
    /// 每個點跟臺鐵共用路廊的程度（0：獨立路線，1：與臺鐵同一路廊，地圖上畫在臺鐵旁邊；資料建置時預先算好）
    let shifts: [[Double]]
    let stations: [Station]

    private struct File: Decodable {
        var path: [[[Double]]]
    }

    static let shared: THSRNetwork = {
        let bundle = Bundle(for: TaiwanTransitBundleToken.self)
        var segments: [[GeoPoint]] = []
        var shifts: [[Double]] = []
        if let url = bundle.url(forResource: "thsr_network", withExtension: "json") ?? Bundle.main.url(forResource: "thsr_network", withExtension: "json"),
           let data = try? Data(contentsOf: url),
           let file = try? JSONDecoder().decode(File.self, from: data) {
            let points = file.path.map { seg in seg.filter { $0.count >= 2 } }
            segments = points.map { seg in seg.map { GeoPoint(lat: $0[0], lon: $0[1]) } }
            shifts = points.map { seg in seg.map { $0.count >= 3 ? $0[2] : 0 } }
        }
        let stations = THSRLine.stations.map { st in
            Station(id: st.id, name: st.name,
                    location: segments.isEmpty ? st.location : MetroMapLayout.snap(st.location, to: segments, maxMeters: 150))
        }
        return THSRNetwork(segments: segments, shifts: shifts, stations: stations)
    }()
}
