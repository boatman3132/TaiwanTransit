package com.louishsueh.taiwantransit.provider.timetable

import com.louishsueh.taiwantransit.model.ArrivalState
import com.louishsueh.taiwantransit.model.ScheduledArrival
import com.louishsueh.taiwantransit.model.secondsValue
import com.louishsueh.taiwantransit.persistence.AppResources
import com.louishsueh.taiwantransit.util.DISTANT_PAST
import com.louishsueh.taiwantransit.util.Fmt
import com.louishsueh.taiwantransit.util.TransitJson
import com.louishsueh.taiwantransit.util.adding
import com.louishsueh.taiwantransit.util.attempt
import com.louishsueh.taiwantransit.util.timeIntervalSince
import kotlinx.serialization.KSerializer
import kotlinx.serialization.SerialName
import kotlinx.serialization.Serializable
import kotlinx.serialization.SerializationException
import kotlinx.serialization.descriptors.buildClassSerialDescriptor
import kotlinx.serialization.encoding.Decoder
import kotlinx.serialization.encoding.Encoder
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonDecoder
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.int
import java.time.Instant
import java.time.LocalDate
import java.time.ZonedDateTime
import kotlin.math.abs
import kotlin.math.max
import kotlin.math.min

/**
 * 一條雙北公車路線的公告時刻表與各段行車時間（`Shared/Resources/bus_timetable.txt` 的一行）。
 * 檔案由 `tools/bus-timetable/build_bus_timetable.py` 產生，欄位說明也在那裡。
 */
@Serializable
data class BusTimetable(
    /** 各方向的站牌代碼（開放資料的 StopID），第一個是去程、第二個是返程 */
    @SerialName("s") val stops: List<List<Int>>,
    /** 各方向相鄰兩站的行車秒數（傍晚尖峰實測） */
    @SerialName("t") val segments: List<List<Int>>,
    /** 去程終點到返程起點的秒數：多數路線是同一台車接著開返程 */
    @SerialName("g") val turnaround: Int? = null,
    /** 各方向起站的站名 */
    @SerialName("o") val origins: List<String>,
    @SerialName("w") val weekday: Day? = null,
    @SerialName("h") val holiday: Day? = null,
) {
    /** 從同一站、同一方向發車的固定班次 */
    @Serializable
    data class Trips(
        /** 0 去程、1 返程 */
        @SerialName("d") val direction: Int,
        /** 從該方向的第幾站發車（沒寫就是起站） */
        @SerialName("i") val startIndex: Int? = null,
        /** 從中途站發車時，那一站的站名 */
        @SerialName("n") val startName: String? = null,
        /** 1＝只開單程，到終點後不接著開返程 */
        @SerialName("half") val oneWay: Int? = null,
        /** 只在這些星期行駛（0＝星期一…6＝星期日） */
        @SerialName("w") val weekdays: List<Int>? = null,
        /** 從午夜起算的分鐘數；超過 1440 是跨午夜的班次 */
        @SerialName("t") val times: List<Int>,
    )

    /** 班距規則 */
    @Serializable(with = HeadwaySerializer::class)
    data class Headway(val period: Period, val min: Int, val max: Int) {
        sealed interface Period {
            data object Peak : Period
            data object OffPeak : Period
            data object AllDay : Period

            /** 這個時間（從午夜起算的分鐘數）以後 */
            data class After(val minute: Int) : Period
        }

        val text: String get() = if (min == max) "$min 分" else "$min–$max 分"
    }

    /** 班距寫成 ["p", 12, 15]（尖峰）、["o", …]（離峰）、[1260, …]（21:00 以後） */
    object HeadwaySerializer : KSerializer<Headway> {
        override val descriptor = buildClassSerialDescriptor("Headway")

        override fun deserialize(decoder: Decoder): Headway {
            val array = (decoder as JsonDecoder).decodeJsonElement() as? JsonArray
            if (array == null || array.size < 3) throw SerializationException("班距格式不符")
            val first = array[0] as JsonPrimitive
            val period = first.content.toIntOrNull()?.takeIf { !first.isString }?.let { Headway.Period.After(it) }
                ?: when (first.content) {
                    "p" -> Headway.Period.Peak
                    "o" -> Headway.Period.OffPeak
                    else -> Headway.Period.AllDay
                }
            return Headway(period, (array[1] as JsonPrimitive).int, (array[2] as JsonPrimitive).int)
        }

        override fun serialize(encoder: Encoder, value: Headway) = throw SerializationException("只讀不寫")
    }

    @Serializable
    data class Day(
        @SerialName("p") val trips: List<Trips>? = null,
        @SerialName("k") val headways: List<Headway>? = null,
        /** 首末班（分鐘），只有班距路線才有；過午夜的末班是 24:00 之後的分鐘數 */
        @SerialName("f") val first: Int? = null,
        @SerialName("l") val last: Int? = null,
        /** 歷史紀錄歸納出的常態發車時刻 [去程, 返程]，從午夜起算的分鐘數，由早到晚 */
        @SerialName("a") val usual: List<List<Int>>? = null,
    ) {
        /** 公告 `minute` 發車的這班，平常實際幾點開（不會早於公告時間）；歷史紀錄裡沒有相近的就回 null */
        fun usualStart(minute: Int, direction: Int, midnight: Instant): Instant? {
            val nearest = usual?.getOrNull(direction)?.minByOrNull { abs(it - minute) } ?: return null
            if (abs(nearest - minute) * 60.0 > usualTolerance) return null
            return midnight.adding(max(nearest, minute) * 60)
        }

        /** 這個時間適用的班距。只公告尖峰班距、離峰是固定班次的路線，離峰時回 null。 */
        fun headway(minute: Int): Headway? {
            val rules = headways ?: emptyList()
            rules.filter { (it.period as? Headway.Period.After)?.let { p -> p.minute <= minute } ?: false }
                .maxByOrNull { (it.period as Headway.Period.After).minute }
                ?.let { return it }
            val period = if (isPeak(minute)) Headway.Period.Peak else Headway.Period.OffPeak
            return rules.firstOrNull { it.period == period } ?: rules.firstOrNull { it.period == Headway.Period.AllDay }
        }
    }

    // MARK: - 推算

    /**
     * 替「未發車」的站推算下一班車。
     * @param states 這條路線目前每一站的官方到站狀態（StopID → 狀態）
     * @param shown 各方向上次顯示的下一班發車時間；推算完換成這次的
     * @return 推算得出來的站才有值。只處理官方標成未發車、而且前面沒有車要來的站。
     */
    fun predictions(
        states: Map<Int, ArrivalState>, now: Instant, calendar: ServiceCalendar,
        shown: MutableMap<Int, Instant> = HashMap(),
    ): Map<Int, ScheduledArrival> {
        val offsets = segments.map { cumulative(it) }
        val live = livePace(states)
        val result = HashMap<Int, ScheduledArrival>()
        for (d in stops.indices) {
            // 第一個有預估時間的站之前，才是下一班車的範圍
            val firstLive = stops[d].indexOfFirst { states[it]?.secondsValue != null }.let { if (it < 0) stops[d].size else it }
            val waiting = (0 until firstLive).filter { states[stops[d][it]] == notDeparted }
            if (waiting.isEmpty()) {
                shown.remove(d)
                continue
            }
            val started = liveStarts(d, states, offsets, live ?: calendar.pace(now), now)
            val runs = upcomingRuns(d, offsets, live, started, now, calendar).toMutableList()
            val previous = shown[d]
            val first = runs.firstOrNull()
            if (previous != null && first != null && first.basis != ScheduledArrival.Basis.timetable &&
                keepsShown(previous, first.departure, started.maxOrNull(), now)
            ) {
                runs[0] = first.copy(
                    departure = previous,
                    start = first.start.adding(previous.timeIntervalSince(first.departure)),
                )
            }
            val next = runs.firstOrNull()?.departure
            if (next != null) shown[d] = next else shown.remove(d)
            for (i in waiting) {
                val run = runs.firstOrNull { it.startIndex <= i } ?: continue
                val ride = (offsets[d][i] - offsets[d][run.startIndex]) * pace(live, run.start, now, calendar)
                // 起站寫公告的發車時間。已過發車時間但車還沒動：最快也是現在才開
                val arrival = if (i == run.startIndex && run.basis == ScheduledArrival.Basis.timetable) run.departure
                else maxOf(run.start, now).adding(ride)
                result[stops[d][i]] = ScheduledArrival(run.departure, arrival, run.origin, run.basis)
            }
        }
        return result
    }

    /** 開進某個方向的一班車 */
    private data class Run(
        /** 起站發車時間（返程接著去程開的，是去程起站的發車時間） */
        val departure: Instant,
        val origin: String,
        /** 從這個方向的第幾站開始、什麼時候 */
        val startIndex: Int,
        val start: Instant,
        val basis: ScheduledArrival.Basis = ScheduledArrival.Basis.timetable,
    )

    /** 這個方向接下來的班次，依時間先後 */
    private fun upcomingRuns(
        d: Int, offsets: List<DoubleArray>, live: Double?, started: List<Instant>,
        now: Instant, calendar: ServiceCalendar,
    ): List<Run> {
        val todayDate = ServiceCalendar.date(now)
        val today = ServiceCalendar.midnight(todayDate)
        val yesterday = ServiceCalendar.midnight(todayDate.minusDays(1))
        val runs = ArrayList<Run>()
        // 昨天的班表只用來找跨午夜的末幾班
        for (midnight in listOf(yesterday, today)) {
            val day = (if (calendar.isHoliday(midnight)) holiday else weekday) ?: continue
            val weekdayIndex = calendar.weekdayIndex(midnight)
            val trips = (day.trips ?: emptyList()).filter { it.weekdays?.contains(weekdayIndex) ?: true }
            val own = trips.filter { it.direction == d && (it.startIndex ?: 0) < stops[d].size }
            for (t in own) {
                val i = t.startIndex ?: 0
                for (m in t.times) {
                    val time = midnight.adding(m * 60)
                    runs.add(
                        Run(
                            departure = time, origin = t.startName ?: origin(d), startIndex = i,
                            start = if (i == 0) day.usualStart(m, d, midnight) ?: time else time,
                        ),
                    )
                }
            }
            // 返程沒有自己的班表：去程的車到終點後接著開
            if (d == 1 && own.isEmpty()) {
                for (t in trips) {
                    if (t.direction != 0 || t.oneWay == 1) continue
                    val i = min(t.startIndex ?: 0, stops[0].size - 1)
                    val outbound = (offsets[0].lastOrNull() ?: 0.0) - offsets[0][i] + (turnaround ?: 0)
                    for (m in t.times) {
                        val time = midnight.adding(m * 60)
                        runs.add(
                            Run(
                                departure = time, origin = t.startName ?: origin(0), startIndex = 0,
                                start = time.adding(outbound * pace(live, time, now, calendar)),
                                basis = ScheduledArrival.Basis.estimate,
                            ),
                        )
                    }
                }
            }
        }
        runs.sortBy { it.start }
        val lastStart = started.maxOrNull()
        fun isUpcoming(start: Instant): Boolean =
            start >= now.adding(-lateTolerance) && start > (lastStart?.adding(matchTolerance) ?: DISTANT_PAST)
        val upcoming = runs.filter { isUpcoming(it.start) }

        // 有公告班距的路線：固定班次只涵蓋部分時段（例如晚上 9 點以後、離峰），前後兩班隔太久就表示現在是班距時段。
        var midnight = today
        var minute = (now.timeIntervalSince(today) / 60).toInt()
        var day = if (calendar.isHoliday(today)) holiday else weekday
        // 過了午夜、昨天的末班還沒開：還在昨天的班表裡
        val dayBefore = if (calendar.isHoliday(yesterday)) holiday else weekday
        if (dayBefore != null && minute + 1440 <= (dayBefore.last ?: 0)) {
            midnight = yesterday
            minute += 1440
            day = dayBefore
        }
        val hasHeadways = !day?.headways.isNullOrEmpty()
        val next = upcoming.firstOrNull { it.startIndex == 0 && it.basis == ScheduledArrival.Basis.timetable }
        val rule = day?.headway(minute)
        if (hasHeadways) {
            val previous = runs.lastOrNull { it.startIndex == 0 && it.start <= now }
            if (next != null && previous != null) {
                val gap = next.start.timeIntervalSince(previous.start) / 60
                // 公告的班距比固定班次密得多：固定班次只是其中幾班（例如 918 尖峰 6–8 分一班，固定班次隔 34 分）
                if (gap <= fixedGap && (rule == null || gap <= rule.max * 2.0)) return upcoming
            }
        } else if (runs.any { it.basis == ScheduledArrival.Basis.timetable }) {
            return upcoming
        }

        // 首末班公告的是去程起站的時間；返程等去程的車開過來
        val outbound = if (d == 0) 0.0 else (offsets[0].lastOrNull() ?: 0.0) + (turnaround ?: 0)
        fun start(atMinute: Int): Instant {
            val time = midnight.adding(atMinute * 60)
            return time.adding(outbound * pace(live, time, now, calendar))
        }
        day?.first?.let { first ->
            if (d == 0 && now < start(first)) {
                return listOf(Run(departure = start(first), origin = origin(0), startIndex = 0, start = start(first)))
            }
        }
        // 沒有公告時刻：看過去幾天這時候都幾點開
        val usual = usualDates(d, todayDate, calendar)
        nextUsualStart(usual, lastStart, now, followsHeadway = d == 0 && hasHeadways)?.let { found ->
            var time = found
            // 發車不固定的路線，常態時刻會有缺口：比公告班距晚太多就不採用
            if (rule != null && lastStart != null) {
                val expected = nextStart(rule, started, now)
                if (time.timeIntervalSince(expected) > rule.max * 60.0) time = expected
            }
            if (next != null && next.start <= time) return upcoming
            return listOf(Run(time, origin(d), 0, time, ScheduledArrival.Basis.history))
        }

        // 沒有歷史紀錄：用公告班距推算
        if (day == null || rule == null) {
            return if (usual.isEmpty()) upcoming else upcoming.filter { it.basis == ScheduledArrival.Basis.timetable }
        }
        day.first?.let { first ->
            if (now < start(first)) {
                return listOf(Run(start(first), origin(d), 0, start(first), ScheduledArrival.Basis.estimate))
            }
        }
        var estimate = nextStart(rule, started, now)
        if (next != null && next.start <= estimate) return upcoming
        day.last?.let { last ->
            if (estimate > start(last)) {
                // 末班也開走了，今天沒有車了
                if (!isUpcoming(start(last))) return upcoming
                estimate = maxOf(start(last), now)
            }
        }
        return listOf(Run(estimate, origin(d), 0, estimate, ScheduledArrival.Basis.estimate))
    }

    /** 這個方向今天的常態發車時刻，加上過午夜的末幾班 */
    private fun usualDates(d: Int, today: LocalDate, calendar: ServiceCalendar): List<Instant> {
        fun times(date: LocalDate, limit: Int): List<Instant> {
            val midnight = ServiceCalendar.midnight(date)
            val day = if (calendar.isHoliday(midnight)) holiday else weekday
            return (day?.usual?.getOrNull(d) ?: emptyList()).filter { it < limit }.map { midnight.adding(it * 60) }
        }
        return times(today, 1440) + times(today.plusDays(1), 180)
    }

    private fun origin(direction: Int): String = origins.getOrElse(direction) { "" }

    // MARK: 行車時間

    /**
     * 路上每一台車大約幾點從這個方向的起站發車：用它的預估到站時間倒推回去，離起站最近的排最前面。
     * 往下一站看，預估時間變小就是前面另一台車。去程的車開過頭了，就看返程的。
     */
    private fun liveStarts(
        d: Int, states: Map<Int, ArrivalState>, offsets: List<DoubleArray>, pace: Double, now: Instant,
    ): List<Instant> {
        val starts = ArrayList<Instant>()
        var lead = 0.0
        var previous: Int? = null
        for (k in d until stops.size) {
            for ((i, stop) in stops[k].withIndex()) {
                val eta = states[stop]?.secondsValue
                if (eta == null) {
                    if (states[stop] != notDeparted) previous = null
                    continue
                }
                if (previous == null || eta < previous - 20) starts.add(now.adding(eta - (lead + offsets[k][i]) * pace))
                previous = eta
            }
            lead += (offsets[k].lastOrNull() ?: 0.0) + (turnaround ?: 0)
        }
        return starts
    }

    /** 這條路線現在的車速和基準的比值：同一台車在相鄰兩站的預估時間相減，就是這一段現在要開多久。 */
    fun livePace(states: Map<Int, ArrivalState>): Double? {
        var actual = 0.0
        var usual = 0.0
        for ((d, ids) in stops.withIndex()) {
            for (i in segments[d].indices) {
                val a = states[ids[i]]?.secondsValue ?: continue
                val b = states[ids[i + 1]]?.secondsValue ?: continue
                if (a <= 0 || b - a !in 5..1500) continue
                actual += (b - a).toDouble()
                usual += segments[d][i].toDouble()
            }
        }
        if (usual < 300) return null
        return (actual / usual).coerceIn(0.6, 1.6)
    }

    /** 一小時內發車的用現在的車速，更晚的用歷史紀錄裡那個時段的車速 */
    private fun pace(live: Double?, at: Instant, now: Instant, calendar: ServiceCalendar): Double =
        if (live != null && abs(at.timeIntervalSince(now)) <= 3600) live else calendar.pace(at)

    companion object {
        /** 超過發車時間這麼久還沒有車，就當這班已經錯過，改看下一班 */
        const val lateTolerance = 3.0 * 60

        /** 上一班車實際發車時間的推算誤差：比它早（或只晚這麼多）的班次視為已經開走 */
        const val matchTolerance = 2.0 * 60

        /** 兩班固定班次相隔這麼久以內，中間不會再有班距車（分鐘） */
        const val fixedGap = 60

        /** 班距路線早就該發車卻還沒開：當成這麼久之後開 */
        const val overdueDelay = 2.0 * 60

        /** 實際發車和常態時刻（或公告時刻）差這麼多以內，視為同一班 */
        const val usualTolerance = 5.0 * 60

        /**
         * 這次推算的下一班和上次顯示的差這麼多以內，維持上次的時間。
         * 沒有公告時刻的班次是用路上車輛的即時預估推算的，每次更新都會差一兩分，畫面上的發車時間就一直跳。
         */
        const val stickiness = 4.0 * 60

        private val notDeparted = ArrivalState.NotDeparted(null)

        /** 尖峰時段：7–9 時、17–19 時 */
        fun isPeak(minute: Int): Boolean = minute in 420 until 540 || minute in 1020 until 1140

        /**
         * 上次顯示的發車時間 `shown` 還能不能沿用（這次推算是 `new`）：
         * 差不多同一個時間、還沒過發車時間太久，而且路上沒有在那時候開走的車（那班已經開了，要換下一班）。
         */
        fun keepsShown(shown: Instant, new: Instant, lastStart: Instant?, now: Instant): Boolean =
            abs(new.timeIntervalSince(shown)) <= stickiness &&
                now < shown.adding(lateTolerance) &&
                (lastStart == null || lastStart < shown.adding(-matchTolerance))

        /**
         * 依常態發車時刻（由早到晚），下一班幾點開
         * @param followsHeadway 今天的上一班和常態時刻對不上時，改用「上一班＋這時段的常態班距」
         */
        fun nextUsualStart(usual: List<Instant>, lastStart: Instant?, now: Instant, followsHeadway: Boolean): Instant? {
            val after = maxOf(now.adding(-lateTolerance), lastStart?.adding(matchTolerance) ?: DISTANT_PAST)
            var time = usual.firstOrNull { it > after } ?: return null
            if (followsHeadway && lastStart != null && now.timeIntervalSince(lastStart) < 7200 &&
                usual.none { abs(it.timeIntervalSince(lastStart)) <= lateTolerance }
            ) {
                val gaps = usual.zipWithNext()
                    .filter { abs(it.first.timeIntervalSince(lastStart)) <= 25 * 60 }
                    .map { it.second.timeIntervalSince(it.first) }.sorted()
                if (gaps.isNotEmpty()) time = lastStart.adding(median(gaps))
            }
            return maxOf(time, now.adding(overdueDelay))
        }

        /**
         * 沒有歷史紀錄時，班距時段的下一班幾點開：上一班＋班距。班距取「路上幾台車實際隔多久」和公告值的平均，
         * 2026-12-14 傍晚實測比只用公告班距準（±5 分內 78% 比 71%）。
         */
        fun nextStart(rule: Headway, started: List<Instant>, now: Instant): Instant {
            val average = (rule.min + rule.max) / 2.0
            val recent = started.sortedDescending()
            // 路上沒有車，或上一班開走太久、和公告對不上：不知道等了多久，當成等到一半
            val last = recent.firstOrNull()
            if (last == null || now.timeIntervalSince(last) > rule.max * 60.0 * 2) return now.adding(average / 2 * 60)
            // 實際班次通常比公告的平均疏一點
            val usual = average * 1.15
            val gaps = recent.zipWithNext().take(4).map { it.first.timeIntervalSince(it.second) / 60 }.filter { it >= 2 }.sorted()
            var headway = usual
            if (gaps.isNotEmpty()) headway = min(max((median(gaps) + usual) / 2, rule.min.toDouble()), rule.max * 1.5)
            return maxOf(last.adding(headway * 60), now.adding(overdueDelay))
        }

        private fun median(sorted: List<Double>): Double = (sorted[(sorted.size - 1) / 2] + sorted[sorted.size / 2]) / 2

        private fun cumulative(segments: List<Int>): DoubleArray {
            val result = DoubleArray(segments.size + 1)
            segments.forEachIndexed { i, s -> result[i + 1] = result[i] + s }
            return result
        }
    }
}

/** 平日／假日的判斷：週末之外，再加上國定假日與補班日。 */
data class ServiceCalendar(
    /** 平日放假的日期（20261225） */
    val daysOff: Set<Int> = emptySet(),
    /** 週末補班的日期 */
    val workdays: Set<Int> = emptySet(),
    /** 各小時的行車時間是基準的幾倍：[平日 24 個值, 假日 24 個值]，由歷史進出站紀錄算出 */
    val hourlyPace: List<List<Double>> = emptyList(),
) {
    fun isHoliday(date: Instant): Boolean {
        val c = date(date)
        val key = c.year * 10_000 + c.monthValue * 100 + c.dayOfMonth
        if (key in daysOff) return true
        if (key in workdays) return false
        return c.dayOfWeek.value >= 6
    }

    /** 0＝星期一…6＝星期日；平日放假的國定假日當成星期日 */
    fun weekdayIndex(date: Instant): Int {
        val index = date(date).dayOfWeek.value - 1
        return if (index < 5 && isHoliday(date)) 6 else index
    }

    /** 這個時間的行車時間是基準的幾倍（尖峰大於 1、清晨深夜小於 1） */
    fun pace(at: Instant): Double =
        hourlyPace.getOrNull(if (isHoliday(at)) 1 else 0)?.getOrNull(at.atZone(Fmt.taipeiZone).hour) ?: 1.0

    companion object {
        fun date(instant: Instant): LocalDate = instant.atZone(Fmt.taipeiZone).toLocalDate()
        fun midnight(date: LocalDate): Instant = date.atStartOfDay(Fmt.taipeiZone).toInstant()
    }
}

// MARK: - 內建檔

/** 內建的雙北公車時刻表。整個檔案約 1 MB：只記住每條路線在哪一段，用到哪條才解析哪條（小工具的記憶體有限）。 */
class BusTimetableStore(private val data: ByteArray) {
    private val ranges = HashMap<String, IntRange>()
    val calendar: ServiceCalendar

    /** 時刻表擷取日期（2026-12-14） */
    val updatedOn: String

    private val cache = HashMap<String, BusTimetable?>()

    /** 路線 → 各方向上次推算出的下一班發車時間（讓重新整理時的時間不要一直跳） */
    private val shownDepartures = HashMap<String, Map<Int, Instant>>()

    init {
        var daysOff = emptySet<Int>()
        var workdays = emptySet<Int>()
        var pace = emptyList<List<Double>>()
        var date = ""
        var start = 0
        while (start < data.size) {
            var end = start
            var tab = -1
            while (end < data.size && data[end] != newline) {
                if (tab < 0 && data[end] == tabulator) tab = end
                end++
            }
            if (tab >= 0) {
                val key = String(data, start, tab - start, Charsets.UTF_8)
                fun text() = String(data, tab + 1, end - tab - 1, Charsets.UTF_8)
                when (key) {
                    "#date" -> date = text()
                    "#holidays" -> {
                        val items = text().split(" ").filter { it.isNotEmpty() }
                        daysOff = items.filter { it.startsWith("+") }.mapNotNullTo(HashSet()) { it.drop(1).toIntOrNull() }
                        workdays = items.filter { !it.startsWith("+") }.mapNotNullTo(HashSet()) { it.drop(1).toIntOrNull() }
                    }
                    "#pace" -> pace = text().split(";").filter { it.isNotEmpty() }
                        .map { line -> line.split(",").mapNotNull { it.toDoubleOrNull() } }
                    else -> ranges[key] = (tab + 1) until end
                }
            }
            start = end + 1
        }
        calendar = ServiceCalendar(daysOff, workdays, pace)
        updatedOn = date
    }

    /** `uid` 是 TDX 寫法的路線代碼：TPE16111（臺北市）、NWT17360（新北市） */
    fun timetable(uid: String): BusTimetable? = synchronized(cache) {
        if (cache.containsKey(uid)) return@synchronized cache[uid]
        val value = ranges[uid]?.let { r ->
            attempt { TransitJson.decodeFromString<BusTimetable>(String(data, r.first, r.last - r.first + 1, Charsets.UTF_8)) }
        }
        cache[uid] = value
        value
    }

    /** 把官方標成「未發車」的站換成依時刻表推算的班次；推算不出來的維持原樣。 */
    fun fillIn(states: Map<Int, ArrivalState>, uid: String, now: Instant = Instant.now()): Map<Int, ArrivalState> {
        if (!states.containsValue(ArrivalState.NotDeparted(null))) return states
        val timetable = timetable(uid) ?: return states
        val shown = HashMap(synchronized(shownDepartures) { shownDepartures[uid] } ?: emptyMap())
        val predictions = timetable.predictions(states, now, calendar, shown)
        synchronized(shownDepartures) { shownDepartures[uid] = shown }
        val result = HashMap(states)
        for ((stop, scheduled) in predictions) result[stop] = ArrivalState.Scheduled(scheduled)
        return result
    }

    /** 現在的公告班距（「12–15 分」）；沒有公告班距時回 null */
    fun headwayText(uid: String, now: Instant = Instant.now()): String? {
        val timetable = timetable(uid) ?: return null
        val day = (if (calendar.isHoliday(now)) timetable.holiday else timetable.weekday) ?: return null
        val c: ZonedDateTime = now.atZone(Fmt.taipeiZone)
        return day.headway(c.hour * 60 + c.minute)?.text
    }

    companion object {
        private const val newline = '\n'.code.toByte()
        private const val tabulator = '\t'.code.toByte()

        val shared: BusTimetableStore by lazy { BusTimetableStore(AppResources.bytes("bus_timetable.txt") ?: ByteArray(0)) }
    }
}
