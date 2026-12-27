package com.louishsueh.taiwantransit.feature.metro

import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import com.louishsueh.taiwantransit.net.userMessage
import com.louishsueh.taiwantransit.provider.metro.MetroDestinationInfo
import com.louishsueh.taiwantransit.provider.metro.MetroFareEstimator
import com.louishsueh.taiwantransit.provider.metro.MetroFareTable
import com.louishsueh.taiwantransit.provider.metro.MetroGraph
import com.louishsueh.taiwantransit.provider.metro.MetroLiveService
import com.louishsueh.taiwantransit.provider.metro.MetroStation
import com.louishsueh.taiwantransit.provider.metro.MetroSystem
import com.louishsueh.taiwantransit.ui.map.MetroBadgeContent
import kotlinx.coroutines.CancellationException

enum class MetroValueMode(val title: String) { time("旅程時間"), fare("票價") }

/** 點選車站後，計算從該站出發到其他車站的時間與票價，並顯示在地圖與列表上。 */
class MetroOriginModel {
    data class Fare(val price: Int, val isEstimate: Boolean)

    var origin by mutableStateOf<MetroStation?>(null)
        private set
    var mode by mutableStateOf(MetroValueMode.time)
    var destinations by mutableStateOf<Map<String, MetroDestinationInfo>>(emptyMap())
        private set

    /** 內建官方票價表上的票價（地點 → 全票） */
    private var officialFares by mutableStateOf<Map<String, Int>>(emptyMap())
    var tdxFares by mutableStateOf<Map<String, Int>>(emptyMap())
        private set

    /** 官方旅行時間（站 ID → 分鐘） */
    private var tdxMinutes by mutableStateOf<Map<String, Int>>(emptyMap())

    /** 有官方時間時，到每個地點的時間（官方沒有的車站從官方時間接著算） */
    private var combinedMinutes by mutableStateOf<Map<String, Int>>(emptyMap())
    var tdxLoading by mutableStateOf(false)
        private set
    var tdxError by mutableStateOf<String?>(null)
        private set
    private var system by mutableStateOf<MetroSystem?>(null)

    fun select(station: MetroStation?, system: MetroSystem?) {
        origin = station
        this.system = system
        tdxFares = emptyMap()
        tdxMinutes = emptyMap()
        combinedMinutes = emptyMap()
        tdxError = null
        destinations = if (station != null && system != null) MetroGraph(system).destinations(station) else emptyMap()
        officialFares = HashMap<String, Int>().apply {
            if (station != null) for (to in system?.stations.orEmpty()) MetroFareTable.official(station, to, system!!)?.let { put(to.placeName, it.full) }
        }
    }

    /** 有 TDX 金鑰時，抓官方票價與旅行時間覆蓋估算值。 */
    suspend fun loadTDX(enabled: Boolean) {
        val origin = origin
        val system = system
        if (!enabled || origin == null || system == null) return
        tdxLoading = true
        try {
            val result = MetroLiveService.odFromOrigin(origin, system)
            if (this.origin?.id != origin.id) return
            tdxFares = result.fares
            tdxMinutes = result.minutes
            combinedMinutes = if (result.minutes.isEmpty()) emptyMap() else MetroGraph(system).minutes(origin, result.minutes)
            tdxError = null
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            tdxError = e.userMessage
        } finally {
            tdxLoading = false
        }
    }

    fun minutes(to: MetroStation): Int? = combinedMinutes[to.placeName] ?: destinations[to.placeName]?.estimatedMinutes

    /** 這一站的時間全部來自官方資料 */
    fun hasOfficialMinutes(to: MetroStation): Boolean = to.id in tdxMinutes

    /**
     * 票價：臺北捷運與環狀線用內建的官方票價表，其他用 TDX；沒有 TDX 時，經過輕軌、三鶯線的旅程以距離估算
     * （機場捷運票價另計，不估算）。
     */
    fun fare(to: MetroStation): Fare? {
        // 機捷台北車站與北捷台北車站之間用走的，不用車資
        if (origin?.name == to.name) return Fare(0, isEstimate = false)
        (officialFares[to.placeName] ?: tdxFares[to.name])?.let { return Fare(it, isEstimate = false) }
        val system = system ?: return null
        val d = destinations[to.placeName] ?: return null
        if (!MetroFareEstimator.canEstimate(system, d.fareLines)) return null
        return Fare(MetroFareEstimator.taipei(d.distanceKm), isEstimate = true)
    }

    /** 是否有任何一站的票價可以顯示（例如從機捷車站出發、又沒有 TDX 金鑰時就沒有） */
    val hasFares: Boolean
        get() {
            val origin = origin ?: return false
            val system = system ?: return false
            return officialFares.isNotEmpty() || tdxFares.isNotEmpty() || system.stations.any { it.name != origin.name && fare(it) != null }
        }

    /** 有些目的地（例如經過機場捷運）沒有票價可顯示 */
    val hasDestinationsWithoutFare: Boolean
        get() {
            val origin = origin ?: return false
            return system?.stations.orEmpty().any { it.name != origin.name && fare(it) == null }
        }

    /** 沒有票價可顯示時的說明 */
    val fareUnavailableReason: String
        get() = if (origin?.tdxOperator == "TYMC") "機場捷運票價需要 TDX 金鑰" else "${system?.name ?: "此路網"}票價需要 TDX 金鑰"

    val timesAreEstimates: Boolean get() = tdxMinutes.isEmpty()

    /** 地圖上車站編號牌的框裡要寫的兩行字：「12」「分」、「25」「元」，出發站「出」「發」 */
    fun badgeValue(station: MetroStation): MetroBadgeContent.Value? = when {
        origin == null -> null
        isOrigin(station) -> MetroBadgeContent.Value("出", "發")
        mode == MetroValueMode.time -> minutes(station)?.let { MetroBadgeContent.Value("$it", "分") }
        else -> fare(station)?.let { MetroBadgeContent.Value("${it.price}", "元") }
    }

    /** 列表上的短標籤，例如「12分」「$25」；出發站顯示「出發」。 */
    fun label(station: MetroStation): String? = when {
        origin == null -> null
        isOrigin(station) -> "出發"
        mode == MetroValueMode.time -> minutes(station)?.let { "${it}分" }
        else -> fare(station)?.let { "\$${it.price}" }
    }

    fun isOrigin(station: MetroStation): Boolean = origin?.placeName == station.placeName
}
