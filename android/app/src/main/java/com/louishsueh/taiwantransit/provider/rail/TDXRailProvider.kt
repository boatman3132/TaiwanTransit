package com.louishsueh.taiwantransit.provider.rail

import com.louishsueh.taiwantransit.net.TransitError
import com.louishsueh.taiwantransit.provider.tdx.TDXClient
import com.louishsueh.taiwantransit.provider.tdx.TDXRaw
import com.louishsueh.taiwantransit.util.FlexString
import com.louishsueh.taiwantransit.util.Fmt
import com.louishsueh.taiwantransit.util.attempt
import com.louishsueh.taiwantransit.util.nonEmpty
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.async
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.flow
import kotlinx.coroutines.withContext
import kotlinx.serialization.Serializable
import java.time.Instant
import java.util.concurrent.ConcurrentHashMap
import kotlin.math.abs
import kotlin.math.max
import kotlin.math.min
import kotlin.math.roundToInt

@Suppress("PropertyName", "ConstructorParameterNaming")
object TDXRailRaw {
    // 臺鐵 v3
    @Serializable
    class TRAStationList(val Stations: List<TRAStation>? = null)

    @Serializable
    class TRAStation(val StationID: String, val StationName: TDXRaw.Name, val LocationCity: String? = null)

    @Serializable
    class TRATimetableList(val TrainTimetables: List<TRATimetable>? = null)

    @Serializable
    class TRATimetable(val TrainInfo: TRATrainInfo, val StopTimes: List<StopTime>? = null)

    @Serializable
    class TRATrainInfo(
        val TrainNo: String,
        val TrainTypeName: TDXRaw.Name? = null,
        val TrainTypeCode: FlexString? = null,
        val EndingStationName: TDXRaw.Name? = null,
        val WheelChairFlag: Int? = null,
        val BikeFlag: Int? = null,
        val DiningFlag: Int? = null,
        val Note: String? = null,
        val StartingStationName: TDXRaw.Name? = null,
        /** 0 不經山海線、1 山線、2 海線、3 成追線 */
        val TripLine: FlexString? = null,
    )

    @Serializable
    class StopTime(
        val StationID: String? = null,
        val StationName: TDXRaw.Name? = null,
        val ArrivalTime: String? = null,
        val DepartureTime: String? = null,
        val StopSequence: Int? = null,
    )

    @Serializable
    class TRAFareList(val ODFares: List<TRAODFare>? = null)

    @Serializable
    class TRAODFare(val TrainType: FlexString? = null, val Fares: List<Fare>? = null)

    @Serializable
    class Fare(
        val TicketType: FlexString? = null,
        val FareClass: FlexString? = null,
        val CabinClass: FlexString? = null,
        val Price: Int? = null,
    )

    @Serializable
    class TRALiveBoardList(val TrainLiveBoards: List<TRALiveBoard>? = null)

    /** 車站即時到離站（含停靠月台） */
    @Serializable
    class TRAStationLiveBoardList(val StationLiveBoards: List<TRAStationLiveBoard>? = null)

    @Serializable
    class TRAStationLiveBoard(
        val TrainNo: String? = null,
        /** 停靠月台；"00" 代表還沒確定 */
        val Platform: String? = null,
    )

    @Serializable
    class TRALiveBoard(
        val TrainNo: String? = null,
        val DelayTime: Int? = null,
        val StationID: String? = null,
        val StationName: TDXRaw.Name? = null,
        /** 0 進站中、1 在站上、2 已離站 */
        val TrainStationStatus: Int? = null,
    )

    /** 當天全部列車，只取車次與山海線（停靠站等其餘欄位不解析） */
    @Serializable
    class TRATrainLineList(val TrainTimetables: List<TRATrainLineInfo>? = null)

    @Serializable
    class TRATrainLineInfo(val TrainInfo: Info? = null) {
        @Serializable
        class Info(val TrainNo: String? = null, val TripLine: FlexString? = null)
    }

    @Serializable
    class TRAStationTimetableList(val StationTimetables: List<TRAStationTimetable>? = null)

    @Serializable
    class TRAStationTimetable(
        val StationID: String? = null,
        val Direction: Int? = null,
        val TimeTables: List<TRAStationTimetableEntry>? = null,
    )

    @Serializable
    class TRAStationTimetableEntry(
        val TrainNo: String? = null,
        val DestinationStationID: String? = null,
        val DestinationStationName: TDXRaw.Name? = null,
        val TrainTypeCode: FlexString? = null,
        val TrainTypeName: TDXRaw.Name? = null,
        val ArrivalTime: String? = null,
        val DepartureTime: String? = null,
    )

    // 高鐵 v2
    @Serializable
    class THSRTimetable(
        val DailyTrainInfo: THSRTrainInfo,
        val OriginStopTime: StopTime? = null,
        val DestinationStopTime: StopTime? = null,
    )

    @Serializable
    class THSRTrainInfo(val TrainNo: String, val EndingStationName: TDXRaw.Name? = null, val Note: TDXRaw.Name? = null)

    @Serializable
    class THSRODFare(val Fares: List<Fare>? = null)
}

object TDXRailMapper {
    private fun List<TrainTrip>.sortedByDeparture() = sortedBy { minuteOrZero(it.departureTime) }

    fun traTrips(
        list: List<TDXRailRaw.TRATimetable>, from: String, to: String, delays: Map<String, Int>, fares: Map<String, Int>,
    ): List<TrainTrip> = list.mapNotNull { t ->
        val stops = t.StopTimes ?: emptyList()
        val origin = stops.firstOrNull { it.StationID == from } ?: stops.firstOrNull()
        val dest = stops.firstOrNull { it.StationID == to } ?: stops.lastOrNull()
        val dep = origin?.DepartureTime ?: origin?.ArrivalTime ?: return@mapNotNull null
        val arr = dest?.ArrivalTime ?: dest?.DepartureTime ?: return@mapNotNull null
        val info = t.TrainInfo
        val code = info.TrainTypeCode?.value
        TrainTrip(
            trainNo = info.TrainNo,
            typeName = cleanTypeName(info.TrainTypeName?.zh ?: "").ifEmpty { "列車" },
            typeCode = code,
            departureTime = dep.take(5),
            arrivalTime = arr.take(5),
            endingStation = info.EndingStationName?.zh ?: "",
            note = info.Note?.trim()?.ifEmpty { null },
            delayMinutes = delays[info.TrainNo],
            fare = code?.let { fares[it] },
            wheelchair = info.WheelChairFlag == 1,
            bike = info.BikeFlag == 1,
            dining = info.DiningFlag == 1,
            stops = traStops(stops),
            startingStation = info.StartingStationName?.zh,
            tripLine = tripLineName(info.TripLine?.value),
        )
    }.sortedByDeparture()

    /** TDX 停靠站 → 停靠站列表（依停靠順序） */
    fun traStops(raw: List<TDXRailRaw.StopTime>): List<TrainStop> =
        raw.withIndex().sortedBy { it.value.StopSequence ?: it.index }.mapNotNull { (_, s) ->
            val id = s.StationID ?: return@mapNotNull null
            val name = s.StationName?.zh?.nonEmpty() ?: TRANetwork.shared?.station(id)?.name ?: id
            TrainStop(id, name, s.ArrivalTime?.take(5), s.DepartureTime?.take(5))
        }

    fun tripLineName(code: String?): String? = when (code) {
        "1" -> "山線"
        "2" -> "海線"
        "3" -> "成追線"
        else -> null
    }

    /** 月台代碼整理成顯示用：去掉前面的 0（"02" → "2"、"03A" → "3A"）；空白或 "00"（還沒確定）回傳 null */
    fun platformName(raw: String?): String? {
        val text = raw?.trim()
        if (text.isNullOrEmpty()) return null
        val digits = text.takeWhile { it.isDigit() }
        val rest = text.drop(digits.length)
        val number = digits.dropWhile { it == '0' }
        if (number.isEmpty() && rest.isEmpty()) return null
        return (if (number.isEmpty() && digits.isNotEmpty()) "0" else number) + rest
    }

    /** 從全部列車即時位置中找出指定車次 */
    fun livePosition(boards: List<TDXRailRaw.TRALiveBoard>, trainNo: String): TrainLivePosition? {
        val b = boards.firstOrNull { it.TrainNo == trainNo } ?: return null
        val sid = b.StationID ?: return null
        val name = b.StationName?.zh?.nonEmpty() ?: TRANetwork.shared?.station(sid)?.name ?: sid
        return TrainLivePosition(sid, name, b.TrainStationStatus ?: 2, b.DelayTime ?: 0)
    }

    /**
     * 車種名稱只留主要名稱，但保留車型編號：
     * "自強(推拉式自強號且無自行車車廂)" → "自強"、"自強(3000)(EMU3000 型電車)" → "自強3000"、"普悠瑪(普悠瑪)" → "普悠瑪"
     */
    fun cleanTypeName(raw: String): String {
        val text = raw.replace('（', '(').replace('）', ')')
        val open = text.indexOf('(')
        if (open < 0) return text.trim()
        val base = text.substring(0, open).trim()
        // 第一個括號裡是車型編號（例如 3000）就接在名稱後面
        val close = text.indexOf(')', open)
        if (close > 0) {
            val first = text.substring(open + 1, close).trim()
            if (first.length in 1..6 && first.all { it in '0'..'9' || it in 'a'..'z' || it in 'A'..'Z' } && first.any { it.isDigit() }) {
                return base + first
            }
        }
        return base
    }

    /**
     * 車種代碼 → 成人全票票價。
     * 同一車種常有兩筆（西部幹線與繞行東部的另一方向，後者約貴三成），取較低的一般路線票價。
     */
    fun traFareMap(list: List<TDXRailRaw.TRAODFare>): Map<String, Int> {
        val map = LinkedHashMap<String, Int>()
        for (f in list) {
            val type = f.TrainType?.value
            if (type.isNullOrEmpty()) continue
            val fares = f.Fares ?: emptyList()
            val adult = fares.filter { (it.TicketType?.value ?: "1") == "1" && (it.FareClass?.value ?: "1") == "1" }
            val price = adult.ifEmpty { fares }.mapNotNull { it.Price }.minOrNull() ?: continue
            map[type] = min(map[type] ?: Int.MAX_VALUE, price)
        }
        return map
    }

    fun thsrODTrips(list: List<TDXRailRaw.THSRTimetable>): List<TrainTrip> = list.mapNotNull { t ->
        val dep = t.OriginStopTime?.let { it.DepartureTime ?: it.ArrivalTime } ?: return@mapNotNull null
        val arr = t.DestinationStopTime?.let { it.ArrivalTime ?: it.DepartureTime } ?: return@mapNotNull null
        TrainTrip(
            trainNo = t.DailyTrainInfo.TrainNo, typeName = "高鐵", typeCode = null,
            departureTime = dep.take(5), arrivalTime = arr.take(5),
            endingStation = t.DailyTrainInfo.EndingStationName?.zh ?: "",
            note = t.DailyTrainInfo.Note?.zh?.ifEmpty { null },
        )
    }.sortedByDeparture()

    /** 從整天時刻表找出起訖站的班次（起站在訖站之前停靠）。 */
    fun thsrTrips(trains: List<THSRTrain>, from: String, to: String): List<TrainTrip> = trains.mapNotNull { t ->
        val a = t.stops.indexOfFirst { it.stationID == from }
        val b = t.stops.indexOfFirst { it.stationID == to }
        if (a < 0 || b < 0 || a >= b) return@mapNotNull null
        val dep = t.stops[a].time ?: return@mapNotNull null
        val arr = t.stops[b].arrival ?: t.stops[b].departure ?: return@mapNotNull null
        TrainTrip(
            trainNo = t.trainNo, typeName = "高鐵", typeCode = null,
            departureTime = dep.take(5), arrivalTime = arr.take(5), endingStation = t.destinationName, note = t.note,
        )
    }.sortedByDeparture()

    fun thsrFares(list: List<TDXRailRaw.THSRODFare>): List<RailFare> =
        (list.firstOrNull()?.Fares ?: emptyList()).mapNotNull { f ->
            val price = f.Price ?: return@mapNotNull null
            val cabin = if (f.CabinClass?.value == "2") "商務車廂" else "標準車廂"
            val ticket = when (val type = f.TicketType?.value ?: "1") {
                "1" -> "全票"
                "2" -> "來回票"
                "3" -> "敬老票"
                "4" -> "愛心票"
                "5" -> "兒童票"
                else -> "票種 $type"
            }
            val seat = if (f.FareClass?.value == "3") "自由座" else "對號座"
            RailFare("$cabin・$seat・$ticket", price)
        }.distinctBy { it.label }.sortedByDescending { it.price }

    /** 車站時刻表 → 本站開出的班次（終點就是本站的列車不算；同車次只留一筆） */
    fun stationDepartures(list: List<TDXRailRaw.TRAStationTimetable>, stationID: String, delays: Map<String, Int>): List<StationDeparture> {
        val result = LinkedHashMap<String, StationDeparture>()
        for (table in list) {
            if (table.StationID != null && table.StationID != stationID) continue
            for (e in table.TimeTables ?: emptyList()) {
                val no = e.TrainNo?.trim()
                if (no.isNullOrEmpty() || no in result || e.DestinationStationID == stationID) continue
                val time = (e.DepartureTime ?: e.ArrivalTime)?.take(5) ?: continue
                if (Fmt.minutesOfDay(time) == null) continue
                val destID = e.DestinationStationID
                result[no] = StationDeparture(
                    trainNo = no,
                    typeName = cleanTypeName(e.TrainTypeName?.zh ?: "").ifEmpty { "列車" },
                    typeCode = e.TrainTypeCode?.value,
                    departureTime = time,
                    destinationID = destID,
                    destinationName = e.DestinationStationName?.zh?.nonEmpty() ?: destID?.let { TRANetwork.shared?.station(it)?.name } ?: "",
                    direction = table.Direction,
                    delayMinutes = delays[no],
                )
            }
        }
        return TRAStationBoard.sorted(result.values.toList())
    }

    /** 當天全部列車 → 車次：山線／海線／成追線（不經山海線的車次不列） */
    fun tripLineMap(list: List<TDXRailRaw.TRATrainLineInfo>): Map<String, String> {
        val map = HashMap<String, String>()
        for (t in list) {
            val no = t.TrainInfo?.TrainNo?.trim()
            val line = tripLineName(t.TrainInfo?.TripLine?.value)
            if (!no.isNullOrEmpty() && line != null) map[no] = line
        }
        return map
    }

    /** 車站即時到離站 → 車次：停靠月台（還沒確定的不列） */
    fun platformMap(boards: List<TDXRailRaw.TRAStationLiveBoard>): Map<String, String> {
        val map = HashMap<String, String>()
        for (b in boards) {
            val no = b.TrainNo?.trim()
            val platform = platformName(b.Platform)
            if (!no.isNullOrEmpty() && platform != null) map[no] = platform
        }
        return map
    }

    /** 全台列車即時位置 → 車次：誤點分鐘數 */
    fun delayMap(boards: List<TDXRailRaw.TRALiveBoard>): Map<String, Int> {
        val delays = HashMap<String, Int>()
        for (b in boards) delays[b.TrainNo ?: continue] = b.DelayTime ?: continue
        return delays
    }
}

class TDXRailProvider(override val system: RailSystem, private val client: TDXClient = TDXClient.shared) : RailProvider {
    override val isDemo = false

    override suspend fun stations(): List<RailStation> = when (system) {
        RailSystem.tra -> (client.get<TDXRailRaw.TRAStationList>("basic/v3/Rail/TRA/Station").Stations ?: emptyList())
            .map { RailStation(it.StationID, it.StationName.zh, it.LocationCity) }
        // 高鐵 12 站內建（代碼與 TDX 相同），不必呼叫 API
        RailSystem.thsr -> THSRLine.stations.map { RailStation(it.id, it.name) }
    }

    override suspend fun trips(from: RailStation, to: RailStation, date: Instant): List<TrainTrip> {
        // 一天只下載一次整天時刻表（與車站時刻表、班次停靠站共用），任何起訖站都從裡面找，不再逐一呼叫 API
        if (system == RailSystem.thsr) {
            return TDXRailMapper.thsrTrips(THSRTimetableCache.trains(date, TDXTHSRTimetableProvider), from.id, to.id)
        }
        val day = Fmt.apiDate(date)
        val isToday = Fmt.apiDate(Instant.now()) == day
        return coroutineScope {
            val fares = async { attempt { client.get<TDXRailRaw.TRAFareList>(traFarePath(from.id, to.id)) } }
            val delays = async { if (isToday) delays() else emptyMap() }
            val timetable = client.get<TDXRailRaw.TRATimetableList>(traTimetablePath(from.id, to.id, day))
            TDXRailMapper.traTrips(
                timetable.TrainTimetables ?: emptyList(), from.id, to.id,
                delays = delays.await(), fares = TDXRailMapper.traFareMap(fares.await()?.ODFares ?: emptyList()),
            )
        }
    }

    /** 各車次誤點分鐘數；即時位置取不到時是空的（畫面仍顯示時刻表，只是沒有誤點資訊） */
    private suspend fun delays(): Map<String, Int> =
        TDXRailMapper.delayMap(attempt { client.get<TDXRailRaw.TRALiveBoardList>(liveBoardPath) }?.TrainLiveBoards ?: emptyList())

    private suspend fun stationTimetable(station: RailStation): List<TDXRailRaw.TRAStationTimetable> =
        client.get<TDXRailRaw.TRAStationTimetableList>(traStationTimetablePath(station.id)).StationTimetables ?: emptyList()

    override suspend fun stationDepartures(station: RailStation): List<StationDeparture> {
        if (system != RailSystem.tra) return emptyList()
        return coroutineScope {
            val delays = async { delays() }
            val platforms = async { stationPlatforms(station) }
            val lines = async { todayTripLines() }
            build(stationTimetable(station), station, delays.await(), platforms.await(), lines.await())
        }
    }

    /**
     * 分階段：① 車站時刻表（一個請求，先顯示最近幾班）② 即時誤點 ③ 山線／海線（要下載當天全部列車，最慢）。
     * 依序送出，不同時搶 TDX 的請求額度；山線／海線今天已經下載過就從第一步起直接標上
     */
    override fun stationDepartureStages(station: RailStation): Flow<StationDepartureUpdate> = flow {
        if (system != RailSystem.tra) {
            emit(StationDepartureUpdate(StationDepartureUpdate.Stage.complete, emptyList()))
            return@flow
        }
        val raw = stationTimetable(station)
        val cached = TRATripLineCache.shared.cached(Fmt.apiDate(Instant.now()))
        emit(StationDepartureUpdate(StationDepartureUpdate.Stage.timetable, build(raw, station, emptyMap(), emptyMap(), cached)))

        // 本站月台跟誤點一起查
        val (delays, platforms) = coroutineScope {
            val delays = async { delays() }
            val platforms = async { stationPlatforms(station) }
            delays.await() to platforms.await()
        }
        if (cached != null) {
            emit(StationDepartureUpdate(StationDepartureUpdate.Stage.complete, build(raw, station, delays, platforms, cached)))
            return@flow
        }
        emit(StationDepartureUpdate(StationDepartureUpdate.Stage.live, build(raw, station, delays, platforms, null)))
        emit(StationDepartureUpdate(StationDepartureUpdate.Stage.complete, build(raw, station, delays, platforms, todayTripLines())))
    }

    /**
     * 組出本站班次。山線／海線取不到（null）時照樣顯示，只是不標山、海；
     * 從本站到終點不經過山海線區段的車次也不標
     */
    private suspend fun build(
        raw: List<TDXRailRaw.TRAStationTimetable>, station: RailStation,
        delays: Map<String, Int>, platforms: Map<String, String>, lines: Map<String, String>?,
    ): List<StationDeparture> = withContext(Dispatchers.Default) {
        TDXRailMapper.stationDepartures(raw, station.id, delays).map { d ->
            d.copy(
                platform = platforms[d.trainNo],
                tripLine = lines?.let { TRAMountainSeaSection.visibleTripLine(it[d.trainNo], station.id, d.destinationID) },
            )
        }
    }

    /** 本站各車次的停靠月台（車站即時到離站；取不到就沒有月台） */
    private suspend fun stationPlatforms(station: RailStation): Map<String, String> = TDXRailMapper.platformMap(
        attempt { client.get<TDXRailRaw.TRAStationLiveBoardList>("basic/v3/Rail/TRA/StationLiveBoard/Station/${station.id}") }
            ?.StationLiveBoards ?: emptyList(),
    )

    /** 今天各車次的山線／海線（全部列車只取 TrainInfo；伺服器不支援 $select 時改下載完整資料） */
    private suspend fun todayTripLines(): Map<String, String>? = TRATripLineCache.shared.lines(Fmt.apiDate(Instant.now())) {
        val list = attempt { client.get<TDXRailRaw.TRATrainLineList>(traTodayTrainsPath, mapOf("\$select" to "TrainInfo")) }
            ?: attempt { client.get<TDXRailRaw.TRATrainLineList>(traTodayTrainsPath) }
        list?.let { TDXRailMapper.tripLineMap(it.TrainTimetables ?: emptyList()) }
    }

    /**
     * 預先下載某天某起訖站的時刻表與票價（存到手機，之後查詢直接讀取）。
     * 臺鐵：起訖站時刻表＋票價；高鐵：整天時刻表（所有起訖站共用）。
     */
    suspend fun prefetch(from: RailStation, to: RailStation, date: Instant) {
        when (system) {
            RailSystem.tra -> {
                attempt { client.data(traTimetablePath(from.id, to.id, Fmt.apiDate(date)), emptyMap()) }
                attempt { client.data(traFarePath(from.id, to.id), emptyMap()) }
            }
            RailSystem.thsr -> attempt { THSRTimetableCache.trains(date, TDXTHSRTimetableProvider) }
        }
    }

    override suspend fun trainRun(trip: TrainTrip, from: RailStation, to: RailStation, date: Instant): TrainRun {
        val day = Fmt.apiDate(date)
        var stops = trip.stops
        if (system == RailSystem.tra) {
            // 整班車的時刻（含上車站之前、下車站之後的停靠站）；取不到時用查詢結果附帶的停靠站
            fullTRAStops(trip.trainNo, day)?.takeIf { it.size >= stops.size }?.let { stops = it }
        }
        var live: TrainLivePosition? = null
        var platform: String? = null
        if (system == RailSystem.tra && Fmt.apiDate(Instant.now()) == day) {
            // 列車位置與上車站月台一起查（月台只在車站即時到離站資料裡，快到站的列車才有）
            coroutineScope {
                val board = async { attempt { client.get<TDXRailRaw.TRALiveBoardList>(liveBoardPath) } }
                val station = async {
                    attempt {
                        client.get<TDXRailRaw.TRAStationLiveBoardList>(
                            "basic/v3/Rail/TRA/StationLiveBoard/Station/${from.id}",
                            mapOf("\$filter" to "TrainNo eq ${TDXClient.literal(trip.trainNo)}"),
                        )
                    }
                }
                live = board.await()?.let { TDXRailMapper.livePosition(it.TrainLiveBoards ?: emptyList(), trip.trainNo) }
                platform = TDXRailMapper.platformName(
                    station.await()?.StationLiveBoards?.firstOrNull { it.TrainNo == trip.trainNo }?.Platform,
                )
            }
        }
        if (stops.isEmpty()) throw TransitError.NotFound
        return TrainRun(stops, live, platform)
    }

    /**
     * 整班車停靠站：今天用「當日車次」、其他日期用「指定日期時刻表＋車次篩選」，都取不到再用定期時刻表。
     * 同一天同車次會記住結果，避免重複呼叫（TDX 有流量限制）。
     */
    private suspend fun fullTRAStops(trainNo: String, day: String): List<TrainStop>? {
        val cacheKey = "$day#$trainNo"
        stopsCache[cacheKey]?.let { return it }
        val daily = if (Fmt.apiDate(Instant.now()) == day) {
            "basic/v3/Rail/TRA/DailyTrainTimetable/Today/TrainNo/$trainNo" to emptyMap()
        } else {
            "basic/v3/Rail/TRA/DailyTrainTimetable/TrainDate/$day" to
                mapOf("\$filter" to "TrainInfo/TrainNo eq ${TDXClient.literal(trainNo)}")
        }
        for ((path, query) in listOf(daily, "basic/v3/Rail/TRA/GeneralTrainTimetable/TrainNo/$trainNo" to emptyMap())) {
            val raw = attempt { client.get<TDXRailRaw.TRATimetableList>(path, query) }
                ?.TrainTimetables?.firstOrNull { it.TrainInfo.TrainNo == trainNo }?.StopTimes
            if (raw.isNullOrEmpty()) continue
            if (stopsCache.size > 200) stopsCache.clear()
            return TDXRailMapper.traStops(raw).also { stopsCache[cacheKey] = it }
        }
        return null
    }

    override suspend fun fares(from: RailStation, to: RailStation): List<RailFare> = when (system) {
        RailSystem.tra -> TDXRailMapper.traFareMap(client.get<TDXRailRaw.TRAFareList>(traFarePath(from.id, to.id)).ODFares ?: emptyList())
            .map { RailFare("車種 ${it.key}", it.value) }.sortedByDescending { it.price }
        RailSystem.thsr -> TDXRailMapper.thsrFares(client.get("basic/v2/Rail/THSR/ODFare/${from.id}/to/${to.id}"))
    }

    companion object {
        /** 已取得的整班車停靠站（記憶體快取） */
        private val stopsCache = ConcurrentHashMap<String, List<TrainStop>>()

        private const val liveBoardPath = "basic/v3/Rail/TRA/TrainLiveBoard"
        const val traTodayTrainsPath = "basic/v3/Rail/TRA/DailyTrainTimetable/Today"

        fun traTimetablePath(from: String, to: String, day: String) = "basic/v3/Rail/TRA/DailyTrainTimetable/OD/$from/to/$to/$day"
        fun traFarePath(from: String, to: String) = "basic/v3/Rail/TRA/ODFare/$from/to/$to"
        fun traStationTimetablePath(stationID: String) = "basic/v3/Rail/TRA/DailyStationTimetable/Today/Station/$stationID"
    }
}

/** 示範資料：未設定 TDX 金鑰時用來預覽介面（不是真實班次）。 */
class DemoRailProvider(override val system: RailSystem) : RailProvider {
    override val isDemo = true

    /** 臺鐵用內建路網的完整車站（真實車站代碼）；高鐵用內建 12 站。 */
    override suspend fun stations(): List<RailStation> =
        (if (system == RailSystem.tra) TRANetwork.shared?.stations?.map { it.railStation } else null) ?: RailProviders.builtinStations(system)

    /** 兩站間示範距離（公里） */
    fun demoDistanceKm(from: RailStation, to: RailStation): Double {
        if (system == RailSystem.tra) TRANetwork.shared?.estimatedRailKm(from.id, to.id)?.let { return max(3.0, it) }
        val all = RailProviders.builtinStations(system)
        val i = all.indexOfFirst { it.id == from.id }.let { if (it < 0) 0 else it }
        val j = all.indexOfFirst { it.id == to.id }.let { if (it < 0) 1 else it }
        return max(1, abs(j - i)) * 30.0
    }

    override suspend fun trips(from: RailStation, to: RailStation, date: Instant): List<TrainTrip> {
        delay(250)
        return withContext(Dispatchers.Default) {
            val km = demoDistanceKm(from, to)
            (if (system == RailSystem.thsr) thsrTrips(from, to, km) else traTrips(to, km)).sortedBy { minuteOrZero(it.departureTime) }
        }
    }

    /** 與高鐵車站時刻表用同一份示範班表，點班次才查得到同一車次的停靠站 */
    private fun thsrTrips(from: RailStation, to: RailStation, km: Double): List<TrainTrip> = DemoTHSRTimetableProvider.generate().mapNotNull { t ->
        val a = t.stops.indexOfFirst { it.stationID == from.id }
        val b = t.stops.indexOfFirst { it.stationID == to.id }
        if (a < 0 || b < 0 || a >= b) return@mapNotNull null
        TrainTrip(
            trainNo = t.trainNo, typeName = "高鐵", typeCode = null,
            departureTime = t.stops[a].time ?: return@mapNotNull null,
            arrivalTime = t.stops[b].arrival ?: t.stops[b].time ?: return@mapNotNull null,
            endingStation = t.destinationName, note = t.kind.title,
            fare = max(40, (km * 4.5).roundToInt()), wheelchair = true,
        )
    }

    private fun traTrips(to: RailStation, km: Double): List<TrainTrip> {
        val trips = ArrayList<TrainTrip>()
        var no = 100
        for (hour in 6..22) {
            for ((k, t) in traTypes.withIndex()) {
                if ((hour + k) % 2 != 0) continue
                val departure = hour * 60 + (k * 17 + hour * 7) % 60
                val arrival = departure + (km / t.kmh * 60).roundToInt() + 2
                no += 3
                trips += TrainTrip(
                    trainNo = no.toString(), typeName = t.name, typeCode = null,
                    departureTime = Fmt.clock(departure), arrivalTime = Fmt.clock(arrival),
                    endingStation = to.name, delayMinutes = if (no % 5 == 0) 3 else 0,
                    fare = max(15, (km * t.farePerKm).roundToInt()),
                    wheelchair = true, bike = t.name == "區間",
                )
            }
        }
        return trips
    }

    override suspend fun fares(from: RailStation, to: RailStation): List<RailFare> = listOf(RailFare("示範票價", 100))

    /** 示範車站時刻表：往路線兩端各有自強、區間等班次（不是真實班次） */
    override suspend fun stationDepartures(station: RailStation): List<StationDeparture> {
        delay(250)
        if (system != RailSystem.tra) return emptyList()
        val ends = demoDestinations(station)
        val list = ArrayList<StationDeparture>()
        var no = 1100 + (station.id.toIntOrNull() ?: 0) % 37 * 4
        for (hour in 5..23) {
            for ((k, t) in traTypes.withIndex()) {
                if ((hour + k) % 2 != 0) continue
                for ((dir, end) in ends.withIndex()) {
                    no += 2
                    list += StationDeparture(
                        trainNo = no.toString(), typeName = t.name,
                        departureTime = Fmt.clock(hour * 60 + (k * 17 + hour * 7 + dir * 23) % 60),
                        destinationID = end.id, destinationName = end.name,
                        direction = dir, delayMinutes = if (no % 5 == 0) 4 else 0,
                        platform = "${dir + 1}${if (no % 4 == 0) "B" else "A"}",
                    )
                }
            }
        }
        return TRAStationBoard.sorted(list)
    }

    override suspend fun trainRun(trip: TrainTrip, from: RailStation, to: RailStation, date: Instant): TrainRun {
        if (trip.stops.isNotEmpty()) return TrainRun(trip.stops, null)
        return withContext(Dispatchers.Default) {
            var complete = trip
            val dep = Fmt.minutesOfDay(trip.departureTime)
            if (trip.arrivalTime.isEmpty() && dep != null) {
                // 從車站時刻表點進來的示範班次沒有抵達時間：依距離與車種速度推算
                val kmh = traTypes.firstOrNull { it.name in trip.typeName }?.kmh ?: 60.0
                complete = trip.copy(arrivalTime = Fmt.clock(dep + (demoDistanceKm(from, to) / kmh * 60).roundToInt() + 2))
            }
            TrainRun(DemoTrainStops.make(complete, from, to), null)
        }
    }

    /** 臺鐵各車種示範參數：平均時速、每公里票價（約略依臺鐵費率） */
    class TrainType(val name: String, val kmh: Double, val farePerKm: Double)

    companion object {
        val traTypes = listOf(
            TrainType("自強", 80.0, 2.27), TrainType("區間", 45.0, 1.46), TrainType("莒光", 65.0, 1.75), TrainType("區間快", 60.0, 1.46),
        )

        /** 示範班次的終點：本站以外、往南與往北各一個主要車站 */
        fun demoDestinations(station: RailStation): List<RailStation> = listOf(
            if (station.id == "4400") RailStation("4080", "嘉義") else RailStation("4400", "高雄"),
            if (station.id == "0900") RailStation("1000", "臺北") else RailStation("0900", "基隆"),
        )
    }
}
