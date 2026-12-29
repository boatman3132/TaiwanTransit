import SwiftUI
import Observation

/// 最下方分頁：首頁、公車、YouBike、臺鐵、捷運（附近站牌與設定改由首頁進入）
enum AppTab: Hashable {
    case home, search, bike, tra, metro
}

enum Destination: Hashable {
    case route(BusRoute, focusStopID: String?, direction: Int?)
    case station(NearbyStation)
    case stationAt(name: String, point: GeoPoint, source: BusSource)
    case bike
    /// 附近站牌地圖（從首頁進入）
    case nearbyMap
    /// 起訖站公車：從起點站直達終點站的所有路線（在附近站牌地圖選好兩站後進入）
    case stopPair(from: NearbyStation, to: NearbyStation)
    /// 大眾運輸地圖：高鐵、臺鐵、各地捷運路網，可切換到日本、韓國、中國的鐵路（從首頁選單進入）
    case transitMap(TransitMapCountry)
    /// 設定（從首頁選單或提示進入）
    case settings
    /// 臺鐵：起訖站查詢；高鐵：車站時刻表（左右滑動切換車站）
    case rail(RailSystem)
    /// 起訖站查詢（高鐵時刻表右上角進入）
    case railOD(RailSystem)
    case railResults(RailSystem, from: RailStation, to: RailStation, date: Date)
    /// 起訖站查詢結果的班次詳細（停靠站）
    case railTrain(RailSystem, TrainTrip, from: RailStation, to: RailStation, date: Date)
    /// 高鐵班次詳細（每站到站時間）
    case thsrTrain(THSRTrain, stationID: String, date: Date)
    case tdxSettings
    case tdxCities
    case trtcSettings
    case themePicker
    case favoriteGroups
    case about
}

@Observable
final class AppRouter {
    var tab: AppTab = .home
    var homePath = NavigationPath()
    var searchPath = NavigationPath()
    var bikePath = NavigationPath()
    var traPath = NavigationPath()
    var metroPath = NavigationPath()
    var showSideMenu = false
    var toast: String?

    /// 推入目前分頁的導覽堆疊。
    func push(_ destination: Destination) {
        switch tab {
        case .home: homePath.append(destination)
        case .search: searchPath.append(destination)
        case .bike: bikePath.append(destination)
        case .tra: traPath.append(destination)
        case .metro: metroPath.append(destination)
        }
    }

    /// 切到首頁後推入。
    func openFromHome(_ destination: Destination) {
        showSideMenu = false
        tab = .home
        homePath.append(destination)
    }

    /// 切換分頁（關閉側邊選單）。
    func select(_ newTab: AppTab) {
        showSideMenu = false
        tab = newTab
    }

    /// 點最下方分頁列：切換分頁；點目前所在的分頁則回到該分頁的最上層（與系統分頁列相同）。
    func tapTab(_ newTab: AppTab) {
        showSideMenu = false
        guard tab == newTab else {
            tab = newTab
            return
        }
        switch newTab {
        case .home: homePath = NavigationPath()
        case .search: searchPath = NavigationPath()
        case .bike: bikePath = NavigationPath()
        case .tra: traPath = NavigationPath()
        case .metro: metroPath = NavigationPath()
        }
    }

    /// 切到「公車」分頁並回到搜尋畫面。
    func openSearch() {
        showSideMenu = false
        tab = .search
        searchPath = NavigationPath()
    }

    /// 目前分頁的根畫面上方有沒有推入其他頁面（路線頁會自己顯示提示訊息）
    var isShowingPushedPage: Bool {
        switch tab {
        case .home: return !homePath.isEmpty
        case .search: return !searchPath.isEmpty
        case .bike: return !bikePath.isEmpty
        case .tra: return !traPath.isEmpty
        case .metro: return !metroPath.isEmpty
        }
    }

    /// 在目前分頁打開設定，可接著打開子頁（例如 TDX 金鑰）。
    func openSettings(_ sub: Destination? = nil) {
        showSideMenu = false
        push(.settings)
        if let sub { push(sub) }
    }

    func showToast(_ message: String) {
        toast = message
        Task { @MainActor in
            try? await Task.sleep(nanoseconds: 2_500_000_000)
            if self.toast == message { self.toast = nil }
        }
    }

    // MARK: - Deep links（taiwantransit://...，也方便自動化測試）

    func handle(url: URL) {
        guard url.scheme == "taiwantransit" else { return }
        let parts = url.pathComponents.filter { $0 != "/" }
        showSideMenu = false
        switch url.host ?? "" {
        case "route":
            if let name = parts.first { openRoute(named: name) }
        case "search":
            openSearch()
        case "tab":
            switch parts.first {
            case "map":
                // 附近站牌放在公車分頁（路線鍵盤最下排）
                tab = .search
                searchPath = NavigationPath()
                searchPath.append(Destination.nearbyMap)
            case "search": openSearch()
            case "bike": tab = .bike
            case "tra": tab = .tra
            case "metro": tab = .metro
            case "settings":
                tab = .home
                homePath = NavigationPath()
                homePath.append(Destination.settings)
            default: tab = .home
            }
        case "bike":
            tab = .bike
            bikePath = NavigationPath()
        case "rail":
            if parts.first == "thsr" {
                tab = .home
                homePath = NavigationPath()
                homePath.append(Destination.rail(.thsr))
            } else {
                tab = .tra
                traPath = NavigationPath()
            }
        case "transitmap":
            tab = .home
            homePath = NavigationPath()
            homePath.append(Destination.transitMap(parts.first.flatMap(TransitMapCountry.init) ?? .taiwan))
        case "settings":
            tab = .home
            homePath = NavigationPath()
            homePath.append(Destination.settings)
            if parts.first == "tdx" { homePath.append(Destination.tdxSettings) }
            if parts.first == "trtc" { homePath.append(Destination.trtcSettings) }
            if parts.first == "theme" { homePath.append(Destination.themePicker) }
        case "home":
            tab = .home
            homePath = NavigationPath()
        case "favorite":
            // 小工具點擊：開啟收藏站牌所在的路線
            tab = .home
            homePath = NavigationPath()
            if let id = parts.first.flatMap(UUID.init(uuidString:)),
               let item = FavoritesPersistence.load().items.first(where: { $0.id == id }) {
                homePath.append(Destination.route(item.route, focusStopID: item.stopID, direction: item.direction))
            }
        default:
            break
        }
    }

    func openRoute(named name: String) {
        Task { @MainActor in
            do {
                let routes = try await BusProviders.default.searchRoutes(name)
                guard let route = routes.first(where: { $0.name == name }) ?? routes.first else {
                    self.showToast("找不到路線 \(name)")
                    return
                }
                self.tab = .home
                self.homePath = NavigationPath()
                self.homePath.append(Destination.route(route, focusStopID: nil, direction: nil))
            } catch {
                self.showToast(error.localizedDescription)
            }
        }
    }
}
