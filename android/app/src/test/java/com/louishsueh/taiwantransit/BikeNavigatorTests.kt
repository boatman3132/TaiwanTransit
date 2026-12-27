package com.louishsueh.taiwantransit

import com.louishsueh.taiwantransit.core.NavigationFix
import com.louishsueh.taiwantransit.core.NavigationLocation
import com.louishsueh.taiwantransit.feature.bike.BikeMapNavigation
import com.louishsueh.taiwantransit.feature.bike.navigation.BikeNavigator
import com.louishsueh.taiwantransit.feature.bike.navigation.BikeNavigator.Phase
import com.louishsueh.taiwantransit.feature.bike.navigation.BikeTripError
import com.louishsueh.taiwantransit.feature.bike.navigation.BikeTripPlan
import com.louishsueh.taiwantransit.feature.bike.navigation.BikeTripPlanner
import com.louishsueh.taiwantransit.feature.bike.navigation.BikeTripProblem
import com.louishsueh.taiwantransit.feature.bike.navigation.DirectionsProvider
import com.louishsueh.taiwantransit.feature.bike.navigation.ManeuverIcon
import com.louishsueh.taiwantransit.feature.bike.navigation.NavRoute
import com.louishsueh.taiwantransit.feature.bike.navigation.NavRoute.Segment
import com.louishsueh.taiwantransit.feature.bike.navigation.NavigationVoice
import com.louishsueh.taiwantransit.feature.bike.navigation.TravelMode
import com.louishsueh.taiwantransit.feature.bike.navigation.VoiceGuide
import com.louishsueh.taiwantransit.model.GeoPoint
import com.louishsueh.taiwantransit.net.TransitError
import com.louishsueh.taiwantransit.provider.bike.BikeAvailability
import com.louishsueh.taiwantransit.provider.bike.BikeDataAge
import com.louishsueh.taiwantransit.provider.bike.BikeStation
import com.louishsueh.taiwantransit.ui.components.PlaceResult
import com.louishsueh.taiwantransit.util.adding
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Job
import kotlinx.coroutines.cancel
import kotlinx.coroutines.delay
import kotlinx.coroutines.runBlocking
import org.junit.Test
import java.time.Instant
import kotlin.math.PI
import kotlin.math.cos

/** YouBike 導航：挑站、三段行程、到站自動換段、偏離重算、沒車／沒位換站 */
class BikeNavigatorTests {
    /** 沿著一條南北向的直路：位置用「往北幾公尺」表示 */
    private fun at(north: Double, east: Double = 0.0) =
        GeoPoint(lat = 25 + north / 111_195, lon = 121.5 + east / (111_195 * cos(25 * PI / 180)))

    private fun station(id: String, north: Double) =
        BikeStation.location(id = id, name = id, address = "", location = at(north), capacity = 20, systemName = "YouBike 2.0")

    private fun count(bikes: Int, docks: Int, active: Boolean = true) =
        BikeAvailability(availableBikes = bikes, emptyDocks = docks, isActive = active)

    /** 直線路線；`detourTo`：到某個地點要繞路 */
    private class FakeDirections : DirectionsProvider {
        var detourTo: GeoPoint? = null
        val requests = ArrayList<Triple<GeoPoint, GeoPoint, TravelMode>>()

        override suspend fun route(from: GeoPoint, to: GeoPoint, mode: TravelMode): NavRoute {
            requests += Triple(from, to, mode)
            val points = listOfNotNull(from, if (to == detourTo) GeoPoint(from.lat, from.lon + 0.02) else null, to)
            val length = points.zipWithNext { a, b -> a.distance(b) }.sum()
            return NavRoute(mode, listOf(Segment("抵達目的地", points)), length / (if (mode == TravelMode.ride) 4.0 else 1.2))
        }
    }

    private class Counts(var value: Map<String, BikeAvailability>) {
        /** 幾分鐘前下載的數量（null：跟最新的一樣） */
        var recent: Map<String, BikeAvailability>? = null
        var error: Exception? = null

        /** 查最新數量要等多久（毫秒，模擬下載） */
        var delay = 0L

        fun setBikes(id: String, bikes: Int) {
            value = value + (id to value.getValue(id).copy(availableBikes = bikes))
        }

        fun setDocks(id: String, docks: Int) {
            value = value + (id to value.getValue(id).copy(emptyDocks = docks))
        }
    }

    private class SilentVoice : VoiceGuide {
        val spoken = ArrayList<String>()
        override fun say(text: String) {
            spoken += text
        }
        override fun stop() = Unit
    }

    private object NoLocation : NavigationLocation {
        override fun beginNavigation(handler: (NavigationFix) -> Unit) = Unit
        override fun endNavigation() = Unit
    }

    private val home = at(0.0)
    private val place = PlaceResult(name = "目的地", address = "", location = at(5_000.0))
    private val directions = FakeDirections()
    private val voice = SilentVoice()
    private val counts = Counts(
        mapOf(
            "A" to count(bikes = 0, docks = 9), "B" to count(bikes = 5, docks = 3), "B2" to count(bikes = 2, docks = 3),
            "Y" to count(bikes = 1, docks = 4), "Z" to count(bikes = 9, docks = 0),
        ),
    )
    private val stations = listOf(
        station("A", 100.0), station("B", 200.0), station("B2", 400.0), station("Y", 4_700.0), station("Z", 4_900.0), station("Y2", 4_500.0),
    )
    private val planner = BikeTripPlanner(directions, stations = { stations }, availability = { point, radius, maxAge ->
        counts.error?.let { throw it }
        val recent = counts.recent.takeIf { maxAge > BikeDataAge.live }
        if (recent == null && counts.delay > 0) delay(counts.delay)
        (recent ?: counts.value).filterKeys { id -> stations.any { it.id == id && it.location.distance(point) <= radius } }
    })

    /** 導航的背景工作和測試在同一個執行緒上輪流跑，測試結束時全部停掉 */
    private fun test(body: suspend CoroutineScope.() -> Unit) = runBlocking {
        val jobs = CoroutineScope(coroutineContext + Job())
        try {
            jobs.body()
        } finally {
            jobs.cancel()
        }
    }

    private fun CoroutineScope.navigator() = BikeNavigator(this, planner, voice)

    private suspend fun wait(what: String, condition: () -> Boolean) {
        repeat(300) {
            if (condition()) return
            delay(10)
        }
        XCTFail("等不到：$what")
    }

    private suspend fun CoroutineScope.navigating(): BikeNavigator {
        val navigator = navigator()
        navigator.select(place, home)
        wait("規劃") { navigator.phase == Phase.preview }
        navigator.start(NoLocation)
        return navigator
    }

    private inline fun assertError(expected: BikeTripProblem, make: () -> BikeTripPlan) {
        val error = XCTAssertThrowsError { make() }
        XCTAssertEqual((error as? BikeTripError)?.problem, expected)
    }

    // MARK: 路線

    @Test
    fun testStepsHappenAtTheEndOfEachSegment() = test {
        val route = NavRoute(TravelMode.walk, listOf(Segment("出發", listOf(at(0.0))), Segment("右轉", listOf(at(0.0), at(100.0))),
                                                     Segment("抵達目的地", listOf(at(100.0), at(100.0, east = 50.0)))), 120.0).arriving("抵達 X")
        XCTAssertEqual(route.length, 150, 0.5)
        XCTAssertEqual(route.steps.map { it.instruction }, listOf("出發", "右轉", "抵達 X"))
        XCTAssertEqual(route.nextStep(after = 0.0)?.value?.instruction, "右轉", "起點的「出發」不算下一個指示")
        XCTAssertEqual(route.nextStep(after = 99.0)?.value?.instruction, "抵達 X")
        XCTAssertEqual(route.remainingTime(from = 75.0), 60, 1)
    }

    @Test
    fun testPositionStaysNearbyWhenRouteReturnsAlongTheSameRoad() = test {
        // 往北 1000 公尺再原路折返
        val route = NavRoute(TravelMode.ride, listOf(Segment("迴轉", listOf(at(0.0), at(1_000.0))), Segment("抵達", listOf(at(1_000.0), at(0.0)))), 500.0)
        val out = XCTUnwrap(route.position(at(200.0, east = 5.0), 180.0))
        XCTAssertEqual(out.offset, 200, 2)
        XCTAssertEqual(out.distance, 5, 0.5)
        val back = XCTUnwrap(route.position(at(200.0), 1_780.0))
        XCTAssertEqual(back.offset, 1_800, 2)
    }

    // MARK: 規劃

    @Test
    fun testPicksNearestStationWithBikesAndNearestWithDocks() = test {
        val plan = planner.plan(home, place)
        XCTAssertEqual(plan.legs.mapNotNull { it.station?.id }, listOf("B", "Y"), "A 沒車、Z 沒空位，都要跳過")
        XCTAssertEqual(plan.legs.map { it.route.mode }, listOf(TravelMode.walk, TravelMode.ride, TravelMode.walk))
        XCTAssertEqual(plan.legs[0].station?.availableBikes, 5, "要帶著剛查到的數量")
        XCTAssertNil(plan.walkInstead)
    }

    @Test
    fun testComparesRealWalkingDistance() = test {
        directions.detourTo = at(200.0)
        val plan = planner.plan(home, place)
        XCTAssertEqual(plan.legs[0].station?.id, "B2", "直線最近的 B 要繞路，改走真正最近的 B2")
    }

    @Test
    fun testSkipsInactiveStations() = test {
        counts.value = counts.value + ("B" to count(bikes = 5, docks = 5, active = false))
        val plan = planner.plan(home, place)
        XCTAssertEqual(plan.legs[0].station?.id, "B2")
    }

    @Test
    fun testSearchesFartherWhenNothingWithinOneKilometre() = test {
        val far = GeoPoint(lat = at(-1_500.0).lat, lon = home.lon)
        val plan = planner.plan(far, place)
        XCTAssertEqual(plan.legs[0].station?.id, "B")
    }

    @Test
    fun testPlanErrors() = test {
        assertError(BikeTripProblem.tooFar) { planner.plan(home, PlaceResult(name = "", address = "", location = at(40_000.0))) }
        counts.setBikes("B", 0)
        counts.setBikes("B2", 0)
        assertError(BikeTripProblem.noBikes) { planner.plan(home, place) }
        counts.error = TransitError.Offline
        assertError(BikeTripProblem.noAvailability) { planner.plan(home, place) }
    }

    @Test
    fun testWalksWhenBorrowAndReturnAreTheSameStation() = test {
        val plan = planner.plan(at(150.0), PlaceResult(name = "近", address = "", location = at(260.0)), setOf("A"))
        XCTAssertEqual(plan.legs.map { it.route.mode }, listOf(TravelMode.walk))
        XCTAssertFalse(plan.usesBike)
    }

    @Test
    fun testSuggestsWalkingWhenItIsFaster() = test {
        val near = PlaceResult(name = "近", address = "", location = at(120.0))
        val plan = planner.plan(at(90.0), near, setOf("B"))
        XCTAssertTrue(plan.usesBike)
        XCTAssertNotNil(plan.walkInstead)
    }

    // MARK: 導航

    @Test
    fun testAdvancesThroughAllThreeLegs() = test {
        val navigator = navigating()
        XCTAssertEqual(navigator.legIndex, 0)
        navigator.handle(at(100.0))
        XCTAssertEqual(navigator.offset, 100, 2)
        navigator.handle(at(180.0))
        XCTAssertEqual(navigator.legIndex, 1, "走到借車站 30 公尺內自動換成騎車")
        XCTAssertTrue(navigator.isAtBorrowStation)
        navigator.handle(at(2_000.0))
        XCTAssertFalse(navigator.isAtBorrowStation)
        navigator.handle(at(4_690.0))
        XCTAssertEqual(navigator.legIndex, 2, "騎到還車站自動換成步行")
        navigator.handle(at(4_985.0))
        XCTAssertEqual(navigator.phase, Phase.arrived)
        XCTAssertEqual(voice.spoken.count { it.contains("請借車") || it.contains("請還車") || it.contains("導航結束") }, 3)
        navigator.stop()
        XCTAssertEqual(navigator.phase, Phase.idle)
        XCTAssertNil(navigator.plan)
    }

    @Test
    fun testPlansFromRecentCountsThenConfirms() = test {
        counts.recent = counts.value
        counts.setBikes("B", 9)
        counts.delay = 300
        val navigator = navigator()
        navigator.select(place, home)
        wait("規劃") { navigator.phase == Phase.preview }
        XCTAssertTrue(navigator.isConfirming, "不必等最新數量下載完就看得到路線")
        XCTAssertEqual(navigator.plan?.legs[0]?.station?.availableBikes, 5)
        val id = navigator.plan?.id
        wait("確認") { !navigator.isConfirming }
        XCTAssertEqual(navigator.plan?.legs[0]?.station?.availableBikes, 9, "換上最新的數量")
        XCTAssertEqual(navigator.plan?.id, id, "站點還能用，路線不變")
        XCTAssertNil(navigator.notice)
    }

    @Test
    fun testReplansWhenRecentCountsAreOutdated() = test {
        counts.recent = counts.value
        counts.setBikes("B", 0)
        counts.delay = 50
        val navigator = navigator()
        navigator.select(place, home)
        wait("規劃") { navigator.phase == Phase.preview }
        XCTAssertEqual(navigator.plan?.legs[0]?.station?.id, "B")
        wait("確認") { !navigator.isConfirming }
        XCTAssertEqual(navigator.plan?.legs?.mapNotNull { it.station?.id }, listOf("B2", "Y"), "B 剛被借光：改到 B2")
        XCTAssertNotNil(navigator.notice)
    }

    @Test
    fun testConfirmingDoesNotDisturbNavigation() = test {
        counts.recent = counts.value
        counts.delay = 200
        val navigator = navigator()
        navigator.select(place, home)
        wait("規劃") { navigator.phase == Phase.preview }
        navigator.start(NoLocation)
        XCTAssertFalse(navigator.isConfirming, "開始導航就不再確認預覽")
        navigator.advance()
        delay(400)
        XCTAssertEqual(navigator.phase, Phase.navigating)
        XCTAssertEqual(navigator.legIndex, 1, "已經開始導航，確認結果不能把行程換掉")
        navigator.stop()
    }

    @Test
    fun testChecksLatestWhenRecentCountsShowNothing() = test {
        counts.recent = counts.value.mapValues { count(bikes = 0, docks = 0) }
        val navigator = navigator()
        navigator.select(place, home)
        wait("規劃") { navigator.phase == Phase.preview || navigator.phase == Phase.failed }
        XCTAssertEqual(navigator.plan?.legs?.mapNotNull { it.station?.id }, listOf("B", "Y"), "幾分鐘前沒車，最新的有車就要規劃得出來")
    }

    @Test
    fun testMapShowsOnlyTheTripStationsWhileNavigating() = test {
        val navigator = navigator()
        navigator.select(place, home)
        wait("規劃") { navigator.phase == Phase.preview }
        XCTAssertEqual(BikeMapNavigation(navigator)?.visible(stations), stations, "還沒開始導航：站點都顯示")
        navigator.start(NoLocation)
        XCTAssertEqual(BikeMapNavigation(navigator)?.visible(stations)?.map { it.id }, listOf("B", "Y"), "導航中只留借車站與還車站")
        navigator.advance()
        XCTAssertEqual(BikeMapNavigation(navigator)?.visible(stations)?.map { it.id }, listOf("B", "Y"))
        navigator.stop()
    }

    @Test
    fun testWalksToAStationFromItsCard() = test {
        val navigator = navigator()
        // 沒車的站也能走過去（例如要去還車）
        navigator.walk(stations[0], home)
        wait("規劃") { navigator.phase == Phase.preview }
        XCTAssertEqual(navigator.plan?.legs?.map { it.route.mode }, listOf(TravelMode.walk))
        XCTAssertEqual(directions.requests.size, 1, "不必找其他站")
        navigator.start(NoLocation)
        navigator.checkStation()
        XCTAssertEqual(navigator.destination?.name, "A", "站點沒車也不換站")
        navigator.handle(at(80.0))
        XCTAssertEqual(navigator.phase, Phase.arrived)
        navigator.stop()
        XCTAssertNil(navigator.destinationStation)
    }

    @Test
    fun testRetryKeepsWalkingToTheStation() = test {
        val navigator = navigator()
        navigator.walk(stations[1], null)
        XCTAssertEqual(navigator.phase, Phase.failed)
        navigator.retry(home)
        wait("規劃") { navigator.phase == Phase.preview }
        XCTAssertEqual(navigator.plan?.legs?.map { it.route.mode }, listOf(TravelMode.walk))
        XCTAssertEqual(navigator.destinationStation?.id, "B")
        navigator.stop()
    }

    @Test
    fun testBadFixesAreIgnored() = test {
        val navigator = navigating()
        navigator.handle(at(200.0), accuracy = 500.0)
        XCTAssertEqual(navigator.legIndex, 0, "誤差 500 公尺的定位不能當成已到站")
        XCTAssertTrue(navigator.isSignalWeak)
        navigator.handle(at(50.0))
        XCTAssertFalse(navigator.isSignalWeak)
        navigator.stop()
    }

    @Test
    fun testReroutesOnlyAfterLeavingTheRoute() = test {
        val navigator = navigating()
        navigator.advance()
        navigator.handle(at(1_000.0))
        val before = directions.requests.size
        navigator.handle(at(1_050.0, east = 200.0))
        navigator.handle(at(1_100.0))
        navigator.handle(at(1_150.0, east = 200.0))
        navigator.handle(at(1_200.0, east = 200.0))
        XCTAssertFalse(navigator.isReplanning, "偶爾飄移不重新規劃")
        navigator.handle(at(1_250.0, east = 200.0))
        XCTAssertTrue(navigator.isReplanning)
        wait("重新規劃") { !navigator.isReplanning }
        XCTAssertEqual(directions.requests.size, before + 1)
        XCTAssertEqual(directions.requests.lastOrNull()?.third, TravelMode.ride)
        XCTAssertEqual(navigator.leg?.station?.id, "Y", "還車站不變")
        XCTAssertEqual(navigator.leg?.route?.points?.firstOrNull(), at(1_250.0, east = 200.0))
        XCTAssertEqual(navigator.leg?.route?.steps?.lastOrNull()?.instruction, "抵達還車站「Y」")
        navigator.stop()
    }

    @Test
    fun testReroutesAgainEvenWhenTheRiderStops() = test {
        val navigator = navigating()
        navigator.advance()
        navigator.handle(at(900.0))
        // 剛重新規劃過（假裝過了 14.9 秒），又偏離，之後停下來不再有新的定位
        val start = Instant.now().adding(-14.9)
        for (north in listOf(1_000.0, 1_010.0, 1_020.0)) { navigator.handle(at(north, east = 200.0), now = start) }
        XCTAssertTrue(navigator.isReplanning)
        wait("第一次重新規劃") { !navigator.isReplanning }
        val before = directions.requests.size
        for (north in listOf(1_000.0, 1_010.0, 1_020.0)) { navigator.handle(at(north, east = -200.0)) }
        XCTAssertFalse(navigator.isReplanning)
        wait("時間到自動再算") { directions.requests.size == before + 1 && !navigator.isReplanning }
        XCTAssertEqual(navigator.leg?.route?.points?.firstOrNull(), at(1_020.0, east = -200.0))
        navigator.stop()
    }

    @Test
    fun testSwitchesWhenBorrowStationRunsOut() = test {
        val navigator = navigating()
        navigator.handle(at(20.0))
        counts.setBikes("B", 0)
        navigator.checkStation()
        wait("換站") { navigator.leg?.station?.id == "B2" }
        XCTAssertEqual(navigator.legIndex, 0)
        XCTAssertEqual(navigator.notice?.contains("B2"), true)
        navigator.stop()
    }

    @Test
    fun testSwitchesWhenReturnStationFillsUp() = test {
        counts.value = counts.value + ("Y2" to count(bikes = 1, docks = 6))
        val navigator = navigating()
        navigator.advance()
        navigator.handle(at(1_000.0))
        counts.setDocks("Y", 0)
        navigator.checkStation()
        wait("換站") { navigator.leg?.station?.id == "Y2" }
        XCTAssertEqual(navigator.legIndex, 1, "仍在騎車這段")
        XCTAssertEqual(navigator.plan?.legs?.size, 3)
        navigator.stop()
    }

    @Test
    fun testReportingNoBikesAtTheStation() = test {
        val navigator = navigating()
        navigator.handle(at(190.0))
        XCTAssertTrue(navigator.isAtBorrowStation)
        navigator.switchStation()
        wait("換站") { navigator.leg?.station?.id == "B2" }
        XCTAssertEqual(navigator.legIndex, 0, "回到步行去借車")
        navigator.stop()
    }

    @Test
    fun testKeepsGoingWhenNoOtherStation() = test {
        val navigator = navigating()
        navigator.advance()
        navigator.handle(at(1_000.0))
        navigator.switchStation()
        wait("找完") { !navigator.isReplanning }
        XCTAssertEqual(navigator.leg?.station?.id, "Y", "沒有別的站就照原本的走")
        XCTAssertNotNil(navigator.notice)
        navigator.stop()
    }

    @Test
    fun testMutedStaysQuiet() = test {
        val navigator = navigator()
        navigator.isMuted = true
        navigator.select(place, home)
        wait("規劃") { navigator.phase == Phase.preview }
        navigator.start(NoLocation)
        navigator.handle(at(190.0))
        XCTAssertTrue(voice.spoken.isEmpty())
        navigator.stop()
    }

    @Test
    fun testPrefersHighQualityTaiwaneseVoice() = test {
        val normal = 300
        val high = 400
        val veryHigh = 500
        fun option(id: String, language: String, quality: Int) = NavigationVoice.Option(id, language, quality)
        val basic = listOf(option("a", "zh-TW", normal), option("cn", "zh-CN", veryHigh), option("hk", "zh-HK", high))
        XCTAssertNil(NavigationVoice.better(basic, normal), "沒有下載高音質的台灣語音：照系統預設，不用其他口音")
        val enhanced = basic + option("b", "zh-TW", high)
        XCTAssertEqual(NavigationVoice.better(enhanced, normal)?.id, "b")
        XCTAssertEqual(NavigationVoice.better(enhanced + option("c", "zh-TW", veryHigh), normal)?.id, "c")
        XCTAssertNil(NavigationVoice.better(enhanced, high), "系統預設已經一樣好，就尊重使用者的選擇")
    }

    @Test
    fun testNeedsLocation() = test {
        val navigator = navigator()
        navigator.select(place, null)
        XCTAssertEqual(navigator.phase, Phase.failed)
        XCTAssertNotNil(navigator.error)
    }

    @Test
    fun testManeuverIcons() = test {
        XCTAssertEqual(ManeuverIcon.name("右轉進入復興南路一段"), "arrow.turn.up.right")
        XCTAssertEqual(ManeuverIcon.name("使用行人穿越道和左轉進入復興南路一段"), "arrow.turn.up.left")
        XCTAssertEqual(ManeuverIcon.name("稍向左轉進入忠孝東路一段"), "arrow.up.left")
        XCTAssertEqual(ManeuverIcon.name("走下階梯並穿過隧道"), "figure.stairs")
        XCTAssertEqual(ManeuverIcon.name("抵達還車站「左營站」"), "flag.checkered")
    }
}
