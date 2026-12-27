package com.louishsueh.taiwantransit.core

import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import com.louishsueh.taiwantransit.model.BusRoute
import com.louishsueh.taiwantransit.model.GeoPoint
import com.louishsueh.taiwantransit.persistence.FavoriteGroup
import com.louishsueh.taiwantransit.persistence.FavoriteItem
import com.louishsueh.taiwantransit.persistence.FavoritesData
import com.louishsueh.taiwantransit.persistence.FavoritesPersistence
import com.louishsueh.taiwantransit.util.nonEmpty
import java.time.Instant
import java.util.UUID

/** @param onChange 每次存檔後呼叫（更新桌面小工具） */
class FavoritesStore(data: FavoritesData = FavoritesPersistence.load(), private val onChange: () -> Unit = {}) {
    var data by mutableStateOf(data)
        private set

    val groups: List<FavoriteGroup> get() = data.groups
    val allItems: List<FavoriteItem> get() = data.items

    fun items(groupID: UUID): List<FavoriteItem> = data.items(groupID)

    fun group(id: UUID): FavoriteGroup? = data.groups.firstOrNull { it.id == id }

    fun groupIDs(route: BusRoute, stopID: String): Set<UUID> =
        data.items.filter { it.route.id == route.id && it.stopID == stopID }.map { it.groupID }.toSet()

    fun isFavorite(route: BusRoute, stopID: String): Boolean =
        data.items.any { it.route.id == route.id && it.stopID == stopID }

    /** 「最愛」群組（依名稱找；可能不存在）。 */
    val defaultGroup: FavoriteGroup? get() = data.defaultGroup

    fun isInDefaultGroup(route: BusRoute, stopID: String): Boolean {
        val id = data.defaultGroup?.id ?: return false
        return id in groupIDs(route, stopID)
    }

    /** 要收藏的一個站牌（路線＋站牌＋方向）。 */
    data class Entry(
        val route: BusRoute,
        val stopID: String,
        val stopName: String,
        val direction: Int,
        val location: GeoPoint? = null,
    )

    /**
     * 快速收藏（♡）：在「最愛」群組中加入或移除；沒有「最愛」群組時會新建一個。
     * `companions`：要跟著一起加入／移除的站牌（例如同站的區間車）。
     */
    fun toggleInDefaultGroup(main: Entry, companions: List<Entry> = emptyList()) {
        val (ensured, groupID) = data.ensuringDefaultGroup()
        data = ensured
        toggle(main, companions, groupID)
    }

    /** 在指定群組中加入或移除。主站牌已在群組裡就連同 `companions` 一起移除，否則一起加入（已加過的不重複）。 */
    fun toggle(main: Entry, companions: List<Entry> = emptyList(), groupID: UUID) {
        val all = listOf(main) + companions
        fun matches(item: FavoriteItem, e: Entry) =
            item.groupID == groupID && item.route.id == e.route.id && item.stopID == e.stopID

        val items = data.items
        val updated = if (items.any { matches(it, main) }) {
            items.filterNot { item -> all.any { matches(item, it) } }
        } else {
            val added = items.toMutableList()
            for (e in all) {
                if (added.any { matches(it, e) }) continue
                added += FavoriteItem(
                    id = UUID.randomUUID(), groupID = groupID, route = e.route, stopID = e.stopID, stopName = e.stopName,
                    direction = e.direction, addedAt = Instant.now(), location = e.location?.takeIf { it.isValid },
                )
            }
            added
        }
        persist(data.copy(items = updated))
    }

    /** 補上站牌位置（同一路線、同一站牌的所有收藏）。 */
    fun setLocation(point: GeoPoint, item: FavoriteItem) {
        if (!point.isValid) return
        val updated = data.items.map {
            if (it.route.id == item.route.id && it.stopID == item.stopID && it.location == null) it.copy(location = point) else it
        }
        if (updated != data.items) persist(data.copy(items = updated))
    }

    fun remove(item: FavoriteItem) = persist(data.copy(items = data.items.filter { it.id != item.id }))

    /** `source` 裡的項目移到 `destination` 前面（和 Swift 的 `move(fromOffsets:toOffset:)` 相同） */
    fun move(groupID: UUID, source: Set<Int>, destination: Int) =
        persist(data.copy(items = data.items.filter { it.groupID != groupID } + items(groupID).moved(source, destination)))

    /**
     * 調整群組裡站牌（同名站）的上下順序：同一站的路線整批一起移動，站內路線順序不變。
     * 首頁多站群組的站順序就是各站在群組裡第一次出現的順序（見 `HomeViewModel.stopSections`）。
     */
    fun moveStops(groupID: UUID, source: Set<Int>, destination: Int) =
        persist(data.copy(items = data.items.filter { it.groupID != groupID } + items(groupID).movingStops(source, destination)))

    fun addGroup(name: String, emoji: String?): FavoriteGroup {
        val g = FavoriteGroup(UUID.randomUUID(), name.trim().nonEmpty() ?: "新群組", emoji?.trim()?.nonEmpty())
        persist(data.copy(groups = data.groups + g))
        return g
    }

    fun rename(id: UUID, name: String, emoji: String?) {
        if (group(id) == null) return
        persist(
            data.copy(
                groups = data.groups.map {
                    if (it.id == id) it.copy(name = name.trim().nonEmpty() ?: it.name, emoji = emoji?.trim()?.nonEmpty()) else it
                },
            ),
        )
    }

    /** 至少保留一個群組。 */
    fun deleteGroup(id: UUID) {
        if (data.groups.size <= 1) return
        persist(FavoritesData(data.groups.filter { it.id != id }, data.items.filter { it.groupID != id }))
    }

    fun moveGroups(source: Set<Int>, destination: Int) =
        persist(data.copy(groups = data.groups.moved(source, destination)))

    private fun persist(value: FavoritesData) {
        data = value
        FavoritesPersistence.save(value)
        onChange()
    }
}

/** 把 `source` 位置的項目依原順序移到 `destination`（移動前的位置）前面 */
fun <T> List<T>.moved(source: Set<Int>, destination: Int): List<T> {
    val picked = filterIndexed { i, _ -> i in source }
    val before = filterIndexed { i, _ -> i < destination && i !in source }
    val after = filterIndexed { i, _ -> i >= destination && i !in source }
    return before + picked + after
}

/** 依第一次出現的順序列出站名（同名站牌視為同一站） */
val List<FavoriteItem>.stopNamesInOrder: List<String> get() = map { it.stopName }.distinct()

/** 把站（依 `stopNamesInOrder` 的位置）整批移動後的收藏順序：每站的路線排在一起，站內順序不變。 */
fun List<FavoriteItem>.movingStops(source: Set<Int>, destination: Int): List<FavoriteItem> {
    val byStop = groupBy { it.stopName }
    return stopNamesInOrder.moved(source, destination).flatMap { byStop[it].orEmpty() }
}
