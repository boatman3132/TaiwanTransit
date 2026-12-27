package com.louishsueh.taiwantransit.model

import kotlin.math.PI
import kotlin.math.abs
import kotlin.math.atan2
import kotlin.math.cos
import kotlin.math.min
import kotlin.math.sin

/** 站牌詳細頁的一個行進方向（例如同一條路上往東、往西的公車分開顯示）。 */
data class StationDirectionGroup(
    /** 顯示名稱，例如「往東」「往西北」「北側站牌」 */
    val title: String,
    /** 行進方位角（度，正北 0、順時針）；依站牌位置分組時為 null */
    val bearing: Double?,
    /** 組內最常見的下一站 */
    val nextStopName: String?,
    val stops: List<StationRouteStop>,
) {
    val id: String get() = title
}

/** 同一行進方向裡，下一站相同的路線（例如都往東，但有的下一站是捷運士林站、有的是士林）。 */
data class NextStopGroup(
    /** 下一站；終點站或沒有站序資料時為 null */
    val nextStopName: String?,
    val stops: List<StationRouteStop>,
) {
    val id: String get() = nextStopName ?: ""
}

/** 公車在某站的行進方位角與下一站 */
data class TravelInfo(val heading: Double?, val next: String?)

object StationDirectionGrouping {
    /** 行進方向與群組平均方向相差多少度以內算同一群 */
    const val clusterTolerance = 50.0

    /**
     * 依公車在此站的行進方向分組。
     *
     * - 有行進方位角的站牌：依方位角分群（相差 50° 以內同一群），以八方位命名（往東、往東北…）。
     * - 沒有方位角的（例如 TDX 站位、無站序資料）：依實體站牌位置分在站位中心的哪一側。
     * - 只有一群時回傳單一群組，畫面不需要分開顯示。
     */
    fun group(stops: List<StationRouteStop>): List<StationDirectionGroup> {
        if (stops.isEmpty()) return emptyList()
        val (withHeading, withoutHeading) = stops.partition { it.heading != null }

        var groups = headingGroups(withHeading)
        if (withoutHeading.isNotEmpty()) {
            groups = if (groups.isEmpty()) sideGroups(withoutHeading)
            else groups + StationDirectionGroup("其他", null, commonNextStop(withoutHeading), withoutHeading)
        }
        if (groups.size <= 1) return listOf(StationDirectionGroup("全部", null, null, stops))
        return groups
    }

    // MARK: - 依行進方向

    private class Cluster {
        var sumSin = 0.0
        var sumCos = 0.0
        val stops = mutableListOf<StationRouteStop>()
        val mean: Double get() = normalized(atan2(sumSin, sumCos) * 180 / PI)

        fun add(stop: StationRouteStop, heading: Double) {
            sumSin += sin(heading * PI / 180)
            sumCos += cos(heading * PI / 180)
            stops.add(stop)
        }
    }

    fun headingGroups(stops: List<StationRouteStop>): List<StationDirectionGroup> {
        val clusters = mutableListOf<Cluster>()
        // 依方位角排序，讓分群結果穩定
        for (stop in stops.sortedBy { it.heading ?: 0.0 }) {
            val h = stop.heading ?: continue
            val nearest = clusters.minByOrNull { angleDiff(it.mean, h) }
            if (nearest != null && angleDiff(nearest.mean, h) <= clusterTolerance) {
                nearest.add(stop, h)
            } else {
                clusters.add(Cluster().apply { add(stop, h) })
            }
        }
        // 同一個八方位名稱的群合併（例如兩群都落在「往東」）
        val merged = LinkedHashMap<String, Cluster>()
        for (c in clusters.sortedByDescending { it.stops.size }) {
            val title = "往" + compassName(c.mean)
            val existing = merged[title]
            if (existing != null) {
                existing.sumSin += c.sumSin
                existing.sumCos += c.sumCos
                existing.stops.addAll(c.stops)
            } else {
                merged[title] = c
            }
        }
        return merged.map { (title, c) -> StationDirectionGroup(title, c.mean, commonNextStop(c.stops), c.stops.toList()) }
            .sortedWith(compareByDescending<StationDirectionGroup> { it.stops.size }.thenBy { it.bearing ?: 0.0 })
    }

    // MARK: - 依站牌位置

    fun sideGroups(stops: List<StationRouteStop>): List<StationDirectionGroup> {
        val points = stops.mapNotNull { it.signLocation }.filter { it.isValid }
        if (points.size < 2) return emptyList()
        val center = GeoPoint(lat = points.sumOf { it.lat } / points.size, lon = points.sumOf { it.lon } / points.size)
        val bySide = LinkedHashMap<String, Pair<Double, MutableList<StationRouteStop>>>()
        val unplaced = mutableListOf<StationRouteStop>()
        for (stop in stops) {
            val p = stop.signLocation
            // 離中心 5 公尺內視為同一點（只有一個站牌時無法分側）
            if (p == null || !p.isValid || p.distance(center) <= 5) {
                unplaced.add(stop)
                continue
            }
            val side = center.bearing(p)
            bySide.getOrPut(compassName(side) + "側站牌") { side to mutableListOf() }.second.add(stop)
        }
        if (bySide.size < 2) return emptyList()
        // bearing 只代表行進方向；依站牌位置分的群不知道行進方向，留 null（畫面不畫箭頭）
        val groups = bySide.entries.sortedBy { it.value.first }.map { (name, v) ->
            StationDirectionGroup(name, null, commonNextStop(v.second), v.second.toList())
        }
        return if (unplaced.isEmpty()) groups else groups + StationDirectionGroup("其他", null, null, unplaced)
    }

    // MARK: - 工具

    private val compassNames = listOf("北", "東北", "東", "東南", "南", "西南", "西", "西北")

    /** 八方位中文名稱：北、東北、東、東南、南、西南、西、西北 */
    fun compassName(bearing: Double): String = compassNames[((normalized(bearing) + 22.5) / 45).toInt() % 8]

    fun angleDiff(a: Double, b: Double): Double {
        val d = abs(normalized(a) - normalized(b))
        return min(d, 360 - d)
    }

    fun normalized(degrees: Double): Double {
        val d = degrees % 360
        return if (d < 0) d + 360 else d
    }

    /** 依下一站細分：路線多的排前面，下一站不明的放最後。 */
    fun byNextStop(stops: List<StationRouteStop>): List<NextStopGroup> =
        stops.groupBy { it.nextStopName?.trim()?.ifEmpty { null } }
            .map { (name, list) -> NextStopGroup(name, list) }
            .sortedWith(
                compareBy<NextStopGroup> { it.nextStopName == null }
                    .thenByDescending { it.stops.size }
                    .thenBy { it.nextStopName ?: "" },
            )

    fun commonNextStop(stops: List<StationRouteStop>): String? =
        stops.mapNotNull { it.nextStopName }.groupingBy { it }.eachCount().entries
            .minWithOrNull(compareByDescending<Map.Entry<String, Int>> { it.value }.thenBy { it.key })?.key

    /** 由路線某方向的站序推算在第 index 站的行進方位角與下一站。 */
    fun travelInfo(stops: List<BusStop>, index: Int): TravelInfo {
        val here = stops.getOrNull(index)?.location ?: return TravelInfo(null, null)
        val next = stops.getOrNull(index + 1)
        val prev = stops.getOrNull(index - 1)?.location
        if (!here.isValid) return TravelInfo(null, next?.name)
        // 往下一站的方向為主（權重 2），進站方向為輔（權重 1），減少路線在下一個路口轉彎造成的偏差
        var x = 0.0
        var y = 0.0
        val n = next?.location
        if (n != null && n.isValid && n.distance(here) > 1) {
            val b = here.bearing(n) * PI / 180
            x += 2 * sin(b)
            y += 2 * cos(b)
        }
        if (prev != null && prev.isValid && prev.distance(here) > 1) {
            val b = prev.bearing(here) * PI / 180
            x += sin(b)
            y += cos(b)
        }
        val heading = if (x == 0.0 && y == 0.0) null else normalized(atan2(x, y) * 180 / PI)
        return TravelInfo(heading, next?.name)
    }
}
