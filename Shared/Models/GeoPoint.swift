import Foundation
import CoreLocation

/// 經緯度座標（WGS84）。
struct GeoPoint: Codable, Hashable, Sendable {
    var lat: Double
    var lon: Double

    init(lat: Double, lon: Double) {
        self.lat = lat
        self.lon = lon
    }

    init(_ coordinate: CLLocationCoordinate2D) {
        self.lat = coordinate.latitude
        self.lon = coordinate.longitude
    }

    var coordinate: CLLocationCoordinate2D {
        CLLocationCoordinate2D(latitude: lat, longitude: lon)
    }

    /// 是否為有效座標（排除 0,0 這類缺值）。
    var isValid: Bool {
        abs(lat) > 0.0001 && abs(lon) > 0.0001 && abs(lat) <= 90 && abs(lon) <= 180
    }

    /// 兩點距離（公尺，haversine）。
    func distance(to other: GeoPoint) -> Double {
        let r = 6_371_000.0
        let dLat = (other.lat - lat) * .pi / 180
        let dLon = (other.lon - lon) * .pi / 180
        let a = sin(dLat / 2) * sin(dLat / 2)
            + cos(lat * .pi / 180) * cos(other.lat * .pi / 180) * sin(dLon / 2) * sin(dLon / 2)
        return 2 * r * atan2(sqrt(a), sqrt(1 - a))
    }

    /// 往另一點的方位角（度；正北為 0、順時針，0..<360）。
    func bearing(to other: GeoPoint) -> Double {
        let φ1 = lat * .pi / 180
        let φ2 = other.lat * .pi / 180
        let Δλ = (other.lon - lon) * .pi / 180
        let y = sin(Δλ) * cos(φ2)
        let x = cos(φ1) * sin(φ2) - sin(φ1) * cos(φ2) * cos(Δλ)
        let degrees = atan2(y, x) * 180 / .pi
        return (degrees + 360).truncatingRemainder(dividingBy: 360)
    }

    /// 臺北車站，作為定位不可用時的預設位置。
    static let taipeiMainStation = GeoPoint(lat: 25.0478, lon: 121.5170)
}
