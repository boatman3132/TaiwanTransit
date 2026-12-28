import XCTest
@testable import TaiwanTransit

/// 起訖站查詢：只留從起點開往終點的路線，以及地圖上的選站流程。
final class DirectBusRoutesTests: XCTestCase {
    private func route(_ id: String) -> BusRoute {
        BusRoute(source: .tdx, providerID: id, name: id, departure: "甲", destination: "乙", city: "Taichung", cityName: "臺中市", operatorName: "")
    }

    private func stop(_ routeID: String, _ stopID: String, direction: Int = 0) -> StationRouteStop {
        StationRouteStop(route: route(routeID), stopID: stopID, stopName: stopID, direction: direction)
    }

    private func station(_ name: String, lat: Double = 25, id: String? = nil) -> NearbyStation {
        NearbyStation(id: id ?? name, name: name, location: GeoPoint(lat: lat, lon: 121.5), distance: 0, signCount: 1, stops: [])
    }

    private func key(_ routeID: String) -> String { route(routeID).id }

    func testKeepsOnlyRoutesTravellingFromOriginToDestination() {
        let from = [stop("A", "a1"), stop("A", "a9", direction: 1), stop("B", "b5"), stop("C", "c1")]
        let to = [stop("A", "a3"), stop("A", "a7", direction: 1), stop("B", "b2"), stop("D", "d1")]
        let sequences = [
            key("A"): [StopSequence(direction: 0, stopIDs: ["a1", "a2", "a3"]), StopSequence(direction: 1, stopIDs: ["a7", "a8", "a9"])],
            key("B"): [StopSequence(direction: 0, stopIDs: ["b2", "b5"])],
        ]
        let found = DirectBusRoutes.find(from: from, to: to, sequences: sequences)
        XCTAssertEqual(found.map(\.origin.stopID), ["a1"], "返程、反方向的 B、不到終點的 C 都不算")
        XCTAssertEqual(found.first?.destination.stopID, "a3")
        XCTAssertEqual(DirectBusRoutes.sharedRoutes(from, to).map(\.name), ["A", "B"])
    }

    func testPicksClosestBoardingStopAndCorrectsDirection() {
        // 同名站位有兩個站牌都停：在離終點較近的那個上車；方向以站序為準
        let found = DirectBusRoutes.find(
            from: [stop("A", "s1"), stop("A", "s2")], to: [stop("A", "t1"), stop("A", "t2")],
            sequences: [key("A"): [StopSequence(direction: 1, stopIDs: ["s1", "s2", "x", "t1", "t2"])]])
        XCTAssertEqual(found.count, 1)
        XCTAssertEqual(found.first?.origin.stopID, "s2")
        XCTAssertEqual(found.first?.destination.stopID, "t1")
        XCTAssertEqual(found.first?.origin.direction, 1)
    }

    func testLoopRouteAndSubRoutes() {
        // 環狀線：起點站在站序裡出現兩次；子路線不停終點
        let found = DirectBusRoutes.find(
            from: [stop("A", "s")], to: [stop("A", "t")],
            sequences: [key("A"): [StopSequence(direction: 0, stopIDs: ["s", "x"]), StopSequence(direction: 0, stopIDs: ["s", "x", "t", "s"])]])
        XCTAssertEqual(found.map(\.origin.stopID), ["s"])
    }

    /// 真實資料：307 去程第 5 站 → 第 15 站找得到，而且上車站牌是去程的；對調後改成返程的站牌
    func testRealRoute307() async throws {
        let data = try TPParser.buildStatic(routeData: Fixture.data("tp_route.json"), stopData: Fixture.data("tp_stop.json"),
                                            locationData: Fixture.data("tp_location.json"))
        let go = try XCTUnwrap(data.stopsByRoute[16111]?[0])
        func nearby(_ s: BusStop) throws -> NearbyStation {
            try XCTUnwrap(TaipeiOpenDataProvider.nearby(point: s.location, radius: DirectBusRoutes.signRadius, data: data).first {
                $0.stops.contains { $0.stopID == s.id }
            })
        }
        let from = try nearby(go[5]), to = try nearby(go[15])
        let route = try XCTUnwrap(data.routes[16111])
        let sequences = [route.id: data.stopsByRoute[16111]!.map { StopSequence(direction: $0.key, stopIDs: $0.value.map(\.id)) }]

        let there = DirectBusRoutes.find(from: from.stops, to: to.stops, sequences: sequences)
        XCTAssertEqual(there.map(\.origin.route.name), ["307"])
        XCTAssertEqual(there.first?.origin.direction, 0)
        XCTAssertEqual(there.first?.origin.stopID, go[5].id)
        let back = DirectBusRoutes.find(from: to.stops, to: from.stops, sequences: sequences)
        XCTAssertEqual(back.map(\.origin.direction), [1])
    }

    func testTDXStopSequencesComeFromSharedStore() async throws {
        let json = #"[{"RouteUID":"TXG300","Direction":0,"Stops":[{"StopUID":"TXG2","StopName":{"Zh_tw":"乙"},"StopSequence":2},{"StopUID":"TXG1","StopName":{"Zh_tw":"甲"},"StopSequence":1}]}]"#
        let raw = try HTTPClient.decode([TDXRaw.StopOfRoute].self, from: Data(json.utf8))
        let store = TDXStopSequenceStore(directory: FileManager.default.temporaryDirectory.appendingPathComponent(UUID().uuidString),
                                         fetch: { _, _ in raw })
        let result = try await TDXBusProvider(sequences: store).stopSequences(for: [route("TXG300"), route("TXG999")])
        XCTAssertEqual(result, [key("TXG300"): [StopSequence(direction: 0, stopIDs: ["TXG1", "TXG2"])]], "查不到站序的路線不列")
    }

    func testSortsByArrivalAndSeparatesSkippedStops() {
        let routes = ["A", "B", "C"].map { DirectBusRoute(origin: stop($0, "s"), destination: stop($0, "t")) }
        let arrivals: [ArrivalKey: ArrivalState] = [
            ArrivalKey(routeProviderID: "A", stopID: "s"): .seconds(600),
            ArrivalKey(routeProviderID: "B", stopID: "s"): .seconds(60),
            ArrivalKey(routeProviderID: "B", stopID: "t"): .noStop,
        ]
        XCTAssertEqual(StopPairView.sorted(routes, arrivals: arrivals).map(\.origin.route.name), ["B", "A", "C"])
        XCTAssertEqual(routes.filter { StopPairView.isSkipped($0, arrivals: arrivals) }.map(\.origin.route.name), ["B"], "終點不停靠也算搭不到")
    }

    // MARK: 選站

    func testSelectionFlow() {
        var s = StopPairSelection()
        XCTAssertFalse(s.pick(station("甲")))
        XCTAssertEqual(s.active, .to)
        // 地圖移動後同一站的 id 可能不同，仍然是同一站
        XCTAssertFalse(s.pick(station("甲", lat: 25.001, id: "other")))
        XCTAssertNotNil(s.note)
        XCTAssertNil(s.to)
        XCTAssertTrue(s.pick(station("乙")))
        XCTAssertNil(s.note)
        XCTAssertEqual(s.role(of: station("乙", id: "x")), .to)
        XCTAssertNil(s.role(of: station("乙", lat: 25.1)), "別處的同名站不是同一站")
        // 兩站都選好後再點：換終點
        XCTAssertTrue(s.pick(station("丙")))
        XCTAssertEqual(s.pair?.to.name, "丙")
        s.swap()
        XCTAssertEqual(s.pair?.from.name, "丙")
        s.clear(.from)
        XCTAssertEqual(s.active, .from)
        XCTAssertNil(s.pair)
    }
}
