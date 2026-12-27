package com.louishsueh.taiwantransit.feature.bike

import androidx.compose.runtime.Stable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.graphics.Color
import com.louishsueh.taiwantransit.model.GeoPoint
import com.louishsueh.taiwantransit.net.userMessage
import com.louishsueh.taiwantransit.persistence.TDXCredentialsStore
import com.louishsueh.taiwantransit.provider.bike.BikeAvailability
import com.louishsueh.taiwantransit.provider.bike.BikeProviders
import com.louishsueh.taiwantransit.provider.bike.BikeStation
import com.louishsueh.taiwantransit.provider.bike.BikeStationIndex
import com.louishsueh.taiwantransit.provider.bike.OpenDataYouBike
import com.louishsueh.taiwantransit.ui.etaRed
import com.louishsueh.taiwantransit.ui.systemColors
import com.louishsueh.taiwantransit.ui.map.BaseMap
import com.louishsueh.taiwantransit.ui.map.MapRegion
import com.louishsueh.taiwantransit.util.adding
import com.louishsueh.taiwantransit.util.timeIntervalSince
import java.time.Instant
import kotlin.math.PI
import kotlin.math.abs
import kotlin.math.cos
import kotlin.math.floor
import kotlin.math.log2
import kotlin.math.max
import kotlin.math.pow
import kotlin.math.round
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.delay
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

/**
 * YouBike 頁的資料：
 * - 站點位置：全部存在手機（`BikeStationIndex`），地圖移動、縮放時直接在本機找畫面上的站點，不查網路
 * - 即時數量：
 *   - 免費開放資料（沒有 TDX 金鑰，或畫面上全是有開放資料縣市（雙北、桃園、臺中、高雄）的站點）：地圖一停下來就馬上查整個畫面的站點（小圓點模式也查，
 *     顏色跟著即時數量）。開放資料是整市一個檔案、30 秒內重用，查詢只是在手機裡篩選，不必等也不怕流量
 *   - TDX：地圖停下來 5 秒後，才查地圖中心方圓 1 公里內各站的可借／可還
 *   - 停在這頁時每分鐘更新一次
 * - 還沒查到的站先顯示上一次查到的數量（`BikeHistory`），沒有紀錄的顯示「?」
 *
 * 只在主執行緒使用。
 */
@Stable
class BikeModel(private val scope: CoroutineScope) {
    var stations by mutableStateOf<List<BikeStation>>(emptyList())
        private set

    /** 正在查詢即時數量 */
    var isLoading by mutableStateOf(false)
        private set

    /** 第一次使用：正在下載全部站點位置 */
    var isPreparingStations by mutableStateOf(false)
        private set
    var error by mutableStateOf<String?>(null)
        private set

    /** 地圖目前（停下來時）的中心 */
    var center by mutableStateOf<GeoPoint?>(null)
        private set

    /** 上一次實際去查詢的時間（成功或失敗都算，避免失敗時一直重試） */
    var lastAttempt by mutableStateOf<Instant?>(null)
        private set

    /** 現在是不是小圓點模式 */
    var isCompact by mutableStateOf(false)
        private set

    /** 上一次查詢的地圖中心 */
    private var lastFetchCenter: GeoPoint? = null

    /** 畫面上看得到的範圍（半徑，公尺） */
    private var viewRadius = fetchRadius
    private var settledRegion: MapRegion? = null
    private var isMoving = false
    private var allStations: List<BikeStation> = emptyList()

    /** 站點位置還有幾份沒下載成功（每分鐘自動更新時再補） */
    private var missingStationParts = 0

    private class Live(val availability: BikeAvailability, val fetchedAt: Instant)

    /** 這次開著頁面時查到的即時數量（站點 id → 數量與查詢時間） */
    private val live = HashMap<String, Live>()

    /** 各站上一次查到的數量（存在手機）：還沒查到或查詢失敗時先顯示這些 */
    private val history = BikeHistory()

    /** 地圖停下來後才送出的查詢（TDX 等 5 秒；開放資料馬上送） */
    private var pendingFetch: Job? = null

    /** 導航中地圖一直跟著使用者移動：站點最多每秒更新一次、即時數量照「移動 150 公尺或滿一分鐘」的規則查 */
    var isNavigating = false
    private var lastSettled = Instant.MIN

    /** 畫面上的站點即時數量是不是查免費開放資料（是的話不必等 5 秒、整個畫面一起查） */
    private var usesFreeSource = !TDXCredentialsStore.hasCredentials

    // MARK: 頁面

    /** 打開這頁（或離開 App 再回來）：讀手機裡的全部站點（第一次會下載），顯示附近站點，並查一次附近的即時數量 */
    suspend fun start(point: GeoPoint) {
        if (center == null) center = point
        // 上次查到的數量，加上背景更新存下來的
        history.merge(withContext(Dispatchers.IO) { BikeHistory.load() })
        updateVisible()
        loadStations()
        updateVisible()
        fetchAvailability(force = false)
    }

    /** 搜尋地點後跳過去：馬上用手機裡的站點更新畫面，並立刻查那附近的即時數量（使用者主動跳轉，不必等 5 秒） */
    suspend fun jump(to: GeoPoint) {
        pendingFetch?.cancel()
        pendingFetch = null
        center = to
        updateVisible()
        fetchAvailability(force = false)
    }

    /** 離開這頁：還沒送出的查詢就不送了 */
    fun stop() {
        pendingFetch?.cancel()
        pendingFetch = null
    }

    private suspend fun loadStations() {
        isPreparingStations = allStations.isEmpty()
        try {
            val result = BikeStationIndex.shared.stations(BikeProviders.default)
            allStations = result.stations
            missingStationParts = result.missingParts
            val e = result.error
            if (result.stations.isEmpty() && e != null && e !is CancellationException) error = e.userMessage
        } finally {
            isPreparingStations = false
        }
    }

    // MARK: 地圖

    /** 地圖移動、縮放中：只取消還沒送出的查詢，不查網路 */
    fun cameraChanging(region: MapRegion) {
        if (settledRegion?.let { isSameRegion(it, region) } == true) return
        isMoving = true
        pendingFetch?.cancel()
        pendingFetch = null
    }

    /** 地圖停下來：馬上用手機裡的站點更新畫面；開放資料馬上查整個畫面的即時數量，TDX 停 5 秒後才查地圖中心附近 */
    fun cameraSettled(region: MapRegion) {
        if (isNavigating) {
            val now = Instant.now()
            if (now.timeIntervalSince(lastSettled) < 1) return
            lastSettled = now
        }
        settledRegion = region
        isMoving = false
        center = region.center
        viewRadius = visibleRadius(region)
        updateVisible()
        pendingFetch?.cancel()
        val free = usesFreeSource
        pendingFetch = scope.launch {
            if (!free) delay((settleDelay * 1000).toLong())
            pendingFetch = null
            fetchAvailability(force = free)
        }
    }

    // MARK: 即時數量

    /** 查即時數量：開放資料查整個畫面，TDX 查地圖中心方圓 1 公里 */
    suspend fun fetchAvailability(force: Boolean) {
        val center = center ?: return
        val free = usesFreeSource
        // TDX：小圓點模式不標數量，也就不查即時數量（避免縮小地圖時一直打 TDX，流量爆掉）；放大回來停下後才查。
        // 開放資料不佔 TDX 流量，小圓點模式也查，顏色跟著即時數量
        if (!free && isCompact) return
        val started = Instant.now()
        if (!((force || free) && !isNavigating || needsFetch(center, lastFetchCenter, lastAttempt, started))) return
        lastFetchCenter = center
        lastAttempt = started
        val radius = queryRadius(viewRadius, free)
        isLoading = true
        try {
            val fresh = if (free) OpenDataYouBike.availability(center, radius) else BikeProviders.default.availability(center, radius)
            val now = Instant.now()
            for ((id, a) in fresh) live[id] = Live(a, now)
            history.record(allStations.mapNotNull { s -> fresh[s.id]?.let { s.applying(it) } }, now)
            // 寫檔不佔主執行緒
            val snapshot = BikeHistory(history.entries)
            scope.launch(Dispatchers.IO) { snapshot.save() }
            error = null
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            error = e.userMessage
        } finally {
            isLoading = false
        }
        updateVisible()
    }

    /** 畫面上的站點：手機裡的站點位置＋這次查到的數量；還沒查到的用上一次的數量 */
    private fun updateVisible() {
        val center = center ?: return
        val now = Instant.now()
        // 畫面裡的全部站（半徑算到畫面角落，整個畫面都涵蓋）
        val inView = BikeStationIndex.stations(allStations, center, viewRadius, Int.MAX_VALUE)
        usesFreeSource = isFreeSource(inView, TDXCredentialsStore.hasCredentials)
        val withLive = inView.map { s ->
            val l = live[s.id]
            if (l == null || now.timeIntervalSince(l.fetchedAt) >= liveMaxAge) s else s.applying(l.availability)
        }
        // 暫停營運的站點不顯示在地圖上（先濾掉再抽稀，小圓點才不會因此空一格）
        val operating = history.apply(withLive, now).filter { it.isActive }
        // 縮小到一定程度、或站多到標數量會只剩中間一塊時，改用小圓點
        val compact = viewRadius > compactRadius || operating.size > maxVisible
        isCompact = compact
        stations = if (compact) thinned(operating, dotCellMeters(viewRadius), maxVisibleCompact) else operating
    }

    /** 停在這頁時每分鐘重新查詢一次（離開頁面時自動停止）。地圖正在移動、或等著查詢時不搶先查。 */
    suspend fun runAutoRefresh() {
        while (currentCoroutineContext().isActive) {
            delay((secondsUntilRefresh(lastAttempt, Instant.now()) * 1000).toLong())
            // 等待期間地圖移動過（已經重新查過）就等下一輪
            if (secondsUntilRefresh(lastAttempt, Instant.now()) > 1) continue
            if (isMoving || pendingFetch != null) continue
            // TDX 小圓點模式不查即時數量：等一輪再看（不要每秒空轉）
            if (isCompact && !usesFreeSource) {
                delay((refreshInterval * 1000).toLong())
                continue
            }
            // 上次有幾份站點位置沒下載成功：補下載（只下載缺的）
            if (missingStationParts > 0) {
                loadStations()
                updateVisible()
            }
            fetchAvailability(force = true)
        }
    }

    companion object {
        /** 每隔多久重新查詢目前地圖中心附近的即時數量（秒） */
        const val refreshInterval = 60.0

        /** 即時數量查地圖中心方圓多少公尺 */
        const val fetchRadius = 1_000.0

        /** 地圖停下來多久之後才查詢（秒） */
        const val settleDelay = 5.0

        /** 地圖中心移動不到這個距離、又剛查過，就不重新查 */
        const val refetchDistance = 150.0

        /** 地圖上最多顯示幾站（縮小時只顯示離中心最近的這些） */
        const val maxVisible = 150

        /**
         * 地圖縮小到畫面半徑超過這個距離（公尺）時，站點改用小圓點、不標數量，避免擠在一起
         * （畫面裡的站超過 `maxVisible` 時也會改用小圓點，這樣整個畫面都看得到站點，不會只有中間一塊）
         */
        const val compactRadius = 2_500.0

        /** 小圓點的間隔：畫面半徑切成幾格（越小越稀疏）；直式手機畫面約 8 × 16 格，每格最多一點 */
        const val dotGridDivisions = 9.0

        /** 小圓點模式最多顯示幾站（格子本身就限制了點數，這只是保險） */
        const val maxVisibleCompact = 400

        /** 這次查到的數量多久內算「最新」（超過就當成上一次的資料） */
        const val liveMaxAge = 5 * 60.0

        /** 距離下一次自動更新還有幾秒（地圖移動或手動重新整理後，從那次重新計算） */
        fun secondsUntilRefresh(lastAttempt: Instant?, now: Instant): Double =
            if (lastAttempt == null) refreshInterval else max(1.0, lastAttempt.adding(refreshInterval).timeIntervalSince(now))

        /** 要不要重新查即時數量：一分鐘內查過、而且地圖中心沒移動超過 150 公尺就不查 */
        fun needsFetch(center: GeoPoint, lastFetchCenter: GeoPoint?, lastAttempt: Instant?, now: Instant): Boolean {
            if (lastFetchCenter == null || lastAttempt == null) return true
            return center.distance(lastFetchCenter) >= refetchDistance || now.timeIntervalSince(lastAttempt) >= refreshInterval
        }

        /**
         * 畫面上的站點能不能全用免費開放資料查即時數量：沒有 TDX 金鑰（本來就只用開放資料），
         * 或畫面上的站點全是縣市開放資料的站（雙北、桃園、臺中、高雄，代碼 `ybk-`）；有其他縣市的站（交界處）就照 TDX 的規則
         */
        fun isFreeSource(inView: List<BikeStation>, hasTDXKey: Boolean): Boolean {
            if (!hasTDXKey) return true
            return inView.isNotEmpty() && inView.all { BikeProviders.isOpenData(it.id) }
        }

        /** 這次查即時數量的範圍：開放資料查整個畫面（至少 1 公里）；TDX 只查中心 1 公里 */
        fun queryRadius(viewRadius: Double, free: Boolean): Double = if (free) max(viewRadius, fetchRadius) else fetchRadius

        /** 兩次回報的地圖範圍是不是同一個（同一個位置重複回報不算移動） */
        fun isSameRegion(a: MapRegion, b: MapRegion): Boolean =
            abs(a.center.lat - b.center.lat) < 1e-6 && abs(a.center.lon - b.center.lon) < 1e-6 &&
                abs(a.latitudeDelta - b.latitudeDelta) <= a.latitudeDelta * 0.001

        /**
         * 小圓點的格子大小（公尺）：跟著畫面縮放，但只取 √2 倍數的固定級距，
         * 稍微縮放或平移時格子不變，小點不會一直跳來跳去
         */
        fun dotCellMeters(viewRadius: Double): Double = 2.0.pow(round(log2(max(viewRadius / dotGridDivisions, 1.0)) * 2) / 2)

        /**
         * 小圓點模式：把整個畫面切成格子（格子固定在經緯度上），每格只留最靠近格子中心的一站。
         * 點不會疊在一起、整個畫面分布平均，而且不是先挑離中心最近的站，所以畫面邊緣也有點。
         */
        fun thinned(stations: List<BikeStation>, cellMeters: Double, limit: Int): List<BikeStation> {
            if (cellMeters <= 0) return stations.take(limit)
            class Best(val index: Int, val offset: Double)
            val best = HashMap<Pair<Int, Int>, Best>()
            for ((i, s) in stations.withIndex()) {
                val y = s.location.lat * 110_540 / cellMeters
                // 經度用固定緯度（臺灣中部）換算，格子才不會因為站點緯度不同而歪掉
                val x = s.location.lon * 111_320 * cos(23.7 * PI / 180) / cellMeters
                val cell = floor(y).toInt() to floor(x).toInt()
                val dy = y - floor(y) - 0.5
                val dx = x - floor(x) - 0.5
                val offset = dx * dx + dy * dy
                val current = best[cell]
                if (current == null || offset < current.offset) best[cell] = Best(i, offset)
            }
            // 維持原本的順序（離地圖中心由近到遠）
            return best.values.map { it.index }.sorted().take(limit).map { stations[it] }
        }

        /** 地圖範圍的半徑（中心到角落，公尺） */
        fun visibleRadius(region: MapRegion): Double {
            val corner = GeoPoint(region.center.lat + region.latitudeDelta / 2, region.center.lon + region.longitudeDelta / 2)
            return max(region.center.distance(corner), 300.0)
        }
    }
}

/** YouBike 地圖的底圖模式。「大眾運輸」用淡色底圖，再疊上內建的臺鐵＋捷運路線、車站圓點與站名（樣式同臺鐵、捷運地圖）。 */
enum class BikeMapMode(val title: String, val icon: String, val base: BaseMap) {
    transit("大眾運輸", "tram.fill", BaseMap.muted),
    standard("標準", "map", BaseMap.standard),
    satellite("衛星", "globe.asia.australia.fill", BaseMap.hybrid);

    /** 要不要畫捷運、臺鐵路線 */
    val showsRailLines: Boolean get() = this != standard

    companion object {
        /** 上次選的模式存在哪裡 */
        const val key = "bike.mapMode"

        operator fun get(name: String?): BikeMapMode = entries.firstOrNull { it.name == name } ?: transit
    }
}

/**
 * 站點數量的顏色。
 * 小圓點顏色同可借車輛：綠＝有車、橘＝3 台以下、紅＝沒車、灰＝數量未知（暫停營運的站點不顯示在地圖上）。
 */
object BikeMarker {
    val green = Color(0xFF3BA57A)
    val dark = Color(0xFF3A3A3C)
    val gray = Color(0xFF8E8E93)

    /** 可借車輛的顏色：沒車紅色、3 台以下橘色、暫停營運灰色 */
    fun color(count: Int, active: Boolean, isDark: Boolean = false): Color = when {
        !active -> gray
        count == 0 -> etaRed
        count <= 3 -> systemColors(isDark).orange
        else -> green
    }

    /** 可還空位的文字顏色：沒有空位紅色、3 位以下橘色 */
    fun dockColor(count: Int, active: Boolean, isDark: Boolean = false): Color = when {
        !active -> gray
        count == 0 -> etaRed
        count <= 3 -> systemColors(isDark).orange
        else -> dark
    }

    /** 小圓點的顏色 */
    fun dot(station: BikeStation, isDark: Boolean = false): Color =
        if (station.isAvailabilityKnown) color(station.availableBikes, station.isActive, isDark) else gray
}
