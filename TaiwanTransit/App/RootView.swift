import SwiftUI

struct RootView: View {
    @Environment(AppRouter.self) private var router
    @Environment(AppSettings.self) private var settings
    @Environment(FavoritesStore.self) private var favorites
    @State private var keyboardVisible = false

    var body: some View {
        @Bindable var router = router
        ZStack(alignment: .top) {
            TabView(selection: $router.tab) {
                NavigationStack(path: $router.homePath) {
                    HomeView().withAppDestinations()
                }
                .tag(AppTab.home)

                NavigationStack(path: $router.searchPath) {
                    RouteSearchView().withAppDestinations()
                }
                .tag(AppTab.search)

                NavigationStack(path: $router.bikePath) {
                    BikeView(isRoot: true).withAppDestinations()
                }
                .tag(AppTab.bike)

                NavigationStack(path: $router.traPath) {
                    RailSearchView(system: .tra, isRoot: true).withAppDestinations()
                }
                .tag(AppTab.tra)

                NavigationStack(path: $router.metroPath) {
                    MetroView().withAppDestinations()
                }
                .tag(AppTab.metro)
            }
            .tint(settings.theme.accent)
            .environment(\.appTabBarVisible, !keyboardVisible)

            // 最下方分頁列：自己畫的半透明霧面分頁列（不用系統分頁列的玻璃效果），所有畫面都顯示。
            // 鍵盤打開時和系統分頁列一樣被鍵盤蓋住（不會被推到鍵盤上方）。
            if !keyboardVisible {
                AppTabBar()
                    .frame(maxHeight: .infinity, alignment: .bottom)
                    .ignoresSafeArea(.keyboard)
                    .zIndex(1)
            }

            if router.showSideMenu {
                SideMenu().zIndex(2)
            }

            // 路線頁會自己顯示提示訊息；其他推入的頁面維持原本只在首頁根畫面以外顯示的行為
            if let toast = router.toast, !(router.tab == .home || router.tab == .search) || !router.isShowingPushedPage {
                ToastView(message: toast)
                    .padding(.top, 54)
                    .transition(.move(edge: .top).combined(with: .opacity))
                    .zIndex(3)
            }
        }
        .animation(.easeOut(duration: 0.22), value: router.showSideMenu)
        .onReceive(NotificationCenter.default.publisher(for: UIResponder.keyboardWillShowNotification)) { _ in
            keyboardVisible = true
        }
        .onReceive(NotificationCenter.default.publisher(for: UIResponder.keyboardWillHideNotification)) { _ in
            keyboardVisible = false
        }
        .environment(\.theme, settings.theme)
        .task(id: settings.tdxConfigured) {
            // 背景預先下載收藏路線、常用臺鐵／高鐵路線等很少變動的資料（剛設定好金鑰時也會跑一次）
            await TDXPrefetcher.run(favorites: favorites.allItems)
        }
    }
}

extension View {
    /// 各分頁的根畫面與推入的頁面：隱藏系統分頁列，底部留出 `AppTabBar` 的空間
    func withAppDestinations() -> some View {
        hidesSystemTabBar()
            .reservesAppTabBarSpace()
            .navigationDestination(for: Destination.self) {
                DestinationView(destination: $0)
                    .hidesSystemTabBar()
                    .reservesAppTabBarSpace()
            }
    }
}

struct DestinationView: View {
    let destination: Destination

    var body: some View {
        switch destination {
        case .route(let route, let focusStopID, let direction):
            RouteDetailView(route: route, focusStopID: focusStopID, direction: direction)
        case .station(let station):
            StationDetailView(input: .station(station))
        case .stationAt(let name, let point, let source):
            StationDetailView(input: .lookup(name: name, point: point, source: source))
        case .bike:
            BikeView()
        case .nearbyMap:
            NearbyMapView()
        case .stopPair(let from, let to):
            StopPairView(from: from, to: to)
        case .transitMap(let country):
            TransitMapView(country: country)
                .id(country)   // 已在地圖上時用連結換國家，要換成新的畫面
        case .settings:
            SettingsView()
        case .rail(let system):
            if system == .thsr {
                THSRTimetableView()
            } else {
                RailSearchView(system: system)
            }
        case .railOD(let system):
            RailSearchView(system: system)
        case .railResults(let system, let from, let to, let date):
            RailResultsView(system: system, from: from, to: to, date: date)
        case .railTrain(let system, let trip, let from, let to, let date):
            if system == .tra {
                TRATrainDetailView(trip: trip, from: from, to: to, date: date)
            } else {
                THSRTrainLoaderView(trainNo: trip.trainNo, stationID: from.id, date: date)
            }
        case .thsrTrain(let train, let stationID, let date):
            THSRTrainDetailView(train: train, stationID: stationID, date: date)
        case .tdxSettings:
            TDXSettingsView()
        case .tdxCities:
            TDXCitiesView()
        case .trtcSettings:
            TRTCSettingsView()
        case .themePicker:
            ThemePickerView()
        case .favoriteGroups:
            FavoriteGroupsView()
        case .about:
            AboutView()
        }
    }
}
