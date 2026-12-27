package com.louishsueh.taiwantransit

import com.louishsueh.taiwantransit.core.AppSettings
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
import java.time.Instant
import kotlin.math.*
import kotlinx.coroutines.*
import okhttp3.Headers.Companion.headersOf
import okhttp3.Interceptor
import okhttp3.OkHttpClient
import okhttp3.Protocol
import okhttp3.Response
import okhttp3.ResponseBody.Companion.toResponseBody
import org.junit.*

/** 用假的網路層驗證 TDXClient 的流量控管：Token 共用、請求合併、快取、429 重試、排隊間隔。 */
class TDXClientTests {
    private val server = MockTDXServer()

    @get:Rule
    val folder = org.junit.rules.TemporaryFolder()

    private fun makeClient(
        tokenStore: TDXTokenStore = TDXTokenStore.memoryOnly,
        tweak: (TDXClient.Configuration) -> TDXClient.Configuration = { it },
    ) = TDXClient(
        http = OkHttpClient.Builder().addInterceptor(server).build(),
        config = tweak(TDXClient.Configuration(minInterval = 0.01, backoff = 0.01)),
        loadCredentials = { TDXCredentials(clientID = "id", clientSecret = "secret") },
        tokenStore = tokenStore,
    )

    private suspend fun TDXClient.ints(path: String, query: Map<String, String> = emptyMap()): List<Int> = get(path, query)

    // MARK: - Token

    @Test
    fun testConcurrentRequestsShareOneToken(): Unit = runBlocking {
        server.tokenDelay = 200
        val client = makeClient()
        List(5) { i -> async(Dispatchers.IO) { client.ints("basic/v2/Bus/Route/City/Taipei", mapOf("\$top" to "$i")) } }.awaitAll()
        XCTAssertEqual(server.tokenCalls, 1, "同時 5 個請求只該取一次 Token")
        XCTAssertEqual(server.apiPaths.count, 5)
    }

    @Test
    fun testStoredTokenIsReusedAcrossClients(): Unit = runBlocking {
        var saved: TDXToken? = null
        val store = TDXTokenStore(load = { saved }, save = { saved = it })
        makeClient(store).ints("basic/v2/a")
        // 模擬 App 重開或小工具：新的 client 直接沿用存起來的 Token
        makeClient(store).ints("basic/v2/b")
        XCTAssertEqual(server.tokenCalls, 1)
        XCTAssertEqual(saved?.value, "tok")
    }

    @Test
    fun testUnauthorizedRefreshesTokenOnce(): Unit = runBlocking {
        server.onAPI = { _, n -> if (n == 1) Reply(401) else Reply(body = "[1]") }
        XCTAssertEqual(makeClient().ints("basic/v2/a"), listOf(1))
        XCTAssertEqual(server.tokenCalls, 2)
    }

    // MARK: - 合併與快取

    @Test
    fun testIdenticalRequestsAreMergedAndCached(): Unit = runBlocking {
        server.apiDelay = 200
        val client = makeClient()
        List(3) { async(Dispatchers.IO) { client.ints("basic/v2/Bus/Route/City/Taipei") } }.awaitAll()
        XCTAssertEqual(server.apiPaths.count, 1, "同時相同的請求只送一次")
        client.ints("basic/v2/Bus/Route/City/Taipei")
        XCTAssertEqual(server.apiPaths.count, 1, "路線資料在快取期間內不再呼叫 API")
    }

    @Test
    fun testCachePolicyRules() {
        XCTAssertEqual(TDXCachePolicy.rule("basic/v2/Bus/EstimatedTimeOfArrival/City/Taipei/307"), TDXCachePolicy.realtime)
        XCTAssertEqual(TDXCachePolicy.rule("basic/v2/Bus/RealTimeNearStop/City/Taipei/307"), TDXCachePolicy.realtime)
        XCTAssertEqual(TDXCachePolicy.rule("basic/v2/Rail/Metro/LiveBoard/TRTC"), TDXCachePolicy.liveBoard)
        XCTAssertEqual(TDXCachePolicy.rule("basic/v3/Rail/TRA/TrainLiveBoard"), TDXCachePolicy.liveBoard)
        XCTAssertEqual(TDXCachePolicy.rule("advanced/v2/Bike/Availability/NearBy"), TDXCachePolicy.bikeAvailability)
        XCTAssertEqual(TDXCachePolicy.rule("basic/v3/Rail/TRA/DailyTrainTimetable/OD/1000/to/4400/2026-11-29"), TDXCachePolicy.dailyTimetable)
        XCTAssertEqual(TDXCachePolicy.rule("basic/v2/Rail/THSR/DailyTimetable/TrainDate/2026-11-29"), TDXCachePolicy.dailyTimetable)
        XCTAssertEqual(TDXCachePolicy.rule("basic/v2/Bus/StopOfRoute/City/Taipei/307"), TDXCachePolicy.staticData)
        XCTAssertEqual(TDXCachePolicy.rule("basic/v3/Rail/TRA/ODFare/1000/to/4400"), TDXCachePolicy.staticData)
        XCTAssertLessThan(TDXCachePolicy.realtime.ttl, (AppSettings.refreshOptions.minOrNull() ?: 10).toDouble(), "即時資料快取要短於最短自動更新間隔")
    }

    @Test
    fun testCachePolicyPersistence() {
        XCTAssertTrue(TDXCachePolicy.rule("basic/v2/Bus/StopOfRoute/City/Taipei/307").persist, "站序存手機")
        XCTAssertTrue(TDXCachePolicy.rule("basic/v3/Rail/TRA/Station").persist, "車站清單存手機")
        XCTAssertTrue(TDXCachePolicy.rule("basic/v2/Rail/THSR/DailyTimetable/TrainDate/2026-11-30").persist)
        XCTAssertFalse(TDXCachePolicy.rule("basic/v2/Bus/EstimatedTimeOfArrival/City/Taipei").persist, "即時資料不存")
        XCTAssertEqual(TDXCachePolicy.rule("basic/v3/Rail/TRA/DailyTrainTimetable/Today/TrainNo/123"), TDXCachePolicy.today,
            "網址沒有日期的「今天」時刻表不存手機，避免隔天沿用")
        XCTAssertEqual(TDXCachePolicy.rule("advanced/v2/Bus/Station/NearBy"), TDXCachePolicy.nearby)
        XCTAssertEqual(TDXCachePolicy.rule("advanced/v2/Bike/Availability/NearBy"), TDXCachePolicy.bikeAvailability)
    }

    // MARK: - 存到手機

    @Test
    fun testStaticResponsesSurviveRestart(): Unit = runBlocking {
        server.onAPI = { _, _ -> Reply(body = "[5]") }
        fun client() = makeClient { it.copy(diskDirectory = folder.root) }
        val stops = "basic/v2/Bus/StopOfRoute/City/Taipei/307"
        val eta = "basic/v2/Bus/EstimatedTimeOfArrival/City/Taipei/307"
        val first = client().ints(stops)
        client().ints(eta)
        // 模擬 App 重開：新的 client 讀手機上的檔案
        val reopened = client()
        val again = reopened.ints(stops)
        reopened.ints(eta)
        XCTAssertEqual(first, listOf(5))
        XCTAssertEqual(again, listOf(5))
        XCTAssertEqual(server.apiPaths.filter { "StopOfRoute" in it }.count, 1, "站序重開後不再呼叫 API")
        XCTAssertEqual(server.apiPaths.filter { "EstimatedTimeOfArrival" in it }.count, 2, "到站時間不存手機")
        XCTAssertEqual(reopened.diskUsage().second, 1)
        reopened.clearCache()
        XCTAssertEqual(reopened.diskUsage().second, 0)
    }

    // MARK: - 背景預先下載

    @Test
    fun testForegroundRequestsGoBeforeBackground(): Unit = runBlocking {
        val client = makeClient { it.copy(minInterval = 0.3, backgroundInterval = 0.3) }
        val background = launch(Dispatchers.IO + TDXBackgroundPriority) {
            client.ints("basic/v2/bg1")
            client.ints("basic/v2/bg2")
        }
        delay(100)
        client.ints("basic/v2/fg")
        background.join()
        XCTAssertEqual(server.apiPaths.map { it.substringAfterLast('/') }, listOf("bg1", "fg", "bg2"), "使用者正在等的請求先送")
    }

    // MARK: - 429

    @Test
    fun testRetriesAfter429(): Unit = runBlocking {
        server.onAPI = { _, n -> if (n == 1) Reply(429) else Reply(body = "[1]") }
        XCTAssertEqual(makeClient().ints("basic/v2/a"), listOf(1))
        XCTAssertEqual(server.apiPaths.count, 2)
    }

    @Test
    fun testHonorsRetryAfterHeader(): Unit = runBlocking {
        server.onAPI = { _, n -> if (n == 1) Reply(429, headers = mapOf("Retry-After" to "0.3")) else Reply(body = "[1]") }
        val start = Instant.now()
        makeClient().ints("basic/v2/a")
        XCTAssertGreaterThanOrEqual(start.age(), 0.28)
    }

    @Test
    fun testRateLimitedWithoutCacheThrows(): Unit = runBlocking {
        server.onAPI = { _, _ -> Reply(429) }
        val client = makeClient { it.copy(maxRetries = 1) }
        XCTAssertEqual(XCTAssertThrowsError { client.ints("basic/v2/a") }, TransitError.RateLimited)
        XCTAssertEqual(server.apiPaths.count, 2)
    }

    @Test
    fun testStaleDataIsUsedWhenRateLimited(): Unit = runBlocking {
        server.onAPI = { _, n -> if (n == 1) Reply(body = "[7]") else Reply(429) }
        val client = makeClient { it.copy(maxRetries = 1, cacheRule = { TDXCachePolicy.Rule(ttl = 0.0, staleLimit = 60.0) }) }
        XCTAssertEqual(client.ints("basic/v2/a"), listOf(7))
        XCTAssertEqual(client.ints("basic/v2/a"), listOf(7), "額度用完時先回不太舊的資料")
    }

    @Test
    fun testLongRetryAfterFailsFastWithoutHammering(): Unit = runBlocking {
        server.onAPI = { _, _ -> Reply(429, headers = mapOf("Retry-After" to "120")) }
        val client = makeClient()
        val start = Instant.now()
        for (path in listOf("basic/v2/a", "basic/v2/b")) {
            XCTAssertEqual(XCTAssertThrowsError { client.ints(path) }, TransitError.RateLimited)
        }
        XCTAssertLessThan(start.age(), 2, "不該真的等 120 秒")
        XCTAssertEqual(server.apiPaths.count, 1, "暫停期間其他請求不該再送出")
    }

    // MARK: - 排隊

    @Test
    fun testRequestsAreSpacedOut(): Unit = runBlocking {
        val client = makeClient { it.copy(minInterval = 0.1) }
        List(4) { i -> async(Dispatchers.IO) { client.ints("basic/v2/p$i") } }.awaitAll()
        val times = server.apiTimes.sorted()
        XCTAssertEqual(times.count, 4)
        for ((a, b) in times.zipWithNext()) XCTAssertGreaterThanOrEqual(b.timeIntervalSince(a), 0.09)
    }

    @Test
    fun testCancelledQueuedRequestIsNotSent(): Unit = runBlocking {
        val client = makeClient { it.copy(minInterval = 0.5) }
        val a = async(Dispatchers.IO) { client.ints("basic/v2/first") }
        delay(50)
        val b = launch(Dispatchers.IO) { client.ints("basic/v2/second") }
        delay(50)
        b.cancel()
        a.await()
        delay(700)
        XCTAssertFalse(server.apiPaths.any { it.endsWith("/second") }, "排隊中取消的請求不該送出")
    }

    @Test
    fun testPacer() {
        val pacer = TDXRequestPacer(minInterval = 0.25)
        val t0 = instant(1000)
        XCTAssertEqual(pacer.reserve(t0), t0)
        XCTAssertEqual(pacer.reserve(t0), t0.adding(0.25))
        XCTAssertEqual(pacer.reserve(t0), t0.adding(0.5))
        pacer.pause(t0.adding(5.0))
        XCTAssertEqual(pacer.reserve(t0.adding(1.0)), t0.adding(5.0))
        XCTAssertEqual(pacer.reserve(t0.adding(10.0)), t0.adding(10.0))
    }

    @Test
    fun testRetryAfterParsing() {
        fun response(value: String) = HTTPResponse(429, headersOf("Retry-After", value), ByteArray(0))
        XCTAssertEqual(TDXClient.retryAfter(response("3")), 3)
        XCTAssertNil(TDXClient.retryAfter(response("abc")))
        XCTAssertGreaterThan(TDXClient.retryAfter(response("Sun, 01 Jan 2040 00:00:00 GMT")) ?: 0.0, 3600)
    }

    private class Reply(val status: Int = 200, val body: String = "[]", val headers: Map<String, String> = emptyMap())

    /** 假的 TDX 伺服器：Token 端點固定回 "tok"，資料端點依 onAPI 決定回應。 */
    private class MockTDXServer : Interceptor {
        private val calls = ArrayList<Pair<String, Instant>>()

        /** (路徑, 這個路徑第幾次被呼叫) */
        @Volatile var onAPI: (String, Int) -> Reply = { _, _ -> Reply() }
        @Volatile var tokenDelay = 0L
        @Volatile var apiDelay = 0L
        var tokenCalls = 0
            private set
        val apiPaths: List<String> get() = synchronized(calls) { calls.map { it.first } }
        val apiTimes: List<Instant> get() = synchronized(calls) { calls.map { it.second } }

        override fun intercept(chain: Interceptor.Chain): Response {
            val path = chain.request().url.encodedPath
            val (reply, wait) = synchronized(calls) {
                if (path.endsWith("openid-connect/token")) {
                    tokenCalls += 1
                    Reply(body = """{"access_token":"tok","expires_in":86400}""") to tokenDelay
                } else {
                    calls += path to Instant.now()
                    onAPI(path, calls.count { it.first == path }) to apiDelay
                }
            }
            if (wait > 0) Thread.sleep(wait)
            return Response.Builder().request(chain.request()).protocol(Protocol.HTTP_1_1).code(reply.status).message("")
                .apply { reply.headers.forEach { (k, v) -> header(k, v) } }
                .body(reply.body.toResponseBody()).build()
        }
    }
}
