package com.louishsueh.taiwantransit.provider.metro

import com.louishsueh.taiwantransit.persistence.TDXCredentialsStore
import com.louishsueh.taiwantransit.provider.tdx.TDXClient
import com.louishsueh.taiwantransit.provider.tdx.TDXRaw
import com.louishsueh.taiwantransit.util.FlexString
import com.louishsueh.taiwantransit.util.Fmt
import com.louishsueh.taiwantransit.util.adding
import com.louishsueh.taiwantransit.util.attempt
import com.louishsueh.taiwantransit.util.timeIntervalSince
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.async
import kotlinx.coroutines.supervisorScope
import kotlinx.serialization.Serializable
import java.time.Instant
import java.time.temporal.ChronoUnit
import kotlin.math.abs
import kotlin.math.min

data class MetroFare(val label: String, val price: Int) {
    val id: String get() = label
}

data class MetroArrival(
    val lineID: String,
    val destination: String,
    val minutes: Int?,
    /** true：即時進站資料；false：依車站時刻表推算 */
    val isLive: Boolean = true,
    /** 車種（機場捷運：普通車／直達車）；時刻表沒有分車種時為 null */
    val trainType: MetroTrainType? = null,
    /** 時刻表上的開車時間（有車種的路線直接顯示時間） */
    val departure: Instant? = null,
    /** 預計進站時刻（北捷 API 精確到秒，畫面每秒倒數）；TDX 只有分鐘數時為 null */
    val arrival: Instant? = null,
    /** 北捷車次號（文湖線沒有） */
    val trainNumber: String? = null,
    /** 各車廂擁擠度（1 舒適、2 正常、3 略擠、4 擁擠，依 1 號車起排）；沒有資料時為 null */
    val cars: List<Int>? = null,
) {
    val id: String get() = "$lineID-$destination-${trainType?.rawValue ?: 0}"

    /** 距離進站還有幾秒（有精確時刻用時刻，否則用分鐘數）；沒有資料時為 null */
    fun secondsUntilArrival(now: Instant): Double? = arrival?.timeIntervalSince(now) ?: minutes?.let { it * 60.0 }

    /** 比另一班早到（同樣以現在為基準；精確時刻優先） */
    fun isSooner(other: MetroArrival, now: Instant = Instant.now()): Boolean =
        (secondsUntilArrival(now) ?: Double.POSITIVE_INFINITY) < (other.secondsUntilArrival(now) ?: Double.POSITIVE_INFINITY)
}

/** 機場捷運車種（TDX TrainType：1 普通車、2 直達車） */
enum class MetroTrainType(val rawValue: Int, val title: String) {
    commuter(1, "普通車"),
    express(2, "直達車");

    companion object {
        fun of(rawValue: Int): MetroTrainType? = entries.firstOrNull { it.rawValue == rawValue }
    }
}

@Suppress("PropertyName", "ConstructorParameterNaming")
object TDXMetroRaw {
    @Serializable
    class ODFare(
        val OriginStationID: String? = null,
        val DestinationStationID: String? = null,
        val Fares: List<Fare>? = null,
        val TravelTime: Int? = null,
    )

    @Serializable
    class Fare(val TicketType: FlexString? = null, val FareClass: FlexString? = null, val Price: Int? = null)

    @Serializable
    class LiveBoard(
        val LineID: String? = null,
        val LineNo: String? = null,
        val StationID: String? = null,
        val TripHeadSign: String? = null,
        val DestinationStationName: TDXRaw.Name? = null,
        val EstimateTime: Int? = null,
    )

    /** 車站時刻表（每個目的地、每種營運日一筆） */
    @Serializable
    class StationTimeTable(
        val RouteID: String? = null,
        val LineID: String? = null,
        val StationID: String? = null,
        val Direction: FlexString? = null,
        /** TDX 的欄位名稱就是這樣拼（Staion） */
        val DestinationStaionID: String? = null,
        val DestinationStationName: TDXRaw.Name? = null,
        val Timetables: List<StationTime>? = null,
        val ServiceDay: ServiceDay? = null,
    )

    @Serializable
    class StationTime(val ArrivalTime: String? = null, val DepartureTime: String? = null, val TrainType: FlexString? = null)

    @Serializable
    class ServiceDay(
        val Monday: FlexString? = null,
        val Tuesday: FlexString? = null,
        val Wednesday: FlexString? = null,
        val Thursday: FlexString? = null,
        val Friday: FlexString? = null,
        val Saturday: FlexString? = null,
        val Sunday: FlexString? = null,
    ) {
        /** weekday：1 = 星期日 … 7 = 星期六（同 iOS 的 Calendar） */
        fun runs(weekday: Int): Boolean {
            val flag = listOf(Sunday, Monday, Tuesday, Wednesday, Thursday, Friday, Saturday)[(weekday - 1) % 7]
            val v = flag?.value?.lowercase() ?: return true
            return v == "1" || v == "true"
        }
    }
}

/** 捷運票價、進站動態。臺北捷運的進站動態與旅程時間用北捷 API；票價、時刻表與其他營運單位用 TDX（需金鑰）。 */
object MetroLiveService {
    /** 兩站的票價明細與官方旅行時間（分鐘） */
    class FareResult(val fares: List<MetroFare>, val travelMinutes: Int?)

    /**
     * 兩站的票價明細。合併路網中起訖站可能分屬不同營運單位（例如台北車站同時是臺北捷運與機捷站），
     * 先找起訖站共同的營運單位；沒有共同營運單位時回傳 null（需分段購票）。
     */
    suspend fun fares(from: MetroStation, to: MetroStation, system: MetroSystem): FareResult? {
        val (a, b) = commonOperatorPair(from, to, system) ?: return null
        val filter = "OriginStationID eq ${TDXClient.literal(a.code)} and DestinationStationID eq ${TDXClient.literal(b.code)}"
        val raw: List<TDXMetroRaw.ODFare> = TDXClient.shared.get("basic/v2/Rail/Metro/ODFare/${a.tdxOperator}", mapOf("\$filter" to filter))
        // 官方時間只算到同一營運單位的車站；起訖站在另一個台北車站時加上走過去的時間
        val walk = walkMinutes(from, a, b, to, system)
        return FareResult(mapFares(raw), walk?.let { w -> raw.firstOrNull()?.TravelTime?.let { it + w } })
    }

    /** 官方時間以外要加的走路時間；從 `from` 走去另一個台北車站上車不是最快的走法時，官方時間不適用，回傳 null */
    fun walkMinutes(from: MetroStation, boarding: MetroStation, alighting: MetroStation, to: MetroStation, system: MetroSystem): Int? {
        val before = MetroTiming.walkMinutes(from, boarding)
        if (before > 0 && MetroRouter.journey(system, from, to)?.startsWithWalk != true) return null
        return before + MetroTiming.walkMinutes(alighting, to)
    }

    fun commonOperatorPair(from: MetroStation, to: MetroStation, system: MetroSystem): Pair<MetroStation, MetroStation>? {
        // 先用所選的那個台北車站（機捷或北捷），再用另一個
        fun sorted(station: MetroStation) = system.stationsNamed(station.name).sortedBy { it.placeName != station.placeName }
        val targets = sorted(to)
        for (o in sorted(from)) targets.firstOrNull { it.tdxOperator == o.tdxOperator }?.let { return o to it }
        return null
    }

    /** 起點站所屬的每個營運單位各一個站碼（例如台北車站：TRTC 的 BL12、TYMC 的 A1）。 */
    fun originsByOperator(origin: MetroStation, system: MetroSystem): List<MetroStation> =
        system.stationsNamed(origin.name).distinctBy { it.tdxOperator }

    /** 從某站出發到所有車站的票價（站名 → 元）與官方旅行時間（鍵 → 分鐘） */
    class OriginResult(val fares: Map<String, Int>, val minutes: Map<String, Int>)

    /**
     * 從某站出發到所有車站的票價（站名 → 元）與官方旅行時間（站 ID → 分鐘），起點跨營運單位時分別查詢後合併。
     * 起點是另一個台北車站（機捷／北捷）時，時間加上走過去的時間。
     */
    suspend fun odFromOrigin(origin: MetroStation, system: MetroSystem): OriginResult {
        val fares = HashMap<String, Int>()
        val minutes = HashMap<String, Int>()
        var firstError: Exception? = null
        for (o in originsByOperator(origin, system)) {
            try {
                val raw: List<TDXMetroRaw.ODFare> = TDXClient.shared.get(
                    "basic/v2/Rail/Metro/ODFare/${o.tdxOperator}",
                    mapOf("\$filter" to "OriginStationID eq ${TDXClient.literal(o.code)}"),
                )
                val part = mapOrigin(raw, system, o.tdxOperator)
                for ((name, price) in part.fares) fares.merge(name, price) { a, b -> min(a, b) }
                val walk = MetroTiming.walkMinutes(origin, o)
                for ((name, value) in part.minutes) {
                    val named = system.stationsNamed(name)
                    for (station in named.filter { it.tdxOperator == o.tdxOperator }.ifEmpty { named }) {
                        minutes.merge(station.id, value + walk) { a, b -> min(a, b) }
                    }
                }
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                firstError = firstError ?: e
            }
        }
        if (fares.isEmpty() && minutes.isEmpty()) firstError?.let { throw it }
        return OriginResult(fares, minutes)
    }

    fun mapOrigin(raw: List<TDXMetroRaw.ODFare>, system: MetroSystem, operator: String): OriginResult {
        val fares = HashMap<String, Int>()
        val minutes = HashMap<String, Int>()
        for (od in raw) {
            val code = od.DestinationStationID ?: continue
            val station = system.stations.firstOrNull { it.code == code && it.tdxOperator == operator }
                ?: system.stations.firstOrNull { it.code == code } ?: continue
            preferredPrice(od.Fares)?.let { fares.merge(station.name, it) { a, b -> min(a, b) } }
            od.TravelTime?.takeIf { it > 0 }?.let { minutes.merge(station.name, it) { a, b -> min(a, b) } }
        }
        return OriginResult(fares, minutes)
    }

    /** 成人單程票優先，其次成人最低價，再其次任何最低價。 */
    fun preferredPrice(fares: List<TDXMetroRaw.Fare>?): Int? {
        val all = fares ?: emptyList()
        val adult = all.filter { (it.FareClass?.value ?: "1") == "1" }
        return adult.firstOrNull { it.TicketType?.value == "1" }?.Price
            ?: adult.mapNotNull { it.Price }.minOrNull()
            ?: all.mapNotNull { it.Price }.minOrNull()
    }

    fun mapFares(raw: List<TDXMetroRaw.ODFare>): List<MetroFare> = (raw.firstOrNull()?.Fares ?: emptyList()).mapNotNull { f ->
        val price = f.Price ?: return@mapNotNull null
        val ticket = when (f.TicketType?.value) {
            "1" -> "單程票"
            "2" -> "來回票"
            "3" -> "電子票證"
            "4" -> "回數票"
            "5" -> "定期票"
            else -> "票卡"
        }
        val who = when (f.FareClass?.value) {
            "1" -> "成人"
            "2" -> "學生"
            "3" -> "孩童"
            "4" -> "敬老"
            "5" -> "愛心"
            "6" -> "愛心孩童"
            "7" -> "愛心優待"
            "8" -> "軍警"
            "9" -> "其他"
            "10" -> "臺北市兒童"
            else -> "一般"
        }
        MetroFare("$ticket・$who", price)
    }.distinctBy { it.label }

    /**
     * 車站看板：每個目的地下一班車還有幾分鐘。
     * 即時進站資料通常只有最快進站的那班，其他目的地用車站時刻表（TDX，有金鑰時）推算補上。
     */
    suspend fun stationBoard(station: MetroStation, system: MetroSystem, now: Instant = Instant.now()): List<MetroArrival> = supervisorScope {
        val live = async { liveBoard(station, system) }
        val scheduled = async { if (TDXCredentialsStore.hasCredentials) attempt { timetableBoard(station, system, now) } else null }
        val liveResult = attempt { live.await() }
        val scheduledResult = scheduled.await()
        // 兩個都失敗：丟出即時資料的錯誤給畫面顯示
        if (liveResult == null && scheduledResult == null) return@supervisorScope live.await()
        merge(liveResult ?: emptyList(), scheduledResult ?: emptyList())
    }

    /** 這站有北捷 API 涵蓋的路線，而且北捷 API 帳密已設定。 */
    fun usesTRTCAPI(station: MetroStation, system: MetroSystem): Boolean =
        TRTCClient.shared.isConfigured && isCoveredByTRTC(station, system)

    /** 這站有北捷 API 涵蓋的路線。臺中、高雄也有綠線、紅線、橘線（連站碼都有相同的），所以要先看是哪個路網。 */
    fun isCoveredByTRTC(station: MetroStation, system: MetroSystem): Boolean =
        system.id == trtcSystemID && system.linesServing(station).any { it.id in trtcLiveLineIDs }

    /** 臺北捷運的路網（與機捷合併後也是這個 ID） */
    const val trtcSystemID = "TRTC"

    /** 北捷 API 列車到站資訊涵蓋的路線（含新北捷運營運的環狀線；不含輕軌、三鶯線、貓纜） */
    val trtcLiveLineIDs = setOf("BR", "R", "G", "O", "BL", "Y")

    /** 站碼是否在北捷 API 涵蓋的路線上 */
    fun isTRTCLive(station: MetroStation, system: MetroSystem): Boolean =
        system.id == trtcSystemID && system.lines.any { line -> line.id in trtcLiveLineIDs && line.branches.any { station.id in it } }

    private fun List<MetroArrival>.sortedByArrival(): List<MetroArrival> {
        val now = Instant.now()
        return sortedBy { it.secondsUntilArrival(now) ?: Double.POSITIVE_INFINITY }
    }

    /**
     * 同一目的地以即時資料為準；時刻表補上即時資料沒有的目的地。依分鐘數排序。
     * 有分車種的時刻表（機場捷運）例外：時刻表有車種與開車時間，以時刻表為準。
     */
    fun merge(live: List<MetroArrival>, scheduled: List<MetroArrival>): List<MetroArrival> {
        fun key(name: String) = name.trim().removeSuffix("站")
        val typed = scheduled.filter { it.trainType != null }
        val seen = typed.mapTo(HashSet()) { key(it.destination) }
        val result = ArrayList(typed)
        live.filterTo(result) { seen.add(key(it.destination)) }
        scheduled.filterTo(result) { it.trainType == null && seen.add(key(it.destination)) }
        return result.sortedByArrival()
    }

    private fun stationFilter(codes: List<MetroStation>): Map<String, String> =
        mapOf("\$filter" to codes.joinToString(" or ") { "StationID eq ${TDXClient.literal(it.code)}" })

    private suspend fun timetableBoard(station: MetroStation, system: MetroSystem, now: Instant): List<MetroArrival> {
        val raw = ArrayList<TDXMetroRaw.StationTimeTable>()
        var firstError: Exception? = null
        for ((op, codes) in system.stationsNamed(station.name).groupBy { it.tdxOperator }.toSortedMap()) {
            try {
                raw += TDXClient.shared.get<List<TDXMetroRaw.StationTimeTable>>("basic/v2/Rail/Metro/StationTimeTable/$op", stationFilter(codes))
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                firstError = firstError ?: e
            }
        }
        if (raw.isEmpty()) firstError?.let { throw it }
        return nextDepartures(raw, now)
    }

    /** 營運日從凌晨 4 點起算（00:30 的末班車算前一天） */
    const val serviceDayStartHour = 4

    /** 依車站時刻表算每個目的地下一班車還有幾分鐘（今天已收班的目的地不列出）。 */
    fun nextDepartures(raw: List<TDXMetroRaw.StationTimeTable>, now: Instant): List<MetroArrival> {
        val local = now.atZone(Fmt.taipeiZone)
        var nowMinutes = local.hour * 60 + local.minute
        // 1 = 星期日 … 7 = 星期六
        var weekday = local.dayOfWeek.value % 7 + 1
        if (local.hour < serviceDayStartHour) {
            nowMinutes += 24 * 60
            weekday = if (weekday == 1) 7 else weekday - 1
        }
        // 開車時間 = 現在這一分鐘 + 相差分鐘數
        val minuteStart = now.truncatedTo(ChronoUnit.MINUTES)

        val best = LinkedHashMap<String, MetroArrival>()
        for (table in raw) {
            if (table.ServiceDay?.runs(weekday) == false) continue
            val dest = table.DestinationStationName?.zh
            if (dest.isNullOrEmpty()) continue
            // 每個車種各取下一班（沒有分車種的路線只會有一組）
            val nextByType = HashMap<Int, Int>()
            for (t in table.Timetables ?: emptyList()) {
                val m = minutesOfDay(t.DepartureTime ?: t.ArrivalTime) ?: continue
                if (m >= nowMinutes) nextByType.merge(t.TrainType?.int ?: 0, m) { a, b -> min(a, b) }
            }
            for ((type, next) in nextByType) {
                val wait = next - nowMinutes
                val arrival = MetroArrival(
                    lineID = table.LineID ?: "", destination = dest, minutes = wait, isLive = false,
                    trainType = MetroTrainType.of(type), departure = minuteStart.adding(wait * 60),
                )
                if ((best[arrival.id]?.minutes ?: Int.MAX_VALUE) > wait) best[arrival.id] = arrival
            }
        }
        return best.values.sortedBy { it.minutes ?: 999 }
    }

    /** 「HH:mm」→ 營運日內的分鐘數（凌晨 4 點前算到前一天的 24 點之後） */
    fun minutesOfDay(text: String?): Int? =
        text?.let { Fmt.minutesOfDay(it) }?.let { if (it < serviceDayStartHour * 60) it + 24 * 60 else it }

    /**
     * 進站動態；轉乘站跨營運單位時分別查詢後合併。
     * 北捷 API 涵蓋的路線（北捷各線與環狀線）用列車到站資訊，其他路線（機捷、輕軌、三鶯線）照舊用 TDX。
     */
    suspend fun liveBoard(station: MetroStation, system: MetroSystem): List<MetroArrival> {
        val trtc = usesTRTCAPI(station, system)
        val result = ArrayList<MetroArrival>()
        var firstError: Exception? = null
        if (trtc) {
            try {
                result += supervisorScope {
                    // 擁擠度抓不到不影響進站動態
                    val crowding = async { attempt { TRTCClient.shared.crowdingInfo() } }
                    val snapshot = TRTCClient.shared.trackInfo()
                    val arrivals = trtcArrivals(snapshot.tracks, station, system, snapshot.fetchedAt)
                    crowding.await()?.let { attachCrowding(arrivals, it, station, system) } ?: arrivals
                }
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                firstError = e
            }
        }
        // 沒有 TDX 金鑰時，北捷 API 涵蓋不到的營運單位就略過（有北捷資料時不算錯誤）
        if (!trtc || TDXCredentialsStore.hasCredentials) {
            val codes = system.stationsNamed(station.name).filter { !trtc || !isTRTCLive(it, system) }
            for ((op, stations) in codes.groupBy { it.tdxOperator }.toSortedMap()) {
                try {
                    val raw: List<TDXMetroRaw.LiveBoard> = TDXClient.shared.get("basic/v2/Rail/Metro/LiveBoard/$op", stationFilter(stations))
                    raw.mapTo(result) {
                        MetroArrival(it.LineID ?: it.LineNo ?: "", it.DestinationStationName?.zh ?: it.TripHeadSign ?: "", it.EstimateTime)
                    }
                } catch (e: CancellationException) {
                    throw e
                } catch (e: Exception) {
                    firstError = firstError ?: e
                }
            }
        }
        if (result.isEmpty()) firstError?.let { throw it }
        return dedupeLive(result).sortedByArrival()
    }

    /** 同一路線、同一目的地只留最快的一班（北捷 API 與 TDX 都有資料時會重複） */
    fun dedupeLive(arrivals: List<MetroArrival>): List<MetroArrival> {
        val now = Instant.now()
        val best = LinkedHashMap<String, MetroArrival>()
        for (a in arrivals) {
            val key = "${a.lineID}|${normalizedStationName(a.destination)}"
            val b = best[key]
            if (b == null || a.isSooner(b, now)) best[key] = a
        }
        return best.values.toList()
    }

    // MARK: - 北捷 API 旅程時間

    /**
     * 北捷 API 的兩站旅程時間（分鐘）。轉乘站有多個站碼時，用第一個在北捷車站清單裡的站碼；
     * 起訖站不在北捷路網（例如機捷、輕軌）時回傳 null。
     */
    suspend fun trtcTravelMinutes(from: MetroStation, to: MetroStation, system: MetroSystem): Int? {
        if (!TRTCClient.shared.isConfigured || system.id != trtcSystemID) return null
        val list = TRTCClient.shared.stationList().mapNotNullTo(HashSet()) { it.SCODE }
        val a = system.stationsNamed(from.name).firstOrNull { it.code in list } ?: return null
        val b = system.stationsNamed(to.name).firstOrNull { it.code in list } ?: return null
        val route = TRTCClient.shared.route(a.code, b.code) ?: return null
        val walk = walkMinutes(from, a, b, to, system) ?: return null
        return route.Time?.int?.takeIf { it > 0 }?.let { it + walk }
    }

    // MARK: - 北捷 API 列車到站

    /** 「松山機場站」「臺北車站」→ 與內建路網比對用的站名（去掉結尾的「站」、臺→台） */
    fun normalizedStationName(name: String): String =
        name.trim().replace('臺', '台').let { if (it.endsWith("站") && it.length > 2) it.dropLast(1) else it }

    /**
     * 北捷列車到站資訊中、這一站的列車。北捷資料沒有路線代碼，以「同時經過本站與目的地站」的路線推斷。
     * 忠孝復興往南港展覽館板南線、文湖線都有：文湖線（無人駕駛）沒有車次號，有車次號的歸其他路線。
     * @param fetchedAt 收到資料的時間；資料時間（NowDateTime）與它相差不大時，以資料時間加倒數秒數算進站時刻。
     */
    fun trtcArrivals(
        tracks: List<TRTCRaw.Track>, station: MetroStation, system: MetroSystem, fetchedAt: Instant = Instant.now(),
    ): List<MetroArrival> {
        val here = normalizedStationName(station.name)
        val lines = system.linesServing(station).filter { it.id in trtcLiveLineIDs }
        // 路線 → 停靠站名
        val stopNames = lines.associateWith { line ->
            line.branches.flatten().mapNotNullTo(HashSet()) { id -> system.station(id)?.let { normalizedStationName(it.name) } }
        }
        // 每個目的地已分配過的路線
        val used = HashMap<String, MutableSet<String>>()
        return tracks.mapNotNull { t ->
            if (t.StationName == null || normalizedStationName(t.StationName) != here) return@mapNotNull null
            val dest = t.DestinationName?.trim()
            if (dest.isNullOrEmpty()) return@mapNotNull null
            val target = normalizedStationName(dest)
            val taken = used.getOrPut(target) { HashSet() }
            val number = t.TrainNumber?.trim()?.ifEmpty { null }
            val candidates = lines.filter { target in stopNames.getValue(it) }
            val line = if (candidates.size > 1) {
                val preferred = candidates.filter { (it.id == wenhuLineID) != (number != null) }
                preferred.firstOrNull { it.id !in taken } ?: candidates.firstOrNull { it.id !in taken }
                    ?: preferred.firstOrNull() ?: candidates.first()
            } else {
                candidates.firstOrNull()
            }
            line?.let { taken += it.id }
            val seconds = countdownSeconds(t.CountDown)
            MetroArrival(
                lineID = line?.id ?: "",
                destination = system.stations.firstOrNull { normalizedStationName(it.name) == target }?.name ?: dest,
                minutes = seconds?.let { (it + 30) / 60 },
                arrival = seconds?.let { countdownStart(t.NowDateTime, fetchedAt).adding(it) },
                trainNumber = number,
            )
        }
    }

    const val wenhuLineID = "BR"

    // MARK: - 車廂擁擠度

    /** 文湖線每站平均行駛＋停站秒數（由北捷擁擠度資料中同一班車相鄰兩站的記錄時間算出，中位數約 104 秒） */
    const val wenhuSecondsPerStation = 104.0

    /** 推算的進站時刻與北捷到站時刻最多差幾秒才算同一班車 */
    const val wenhuMatchTolerance = 75.0

    /** 最接近的兩班車推算結果至少要差幾秒，否則分不出是哪班車，不顯示 */
    const val wenhuMatchMargin = 30.0

    /** 把擁擠度掛到進站列車上：高運量用車次號對應；文湖線用位置推算。 */
    fun attachCrowding(
        arrivals: List<MetroArrival>, crowding: TRTCRaw.Crowding, station: MetroStation, system: MetroSystem,
    ): List<MetroArrival> = arrivals.map { a ->
        when {
            a.lineID == wenhuLineID -> a.copy(cars = wenhuTrain(a, crowding.wenhu, station, system)?.cars)
            a.trainNumber != null -> a.copy(cars = crowding.byTrainNumber[a.trainNumber])
            else -> a
        }
    }

    /**
     * 文湖線：找出「最近一次記錄的位置＋到本站的行車時間」最接近北捷進站時刻的那班車。
     * 北捷文湖線擁擠度約幾分鐘才更新一次，所以用記錄時間往後推算，而不是看目前位置。
     */
    fun wenhuTrain(arrival: MetroArrival, trains: List<TRTCRaw.WenhuTrain>, station: MetroStation, system: MetroSystem): TRTCRaw.WenhuTrain? {
        fun brNumber(name: String): Int? {
            val key = normalizedStationName(name)
            return system.stations.firstOrNull { it.code.startsWith(wenhuLineID) && normalizedStationName(it.name) == key }
                ?.code?.drop(wenhuLineID.length)?.toIntOrNull()
        }
        val expected = arrival.arrival ?: return null
        val here = brNumber(station.name) ?: return null
        val target = brNumber(arrival.destination) ?: return null
        if (target == here) return null
        val upward = target > here
        val ranked = trains.filter { it.upward == upward }.mapNotNull { t ->
            val stations = if (upward) here - t.stationNumber else t.stationNumber - here
            if (stations < 0) null else t to abs(t.updated.adding(stations * wenhuSecondsPerStation).timeIntervalSince(expected))
        }.sortedBy { it.second }
        val best = ranked.firstOrNull() ?: return null
        if (best.second > wenhuMatchTolerance) return null
        if (ranked.size > 1 && ranked[1].second - best.second < wenhuMatchMargin) return null
        return best.first
    }

    /** 「01:28」→ 88 秒；「列車進站」→ 0；「資料擷取中」等其他文字 → null */
    fun countdownSeconds(text: String?): Int? {
        val value = text?.trim()
        if (value.isNullOrEmpty()) return null
        if ("進站" in value || "到站" in value) return 0
        val parts = value.split(":").map { it.trim().toIntOrNull() }
        if (parts.size != 2) return null
        return (parts[0] ?: return null) * 60 + (parts[1] ?: return null)
    }

    /** 四捨五入到分鐘（排序、10 分鐘內篩選用） */
    fun countdownMinutes(text: String?): Int? = countdownSeconds(text)?.let { (it + 30) / 60 }

    /**
     * 倒數的起點：北捷資料時間（臺北時間）與收到資料的時間相差 2 分鐘內時用資料時間（比較準），
     * 否則（手機時鐘不準、格式看不懂）用收到資料的時間。
     */
    fun countdownStart(nowDateTime: String?, fetchedAt: Instant): Instant =
        TRTCClient.parseTime(nowDateTime)?.takeIf { abs(it.timeIntervalSince(fetchedAt)) <= 120 } ?: fetchedAt
}
