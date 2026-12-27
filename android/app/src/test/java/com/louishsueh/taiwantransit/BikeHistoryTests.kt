package com.louishsueh.taiwantransit

import com.louishsueh.taiwantransit.core.*
import com.louishsueh.taiwantransit.feature.bike.*
import com.louishsueh.taiwantransit.feature.bike.navigation.*
import com.louishsueh.taiwantransit.feature.home.*
import com.louishsueh.taiwantransit.feature.metro.*
import com.louishsueh.taiwantransit.feature.metro.trains.*
import com.louishsueh.taiwantransit.feature.nearby.*
import com.louishsueh.taiwantransit.feature.rail.*
import com.louishsueh.taiwantransit.feature.route.*
import com.louishsueh.taiwantransit.feature.search.*
import com.louishsueh.taiwantransit.feature.settings.*
import com.louishsueh.taiwantransit.feature.station.*
import com.louishsueh.taiwantransit.feature.transitmap.*
import com.louishsueh.taiwantransit.model.*
import com.louishsueh.taiwantransit.net.*
import com.louishsueh.taiwantransit.persistence.*
import com.louishsueh.taiwantransit.provider.*
import com.louishsueh.taiwantransit.provider.bike.*
import com.louishsueh.taiwantransit.provider.metro.*
import com.louishsueh.taiwantransit.provider.rail.*
import com.louishsueh.taiwantransit.provider.taipei.*
import com.louishsueh.taiwantransit.provider.tdx.*
import com.louishsueh.taiwantransit.provider.timetable.*
import com.louishsueh.taiwantransit.ui.*
import com.louishsueh.taiwantransit.ui.components.*
import com.louishsueh.taiwantransit.ui.map.*
import com.louishsueh.taiwantransit.util.*
import com.louishsueh.taiwantransit.widget.*
import kotlinx.coroutines.*
import org.junit.*
import java.io.File
import java.time.Instant
import kotlin.math.*

/// YouBike 查詢失敗時改用上一次的資料，不會整批變成 0。
class BikeHistoryTests {
    val center = GeoPoint(lat = 25.0478, lon = 121.5170)

    fun station(id: String, bikes: Int, docks: Int, known: Boolean = true, lat: Double = 25.0480): BikeStation {
        return BikeStation(id = id, name = id, address = "", location = GeoPoint(lat = lat, lon = 121.5170), distance = 0.0,
                    availableBikes = bikes, generalBikes = null, electricBikes = null, emptyDocks = docks, capacity = 30,
                    isActive = true, updatedAt = null, systemName = "YouBike 2.0", isAvailabilityKnown = known)
    }

    @Test
    fun testTDXMissingAvailabilityIsUnknownNotZero(): Unit = runBlocking {
        val raw = TDXRaw.BikeStation(StationUID = "TPE1", StationName = TDXRaw.Name(Zh_tw = "臺北車站", En = null),
                                     StationPosition = TDXRaw.Position(PositionLon = 121.517, PositionLat = 25.048),
                                     StationAddress = null, BikesCapacity = 30, ServiceType = 2)
        // 站點清單只有位置；這站沒有查到即時數量時要標成未知，而不是 0 台
        val mapped = XCTUnwrap(TDXBikeProvider.station(raw))
        XCTAssertFalse(mapped.isAvailabilityKnown, "可借可還查不到時要標成未知，而不是 0 台")
        XCTAssertNil(TDXBikeProvider.availability(emptyList())[mapped.id])
    }

    @Test
    fun testUnknownStationsUseLastKnownCounts(): Unit = runBlocking {
        var history = BikeHistory()
        val earlier = Instant.now().adding(-120.0)
        history.record(listOf(station("A", bikes = 7, docks = 12), station("B", bikes = 3, docks = 20)), at = earlier)
        // 這次 A 查不到、B 有查到、C 查不到也沒有紀錄
        val merged = history.apply(listOf(station("A", bikes = 0, docks = 0, known = false),
                                         station("B", bikes = 5, docks = 18),
                                         station("C", bikes = 0, docks = 0, known = false)))
        XCTAssertEqual(merged[0].availableBikes, 7)
        XCTAssertEqual(merged[0].emptyDocks, 12)
        XCTAssertEqual(merged[0].cachedAt, earlier, "標上那次查詢的時間")
        XCTAssertEqual(merged[1].availableBikes, 5, "這次有查到的用新的")
        XCTAssertNil(merged[1].cachedAt)
        XCTAssertFalse(merged[2].isAvailabilityKnown, "沒有紀錄的維持未知，不顯示成 0")
    }

    @Test
    fun testUnknownCountsAreNotRecorded(): Unit = runBlocking {
        var history = BikeHistory()
        history.record(listOf(station("A", bikes = 7, docks = 12)), at = Instant.now())
        history.record(listOf(station("A", bikes = 0, docks = 0, known = false)), at = Instant.now())
        val merged = history.apply(listOf(station("A", bikes = 0, docks = 0, known = false)))
        XCTAssertEqual(merged[0].availableBikes, 7, "查不到的那次不能蓋掉上一次的數量")
    }

    @Test
    fun testWholeQueryFailureShowsNearbyHistory(): Unit = runBlocking {
        var history = BikeHistory()
        history.record(listOf(station("near", bikes = 4, docks = 9), station("far", bikes = 1, docks = 1, lat = 25.10)), at = Instant.now())
        val fallback = history.stations(center, 800.0)
        XCTAssertEqual(fallback.map { it.id }, listOf("near"))
        XCTAssertNotNil(fallback.firstOrNull()?.cachedAt)
        XCTAssertEqual(fallback.firstOrNull()?.availableBikes, 4)
    }

    @Test
    fun testOldHistoryIsDropped(): Unit = runBlocking {
        var history = BikeHistory()
        history.record(listOf(station("A", bikes = 7, docks = 12)), at = Instant.now().adding(-BikeHistory.maxAge - 60))
        history.prune(now = Instant.now())
        XCTAssertTrue(history.entries.isEmpty())
    }

    @Test
    fun testSavedOnDisk(): Unit = runBlocking {
        val file = File.createTempFile("BikeHistory", ".json").apply { deleteOnExit() }
        var history = BikeHistory()
        history.record(listOf(station("A", bikes = 7, docks = 12)), at = Instant.now())
        history.save(file)
        val loaded = BikeHistory.load(file)
        XCTAssertEqual(loaded.entries["A"]?.station?.availableBikes, 7)
    }
}
