package com.louishsueh.taiwantransit.provider.rail

import com.louishsueh.taiwantransit.model.GeoPoint
import com.louishsueh.taiwantransit.util.Fmt
import com.louishsueh.taiwantransit.util.StandardCompare
import com.louishsueh.taiwantransit.util.timeIntervalSince
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.Deferred
import kotlinx.coroutines.async
import com.louishsueh.taiwantransit.util.DataScope
import java.time.Instant
import kotlin.math.abs
import kotlin.math.max

/** 臺鐵某一站的一班開出列車（車站時刻表＋即時誤點） */
data class StationDeparture(
    val trainNo: String,
    val typeName: String,
    val typeCode: String? = null,
    /** 本站開車時間（"HH:mm"） */
    val departureTime: String,
    /** 終點站 */
    val destinationID: String? = null,
    val destinationName: String,
    /** 0 順行、1 逆行（TDX Direction） */
    val direction: Int? = null,
    /** 誤點分鐘數（0 準點；null 沒有即時資料） */
    val delayMinutes: Int? = null,
    /** 山線／海線／成追線（車站時刻表沒有這項，另外從當天全部列車資料對應車次補上） */
    val tripLine: String? = null,
    /** 本站停靠月台（例如「1A」「2B」）；只有快到站、月台已確定的列車 TDX 才會給 */
    val platform: String? = null,
) {
    val id: String get() = trainNo

    /** 有誤點時，誤點後的開車時間（準點或沒有誤點資料時為 null） */
    val delayedDepartureTime: String? get() = TrainTrip.shift(departureTime, delayMinutes)

    /** 轉成班次，給班次詳細頁使用（抵達時間由詳細頁從停靠站補上） */
    fun trip(): TrainTrip = TrainTrip(
        trainNo = trainNo, typeName = typeName, typeCode = typeCode,
        departureTime = departureTime, arrivalTime = "",
        endingStation = destinationName, delayMinutes = delayMinutes, tripLine = tripLine,
    )
}

/** 車站時刻表：排序、篩選「現在之後」的班次。 */
object TRAStationBoard {
    /** 凌晨這個時間以前的班次視為前一天晚上開出的延續（例如 00:20 排在 23:50 之後） */
    const val serviceDayStartMinute = 3 * 60

    /** 一天中的「營運時間」分鐘數：凌晨 3 點以前加 24 小時 */
    fun serviceMinutes(hhmm: String): Int? = Fmt.minutesOfDay(hhmm)?.let { if (it < serviceDayStartMinute) it + 1440 else it }

    private fun serviceNow(nowMinute: Int): Int = if (nowMinute < serviceDayStartMinute) nowMinute + 1440 else nowMinute

    /** 依開車時間排序（跨午夜的班次排在最後）；同時間依車次 */
    fun sorted(list: List<StationDeparture>): List<StationDeparture> = list.sortedWith(
        compareBy<StationDeparture> { serviceMinutes(it.departureTime) ?: Int.MAX_VALUE }.thenBy(StandardCompare) { it.trainNo },
    )

    /** 實際開車時間（含誤點）的營運分鐘數 */
    fun expectedMinutes(d: StationDeparture): Int? = serviceMinutes(d.departureTime)?.let { it + max(0, d.delayMinutes ?: 0) }

    /**
     * 現在之後（含誤點後還沒開的）的班次，依實際開車時間（含誤點）排序，最多 limit 班。
     * @param nowMinute 現在是午夜起第幾分鐘（台北時間）
     */
    fun upcoming(list: List<StationDeparture>, nowMinute: Int, limit: Int = 30): List<StationDeparture> {
        // 凌晨 3 點前：今天的時刻表裡跨午夜的班次（00:xx 視為 24:xx）才是接下來的車
        val now = serviceNow(nowMinute)
        val sorted = sorted(list)
        // 誤點的車排到實際開車的位置（排序穩定：同時間維持原本順序）
        val next = sorted.filter { (expectedMinutes(it) ?: -1) >= now }.sortedBy { expectedMinutes(it) ?: 0 }
        // 凌晨 3 點前沒有跨午夜的車了：顯示今天清晨開始的班次
        if (next.isEmpty() && nowMinute < serviceDayStartMinute) return sorted.take(limit)
        return next.take(limit)
    }

    /**
     * 已經開走的班次（實際開車時間在現在之前），依實際開車時間排序，只留最後 limit 班。
     * 凌晨 3 點前改顯示今天清晨班次時（見 upcoming），沒有「已開走」的車
     */
    fun departed(list: List<StationDeparture>, nowMinute: Int, limit: Int = 20): List<StationDeparture> {
        val now = serviceNow(nowMinute)
        val nextIDs = upcoming(list, nowMinute, Int.MAX_VALUE).mapTo(HashSet()) { it.id }
        return sorted(list).filter { it.id !in nextIDs && (expectedMinutes(it) ?: Int.MAX_VALUE) < now }
            .sortedBy { expectedMinutes(it) ?: 0 }
            .takeLast(limit)
    }

    /** 距離開車還有幾分鐘（含誤點）；已過回傳 0 */
    fun minutesUntil(d: StationDeparture, nowMinute: Int): Int? {
        var diff = (expectedMinutes(d) ?: return null) - serviceNow(nowMinute)
        // 凌晨 3 點前顯示的清晨班次（見 upcoming）
        if (diff < -720) diff += 1440
        return max(0, diff)
    }

    // MARK: 依行車方向分欄

    /** 一個行車方向的班次（車站卡片上的一欄） */
    data class DirectionGroup(
        /** TDX Direction（0 順行、1 逆行；沒有資料時 -1）；分岔站的支線欄是 100 以上 */
        val id: Int,
        /** 這個方向的終點大多在本站以北／以南時才有（支線、南迴等東西向路段為 null） */
        val bound: Bound?,
        /** 今天這個方向最常見的終點（最多兩個），欄位標題用 */
        val destinations: List<String>,
        /** 現在之後的班次 */
        val departures: List<StationDeparture>,
        /** 已經開走的班次（最早的在前），往上捲才看得到 */
        val past: List<StationDeparture> = emptyList(),
    ) {
        enum class Bound(val title: String) { north("北上"), south("南下") }

        /** 欄位標題：「北上」「南下」；沒有南北之分時用「往菁桐」 */
        val title: String
            get() = bound?.title ?: if (destinations.isEmpty()) "其他方向" else "往" + destinations.joinToString("・")

        /** 標題下方的終點說明（標題已經是「往○○」時不重複） */
        val subtitle: String?
            get() = if (bound != null && destinations.isNotEmpty()) "往" + destinations.joinToString("・") else null
    }

    /** 同一欄的編號與班次 */
    data class Part(val id: Int, val list: List<StationDeparture>)

    /**
     * 把今天的班次依 TDX Direction 分成（最多）兩欄：接下來的站偏西的在左、偏東的在右；
     * 東西分不出來時北上在左，再不行順行在左。
     * @param all 今天本站開出的所有班次（標題依全天資料決定，一整天不會變）
     * @param point 車站代碼 → 位置，用來判斷終點在本站以北還是以南
     * @param nextLongitude 終點代碼 → 往那個終點接下來三站的平均經度（判斷東西用；沒有時改用終點位置）
     * @param headingNames 終點代碼 → 欄位標題的站名（下一站・最近的特等／一等站）；沒有時用最常見的終點
     */
    fun directionGroups(
        all: List<StationDeparture>, stationID: String, nowMinute: Int, limit: Int = 20,
        point: (String) -> GeoPoint?,
        nextLongitude: ((String) -> Double?)? = null,
        headingNames: ((String) -> List<String>)? = null,
    ): List<DirectionGroup> {
        // 少見的第三種方向（例如缺 Direction 的資料）只留班次最多的兩個
        val directions = all.groupBy { it.direction ?: -1 }.map { Part(it.key, it.value) }
            .sortedWith(compareByDescending<Part> { it.list.size }.thenBy { it.id })
            .take(2)
        val origin = point(stationID)

        // 分岔站（例如中洲、二水）：同一個 Direction 裡、下一站不同的車（支線）另外成一欄
        val (mainParts, branchParts) = splitBranches(directions, headingNames)
        fun makeGroup(part: Part) = DirectionGroup(
            id = part.id,
            bound = origin?.let { bound(part.list, it, point) },
            destinations = headingStations(part.list, headingNames),
            departures = upcoming(part.list, nowMinute, limit),
            past = departed(part.list, nowMinute, limit),
        )
        // 好幾欄判斷成同一邊（例如分岔站）就不標南北，只寫「往○○」
        val groups = (mainParts + branchParts).map { makeGroup(it) }
        val shared = groups.mapNotNull { it.bound }.groupingBy { it }.eachCount().filterValues { it > 1 }.keys
        val cleared = groups.map { if (it.bound in shared) it.copy(bound = null) else it }
        val main = cleared.take(mainParts.size)
        val branches = cleared.drop(mainParts.size)

        // 主線兩欄左右依東西：兩個方向接下來三站的平均經度互相比，偏西的放左欄、偏東的放右欄
        // （例如臺北站：往新竹在左、往基隆在右；屏東站：北上在左、往潮州在右）
        val eastward = mainParts.associate { part -> part.id to origin?.let { meanEastward(part.list, it, point, nextLongitude) } }
        fun isBefore(a: DirectionGroup, b: DirectionGroup): Boolean {
            val ea = eastward[a.id]
            val eb = eastward[b.id]
            if (ea != null && eb != null && abs(ea - eb) >= eastWestMinDegrees) return ea < eb
            // 東西分不出來（幾乎正南北）時：北上在左
            if (a.bound == DirectionGroup.Bound.north || b.bound == DirectionGroup.Bound.south) return true
            if (a.bound == DirectionGroup.Bound.south || b.bound == DirectionGroup.Bound.north) return false
            return a.id < b.id
        }
        val sortedMain = if (main.size == 2 && !isBefore(main[0], main[1]) && isBefore(main[1], main[0])) main.reversed() else main
        // 支線欄放在主線兩欄的右邊（往右滑才看得到），班次多的在前
        val counts = branchParts.associate { it.id to it.list.size }
        return sortedMain + branches.sortedWith(compareByDescending<DirectionGroup> { counts[it.id] ?: 0 }.thenBy { it.id })
    }

    /** 支線至少要有幾班車才另外成一欄（太少的多半是資料或繞路的特例，併回主線） */
    const val branchMinTrains = 3

    /**
     * 依「下一站」把每個 Direction 再分開：班次最多的下一站是這個方向的主線（id 沿用 Direction），
     * 其他下一站的車夠多、而且不是另一個方向主線的下一站（例如環島繞另一邊的車）才成為支線欄。
     * headingNames 的第一個名字就是往那個終點的下一站；沒有 headingNames 時不分
     */
    fun splitBranches(directions: List<Part>, headingNames: ((String) -> List<String>)?): Pair<List<Part>, List<Part>> {
        if (headingNames == null) return directions to emptyList()
        // 每個方向：下一站 → 班次。班次多的在前；一樣多時算得出下一站的在前
        val split = directions.map { dir ->
            dir.id to dir.list.groupBy { d -> d.destinationID?.let { headingNames(it).firstOrNull() } }.toList()
                .sortedWith(compareByDescending<Pair<String?, List<StationDeparture>>> { it.second.size }.thenBy { it.first == null })
        }
        val mainNext = split.mapNotNullTo(HashSet()) { it.second.firstOrNull()?.first }
        val main = ArrayList<Part>()
        val branches = ArrayList<Part>()
        for ((key, byNext) in split) {
            val mainList = ArrayList(byNext.firstOrNull()?.second ?: continue)
            byNext.drop(1).forEachIndexed { i, (name, list) ->
                if (name != null && list.size >= branchMinTrains && name !in mainNext) branches += Part(100 + (key + 1) * 10 + i, list)
                else mainList += list
            }
            main += Part(key, mainList)
        }
        return main to branches
    }

    /** 兩個方向的平均經度差不到這麼多（約 200 公尺）就算分不出東西 */
    const val eastWestMinDegrees = 0.002

    /**
     * 這個方向的車接下來三站平均在本站以東多少經度（負的是以西）。
     * 每班車算一次（班次多的路線份量重）；算不出接下來的站時改用終點位置
     */
    fun meanEastward(
        list: List<StationDeparture>, origin: GeoPoint, point: (String) -> GeoPoint?, nextLongitude: ((String) -> Double?)? = null,
    ): Double? {
        val deltas = list.mapNotNull { d ->
            val dest = d.destinationID ?: return@mapNotNull null
            (nextLongitude?.invoke(dest) ?: point(dest)?.lon)?.let { it - origin.lon }
        }
        return if (deltas.isEmpty()) null else deltas.average()
    }

    /**
     * 終點至少八成在本站以北（或以南），才算北上／南下。
     * 南北距離要有東西距離的一半以上（臺中往基隆東西、南北差不多遠也算北上；往菁桐這類東西向支線不算）
     */
    fun bound(list: List<StationDeparture>, origin: GeoPoint, point: (String) -> GeoPoint?): DirectionGroup.Bound? {
        var north = 0
        var south = 0
        var known = 0
        for (d in list) {
            val p = d.destinationID?.let { point(it) } ?: continue
            known += 1
            val dLat = p.lat - origin.lat
            if (abs(dLat) <= abs(p.lon - origin.lon) * 0.5) continue
            if (dLat > 0) north += 1 else south += 1
        }
        return when {
            known == 0 -> null
            north >= known * 0.8 -> DirectionGroup.Bound.north
            south >= known * 0.8 -> DirectionGroup.Bound.south
            else -> null
        }
    }

    /** 欄位標題的站名：這個方向最常見的終點往前看（下一站・最近的特等／一等站）；算不出來時用最常見的終點 */
    fun headingStations(list: List<StationDeparture>, headingNames: ((String) -> List<String>)?): List<String> {
        if (headingNames != null) {
            val ids = list.mapNotNull { it.destinationID }
            // 同樣多時取較早出現的（eachCount 保留出現順序）
            val top = ids.groupingBy { it }.eachCount().maxByOrNull { it.value }?.key
            top?.let { headingNames(it) }?.takeIf { it.isNotEmpty() }?.let { return it }
        }
        return topDestinations(list)
    }

    /** 班次最多的終點（同樣多時取較早出現的），最多 count 個 */
    fun topDestinations(list: List<StationDeparture>, count: Int = 2): List<String> =
        sorted(list).map { it.destinationName }.filter { it.isNotEmpty() }
            .groupingBy { it }.eachCount().entries.sortedByDescending { it.value }.take(count).map { it.key }

    /** 台北時間現在是午夜起第幾分鐘 */
    fun nowMinute(date: Instant = Instant.now()): Int = nowSecond(date) / 60

    /** 台北時間現在是午夜起第幾秒 */
    fun nowSecond(date: Instant = Instant.now()): Int = date.atZone(Fmt.taipeiZone).toLocalTime().toSecondOfDay()

    /** 距離開車（含誤點，以開車那一分鐘的 0 秒計）還有幾秒；已過回傳 0 */
    fun secondsUntil(d: StationDeparture, nowSecond: Int): Int? {
        val now = if (nowSecond < serviceDayStartMinute * 60) nowSecond + 86_400 else nowSecond
        var diff = (expectedMinutes(d) ?: return null) * 60 - now
        // 凌晨 3 點前顯示的清晨班次（見 upcoming）
        if (diff < -43_200) diff += 86_400
        return max(0, diff)
    }

    /** 發車倒數的文字：「X分鐘後」（不滿一分鐘的秒數捨去，超過一小時分鐘數照算，例如 75分鐘後） */
    fun countdownText(seconds: Int): String = "${max(0, seconds) / 60}分鐘後"

    /** 發車倒數欄要顯示的內容：剩不到 2 分鐘「即將發車」、不到 3 分鐘「進站中」，其餘為「X分鐘後」 */
    data class Countdown(
        val text: String,
        /** 進站中、即將發車（狀態文字，不是「X分鐘後」） */
        val isStatus: Boolean,
    ) {
        companion object {
            val departing = Countdown("即將發車", true)
            val arriving = Countdown("進站中", true)

            fun of(seconds: Int): Countdown = when {
                seconds < 120 -> departing
                seconds < 180 -> arriving
                else -> Countdown(countdownText(seconds), false)
            }
        }
    }
}

/** 當天各車次走山線或海線：資料量大（全部列車），一天只下載一次，各車站共用 */
class TRATripLineCache {
    private val lock = Any()
    private var day: String? = null
    private var lines: Map<String, String> = emptyMap()
    private var loading: Deferred<Map<String, String>?>? = null

    /** 上次下載失敗的時間：資料很大，失敗後一段時間內不再重抓（否則每分鐘更新都會重新下載） */
    private var failedAt: Instant? = null

    /** 今天已經下載好的對應表（不會觸發下載） */
    fun cached(today: String): Map<String, String>? = synchronized(lock) { if (day == today) lines else null }

    /** 取得今天的對應表；下載失敗回傳 null（10 分鐘後才再試） */
    suspend fun lines(today: String, now: Instant = Instant.now(), fetch: suspend () -> Map<String, String>?): Map<String, String>? {
        val task = synchronized(lock) {
            if (day == today) return lines
            loading?.takeIf { !it.isCompleted } ?: run {
                failedAt?.let { if (now.timeIntervalSince(it) < retryAfterFailure) return null }
                DataScope.async(start = CoroutineStart.LAZY) {
                    fetch().also { result ->
                        synchronized(lock) {
                            if (result != null) {
                                day = today
                                lines = result
                                failedAt = null
                            } else {
                                failedAt = now
                            }
                        }
                    }
                }.also { loading = it }
            }
        }
        return task.await()
    }

    companion object {
        val shared = TRATripLineCache()
        const val retryAfterFailure = 10.0 * 60
    }
}
