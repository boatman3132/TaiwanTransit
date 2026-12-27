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
import java.time.Instant
import kotlin.math.*

/// YouBike 頁：每分鐘自動更新的排程、地圖標記的顏色。
class BikeRefreshTests {
    @Test
    fun testRefreshesOneMinuteAfterLastQuery(): Unit = runBlocking {
        val now = Instant.now()
        XCTAssertEqual(BikeModel.secondsUntilRefresh(lastAttempt = null, now = now), 60)
        XCTAssertEqual(BikeModel.secondsUntilRefresh(lastAttempt = now.adding(-50.0), now = now), 10, 0.01)
        XCTAssertEqual(BikeModel.secondsUntilRefresh(lastAttempt = now.adding(-90.0), now = now), 1,
                       "超過一分鐘（例如剛回到這頁）就馬上更新")
    }

    @Test
    fun testMovingTheMapRestartsTheMinute(): Unit = runBlocking {
        val now = Instant.now()
        // 地圖剛移動、重新查詢過：下一次自動更新從那時起算一分鐘
        XCTAssertEqual(BikeModel.secondsUntilRefresh(lastAttempt = now.adding(-5.0), now = now), 55, 0.01)
    }

    @Test
    fun testDockColors(): Unit = runBlocking {
        XCTAssertEqual(BikeMarker.dockColor(count = 0, active = true), etaRed, "沒有空位")
        XCTAssertEqual(BikeMarker.dockColor(count = 2, active = true), systemColors(false).orange, "剩一兩個空位")
        XCTAssertEqual(BikeMarker.dockColor(count = 5, active = false), BikeMarker.gray, "暫停營運")
    }
}
