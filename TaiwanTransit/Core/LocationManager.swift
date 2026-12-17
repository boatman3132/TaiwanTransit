import Foundation
import CoreLocation
import Observation
import UIKit

/// 定位：App 一打開就開始（`start()` 在 App 啟動時呼叫），各頁面不必等到自己出現才定位。
@Observable
final class LocationManager: NSObject, CLLocationManagerDelegate {
    var authorization: CLAuthorizationStatus = .notDetermined
    /// 實際定位；尚未取得或未授權時為 nil
    var location: GeoPoint?
    /// 手機朝向（度；正北為 0、順時針）。沒有指南針（例如模擬器）或尚未校正時為 nil。
    /// 只有地圖上的「目前位置」標記讀取，且只在有地圖顯示時才更新（見 `beginHeadingUpdates()`）。
    private(set) var heading: Double?

    @ObservationIgnored private let manager = CLLocationManager()
    /// 目前有幾個地圖需要手機朝向；歸零時停止更新以省電
    @ObservationIgnored private var headingClients = 0
    /// 導航中：每次定位都直接交給它（不受下面 30 公尺才更新一次的限制）
    @ObservationIgnored private var navigationHandler: ((CLLocation) -> Void)?

    private static let normalAccuracy = kCLLocationAccuracyNearestTenMeters
    private static let normalDistanceFilter: CLLocationDistance = 25

    override init() {
        super.init()
        manager.delegate = self
        manager.desiredAccuracy = Self.normalAccuracy
        manager.distanceFilter = Self.normalDistanceFilter
        manager.headingFilter = 2
        authorization = manager.authorizationStatus
        useRecentCachedLocation()
    }

    /// 系統記得的上一次位置夠新（15 分鐘內）就先拿來用，不必等這次定位完成；新的定位一到就會更新
    static let cachedLocationMaxAge: TimeInterval = 15 * 60

    private func useRecentCachedLocation() {
        guard isAuthorized, location == nil, let cached = manager.location, cached.horizontalAccuracy >= 0,
              Date().timeIntervalSince(cached.timestamp) < Self.cachedLocationMaxAge else { return }
        location = GeoPoint(cached.coordinate)
    }

    /// 定位不可用時以臺北車站為預設位置
    var effectiveLocation: GeoPoint { location ?? .taipeiMainStation }

    var isAuthorized: Bool {
        authorization == .authorizedWhenInUse || authorization == .authorizedAlways
    }

    var isDenied: Bool {
        authorization == .denied || authorization == .restricted
    }

    func start() {
        switch manager.authorizationStatus {
        case .notDetermined:
            manager.requestWhenInUseAuthorization()
        case .authorizedAlways, .authorizedWhenInUse:
            useRecentCachedLocation()
            manager.startUpdatingLocation()
        default:
            break
        }
    }

    func locationManagerDidChangeAuthorization(_ manager: CLLocationManager) {
        authorization = manager.authorizationStatus
        if isAuthorized {
            useRecentCachedLocation()
            // 在背景被「大幅位置變動」叫醒時不開 GPS
            if UIApplication.shared.applicationState != .background { manager.startUpdatingLocation() }
        }
        updateBackgroundMonitoring()
    }

    // MARK: 背景位置（YouBike 背景更新用，見 `BikeBackgroundRefresh`）

    /// 使用者允許「永遠」取用位置、且開啟 YouBike 背景更新時，才接收「大幅位置變動」：
    /// 靠基地台、移動約 500 公尺以上才通知一次，不開 GPS
    func updateBackgroundMonitoring() {
        guard CLLocationManager.significantLocationChangeMonitoringAvailable() else { return }
        if authorization == .authorizedAlways, BikeBackgroundRefresh.isEnabled {
            manager.startMonitoringSignificantLocationChanges()
        } else {
            manager.stopMonitoringSignificantLocationChanges()
        }
    }

    /// 進到背景：關掉 GPS 與指南針（之後被系統叫醒的幾秒鐘也不會打開）；導航中 GPS 繼續開著
    func enterBackground() {
        if navigationHandler == nil { manager.stopUpdatingLocation() }
        manager.stopUpdatingHeading()
    }

    /// 回到前景：恢復定位；有地圖正在顯示時恢復指南針
    func enterForeground() {
        guard isAuthorized else { return }
        start()
        if headingClients > 0, CLLocationManager.headingAvailable() { manager.startUpdatingHeading() }
    }

    // MARK: 導航（見 `BikeNavigator`）

    /// 開始導航：提高定位精度，鎖定螢幕或切到其他 App 時也繼續定位（系統會顯示正在使用定位）。
    /// 一定要在 App 開著時呼叫，「使用 App 期間」的權限就夠用。
    func beginNavigation(_ handler: @escaping (CLLocation) -> Void) {
        navigationHandler = handler
        manager.desiredAccuracy = kCLLocationAccuracyBest
        manager.distanceFilter = 5
        manager.activityType = .otherNavigation
        manager.pausesLocationUpdatesAutomatically = false
        manager.allowsBackgroundLocationUpdates = true
        manager.showsBackgroundLocationIndicator = true
        manager.startUpdatingLocation()
    }

    /// 結束導航：恢復平常省電的定位方式；這時 App 在背景的話直接關掉 GPS
    func endNavigation() {
        guard navigationHandler != nil else { return }
        navigationHandler = nil
        manager.desiredAccuracy = Self.normalAccuracy
        manager.distanceFilter = Self.normalDistanceFilter
        manager.activityType = .other
        manager.pausesLocationUpdatesAutomatically = true
        manager.allowsBackgroundLocationUpdates = false
        manager.showsBackgroundLocationIndicator = false
        if UIApplication.shared.applicationState == .background { manager.stopUpdatingLocation() }
    }

    /// 請使用者允許「永遠」取用位置（系統只會問一次，之後要到「設定」改）
    func requestAlways() {
        manager.requestAlwaysAuthorization()
    }

    func locationManager(_ manager: CLLocationManager, didUpdateLocations locations: [CLLocation]) {
        guard let last = locations.last, last.horizontalAccuracy >= 0 else { return }
        let point = GeoPoint(last.coordinate)
        BikeBackgroundRefresh.saveLocation(point)
        if let navigationHandler {
            // 剛開始時系統會先給一個舊的位置，不拿來導航
            if Date().timeIntervalSince(last.timestamp) < 10 { navigationHandler(last) }
        } else if UIApplication.shared.applicationState == .background {
            MainActor.assumeIsolated { BikeBackgroundRefresh.locationChangedInBackground() }
        }
        if let current = location, current.distance(to: point) < 30 { return }
        location = point
    }

    func locationManager(_ manager: CLLocationManager, didFailWithError error: Error) {}

    // MARK: 手機朝向

    /// 地圖顯示「目前位置」時呼叫，與 `endHeadingUpdates()` 成對使用
    func beginHeadingUpdates() {
        headingClients += 1
        guard headingClients == 1, CLLocationManager.headingAvailable() else { return }
        manager.startUpdatingHeading()
    }

    func endHeadingUpdates() {
        guard headingClients > 0 else { return }
        headingClients -= 1
        guard headingClients == 0 else { return }
        manager.stopUpdatingHeading()
    }

    func locationManager(_ manager: CLLocationManager, didUpdateHeading newHeading: CLHeading) {
        // headingAccuracy < 0：指南針資料無效（例如受磁場干擾）
        guard newHeading.headingAccuracy >= 0 else {
            heading = nil
            return
        }
        // 有定位時用正北（trueHeading），否則用磁北
        let value = newHeading.trueHeading >= 0 ? newHeading.trueHeading : newHeading.magneticHeading
        if let current = heading, abs(Self.angleDelta(from: current, to: value)) < 1 { return }
        heading = value
    }

    /// 從 a 轉到 b 的最短角度差（-180...180）
    nonisolated static func angleDelta(from a: Double, to b: Double) -> Double {
        var d = (b - a).truncatingRemainder(dividingBy: 360)
        if d > 180 { d -= 360 } else if d < -180 { d += 360 }
        return d
    }
}
