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
import kotlin.math.*

/// 依 TDX API 文件格式撰寫的樣本，驗證解析與轉換。
class TDXMappingTests {
    val routeJSON = """[{"RouteUID":"TPE16111","RouteID":"16111","HasSubRoutes":true,
  "Operators":[{"OperatorID":"100","OperatorName":{"Zh_tw":"臺北客運","En":"Taipei Bus"}}],
  "RouteName":{"Zh_tw":"307","En":"307"},
  "DepartureStopNameZh":"板橋","DestinationStopNameZh":"撫遠街",
  "TicketPriceDescriptionZh":"兩段票","FareBufferZoneDescriptionZh":"重慶南路－中華路",
  "RouteMapImageUrl":"https://example.com/307.png","City":"Taipei","CityCode":"TPE"}]"""

    @Test
    fun testRouteMapping(): Unit = runBlocking {
        val raw = HTTPClient.decode<List<TDXRaw.Route>>( routeJSON.toByteArray())
        val route = TDXMapper.route(raw[0])
        XCTAssertEqual(route.source, BusSource.tdx)
        XCTAssertEqual(route.providerID, "TPE16111")
        XCTAssertEqual(route.city, "Taipei")
        XCTAssertEqual(route.cityName, "臺北市")
        XCTAssertEqual(route.operatorName, "臺北客運")
        XCTAssertEqual(route.headsign(direction = 0), "往撫遠街")
        XCTAssertEqual(route.details.firstOrNull { it.title == "路線圖" }?.url?.let { java.net.URI(it).host }, "example.com")
    }

    @Test
    fun testDirectionsPreferLongestSubRouteAndShape(): Unit = runBlocking {
        val route = TDXMapper.route(HTTPClient.decode<List<TDXRaw.Route>>( routeJSON.toByteArray())[0])
        val sorJSON = """[{"RouteUID":"TPE16111","SubRouteUID":"TPE161110","Direction":0,"Stops":[
    {"StopUID":"TPE1","StopName":{"Zh_tw":"板橋"},"StopSequence":1,"StopPosition":{"PositionLon":121.46,"PositionLat":25.01}},
    {"StopUID":"TPE3","StopName":{"Zh_tw":"撫遠街"},"StopSequence":3,"StopPosition":{"PositionLon":121.58,"PositionLat":25.06}},
    {"StopUID":"TPE2","StopName":{"Zh_tw":"行政院"},"StopSequence":2,"StopPosition":{"PositionLon":121.52,"PositionLat":25.04}}]},
 {"RouteUID":"TPE16111","SubRouteUID":"TPE161111","Direction":0,"Stops":[
    {"StopUID":"TPE1","StopName":{"Zh_tw":"板橋"},"StopSequence":1}]},
 {"RouteUID":"TPE16111","SubRouteUID":"TPE161110","Direction":1,"Stops":[
    {"StopUID":"TPE4","StopName":{"Zh_tw":"撫遠街"},"StopSequence":1,"StopPosition":{"PositionLon":121.58,"PositionLat":25.06}},
    {"StopUID":"TPE5","StopName":{"Zh_tw":"板橋"},"StopSequence":2,"StopPosition":{"PositionLon":121.46,"PositionLat":25.01}}]},
 {"RouteUID":"OTHER","Direction":0,"Stops":[]}]"""
        val shapeJSON = """[{"RouteUID":"TPE16111","SubRouteUID":"TPE161110","Direction":0,"Geometry":"LINESTRING(121.46 25.01, 121.50 25.03, 121.52 25.04, 121.58 25.06)"}]"""
        val sor = HTTPClient.decode<List<TDXRaw.StopOfRoute>>( sorJSON.toByteArray())
        val shapes = HTTPClient.decode<List<TDXRaw.Shape>>( shapeJSON.toByteArray())
        val dirs = TDXMapper.directions(route = route, stopOfRoutes = sor, shapes = shapes)
        XCTAssertEqual(dirs.map { it.direction }, listOf(0, 1))
        XCTAssertEqual(dirs[0].stops.map { it.name }, listOf("板橋", "行政院", "撫遠街"))
        XCTAssertEqual(dirs[0].shape.count, 4) // 用 WKT 線型
        XCTAssertEqual(dirs[1].shape.count, 2) // 無線型，退回站牌連線
        XCTAssertEqual(dirs[0].headsign, "往撫遠街")
    }

    @Test
    fun testETAStates(): Unit = runBlocking {
        val json = """[{"StopUID":"TPE1","RouteUID":"TPE16111","Direction":0,"EstimateTime":95,"StopStatus":0},
 {"StopUID":"TPE2","RouteUID":"TPE16111","Direction":0,"StopStatus":1,"NextBusTime":"2030-01-01T10:20:00+08:00"},
 {"StopUID":"TPE3","RouteUID":"TPE16111","Direction":0,"StopStatus":2},
 {"StopUID":"TPE4","RouteUID":"TPE16111","Direction":1,"StopStatus":3},
 {"StopUID":"TPE5","RouteUID":"TPE16111","Direction":1,"StopStatus":4},
 {"RouteUID":"TPE16111"}]"""
        val raw = HTTPClient.decode<List<TDXRaw.ETA>>( json.toByteArray())
        val arrivals = TDXMapper.arrivals(raw)
        XCTAssertEqual(arrivals.count, 5)
        XCTAssertEqual(arrivals[0].state, ArrivalState.Seconds(95))
        XCTAssertNotNil((arrivals[1].state as ArrivalState.NotDeparted).next)
        XCTAssertEqual(arrivals[1].state.display().text, "10:20")
        XCTAssertEqual(arrivals[2].state, ArrivalState.NoStop)
        XCTAssertEqual(arrivals[3].state, ArrivalState.LastBusPassed)
        XCTAssertEqual(arrivals[4].state, ArrivalState.NotOperating)
    }

    @Test
    fun testVehicles(): Unit = runBlocking {
        val a1 = HTTPClient.decode<List<TDXRaw.A1>>( """[{"PlateNumb":"863-FR","RouteUID":"TPE16111","Direction":0,"BusPosition":{"PositionLon":121.55,"PositionLat":25.05},"Azimuth":90}]""".toByteArray())
        val a2 = HTTPClient.decode<List<TDXRaw.A2>>( """[{"PlateNumb":"863-FR","RouteUID":"TPE16111","Direction":0,"StopUID":"TPE2","A2EventType":1},{"PlateNumb":"-1","StopUID":"TPE3"}]""".toByteArray())
        val v = TDXMapper.vehicles(a1 = a1, a2 = a2)
        XCTAssertEqual(v.count, 1)
        XCTAssertEqual(v[0].stopID, "TPE2")
        XCTAssertTrue(v[0].isAtStop)
        XCTAssertNotNil(v[0].location)
    }

    @Test
    fun testNearbyStations(): Unit = runBlocking {
        val json = """[{"StationUID":"TPE100","StationName":{"Zh_tw":"臺北車站(忠孝)"},"StationPosition":{"PositionLon":121.5175,"PositionLat":25.0463},
  "Stops":[{"StopUID":"TPE1","StopName":{"Zh_tw":"臺北車站(忠孝)"},"RouteUID":"TPE16111","RouteName":{"Zh_tw":"307"}}]},
 {"StationUID":"TPE101","StationName":{"Zh_tw":"臺北車站(忠孝)"},"StationPosition":{"PositionLon":121.5180,"PositionLat":25.0465},
  "Stops":[{"StopUID":"TPE9","RouteUID":"TPE999","RouteName":{"Zh_tw":"262"}}]}]"""
        val raw = HTTPClient.decode<List<TDXRaw.Station>>( json.toByteArray())
        val route = TDXMapper.route(HTTPClient.decode<List<TDXRaw.Route>>( routeJSON.toByteArray())[0])
        val stations = TDXMapper.stations(raw, GeoPoint.taipeiMainStation, mapOf("TPE16111" to route),
                                          mapOf(ArrivalKey(routeProviderID = "TPE16111", stopID = "TPE1") to 1))
        XCTAssertEqual(stations.count, 1)
        XCTAssertEqual(stations[0].signCount, 2)
        XCTAssertEqual(stations[0].stops.map { it.route.name }, listOf("262", "307"))
        XCTAssertEqual(stations[0].stops.firstOrNull { it.route.name == "307" }?.headsign, "往板橋")
    }

    @Test
    fun testTRATimetable(): Unit = runBlocking {
        val json = """{"TrainTimetables":[
  {"TrainInfo":{"TrainNo":"123","TrainTypeName":{"Zh_tw":"自強(推拉式自強號)"},"TrainTypeCode":"3","EndingStationName":{"Zh_tw":"高雄"},"WheelChairFlag":1},
   "StopTimes":[{"StationID":"1000","DepartureTime":"08:00"},{"StationID":"4400","ArrivalTime":"12:10"}]},
  {"TrainInfo":{"TrainNo":"2101","TrainTypeName":{"Zh_tw":"區間"},"TrainTypeCode":"6"},
   "StopTimes":[{"StationID":"1000","DepartureTime":"07:30:00"},{"StationID":"4400","ArrivalTime":"13:00:00"}]}]}"""
        val list = HTTPClient.decode<TDXRailRaw.TRATimetableList>( json.toByteArray())
        val fares = TDXRailMapper.traFareMap(HTTPClient.decode<TDXRailRaw.TRAFareList>( """{"ODFares":[{"TrainType":3,"Fares":[{"TicketType":1,"FareClass":1,"Price":843},{"TicketType":1,"FareClass":2,"Price":422}]}]}""".toByteArray()).ODFares ?: emptyList())
        val trips = TDXRailMapper.traTrips(list.TrainTimetables ?: emptyList(), from = "1000", to = "4400", delays = mapOf("123" to 5), fares = fares)
        XCTAssertEqual(trips.map { it.trainNo }, listOf("2101", "123"))
        XCTAssertEqual(trips[1].typeName, "自強")
        XCTAssertEqual(trips[1].fare, 843)
        XCTAssertNil(trips[1].delayText, "誤點不另外標示晚幾分")
        XCTAssertNotNil(trips[1].delayedDepartureTime, "改顯示誤點後的時間")
        XCTAssertEqual(trips[1].durationMinutes, 250)
        XCTAssertTrue(trips[1].isReserved)
        XCTAssertFalse(trips[0].isReserved)
        XCTAssertEqual(trips[0].departureTime, "07:30")
    }

    @Test
    fun testTHSR(): Unit = runBlocking {
        val json = """[{"DailyTrainInfo":{"TrainNo":"0803","EndingStationName":{"Zh_tw":"左營"}},"OriginStopTime":{"DepartureTime":"23:50"},"DestinationStopTime":{"ArrivalTime":"01:20"}}]"""
        val trips = TDXRailMapper.thsrODTrips(HTTPClient.decode<List<TDXRailRaw.THSRTimetable>>( json.toByteArray()))
        XCTAssertEqual(trips.firstOrNull()?.durationMinutes, 90) // 跨午夜
        val fares = TDXRailMapper.thsrFares(HTTPClient.decode<List<TDXRailRaw.THSRODFare>>( """[{"Fares":[{"TicketType":1,"FareClass":1,"CabinClass":1,"Price":1490},{"TicketType":1,"FareClass":1,"CabinClass":2,"Price":2440}]}]""".toByteArray()))
        XCTAssertEqual(fares.map { it.price }, listOf(2440, 1490))
    }
}
