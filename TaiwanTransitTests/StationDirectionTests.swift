import XCTest
@testable import TaiwanTransit

final class StationDirectionTests: XCTestCase {

    private func route(_ name: String) -> BusRoute {
        BusRoute(source: .tdx, providerID: "TPE\(name)", name: name, departure: "甲", destination: "乙",
                 city: "Taipei", cityName: "臺北市", operatorName: "")
    }

    private func stop(_ name: String, dir: Int = 0, heading: Double? = nil, next: String? = nil,
                      sign: GeoPoint? = nil) -> StationRouteStop {
        StationRouteStop(route: route(name), stopID: "\(name)-\(dir)", stopName: "站", direction: dir,
                         heading: heading, nextStopName: next, signLocation: sign)
    }

    func testCompassNames() {
        XCTAssertEqual(StationDirectionGrouping.compassName(0), "北")
        XCTAssertEqual(StationDirectionGrouping.compassName(359), "北")
        XCTAssertEqual(StationDirectionGrouping.compassName(88), "東")
        XCTAssertEqual(StationDirectionGrouping.compassName(135), "東南")
        XCTAssertEqual(StationDirectionGrouping.compassName(268), "西")
        XCTAssertEqual(StationDirectionGrouping.compassName(-45), "西北")
    }

    func testSplitsEastAndWestbound() {
        let stops = [
            stop("307", dir: 0, heading: 85, next: "忠孝復興"),
            stop("307", dir: 1, heading: 268, next: "忠孝新生"),
            stop("262", dir: 0, heading: 95, next: "忠孝復興"),
            stop("232", dir: 1, heading: 80, next: "忠孝復興"),
            stop("670", dir: 0, heading: 275, next: "忠孝新生"),
        ]
        let groups = StationDirectionGrouping.group(stops)
        XCTAssertEqual(groups.map(\.title), ["往東", "往西"])
        XCTAssertEqual(Set(groups[0].stops.map(\.route.name)), ["307", "262", "232"])
        XCTAssertEqual(Set(groups[1].stops.map(\.route.name)), ["307", "670"])
        XCTAssertEqual(groups[0].nextStopName, "忠孝復興")
        XCTAssertEqual(groups[1].nextStopName, "忠孝新生")
        // 同一條路線的去、返程分在不同方向
        XCTAssertEqual(groups[0].stops.first { $0.route.name == "307" }?.direction, 0)
        XCTAssertEqual(groups[1].stops.first { $0.route.name == "307" }?.direction, 1)
    }

    func testHeadingsAcrossNorthBoundaryStayTogether() {
        let groups = StationDirectionGrouping.group([stop("1", heading: 350), stop("2", heading: 10),
                                                     stop("3", heading: 175)])
        XCTAssertEqual(groups.map(\.title), ["往北", "往南"])
        XCTAssertEqual(groups[0].stops.count, 2)
    }

    func testSingleDirectionIsNotSplit() {
        let groups = StationDirectionGrouping.group([stop("1", heading: 90), stop("2", heading: 100)])
        XCTAssertEqual(groups.count, 1)
        XCTAssertEqual(groups[0].stops.count, 2)
    }

    func testFallsBackToSignSideWithoutHeadings() {
        let north = GeoPoint(lat: 25.04640, lon: 121.5175)
        let south = GeoPoint(lat: 25.04610, lon: 121.5175)
        let groups = StationDirectionGrouping.group([stop("1", sign: north), stop("2", sign: south),
                                                     stop("3", sign: north)])
        XCTAssertEqual(groups.map(\.title), ["北側站牌", "南側站牌"])
        XCTAssertNil(groups[0].bearing, "依站牌位置分組不知道行進方向，不畫箭頭")
        XCTAssertEqual(groups[0].stops.count, 2)
    }

    func testTravelInfoUsesNextStop() {
        let stops = [
            BusStop(id: "a", name: "A", location: GeoPoint(lat: 25.0, lon: 121.50), sequence: 1),
            BusStop(id: "b", name: "B", location: GeoPoint(lat: 25.0, lon: 121.51), sequence: 2),
            BusStop(id: "c", name: "C", location: GeoPoint(lat: 25.0, lon: 121.52), sequence: 3),
        ]
        let mid = StationDirectionGrouping.travelInfo(stops: stops, at: 1)
        XCTAssertEqual(mid.heading ?? -1, 90, accuracy: 1)
        XCTAssertEqual(mid.next, "C")
        let last = StationDirectionGrouping.travelInfo(stops: stops, at: 2)
        XCTAssertEqual(last.heading ?? -1, 90, accuracy: 1)
        XCTAssertNil(last.next)
    }

    /// 真實資料：307 去、返程經過同一站位時，應分在不同方向
    func testRealDataSplits307Directions() throws {
        let data = try TPParser.buildStatic(routeData: Fixture.data("tp_route.json"),
                                            stopData: Fixture.data("tp_stop.json"),
                                            locationData: Fixture.data("tp_location.json"))
        let go = try XCTUnwrap(data.stopsByRoute[16111]?[0])
        let back = Set(try XCTUnwrap(data.stopsByRoute[16111]?[1]).map(\.name))
        var checked = 0
        for s in go.dropFirst(3).dropLast(3) where back.contains(s.name) {
            let stations = TaipeiOpenDataProvider.nearby(point: s.location, radius: 150, data: data)
            guard let station = stations.first(where: { $0.name == s.name }) else { continue }
            let mine = station.stops.filter { $0.route.providerID == "16111" }
            guard Set(mine.map(\.direction)) == [0, 1] else { continue }
            XCTAssertTrue(station.stops.allSatisfy { $0.heading != nil || $0.signLocation != nil })
            let groups = StationDirectionGrouping.group(station.stops)
            let g0 = groups.first { $0.stops.contains { $0.route.providerID == "16111" && $0.direction == 0 } }
            let g1 = groups.first { $0.stops.contains { $0.route.providerID == "16111" && $0.direction == 1 } }
            XCTAssertNotEqual(g0?.id, g1?.id, "\(s.name)：307 去返程應分開，groups=\(groups.map(\.title))")
            checked += 1
            if checked >= 5 { break }
        }
        XCTAssertGreaterThan(checked, 0)
    }

    func testSameDirectionSplitByNextStop() {
        func stop(_ id: String, next: String?) -> StationRouteStop {
            StationRouteStop(route: BusRoute(source: .tdx, providerID: id, name: id, departure: "", destination: "", city: "Taipei", cityName: "", operatorName: ""),
                             stopID: id, stopName: "士林國中", direction: 0, heading: 90, nextStopName: next)
        }
        let stops = [stop("1", next: "士林"), stop("2", next: "捷運士林站(中正)"), stop("3", next: "捷運士林站(中正)"),
                     stop("4", next: nil), stop("5", next: " 士林 ")]
        let groups = StationDirectionGrouping.byNextStop(stops)
        // 路線多的排前面（兩個並列時依名稱），下一站不明放最後；前後空白不影響
        XCTAssertEqual(groups.map(\.nextStopName), ["士林", "捷運士林站(中正)", nil])
        XCTAssertEqual(groups.map { $0.stops.map(\.stopID) }, [["1", "5"], ["2", "3"], ["4"]])
    }
}

