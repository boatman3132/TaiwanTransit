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
    private(set) var tdxFares: [String: Int] = [:]
    private(set) var tdxMinutes: [String: Int] = [:]
    private(set) var tdxLoading = false
    private(set) var tdxError: String?
    private var system: MetroSystem?

    func select(_ station: MetroStation?, in system: MetroSystem?) {
        origin = station
        self.system = system
        tdxFares = [:]
        tdxMinutes = [:]
        tdxError = nil
        if let station, let system {
            destinations = MetroGraph(system: system).destinations(from: station)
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
            tdxError = nil
        } catch where !error.isCancellation {
            tdxError = error.userMessage
        } catch {}
    }

    func minutes(to name: String) -> Int? {
        tdxMinutes[name] ?? destinations[name]?.estimatedMinutes
    }

    /// 票價；沒有 TDX 時，只經過臺北捷運路線的旅程以距離估算（機場捷運票價另計，不估算）。
    func fare(to name: String) -> (price: Int, isEstimate: Bool)? {
        if let p = tdxFares[name] { return (p, false) }
        guard let system, let d = destinations[name],
              MetroFareEstimator.canEstimate(system: system, lines: d.fareLines) else { return nil }
        return (MetroFareEstimator.taipei(distanceKm: d.distanceKm), true)
    }

    /// 有些目的地（例如經過機場捷運）沒有票價可顯示
    var hasDestinationsWithoutFare: Bool {
        guard let origin else { return false }
        return destinations.keys.contains { $0 != origin.name && fare(to: $0) == nil }
    }

    /// 是否有任何一站的票價可以顯示（例如從機捷車站出發、又沒有 TDX 金鑰時就沒有）
    var hasFares: Bool {
        guard let origin else { return false }
        if !tdxFares.isEmpty { return true }
        return destinations.keys.contains { $0 != origin.name && fare(to: $0) != nil }
    }

    /// 沒有票價可顯示時的說明
    var fareUnavailableReason: String {
        if origin?.tdxOperator == "TYMC" { return "機場捷運票價需要 TDX 金鑰" }
        return "\(system?.name ?? "此路網")票價需要 TDX 金鑰"
    }

    /// 票價是否全為估算
    var faresAreEstimates: Bool { tdxFares.isEmpty }

    var timesAreEstimates: Bool { tdxMinutes.isEmpty }

    /// 地圖上車站編號牌的框裡要寫的兩行字：「12」「分」、「25」「元」，出發站「出」「發」
    func badgeValue(for station: MetroStation) -> MetroBadgeContent.Value? {
        guard let origin else { return nil }
        if station.name == origin.name { return .init(top: "出", bottom: "發") }
        switch mode {
        case .time: return minutes(to: station.name).map { .init(top: "\($0)", bottom: "分") }
        case .fare: return fare(to: station.name).map { .init(top: "\($0.price)", bottom: "元") }
        }
    }

    /// 列表上的短標籤，例如「12分」「$25」；出發站顯示「出發」。
    func label(for station: MetroStation) -> String? {
        guard let origin else { return nil }
        if station.name == origin.name { return "出發" }
        switch mode {
        case .time:
            return minutes(to: station.name).map { "\($0)分" }
        case .fare:
            return fare(to: station.name).map { "$\($0.price)" }
        }
    }

    func isOrigin(_ station: MetroStation) -> Bool {
        origin?.name == station.name
    }
}
