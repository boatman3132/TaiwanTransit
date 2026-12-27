package com.louishsueh.taiwantransit.provider.rail

import com.louishsueh.taiwantransit.model.GeoPoint
import com.louishsueh.taiwantransit.provider.tdx.TDXClient
import com.louishsueh.taiwantransit.provider.tdx.TDXRaw
import com.louishsueh.taiwantransit.util.Fmt
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.serialization.Serializable
import java.time.Instant
import kotlin.math.min

// MARK: - 高鐵路線與車站

data class THSRStation(val id: String, val name: String, val location: GeoPoint)

object THSRLine {
    /** 南下順序（南港 → 左營） */
    val stations: List<THSRStation> = listOf(
        THSRStation("0990", "南港", GeoPoint(25.0533, 121.6072)),
        THSRStation("1000", "台北", GeoPoint(25.0478, 121.5170)),
        THSRStation("1010", "板橋", GeoPoint(25.0141, 121.4637)),
        THSRStation("1020", "桃園", GeoPoint(25.0129, 121.2150)),
        THSRStation("1030", "新竹", GeoPoint(24.8079, 121.0402)),
        THSRStation("1035", "苗栗", GeoPoint(24.6053, 120.8253)),
        THSRStation("1040", "台中", GeoPoint(24.1123, 120.6157)),
        THSRStation("1043", "彰化", GeoPoint(23.8740, 120.5745)),
        THSRStation("1047", "雲林", GeoPoint(23.7364, 120.4163)),
        THSRStation("1050", "嘉義", GeoPoint(23.4593, 120.3237)),
        THSRStation("1060", "台南", GeoPoint(22.9250, 120.2856)),
        THSRStation("1070", "左營", GeoPoint(22.6872, 120.3076)),
    )

    fun index(stationID: String): Int? = stations.indexOfFirst { it.id == stationID }.takeIf { it >= 0 }

    fun name(stationID: String): String = stations.firstOrNull { it.id == stationID }?.name ?: stationID

    /** 兩站之間（含兩端）依行駛方向排列的所有車站 */
    fun segment(a: String, b: String): List<String> {
        val i = index(a) ?: return emptyList()
        val j = index(b) ?: return emptyList()
        val ids = stations.map { it.id }
        return if (i <= j) ids.subList(i, j + 1) else ids.subList(j, i + 1).reversed()
    }

    /** 車種判斷：起訖間每站都停＝站；只停 6 站以內＝直達；其餘＝跳站 */
    fun classify(stopIDs: List<String>): THSRTrainKind {
        if (stopIDs.isEmpty()) return THSRTrainKind.allStop
        if (stopIDs.containsAll(segment(stopIDs.first(), stopIDs.last()))) return THSRTrainKind.allStop
        return if (stopIDs.size <= 6) THSRTrainKind.express else THSRTrainKind.semiExpress
    }

    fun nearest(point: GeoPoint): THSRStation = stations.minBy { it.location.distance(point) }
}

enum class THSRTrainKind(/** 圓章上的字 */ val badge: String, val title: String, val colorHex: String) {
    express("直", "直達車", "#F2545B"),
    semiExpress("跳", "跳站車", "#F06A1D"),
    allStop("站", "每站停靠", "#3949AB"),
}

// MARK: - 班次

data class THSRStopTime(val stationID: String, val arrival: String?, val departure: String?) {
    val stationName: String get() = THSRLine.name(stationID)

    /** 本站時間：有發車時間用發車時間，否則用到站時間（終點站） */
    val time: String? get() = departure ?: arrival
}

data class THSRTrain(
    val trainNo: String,
    /** 0 = 南下（下行），1 = 北上（上行） */
    val direction: Int,
    val stops: List<THSRStopTime>,
    val note: String?,
) {
    val id: String get() = trainNo
    val isSouthbound: Boolean get() = direction == 0
    val originName: String get() = stops.firstOrNull()?.stationName ?: ""
    val destinationName: String get() = stops.lastOrNull()?.stationName ?: ""
    val stopNames: List<String> get() = stops.map { it.stationName }

    /** 某站之後還會停靠的站（不含該站；該站不在停靠站中時回傳全部） */
    fun stopNames(after: String): List<String> = stopNames.drop(stops.indexOfFirst { it.stationID == after } + 1)

    val kind: THSRTrainKind get() = THSRLine.classify(stops.map { it.stationID })

    fun stop(stationID: String): THSRStopTime? = stops.firstOrNull { it.stationID == stationID }

    /** 起訖站間所有車站（含不停靠的），供詳細頁顯示「通過」 */
    val fullSegment: List<String>
        get() = if (stops.isEmpty()) emptyList() else THSRLine.segment(stops.first().stationID, stops.last().stationID)
}

/** 某站時刻表上的一筆 */
data class THSRBoardEntry(
    val train: THSRTrain,
    val time: String,
    /** 本站為終點（只有到站時間） */
    val isTerminating: Boolean,
) {
    val id: String get() = train.trainNo
}

object THSRBoard {
    /** 某站所有班次（兩個方向依時間交錯排列） */
    fun entries(stationID: String, trains: List<THSRTrain>): List<THSRBoardEntry> = trains.mapNotNull { train ->
        val time = train.stop(stationID)?.time ?: return@mapNotNull null
        THSRBoardEntry(train, time.take(5), train.stops.last().stationID == stationID)
    }.sortedWith(compareBy({ minuteOrZero(it.time) }, { it.train.trainNo }))
}

// MARK: - 資料來源

interface THSRTimetableProvider {
    val isDemo: Boolean
    suspend fun trains(date: Instant): List<THSRTrain>
}

object THSRTimetableProviders {
    fun provider(demo: Boolean): THSRTimetableProvider = if (demo) DemoTHSRTimetableProvider else TDXTHSRTimetableProvider
}

@Suppress("PropertyName", "ConstructorParameterNaming")
object TDXTHSRRaw {
    @Serializable
    class DailyTimetable(val DailyTrainInfo: TrainInfo, val StopTimes: List<StopTime>? = null)

    @Serializable
    class TrainInfo(val TrainNo: String, val Direction: Int? = null, val Note: TDXRaw.Name? = null)

    @Serializable
    class StopTime(
        val StopSequence: Int? = null,
        val StationID: String,
        val ArrivalTime: String? = null,
        val DepartureTime: String? = null,
    )
}

object TDXTHSRMapper {
    fun trains(raw: List<TDXTHSRRaw.DailyTimetable>): List<THSRTrain> = raw.mapNotNull { t ->
        val stops = (t.StopTimes ?: emptyList()).sortedBy { it.StopSequence ?: 0 }
            .map { THSRStopTime(it.StationID, it.ArrivalTime?.take(5), it.DepartureTime?.take(5)) }
            .toMutableList()
        if (stops.size < 2) return@mapNotNull null
        // 方向缺值時依起訖站判斷
        val direction = t.DailyTrainInfo.Direction ?: run {
            val a = THSRLine.index(stops.first().stationID)
            val b = THSRLine.index(stops.last().stationID)
            if (a != null && b != null && a >= b) 1 else 0
        }
        // 起站沒有到站時間、終點沒有發車時間
        stops[0] = stops[0].let { it.copy(departure = it.departure ?: it.arrival, arrival = null) }
        stops[stops.lastIndex] = stops.last().let { it.copy(arrival = it.arrival ?: it.departure, departure = null) }
        THSRTrain(t.DailyTrainInfo.TrainNo, direction, stops, t.DailyTrainInfo.Note?.zh?.ifEmpty { null })
    }
}

/** 快取每天的時刻表 */
object THSRTimetableCache {
    private val mutex = Mutex()
    private val cache = HashMap<String, List<THSRTrain>>()

    suspend fun trains(date: Instant, provider: THSRTimetableProvider): List<THSRTrain> {
        val key = "${if (provider.isDemo) "demo" else "tdx"}-${Fmt.apiDate(date)}"
        mutex.withLock { cache[key] }?.let { return it }
        val value = provider.trains(date)
        mutex.withLock { cache[key] = value }
        return value
    }
}

object TDXTHSRTimetableProvider : THSRTimetableProvider {
    override val isDemo = false

    override suspend fun trains(date: Instant): List<THSRTrain> =
        TDXTHSRMapper.trains(TDXClient.shared.get("basic/v2/Rail/THSR/DailyTimetable/TrainDate/${Fmt.apiDate(date)}"))
}

/** 示範班表：依實際站間行駛時間產生（非真實班次，未設定 TDX 金鑰時預覽介面用）。 */
object DemoTHSRTimetableProvider : THSRTimetableProvider {
    override val isDemo = true

    /** 南下相鄰站間行駛分鐘（南港→台北 … 台南→左營） */
    val runMinutes = listOf(7, 7, 13, 11, 11, 11, 10, 9, 10, 15, 12)

    /** 停靠模式（南下方向的車站索引）與車次起始號碼 */
    private class Pattern(val stops: List<Int>, val base: Int)

    private val patterns = listOf(
        Pattern(listOf(0, 1, 2, 6, 11), 100),
        Pattern(listOf(0, 1, 2, 3, 4, 6, 9, 10, 11), 600),
        Pattern((0..11).toList(), 800),
        Pattern(listOf(0, 1, 2, 6, 10, 11), 1200),
        Pattern(listOf(0, 1, 2, 3, 4, 6, 7, 9, 10, 11), 650),
        Pattern((0..6).toList(), 1500),
    )

    override suspend fun trains(date: Instant): List<THSRTrain> = generate()

    fun generate(): List<THSRTrain> {
        val trains = ArrayList<THSRTrain>()
        val counters = HashMap<Int, Int>()
        for (direction in 0..1) {
            var minute = 6 * 60 + if (direction == 0) 15 else 0
            var i = 0
            while (minute <= 22 * 60) {
                make(patterns[i % patterns.size], direction, minute, counters)?.let { trains += it }
                minute += 15
                i += 1
            }
        }
        return trains
    }

    private fun make(pattern: Pattern, direction: Int, startMinute: Int, counters: MutableMap<Int, Int>): THSRTrain? {
        // 北上時反向行駛
        val range = (pattern.stops.first()..pattern.stops.last()).toList()
        val order = if (direction == 0) range else range.reversed()
        val stops = ArrayList<THSRStopTime>()
        var clock = startMinute
        for ((k, idx) in order.withIndex()) {
            if (k > 0) clock += runMinutes[min(order[k - 1], idx)]
            if (idx !in pattern.stops) continue
            val isFirst = stops.isEmpty()
            val isLast = k == order.lastIndex
            val arrival = if (isFirst) null else Fmt.clock(clock)
            val departure = if (isLast) null else Fmt.clock(if (isFirst) clock else clock + 1)
            if (!isFirst && !isLast) clock += 1
            stops += THSRStopTime(THSRLine.stations[idx].id, arrival, departure)
        }
        if (clock >= 24 * 60 || stops.size < 2) return null
        // 車次：南下奇數、北上偶數
        val n = counters[pattern.base] ?: 0
        counters[pattern.base] = n + 1
        val number = pattern.base + n * 2 + if (direction == 0) 1 else 2
        return THSRTrain(number.toString(), direction, stops, null)
    }
}
