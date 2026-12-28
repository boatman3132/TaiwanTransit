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
import kotlin.math.pow

/**
 * 一條雙北公車路線的公告時刻表與各段行車時間（`Shared/Resources/bus_timetable.txt` 的一行）。
 * 檔案由 `tools/bus-timetable/build_bus_timetable.py` 產生，欄位說明也在那裡。
 */
@Serializable
data class BusTimetable(
    /** 各方向的站牌代碼（開放資料的 StopID），第一個是去程、第二個是返程 */
    @SerialName("s") val stops: List<List<Int>>,
    /** 各方向相鄰兩站的行車秒數（平日全天的中位數） */
    @SerialName("t") val segments: List<List<Int>>,
    /**
     * 各方向每一段在各時段的行車秒數，每個字元一個秒數（`rideSeconds`）：先是第一個時段的每一段，再來第二個時段…，
     * 平日的時段排完接假日的。空字串＝沒有紀錄。
     */
    @SerialName("r") val rides: List<String>? = null,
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
        /** `times` 裡平常不一定會開的 */
        @SerialName("u") val unsure: List<Int>? = null,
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
        /** 歷史紀錄歸納出、從起站開的常態發車時刻 [去程, 返程]，從午夜起算的分鐘數，由早到晚 */
        @SerialName("a") val usual: List<List<Int>>? = null,
        /** 同上，但固定從中途站發車的 */
        @SerialName("b") val usualMiddle: List<Trips>? = null,
        /** `usual` 裡平常不一定會開的 */
        @SerialName("u") val unsure: List<List<Int>>? = null,
    ) {
        /** 公告 `minute` 從第 `index` 站發車的這班，平常實際幾點開（不會早於公告時間）；歷史紀錄裡沒有相近的就回 null */
        fun usualStart(minute: Int, direction: Int, index: Int, midnight: Instant): Instant? {
            val times = if (index == 0) usual?.getOrNull(direction)
            else usualMiddle?.firstOrNull { it.direction == direction && it.startIndex == index }?.times
            val nearest = times?.minByOrNull { abs(it - minute) } ?: return null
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
        val clock = RideClock(this, calendar, now)
        val result = HashMap<Int, ScheduledArrival>()
        for (d in stops.indices) {
            // 第一個有預估時間的站之前，才是下一班車的範圍
            val firstLive = stops[d].indexOfFirst { states[it]?.secondsValue != null }.let { if (it < 0) stops[d].size else it }
            val waiting = (0 until firstLive).filter { states[stops[d][it]] == notDeparted }
            if (waiting.isEmpty()) {
                shown.remove(d)
                continue
            }
            val started = liveStarts(d, states, clock, now)
            val runs = upcomingRuns(d, clock, started, now, calendar).toMutableList()
            val previous = shown[d]
            val first = runs.firstOrNull()
            if (previous != null && first != null && first.basis != ScheduledArrival.Basis.timetable &&
                keepsShown(previous, first.departure, started.maxOrNull()?.adding(first.start.timeIntervalSince(first.lead)), now)
            ) {
                runs[0] = first.shifted(previous.timeIntervalSince(first.departure))
            }
            val next = runs.firstOrNull()?.departure
            if (next != null) shown[d] = next else shown.remove(d)
            val arrivals = HashMap<Int, List<Instant>>() // 第幾班 → 從它的起站開始，到每一站的時間
            for (i in waiting) {
                val n = runs.indexOfFirst { it.startIndex <= i }
                if (n < 0) continue
                val run = runs[n]
                // 已過發車時間但車還沒動：最快也是現在才開
                val times = arrivals.getOrPut(n) { clock.arrivals(d, run.startIndex, maxOf(run.start, now)) }
                // 起站寫公告的發車時間
                val arrival = if (i == run.startIndex && run.basis == ScheduledArrival.Basis.timetable) run.departure
                else times[i - run.startIndex]
                result[stops[d][i]] = ScheduledArrival(run.departure, arrival, run.origin, run.basis, run.isUnsure)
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
        /** 換算成從這個方向的起站開是幾點：從不同站發車的班次用這個比先後 */
        val lead: Instant,
        val basis: ScheduledArrival.Basis = ScheduledArrival.Basis.timetable,
        /** 平常不一定會開 */
        val isUnsure: Boolean = false,
    ) {
        fun shifted(seconds: Double) =
            copy(departure = departure.adding(seconds), start = start.adding(seconds), lead = lead.adding(seconds))
    }

    /** 從起站開的一班車 */
    private fun run(
        time: Instant, d: Int, basis: ScheduledArrival.Basis = ScheduledArrival.Basis.timetable,
    ) = Run(departure = time, origin = origin(d), startIndex = 0, start = time, lead = time, basis = basis)

    /** 這個方向接下來的班次，依時間先後 */
    private fun upcomingRuns(
        d: Int, clock: RideClock, started: List<Instant>,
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
                    val start = day.usualStart(m, d, i, midnight) ?: time
                    runs.add(
                        Run(
                            departure = time, origin = t.startName ?: origin(d), startIndex = i,
                            start = start, lead = clock.departure(d, start, i, d), isUnsure = t.unsure?.contains(m) ?: false,
                        ),
                    )
                }
            }
            // 返程沒有自己的班表：去程的車到終點後接著開
            if (d == 1 && own.isEmpty()) {
                for (t in trips) {
                    if (t.direction != 0 || t.oneWay == 1) continue
                    val i = min(t.startIndex ?: 0, stops[0].size - 1)
                    for (m in t.times) {
                        val time = midnight.adding(m * 60)
                        val start = clock.returnStart(i, time)
                        runs.add(
                            Run(
                                departure = time, origin = t.startName ?: origin(0), startIndex = 0,
                                start = start, lead = start, basis = ScheduledArrival.Basis.estimate,
                                isUnsure = t.unsure?.contains(m) ?: false,
                            ),
                        )
                    }
                }
            }
        }
        runs.sortBy { it.lead }
        val lastStart = started.maxOrNull()
        val upcoming = runs.filter { isUpcoming(it, lastStart, now) }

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
        fun start(atMinute: Int): Instant {
            val time = midnight.adding(atMinute * 60)
            return if (d == 0) time else clock.returnStart(0, time)
        }
        day?.first?.let { first ->
            if (d == 0 && now < start(first)) {
                return listOf(run(start(first), 0))
            }
        }
        // 沒有公告時刻：看過去幾天這時候都幾點開
        val usual = usualRuns(d, todayDate, clock, calendar)
        nextUsual(usual, lastStart, now, followsHeadway = d == 0 && hasHeadways)?.let { found ->
            var first = found
            // 發車不固定的路線，常態時刻會有缺口：比公告班距晚太多就不採用
            if (rule != null && lastStart != null) {
                val expected = nextStart(rule, started, now)
                if (first.lead.timeIntervalSince(expected) > rule.max * 60.0) {
                    // 時間是用班距算的，不是平常的那一班
                    first = first.shifted(expected.timeIntervalSince(first.lead)).copy(isUnsure = false)
                }
            }
            if (next != null && next.lead <= first.lead) return upcoming
            // 這班從中途站開：前面的站要等更前面發車的那一班
            val result = arrayListOf(first)
            while (result.last().startIndex > 0) {
                val before = usual.filter { it.startIndex < result.last().startIndex }
                result.add(nextUsual(before, lastStart, now, followsHeadway = false) ?: break)
            }
            return result
        }

        // 沒有歷史紀錄：用公告班距推算
        if (day == null || rule == null) {
            return if (usual.isEmpty()) upcoming else upcoming.filter { it.basis == ScheduledArrival.Basis.timetable }
        }
        day.first?.let { first ->
            if (now < start(first)) {
                return listOf(run(start(first), d, ScheduledArrival.Basis.estimate))
            }
        }
        var estimate = nextStart(rule, started, now)
        if (next != null && next.start <= estimate) return upcoming
        day.last?.let { last ->
            if (estimate > start(last)) {
                // 末班也開走了，今天沒有車了
                if (!isUpcoming(run(start(last), d), lastStart, now)) return upcoming
                estimate = maxOf(start(last), now)
            }
        }
        return listOf(run(estimate, d, ScheduledArrival.Basis.estimate))
    }

    /** 還沒開的班次：發車時間沒有過太久，而且排在路上最後一班車後面 */
    private fun isUpcoming(run: Run, lastStart: Instant?, now: Instant): Boolean =
        run.start > now.adding(-lateTolerance) && run.lead > (lastStart?.adding(matchTolerance) ?: DISTANT_PAST)

    /** 這個方向今天的常態發車班次，加上過午夜的末幾班，依先後排 */
    private fun usualRuns(d: Int, today: LocalDate, clock: RideClock, calendar: ServiceCalendar): List<Run> {
        val history = ScheduledArrival.Basis.history
        fun runs(date: LocalDate, limit: Int): List<Run> {
            val midnight = ServiceCalendar.midnight(date)
            val day = (if (calendar.isHoliday(midnight)) holiday else weekday) ?: return emptyList()
            fun group(times: List<Int>, unsure: List<Int>?, i: Int, name: String?) = times.filter { it < limit }.map { m ->
                val time = midnight.adding(m * 60)
                Run(time, name ?: origin(d), i, time, clock.departure(d, time, i, d), history, isUnsure = unsure?.contains(m) ?: false)
            }
            return group(day.usual?.getOrNull(d) ?: emptyList(), day.unsure?.getOrNull(d), 0, null) +
                (day.usualMiddle ?: emptyList()).filter { it.direction == d && (it.startIndex ?: 0) < stops[d].size }
                    .flatMap { group(it.times, it.unsure, it.startIndex ?: 0, it.startName) }
        }
        return (runs(today, 1440) + runs(today.plusDays(1), 180)).sortedBy { it.lead }
    }

    /**
     * 依常態發車班次（由早到晚），下一班是哪一班、幾點開
     * @param followsHeadway 今天的上一班和常態時刻對不上時，改用「上一班＋這時段的常態班距」
     */
    private fun nextUsual(usual: List<Run>, lastStart: Instant?, now: Instant, followsHeadway: Boolean): Run? {
        var run = usual.firstOrNull { isUpcoming(it, lastStart, now) } ?: return null
        if (followsHeadway && lastStart != null) {
            offScheduleStart(usual.map { it.lead }, lastStart, now)?.let {
                // 時間是用班距算的，不是平常的那一班
                run = run.shifted(it.timeIntervalSince(run.lead)).copy(isUnsure = false)
            }
        }
        return run.shifted(max(0.0, now.adding(overdueDelay).timeIntervalSince(run.start)))
    }

    private fun origin(direction: Int): String = origins.getOrElse(direction) { "" }

    // MARK: 行車時間

    /**
     * 路上每一台車大約幾點從這個方向的起站發車：用它的預估到站時間倒推回去，離起站最近的排最前面。
     * 往下一站看，預估時間變小就是前面另一台車。去程的車開過頭了，就看返程的。
     */
    private fun liveStarts(
        d: Int, states: Map<Int, ArrivalState>, clock: RideClock, now: Instant,
    ): List<Instant> {
        val starts = ArrayList<Instant>()
        var previous: Int? = null
        for (k in d until stops.size) {
            for ((i, stop) in stops[k].withIndex()) {
                val eta = states[stop]?.secondsValue
                if (eta == null) {
                    if (states[stop] != notDeparted) previous = null
                    continue
                }
                if (previous == null || eta < previous - 20) starts.add(clock.departure(d, now.adding(eta), i, k))
                previous = eta
            }
        }
        return starts
    }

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
         * 今天的上一班 `lastStart` 和常態時刻 `usual`（由早到晚）對不上時，下一班幾點開：上一班＋這時段的常態班距。
         * 對得上、或上一班開走太久就回 null。
         */
        fun offScheduleStart(usual: List<Instant>, lastStart: Instant, now: Instant): Instant? {
            if (now.timeIntervalSince(lastStart) >= 7200) return null
            if (usual.any { abs(it.timeIntervalSince(lastStart)) <= lateTolerance }) return null
            val gaps = usual.zipWithNext()
                .filter { abs(it.first.timeIntervalSince(lastStart)) <= 25 * 60 }
                .map { it.second.timeIntervalSince(it.first) }.sorted()
            return if (gaps.isEmpty()) null else lastStart.adding(median(gaps))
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

        /** `rides` 的一個字元 → 秒數。5～1500 秒等比例分成 90 級，從 # 開始、跳過反斜線（build_bus_timetable.py 的 encode） */
        fun rideSeconds(code: Char): Double = rideLevels[(code.code - (if (code.code > 92) 36 else 35)).coerceIn(0, 89)]

        private val rideLevels = DoubleArray(90) { 5 * 300.0.pow(it / 89.0) }
    }
}

/**
 * 沿著路線一段一段推算時間：每一段用車子開到那裡時的時段。
 * 不看路上的車現在開多快：拿 2026-12-22～27 的紀錄比，過去同時段的行車時間比較準。
 */
private class RideClock(private val timetable: BusTimetable, private val calendar: ServiceCalendar, now: Instant) {
    private val bandCount = if (calendar.rideBands.size == 24) calendar.rideBands.max() + 1 else 0

    /** 各方向的 `rides`；沒有紀錄或長度不對是空的 */
    private val tables: List<String> = timetable.segments.mapIndexed { d, row ->
        timetable.rides?.getOrNull(d)?.takeIf { it.length == row.size * bandCount * 2 } ?: ""
    }

    /** 前後幾天（1970 年起算的第幾天，臺灣時間）→ 0 平日、1 假日 */
    private val dayKinds: Map<Long, Int> = (-2L..2L).associate {
        dayNumber(now) + it to (if (calendar.isHoliday(now.adding(it * 86_400.0))) 1 else 0)
    }

    /** 臺灣沒有日光節約時間，直接用秒數算比較快 */
    private fun localSeconds(date: Instant): Long = date.epochSecond + 8 * 3600
    private fun dayNumber(date: Instant): Long = localSeconds(date) / 86_400
    private fun hour(date: Instant): Int = (localSeconds(date) % 86_400 / 3600).toInt()
    private fun kind(date: Instant): Int = dayKinds[dayNumber(date)] ?: if (calendar.isHoliday(date)) 1 else 0
    private fun pace(date: Instant): Double = calendar.hourlyPace.getOrNull(kind(date))?.getOrNull(hour(date)) ?: 1.0

    /** 這個時間開第 `i` 段要幾秒 */
    private fun seconds(d: Int, i: Int, at: Instant): Double {
        if (tables[d].isEmpty()) return timetable.segments[d][i] * pace(at)
        val band = kind(at) * bandCount + calendar.rideBands[hour(at)]
        return BusTimetable.rideSeconds(tables[d][band * timetable.segments[d].size + i])
    }

    /** 去程終點到返程起點 */
    private fun turnaround(at: Instant): Double = (timetable.turnaround ?: 0) * pace(at)

    /** `start` 從第 `first` 站開：到那一站和之後每一站的時間 */
    fun arrivals(d: Int, first: Int, start: Instant): List<Instant> {
        var time = start
        val result = arrayListOf(start)
        for (i in first until timetable.segments[d].size) {
            time = time.adding(seconds(d, i, time))
            result.add(time)
        }
        return result
    }

    /** 去程 `start` 從第 `first` 站開的車，接著開返程的時間 */
    fun returnStart(first: Int, start: Instant): Instant {
        val end = arrivals(0, first, start).last()
        return end.adding(turnaround(end))
    }

    /** `time` 到方向 `k` 第 `i` 站的車，大約幾點從方向 `d` 的起站開 */
    fun departure(d: Int, arriving: Instant, i: Int, k: Int): Instant {
        var time = arriving
        for (direction in k downTo d) {
            if (direction < k) time = time.adding(-turnaround(time))
            val count = if (direction == k) i else timetable.segments[direction].size
            for (segment in count - 1 downTo 0) time = time.adding(-seconds(direction, segment, time))
        }
        return time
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
    /** 一天 24 小時各屬於 `BusTimetable.rides` 的第幾個時段 */
    val rideBands: List<Int> = emptyList(),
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

/** 內建的雙北公車時刻表。整個檔案約 2.5 MB：只記住每條路線在哪一段，用到哪條才解析哪條（小工具的記憶體有限）。 */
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
        var bands = emptyList<Int>()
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
                    "#bands" -> bands = text().split(",").mapNotNull { it.toIntOrNull() }
                    else -> ranges[key] = (tab + 1) until end
                }
            }
            start = end + 1
        }
        calendar = ServiceCalendar(daysOff, workdays, pace, bands)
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
