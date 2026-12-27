package com.louishsueh.taiwantransit.persistence

import com.louishsueh.taiwantransit.model.ArrivalKey
import com.louishsueh.taiwantransit.model.BusRoute
import com.louishsueh.taiwantransit.model.GeoPoint
import com.louishsueh.taiwantransit.model.StopRef
import com.louishsueh.taiwantransit.util.InstantSerializer
import com.louishsueh.taiwantransit.util.TransitJson
import com.louishsueh.taiwantransit.util.UUIDSerializer
import com.louishsueh.taiwantransit.util.attempt
import kotlinx.serialization.Serializable
import java.time.Instant
import java.util.UUID

@Serializable
data class FavoriteGroup(
    @Serializable(with = UUIDSerializer::class) val id: UUID,
    val name: String,
    val emoji: String? = null,
) {
    val title: String get() = if (emoji != null) "$name$emoji" else name
}

@Serializable
data class FavoriteItem(
    @Serializable(with = UUIDSerializer::class) val id: UUID,
    @Serializable(with = UUIDSerializer::class) val groupID: UUID,
    val route: BusRoute,
    val stopID: String,
    val stopName: String,
    val direction: Int,
    @Serializable(with = InstantSerializer::class) val addedAt: Instant,
    /** 站牌位置（收藏時記下；舊資料沒有，首頁依位置選群組時會補上） */
    val location: GeoPoint? = null,
) {
    val headsign: String get() = route.headsign(direction)
    val ref: StopRef get() = StopRef(route, stopID, direction)
    val key: ArrivalKey get() = ArrivalKey(route.providerID, stopID)
}

@Serializable
data class FavoritesData(val groups: List<FavoriteGroup>, val items: List<FavoriteItem>) {
    fun items(groupID: UUID): List<FavoriteItem> = items.filter { it.groupID == groupID }

    /** 名為「最愛」的群組（依名稱找，不依 ID：原本的「最愛」可能已被改名或刪除）。 */
    val defaultGroup: FavoriteGroup? get() = groups.firstOrNull { it.name.trim() == defaultGroupName }

    /** 取得「最愛」群組的 ID；沒有的話新建一個放在最前面。 */
    fun ensuringDefaultGroup(): Pair<FavoritesData, UUID> {
        defaultGroup?.let { return this to it.id }
        val g = FavoriteGroup(UUID.randomUUID(), defaultGroupName)
        return copy(groups = listOf(g) + groups) to g.id
    }

    companion object {
        /** 新增站牌時預設加入的群組名稱。 */
        const val defaultGroupName = "最愛"
        val favoritesGroupID: UUID = UUID.fromString("6F1B8A4E-0000-4000-8000-000000000001")
        val homeGroupID: UUID = UUID.fromString("6F1B8A4E-0000-4000-8000-000000000002")

        val initial: FavoritesData
            get() = FavoritesData(
                groups = listOf(
                    FavoriteGroup(favoritesGroupID, "最愛"),
                    FavoriteGroup(homeGroupID, "回家", "🏠"),
                ),
                items = emptyList(),
            )
    }
}

/** 收藏的讀寫（App 與小工具共用）。 */
object FavoritesPersistence {
    private const val key = "favorites.v1"

    fun load(store: KeyValueStore = AppGroup.defaults): FavoritesData {
        val text = store.string(key) ?: return FavoritesData.initial
        val decoded = attempt { TransitJson.decodeFromString<FavoritesData>(text) }
        return decoded?.takeIf { it.groups.isNotEmpty() } ?: FavoritesData.initial
    }

    fun save(value: FavoritesData, store: KeyValueStore = AppGroup.defaults) {
        store.set(key, TransitJson.encodeToString(FavoritesData.serializer(), value))
    }
}
