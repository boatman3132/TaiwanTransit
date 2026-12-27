import Foundation

/// 車站分級：地圖縮小時，級別低的車站先收起來（圓點與站名一起）。
///
/// | 分級 | 臺鐵 | 高鐵 | 捷運（每個路網各自排名） |
/// |---|---|---|---|
/// | `primary` | 特等站 | 直達車停靠站 | 進出站人數前 10% |
/// | `important` | 一等站 | 跳站車停靠站 | 前 1/3 |
/// | `regular` | 其他 | 其他 | 其他 |
enum StationTier: Int, Comparable, Sendable {
    case regular, important, primary

    static func < (a: StationTier, b: StationTier) -> Bool { a.rawValue < b.rawValue }
}

/// 地圖縮放到哪一級：全部車站 → 重要以上 → 只有主要 → 只有路線
enum StationDetail: Int, Comparable, Sendable {
    case linesOnly, primary, important, all

    static func < (a: StationDetail, b: StationDetail) -> Bool { a.rawValue < b.rawValue }

    func shows(_ tier: StationTier) -> Bool {
        switch self {
        case .linesOnly: return false
        case .primary: return tier >= .primary
        case .important: return tier >= .important
        case .all: return true
        }
    }
}

/// 各種路網在多大的比例尺換級（螢幕上每一點代表幾公尺，數字越大地圖縮得越小）。
/// 只看比例尺，不看畫面移到哪裡：同樣的縮放程度，留下來的車站永遠一樣。
struct StationTierLimits: Equatable, Sendable {
    /// 到這個比例尺為止顯示全部車站
    let all: Double
    /// 到這個比例尺為止顯示 `important` 以上
    let important: Double
    /// 到這個比例尺為止只顯示 `primary`；再縮小只剩路線
    let primary: Double

    static let metro = StationTierLimits(all: 28, important: 70, primary: 160)
    static let tra = StationTierLimits(all: 90, important: 300, primary: 650)
    static let hsr = StationTierLimits(all: 250, important: 400, primary: 650)
    /// 阿里山林鐵只分主要車站（竹崎、奮起湖、阿里山）與其他站，比例尺跟臺鐵一樣
    static let alishan = StationTierLimits(all: 90, important: 300, primary: 300)

    func detail(atMetersPerPoint scale: Double) -> StationDetail {
        if scale <= all { return .all }
        if scale <= important { return .important }
        return scale <= primary ? .primary : .linesOnly
    }
}

extension TRANetwork.Station {
    var tier: StationTier {
        switch grade {
        case 0: return .primary
        case 1: return .important
        default: return .regular
        }
    }

    /// 站名互相重疊時誰優先：先比分級，再比等級（二等 > 三等 > 簡易 > 招呼）
    var priority: Double { Double(tier.rawValue) + Double(max(0, 5 - (grade ?? 5))) / 10 }
}

extension THSRNetwork.Station {
    /// 直達車（01xx 車次）停靠站
    private static let direct: Set<String> = ["南港", "台北", "板橋", "台中", "左營"]
    /// 只有站站停的車（08xx）與少數班次會停：跳站車（06xx）不停
    private static let localOnly: Set<String> = ["苗栗", "彰化", "雲林"]

    /// 排在臺鐵特等站之後、一等站之前
    var priority: Double { Double(tier.rawValue) + 0.45 }

    var tier: StationTier {
        if Self.direct.contains(name) { return .primary }
        return Self.localOnly.contains(name) ? .regular : .important
    }
}

/// 捷運各站每日進出站人次（`metro_ridership.json`，由 `tools/station-tiers/build_station_tiers.py` 產生）。
/// 各路網規模差很多（臺北的小站比臺中的大站人多），所以在自己的路網裡排名，不比絕對人數。
struct MetroRidership: Sendable {
    /// 進出站人數排在前面多少比例是 `primary`、`important`
    static let primaryShare = 0.1, importantShare = 1.0 / 3

    /// 站 ID → 分級、在路網裡的排名（1：最多人，接近 0：最少）、人數
    private let ranks: [String: (tier: StationTier, rank: Double, count: Int)]

    static let shared: MetroRidership = {
        struct File: Decodable { var daily: [String: Int] }
        let bundle = Bundle(for: TaiwanTransitBundleToken.self)
        guard let url = bundle.url(forResource: "metro_ridership", withExtension: "json")
                ?? Bundle.main.url(forResource: "metro_ridership", withExtension: "json"),
              let data = try? Data(contentsOf: url),
              let file = try? JSONDecoder().decode(File.self, from: data) else { return MetroRidership(daily: [:], systems: []) }
        return MetroRidership(daily: file.daily, systems: MetroNetwork.loadBundled()?.systems ?? [])
    }()

    init(daily: [String: Int], systems: [MetroSystem]) {
        var ranks: [String: (tier: StationTier, rank: Double, count: Int)] = [:]
        for system in systems {
            // 轉乘站（同名）每個站 ID 記的都是各線總和，算一站
            let stations = Dictionary(grouping: system.stations, by: \.name)
                .map { (name: $0.key, ids: $0.value.map(\.id), count: $0.value.compactMap { daily[$0.id] }.max() ?? 0) }
                .sorted { ($0.count, $1.name) > ($1.count, $0.name) }
            let primary = Int((Double(stations.count) * Self.primaryShare).rounded(.up))
            let important = Int((Double(stations.count) * Self.importantShare).rounded(.up))
            for (i, station) in stations.enumerated() {
                let tier: StationTier = i < primary ? .primary : i < important ? .important : .regular
                for id in station.ids { ranks[id] = (tier, 1 - Double(i) / Double(stations.count), station.count) }
            }
        }
        self.ranks = ranks
    }

    func tier(of stationID: String) -> StationTier { ranks[stationID]?.tier ?? .regular }

    /// 地圖上一個車站點的分級。轉乘站分開畫的另一個點（不標站名）縮小後就不畫，免得同一站兩個圓點黏在一起
    func tier(of dot: MetroMapLayout.Dot) -> StationTier {
        dot.isPrimary ? dot.stationIDs.map(tier(of:)).max() ?? .regular : .regular
    }

    /// 站名互相重疊時誰優先：先比分級，再比進出站人數的排名（不同路網排名一樣時，人多的優先）。
    /// 同一級裡捷運大站排在臺鐵、高鐵前面（加 0.5）：捷運站最密，排後面的話台北車站、西門會被「臺北」「高鐵台北」擠掉
    func priority(of dot: MetroMapLayout.Dot) -> Double {
        let best = dot.stationIDs.compactMap { ranks[$0] }.max { $0.rank < $1.rank }
        return Double(tier(of: dot).rawValue) + 0.5 + 0.4 * (best?.rank ?? 0) + min(Double(best?.count ?? 0) / 1e7, 0.09)
    }
}
