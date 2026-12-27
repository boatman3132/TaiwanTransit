package com.louishsueh.taiwantransit.feature.home

import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import com.louishsueh.taiwantransit.core.ReminderManager
import com.louishsueh.taiwantransit.model.ArrivalKey
import com.louishsueh.taiwantransit.model.ArrivalState
import com.louishsueh.taiwantransit.model.StopRef
import com.louishsueh.taiwantransit.model.sortValue
import com.louishsueh.taiwantransit.net.userMessage
import com.louishsueh.taiwantransit.persistence.FavoriteItem
import com.louishsueh.taiwantransit.provider.BusProviders
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.delay
import java.time.Instant

class HomeViewModel(
    private val fetch: suspend (List<StopRef>) -> Map<ArrivalKey, ArrivalState> = { BusProviders.arrivals(it) },
) {
    var arrivals by mutableStateOf<Map<ArrivalKey, ArrivalState>>(emptyMap())
        private set
    var arrivalsError by mutableStateOf<String?>(null)
        private set
    var lastUpdated by mutableStateOf<Instant?>(null)
        private set
    var countdown by mutableIntStateOf(0)
        private set

    /** 群組裡同一站（同名站牌）的收藏。 */
    data class StopSection(
        val stopName: String,
        /** 依到站時間排序，最快到站在前 */
        val items: List<FavoriteItem>,
    )

    /** 更新收藏的到站時間。 */
    suspend fun refreshArrivals(favorites: List<FavoriteItem>, reminders: ReminderManager) {
        val refs = favorites.map { it.ref }
        if (refs.isEmpty()) {
            lastUpdated = Instant.now()
            return
        }
        try {
            val result = fetch(refs)
            arrivals = arrivals + result
            arrivalsError = null
            reminders.update(result)
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            arrivalsError = e.userMessage
        }
        lastUpdated = Instant.now()
    }

    /** 一直更新到被取消為止 */
    suspend fun runRefreshLoop(interval: Int, favorites: () -> List<FavoriteItem>, reminders: ReminderManager) {
        while (true) {
            refreshArrivals(favorites(), reminders)
            countdown = interval
            while (countdown > 0) {
                delay(1_000)
                countdown -= 1
            }
        }
    }

    companion object {
        /** 多站平常只顯示每站最快到站的這幾班，其餘收進「顯示全部」 */
        const val collapsedCount = 5

        /**
         * 依到站時間排序：最快到站的在最上面；還沒有到站資料、未發車、末班駛離等排在後面。
         * 到站時間相同時保留使用者自訂的順序。
         */
        fun sortedByArrival(items: List<FavoriteItem>, arrivals: Map<ArrivalKey, ArrivalState>): List<FavoriteItem> =
            items.map { it to (arrivals[it.key] ?: ArrivalState.Unknown).sortValue }.sortedBy { it.second }.map { it.first }

        /** 依站分段：站的順序照使用者自訂順序裡第一次出現的位置，每站內依到站時間排序。 */
        fun stopSections(items: List<FavoriteItem>, arrivals: Map<ArrivalKey, ArrivalState>): List<StopSection> =
            items.groupBy { it.stopName }.map { (name, group) -> StopSection(name, sortedByArrival(group, arrivals)) }
    }
}
