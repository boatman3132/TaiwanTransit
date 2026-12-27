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

class TDXStopSequenceStoreTests {
    @get:Rule
    val folder = org.junit.rules.TemporaryFolder()

    /** 臺中 300 路：去程往東（經度遞增），返程往西；中間一站「台中車站」兩個方向各有一個站牌 */
    private val stopOfRouteJSON = """
    [{"RouteUID":"TXG300","SubRouteUID":"TXG3000","Direction":0,"Stops":[
       {"StopUID":"TXG1","StopName":{"Zh_tw":"甲"},"StopSequence":1,"StopPosition":{"PositionLon":120.680,"PositionLat":24.140}},
       {"StopUID":"TXG2","StopName":{"Zh_tw":"台中車站"},"StopSequence":2,"StopPosition":{"PositionLon":120.685,"PositionLat":24.140}},
       {"StopUID":"TXG3","StopName":{"Zh_tw":"丙"},"StopSequence":3,"StopPosition":{"PositionLon":120.690,"PositionLat":24.140}}]},
     {"RouteUID":"TXG300","SubRouteUID":"TXG3001","Direction":1,"Stops":[
       {"StopUID":"TXG13","StopName":{"Zh_tw":"丙"},"StopSequence":1,"StopPosition":{"PositionLon":120.690,"PositionLat":24.1401}},
       {"StopUID":"TXG12","StopName":{"Zh_tw":"台中車站"},"StopSequence":2,"StopPosition":{"PositionLon":120.685,"PositionLat":24.1401}},
       {"StopUID":"TXG11","StopName":{"Zh_tw":"甲"},"StopSequence":3,"StopPosition":{"PositionLon":120.680,"PositionLat":24.1401}}]}]
    """

    private val batches = java.util.Collections.synchronizedList(ArrayList<List<String>>())
    private val raw = HTTPClient.decode<List<TDXRaw.StopOfRoute>>(stopOfRouteJSON.toByteArray())
    private var clock: Instant = Instant.now()

    private fun makeStore() = TDXStopSequenceStore(directory = folder.root, fetch = { _, uids ->
        batches.add(uids)
        raw.filter { it.RouteUID in uids }
    }, now = { clock })

    private fun stop(uid: String, route: String) = TDXRaw.StationStop(StopUID = uid, RouteUID = route)

    @Test
    fun testTravelGivesDirectionHeadingAndNextStop(): Unit = runBlocking {
        val travel = makeStore().travel(listOf(stop("TXG2", "TXG300"), stop("TXG12", "TXG300")), TDXCity.Taichung)
        val go = XCTUnwrap(travel[ArrivalKey("TXG300", "TXG2")])
        val back = XCTUnwrap(travel[ArrivalKey("TXG300", "TXG12")])
        XCTAssertEqual(go.direction, 0)
        XCTAssertEqual(go.heading, 90, 2)
        XCTAssertEqual(go.nextStopName, "丙")
        XCTAssertEqual(back.direction, 1)
        XCTAssertEqual(back.heading, 270, 2)
        XCTAssertEqual(back.nextStopName, "甲")
        XCTAssertEqual(batches, listOf(listOf("TXG300")), "同一條路線只查一次")
    }

    @Test
    fun testCachesRoutesOnDiskAndRefetchesAfterSevenDays(): Unit = runBlocking {
        val start = clock
        makeStore().entries(setOf("TXG300", "TXG999"), TDXCity.Taichung)
        // App 重開（新的 store 物件）也不再查；查無資料的路線也記住，不一直重查
        val again = makeStore().entries(setOf("TXG300", "TXG999"), TDXCity.Taichung)
        XCTAssertEqual(again["TXG300"]?.sequences?.count, 2)
        XCTAssertEqual(again["TXG999"]?.sequences?.count, 0)
        XCTAssertEqual(batches.map { it.sorted() }, listOf(listOf("TXG300", "TXG999")))

        clock = start.adding(8 * 24 * 3600)
        makeStore().entries(setOf("TXG300"), TDXCity.Taichung)
        XCTAssertEqual(batches.count, 2, "超過 7 天重新下載")
    }

    @Test
    fun testOnlyMissingRoutesAreRequestedInChunks(): Unit = runBlocking {
        val store = makeStore()
        store.entries(setOf("TXG300"), TDXCity.Taichung)
        store.entries((1..30).map { "TXG$it" }.toSet() + "TXG300", TDXCity.Taichung)
        XCTAssertEqual(batches.count, 3)
        XCTAssertEqual(batches[1].count + batches[2].count, 30, "已存的 TXG300 不再查")
        XCTAssertLessThanOrEqual(batches[1].count, TDXStopSequenceStore.chunkSize)
    }

    @Test
    fun testFetchFailureKeepsGoingWithoutTravel(): Unit = runBlocking {
        val store = TDXStopSequenceStore(directory = folder.root, fetch = { _, _ -> throw TransitError.BadResponse })
        XCTAssertTrue(store.travel(listOf(stop("TXG2", "TXG300")), TDXCity.Taichung).isEmpty())
    }

    @Test
    fun testPrefersLongestSequenceForSubRoutes() {
        val a = BusStop(id = "A", name = "A", location = GeoPoint(lat = 24.14, lon = 120.68), sequence = 1)
        val b = BusStop(id = "B", name = "B", location = GeoPoint(lat = 24.14, lon = 120.69), sequence = 2)
        val c = BusStop(id = "C", name = "C", location = GeoPoint(lat = 24.15, lon = 120.69), sequence = 3)
        val entry = TDXStopSequenceStore.Entry(Instant.now(), listOf(
            TDXStopSequenceStore.RouteSequence(0, listOf(a, b)),      // 區間車：B 是終點
            TDXStopSequenceStore.RouteSequence(0, listOf(a, b, c)),   // 全程：B 之後往北到 C
        ))
        XCTAssertEqual(TDXStopSequenceStore.travel("B", entry)?.nextStopName, "C")
    }

    /** 雙北以外的附近站牌：同名站位的兩個站牌依行進方向分成往東、往西 */
    @Test
    fun testMapperGroupsNonTwinCityStationByHeading() {
        val json = """
        [{"StationUID":"TXG100","StationName":{"Zh_tw":"台中車站"},"StationPosition":{"PositionLon":120.685,"PositionLat":24.140},
          "Stops":[{"StopUID":"TXG2","RouteUID":"TXG300","RouteName":{"Zh_tw":"300"}}]},
         {"StationUID":"TXG101","StationName":{"Zh_tw":"台中車站"},"StationPosition":{"PositionLon":120.685,"PositionLat":24.1401},
          "Stops":[{"StopUID":"TXG12","RouteUID":"TXG300","RouteName":{"Zh_tw":"300"}}]}]
        """
        val raw = HTTPClient.decode<List<TDXRaw.Station>>(json.toByteArray())
        val travel = mapOf(
            ArrivalKey("TXG300", "TXG2") to StopTravel(direction = 0, heading = 90.0, nextStopName = "丙"),
            ArrivalKey("TXG300", "TXG12") to StopTravel(direction = 1, heading = 270.0, nextStopName = "甲"),
        )
        // 即時到站資料的方向（錯的）不應蓋過站序
        val stations = TDXMapper.stations(raw, GeoPoint(lat = 24.14, lon = 120.685), routes = emptyMap(),
            directions = mapOf(ArrivalKey("TXG300", "TXG12") to 0), travel = travel)
        val station = stations.first()
        XCTAssertEqual(station.stops.firstOrNull { it.stopID == "TXG12" }?.direction, 1)
        val groups = StationDirectionGrouping.group(station.stops)
        XCTAssertEqual(groups.map { it.title }.sorted(), listOf("往東", "往西").sorted())
        XCTAssertEqual(groups.firstOrNull { it.title == "往東" }?.nextStopName, "丙")
    }
}
