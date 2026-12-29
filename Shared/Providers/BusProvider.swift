import Foundation

/// 公車資料來源的共同介面。
protocol BusProvider: Sendable {
    var source: BusSource { get }
    func searchRoutes(_ keyword: String) async throws -> [BusRoute]
    func routeDetail(for route: BusRoute) async throws -> RouteDetail
    func arrivals(for route: BusRoute) async throws -> [StopArrival]
    func vehicles(for route: BusRoute) async throws -> [BusVehicle]
    func nearbyStations(around point: GeoPoint, radius: Double) async throws -> [NearbyStation]
    func arrivals(for refs: [StopRef]) async throws -> [StopArrival]
    /// 主線的區間車（「紅7」→「紅7區」）；沒有回 nil
    func shortTurnRoute(for route: BusRoute) async -> BusRoute?
    /// 這些路線的站序，以 `BusRoute.id` 查表；同一方向可能有好幾組（子路線）。查不到站序的路線不會列在裡面
    func stopSequences(for routes: [BusRoute]) async throws -> [String: [StopSequence]]
}

enum BusProviders {
    /// 依路線的資料來源取得對應 provider（收藏的路線會記住自己的來源）。
    static func provider(for source: BusSource) -> BusProvider {
        switch source {
        case .taipeiOpenData: return TaipeiOpenDataProvider.shared
        case .tdx: return TDXBusProvider.shared
        }
    }

    /// 搜尋、附近站牌使用的預設來源：有 TDX 金鑰用 TDX（全台），否則用臺北市開放資料（免金鑰）。
    static var `default`: BusProvider {
        TDXCredentialsStore.hasCredentials ? TDXBusProvider.shared : TaipeiOpenDataProvider.shared
    }

    /// 依各路線來源分組查詢到站時間。
    static func arrivals(for refs: [StopRef]) async throws -> [ArrivalKey: ArrivalState] {
        let grouped = Dictionary(grouping: refs, by: { $0.route.source })
        var result: [ArrivalKey: ArrivalState] = [:]
        var firstError: Error?
        for (source, group) in grouped {
            do {
                let arrivals = try await provider(for: source).arrivals(for: group)
                result.merge(arrivals.keyed()) { a, b in a.sortValue <= b.sortValue ? a : b }
            } catch {
                firstError = firstError ?? error
            }
        }
        if result.isEmpty, let firstError { throw firstError }
        return result
    }
}

enum RouteSearchRanking {
    /// 完全相符 > 開頭相符 > 包含；同級時名稱短的在前。
    static func rank(_ routes: [BusRoute], keyword: String) -> [BusRoute] {
        let k = keyword.trimmed.lowercased()
        guard !k.isEmpty else { return routes }
        func score(_ r: BusRoute) -> Int {
            let n = r.name.lowercased()
            if n == k { return 0 }
            if n.hasPrefix(k) { return 1 }
            return 2
        }
        return routes
            .filter { $0.name.lowercased().contains(k) }
            .sorted {
                let a = score($0), b = score($1)
                if a != b { return a < b }
                if $0.name.count != $1.name.count { return $0.name.count < $1.name.count }
                if $0.name != $1.name { return $0.name.localizedStandardCompare($1.name) == .orderedAscending }
                return $0.cityName < $1.cityName
            }
    }
}
