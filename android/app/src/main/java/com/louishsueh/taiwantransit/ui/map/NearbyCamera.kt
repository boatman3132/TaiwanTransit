package com.louishsueh.taiwantransit.ui.map

import com.louishsueh.taiwantransit.model.GeoPoint
import kotlin.math.PI
import kotlin.math.cos
import kotlin.math.max

/** 地圖打開時拉近到使用者附近的車站：範圍涵蓋使用者位置與最近的幾個車站。 */
object NearbyCamera {
    /** 範圍大小（公尺，南北 × 東西） */
    data class Span(val latitude: Double, val longitude: Double)

    /** 打開地圖時的預設範圍，以使用者位置為中心，看得到附近多個車站 */
    val metroSpan = Span(11_000.0, 5_600.0)
    val traSpan = Span(49_000.0, 23_000.0)

    /** 臺鐵查詢的控制項在下方：畫面中心往南移（範圍高度的比例），使用者與附近路線顯示在控制項上方 */
    const val traSouthShift = 0.12

    /** 使用者附近有車站（maxDistance 內）時，以使用者為中心、固定比例尺的範圍；不在路網附近回傳 null */
    fun userRegion(user: GeoPoint, stations: List<GeoPoint>, maxDistance: Double, span: Span, southShift: Double = 0.0): MapRegion? {
        if (stations.none { it.distance(user) <= maxDistance }) return null
        return MapRegion.meters(GeoPoint(user.lat - span.latitude * southShift / 111_000, user.lon), span.latitude, span.longitude)
    }

    /**
     * @param nearest 要一起框進畫面的最近車站數
     * @param maxDistance 最近的車站超過這個距離（公尺）就視為不在這個路網附近，回傳 null
     * @param minSpan 畫面最小範圍（公尺），避免拉得太近
     */
    fun region(user: GeoPoint, stations: List<GeoPoint>, nearest: Int, maxDistance: Double, minSpan: Double): MapRegion? {
        val sorted = stations.map { it to it.distance(user) }.sortedBy { it.second }
        val closest = sorted.firstOrNull() ?: return null
        if (closest.second > maxDistance) return null
        val box = MapRegion.enclosing(listOf(user) + sorted.take(max(1, nearest)).map { it.first }) ?: return null
        val minLat = minSpan / 111_000
        val minLon = minLat / max(0.2, cos(box.center.lat * PI / 180))
        return MapRegion(box.center, max(minLat, box.latitudeDelta * 1.5), max(minLon, box.longitudeDelta * 1.5))
    }
}
