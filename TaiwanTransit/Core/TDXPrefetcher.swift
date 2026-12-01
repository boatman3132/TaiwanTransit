import Foundation

/// App 啟動後在背景預先下載很少變動的 TDX 資料並存到手機；之後用到時直接讀本機，不必再呼叫 API。
///
/// - 公車：勾選縣市的路線清單（搜尋用）、收藏路線的站序與線型（路線動態頁）
/// - 臺鐵：車站清單、常用路線今天的時刻表與票價
/// - 高鐵：有常用路線時，下載今天整天的時刻表（所有起訖站、車站時刻表、班次停靠站共用）
/// - 公共自行車：全部站點位置（YouBike 頁移動地圖時直接在本機找站點）
///
/// 背景請求優先權較低（使用者正在等的請求先走，彼此至少間隔 1 秒），已經存過、還沒過期的資料不會重複下載。
enum TDXPrefetcher {
    /// 啟動後先等一下，讓首頁的到站時間先載入
    static let startDelay: TimeInterval = 4
    /// 每個系統最多預先下載幾條常用路線
    static let maxRailRoutes = 3

    struct Plan: Equatable {
        var cities: [TDXCity]
        var busRoutes: [BusRoute]
        var railRoutes: [SavedRailRoute]
    }

    /// 要預先下載哪些資料（收藏只取 TDX 來源的路線，重複的只算一次）。
    static func plan(favorites: [FavoriteItem], cities: [TDXCity], savedRail: [RailSystem: [SavedRailRoute]]) -> Plan {
        var seen = Set<String>()
        let routes = favorites.map(\.route).filter { $0.source == .tdx && seen.insert($0.id).inserted }
        let rail = RailSystem.allCases.flatMap { system -> [SavedRailRoute] in
            let list = savedRail[system] ?? []
            // 預設路線排最前面
            return Array((list.filter(\.isDefault) + list.filter { !$0.isDefault }).prefix(maxRailRoutes))
        }
        return Plan(cities: cities, busRoutes: routes, railRoutes: rail)
    }

    static func run(favorites: [FavoriteItem]) async {
        guard TDXCredentialsStore.hasCredentials, !AppGroup.isUITesting else { return }
        try? await Task.sleep(nanoseconds: UInt64(startDelay * 1_000_000_000))
        guard !Task.isCancelled else { return }
        let plan = plan(favorites: favorites, cities: TDXCitySettings.load(),
                        savedRail: Dictionary(uniqueKeysWithValues: RailSystem.allCases.map { ($0, SavedRailRoutes.load($0)) }))
        await TDXRequestPriority.$isBackground.withValue(true) {
            await TDXRouteIndex.shared.prepare(plan.cities)
            for route in plan.busRoutes {
                guard !Task.isCancelled else { return }
                _ = try? await TDXBusProvider.shared.routeDetail(for: route)
            }
            guard !Task.isCancelled else { return }
            _ = try? await TDXRailProvider(system: .tra).stations()
            let today = Date()
            for r in plan.railRoutes {
                guard !Task.isCancelled else { return }
                await TDXRailProvider(system: r.system).prefetch(from: r.from, to: r.to, date: today)
            }
            // 公共自行車全部站點位置（已下載、未滿 7 天就不會再查）
            guard !Task.isCancelled else { return }
            _ = await BikeStationIndex.shared.stations(from: TDXBikeProvider())
        }
    }
}
