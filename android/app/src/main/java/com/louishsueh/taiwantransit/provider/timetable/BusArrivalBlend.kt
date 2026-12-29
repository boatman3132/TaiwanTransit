package com.louishsueh.taiwantransit.provider.timetable

import com.louishsueh.taiwantransit.model.ArrivalState
import com.louishsueh.taiwantransit.model.BusRoute
import com.louishsueh.taiwantransit.model.BusSource
import com.louishsueh.taiwantransit.model.BusVehicle
import com.louishsueh.taiwantransit.model.secondsValue
import com.louishsueh.taiwantransit.util.adding
import com.louishsueh.taiwantransit.util.timeIntervalSince
import java.time.Instant
import kotlin.math.abs
import kotlin.math.max
import kotlin.math.min
import kotlin.math.roundToInt

// 混合預估：官方預估和「最近一台還沒到的車，照歷史行車時間還要多久」加權平均，比單看官方準。
//
// 數值用 tools/bus-collector 收集的進出站紀錄校準：2026-12-15、16 定權重，12-22～27 驗證。
// 誤差 1 分鐘內的比例（平日）：1–5 分 61% → 72%，5–15 分 42% → 47%；15 分以上幾乎沒差。

/** 一台車最後回報的進站或離站（公車動態的進出站檔） */
data class BusAtStop(
    /** 站牌代碼（開放資料的 StopID） */
    val stopID: Int,
    /** 進站或離站的時間 */
    val time: Instant,
    /** true＝在站上（`time` 是進站時間）；false＝已離站（`time` 是離站時間） */
    val isAtStop: Boolean,
)

object BusArrivalBlend {
    /** 這麼久沒有新的進出站回報，就不拿這台車推算 */
    const val reportLimit = 20.0 * 60

    /** 平均停站多久。各段行車時間是進站到進站，只知道離站時間時要扣掉 */
    const val dwell = 35.0

    /** 官方預估在這個範圍內才混合：快到了看官方的，太久以後的兩邊都不準 */
    val range = 60..3600

    /** 官方預估幾秒 → 我們推算的占多少（中間的值用內插） */
    private val weights = listOf(180.0 to 0.6, 300.0 to 0.55, 600.0 to 0.5, 1200.0 to 0.5, 1800.0 to 0.45, 3600.0 to 0.35)

    /** 官方預估 `official` 秒、我們推算 `ride` 秒 → 混合後的秒數 */
    fun blend(official: Int, ride: Double): Int {
        val seconds = official.toDouble()
        // 差太多通常不是同一台車（官方還沒算到，或那台車不會開到這站）：照官方的
        if (official !in range || abs(ride - seconds) > 180 + 0.25 * seconds) return official
        var weight = weights[0].second
        for ((a, b) in weights.zipWithNext()) {
            if (seconds > a.first) weight = a.second + (b.second - a.second) * min((seconds - a.first) / (b.first - a.first), 1.0)
        }
        return (seconds + (ride - seconds) * weight).roundToInt()
    }
}

/** 每一站：最近一台還沒到這站的車，照歷史行車時間還要幾秒。同方向前面沒有車的站沒有值。 */
fun BusTimetable.rideTimes(buses: List<BusAtStop>, now: Instant, calendar: ServiceCalendar): Map<Int, Double> {
    val latest = HashMap<Int, BusAtStop>()
    for (bus in buses) {
        if (now.timeIntervalSince(bus.time) >= BusArrivalBlend.reportLimit) continue
        val other = latest[bus.stopID]
        if (other == null || other.time < bus.time) latest[bus.stopID] = bus
    }
    if (latest.isEmpty()) return emptyMap()
    val pace = calendar.pace(now)
    val result = HashMap<Int, Double>()
    for (d in stops.indices) {
        // 最近一台車幾點到（目前看的這一站）
        var arrival: Instant? = null
        stops[d].forEachIndexed { i, stop ->
            if (i > 0) arrival = arrival?.adding(segments[d][i - 1] * pace)
            arrival?.let { result[stop] = max(it.timeIntervalSince(now), 0.0) }
            // 還停在起站的車不知道幾點開，不能推算
            val bus = latest[stop]
            if (bus != null && !(i == 0 && bus.isAtStop)) {
                arrival = if (bus.isAtStop || i == 0) bus.time else bus.time.adding(-BusArrivalBlend.dwell)
            }
        }
    }
    return result
}

/**
 * 路線頁用：把官方預估換成混合預估。沒有時刻表的路線（雙北以外）、沒有進出站時間的車（TDX）、
 * 前面沒有車的站都維持官方的。
 * @param arrivals 站牌 ID → 官方到站狀態
 * @param vehicles 這條路線的公車，`stopID` 要是車機回報的那一站（還沒換掉略過的站）
 */
fun BusTimetableStore.blend(
    arrivals: Map<String, ArrivalState>, vehicles: List<BusVehicle>, route: BusRoute, now: Instant = Instant.now(),
): Map<String, ArrivalState> {
    // TDX 的代碼有縣市前綴（TPE16111），臺北市開放資料沒有
    val prefix = if (route.source == BusSource.tdx) route.providerID.take(3) else ""
    fun number(id: String): Int? = if (id.startsWith(prefix)) id.drop(prefix.length).toIntOrNull() else null
    val buses = vehicles.mapNotNull { bus ->
        val time = bus.stopTime ?: return@mapNotNull null
        val stop = bus.stopID?.let(::number) ?: return@mapNotNull null
        BusAtStop(stop, time, bus.isAtStop)
    }
    if (buses.isEmpty()) return arrivals
    val timetable = timetable(if (prefix.isEmpty()) "TPE${route.providerID}" else route.providerID) ?: return arrivals
    val rides = timetable.rideTimes(buses, now, calendar)
    return arrivals.mapValues { (id, state) ->
        val official = state.secondsValue
        val ride = number(id)?.let { rides[it] }
        if (official == null || ride == null) state else ArrivalState.Seconds(BusArrivalBlend.blend(official, ride))
    }
}
