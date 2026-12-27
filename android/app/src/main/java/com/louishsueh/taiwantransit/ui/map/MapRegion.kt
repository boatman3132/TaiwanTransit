package com.louishsueh.taiwantransit.ui.map

import com.louishsueh.taiwantransit.model.GeoPoint
import kotlin.math.PI
import kotlin.math.abs
import kotlin.math.atan
import kotlin.math.cos
import kotlin.math.exp
import kotlin.math.ln
import kotlin.math.max
import kotlin.math.min
import kotlin.math.sin

/** 地圖顯示範圍：中心與南北、東西的跨度（度） */
data class MapRegion(val center: GeoPoint, val latitudeDelta: Double, val longitudeDelta: Double) {
    val north: Double get() = center.lat + latitudeDelta / 2
    val south: Double get() = center.lat - latitudeDelta / 2
    val east: Double get() = center.lon + longitudeDelta / 2
    val west: Double get() = center.lon - longitudeDelta / 2

    fun contains(p: GeoPoint): Boolean = p.lat in south..north && p.lon in west..east

    companion object {
        /** 以 `center` 為中心、南北與東西各幾公尺 */
        fun meters(center: GeoPoint, latitudinal: Double, longitudinal: Double = latitudinal): MapRegion =
            MapRegion(center, latitudinal / 111_195.0, longitudinal / (111_195.0 * max(0.01, cos(center.lat * PI / 180))))

        /** 剛好包住所有點的範圍；沒有點時是 null */
        fun enclosing(points: Iterable<GeoPoint>): MapRegion? {
            var south = Double.POSITIVE_INFINITY
            var north = Double.NEGATIVE_INFINITY
            var west = Double.POSITIVE_INFINITY
            var east = Double.NEGATIVE_INFINITY
            for (p in points) {
                south = min(south, p.lat)
                north = max(north, p.lat)
                west = min(west, p.lon)
                east = max(east, p.lon)
            }
            if (south > north) return null
            return MapRegion(GeoPoint((south + north) / 2, (west + east) / 2), north - south, east - west)
        }
    }
}

/**
 * 麥卡托投影平面上的點（全世界寬 268,435,456 單位，與 MapKit 的 MKMapPoint 相同），x 往東、y 往南。
 * 算線型平移、投影距離時用，比直接用經緯度準。
 */
data class MapPoint(val x: Double, val y: Double) {
    val geo: GeoPoint
        get() = GeoPoint(
            lat = (2 * atan(exp(PI * (1 - 2 * y / worldSize))) - PI / 2) * 180 / PI,
            lon = x / worldSize * 360 - 180,
        )

    fun distance(to: MapPoint): Double = kotlin.math.hypot(to.x - x, to.y - y)

    companion object {
        const val worldSize = 268_435_456.0
        private const val earthCircumference = 40_075_016.686

        operator fun invoke(p: GeoPoint): MapPoint {
            val s = sin(p.lat.coerceIn(-85.05112878, 85.05112878) * PI / 180)
            return MapPoint((p.lon + 180) / 360 * worldSize, (0.5 - ln((1 + s) / (1 - s)) / (4 * PI)) * worldSize)
        }

        /** 這個緯度上，平面的 1 單位是幾公尺 */
        fun metersPerPoint(latitude: Double): Double = earthCircumference * cos(latitude * PI / 180) / worldSize
    }
}

/** 緯度 → 麥卡托的 y（0 在北、1 在南） */
internal fun mercatorY(lat: Double): Double = MapPoint(GeoPoint(lat, 0.0)).y / MapPoint.worldSize

internal fun isClose(a: Double, b: Double, tolerance: Double): Boolean = abs(a - b) <= tolerance

/** 線型上某點的切線角度（弧度，畫面座標：x 往右、y 往下） */
internal fun angle(from: MapPoint, to: MapPoint): Double = kotlin.math.atan2(to.y - from.y, to.x - from.x)

internal val degreesPerRadian = 180 / PI
