package com.louishsueh.taiwantransit.feature.metro.trains

import androidx.compose.ui.graphics.Color
import com.louishsueh.taiwantransit.provider.metro.MetroArrival
import com.louishsueh.taiwantransit.provider.metro.MetroLiveService
import com.louishsueh.taiwantransit.provider.metro.MetroSystem
import com.louishsueh.taiwantransit.provider.metro.TRTCRaw
import com.louishsueh.taiwantransit.util.epochSeconds
import com.louishsueh.taiwantransit.util.instantOf
import java.time.Instant
import kotlin.math.abs

/**
 * 把北捷的車廂擁擠度對應到地圖上的每一班車。
 *
 * - 淡水信義、松山新店、中和新蘆、板南線：用車次號對應
 * - 文湖線：到站資料沒有車次號，用「下一站的到站時刻」找出是哪班車（見 `MetroLiveService.wenhuTrain`），
 *   對上之後就一直跟著同一班車，不必每次重找
 * - 其他路線沒有公開的擁擠度，回傳的結果裡沒有那些車
 */
class MetroTrainCrowding {
    /** 一班在路上的車 */
    data class Train(val id: String, val number: String?, val plan: MetroTrainPlan, val track: MetroTrack, val destination: String)

    /** 地圖上的列車 → 文湖線擁擠度資料的車組 */
    private var wenhuMatches: Map<String, String> = emptyMap()

    /** 每班車各車廂的擁擠度（從車頭數來第 1 節起排）；沒有資料的車不在結果裡 */
    fun cars(trains: List<Train>, crowding: TRTCRaw.Crowding, system: MetroSystem, now: Instant): Map<String, List<Int>> {
        val result = HashMap<String, List<Int>>()
        val wenhu = ArrayList<Train>()
        for (train in trains) {
            if (train.track.codes.firstOrNull()?.startsWith(MetroLiveService.wenhuLineID) == true) wenhu += train
            else train.number?.let { crowding.byTrainNumber[it] }?.let { result[train.id] = it }
        }
        if (wenhu.isEmpty()) return result

        val byNumber = crowding.wenhu.associateBy { it.trainNumber }
        val matches = HashMap<String, String>()
        // 已經對上的先保留；到終點折返後方向相反，要重新找
        for (train in wenhu) {
            val number = wenhuMatches[train.id] ?: continue
            if (byNumber[number]?.upward == isUpward(train)) matches[train.id] = number
        }
        val used = matches.values.toHashSet()
        for (train in wenhu) {
            if (train.id in matches) continue
            val record = wenhuRecord(train, crowding.wenhu, system, now) ?: continue
            if (used.add(record.trainNumber)) matches[train.id] = record.trainNumber
        }
        for ((id, number) in matches) byNumber[number]?.let { result[id] = it.cars }
        wenhuMatches = matches
        return result
    }

    companion object {
        /** 往站碼數字變大的方向（往南港展覽館） */
        private fun isUpward(train: Train): Boolean = train.plan.isForward == (train.track.codes.first() < train.track.codes.last())

        private fun wenhuRecord(train: Train, records: List<TRTCRaw.WenhuTrain>, system: MetroSystem, now: Instant): TRTCRaw.WenhuTrain? {
            val next = train.plan.stops.firstOrNull { it.arrive > now.epochSeconds } ?: return null
            val i = train.track.stationMeters.indexOfFirst { abs(it - next.meters) < 1 }
            if (i < 0) return null
            val station = system.stations.firstOrNull { it.code == train.track.codes[i] } ?: return null
            val arrival = MetroArrival(MetroLiveService.wenhuLineID, train.destination, minutes = null, arrival = instantOf(next.arrive))
            return MetroLiveService.wenhuTrain(arrival, records, station, system)
        }

        /** 北捷的四級顏色：1 舒適（綠）、2 正常（黃）、3 略擠（橘）、4 擁擠（紅）；這節沒有資料時為灰色 */
        fun color(level: Int): Color = when (level) {
            1 -> Color(0.13f, 0.75f, 0.33f)
            2 -> Color(1.00f, 0.86f, 0.10f)
            3 -> Color(1.00f, 0.52f, 0.00f)
            4 -> Color(0.90f, 0.08f, 0.12f)
            else -> Color(0.62f, 0.62f, 0.62f)
        }
    }
}
