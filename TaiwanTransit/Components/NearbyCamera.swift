import MapKit

/// 地圖打開時拉近到使用者附近的車站：範圍涵蓋使用者位置與最近的幾個車站。
enum NearbyCamera {
    /// 打開地圖時的預設範圍（公尺，南北 × 東西），以使用者位置為中心，看得到附近多個車站
    static let metroSpan = (latitude: 11_000.0, longitude: 5_600.0)
    static let traSpan = (latitude: 49_000.0, longitude: 23_000.0)
    /// 臺鐵查詢的控制項在下方：畫面中心往南移（範圍高度的比例），使用者與附近路線顯示在控制項上方
    static let traSouthShift = 0.12

    /// 使用者附近有車站（maxDistance 內）時，以使用者為中心、固定比例尺的範圍；不在路網附近回傳 nil
    static func userRegion(user: GeoPoint, stations: [GeoPoint], maxDistance: Double,
                           span: (latitude: Double, longitude: Double), southShift: Double = 0) -> MKCoordinateRegion? {
        guard stations.contains(where: { $0.distance(to: user) <= maxDistance }) else { return nil }
        let center = CLLocationCoordinate2D(latitude: user.lat - span.latitude * southShift / 111_000, longitude: user.lon)
        return MKCoordinateRegion(center: center, latitudinalMeters: span.latitude, longitudinalMeters: span.longitude)
    }

    /// - Parameters:
    ///   - nearest: 要一起框進畫面的最近車站數
    ///   - maxDistance: 最近的車站超過這個距離（公尺）就視為不在這個路網附近，回傳 nil
    ///   - minSpan: 畫面最小範圍（公尺），避免拉得太近
    static func region(user: GeoPoint, stations: [GeoPoint], nearest count: Int,
                       maxDistance: Double, minSpan: Double) -> MKCoordinateRegion? {
        let sorted = stations.map { ($0, $0.distance(to: user)) }.sorted { $0.1 < $1.1 }
        guard let closest = sorted.first, closest.1 <= maxDistance else { return nil }
        let points = [user] + sorted.prefix(max(1, count)).map(\.0)
        let lats = points.map(\.lat), lons = points.map(\.lon)
        guard let minLat = lats.min(), let maxLat = lats.max(), let minLon = lons.min(), let maxLon = lons.max() else { return nil }
        let center = CLLocationCoordinate2D(latitude: (minLat + maxLat) / 2, longitude: (minLon + maxLon) / 2)
        let minLatDelta = minSpan / 111_000
        let minLonDelta = minLatDelta / max(0.2, cos(center.latitude * .pi / 180))
        let span = MKCoordinateSpan(latitudeDelta: max(minLatDelta, (maxLat - minLat) * 1.5),
                                    longitudeDelta: max(minLonDelta, (maxLon - minLon) * 1.5))
        return MKCoordinateRegion(center: center, span: span)
    }
}
