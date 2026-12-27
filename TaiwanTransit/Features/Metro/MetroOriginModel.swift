import Foundation
import Observation

enum MetroValueMode: String, CaseIterable, Identifiable {
    case time
    case fare

    var id: String { rawValue }

    var title: String {
        switch self {
        case .time: return "旅程時間"
        case .fare: return "票價"
        }
    }
}

/// 點選車站後，計算從該站出發到其他車站的時間與票價，並顯示在地圖與列表上。
@MainActor
@Observable
final class MetroOriginModel {
    private(set) var origin: MetroStation?
    var mode: MetroValueMode = .time

    private(set) var destinations: [String: MetroDestinationInfo] = [:]
    /// 內建官方票價表上的票價（地點 → 全票）
    private var officialFares: [String: Int] = [:]
    private(set) var tdxFares: [String: Int] = [:]
    /// 官方旅行時間（站 ID → 分鐘）
    private var tdxMinutes: [String: Int] = [:]
    /// 有官方時間時，到每個地點的時間（官方沒有的車站從官方時間接著算）
    private var combinedMinutes: [String: Int] = [:]
    private(set) var tdxLoading = false
    private(set) var tdxError: String?
    private var system: MetroSystem?

    func select(_ station: MetroStation?, in system: MetroSystem?) {
        origin = station
        self.system = system
        officialFares = [:]
        tdxFares = [:]
        tdxMinutes = [:]
        combinedMinutes = [:]
        tdxError = nil
        if let station, let system {
            destinations = MetroGraph(system: system).destinations(from: station)
            for to in system.stations {
                officialFares[to.placeName] = MetroFareTable.official(from: station, to: to, system: system)?.full
            }
        } else {
            destinations = [:]
        }
    }

    /// 有 TDX 金鑰時，抓官方票價與旅行時間覆蓋估算值。
    func loadTDX(enabled: Bool) async {
        guard enabled, let origin, let system else { return }
        tdxLoading = true
        defer { tdxLoading = false }
        do {
            let result = try await MetroLiveService.odFromOrigin(origin, system: system)
            guard self.origin?.id == origin.id else { return }
            tdxFares = result.fares
            tdxMinutes = result.minutes
            combinedMinutes = result.minutes.isEmpty ? [:] : MetroGraph(system: system).minutes(from: origin, official: result.minutes)
            tdxError = nil
        } catch where !error.isCancellation {
            tdxError = error.userMessage
        } catch {}
    }

    func minutes(to station: MetroStation) -> Int? {
        combinedMinutes[station.placeName] ?? destinations[station.placeName]?.estimatedMinutes
    }

    /// 這一站的時間全部來自官方資料
    func hasOfficialMinutes(to station: MetroStation) -> Bool { tdxMinutes[station.id] != nil }

    /// 票價：臺北捷運與環狀線用內建的官方票價表，其他用 TDX；沒有 TDX 時，經過輕軌、三鶯線的旅程以距離估算
    /// （機場捷運票價另計，不估算）。
    func fare(to station: MetroStation) -> (price: Int, isEstimate: Bool)? {
        // 機捷台北車站與北捷台北車站之間用走的，不用車資
        if let origin, origin.name == station.name { return (0, false) }
        if let p = officialFares[station.placeName] ?? tdxFares[station.name] { return (p, false) }
        guard let system, let d = destinations[station.placeName],
              MetroFareEstimator.canEstimate(system: system, lines: d.fareLines) else { return nil }
        return (MetroFareEstimator.taipei(distanceKm: d.distanceKm), true)
    }

    /// 有些目的地（例如經過機場捷運）沒有票價可顯示
    var hasDestinationsWithoutFare: Bool {
        guard let origin, let system else { return false }
        return system.stations.contains { $0.name != origin.name && fare(to: $0) == nil }
    }

    /// 是否有任何一站的票價可以顯示（例如從機捷車站出發、又沒有 TDX 金鑰時就沒有）
    var hasFares: Bool {
        guard let origin, let system else { return false }
        if !officialFares.isEmpty || !tdxFares.isEmpty { return true }
        return system.stations.contains { $0.name != origin.name && fare(to: $0) != nil }
    }

    /// 沒有票價可顯示時的說明
    var fareUnavailableReason: String {
        if origin?.tdxOperator == "TYMC" { return "機場捷運票價需要 TDX 金鑰" }
        return "\(system?.name ?? "此路網")票價需要 TDX 金鑰"
    }

    var timesAreEstimates: Bool { tdxMinutes.isEmpty }

    /// 地圖上車站編號牌的框裡要寫的兩行字：「12」「分」、「25」「元」，出發站「出」「發」
    func badgeValue(for station: MetroStation) -> MetroBadgeContent.Value? {
        guard origin != nil else { return nil }
        if isOrigin(station) { return .init(top: "出", bottom: "發") }
        switch mode {
        case .time: return minutes(to: station).map { .init(top: "\($0)", bottom: "分") }
        case .fare: return fare(to: station).map { .init(top: "\($0.price)", bottom: "元") }
        }
    }

    /// 列表上的短標籤，例如「12分」「$25」；出發站顯示「出發」。
    func label(for station: MetroStation) -> String? {
        guard origin != nil else { return nil }
        if isOrigin(station) { return "出發" }
        switch mode {
        case .time:
            return minutes(to: station).map { "\($0)分" }
        case .fare:
            return fare(to: station).map { "$\($0.price)" }
        }
    }

    func isOrigin(_ station: MetroStation) -> Bool {
        origin?.placeName == station.placeName
    }
}
