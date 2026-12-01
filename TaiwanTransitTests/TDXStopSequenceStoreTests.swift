import XCTest
@testable import TaiwanTransit

final class TDXStopSequenceStoreTests: XCTestCase {

    /// 臺中 300 路：去程往東（經度遞增），返程往西；中間一站「台中車站」兩個方向各有一個站牌
    private static let stopOfRouteJSON = #"""
    [{"RouteUID":"TXG300","SubRouteUID":"TXG3000","Direction":0,"Stops":[
       {"StopUID":"TXG1","StopName":{"Zh_tw":"甲"},"StopSequence":1,"StopPosition":{"PositionLon":120.680,"PositionLat":24.140}},
       {"StopUID":"TXG2","StopName":{"Zh_tw":"台中車站"},"StopSequence":2,"StopPosition":{"PositionLon":120.685,"PositionLat":24.140}},
       {"StopUID":"TXG3","StopName":{"Zh_tw":"丙"},"StopSequence":3,"StopPosition":{"PositionLon":120.690,"PositionLat":24.140}}]},
     {"RouteUID":"TXG300","SubRouteUID":"TXG3001","Direction":1,"Stops":[
       {"StopUID":"TXG13","StopName":{"Zh_tw":"丙"},"StopSequence":1,"StopPosition":{"PositionLon":120.690,"PositionLat":24.1401}},
       {"StopUID":"TXG12","StopName":{"Zh_tw":"台中車站"},"StopSequence":2,"StopPosition":{"PositionLon":120.685,"PositionLat":24.1401}},
       {"StopUID":"TXG11","StopName":{"Zh_tw":"甲"},"StopSequence":3,"StopPosition":{"PositionLon":120.680,"PositionLat":24.1401}}]}]
    """#

    private actor Calls {
        var batches: [[String]] = []
        func add(_ b: [String]) { batches.append(b) }
    }

    private func makeStore(now: @escaping @Sendable () -> Date = { Date() }, calls: Calls) throws -> (TDXStopSequenceStore, URL) {
        let dir = FileManager.default.temporaryDirectory.appendingPathComponent(UUID().uuidString)
        let raw = try HTTPClient.decode([TDXRaw.StopOfRoute].self, from: Data(Self.stopOfRouteJSON.utf8))
        let store = TDXStopSequenceStore(directory: dir, fetch: { _, uids in
            await calls.add(uids)
            return raw.filter { uids.contains($0.RouteUID) }
        }, now: now)
        return (store, dir)
    }

    func testTravelGivesDirectionHeadingAndNextStop() async throws {
        let calls = Calls()
        let (store, _) = try makeStore(calls: calls)
        let travel = await store.travel(for: [("TXG300", "TXG2"), ("TXG300", "TXG12")], city: .Taichung)
        let go = try XCTUnwrap(travel[ArrivalKey(routeProviderID: "TXG300", stopID: "TXG2")])
        let back = try XCTUnwrap(travel[ArrivalKey(routeProviderID: "TXG300", stopID: "TXG12")])
        XCTAssertEqual(go.direction, 0)
        XCTAssertEqual(go.heading ?? -1, 90, accuracy: 2)
        XCTAssertEqual(go.nextStopName, "丙")
        XCTAssertEqual(back.direction, 1)
        XCTAssertEqual(back.heading ?? -1, 270, accuracy: 2)
        XCTAssertEqual(back.nextStopName, "甲")
        let batches = await calls.batches
        XCTAssertEqual(batches, [["TXG300"]], "同一條路線只查一次")
    }

    func testCachesRoutesOnDiskAndRefetchesAfterSevenDays() async throws {
        let calls = Calls()
        let start = Date()
        let clock = Clock(start)
        let dir = FileManager.default.temporaryDirectory.appendingPathComponent(UUID().uuidString)
        let raw = try HTTPClient.decode([TDXRaw.StopOfRoute].self, from: Data(Self.stopOfRouteJSON.utf8))
        func store() -> TDXStopSequenceStore {
            TDXStopSequenceStore(directory: dir, fetch: { _, uids in
                await calls.add(uids)
                return raw.filter { uids.contains($0.RouteUID) }
            }, now: { clock.now })
        }
        _ = await store().entries(for: ["TXG300", "TXG999"], city: .Taichung)
        // App 重開（新的 store 物件）也不再查；查無資料的路線也記住，不一直重查
        let again = await store().entries(for: ["TXG300", "TXG999"], city: .Taichung)
        XCTAssertEqual(again["TXG300"]?.sequences.count, 2)
        XCTAssertEqual(again["TXG999"]?.sequences.count, 0)
        var batches = await calls.batches
        XCTAssertEqual(batches, [["TXG300", "TXG999"]])

        clock.now = start.addingTimeInterval(8 * 24 * 3600)
        _ = await store().entries(for: ["TXG300"], city: .Taichung)
        batches = await calls.batches
        XCTAssertEqual(batches.count, 2, "超過 7 天重新下載")
    }

    func testOnlyMissingRoutesAreRequestedInChunks() async throws {
        let calls = Calls()
        let (store, _) = try makeStore(calls: calls)
        _ = await store.entries(for: ["TXG300"], city: .Taichung)
        let many = Set((1...30).map { "TXG\($0)" }).union(["TXG300"])
        _ = await store.entries(for: many, city: .Taichung)
        let batches = await calls.batches
        XCTAssertEqual(batches.count, 3)
        XCTAssertEqual(batches[1].count + batches[2].count, 30, "已存的 TXG300 不再查")
        XCTAssertLessThanOrEqual(batches[1].count, TDXStopSequenceStore.chunkSize)
    }

    func testFetchFailureKeepsGoingWithoutTravel() async {
        let dir = FileManager.default.temporaryDirectory.appendingPathComponent(UUID().uuidString)
        let store = TDXStopSequenceStore(directory: dir, fetch: { _, _ in throw TransitError.badResponse })
        let travel = await store.travel(for: [("TXG300", "TXG2")], city: .Taichung)
        XCTAssertTrue(travel.isEmpty)
    }

    func testPrefersLongestSequenceForSubRoutes() {
        let a = BusStop(id: "A", name: "A", location: GeoPoint(lat: 24.14, lon: 120.68), sequence: 1)
        let b = BusStop(id: "B", name: "B", location: GeoPoint(lat: 24.14, lon: 120.69), sequence: 2)
        let c = BusStop(id: "C", name: "C", location: GeoPoint(lat: 24.15, lon: 120.69), sequence: 3)
        let entry = TDXStopSequenceStore.Entry(fetchedAt: Date(), sequences: [
            .init(direction: 0, stops: [a, b]),          // 區間車：B 是終點
            .init(direction: 0, stops: [a, b, c]),       // 全程：B 之後往北到 C
        ])
        let t = TDXStopSequenceStore.travel(stopUID: "B", in: entry)
        XCTAssertEqual(t?.nextStopName, "C")
    }

    /// 雙北以外的附近站牌：同名站位的兩個站牌依行進方向分成往東、往西
    func testMapperGroupsNonTwinCityStationByHeading() throws {
        let json = #"""
        [{"StationUID":"TXG100","StationName":{"Zh_tw":"台中車站"},"StationPosition":{"PositionLon":120.685,"PositionLat":24.140},
          "Stops":[{"StopUID":"TXG2","RouteUID":"TXG300","RouteName":{"Zh_tw":"300"}}]},
         {"StationUID":"TXG101","StationName":{"Zh_tw":"台中車站"},"StationPosition":{"PositionLon":120.685,"PositionLat":24.1401},
          "Stops":[{"StopUID":"TXG12","RouteUID":"TXG300","RouteName":{"Zh_tw":"300"}}]}]
        """#
        let raw = try HTTPClient.decode([TDXRaw.Station].self, from: Data(json.utf8))
        let travel: [ArrivalKey: StopTravel] = [
            ArrivalKey(routeProviderID: "TXG300", stopID: "TXG2"): StopTravel(direction: 0, heading: 90, nextStopName: "丙"),
            ArrivalKey(routeProviderID: "TXG300", stopID: "TXG12"): StopTravel(direction: 1, heading: 270, nextStopName: "甲"),
        ]
        // 即時到站資料的方向（錯的）不應蓋過站序
        let stations = TDXMapper.stations(raw, around: GeoPoint(lat: 24.14, lon: 120.685), routes: [:],
                                          directions: [ArrivalKey(routeProviderID: "TXG300", stopID: "TXG12"): 0],
                                          travel: travel)
        let station = try XCTUnwrap(stations.first)
        XCTAssertEqual(station.stops.first { $0.stopID == "TXG12" }?.direction, 1)
        let groups = StationDirectionGrouping.group(station.stops)
        XCTAssertEqual(groups.map(\.title).sorted(), ["往東", "往西"])
        XCTAssertEqual(groups.first { $0.title == "往東" }?.nextStopName, "丙")
    }
}

private final class Clock: @unchecked Sendable {
    var now: Date
    init(_ d: Date) { now = d }
}
