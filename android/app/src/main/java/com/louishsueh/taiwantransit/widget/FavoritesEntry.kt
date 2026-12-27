package com.louishsueh.taiwantransit.widget

import com.louishsueh.taiwantransit.model.ArrivalState
import com.louishsueh.taiwantransit.model.BusRoute
import com.louishsueh.taiwantransit.model.BusSource
import com.louishsueh.taiwantransit.persistence.AppGroup
import com.louishsueh.taiwantransit.persistence.FavoriteItem
import com.louishsueh.taiwantransit.persistence.FavoritesData
import com.louishsueh.taiwantransit.persistence.FavoritesPersistence
import com.louishsueh.taiwantransit.provider.BusProviders
import com.louishsueh.taiwantransit.ui.AppTheme
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.withTimeout
import java.time.Instant
import java.util.UUID

data class FavoriteArrival(val item: FavoriteItem, val state: ArrivalState?)

/** 小工具上要顯示的內容 */
data class FavoritesEntry(
    val date: Instant,
    val groupName: String,
    val rows: List<FavoriteArrival>,
    val themeID: String,
    /** 顯示在更新時間的位置（「無法更新」） */
    val error: String? = null,
)

/** 讀收藏、查到站時間，做出小工具的內容 */
object FavoritesProvider {
    /** 大尺寸最多列幾個站牌 */
    private const val LIMIT = 6

    /** 只用手機裡的收藏，還沒有到站時間（剛放到桌面、改變大小而還沒更新過時先顯示） */
    fun localEntry(groupID: UUID?, note: String? = "更新中"): FavoritesEntry {
        val (name, items) = favorites(groupID)
        return FavoritesEntry(Instant.now(), name, items.map { FavoriteArrival(it, null) }, themeID, if (items.isEmpty()) null else note)
    }

    suspend fun makeEntry(groupID: UUID?): FavoritesEntry {
        val (name, items) = favorites(groupID)
        if (items.isEmpty()) return FavoritesEntry(Instant.now(), name, emptyList(), themeID)
        return try {
            val arrivals = withTimeout(20_000) { BusProviders.arrivals(items.map { it.ref }) }
            FavoritesEntry(Instant.now(), name, items.map { FavoriteArrival(it, arrivals[it.key] ?: ArrivalState.Unknown) }, themeID)
        } catch (e: Exception) {
            // 逾時也算無法更新；工作被系統停掉才往外丟
            if (e is CancellationException && e !is kotlinx.coroutines.TimeoutCancellationException) throw e
            localEntry(groupID, "無法更新")
        }
    }

    private val themeID: String get() = AppGroup.defaults.string("settings.theme") ?: AppTheme.all[0].id

    /** 要顯示的群組：設定裡選的 → 第一個有收藏的 → 第一個 */
    private fun favorites(groupID: UUID?): Pair<String, List<FavoriteItem>> {
        val data = FavoritesPersistence.load()
        val group = data.groups.firstOrNull { it.id == groupID } ?: defaultGroup(data) ?: return "最愛" to emptyList()
        return group.title to data.items(group.id).take(LIMIT)
    }

    fun defaultGroup(data: FavoritesData) = data.groups.firstOrNull { data.items(it.id).isNotEmpty() } ?: data.groups.firstOrNull()

    /** 小工具選單裡的示範內容 */
    val sampleRows: List<FavoriteArrival> by lazy {
        fun row(id: String, name: String, departure: String, destination: String, stop: String, direction: Int, seconds: Int): FavoriteArrival {
            val route = BusRoute(BusSource.taipeiOpenData, id, name, departure, destination, "Taipei", "雙北", "")
            return FavoriteArrival(FavoriteItem(UUID.randomUUID(), FavoritesData.favoritesGroupID, route, stop, stop, direction, Instant.now()), ArrivalState.Seconds(seconds))
        }
        listOf(
            row("0", "307", "板橋", "撫遠街", "新東里", 1, 40),
            row("2", "1", "萬華", "松仁路", "捷運公館站", 1, 150),
            row("1", "225", "民生社區", "三重", "三重國小", 0, 200),
        )
    }
}
