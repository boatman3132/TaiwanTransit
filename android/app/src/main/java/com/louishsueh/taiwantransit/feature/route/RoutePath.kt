package com.louishsueh.taiwantransit.feature.route

import com.louishsueh.taiwantransit.model.GeoPoint
import com.louishsueh.taiwantransit.ui.map.MapPoint
import com.louishsueh.taiwantransit.util.timeIntervalSince
import java.time.Instant
import kotlin.math.PI
import kotlin.math.abs
import kotlin.math.atan2
import kotlin.math.hypot
import kotlin.math.max
import kotlin.math.min

/** 地圖上的一個方框（地圖點） */
class MapBounds(val minX: Double, val minY: Double, val maxX: Double, val maxY: Double) {
    val midX: Double get() = (minX + maxX) / 2
    val midY: Double get() = (minY + maxY) / 2
}

/** 依行駛方向排好的路線（地圖點），可以用「離起點多遠」找位置、方向，也可以把座標投影到路線上。 */
class RoutePath private constructor(
    val points: List<MapPoint>,
    /** 每個點從起點算起的累計長度（地圖點） */
    val cumulative: DoubleArray,
    /** 路線範圍 */
    val bounds: MapBounds,
) {
    /** 這條路線附近，一個地圖點等於多少公尺 */
    val metersPerMapPoint: Double = MapPoint.metersPerPoint(MapPoint(bounds.midX, bounds.midY).geo.lat)
    val total: Double get() = cumulative.last()

    /** 離起點 `s` 落在哪一段（段的起點編號） */
    private fun segment(s: Double): Int {
        var lo = 0
        var hi = cumulative.size - 1
        while (hi - lo > 1) {
            val mid = (lo + hi) / 2
            if (cumulative[mid] <= s) lo = mid else hi = mid
        }
        return lo
    }

    /** 線型上距離起點 `s` 的位置 */
    fun pointAt(s: Double): MapPoint {
        val at = s.coerceIn(0.0, total)
        val lo = segment(at)
        val hi = lo + 1
        val length = cumulative[hi] - cumulative[lo]
        val t = if (length > 0) (at - cumulative[lo]) / length else 0.0
        return MapPoint(points[lo].x + (points[hi].x - points[lo].x) * t, points[lo].y + (points[hi].y - points[lo].y) * t)
    }

    /** 在 `s` 往前走的方向（度；正北 0、順時針），前後各取 `window` 地圖點 */
    fun bearingAt(s: Double, window: Double): Double? {
        val a = pointAt(s - window)
        val b = pointAt(s + window)
        val dx = b.x - a.x
        val dy = b.y - a.y
        if (hypot(dx, dy) <= 0) return null
        // 地圖點的 y 往南增加
        val degrees = atan2(dx, -dy) * 180 / PI
        return if (degrees < 0) degrees + 360 else degrees
    }

    class Projection(val s: Double, val distance: Double)

    /**
     * 把 `p` 投影到路線上：回傳離起點多遠（`s`）與離路線多遠（地圖點）。
     * 路線繞回同一條路（環狀線、去回程重疊）時，在離路線差不多近（`slack` 內）的幾個位置中，挑最接近 `hint` 的那個。
     */
    fun project(p: MapPoint, hint: Double?, slack: Double): Projection {
        val n = points.size - 1
        val along = DoubleArray(n)
        val away = DoubleArray(n)
        var best = Double.POSITIVE_INFINITY
        for (i in 0 until n) {
            val a = points[i]
            val b = points[i + 1]
            val dx = b.x - a.x
            val dy = b.y - a.y
            val len2 = dx * dx + dy * dy
            val t = if (len2 > 0) (((p.x - a.x) * dx + (p.y - a.y) * dy) / len2).coerceIn(0.0, 1.0) else 0.0
            away[i] = hypot(p.x - (a.x + dx * t), p.y - (a.y + dy * t))
            along[i] = cumulative[i] + (cumulative[i + 1] - cumulative[i]) * t
            best = min(best, away[i])
        }
        var chosen = -1
        for (i in 0 until n) {
            if (away[i] > best + slack) continue
            if (chosen < 0 || (if (hint != null) abs(along[i] - hint) < abs(along[chosen] - hint) else away[i] < away[chosen])) chosen = i
        }
        return if (chosen < 0) Projection(0.0, best) else Projection(along[chosen], away[chosen])
    }

    companion object {
        /** 少於兩個有效的點、或長度是 0 時回 null */
        operator fun invoke(path: List<GeoPoint>): RoutePath? = of(path.filter { it.isValid }.map { MapPoint(it) })

        fun of(points: List<MapPoint>): RoutePath? {
            if (points.size < 2) return null
            val cumulative = DoubleArray(points.size)
            var minX = points[0].x
            var maxX = minX
            var minY = points[0].y
            var maxY = minY
            for (i in 1 until points.size) {
                val p = points[i]
                cumulative[i] = cumulative[i - 1] + hypot(p.x - points[i - 1].x, p.y - points[i - 1].y)
                minX = min(minX, p.x)
                maxX = max(maxX, p.x)
                minY = min(minY, p.y)
                maxY = max(maxY, p.y)
            }
            if (cumulative.last() <= 0) return null
            return RoutePath(points, cumulative, MapBounds(minX, minY, maxX, maxY))
        }
    }
}

/** 地圖上的公車：位置與行駛方向。 */
data class BusPin(
    val plate: String,
    val location: GeoPoint,
    /** 行駛方向（度；正北為 0、順時針）；算不出來時為 null */
    val bearing: Double?,
    /** 這筆位置的 GPS 時間 */
    val updatedAt: Instant? = null,
    /** 車機回報的瞬間速度（公里／小時） */
    val speed: Double? = null,
)

/**
 * 讓地圖上的公車沿著路線一直往前開，而不是等到下一筆位置才跳過去。
 *
 * 做法（每台車各自計算，距離都是「沿著路線離起點多遠」）：
 * 1. 每筆位置投影到路線上，用前後兩筆的距離差 ÷ GPS 時間差估出平均速度（和前一次的估計各半平滑）；
 *    第一筆沒有前一筆可比，先用車機回報的瞬間速度。
 * 2. GPS 時間通常比現在早 10～30 秒：「現在實際的位置」＝ 這筆位置 ＋ 速度 × 資料經過的時間。
 * 3. 收到新位置時，把畫面上的車速調成「下次更新時剛好到達那時候應該在的位置」：
 *    畫面上的車跑太前面 → 放慢（最慢停住等，不會倒退）；落後 → 加速追上。差太多才直接移過去。
 * 4. 推算最多只比車機最後回報的位置往前 `maxLead` 公尺，到了就停在那裡等新資料：
 *    塞車、等紅燈、停站上下客時，畫面上的車才不會離實際位置太遠。
 */
class BusMotionModel(
    val path: RoutePath,
    horizon: Double,
) {
    /** 下一筆資料大約多久後來（秒）：用來決定修正的快慢 */
    var horizon: Double = max(horizon, 5.0)

    private class Track(
        /** 最後一筆位置（判斷是不是新資料） */
        val location: GeoPoint,
        val reportedAt: Instant?,
        /** 最後一筆位置投影在路線上的位置與 GPS 時間 */
        val fixS: Double,
        val fixTime: Instant,
        /** 估計的平均速度（地圖點／秒） */
        val speed: Double?,
        /** 畫面上的車：從 t0 時在 s0，以 v 前進，最遠到 cap */
        val s0: Double,
        val t0: Instant,
        val v: Double,
        val cap: Double,
    ) {
        fun displayS(now: Instant): Double = min(s0 + v * max(now.timeIntervalSince(t0), 0.0), max(cap, s0))
    }

    private val tracks = HashMap<String, Track>()
    val isEmpty: Boolean get() = tracks.isEmpty()

    /** 收到一批公車位置。回傳在路線上（由這裡推算位置）的車牌；其他的車照原始位置顯示。 */
    fun update(pins: List<BusPin>, now: Instant): Set<String> {
        val m = path.metersPerMapPoint
        val onRoute = HashSet<String>()
        val seen = HashSet<String>()
        for (pin in pins) {
            seen.add(pin.plate)
            val old = tracks[pin.plate]
            // 同一筆資料（重新整理但車子還沒回報新位置）：照原本的推算繼續走
            if (old != null && old.location == pin.location && old.reportedAt == pin.updatedAt) {
                onRoute.add(pin.plate)
                continue
            }
            val hint = old?.displayS(now)
            val proj = path.project(MapPoint(pin.location), hint, 40 / m)
            if (proj.distance * m > maxOffRoute) {
                tracks.remove(pin.plate)
                continue
            }
            val time = if (pin.updatedAt != null && pin.updatedAt < now) pin.updatedAt else now
            val age = now.timeIntervalSince(time).coerceIn(0.0, maxDataAge)

            // 平均速度：和上一筆比，沒有上一筆時用車機的瞬間速度
            var speed: Double? = null
            if (old != null) {
                val dt = time.timeIntervalSince(old.fixTime)
                speed = if (dt in 2.0..300.0) {
                    val sample = max(proj.s - old.fixS, 0.0) / dt
                    old.speed?.let { 0.5 * it + 0.5 * sample } ?: sample
                } else {
                    old.speed
                }
            } else if (pin.speed != null) {
                speed = min(pin.speed / 3.6, maxInitialSpeed) / m
            }
            val v = min(speed ?: 0.0, maxSpeed / m)
            val fresh = now.timeIntervalSince(time) < maxDataAge
            val lead = maxLead / m
            val truthNow = min(proj.s + (if (fresh) min(v * age, lead) else 0.0), path.total)

            var s0 = truthNow
            var shownSpeed = v
            if (hint != null && truthNow - hint <= snapBehind / m && hint - truthNow <= snapAhead / m) {
                // 下次更新（horizon 秒後）時剛好到達那時候應該在的位置；不倒退，追趕也有上限
                val target = truthNow + v * horizon
                val maxCatchUp = min(max(v * 2, v + 8 / m), 35 / m)
                s0 = hint
                shownSpeed = min(max((target - hint) / horizon, 0.0), maxCatchUp)
            }
            // 沒有新資料時最多推算到「下下次更新後再多 10 秒」；停著的車最多追到最後回報的位置
            val limit = if (fresh) v * (age + horizon * 2 + 10) else 0.0
            tracks[pin.plate] = Track(
                pin.location, pin.updatedAt, proj.s, time, speed, s0, now, shownSpeed, cap = min(proj.s + min(limit, lead), path.total),
            )
            onRoute.add(pin.plate)
        }
        tracks.keys.retainAll(seen)
        return onRoute
    }

    class State(val s: Double, val point: MapPoint, val bearing: Double?)

    /** 某台車現在在畫面上的位置與行駛方向 */
    fun state(plate: String, now: Instant): State? {
        val s = tracks[plate]?.displayS(now) ?: return null
        return State(s, path.pointAt(s), path.bearingAt(s, 20 / path.metersPerMapPoint))
    }

    /** 某台車現在在路線上的位置（離起點多遠，公尺）：測試用 */
    fun distanceAlongRoute(plate: String, now: Instant): Double? = tracks[plate]?.let { it.displayS(now) * path.metersPerMapPoint }

    companion object {
        /** 離路線超過這個距離（公尺）就不沿路線推算，照原始位置顯示（繞駛、資料錯誤） */
        const val maxOffRoute = 80.0

        /** 估計速度上限（公尺／秒，約 108 km/h，國道客運） */
        const val maxSpeed = 30.0

        /** 第一筆用車機瞬間速度時的上限（公尺／秒）：瞬間速度不含停站，不要估太快 */
        const val maxInitialSpeed = 12.0

        /** 畫面上的車落後超過這個距離（公尺）就直接移過去 */
        const val snapBehind = 400.0

        /** 畫面上的車超前超過這個距離（公尺）就直接移回來 */
        const val snapAhead = 150.0

        /** 最多推算到最後回報位置前方多遠（公尺） */
        const val maxLead = 150.0

        /** 資料超過這麼久（秒）就不再往前推算 */
        const val maxDataAge = 180.0
    }
}
