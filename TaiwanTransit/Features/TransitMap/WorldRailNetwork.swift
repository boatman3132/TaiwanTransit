import SwiftUI

/// 大眾運輸地圖可以看的國家
enum TransitMapCountry: String, CaseIterable, Identifiable, Hashable {
    case taiwan = "tw", japan = "jp", korea = "kr", china = "cn"

    var id: String { rawValue }

    var title: String {
        switch self {
        case .taiwan: return "台灣"
        case .japan: return "日本"
        case .korea: return "韓國"
        case .china: return "中國"
        }
    }
}

/// 內建的國外鐵路路網（`world_rail_jp.json`、`world_rail_kr.json`、`world_rail_cn.json`）：路線線型、車站與停靠順序。
/// 由 `tools/world-rail/build_app_resources.py` 從 `搭車通鐵路資料_JP_CN/` 的成果檔產生，座標都是 WGS84。
/// - 日本：新幹線全線與 JR 在來線主要幹線，國土數值情報（鉄道データ）CC BY 4.0
/// - 韓國：高速鐵路（KTX、SRT 專用線），© OpenStreetMap contributors（ODbL），以 KORAIL、SR 公開資料核對
/// - 中國：高速鐵路，© OpenStreetMap contributors（ODbL）
struct WorldRailNetwork: Sendable {
    struct Station: Sendable, Identifiable {
        let id: String
        /// 繁體中文站名
        let name: String
        /// 當地寫法（日文、韓文、簡體中文）；跟 `name` 一樣時是 nil
        let localName: String?
        let englishName: String?
        /// 已對齊到路線上的位置
        let location: GeoPoint
        /// 縮小地圖時優先顯示站名
        let major: Bool
    }

    struct Line: Sendable, Identifiable {
        enum Kind: String, Decodable, Sendable { case highspeed, upgraded, conventional }

        let id: String
        let name: String
        let localName: String?
        let englishName: String?
        let operatorName: String?
        let kind: Kind
        let color: String
        let lengthKm: Double
        let segments: [[GeoPoint]]
        /// 依行車順序的車站（`stations` 裡的位置）；第一條是本線，其餘是支線
        let sequences: [[Int]]
    }

    /// 車站卡片上的一條路線：這一站在這條線上的前後站
    struct Stop: Identifiable {
        let line: Line
        let previous: [Station]
        let next: [Station]
        var id: String { line.id }
    }

    let country: String
    let source: String
    let dataAsOf: String
    let lines: [Line]
    let stations: [Station]
    /// 車站（`stations` 裡的位置）→ 經過的路線（`lines` 裡的位置，高速鐵路在前）
    private let linesByStation: [[Int]]
    private let indexByID: [String: Int]

    // MARK: 讀檔

    private struct File: Decodable {
        struct Line: Decodable {
            var id: String
            var name: String
            var local: String?
            var en: String?
            var `operator`: String?
            var kind: WorldRailNetwork.Line.Kind
            var color: String
            var km: Double
            var path: [String]
            var stations: [[Int]]
        }
        struct Station: Decodable {
            var id: String
            var name: String
            var local: String?
            var en: String?
            var lat: Double
            var lon: Double
            var major: Bool?
        }
        var country: String
        var source: String
        var dataAsOf: String
        var lines: [Line]
        var stations: [Station]
    }

    init(data: Data) throws {
        let file = try JSONDecoder().decode(File.self, from: data)
        country = file.country
        source = file.source
        dataAsOf = file.dataAsOf
        stations = file.stations.map {
            Station(id: $0.id, name: $0.name, localName: $0.local, englishName: $0.en,
                    location: GeoPoint(lat: $0.lat, lon: $0.lon), major: $0.major ?? false)
        }
        lines = file.lines.map {
            Line(id: $0.id, name: $0.name, localName: $0.local, englishName: $0.en, operatorName: $0.operator,
                 kind: $0.kind, color: $0.color, lengthKm: $0.km, segments: $0.path.map(Self.decodePolyline),
                 sequences: $0.stations)
        }
        var serving = [[Int]](repeating: [], count: file.stations.count)
        for (i, line) in file.lines.enumerated() {
            for s in Set(line.stations.joined()) where serving.indices.contains(s) { serving[s].append(i) }
        }
        linesByStation = serving
        indexByID = Dictionary(file.stations.enumerated().map { ($1.id, $0) }, uniquingKeysWith: { a, _ in a })
    }

    static func loadBundled(_ country: TransitMapCountry) -> WorldRailNetwork? {
        let name = "world_rail_\(country.rawValue)"
        guard let url = Bundle(for: TaiwanTransitBundleToken.self).url(forResource: name, withExtension: "json")
                ?? Bundle.main.url(forResource: name, withExtension: "json"),
              let data = try? Data(contentsOf: url) else { return nil }
        return try? WorldRailNetwork(data: data)
    }

    /// Google 編碼折線（1e-5 度）
    static func decodePolyline(_ text: String) -> [GeoPoint] {
        var result: [GeoPoint] = []
        var lat = 0, lon = 0, value = 0, shift = 0
        var isLat = true
        for byte in text.utf8 {
            let b = Int(byte) - 63
            value |= (b & 0x1F) << shift
            shift += 5
            guard b < 0x20 else { continue }
            let delta = value & 1 == 1 ? ~(value >> 1) : value >> 1
            if isLat {
                lat += delta
            } else {
                lon += delta
                result.append(GeoPoint(lat: Double(lat) / 1e5, lon: Double(lon) / 1e5))
            }
            isLat.toggle()
            value = 0
            shift = 0
        }
        return result
    }

    // MARK: 查詢

    func station(id: String) -> Station? { indexByID[id].map { stations[$0] } }

    func isHighSpeed(stationAt index: Int) -> Bool {
        linesByStation[index].contains { lines[$0].kind == .highspeed }
    }

    /// 經過這一站的路線，以及各線的前後站（支線從這一站分出去時，會有兩個以上的下一站）
    func stops(at station: Station) -> [Stop] {
        guard let index = indexByID[station.id] else { return [] }
        return linesByStation[index].map { li in
            let line = lines[li]
            var previous: [Int] = [], next: [Int] = []
            for seq in line.sequences {
                for (i, s) in seq.enumerated() where s == index {
                    if i > 0, !previous.contains(seq[i - 1]) { previous.append(seq[i - 1]) }
                    if i + 1 < seq.count, !next.contains(seq[i + 1]) { next.append(seq[i + 1]) }
                }
            }
            return Stop(line: line, previous: previous.map { stations[$0] }, next: next.map { stations[$0] })
        }
    }

    /// 用繁中、當地文字或英文站名找車站：完全相同的在前，其次是開頭相同、主要車站
    func search(_ query: String, limit: Int = 6) -> [Station] {
        let q = Self.normalized(query)
        guard !q.isEmpty else { return [] }
        var hits: [(rank: Int, station: Station)] = []
        for st in stations {
            let names = [st.name, st.localName, st.englishName].compactMap { $0.map(Self.normalized) }
            guard names.contains(where: { $0.contains(q) }) else { continue }
            let match = names.contains(q) ? 0 : names.contains(where: { $0.hasPrefix(q) }) ? 2 : 4
            hits.append((match + (st.major ? 0 : 1), st))
        }
        return hits.sorted { $0.rank < $1.rank }.prefix(limit).map(\.station)
    }

    private static func normalized(_ text: String) -> String {
        var s = text.trimmingCharacters(in: .whitespacesAndNewlines)
            .folding(options: [.caseInsensitive, .diacriticInsensitive, .widthInsensitive], locale: nil)
            .replacingOccurrences(of: "臺", with: "台")
            .replacingOccurrences(of: " ", with: "").replacingOccurrences(of: "-", with: "")
        for suffix in ["車站", "駅", "站", "역"] where s.count > suffix.count && s.hasSuffix(suffix) {
            s.removeLast(suffix.count)
            break
        }
        return s
    }
}
