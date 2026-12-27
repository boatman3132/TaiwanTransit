package com.louishsueh.taiwantransit.feature.transitmap

import com.louishsueh.taiwantransit.model.GeoPoint
import com.louishsueh.taiwantransit.ui.colorHex
import com.louishsueh.taiwantransit.ui.map.MapDot
import com.louishsueh.taiwantransit.ui.map.MapLines
import com.louishsueh.taiwantransit.ui.map.MapRegion
import com.louishsueh.taiwantransit.ui.map.Railway
import com.louishsueh.taiwantransit.ui.map.StationTier
import com.louishsueh.taiwantransit.ui.map.StationTierLimits
import com.louishsueh.taiwantransit.ui.map.TransitMapLayers
import com.louishsueh.taiwantransit.ui.map.TransitStationMark
import kotlin.math.PI
import kotlin.math.cos
import kotlin.math.max

/** 大眾運輸地圖上的一組路網：路線、車站圓點、站名候選、可以移動的範圍 */
class TransitMapContent private constructor(
    /** 日本、韓國、中國的路網；台灣是 null */
    val network: WorldRailNetwork?,
    val boundary: MapRegion,
    /** 鏡頭最高離地幾公尺 */
    val maxCameraDistance: Double,
    /** 捷運路線（只有台灣） */
    val metroLines: MapLines?,
    /** 鐵路線，畫在捷運上面；後面的在上 */
    val railways: List<Railway>,
    val dotGroups: List<DotGroup>,
    val marks: List<TransitStationMark>,
) {
    /** 一起顯示、一起隱藏的車站圓點 */
    class DotGroup(val marks: List<TransitStationMark>, private val visibility: Visibility) {
        sealed interface Visibility {
            /** 台灣：依車站分級，縮小到一定程度就收起來（見 `StationTier`） */
            class Tier(val tier: StationTier, val limits: StationTierLimits) : Visibility

            /** 日本、韓國、中國：相鄰車站的典型距離（公尺），縮小到圓點大多疊在一起時整組不畫 */
            class Spacing(val spacing: Double) : Visibility
        }

        val dots: List<MapDot> = marks.map { it.dot }
        private val smallest = marks.minOfOrNull { it.size } ?: 10f

        fun isHidden(atMetersPerPoint: Double): Boolean = when (visibility) {
            is Visibility.Tier -> !visibility.limits.detail(atMetersPerPoint).shows(visibility.tier)
            is Visibility.Spacing -> visibility.spacing / atMetersPerPoint < smallest
        }
    }

    companion object {
        /** 全臺範圍（也是地圖可以移動的範圍） */
        val taiwanRegion = MapRegion(GeoPoint(23.70, 120.95), latitudeDelta = 3.4, longitudeDelta = 2.2)

        /** 台灣：捷運路線 → 臺鐵、阿里山林鐵、高鐵（鐵道樣式）→ 所有車站圓點 */
        val taiwan: TransitMapContent by lazy {
            // 同一個分級一組，縮小時一起隱藏；級別高的畫在上面
            val groups = listOf(TransitStationMark.tra, TransitStationMark.alishan, TransitStationMark.hsr).flatMap { marks ->
                StationTier.entries.mapNotNull { tier ->
                    val group = marks.filter { it.tier == tier }
                    val limits = group.firstOrNull()?.limits ?: return@mapNotNull null
                    DotGroup(group, DotGroup.Visibility.Tier(tier, limits))
                }
            }
            TransitMapContent(
                null, taiwanRegion, 1_400_000.0, TransitMapLayers.metroLines, TransitMapLayers.railways, groups,
                TransitStationMark.all + TransitStationMark.alishan + TransitStationMark.hsr,
            )
        }

        /** 日本、韓國、中國：一般鐵路在下、高速鐵路在上，樣式同台灣的臺鐵、高鐵（細框＋兩色相間） */
        operator fun invoke(network: WorldRailNetwork): TransitMapContent {
            val region = network.region
            // 直式螢幕的高約是寬的 2.2 倍：整個國家的寬度放得進畫面時，鏡頭要多高
            val height = region.latitudeDelta * 111_000
            val width = region.longitudeDelta * 111_000 * cos(region.center.lat * PI / 180)

            fun railway(highSpeed: Boolean): Railway? {
                val group = network.lines.filter { (it.kind == WorldRailNetwork.Line.Kind.highspeed) == highSpeed }
                val color = group.firstOrNull()?.color ?: return null
                return Railway(group.flatMap { it.segments }, if (highSpeed) 5f else 4f, colorHex(color))
            }

            val (fast, slow) = network.stations.mapIndexed { i, st ->
                val isFast = network.isHighSpeed(i)
                val color = network.lines.firstOrNull { (it.kind == WorldRailNetwork.Line.Kind.highspeed) == isFast }?.color ?: "#0B5FA5"
                isFast to TransitStationMark(st.id, st.name, st.location, colorHex(color), if (st.major) 13f else 10f, if (st.major) 3f else 2f, showsName = true)
            }.partition { it.first }
            val highSpeed = fast.map { it.second }
            val conventional = slow.map { it.second }
            return TransitMapContent(
                network,
                region.copy(latitudeDelta = region.latitudeDelta * 1.2, longitudeDelta = region.longitudeDelta * 1.2),
                max(height, width * 2.2) * 2.8,
                null,
                listOfNotNull(railway(highSpeed = false), railway(highSpeed = true)),
                listOf(conventional to false, highSpeed to true).filter { it.first.isNotEmpty() }
                    .map { (marks, isFast) -> DotGroup(marks, DotGroup.Visibility.Spacing(network.typicalSpacing(isFast))) },
                highSpeed + conventional,
            )
        }
    }
}

/** 整個路網的範圍（四周留一點空間） */
val WorldRailNetwork.region: MapRegion
    get() {
        val box = MapRegion.enclosing(stations.map { it.location }) ?: return TransitMapContent.taiwanRegion
        return box.copy(latitudeDelta = box.latitudeDelta * 1.1 + 0.2, longitudeDelta = box.longitudeDelta * 1.1 + 0.2)
    }

/** 同一條線上相鄰兩站距離的中位數（公尺） */
fun WorldRailNetwork.typicalSpacing(highSpeed: Boolean): Double {
    val gaps = lines.filter { (it.kind == WorldRailNetwork.Line.Kind.highspeed) == highSpeed }.flatMap { it.sequences }
        .flatMap { seq -> seq.zipWithNext { a, b -> stations[a].location.distance(stations[b].location) } }.sorted()
    return if (gaps.isEmpty()) 0.0 else gaps[gaps.size / 2]
}
