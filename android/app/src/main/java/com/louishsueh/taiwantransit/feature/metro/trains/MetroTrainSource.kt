package com.louishsueh.taiwantransit.feature.metro.trains

import com.louishsueh.taiwantransit.provider.metro.MetroLine
import com.louishsueh.taiwantransit.provider.metro.MetroLiveService
import com.louishsueh.taiwantransit.provider.metro.MetroSystem
import com.louishsueh.taiwantransit.provider.metro.TDXMetroRaw
import com.louishsueh.taiwantransit.provider.metro.TRTCRaw
import com.louishsueh.taiwantransit.provider.tdx.TDXClient
import com.louishsueh.taiwantransit.util.Fmt
import com.louishsueh.taiwantransit.util.adding
import com.louishsueh.taiwantransit.util.epochSeconds
import java.time.Instant
import kotlin.math.abs

/** 一條路線的列車：軌道、資料來源，以及把原始資料換成每班車的行程。 */
class MetroTrainLine private constructor(
    val id: String, val line: MetroLine, val system: MetroSystem, val source: Source, val tracks: List<MetroTrack>,
) {
    sealed interface Source {
        /** 北捷 API 的全路網到站倒數（每 15 秒更新） */
        data object live : Source

        /** TDX 逐站時刻表 */
        data class timetable(val operator: String) : Source
    }

    // MARK: 即時：到站倒數 → 每班車的行程

    /** 北捷資料沒有路線代碼：板南線、文湖線都有「忠孝復興往南港展覽館」，有車次號的是板南線 */
    private fun owns(track: TRTCRaw.Track, station: String, destination: String): Boolean {
        if (station != "忠孝復興" || destination != "南港展覽館") return true
        return !track.TrainNumber.isNullOrBlank() == (line.id != MetroLiveService.wenhuLineID)
    }

    fun observations(snapshot: TRTCRaw.TrackSnapshot, now: Instant): List<MetroTrainTracker.Observation> {
        data class Key(val track: Int, val destination: Int, val forward: Boolean)
        val arrivals = LinkedHashMap<Key, ArrayList<MetroLiveSolver.Arrival>>()
        val names = tracks.map { t -> t.names.map { MetroLiveService.normalizedStationName(it) } }
        for (raw in snapshot.tracks) {
            val station = MetroLiveService.normalizedStationName(raw.StationName ?: continue)
            val destination = MetroLiveService.normalizedStationName(raw.DestinationName ?: continue)
            val seconds = MetroLiveService.countdownSeconds(raw.CountDown) ?: continue
            if (!owns(raw, station, destination)) continue
            val number = raw.TrainNumber?.trim()?.ifEmpty { null }
            val time = MetroLiveService.countdownStart(raw.NowDateTime, snapshot.fetchedAt).epochSeconds + seconds
            for (t in tracks.indices) {
                val i = names[t].indexOf(station)
                val d = names[t].indexOf(destination)
                if (i < 0 || d < 0 || i == d) continue
                arrivals.getOrPut(Key(t, d, d > i)) { ArrayList() } += MetroLiveSolver.Arrival(if (d > i) i else names[t].size - 1 - i, time, number)
            }
        }
        val result = ArrayList<MetroTrainTracker.Observation>()
        // 兩個分支共用的路段會各推算出同一班車，只留一班
        val seen = HashSet<String>()
        for ((key, items) in arrivals.entries.sortedBy { it.key.track }) {
            val track = tracks[key.track]
            val order = if (key.forward) (0..key.destination).toList() else (track.codes.size - 1 downTo key.destination).toList()
            val destination = track.names[key.destination]
            for (train in MetroLiveSolver.trains(items, leg(track, order), now.epochSeconds)) {
                if (line.id == "O" && train.number != null) {
                    if (isLuzhouTrain(train.number) != ("蘆洲" in track.names)) continue
                } else if (!seen.add("$destination|${track.codes[order[train.nextIndex]]}")) {
                    continue
                }
                result += MetroTrainTracker.Observation("${track.id}>$destination", train.number, train.plan)
            }
        }
        return result
    }

    // MARK: 時刻表 → 每班車的行程

    /** 時刻表上的一班車 */
    class ScheduledTrain(val group: String, val plan: MetroTrainPlan)

    /** `weekday`：1 = 星期日 … 7 = 星期六 */
    data class ServiceDay(val midnight: Instant, val weekday: Int)

    fun scheduledTrains(raw: List<TDXMetroRaw.StationTimeTable>, now: Instant): List<ScheduledTrain> {
        data class Key(val route: String, val direction: String, val destination: String, val type: Int)
        val day = serviceDay(now)
        val midnight = day.midnight.epochSeconds
        val departures = LinkedHashMap<Key, HashMap<String, HashSet<Int>>>()
        for (table in raw) {
            if (table.LineID != null && table.LineID != line.id) continue
            if (table.ServiceDay?.runs(day.weekday) == false) continue
            val station = table.StationID ?: continue
            val destination = table.DestinationStaionID ?: continue
            for (t in table.Timetables.orEmpty()) {
                val minutes = MetroLiveService.minutesOfDay(t.DepartureTime ?: t.ArrivalTime) ?: continue
                val key = Key(table.RouteID ?: "", table.Direction?.value ?: "", destination, t.TrainType?.int ?: 0)
                departures.getOrPut(key) { HashMap() }.getOrPut(station) { HashSet() } += minutes
            }
        }
        return departures.flatMap { (key, stations) ->
            // 同一個終點有兩個分支時（淡海輕軌往紅樹林），選包含最多車站的那一條
            val track = tracks.filter { key.destination in it.codes }.maxByOrNull { t -> stations.keys.count { it in t.codes } } ?: return@flatMap emptyList()
            val order = order(track, key.destination, stations.keys, key.direction) ?: return@flatMap emptyList()
            val byIndex = HashMap<Int, List<Double>>()
            order.dropLast(1).forEachIndexed { k, i -> stations[track.codes[i]]?.let { minutes -> byIndex[k] = minutes.map { midnight + it * 60.0 } } }
            MetroTimetableSolver.plans(byIndex, order.map { track.stationMeters[it] }).map { ScheduledTrain("${track.id}>${track.names[order.last()]}", it) }
        }
    }

    companion object {
        /** 沒有公開即時資料也沒有逐站時刻表的路線（台中捷運、貓空纜車）回傳 null：不畫列車 */
        fun source(line: MetroLine, trtcConfigured: Boolean): Source? {
            val op = line.tdxOperator
            return when {
                line.id == "MK" || op == "TMRT" -> null
                op == "NTMC" && line.id == "V" -> Source.timetable("NTDLRT")
                op == "NTMC" && line.id == "K" -> Source.timetable("NTALRT")
                trtcConfigured && (op == "TRTC" || op == "NTMC") && line.id in MetroLiveService.trtcLiveLineIDs -> Source.live
                else -> Source.timetable(op)
            }
        }

        operator fun invoke(line: MetroLine, system: MetroSystem, trtcConfigured: Boolean): MetroTrainLine? {
            val source = source(line, trtcConfigured) ?: return null
            // 環狀輕軌的時刻表以籬仔內（C1）為起訖站
            return MetroTrainLine("${system.id}|${line.id}", line, system, source, line.branches.mapNotNull { MetroTrack(line, it, system, loopStart = "C1") })
        }

        /** 中和新蘆線往南勢角的車來自兩個分支：車次號 43x、44x 是蘆洲的車，其他是迴龍的車。 */
        fun isLuzhouTrain(number: String): Boolean = number.startsWith("43") || number.startsWith("44")

        private fun leg(track: MetroTrack, order: List<Int>): MetroLiveSolver.Leg {
            val times = MetroRunTimes.shared
            return MetroLiveSolver.Leg(
                meters = order.map { track.stationMeters[it] },
                runs = order.zipWithNext { a, b -> times.run(track.codes[a], track.codes[b], abs(track.stationMeters[a] - track.stationMeters[b])) },
                dwells = order.map { times.dwell(track.codes[it]) },
            )
        }

        /** 營運日：凌晨 4 點前算前一天 */
        fun serviceDay(now: Instant): ServiceDay {
            val date = now.adding(-MetroLiveService.serviceDayStartHour * 3600).atZone(Fmt.taipeiZone).toLocalDate()
            return ServiceDay(date.atStartOfDay(Fmt.taipeiZone).toInstant(), date.dayOfWeek.value % 7 + 1)
        }

        /** 往 `destination` 的車依序經過軌道上的哪些站 */
        fun order(track: MetroTrack, destination: String, stations: Set<String>, direction: String): List<Int>? {
            val all = track.codes.indices.toList()
            // 環狀線：TDX 方向 0 是站碼遞增，1 是遞減
            if (track.isLoop) return if (direction == "1") all.reversed() else all
            val d = track.codes.indexOf(destination)
            if (d < 0) return null
            val before = track.codes.subList(0, d).count { it in stations }
            val after = track.codes.subList(d + 1, track.codes.size).count { it in stations }
            if (before + after == 0) return null
            return if (before >= after) (0..d).toList() else (track.codes.size - 1 downTo d).toList()
        }

        private val weekdays = listOf("Sunday", "Monday", "Tuesday", "Wednesday", "Thursday", "Friday", "Saturday")

        /** 今天的逐站時刻表。每種營運日各一份，只下載今天這一種（TDX 快取存在手機 7 天）。 */
        suspend fun timetable(lineID: String, operator: String, now: Instant): List<TDXMetroRaw.StationTimeTable> {
            val day = weekdays[serviceDay(now).weekday - 1]
            return TDXClient.shared.get(
                "basic/v2/Rail/Metro/StationTimeTable/$operator",
                mapOf("\$filter" to "LineID eq ${TDXClient.literal(lineID)} and ServiceDay/$day eq true"),
            )
        }
    }
}
