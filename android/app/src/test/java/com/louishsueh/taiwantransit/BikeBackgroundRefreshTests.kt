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

/// App 在背景時更新附近 YouBike 站點（BikeBackgroundRefresh）
class BikeBackgroundRefreshTests {
    val here = GeoPoint(lat = 25.0330, lon = 121.5654)
    val now = Instant.now()
    private val file: File = File.createTempFile("bike", ".json").apply { delete() }

    @After
    fun tearDown() {
        file.delete()
    }

    private class Provider(val counts: Map<String, Int> = emptyMap(), val error: Exception? = null) : BikeProvider {
        override val stationParts: List<String> get() = emptyList()
        override suspend fun stations(part: String): List<BikeStation> = emptyList()
        override suspend fun availability(around: GeoPoint, radius: Double, maxAge: Double): Map<String, BikeAvailability> {
            if (error != null) throw error
            return counts.mapValues { BikeAvailability(availableBikes = it.value, emptyDocks = 5, isActive = true) }
        }
    }

    fun station(id: String, metresNorth: Double): BikeStation {
        return BikeStation.location(id = id, name = id, address = "", location = GeoPoint(lat = here.lat + metresNorth / 110_540, lon = here.lon),
                  capacity = 20, systemName = "YouBike 2.0")
    }

    @Test
    fun testSavesNearbyStationsForNextLaunch(): Unit = runBlocking {
        val stations = listOf(station("near", metresNorth = 200.0), station("far", metresNorth = 3_000.0))
        val count = BikeBackgroundRefresh.refresh(here, stations, Provider(mapOf("near" to 7, "far" to 9)),
                                                            file, now)
        XCTAssertEqual(count, 1, "只更新附近的站")
        val shown = BikeHistory.load(file).apply(stations, now)
        XCTAssertEqual(shown[0].availableBikes, 7)
        XCTAssertFalse(shown[1].isAvailabilityKnown)
    }

    @Test
    fun testFailureKeepsEarlierCounts(): Unit = runBlocking {
        val stations = listOf(station("near", metresNorth = 200.0))
        BikeBackgroundRefresh.refresh(here, stations, Provider(mapOf("near" to 7)), file, now)
        XCTAssertThrowsError { BikeBackgroundRefresh.refresh(here, stations, Provider(error = TransitError.Offline), file, now) }
        XCTAssertEqual(BikeHistory.load(file).apply(stations, now)[0].availableBikes, 7)
    }

    @Test
    fun testRunsAboutEveryHalfHour(): Unit = runBlocking {
        XCTAssertTrue(BikeBackgroundRefresh.isDue(last = null, now = now))
        XCTAssertFalse(BikeBackgroundRefresh.isDue(last = now.adding(-10 * 60), now = now))
        XCTAssertTrue(BikeBackgroundRefresh.isDue(last = now.adding(-30 * 60), now = now))
    }

    @Test
    fun testWiFiOnlyUnlessAllowed(): Unit = runBlocking {
        XCTAssertTrue(BikeBackgroundRefresh.canUse(isExpensive = false, isConstrained = false, allowsCellular = false))
        XCTAssertFalse(BikeBackgroundRefresh.canUse(isExpensive = true, isConstrained = false, allowsCellular = false))
        XCTAssertTrue(BikeBackgroundRefresh.canUse(isExpensive = true, isConstrained = false, allowsCellular = true))
        XCTAssertFalse(BikeBackgroundRefresh.canUse(isExpensive = false, isConstrained = true, allowsCellular = true), "低數據模式一律不更新")
    }

    @Test
    fun testMergeKeepsNewerCounts(): Unit = runBlocking {
        fun history(bikes: Int, date: Instant): BikeHistory {
            var s = station("A", metresNorth = 0.0)
            s = s.applying(BikeAvailability(availableBikes = bikes, emptyDocks = 1, isActive = true))
            var h = BikeHistory()
            h.record(listOf(s), date)
            return h
        }
        var old = history(1, now.adding(-600.0))
        old.merge(history(9, now))
        XCTAssertEqual(old.entries["A"]?.station?.availableBikes, 9)
        old.merge(history(3, now.adding(-300.0)))
        XCTAssertEqual(old.entries["A"]?.station?.availableBikes, 9, "比較舊的不會蓋掉新的")
    }

    /// 路線查詢框全選時：輸入取代整串、刪除清空
    @Test
    fun testKeypadReplacesSelectedText(): Unit = runBlocking {
        XCTAssertEqual(RouteKeypad.inserting("3", "46", true), "3")
        XCTAssertEqual(RouteKeypad.inserting("3", "46", false), "463")
        XCTAssertEqual(RouteKeypad.deleting("46", true), "")
        XCTAssertEqual(RouteKeypad.deleting("46", false), "4")
    }
}
