import XCTest
@testable import TaiwanTransit

/// 以真實臺北市開放資料（307 路線子集）驗證解析邏輯。
final class TaipeiOpenDataTests: XCTestCase {
    private func loadStatic() throws -> TPStaticData {
        try TPParser.buildStatic(routeData: Fixture.data("tp_route.json"),
                                 stopData: Fixture.data("tp_stop.json"),
                                 locationData: Fixture.data("tp_location.json"))
    }

    func testStaticDataBuild() throws {
        let data = try loadStatic()
        let route = try XCTUnwrap(data.routes[16111])
        XCTAssertEqual(route.name, "307")
        XCTAssertEqual(route.departure, "板橋")
        XCTAssertEqual(route.destination, "撫遠街")
        XCTAssertEqual(route.source, .taipeiOpenData)
        XCTAssertTrue(route.details.contains { $0.title == "營運業者" })
        // 兩個方向，站序遞增
        let dirs = try XCTUnwrap(data.stopsByRoute[16111])
        XCTAssertEqual(Set(dirs.keys), [0, 1])
        for (_, stops) in dirs {
            XCTAssertGreaterThan(stops.count, 30)
            XCTAssertEqual(stops.map(\.sequence), stops.map(\.sequence).sorted())
            XCTAssertTrue(stops.allSatisfy { $0.location.isValid })
        }
        // 車輛 RouteID 可能是 pathAttributeId
        XCTAssertEqual(data.routeID(forVehicleRouteID: 157462), 16111)
        XCTAssertEqual(data.routeID(forVehicleRouteID: 16111), 16111)
        XCTAssertNil(data.routeID(forVehicleRouteID: 1))
    }

    func testEstimatesParsing() throws {
        let map = try TPParser.parseEstimates(Fixture.data("tp_estimate.json"))
        let route = try XCTUnwrap(map[16111])
        XCTAssertFalse(route.isEmpty)
        XCTAssertEqual(TPParser.estimateState("143"), .seconds(143))
        XCTAssertEqual(TPParser.estimateState("-1"), .notDeparted(nil))
        XCTAssertEqual(TPParser.estimateState("-2"), .noStop)
        XCTAssertEqual(TPParser.estimateState("-3"), .lastBusPassed)
        XCTAssertEqual(TPParser.estimateState("-4"), .notOperating)
        XCTAssertEqual(TPParser.estimateState("x"), .unknown)
    }

    func testVehicles() throws {
        let data = try loadStatic()
        let buses = try HTTPClient.decode(TPRaw.Envelope<TPRaw.Bus>.self, from: Fixture.data("tp_bus.json")).BusInfo
        let events = try HTTPClient.decode(TPRaw.Envelope<TPRaw.BusEvent>.self, from: Fixture.data("tp_event.json")).BusInfo
        let vehicles = TaipeiOpenDataProvider.vehicles(routeID: 16111, data: data, buses: buses, events: events)
        XCTAssertFalse(vehicles.isEmpty)
        // 每台車都能對應到該路線上的站牌
        let allStopIDs = Set(data.stopsByRoute[16111]!.values.flatMap { $0.map(\.id) })
        for v in vehicles {
            let sid = try XCTUnwrap(v.stopID, "車輛 \(v.plate) 沒有對應站牌")
            XCTAssertTrue(allStopIDs.contains(sid), "\(v.plate) 的站牌 \(sid) 不在路線上")
        }
        XCTAssertTrue(vehicles.contains { $0.isAtStop })
        XCTAssertTrue(vehicles.contains { $0.stopTime != nil }, "混合預估需要進出站時間")
    }

    func testNearbyStations() throws {
        let data = try loadStatic()
        // 以 307 路線上任一站為中心
        let anyStop = try XCTUnwrap(data.stopsByRoute[16111]?[0]?[10])
        let stations = TaipeiOpenDataProvider.nearby(point: anyStop.location, radius: 300, data: data)
        XCTAssertFalse(stations.isEmpty)
        XCTAssertEqual(stations.map(\.distance), stations.map(\.distance).sorted())
        let first = try XCTUnwrap(stations.first)
        XCTAssertLessThan(first.distance, 50)
        XCTAssertTrue(first.stops.contains { $0.route.name == "307" })
    }

    func testYouBikeMapping() throws {
        let raw = try HTTPClient.decode([YouBikeRaw.Station].self, from: Fixture.data("youbike.json"))
        let center = GeoPoint(lat: 25.02605, lon: 121.5436)
        let stations = TaipeiYouBikeProvider.map(raw, around: center, radius: 2000)
        let first = try XCTUnwrap(stations.first)
        XCTAssertEqual(first.name, "捷運科技大樓站")
        XCTAssertLessThan(first.distance, 5)
        XCTAssertNotNil(first.capacity)
    }
}
