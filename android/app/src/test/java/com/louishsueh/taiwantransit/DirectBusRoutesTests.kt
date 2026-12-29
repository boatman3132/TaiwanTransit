package com.louishsueh.taiwantransit

import com.louishsueh.taiwantransit.feature.nearby.*
import com.louishsueh.taiwantransit.model.*
import com.louishsueh.taiwantransit.net.HTTPClient
import com.louishsueh.taiwantransit.provider.taipei.*
import com.louishsueh.taiwantransit.provider.tdx.*
import kotlinx.coroutines.runBlocking
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder

/// 起訖站查詢：只留從起點開往終點的路線，以及地圖上的選站流程。
class DirectBusRoutesTests {
    @get:Rule val folder = TemporaryFolder()

    private fun route(id: String) =
        BusRoute(source = BusSource.tdx, providerID = id, name = id, departure = "甲", destination = "乙", city = "Taichung", cityName = "臺中市", operatorName = "")

    private fun stop(routeID: String, stopID: String, direction: Int = 0) =
        StationRouteStop(route = route(routeID), stopID = stopID, stopName = stopID, direction = direction)

    private fun station(name: String, lat: Double = 25.0, id: String = name) = NearbyStation(id, name, GeoPoint(lat, 121.5), 0.0, 1, emptyList())

    private fun key(routeID: String) = route(routeID).id

    @Test
    fun testKeepsOnlyRoutesTravellingFromOriginToDestination() {
        val from = listOf(stop("A", "a1"), stop("A", "a9", 1), stop("B", "b5"), stop("C", "c1"))
        val to = listOf(stop("A", "a3"), stop("A", "a7", 1), stop("B", "b2"), stop("D", "d1"))
        val sequences = mapOf(
            key("A") to listOf(StopSequence(0, listOf("a1", "a2", "a3")), StopSequence(1, listOf("a7", "a8", "a9"))),
            key("B") to listOf(StopSequence(0, listOf("b2", "b5"))),
        )
        val found = DirectBusRoutes.find(from, to, sequences)
        XCTAssertEqual(found.map { it.origin.stopID }, listOf("a1"), "返程、反方向的 B、不到終點的 C 都不算")
        XCTAssertEqual(found.first().destination.stopID, "a3")
        XCTAssertEqual(DirectBusRoutes.sharedRoutes(from, to).map { it.name }, listOf("A", "B"))
    }

    @Test
    fun testPicksClosestBoardingStopAndCorrectsDirection() {
        // 同名站位有兩個站牌都停：在離終點較近的那個上車；方向以站序為準
        val found = DirectBusRoutes.find(
            listOf(stop("A", "s1"), stop("A", "s2")), listOf(stop("A", "t1"), stop("A", "t2")),
            mapOf(key("A") to listOf(StopSequence(1, listOf("s1", "s2", "x", "t1", "t2")))),
        )
        XCTAssertEqual(found.size, 1)
        XCTAssertEqual(found.first().origin.stopID, "s2")
        XCTAssertEqual(found.first().destination.stopID, "t1")
        XCTAssertEqual(found.first().origin.direction, 1)
    }

    @Test
    fun testLoopRouteAndSubRoutes() {
        // 環狀線：起點站在站序裡出現兩次；子路線不停終點
        val found = DirectBusRoutes.find(
            listOf(stop("A", "s")), listOf(stop("A", "t")),
            mapOf(key("A") to listOf(StopSequence(0, listOf("s", "x")), StopSequence(0, listOf("s", "x", "t", "s")))),
        )
        XCTAssertEqual(found.map { it.origin.stopID }, listOf("s"))
    }

    /// 真實資料：307 去程第 5 站 → 第 15 站找得到，而且上車站牌是去程的；對調後改成返程的站牌
    @Test
    fun testRealRoute307() {
        val data = TPParser.buildStatic(Fixture.data("tp_route.json"), Fixture.data("tp_stop.json"), Fixture.data("tp_location.json"))
        val dirs = XCTUnwrap(data.stopsByRoute[16111])
        val go = dirs.getValue(0)
        fun nearby(s: BusStop) = TaipeiOpenDataProvider.nearby(s.location, DirectBusRoutes.signRadius, data).first { n -> n.stops.any { it.stopID == s.id } }
        val from = nearby(go[5])
        val to = nearby(go[15])
        val sequences = mapOf(XCTUnwrap(data.routes[16111]).id to dirs.map { (d, stops) -> StopSequence(d, stops.map { it.id }) })

        val there = DirectBusRoutes.find(from.stops, to.stops, sequences)
        XCTAssertEqual(there.map { it.origin.route.name }, listOf("307"))
        XCTAssertEqual(there.first().origin.direction, 0)
        XCTAssertEqual(there.first().origin.stopID, go[5].id)
        val back = DirectBusRoutes.find(to.stops, from.stops, sequences)
        XCTAssertEqual(back.map { it.origin.direction }, listOf(1))
    }

    @Test
    fun testTDXStopSequencesComeFromSharedStore(): Unit = runBlocking {
        val json = """[{"RouteUID":"TXG300","Direction":0,"Stops":[{"StopUID":"TXG2","StopName":{"Zh_tw":"乙"},"StopSequence":2},{"StopUID":"TXG1","StopName":{"Zh_tw":"甲"},"StopSequence":1}]}]"""
        val raw = HTTPClient.decode<List<TDXRaw.StopOfRoute>>(json.toByteArray())
        val store = TDXStopSequenceStore(directory = folder.root, fetch = { _, _ -> raw })
        val result = TDXBusProvider(sequences = store).stopSequences(listOf(route("TXG300"), route("TXG999")))
        XCTAssertEqual(result, mapOf(key("TXG300") to listOf(StopSequence(0, listOf("TXG1", "TXG2")))), "查不到站序的路線不列")
    }

    @Test
    fun testSortsByArrivalAndSeparatesSkippedStops() {
        val routes = listOf("A", "B", "C").map { DirectBusRoute(stop(it, "s"), stop(it, "t")) }
        val arrivals = mapOf(
            ArrivalKey("A", "s") to ArrivalState.Seconds(600),
            ArrivalKey("B", "s") to ArrivalState.Seconds(60),
            ArrivalKey("B", "t") to ArrivalState.NoStop,
        )
        XCTAssertEqual(StopPairModel.sorted(routes, arrivals).map { it.origin.route.name }, listOf("B", "A", "C"))
        XCTAssertEqual(routes.filter { StopPairModel.isSkipped(it, arrivals) }.map { it.origin.route.name }, listOf("B"), "終點不停靠也算搭不到")
    }

    // MARK: 選站

    @Test
    fun testSelectionFlow() {
        var s = StopPairSelection().pick(station("甲"))
        XCTAssertNil(s.pair)
        XCTAssertEqual(s.active, StopPairSelection.Role.to)
        // 地圖移動後同一站的 id 可能不同，仍然是同一站
        s = s.pick(station("甲", lat = 25.001, id = "other"))
        XCTAssertNotNil(s.note)
        XCTAssertNil(s.to)
        s = s.pick(station("乙"))
        XCTAssertNil(s.note)
        XCTAssertNotNil(s.pair)
        XCTAssertEqual(s.role(station("乙", id = "x")), StopPairSelection.Role.to)
        XCTAssertNil(s.role(station("乙", lat = 25.1)), "別處的同名站不是同一站")
        // 地圖移走後，選好的站仍然畫在地圖上，而且不會重複
        XCTAssertEqual(s.shown(listOf(station("乙", id = "x"), station("丁"))).map { it.name }, listOf("乙", "丁", "甲"))
        // 兩站都選好後再點：換終點
        s = s.pick(station("丙"))
        XCTAssertEqual(s.pair?.second?.name, "丙")
        s = s.swapped()
        XCTAssertEqual(s.pair?.first?.name, "丙")
        s = s.clear(StopPairSelection.Role.from)
        XCTAssertEqual(s.active, StopPairSelection.Role.from)
        XCTAssertNil(s.pair)
    }
}
