package com.louishsueh.taiwantransit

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
import com.louishsueh.taiwantransit.util.*
import kotlinx.coroutines.*
import org.junit.*
import java.time.Instant
import kotlin.math.*

/** 公車路線本機索引：下載一次後都在本機搜尋、存到磁碟、過期背景更新、下載失敗用舊資料。 */
class TDXRouteIndexTests {
    @get:Rule
    val folder = org.junit.rules.TemporaryFolder()

    private class DownloadCounter {
        private val counts = java.util.concurrent.ConcurrentHashMap<TDXCity, Int>()
        fun increment(city: TDXCity) { counts.merge(city, 1, Int::plus) }
        fun count(city: TDXCity): Int = counts[city] ?: 0
    }

    private fun route(name: String, city: TDXCity = TDXCity.Taipei) = BusRoute(
        source = BusSource.tdx, providerID = "${city.uidPrefix}$name", name = name, departure = "", destination = "",
        city = city.name, cityName = city.zhName, operatorName = "",
    )

    private val taipei = listOf("307", "1307", "307區", "紅5", "藍1").map { route(it) }
    private val newTaipei = listOf("307", "藍1").map { route(it, TDXCity.NewTaipei) }

    private fun makeIndex(
        counter: DownloadCounter,
        delaySeconds: Double = 0.0,
        failing: Set<TDXCity> = emptySet(),
        now: () -> Instant = Instant::now,
    ) = TDXRouteIndex(directory = folder.root, download = { city ->
        counter.increment(city)
        if (delaySeconds > 0) delay((delaySeconds * 1000).toLong())
        if (city in failing) throw TransitError.RateLimited
        if (city == TDXCity.NewTaipei) newTaipei else taipei
    }, now = now)

    @Test
    fun testSearchDownloadsOnceThenStaysLocal(): Unit = runBlocking {
        val counter = DownloadCounter()
        val index = makeIndex(counter)
        val first = index.search("307", listOf(TDXCity.Taipei))
        XCTAssertEqual(first.map { it.name }, listOf("307", "307區", "1307"), "完全相符 > 開頭相符 > 包含")
        index.search("30", listOf(TDXCity.Taipei))
        index.search("紅", listOf(TDXCity.Taipei))
        XCTAssertEqual(counter.count(TDXCity.Taipei), 1, "同一縣市只下載一次")
    }

    @Test
    fun testIndexIsSavedOnDisk(): Unit = runBlocking {
        val counter = DownloadCounter()
        makeIndex(counter).search("307", listOf(TDXCity.Taipei))
        // 模擬 App 重開：新的索引物件直接讀本機檔案
        val reopened = makeIndex(counter)
        val result = reopened.search("藍", listOf(TDXCity.Taipei))
        XCTAssertEqual(result.map { it.name }, listOf("藍1"))
        XCTAssertEqual(counter.count(TDXCity.Taipei), 1)
        val statuses = reopened.statuses()
        XCTAssertEqual(statuses.map { it.city }, listOf(TDXCity.Taipei))
        XCTAssertEqual(statuses.first().routeCount, taipei.count)
    }

    @Test
    fun testConcurrentSearchesShareOneDownload(): Unit = runBlocking {
        val counter = DownloadCounter()
        val index = makeIndex(counter, delaySeconds = 0.2)
        listOf("3", "30", "307").map { q -> async(Dispatchers.Default) { index.search(q, listOf(TDXCity.Taipei)) } }.awaitAll()
        XCTAssertEqual(counter.count(TDXCity.Taipei), 1)
    }

    @Test
    fun testStaleIndexIsServedThenRefreshedInBackground(): Unit = runBlocking {
        val counter = DownloadCounter()
        makeIndex(counter).search("307", listOf(TDXCity.Taipei))
        val later = Instant.now().adding(TDXRouteIndex.maxAge + 3600)
        val index = makeIndex(counter, now = { later })
        val result = index.search("307", listOf(TDXCity.Taipei))
        XCTAssertFalse(result.isEmpty(), "過期也先回舊資料")
        for (i in 0 until 50) if (counter.count(TDXCity.Taipei) < 2) delay(20)
        XCTAssertEqual(counter.count(TDXCity.Taipei), 2, "背景重新下載一次")
    }

    @Test
    fun testFailedDownloadKeepsOldIndex(): Unit = runBlocking {
        val counter = DownloadCounter()
        makeIndex(counter).search("307", listOf(TDXCity.Taipei))
        val failing = makeIndex(counter, failing = setOf(TDXCity.Taipei))
        XCTAssertThrowsError { failing.refresh(TDXCity.Taipei) }
        val result = failing.search("紅", listOf(TDXCity.Taipei))
        XCTAssertEqual(result.map { it.name }, listOf("紅5"))
    }

    @Test
    fun testOneFailingCityDoesNotHideOthers(): Unit = runBlocking {
        val index = makeIndex(DownloadCounter(), failing = setOf(TDXCity.NewTaipei))
        val result = index.search("307", listOf(TDXCity.Taipei, TDXCity.NewTaipei))
        XCTAssertTrue(result.all { it.city == TDXCity.Taipei.name })
        XCTAssertFalse(result.isEmpty())

        val allFailing = makeIndex(DownloadCounter(), failing = setOf(TDXCity.NewTaipei))
        val error = XCTAssertThrowsError { allFailing.search("307", listOf(TDXCity.NewTaipei)) }
        XCTAssertEqual(error, TransitError.RateLimited, "全部縣市都失敗時應該丟出錯誤")
    }

    @Test
    fun testSearchMergesCitiesAndLimitsResults(): Unit = runBlocking {
        val index = makeIndex(DownloadCounter())
        val cities = listOf(TDXCity.Taipei, TDXCity.NewTaipei)
        XCTAssertEqual(index.search("307", cities).filter { it.name == "307" }.count, 2, "雙北各一條 307")
        XCTAssertEqual(index.search("307", cities, limit = 2).count, 2)
        XCTAssertTrue(index.search("  ", listOf(TDXCity.Taipei)).isEmpty())
    }
}
