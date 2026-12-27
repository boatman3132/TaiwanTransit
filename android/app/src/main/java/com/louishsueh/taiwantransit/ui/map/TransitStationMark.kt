package com.louishsueh.taiwantransit.ui.map

import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Color
import com.louishsueh.taiwantransit.model.GeoPoint
import com.louishsueh.taiwantransit.model.StationExitData
import com.louishsueh.taiwantransit.model.StationExits
import com.louishsueh.taiwantransit.provider.metro.MetroMapLayout
import com.louishsueh.taiwantransit.provider.metro.MetroNetwork
import com.louishsueh.taiwantransit.provider.rail.AlishanNetwork
import com.louishsueh.taiwantransit.provider.rail.THSRNetwork
import com.louishsueh.taiwantransit.provider.rail.TRANetwork
import com.louishsueh.taiwantransit.ui.colorHex

/** 大眾運輸模式的車站：臺鐵（深藍外框，主要車站較大）＋捷運（路線色外框，轉乘站黑框較大），樣式同臺鐵、捷運地圖。 */
data class TransitStationMark(
    val id: String,
    val name: String,
    val point: GeoPoint,
    val ring: Color,
    val size: Float,
    val ringWidth: Float,
    /** 同名車站只在第一個點顯示站名 */
    val showsName: Boolean,
    /**
     * 對應站體出口資料的鍵（`StationExits.key`：捷運「路網 ID|站名」、臺鐵「TRA|站名」、高鐵「THSR|站名」）；
     * 放大地圖時用這個鍵查找出口（見 `StationExitLayer`）
     */
    val exitKey: String? = null,
    /** 捷運車站：帶圓角的編號牌（見 `MetroBadgeLayout`）；臺鐵、高鐵、林鐵為 null，照樣畫圓點 */
    val badge: MetroBadgeContent? = null,
    /** 捷運車站屬於哪個路網（臺北、臺中、高雄…） */
    val metroSystem: String? = null,
    /** 編號牌或圓點目前在畫面上的高度（縮小時會變小；站名要放在它下面）；null 時就是 `size` */
    val badgeHeight: Float? = null,
    /** 大眾運輸地圖縮小時留不留這一站、站名重疊時誰優先（見 `StationTier`） */
    val tier: StationTier = StationTier.regular,
    val priority: Double = 0.0,
    /** 在哪個比例尺換級；null 時不分級（日本、韓國、中國的車站） */
    val limits: StationTierLimits? = null,
) {
    /** 轉乘站、主要車站（圓點較大）：站名優先顯示 */
    val isKey: Boolean get() = size >= 13

    /** 站名上方的圓點（或編號牌）有多高 */
    val markerHeight: Float get() = badgeHeight ?: size

    val nameCandidate: StationNameLayout.Candidate get() = StationNameLayout.Candidate(id, name, point, markerHeight, isKey)

    /** 有分級的車站（大眾運輸地圖）：重疊時依分級、等級、進出站人數決定留哪一個站名 */
    val tieredNameCandidate: StationNameLayout.Candidate
        get() = if (limits == null) nameCandidate else StationNameLayout.Candidate(id, name, point, markerHeight, tier >= StationTier.important, priority)

    val badgeItem: MetroBadgeLayout.Item? get() = badge?.let { MetroBadgeLayout.Item(id, name, point, it, metroSystem ?: "", tier, priority) }

    val dot: MapDot get() = MapDot(point, size, Color.White, ring, ringWidth)

    /** 同 `dot`，畫成標示用的圖（要疊在「目前位置」上面時用） */
    val dotImage: MapImage
        get() = MapImage("dot.${ring.hexString}.$size.$ringWidth", Size(size, size)) { canvas ->
            canvas.drawCircle(size / 2, size / 2, size / 2, fillPaint(ring))
            canvas.drawCircle(size / 2, size / 2, size / 2 - ringWidth, fillPaint(Color.White))
        }

    companion object {
        /** 臺鐵＋捷運 */
        val all: List<TransitStationMark> by lazy { tra + metro }

        /** 臺鐵深藍 */
        private val traRing = colorHex("#1F3A68")

        val tra: List<TransitStationMark> by lazy {
            val points = TRANetwork.sharedDisplayPoints
            TRANetwork.shared?.stations.orEmpty().map { st ->
                TransitStationMark(
                    "tra-${st.id}", st.name, points[st.id] ?: st.location, traRing, if (st.major) 13f else 10f, if (st.major) 3f else 2f, showsName = true,
                    exitKey = StationExits.key("TRA", st.name), tier = st.tier, priority = st.priority, limits = StationTierLimits.tra,
                )
            }
        }

        /** 捷運（含輕軌、機捷）；公車路線地圖只畫這一組 */
        val metro: List<TransitStationMark> by lazy {
            val result = ArrayList<TransitStationMark>()
            for (system in MetroNetwork.loadBundled()?.systems.orEmpty()) {
                for (dot in MetroMapLayout(system, singleInterchangeDot = true).dots) {
                    val stationName = system.station(dot.id)?.name ?: dot.name
                    result += TransitStationMark(
                        "metro-${system.id}-${dot.id}", dot.name, dot.point, MetroMapStyle.ring(dot), MetroMapStyle.size(dot), MetroMapStyle.ringWidth(dot),
                        showsName = dot.isPrimary, exitKey = StationExitData.metroKey(dot.stationIDs, stationName, system.id),
                        badge = MetroBadgeContent(dot, system), metroSystem = system.id,
                        tier = MetroRidership.shared.tier(dot), priority = MetroRidership.shared.priority(dot), limits = StationTierLimits.metro,
                    )
                }
            }
            // 轉乘站優先放有字的編號牌
            val (interchanges, others) = result.partition { it.badge?.isInterchange == true }
            interchanges + others
        }

        /** 高鐵車站（橘色外框；只有大眾運輸地圖畫高鐵）。站名加「高鐵」，跟同名的臺鐵站分開 */
        val hsr: List<TransitStationMark> by lazy {
            THSRNetwork.shared.stations.map { st ->
                TransitStationMark(
                    "hsr-${st.id}", "高鐵" + st.name, st.location, colorHex(THSRNetwork.color), 13f, 3f, showsName = true,
                    exitKey = StationExits.key("THSR", st.name), tier = st.tier, priority = st.priority, limits = StationTierLimits.hsr,
                )
            }
        }

        /** 阿里山林業鐵路車站（紅色外框；只有大眾運輸地圖畫林鐵）。嘉義站與臺鐵共站，沿用臺鐵的圓點與站名 */
        val alishan: List<TransitStationMark> by lazy {
            AlishanNetwork.shared.stations.filter { it.name !in AlishanNetwork.sharedWithTRA }.map { st ->
                TransitStationMark(
                    "afr-${st.name}", st.name, st.location, colorHex(AlishanNetwork.color), if (st.major) 13f else 10f, if (st.major) 3f else 2f, showsName = true,
                    tier = if (st.major) StationTier.important else StationTier.regular, priority = if (st.major) 1.0 else 0.0, limits = StationTierLimits.alishan,
                )
            }
        }
    }
}
