package com.louishsueh.taiwantransit.feature.bike.navigation

import com.louishsueh.taiwantransit.model.GeoPoint
import kotlin.math.PI
import kotlin.math.cos
import kotlin.math.hypot
import kotlin.math.max

/** 一段路怎麼走 */
enum class TravelMode { walk, ride }

/** 導航指示：走到路線上的 `offset`（離這段起點幾公尺）時要做的動作，例如「右轉進入復興南路一段」 */
data class NavStep(val instruction: String, val offset: Double)

/** 一段可以導航的路線：線型、沿路的指示、預估時間。只有純計算，不碰網路與定位。 */
data class NavRoute(
    val mode: TravelMode,
    val points: List<GeoPoint>,
    /** 每個點離起點多遠（沿路線，公尺） */
    val cumulative: List<Double>,
    val steps: List<NavStep>,
    /** 預估時間（秒） */
    val duration: Double,
) {
    /** 一段線型，以及走完這段後要做的動作 */
    class Segment(val instruction: String, val points: List<GeoPoint>)

    val length: Double get() = cumulative.lastOrNull() ?: 0.0

    /** 最後的指示改成 `text`（路線服務只會寫「抵達目的地」，這裡要分清楚是借車站、還車站還是目的地） */
    fun arriving(text: String): NavRoute =
        // 離終點 1 公尺內的指示就是「抵達」
        copy(steps = steps.filter { it.offset < length - 1 } + NavStep(text, length))

    // MARK: 目前走到哪裡

    /** `offset`：沿路線走了多遠（公尺）；`distance`：離路線多遠（公尺） */
    data class Position(val offset: Double, val distance: Double)

    /** 把定位點對應到路線上。`last` 是上一次走到哪裡：路線來回經過同一條路時，優先留在附近，不會忽然跳到後面。 */
    fun position(p: GeoPoint, last: Double? = null): Position? {
        if (points.size < 2) return points.firstOrNull()?.let { Position(0.0, it.distance(p)) }
        val kx = 111_320 * cos(p.lat * PI / 180)
        val ky = 110_540.0
        var best: Position? = null
        var nearby: Position? = null
        for (i in 1 until points.size) {
            val ax = (points[i - 1].lon - p.lon) * kx
            val ay = (points[i - 1].lat - p.lat) * ky
            val dx = (points[i].lon - p.lon) * kx - ax
            val dy = (points[i].lat - p.lat) * ky - ay
            val squared = dx * dx + dy * dy
            val t = if (squared > 0) (-(ax * dx + ay * dy) / squared).coerceIn(0.0, 1.0) else 0.0
            val candidate = Position(cumulative[i - 1] + t * (cumulative[i] - cumulative[i - 1]), hypot(ax + t * dx, ay + t * dy))
            if (candidate.distance < (best?.distance ?: Double.POSITIVE_INFINITY)) best = candidate
            if (last != null && candidate.offset >= last - 50 && candidate.offset <= last + 300 &&
                candidate.distance < (nearby?.distance ?: Double.POSITIVE_INFINITY)
            ) nearby = candidate
        }
        val closest = best ?: return null
        return nearby?.takeIf { it.distance <= max(30.0, closest.distance + 10) } ?: closest
    }

    /** 走到 `offset` 之後的下一個指示（剛經過的、起點的「出發」不算） */
    fun nextStep(after: Double): IndexedValue<NavStep>? {
        val i = steps.indexOfFirst { it.offset > max(after + 3, 1.0) }
        val index = if (i >= 0) i else steps.lastIndex
        return steps.getOrNull(index)?.let { IndexedValue(index, it) }
    }

    fun remainingDistance(from: Double): Double = max(0.0, length - from)

    fun remainingTime(from: Double): Double = if (length > 0) duration * remainingDistance(from) / length else 0.0

    companion object {
        operator fun invoke(mode: TravelMode, segments: List<Segment>, duration: Double): NavRoute {
            val points = ArrayList<GeoPoint>()
            val cumulative = ArrayList<Double>()
            val steps = ArrayList<NavStep>()
            for (segment in segments) {
                for (p in segment.points) {
                    val last = points.lastOrNull()
                    if (last == p) continue
                    cumulative += if (last == null) 0.0 else cumulative.last() + last.distance(p)
                    points += p
                }
                if (segment.instruction.isNotEmpty()) steps += NavStep(segment.instruction, cumulative.lastOrNull() ?: 0.0)
            }
            return NavRoute(mode, points, cumulative, steps, duration)
        }
    }
}
