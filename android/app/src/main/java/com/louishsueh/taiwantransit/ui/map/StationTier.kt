package com.louishsueh.taiwantransit.ui.map

import com.louishsueh.taiwantransit.persistence.AppResources
import com.louishsueh.taiwantransit.provider.metro.MetroMapLayout
import com.louishsueh.taiwantransit.provider.metro.MetroNetwork
import com.louishsueh.taiwantransit.provider.metro.MetroSystem
import com.louishsueh.taiwantransit.provider.rail.THSRNetwork
import com.louishsueh.taiwantransit.provider.rail.TRANetwork
import kotlinx.serialization.Serializable
import kotlin.math.ceil
import kotlin.math.max
import kotlin.math.min

/**
 * 車站分級：地圖縮小時，級別低的車站先收起來（圓點與站名一起）。
 *
 * | 分級 | 臺鐵 | 高鐵 | 捷運（每個路網各自排名） |
 * |---|---|---|---|
 * | `primary` | 特等站 | 直達車停靠站 | 進出站人數前 10% |
 * | `important` | 一等站 | 跳站車停靠站 | 前 1/3 |
 * | `regular` | 其他 | 其他 | 其他 |
 */
enum class StationTier { regular, important, primary }

/** 地圖縮放到哪一級：全部車站 → 重要以上 → 只有主要 → 只有路線 */
enum class StationDetail {
    linesOnly, primary, important, all;

    fun shows(tier: StationTier): Boolean = when (this) {
        linesOnly -> false
        primary -> tier >= StationTier.primary
        important -> tier >= StationTier.important
        all -> true
    }
}

/**
 * 各種路網在多大的比例尺換級（螢幕上每一點代表幾公尺，數字越大地圖縮得越小）。
 * 只看比例尺，不看畫面移到哪裡：同樣的縮放程度，留下來的車站永遠一樣。
 */
data class StationTierLimits(
    /** 到這個比例尺為止顯示全部車站 */
    val all: Double,
    /** 到這個比例尺為止顯示 `important` 以上 */
    val important: Double,
    /** 到這個比例尺為止只顯示 `primary`；再縮小只剩路線 */
    val primary: Double,
) {
    fun detail(atMetersPerPoint: Double): StationDetail = when {
        atMetersPerPoint <= all -> StationDetail.all
        atMetersPerPoint <= important -> StationDetail.important
        atMetersPerPoint <= primary -> StationDetail.primary
        else -> StationDetail.linesOnly
    }

    companion object {
        val metro = StationTierLimits(all = 28.0, important = 70.0, primary = 160.0)
        val tra = StationTierLimits(all = 90.0, important = 300.0, primary = 650.0)
        val hsr = StationTierLimits(all = 250.0, important = 400.0, primary = 650.0)

        /** 阿里山林鐵只分主要車站（竹崎、奮起湖、阿里山）與其他站，比例尺跟臺鐵一樣 */
        val alishan = StationTierLimits(all = 90.0, important = 300.0, primary = 300.0)
    }
}

val TRANetwork.Station.tier: StationTier
    get() = when (grade) {
        0 -> StationTier.primary
        1 -> StationTier.important
        else -> StationTier.regular
    }

/** 站名互相重疊時誰優先：先比分級，再比等級（二等 > 三等 > 簡易 > 招呼） */
val TRANetwork.Station.priority: Double get() = tier.ordinal + max(0, 5 - (grade ?: 5)) / 10.0

/** 直達車（01xx 車次）停靠站 */
private val directTHSR = setOf("南港", "台北", "板橋", "台中", "左營")

/** 只有站站停的車（08xx）與少數班次會停：跳站車（06xx）不停 */
private val localOnlyTHSR = setOf("苗栗", "彰化", "雲林")

val THSRNetwork.Station.tier: StationTier
    get() = when (name) {
        in directTHSR -> StationTier.primary
        in localOnlyTHSR -> StationTier.regular
        else -> StationTier.important
    }

/** 排在臺鐵特等站之後、一等站之前 */
val THSRNetwork.Station.priority: Double get() = tier.ordinal + 0.45

/**
 * 捷運各站每日進出站人次（`metro_ridership.json`）。
 * 各路網規模差很多（臺北的小站比臺中的大站人多），所以在自己的路網裡排名，不比絕對人數。
 */
class MetroRidership(daily: Map<String, Int>, systems: List<MetroSystem>) {
    /** 站 ID → 分級、在路網裡的排名（1：最多人，接近 0：最少）、人數 */
    private class Rank(val tier: StationTier, val rank: Double, val count: Int)

    private val ranks = HashMap<String, Rank>()

    init {
        for (system in systems) {
            // 轉乘站（同名）每個站 ID 記的都是各線總和，算一站
            val stations = system.stations.groupBy { it.name }
                .map { (name, members) -> Triple(name, members.map { it.id }, members.mapNotNull { daily[it.id] }.maxOrNull() ?: 0) }
                .sortedWith(compareByDescending<Triple<String, List<String>, Int>> { it.third }.thenBy { it.first })
            val primary = ceil(stations.size * primaryShare).toInt()
            val important = ceil(stations.size * importantShare).toInt()
            stations.forEachIndexed { i, (_, ids, count) ->
                val tier = if (i < primary) StationTier.primary else if (i < important) StationTier.important else StationTier.regular
                for (id in ids) ranks[id] = Rank(tier, 1 - i.toDouble() / stations.size, count)
            }
        }
    }

    fun tier(stationID: String): StationTier = ranks[stationID]?.tier ?: StationTier.regular

    /** 地圖上一個車站點的分級。轉乘站分開畫的另一個點（不標站名）縮小後就不畫，免得同一站兩個圓點黏在一起 */
    fun tier(dot: MetroMapLayout.Dot): StationTier =
        if (dot.isPrimary) dot.stationIDs.maxOfOrNull { tier(it) } ?: StationTier.regular else StationTier.regular

    /**
     * 站名互相重疊時誰優先：先比分級，再比進出站人數的排名（不同路網排名一樣時，人多的優先）。
     * 同一級裡捷運大站排在臺鐵、高鐵前面（加 0.5）：捷運站最密，排後面的話台北車站、西門會被「臺北」「高鐵台北」擠掉
     */
    fun priority(dot: MetroMapLayout.Dot): Double {
        val best = dot.stationIDs.mapNotNull { ranks[it] }.maxByOrNull { it.rank }
        return tier(dot).ordinal + 0.5 + 0.4 * (best?.rank ?: 0.0) + min((best?.count ?: 0) / 1e7, 0.09)
    }

    @Serializable
    private class FileContent(val daily: Map<String, Int>)

    companion object {
        /** 進出站人數排在前面多少比例是 `primary`、`important` */
        const val primaryShare = 0.1
        const val importantShare = 1.0 / 3

        val shared: MetroRidership by lazy {
            val file = AppResources.json<FileContent>("metro_ridership.json") ?: return@lazy MetroRidership(emptyMap(), emptyList())
            MetroRidership(file.daily, MetroNetwork.loadBundled()?.systems ?: emptyList())
        }
    }
}
