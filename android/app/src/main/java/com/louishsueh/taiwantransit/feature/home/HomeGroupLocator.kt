package com.louishsueh.taiwantransit.feature.home

import com.louishsueh.taiwantransit.model.GeoPoint
import com.louishsueh.taiwantransit.persistence.FavoriteItem
import com.louishsueh.taiwantransit.provider.BusProviders
import com.louishsueh.taiwantransit.util.attempt
import java.util.UUID

/**
 * 打開 App 時依目前位置決定要顯示哪一個收藏群組。
 *
 * 每個群組取「收藏最多條路線的那個站」當代表站（同一個群組通常是同一站的不同路線），
 * 離使用者最近、且在 `maxDistance` 內的代表站所屬群組就是使用者可能正在等車的地方。
 */
object HomeGroupLocator {
    /** 代表站離使用者超過這個距離就不自動切換（公尺） */
    const val maxDistance = 1_000.0

    data class Stop(val groupID: UUID, val location: GeoPoint)

    /** 群組的代表站：站名出現最多次的站（同名站牌視為同一站）；次數相同時取清單中較前面的。 */
    fun mainStop(items: List<FavoriteItem>): FavoriteItem? {
        val counts = items.groupingBy { it.stopName }.eachCount()
        val best = counts.values.maxOrNull() ?: return null
        return items.first { counts[it.stopName] == best }
    }

    /** 代表站最靠近 `point`（且在 `maxDistance` 內）的群組。 */
    fun nearestGroup(stops: List<Stop>, point: GeoPoint, maxDistance: Double = HomeGroupLocator.maxDistance): UUID? =
        stops.map { it.groupID to it.location.distance(point) }.filter { it.second <= maxDistance }.minByOrNull { it.second }?.first

    /** 代表站的位置：先用收藏時記下的位置（同名站的任一筆都可以），沒有的話查路線站序。 */
    suspend fun location(main: FavoriteItem, items: List<FavoriteItem>): GeoPoint? {
        items.firstOrNull { it.stopName == main.stopName && it.location?.isValid == true }?.location?.let { return it }
        val detail = attempt { BusProviders.provider(main.route.source).routeDetail(main.route) } ?: return null
        return detail.directions.flatMap { it.stops }.firstOrNull { it.id == main.stopID && it.location.isValid }?.location
    }
}
