package com.louishsueh.taiwantransit.feature.route

import com.louishsueh.taiwantransit.model.ARRIVING_THRESHOLD
import com.louishsueh.taiwantransit.model.ArrivalState
import com.louishsueh.taiwantransit.model.BusStop
import com.louishsueh.taiwantransit.model.BusVehicle
import com.louishsueh.taiwantransit.model.scheduledValue
import com.louishsueh.taiwantransit.ui.map.MetroBadgeContent
import com.louishsueh.taiwantransit.util.timeIntervalSince
import java.time.Instant
import kotlin.math.max
import kotlin.math.roundToInt

/**
 * 點選一站後：下一班抵達這站的公車，接著到後面各站還要多久。
 *
 * 官方資料每一站只給「最快到站的那一班」的時間。從點選的站往後看，同一班車的時間會一站比一站久；
 * 遇到前面還有另一班車時，後面的站顯示的就變成那一班，時間會突然變短。這裡把它接回同一班車：
 * - 兩站之間沒有別的車：用兩站官方時間的差（等於官方對這一班的預估）
 * - 中間換成前一班車：那一小段用距離推算，之後繼續用官方時間的差（前一班車開這段路要多久，這一班也差不多）
 */
data class BusTripForecast(
    val originStopID: String,
    /** 這一班的車牌（還沒發車或查不到時為 null） */
    val plate: String?,
    /** 還沒發車，依時刻表推算 */
    val isScheduled: Boolean,
    /** 站牌 ID → 幾秒後到（點選的站與後面各站） */
    val seconds: Map<String, Int>,
    /** 這一班平常不一定會開 */
    val isUnsure: Boolean = false,
) {
    companion object {
        /** 沒有足夠資料時假設的平均速度（公尺／秒，約 16 km/h，含停站） */
        const val defaultSpeed = 4.5

        /** 兩站的官方時間差換算成速度超過這個值（公尺／秒，約 90 km/h），表示不是同一班車 */
        const val maxSpeed = 25.0

        /** 一站的資料：離現在幾秒到站（沒有車時為 null） */
        private fun seconds(state: ArrivalState?, now: Instant): Int? = when (state) {
            is ArrivalState.Seconds -> max(state.value, 0)
            is ArrivalState.Scheduled -> max(state.arrival.arrival.timeIntervalSince(now).toInt(), 0)
            is ArrivalState.NotDeparted -> state.next?.let { if (it > now) it.timeIntervalSince(now).toInt() else null }
            else -> null
        }

        /** `stops` 依行駛順序；`vehicles` 是這個方向上的公車。這一站沒有車會來時回 null */
        fun create(stops: List<BusStop>, originStopID: String, arrivals: Map<String, ArrivalState>, vehicles: List<BusVehicle>, now: Instant = Instant.now()): BusTripForecast? {
            val origin = stops.indexOfFirst { it.id == originStopID }
            if (origin < 0) return null
            val first = seconds(arrivals[originStopID], now) ?: return null
            val isScheduled = arrivals[originStopID] !is ArrivalState.Seconds

            val eta = stops.map { seconds(arrivals[it.id], now) }
            val index = HashMap<String, Int>()
            stops.forEachIndexed { i, s -> index.putIfAbsent(s.id, i) }
            val buses = vehicles.mapNotNull { bus -> bus.stopID?.let { index[it] }?.let { bus to it } }
            // 快到了的車已經列在這一站；還很久才到的話，列在這一站的是剛離開的前一班
            val next = buses.filter { it.second < origin || (it.second == origin && first < 90) }.maxByOrNull { it.second }
            val plate = if (isScheduled) null else next?.first?.plate
            // 剛離開這些站的是前面的另一班車
            val occupied = buses.filter { it.first.plate != next?.first?.plate && it.second >= origin }.mapTo(HashSet()) { it.second }

            fun distance(a: Int, b: Int): Double {
                if (!stops[a].location.isValid || !stops[b].location.isValid) return 400.0
                // 直線距離比實際路線短一點
                return stops[a].location.distance(stops[b].location) * 1.2
            }

            /** 兩站官方時間的差，是同一班車時才有 */
            fun official(a: Int, b: Int): Int? {
                val x = eta[a] ?: return null
                val y = eta[b] ?: return null
                if ((a until b).any { it in occupied }) return null
                val delta = y - x
                if (delta < 0) return if (delta > -20) 0 else null
                return if (distance(a, b) / max(delta, 1) <= maxSpeed || (delta == 0 && distance(a, b) < 300)) delta else null
            }

            // 這條路線目前的平均速度：有官方時間差的路段加起來算
            var metres = 0.0
            var time = 0.0
            for (i in 0 until stops.size - 1) {
                val d = official(i, i + 1) ?: continue
                if (d <= 0) continue
                metres += distance(i, i + 1)
                time += d
            }
            val speed = if (time >= 120) (metres / time).coerceIn(2.0, 20.0) else defaultSpeed

            val result = LinkedHashMap<String, Int>()
            result[originStopID] = first
            var total = first.toDouble()
            var known = origin // 上一個有官方時間的站
            var totalAtKnown = total
            for (i in origin + 1 until stops.size) {
                val delta = official(known, i)
                if (delta != null) total = max(totalAtKnown + delta, total) else total += distance(i - 1, i) / speed
                if (eta[i] != null) {
                    known = i
                    totalAtKnown = total
                }
                result.putIfAbsent(stops[i].id, total.roundToInt())
            }
            return BusTripForecast(originStopID, plate, isScheduled, result, isUnsure = arrivals[originStopID]?.scheduledValue?.isUnsure ?: false)
        }

        /** 「5 分」；不到一分鐘寫「進站中」 */
        fun text(seconds: Int): String = if (seconds < ARRIVING_THRESHOLD) "進站中" else "${seconds / 60} 分"

        /** 地圖上方框裡的兩行字 */
        fun badgeValue(seconds: Int): MetroBadgeContent.Value =
            if (seconds < ARRIVING_THRESHOLD) MetroBadgeContent.Value("進", "站") else MetroBadgeContent.Value("${seconds / 60}", "分")
    }
}
