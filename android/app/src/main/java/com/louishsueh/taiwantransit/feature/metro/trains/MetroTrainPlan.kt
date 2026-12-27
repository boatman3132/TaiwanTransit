package com.louishsueh.taiwantransit.feature.metro.trains

import com.louishsueh.taiwantransit.persistence.AppResources
import kotlin.math.abs
import kotlin.math.max
import kotlin.math.min
import kotlin.math.sqrt
import kotlinx.serialization.Serializable

/**
 * 一班車接下來的行程：幾點到哪一站、幾點開。時間都是 1970 年起算的秒數，位置是離軌道起點多遠（公尺）。
 *
 * 列車在任何時刻的位置都由行程算出來：站間依實際行車時間「加速 → 等速 → 減速」，到站停著等開車。
 */
data class MetroTrainPlan(val stops: List<Stop>) {
    data class Stop(val meters: Double, val arrive: Double, val depart: Double)

    val start: Double get() = stops.firstOrNull()?.arrive ?: Double.POSITIVE_INFINITY
    val end: Double get() = (stops.lastOrNull()?.arrive ?: Double.NEGATIVE_INFINITY) + terminalHold

    /** 往離起點越來越遠的方向開 */
    val isForward: Boolean get() = (stops.lastOrNull()?.meters ?: 0.0) >= (stops.firstOrNull()?.meters ?: 0.0)

    fun isRunning(t: Double): Boolean = t in start..end

    fun position(t: Double): Double {
        val first = stops.firstOrNull() ?: return 0.0
        if (t <= first.depart) return first.meters
        for (i in 0 until stops.size - 1) {
            val a = stops[i]
            val b = stops[i + 1]
            if (t >= b.depart && i + 1 < stops.size - 1) continue
            if (t <= a.depart) return a.meters
            if (t >= b.arrive) return b.meters
            val distance = b.meters - a.meters
            val progress = travelled(abs(distance), b.arrive - a.depart, t - a.depart)
            return a.meters + (if (distance < 0) -progress else progress)
        }
        return stops.last().meters
    }

    companion object {
        /** 到終點後再停多久才收起來 */
        const val terminalHold = 20.0

        /** 捷運列車的加速度、減速度（公尺／秒²） */
        const val acceleration = 1.0

        /** 用 `duration` 秒走完 `distance` 公尺（起點、終點都停著），過了 `elapsed` 秒走了多遠。 */
        fun travelled(distance: Double, duration: Double, elapsed: Double): Double {
            if (duration <= 0 || distance <= 0) return distance
            val t = elapsed.coerceIn(0.0, duration)
            // 時間太短、照正常加速度趕不到時，用剛好趕得到的加速度
            val a = max(acceleration, 4 * distance / (duration * duration))
            val cruise = (a * duration - sqrt(max(a * a * duration * duration - 4 * a * distance, 0.0))) / 2
            val ramp = cruise / a
            return when {
                t < ramp -> a * t * t / 2
                t > duration - ramp -> distance - a * (duration - t) * (duration - t) / 2
                else -> cruise * ramp / 2 + cruise * (t - ramp)
            }
        }
    }
}

/** 北捷各線與環狀線的站間行駛、停站秒數（官方資料，內建） */
@Serializable
class MetroRunTimes(val runSeconds: Map<String, Double> = emptyMap(), val dwellSeconds: Map<String, Double> = emptyMap()) {
    fun run(from: String, to: String, meters: Double): Double = runSeconds["$from>$to"] ?: runSeconds["$to>$from"] ?: estimatedRun(meters)

    fun dwell(code: String): Double = dwellSeconds[code] ?: defaultDwell

    companion object {
        val shared: MetroRunTimes by lazy { AppResources.json<MetroRunTimes>("metro_run_times.json") ?: MetroRunTimes() }

        const val defaultDwell = 25.0

        /** 沒有官方時間時：最高約時速 50 公里，加上起步、煞車多花的時間 */
        fun estimatedRun(meters: Double): Double = meters / 14 + 14
    }
}

/**
 * 由「每站下一班車幾點到」推算目前路上有哪些車、各在哪裡。
 *
 * 沿行駛方向看各站的到站時刻：同一班車會越後面越晚到；一旦後一站比前一站早到，代表那是前面另一班車，
 * 而且它已經離開前一站、正開往後一站。所以每個轉折就是一班車。
 */
object MetroLiveSolver {
    /** 一站的下一班車；`index`：沿行駛方向的第幾站 */
    data class Arrival(val index: Int, val time: Double, val number: String? = null)

    /** 一個行駛方向上的車站（依行駛順序，最後一站是終點）；`runs`：第 i 站到第 i+1 站的行駛秒數 */
    class Leg(val meters: List<Double>, val runs: List<Double>, val dwells: List<Double>) {
        fun run(from: Int, to: Int): Double {
            var sum = 0.0
            for (i in from until to) sum += runs[i]
            return sum
        }
    }

    /** `nextIndex`：下一個有到站時刻的車站 */
    data class Train(val number: String?, val nextIndex: Int, val plan: MetroTrainPlan)

    /** 起點站的車在開車前多久出現 */
    const val originLead = 40.0

    /** 推算起來還要這麼久才離開上一站：資料對不上，不畫 */
    const val maxHold = 180.0
    const val minDwell = 10.0

    fun trains(arrivals: List<Arrival>, leg: Leg, now: Double): List<Train> {
        class Group(val previous: Int?, val items: ArrayList<Arrival>)
        val last = leg.meters.size - 1
        val groups = ArrayList<Group>()
        for (a in arrivals.filter { it.index in 0 until last }.sortedBy { it.index }) {
            val p = groups.lastOrNull()?.items?.last()
            if (p != null && isSameTrain(p, a, leg)) groups.last().items += a else groups += Group(p?.index, arrayListOf(a))
        }
        return groups.mapNotNull { train(it.items, it.previous, leg, now) }
    }

    private fun isSameTrain(a: Arrival, b: Arrival, leg: Leg): Boolean {
        if (a.number != null && b.number != null && a.number != b.number) return false
        return b.time - a.time >= leg.run(a.index, b.index) * 0.3
    }

    private fun train(items: List<Arrival>, previous: Int?, leg: Leg, now: Double): Train? {
        val first = items.first()
        val final = items.last()
        val stops = java.util.TreeMap<Int, MetroTrainPlan.Stop>()
        for (a in items) stops[a.index] = MetroTrainPlan.Stop(leg.meters[a.index], a.time, a.time + leg.dwells[a.index])
        // 兩個已知的站之間：依站間時間往回推開車時刻；中間沒有資料的站按比例補上
        for ((a, b) in items.zipWithNext()) {
            val isOrigin = previous == null && a == first
            val earliest = a.time + (if (isOrigin) 0.0 else minDwell)
            val inner = a.index + 1 until b.index
            val nominal = leg.run(a.index, b.index) + inner.sumOf { leg.dwells[it] }
            val depart = max(min(max(earliest, b.time - nominal), b.time - nominal * 0.3), a.time)
            stops[a.index] = stops.getValue(a.index).copy(depart = depart)
            val scale = (b.time - depart) / nominal
            var t = depart
            for (i in inner) {
                t += leg.runs[i - 1] * scale
                stops[i] = MetroTrainPlan.Stop(leg.meters[i], t, t + leg.dwells[i] * scale)
                t += leg.dwells[i] * scale
            }
        }
        if (previous != null) {
            // 從下一站往回推：現在在哪一段（最遠到前面那個已經輪到別班車的站）
            var index = first.index
            while (index > previous) {
                val depart = stops.getValue(index).arrive - leg.runs[index - 1]
                index -= 1
                stops[index] = MetroTrainPlan.Stop(leg.meters[index], depart - leg.dwells[index], depart)
                if (depart - leg.dwells[index] <= now) break
            }
            val stop = stops.getValue(index)
            if (stop.depart - now > maxHold) return null
            stops[index] = stop.copy(arrive = min(stop.arrive, now))
        } else {
            // 起點站：開車前才出現
            stops[first.index] = stops.getValue(first.index).copy(arrive = first.time - originLead)
        }
        // 最後一個有資料的站之後，再往前推一站，等下次更新接上
        val next = final.index + 1
        val arrive = stops.getValue(final.index).depart + leg.runs[final.index]
        stops[next] = MetroTrainPlan.Stop(leg.meters[next], arrive, arrive + leg.dwells[next])
        return Train(items.firstNotNullOfOrNull { it.number }, first.index, MetroTrainPlan(stops.values.toList()))
    }
}

/** 沒有即時資料的路線：把「每站幾點開車」串成一班一班的車。 */
object MetroTimetableSolver {
    private class Call(val index: Int, val time: Double)

    /**
     * @param departures 沿行駛方向第幾站 → 開車時刻
     * @param meters 每站位置，最後一站是終點（時刻表沒有終點的時刻）
     */
    fun plans(departures: Map<Int, List<Double>>, meters: List<Double>): List<MetroTrainPlan> {
        val last = meters.size - 1
        var open: List<List<Call>> = emptyList()
        val closed = ArrayList<List<Call>>()
        for (index in departures.keys.filter { it in 0 until last }.sorted()) {
            val times = departures.getValue(index).sorted()
            val trips = ArrayList<List<Call>>()
            var j = 0
            for (trip in open) {
                val previous = trip.last()
                val nominal = MetroRunTimes.estimatedRun(abs(meters[index] - meters[previous.index]))
                // 時刻表只到分鐘：至少要晚一點才可能是同一班車；早於它的是從這站開始的車
                while (j < times.size && times[j] < previous.time + min(nominal * 0.4, 55.0)) {
                    trips += listOf(Call(index, times[j]))
                    j += 1
                }
                if (j < times.size && times[j] <= previous.time + nominal * 2 + 420) {
                    trips += trip + Call(index, times[j])
                    j += 1
                } else {
                    closed += trip
                }
            }
            for (k in j until times.size) trips += listOf(Call(index, times[k]))
            open = trips
        }
        val served = departures.keys.filter { it < last }.maxOrNull()
        return (open + closed).mapNotNull { trip ->
            val stops = trip.mapIndexedTo(ArrayList()) { i, call ->
                var arrive = call.time - MetroLiveSolver.originLead
                if (i > 0) {
                    val from = trip[i - 1]
                    val gap = call.time - from.time
                    val slowest = abs(meters[call.index] - meters[from.index]) / 7 + 30
                    // 停站時間很長（直達車越過普通車）時，車早就到站等著，不是慢慢開
                    arrive = from.time + min(max(gap - MetroRunTimes.defaultDwell, gap * 0.6), slowest)
                }
                MetroTrainPlan.Stop(meters[call.index], arrive, call.time)
            }
            val end = trip.last()
            if (end.index == served) {
                val arrive = end.time + MetroRunTimes.estimatedRun(abs(meters[last] - meters[end.index]))
                stops += MetroTrainPlan.Stop(meters[last], arrive, arrive)
            }
            if (stops.size >= 2) MetroTrainPlan(stops) else null
        }
    }
}

/** 即時列車在兩次更新之間照行程一直開；收到新資料時慢慢修正，不會跳動、不會倒退。 */
class MetroTrainTracker {
    /** 這次更新推算出來的一班車；`group`：同一條軌道、同一個終點（只在同一組裡比對是不是同一班車） */
    data class Observation(val group: String, val number: String?, val plan: MetroTrainPlan)

    class Train internal constructor(val id: Int, val group: String, number: String?, plan: MetroTrainPlan, internal var seenAt: Double) {
        var number: String? = number
            internal set
        var plan: MetroTrainPlan = plan
            internal set
        internal var offset = 0.0
        internal var offsetAt = 0.0
        internal var shown: Double? = null

        internal fun current(now: Double): Double = shown ?: plan.position(now)
    }

    class Position(val train: Train, val meters: Double)

    var trains: List<Train> = emptyList()
        private set
    private var nextID = 0

    fun update(observations: List<Observation>, now: Double) {
        class Candidate(val train: Train, val observation: Observation, val distance: Double)
        val candidates = ArrayList<Candidate>()
        for (train in trains) for (o in observations) {
            if (o.group != train.group) continue
            val sameNumber = train.number != null && train.number == o.number
            if (!sameNumber && train.number != null && o.number != null) continue
            val distance = abs(o.plan.position(now) - train.current(now))
            if (sameNumber || distance <= matchDistance) candidates += Candidate(train, o, if (sameNumber) distance - 1_000_000 else distance)
        }
        val matchedTrains = HashSet<Int>()
        val matched = java.util.Collections.newSetFromMap(java.util.IdentityHashMap<Observation, Boolean>())
        for (c in candidates.sortedBy { it.distance }) {
            val train = c.train
            val o = c.observation
            if (train.id in matchedTrains || o in matched) continue
            matchedTrains += train.id
            matched += o
            val offset = train.current(now) - o.plan.position(now)
            train.plan = o.plan
            train.number = o.number ?: train.number
            train.seenAt = now
            if (abs(offset) > snapDistance) {
                train.offset = 0.0
                train.shown = null
            } else {
                train.offset = offset
                train.offsetAt = now
            }
        }
        val kept = trains.filter { train ->
            if (train.id in matchedTrains) return@filter true
            // 已經離開最後一個有資料的站：開到行程的最後一站為止
            val stops = train.plan.stops
            val isLastLeg = stops.size >= 2 && now >= stops[stops.size - 2].arrive
            if (isLastLeg) now <= train.plan.end else now - train.seenAt <= missingLimit
        }
        trains = kept + observations.filter { it !in matched }.map { Train(++nextID, it.group, it.number, it.plan, now) }
    }

    fun removeAll() {
        trains = emptyList()
    }

    /** 現在每班車的位置（離軌道起點幾公尺） */
    fun positions(now: Double): List<Position> = trains.mapNotNull { train ->
        if (!train.plan.isRunning(now)) return@mapNotNull null
        val direction = if (train.plan.isForward) 1 else -1
        val fade = max(0.0, 1 - (now - train.offsetAt) / correctionTime)
        var meters = train.plan.position(now) + train.offset * fade
        // 畫面上的車跑太前面時停住等，不倒退
        train.shown?.let { if ((meters - it) * direction < 0) meters = it }
        train.shown = meters
        Position(train, meters)
    }

    companion object {
        /** 相差超過這個距離（公尺）就不是同一班車 */
        const val matchDistance = 900.0

        /** 修正超過這個距離（公尺）就直接移過去 */
        const val snapDistance = 500.0

        /** 修正量在幾秒內補完 */
        const val correctionTime = 15.0

        /** 這麼久沒再看到就收起來（往終點的最後一段本來就看不到，照行程開完） */
        const val missingLimit = 35.0
    }
}
