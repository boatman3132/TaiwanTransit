import SwiftUI

@main
struct TaiwanTransitApp: App {
    @State private var router = AppRouter()
    @State private var settings = AppSettings()
    @State private var location = LocationManager()
    @State private var favorites = FavoritesStore()
    @State private var reminders = ReminderManager()
    @State private var bikeNavigator = BikeNavigator()

    @Environment(\.scenePhase) private var scenePhase

    init() {
        // 自動化測試用：-uiTesting YES -resetState YES 會清空「測試儲存區」，讓每次測試從乾淨狀態開始。
        // 使用者自己的收藏、TDX 金鑰與常用路線存在別處，不受影響。
        if AppGroup.isUITesting && UserDefaults.standard.bool(forKey: "resetState") {
            AppGroup.resetUITestStorage()
            _favorites = State(initialValue: FavoritesStore(data: .initial))
            _settings = State(initialValue: AppSettings())
        }
        if AppGroup.isUITesting {
            // 啟動參數（例如 -metro.showList YES）也寫進測試儲存區，讓 @AppStorage 讀得到
            let args = UserDefaults.standard.volatileDomain(forName: UserDefaults.argumentDomain)
            for (key, value) in args where key.contains(".") {
                switch (value as? String)?.uppercased() {
                case "YES", "TRUE": AppGroup.appDefaults.set(true, forKey: key)
                case "NO", "FALSE": AppGroup.appDefaults.set(false, forKey: key)
                default: AppGroup.appDefaults.set(value, forKey: key)
                }
            }
        }
    }

    var body: some Scene {
        WindowGroup {
            RootView()
                .environment(router)
                .environment(settings)
                .environment(location)
                .environment(favorites)
                .environment(reminders)
                .environment(bikeNavigator)
                .defaultAppStorage(AppGroup.appDefaults)
                .onOpenURL { router.handle(url: $0) }
                .onAppear {
                    location.start()
                    // 自動化測試用：以啟動參數 -deeplink taiwantransit://... 直接開啟指定畫面
                    if let link = UserDefaults.standard.string(forKey: "deeplink"), let url = URL(string: link) {
                        router.handle(url: url)
                    }
                }
        }
        .onChange(of: scenePhase) { _, phase in
            switch phase {
            case .background:
                location.enterBackground()
                BikeBackgroundRefresh.schedule()
            case .active:
                location.enterForeground()
            default:
                break
            }
        }
        // 約每半小時由系統叫醒，更新附近 YouBike 站點的數量
        .backgroundTask(.appRefresh(BikeBackgroundRefresh.taskID)) {
            await BikeBackgroundRefresh.handleTask()
        }
    }
}
