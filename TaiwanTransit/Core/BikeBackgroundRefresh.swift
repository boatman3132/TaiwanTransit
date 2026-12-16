import Foundation
import BackgroundTasks
import Network
import UIKit

/// App 在背景時，約每半小時更新一次使用者附近 YouBike 站點的可借／可還數量，存進 `BikeHistory`：
/// 下次打開 YouBike 地圖，還沒連上網就先看得到最近的數量。
///
/// 省電、省流量的做法：
/// - 用系統的「背景 App 重新整理」：時間由 iOS 決定（會和其他工作併在一起做），半小時是最短間隔，不保證準時；
///   低耗電模式、低數據模式、使用者滑掉 App 時系統不會執行
/// - 不開 GPS：用最後一次知道的位置。使用者允許「永遠」取用位置時，另外開「大幅位置變動」
///   （靠基地台，移動約 500 公尺以上才通知，幾乎不耗電），位置才會跟著人走
/// - 縣市開放資料是整市一個檔案（臺北＋新北約 1.7 MB），所以預設只在 Wi-Fi 更新
enum BikeBackgroundRefresh {
    static let taskID = "com.louishsueh.TaiwanTransit.bikeRefresh"
    static let interval: TimeInterval = 30 * 60
    /// 更新使用者方圓多少公尺內的站（開放資料下載的是整市檔案，多存幾站不會多耗流量）
    static let radius: Double = 1_000

    private enum Key {
        static let enabled = "bike.background.enabled"
        static let cellular = "bike.background.cellular"
        static let lastRun = "bike.background.lastRun"
        static let lastCount = "bike.background.lastCount"
        static let lat = "location.last.lat"
        static let lon = "location.last.lon"
    }

    // MARK: 設定

    /// 預設開啟
    static var isEnabled: Bool {
        get { AppGroup.defaults.object(forKey: Key.enabled) as? Bool ?? true }
        set { AppGroup.defaults.set(newValue, forKey: Key.enabled) }
    }

    /// 沒有 Wi-Fi 時也用行動網路更新；預設關閉
    static var allowsCellular: Bool {
        get { AppGroup.defaults.bool(forKey: Key.cellular) }
        set { AppGroup.defaults.set(newValue, forKey: Key.cellular) }
    }

    /// 上一次在背景更新成功的時間與站數（設定頁顯示）
    static var lastRun: (date: Date, count: Int)? {
        guard let date = AppGroup.defaults.object(forKey: Key.lastRun) as? Date else { return nil }
        return (date, AppGroup.defaults.integer(forKey: Key.lastCount))
    }

    // MARK: 位置（只存在手機裡）

    static func saveLocation(_ p: GeoPoint) {
        AppGroup.defaults.set(p.lat, forKey: Key.lat)
        AppGroup.defaults.set(p.lon, forKey: Key.lon)
    }

    static var savedLocation: GeoPoint? {
        guard let lat = AppGroup.defaults.object(forKey: Key.lat) as? Double,
              let lon = AppGroup.defaults.object(forKey: Key.lon) as? Double else { return nil }
        let p = GeoPoint(lat: lat, lon: lon)
        return p.isValid ? p : nil
    }

    // MARK: 排程

    /// App 進到背景時排下一次；關掉這個功能時取消
    static func schedule(now: Date = Date()) {
        guard !AppGroup.isUITesting else { return }
        guard isEnabled else {
            BGTaskScheduler.shared.cancel(taskRequestWithIdentifier: taskID)
            return
        }
        let request = BGAppRefreshTaskRequest(identifier: taskID)
        request.earliestBeginDate = now.addingTimeInterval(interval)
        // 使用者關掉「背景 App 重新整理」或在模擬器上會失敗：不影響其他功能
        try? BGTaskScheduler.shared.submit(request)
    }

    /// 系統叫醒 App 執行：先排下一次，再更新
    static func handleTask() async {
        schedule()
        await refreshIfDue()
    }

    /// 距離上次背景更新夠久了嗎（留 5 分鐘彈性，系統提早一點叫醒時也算）
    static func isDue(last: Date?, now: Date) -> Bool {
        guard let last else { return true }
        return now.timeIntervalSince(last) >= interval - 5 * 60
    }

    /// 背景收到「大幅位置變動」：人移動了，趁系統叫醒 App 的幾秒鐘更新新位置附近的站
    @MainActor
    static func locationChangedInBackground() {
        var id = UIBackgroundTaskIdentifier.invalid
        @MainActor func finish() {
            guard id != .invalid else { return }
            UIApplication.shared.endBackgroundTask(id)
            id = .invalid
        }
        let work = Task { @MainActor in
            await refreshIfDue()
            finish()
        }
        id = UIApplication.shared.beginBackgroundTask(withName: taskID) {
            work.cancel()
            MainActor.assumeIsolated { finish() }
        }
    }

    private static func refreshIfDue() async {
        guard isEnabled, isDue(last: lastRun?.date, now: Date()), let here = savedLocation,
              // 從沒打開過 YouBike 地圖的人不必更新
              FileManager.default.fileExists(atPath: BikeHistory.fileURL.path),
              !ProcessInfo.processInfo.isLowPowerModeEnabled,
              canUse(await currentPath(), allowsCellular: allowsCellular) else { return }
        do {
            let stations = await BikeStationIndex.shared.stations(from: BikeProviders.default).stations
            let count = try await refresh(around: here, stations: stations, provider: BikeProviders.default,
                                          fileURL: BikeHistory.fileURL, now: Date())
            guard count > 0 else { return }
            AppGroup.defaults.set(Date(), forKey: Key.lastRun)
            AppGroup.defaults.set(count, forKey: Key.lastCount)
        } catch {
            // 沒有網路、逾時：下一次再試
        }
    }

    /// 查一次附近的數量並存檔，回傳更新了幾站
    static func refresh(around point: GeoPoint, stations: [BikeStation], provider: BikeProvider,
                        fileURL: URL, now: Date) async throws -> Int {
        let nearby = BikeStationIndex.stations(stations, near: point, radius: radius, limit: .max)
        guard !nearby.isEmpty else { return 0 }
        let fresh = try await provider.availability(around: point, radius: radius)
        try Task.checkCancellation()
        let updated = nearby.compactMap { s in fresh[s.id].map { s.applying($0) } }
        var history = BikeHistory.load(from: fileURL)
        history.record(updated, at: now)
        history.save(to: fileURL)
        return updated.count
    }

    // MARK: 網路

    private static func canUse(_ path: NWPath?, allowsCellular: Bool) -> Bool {
        guard let path, path.status == .satisfied else { return false }
        return canUse(isExpensive: path.isExpensive, isConstrained: path.isConstrained, allowsCellular: allowsCellular)
    }

    /// `isExpensive`：行動網路、個人熱點；`isConstrained`：低數據模式
    static func canUse(isExpensive: Bool, isConstrained: Bool, allowsCellular: Bool) -> Bool {
        !isConstrained && (allowsCellular || !isExpensive)
    }

    /// 目前的網路狀態（讀一次就停）
    private static func currentPath() async -> NWPath? {
        let monitor = NWPathMonitor()
        let paths = AsyncStream<NWPath> { continuation in
            monitor.pathUpdateHandler = { continuation.yield($0); continuation.finish() }
            continuation.onTermination = { _ in monitor.cancel() }
            monitor.start(queue: .global(qos: .utility))
        }
        return await paths.first { _ in true }
    }
}
