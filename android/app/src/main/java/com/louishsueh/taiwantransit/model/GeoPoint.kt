package com.louishsueh.taiwantransit.model

import kotlinx.serialization.Serializable
import kotlin.math.PI
import kotlin.math.abs
import kotlin.math.atan2
import kotlin.math.cos
import kotlin.math.sin
import kotlin.math.sqrt

/** 經緯度座標（WGS84）。 */
@Serializable
data class GeoPoint(val lat: Double, val lon: Double) {
    /** 是否為有效座標（排除 0,0 這類缺值）。 */
    val isValid: Boolean
        get() = abs(lat) > 0.0001 && abs(lon) > 0.0001 && abs(lat) <= 90 && abs(lon) <= 180

    /** 兩點距離（公尺，haversine）。 */
    fun distance(to: GeoPoint): Double {
        val r = 6_371_000.0
        val dLat = (to.lat - lat) * PI / 180
        val dLon = (to.lon - lon) * PI / 180
        val a = sin(dLat / 2) * sin(dLat / 2) +
            cos(lat * PI / 180) * cos(to.lat * PI / 180) * sin(dLon / 2) * sin(dLon / 2)
        return 2 * r * atan2(sqrt(a), sqrt(1 - a))
    }

    /** 往另一點的方位角（度；正北為 0、順時針，0..<360）。 */
    fun bearing(to: GeoPoint): Double {
        val p1 = lat * PI / 180
        val p2 = to.lat * PI / 180
        val dl = (to.lon - lon) * PI / 180
        val y = sin(dl) * cos(p2)
        val x = cos(p1) * sin(p2) - sin(p1) * cos(p2) * cos(dl)
        val degrees = atan2(y, x) * 180 / PI
        return (degrees + 360) % 360
    }

    companion object {
        /** 臺北車站，作為定位不可用時的預設位置。 */
        val taipeiMainStation = GeoPoint(lat = 25.0478, lon = 121.5170)
    }
}
