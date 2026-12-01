import Foundation
import CoreLocation
import Observation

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

    override init() {
        super.init()
        manager.delegate = self
        manager.desiredAccuracy = kCLLocationAccuracyNearestTenMeters
        manager.distanceFilter = 25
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
            manager.startUpdatingLocation()
        }
    }

    func locationManager(_ manager: CLLocationManager, didUpdateLocations locations: [CLLocation]) {
        guard let last = locations.last, last.horizontalAccuracy >= 0 else { return }
        let point = GeoPoint(last.coordinate)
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
