import XCTest
@testable import TaiwanTransit

/// 依 TDX API 文件格式撰寫的樣本，驗證解析與轉換。
final class TDXMappingTests: XCTestCase {
    let routeJSON = #"""
    [{"RouteUID":"TPE16111","RouteID":"16111","HasSubRoutes":true,
      "Operators":[{"OperatorID":"100","OperatorName":{"Zh_tw":"臺北客運","En":"Taipei Bus"}}],
      "RouteName":{"Zh_tw":"307","En":"307"},
      "DepartureStopNameZh":"板橋","DestinationStopNameZh":"撫遠街",
      "TicketPriceDescriptionZh":"兩段票","FareBufferZoneDescriptionZh":"重慶南路－中華路",
      "RouteMapImageUrl":"https://example.com/307.png","City":"Taipei","CityCode":"TPE"}]
    """#

    func testRouteMapping() throws {
        let raw = try HTTPClient.decode([TDXRaw.Route].self, from: Data(routeJSON.utf8))
        let route = TDXMapper.route(raw[0])
        XCTAssertEqual(route.source, .tdx)
        XCTAssertEqual(route.providerID, "TPE16111")
        XCTAssertEqual(route.city, "Taipei")
        XCTAssertEqual(route.cityName, "臺北市")
        XCTAssertEqual(route.operatorName, "臺北客運")
        XCTAssertEqual(route.headsign(direction: 0), "往撫遠街")
        XCTAssertEqual(route.details.first { $0.title == "路線圖" }?.url?.host, "example.com")
    }

    func testDirectionsPreferLongestSubRouteAndShape() throws {
        let route = TDXMapper.route(try HTTPClient.decode([TDXRaw.Route].self, from: Data(routeJSON.utf8))[0])
        let sorJSON = #"""
        [{"RouteUID":"TPE16111","SubRouteUID":"TPE161110","Direction":0,"Stops":[
            {"StopUID":"TPE1","StopName":{"Zh_tw":"板橋"},"StopSequence":1,"StopPosition":{"PositionLon":121.46,"PositionLat":25.01}},
            {"StopUID":"TPE3","StopName":{"Zh_tw":"撫遠街"},"StopSequence":3,"StopPosition":{"PositionLon":121.58,"PositionLat":25.06}},
            {"StopUID":"TPE2","StopName":{"Zh_tw":"行政院"},"StopSequence":2,"StopPosition":{"PositionLon":121.52,"PositionLat":25.04}}]},
         {"RouteUID":"TPE16111","SubRouteUID":"TPE161111","Direction":0,"Stops":[
            {"StopUID":"TPE1","StopName":{"Zh_tw":"板橋"},"StopSequence":1}]},
         {"RouteUID":"TPE16111","SubRouteUID":"TPE161110","Direction":1,"Stops":[
            {"StopUID":"TPE4","StopName":{"Zh_tw":"撫遠街"},"StopSequence":1,"StopPosition":{"PositionLon":121.58,"PositionLat":25.06}},
            {"StopUID":"TPE5","StopName":{"Zh_tw":"板橋"},"StopSequence":2,"StopPosition":{"PositionLon":121.46,"PositionLat":25.01}}]},
         {"RouteUID":"OTHER","Direction":0,"Stops":[]}]
        """#
        let shapeJSON = #"[{"RouteUID":"TPE16111","SubRouteUID":"TPE161110","Direction":0,"Geometry":"LINESTRING(121.46 25.01, 121.50 25.03, 121.52 25.04, 121.58 25.06)"}]"#
        let sor = try HTTPClient.decode([TDXRaw.StopOfRoute].self, from: Data(sorJSON.utf8))
        let shapes = try HTTPClient.decode([TDXRaw.Shape].self, from: Data(shapeJSON.utf8))
        let dirs = TDXMapper.directions(route: route, stopOfRoutes: sor, shapes: shapes)
        XCTAssertEqual(dirs.map(\.direction), [0, 1])
        XCTAssertEqual(dirs[0].stops.map(\.name), ["板橋", "行政院", "撫遠街"])
        XCTAssertEqual(dirs[0].shape.count, 4) // 用 WKT 線型
        XCTAssertEqual(dirs[1].shape.count, 2) // 無線型，退回站牌連線
        XCTAssertEqual(dirs[0].headsign, "往撫遠街")
    }

    func testETAStates() throws {
        let json = #"""
        [{"StopUID":"TPE1","RouteUID":"TPE16111","Direction":0,"EstimateTime":95,"StopStatus":0},
         {"StopUID":"TPE2","RouteUID":"TPE16111","Direction":0,"StopStatus":1,"NextBusTime":"2030-01-01T10:20:00+08:00"},
         {"StopUID":"TPE3","RouteUID":"TPE16111","Direction":0,"StopStatus":2},
         {"StopUID":"TPE4","RouteUID":"TPE16111","Direction":1,"StopStatus":3},
         {"StopUID":"TPE5","RouteUID":"TPE16111","Direction":1,"StopStatus":4},
         {"RouteUID":"TPE16111"}]
        """#
        let raw = try HTTPClient.decode([TDXRaw.ETA].self, from: Data(json.utf8))
        let arrivals = TDXMapper.arrivals(raw)
        XCTAssertEqual(arrivals.count, 5)
        XCTAssertEqual(arrivals[0].state, .seconds(95))
        if case .notDeparted(let d) = arrivals[1].state { XCTAssertNotNil(d) } else { XCTFail("應為未發車") }
        XCTAssertEqual(arrivals[1].state.display.text, "10:20")
        XCTAssertEqual(arrivals[2].state, .noStop)
        XCTAssertEqual(arrivals[3].state, .lastBusPassed)
        XCTAssertEqual(arrivals[4].state, .notOperating)
    }

    func testVehicles() throws {
        let a1 = try HTTPClient.decode([TDXRaw.A1].self, from: Data(#"[{"PlateNumb":"863-FR","RouteUID":"TPE16111","Direction":0,"BusPosition":{"PositionLon":121.55,"PositionLat":25.05},"Azimuth":90}]"#.utf8))
        let a2 = try HTTPClient.decode([TDXRaw.A2].self, from: Data(#"[{"PlateNumb":"863-FR","RouteUID":"TPE16111","Direction":0,"StopUID":"TPE2","A2EventType":1},{"PlateNumb":"-1","StopUID":"TPE3"}]"#.utf8))
        let v = TDXMapper.vehicles(a1: a1, a2: a2)
        XCTAssertEqual(v.count, 1)
        XCTAssertEqual(v[0].stopID, "TPE2")
        XCTAssertTrue(v[0].isAtStop)
        XCTAssertNotNil(v[0].location)
    }

    func testNearbyStations() throws {
        let json = #"""
        [{"StationUID":"TPE100","StationName":{"Zh_tw":"臺北車站(忠孝)"},"StationPosition":{"PositionLon":121.5175,"PositionLat":25.0463},
          "Stops":[{"StopUID":"TPE1","StopName":{"Zh_tw":"臺北車站(忠孝)"},"RouteUID":"TPE16111","RouteName":{"Zh_tw":"307"}}]},
         {"StationUID":"TPE101","StationName":{"Zh_tw":"臺北車站(忠孝)"},"StationPosition":{"PositionLon":121.5180,"PositionLat":25.0465},
          "Stops":[{"StopUID":"TPE9","RouteUID":"TPE999","RouteName":{"Zh_tw":"262"}}]}]
        """#
        let raw = try HTTPClient.decode([TDXRaw.Station].self, from: Data(json.utf8))
        let route = TDXMapper.route(try HTTPClient.decode([TDXRaw.Route].self, from: Data(routeJSON.utf8))[0])
        let stations = TDXMapper.stations(raw, around: .taipeiMainStation, routes: ["TPE16111": route],
                                          directions: [ArrivalKey(routeProviderID: "TPE16111", stopID: "TPE1"): 1])
        XCTAssertEqual(stations.count, 1)
        XCTAssertEqual(stations[0].signCount, 2)
        XCTAssertEqual(stations[0].stops.map(\.route.name), ["262", "307"])
        XCTAssertEqual(stations[0].stops.first { $0.route.name == "307" }?.headsign, "往板橋")
    }

    func testTRATimetable() throws {
        let json = #"""
        {"TrainTimetables":[
          {"TrainInfo":{"TrainNo":"123","TrainTypeName":{"Zh_tw":"自強(推拉式自強號)"},"TrainTypeCode":"3","EndingStationName":{"Zh_tw":"高雄"},"WheelChairFlag":1},
           "StopTimes":[{"StationID":"1000","DepartureTime":"08:00"},{"StationID":"4400","ArrivalTime":"12:10"}]},
          {"TrainInfo":{"TrainNo":"2101","TrainTypeName":{"Zh_tw":"區間"},"TrainTypeCode":"6"},
           "StopTimes":[{"StationID":"1000","DepartureTime":"07:30:00"},{"StationID":"4400","ArrivalTime":"13:00:00"}]}]}
        """#
        let list = try HTTPClient.decode(TDXRailRaw.TRATimetableList.self, from: Data(json.utf8))
        let fares = TDXRailMapper.traFareMap(try HTTPClient.decode(TDXRailRaw.TRAFareList.self, from: Data(#"{"ODFares":[{"TrainType":3,"Fares":[{"TicketType":1,"FareClass":1,"Price":843},{"TicketType":1,"FareClass":2,"Price":422}]}]}"#.utf8)).ODFares ?? [])
        let trips = TDXRailMapper.traTrips(list.TrainTimetables ?? [], from: "1000", to: "4400", delays: ["123": 5], fares: fares)
        XCTAssertEqual(trips.map(\.trainNo), ["2101", "123"])
        XCTAssertEqual(trips[1].typeName, "自強")
        XCTAssertEqual(trips[1].fare, 843)
        XCTAssertNil(trips[1].delayText, "誤點不另外標示晚幾分")
        XCTAssertNotNil(trips[1].delayedDepartureTime, "改顯示誤點後的時間")
        XCTAssertEqual(trips[1].durationMinutes, 250)
        XCTAssertTrue(trips[1].isReserved)
        XCTAssertFalse(trips[0].isReserved)
        XCTAssertEqual(trips[0].departureTime, "07:30")
    }

    func testTHSR() throws {
        let json = #"[{"DailyTrainInfo":{"TrainNo":"0803","EndingStationName":{"Zh_tw":"左營"}},"OriginStopTime":{"DepartureTime":"23:50"},"DestinationStopTime":{"ArrivalTime":"01:20"}}]"#
        let trips = TDXRailMapper.thsrTrips(try HTTPClient.decode([TDXRailRaw.THSRTimetable].self, from: Data(json.utf8)))
        XCTAssertEqual(trips.first?.durationMinutes, 90) // 跨午夜
        let fares = TDXRailMapper.thsrFares(try HTTPClient.decode([TDXRailRaw.THSRODFare].self, from: Data(#"[{"Fares":[{"TicketType":1,"FareClass":1,"CabinClass":1,"Price":1490},{"TicketType":1,"FareClass":1,"CabinClass":2,"Price":2440}]}]"#.utf8)))
        XCTAssertEqual(fares.map(\.price), [2440, 1490])
    }
}
