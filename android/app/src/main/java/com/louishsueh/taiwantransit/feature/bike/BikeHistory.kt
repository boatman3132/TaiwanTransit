package com.louishsueh.taiwantransit.feature.bike

import com.louishsueh.taiwantransit.model.GeoPoint
import com.louishsueh.taiwantransit.net.HTTPClient
import com.louishsueh.taiwantransit.persistence.AppGroup
import com.louishsueh.taiwantransit.provider.bike.BikeStation
import com.louishsueh.taiwantransit.util.InstantSerializer
import com.louishsueh.taiwantransit.util.TransitJson
import com.louishsueh.taiwantransit.util.attempt
import com.louishsueh.taiwantransit.util.timeIntervalSince
import com.louishsueh.taiwantransit.util.writeAtomically
import kotlinx.serialization.Serializable
import java.io.File
import java.time.Instant

/**
 * 各站上一次成功查到的可借車輛／可還空位。
 * 查詢失敗（例如 TDX 請求太頻繁）時先顯示這些資料，不會整批變成 0；存在手機裡，重開 App 也能先顯示。
 */
@Serializable
class BikeHistory(
    /** 站點 ID → 上一次查到的資料。整份換新、不就地修改，存檔時才不會讀到改到一半的內容 */
    var entries: Map<String, Entry> = emptyMap(),
) {
    @Serializable
    data class Entry(
        val station: BikeStation,
        /** App 查到這筆資料的時間 */
        @Serializable(with = InstantSerializer::class) val fetchedAt: Instant,
    )

    /** 記下這次查到數量的站點（數量未知的不記） */
    fun record(stations: List<BikeStation>, at: Instant) {
        val new = HashMap(entries)
        for (s in stations) if (s.isAvailabilityKnown && s.cachedAt == null) new[s.id] = Entry(s, at)
        entries = new
        prune(at)
    }

    /** 併入另一份紀錄（背景更新存的檔案）：同一站留比較新的 */
    fun merge(other: BikeHistory) {
        val new = HashMap(entries)
        for ((id, e) in other.entries) new.merge(id, e) { a, b -> if (a.fetchedAt >= b.fetchedAt) a else b }
        entries = new
    }

    /** 這次數量未知的站點改用上一次的數量（標上 cachedAt）；沒有紀錄的維持未知 */
    fun apply(stations: List<BikeStation>, now: Instant = Instant.now()): List<BikeStation> = stations.map { s ->
        val e = entries[s.id]
        if (s.isAvailabilityKnown || e == null || now.timeIntervalSince(e.fetchedAt) >= maxAge) return@map s
        s.copy(
            availableBikes = e.station.availableBikes,
            generalBikes = e.station.generalBikes,
            electricBikes = e.station.electricBikes,
            emptyDocks = e.station.emptyDocks,
            isActive = e.station.isActive,
            updatedAt = e.station.updatedAt,
            isAvailabilityKnown = true,
            cachedAt = e.fetchedAt,
        )
    }

    /** 整批查詢失敗時：這附近上一次查到的站點（依距離排序） */
    fun stations(point: GeoPoint, radius: Double, limit: Int = 40, now: Instant = Instant.now()): List<BikeStation> =
        entries.values.mapNotNull { e ->
            if (now.timeIntervalSince(e.fetchedAt) >= maxAge) return@mapNotNull null
            val d = e.station.location.distance(point)
            if (d > radius) null else e.station.copy(distance = d, cachedAt = e.fetchedAt)
        }.sortedBy { it.distance }.take(limit)

    fun prune(now: Instant) {
        entries = entries.filterValues { now.timeIntervalSince(it.fetchedAt) < maxAge }
        if (entries.size <= maxEntries) return
        entries = entries.entries.sortedByDescending { it.value.fetchedAt }.take(maxEntries).associate { it.key to it.value }
    }

    // MARK: 存到手機

    fun save(file: File = defaultFile) {
        attempt { file.writeAtomically(TransitJson.encodeToString(serializer(), this).toByteArray()) }
    }

    companion object {
        /** 超過這麼久的資料就不再拿來顯示（秒） */
        const val maxAge = 24 * 3600.0

        /** 最多記住幾站（保留最新的） */
        const val maxEntries = 800

        val defaultFile: File get() = File(AppGroup.cacheDirectory, "BikeHistory.json")

        fun load(file: File = defaultFile): BikeHistory {
            val history = attempt { HTTPClient.decode(serializer(), file.readBytes()) } ?: return BikeHistory()
            history.prune(Instant.now())
            return history
        }
    }
}
