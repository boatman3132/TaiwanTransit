import XCTest
@testable import TaiwanTransit

final class ShortTurnRoutesTests: XCTestCase {
    private func route(_ name: String, id: String? = nil, city: String = "Taipei", source: BusSource = .tdx) -> BusRoute {
        BusRoute(source: source, providerID: id ?? "TPE\(name)", name: name, departure: "", destination: "",
                 city: city, cityName: "", operatorName: "")
    }

    private func stop(_ id: String, _ name: String, lat: Double, station: String? = nil) -> BusStop {
        BusStop(id: id, name: name, location: GeoPoint(lat: lat, lon: 121.5), sequence: 0, stationID: station)
    }

    func testCollapseHidesShortTurnWhenMainLineListed() {
        let list = [route("紅7"), route("紅7區"), route("紅70"), route("紅25區")]
        XCTAssertEqual(ShortTurnRoutes.collapse(list).map(\.name), ["紅7", "紅70", "紅25區"],
                       "主線在結果裡才隱藏區間車；只有區間車時照常顯示")
    }

    func testCollapseKeepsNamesThatOnlyEndWithDistrict() {
        // 「…園區」不是區間車：沒有「五股-內湖科技園」這條主線
        let list = [route("五股-內湖科技園區"), route("307")]
        XCTAssertEqual(ShortTurnRoutes.collapse(list).count, 2)
    }

    func testCollapseRequiresSameCity() {
        let list = [route("綠1", city: "Taipei"), route("綠1區", city: "NewTaipei")]
        XCTAssertEqual(ShortTurnRoutes.collapse(list).count, 2)
    }

    func testFindShortTurnRoute() {
        let main = route("紅7")
        let list = [route("紅7"), route("紅70"), route("紅7區", city: "NewTaipei"), route("紅7區", id: "TPE11202")]
        XCTAssertEqual(ShortTurnRoutes.shortTurn(of: main, in: list)?.providerID, "TPE11202")
        XCTAssertNil(ShortTurnRoutes.shortTurn(of: route("307"), in: list))
    }

    /// 紅7 去程往社子、紅7區 去程往劍潭：要用站序找出方向一致的那一個。
    func testDirectionMatchUsesStopOrderNotDirectionNumber() {
        let mainOut = RouteDirection(direction: 0, headsign: "往社子", stops: [
            stop("m1", "捷運劍潭站", lat: 25.084),
            stop("m2", "士林國小", lat: 25.088),
            stop("m3", "葫蘆國小", lat: 25.092),
            stop("m4", "社子", lat: 25.096),
        ], shape: [])
        // 區間車兩個方向的站名相同（對向同名站），只有順序不同
        let subToJiantan = RouteDirection(direction: 0, headsign: "往捷運劍潭站", stops: [
            stop("s1", "葫蘆國小", lat: 25.0921),
            stop("s2", "士林國小", lat: 25.0881),
            stop("s3", "捷運劍潭站", lat: 25.0841),
        ], shape: [])
        let subToShezi = RouteDirection(direction: 1, headsign: "往社子", stops: [
            stop("t1", "捷運劍潭站", lat: 25.0839),
            stop("t2", "士林國小", lat: 25.0879),
            stop("t3", "葫蘆國小", lat: 25.0919),
        ], shape: [])
        let m = ShortTurnRoutes.match(mainOut, in: [subToJiantan, subToShezi])
        XCTAssertEqual(m?.direction, 1)
        XCTAssertEqual(m?.stops, ["m1": "t1", "m2": "t2", "m3": "t3"], "社子站區間車沒停")
    }

    func testSameNameFarAwayIsNotSameStop() {
        let a = stop("a", "市政府", lat: 25.04)
        let b = stop("b", "市政府", lat: 25.10)
        XCTAssertFalse(ShortTurnRoutes.isSameStop(a, b))
        let c = stop("c", "不同名", lat: 25.04, station: "123")
        let d = stop("d", "改名了", lat: 25.04, station: "123")
        XCTAssertTrue(ShortTurnRoutes.isSameStop(c, d), "同站位代碼就算同一站")
    }

    func testLinkMapsVehiclesToMainLine() throws {
        let main = RouteDetail(route: route("紅7"), directions: [
            RouteDirection(direction: 0, headsign: "往社子", stops: [
                stop("m1", "A", lat: 25.00), stop("m2", "B", lat: 25.01), stop("m3", "C", lat: 25.02),
            ], shape: []),
        ])
        let sub = RouteDetail(route: route("紅7區"), directions: [
            RouteDirection(direction: 1, headsign: "往C", stops: [
                stop("s1", "A", lat: 25.00), stop("s2", "B", lat: 25.01),
            ], shape: []),
            RouteDirection(direction: 0, headsign: "往A", stops: [
                stop("r1", "B", lat: 25.0101), stop("r2", "A", lat: 25.0001),
            ], shape: []),
        ])
        let link = try XCTUnwrap(ShortTurnLink(route: sub.route, main: main, shortTurn: sub))
        XCTAssertEqual(link.shortTurnStopID(direction: 0, mainStopID: "m2"), "s2")
        XCTAssertNil(link.shortTurnStopID(direction: 0, mainStopID: "m3"))

        let buses = [
            BusVehicle(plate: "AAA", direction: 1, location: nil, stopID: "s1", isAtStop: true, isAccessible: false, heading: nil),
            BusVehicle(plate: "BBB", direction: 0, location: nil, stopID: "r1", isAtStop: true, isAccessible: false, heading: nil),
        ]
        let mapped = link.mainLineVehicles(buses)
        XCTAssertEqual(mapped.map(\.plate), ["AAA"], "方向對不上主線的區間車略過")
        XCTAssertEqual(mapped.first?.direction, 0)
        XCTAssertEqual(mapped.first?.stopID, "m1")
    }

    func testNoLinkWhenNothingMatches() {
        let main = RouteDetail(route: route("1"), directions: [
            RouteDirection(direction: 0, headsign: "", stops: [stop("m1", "A", lat: 25), stop("m2", "B", lat: 25.01)], shape: []),
        ])
        let sub = RouteDetail(route: route("1區"), directions: [
            RouteDirection(direction: 0, headsign: "", stops: [stop("s1", "X", lat: 24), stop("s2", "Y", lat: 24.01)], shape: []),
        ])
        XCTAssertNil(ShortTurnLink(route: sub.route, main: main, shortTurn: sub))
    }

    // MARK: - 收藏時同站一起加入

    private func stationStop(_ r: BusRoute, _ id: String, direction: Int, heading: Double?, next: String?) -> StationRouteStop {
        StationRouteStop(route: r, stopID: id, stopName: "士林國小", direction: direction, heading: heading,
                         nextStopName: next, signLocation: GeoPoint(lat: 25.09, lon: 121.52))
    }

    func testStationCompanionPicksSameTravelDirection() {
        let main = route("紅7"), sub = route("紅7區", id: "TPE11202")
        let mainOut = stationStop(main, "a", direction: 0, heading: 10, next: "葫蘆國小")
        let subSame = stationStop(sub, "b", direction: 1, heading: 15, next: "葫蘆國小")
        let subOpposite = stationStop(sub, "c", direction: 0, heading: 190, next: "捷運劍潭站")
        let other = stationStop(route("紅70"), "d", direction: 0, heading: 10, next: "葫蘆國小")
        let all = [mainOut, subSame, subOpposite, other]
        XCTAssertEqual(ShortTurnRoutes.companion(of: mainOut, in: all)?.id, subSame.id)
        XCTAssertEqual(ShortTurnRoutes.companion(of: subSame, in: all)?.id, mainOut.id, "從區間車收藏也會帶上主線")
        XCTAssertNil(ShortTurnRoutes.companion(of: other, in: all))
    }

    func testStationCompanionWithoutHeadingUsesNextStop() {
        let main = route("紅7"), sub = route("紅7區", id: "TPE11202")
        let m = stationStop(main, "a", direction: 0, heading: nil, next: "葫蘆國小")
        let wrong = stationStop(sub, "c", direction: 0, heading: nil, next: "捷運劍潭站")
        let right = stationStop(sub, "b", direction: 1, heading: nil, next: "葫蘆國小")
        XCTAssertEqual(ShortTurnRoutes.companion(of: m, in: [m, wrong, right])?.id, right.id)
    }

    func testLinkShortTurnStopForFavorites() throws {
        let main = RouteDetail(route: route("紅7"), directions: [
            RouteDirection(direction: 0, headsign: "", stops: [
                stop("m1", "A", lat: 25.00), stop("m2", "B", lat: 25.01),
            ], shape: []),
        ])
        let sub = RouteDetail(route: route("紅7區"), directions: [
            RouteDirection(direction: 1, headsign: "", stops: [
                stop("s1", "A", lat: 25.0001), stop("s2", "B", lat: 25.0101),
            ], shape: []),
        ])
        let link = try XCTUnwrap(ShortTurnLink(route: sub.route, main: main, shortTurn: sub))
        let found = try XCTUnwrap(link.shortTurnStop(direction: 0, mainStopID: "m2"))
        XCTAssertEqual(found.stop.id, "s2")
        XCTAssertEqual(found.direction, 1)
    }

    // MARK: - 地圖深淺分段

    /// 一條往北直走的線（每 0.001 度一個點）上的站
    private func line(_ n: Int) -> [GeoPoint] { (0..<n).map { GeoPoint(lat: 25.0 + Double($0) * 0.001, lon: 121.5) } }
    private func s(_ id: String, at i: Int) -> BusStop { stop(id, id, lat: 25.0 + Double(i) * 0.001) }

    func testMapSegmentsSplitAtShortTurnEnd() throws {
        // 主線 A B C D E；區間車只開 A～C
        let mainStops = [s("A", at: 0), s("B", at: 2), s("C", at: 4), s("D", at: 6), s("E", at: 8)]
        let subStops = [s("a", at: 0), s("b", at: 2), s("c", at: 4)]
        let seg = try XCTUnwrap(ShortTurnRoutes.mapSegments(
            mainPath: line(9), mainStops: mainStops, subPath: line(5), subStops: subStops,
            match: ["A": "a", "B": "b", "C": "c"]))
        XCTAssertEqual(seg.covered.count, 1)
        XCTAssertEqual(seg.mainOnly.count, 1)
        XCTAssertEqual(seg.covered[0].first?.lat ?? 0, 25.0, accuracy: 1e-6)
        XCTAssertEqual(seg.covered[0].last?.lat ?? 0, 25.004, accuracy: 1e-6, "深色到區間車最後一站為止")
        XCTAssertEqual(seg.mainOnly[0].first?.lat ?? 0, 25.004, accuracy: 1e-6)
        XCTAssertEqual(seg.mainOnly[0].last?.lat ?? 0, 25.008, accuracy: 1e-6)
        XCTAssertEqual(seg.servedStopIDs, ["A", "B", "C"])
        XCTAssertTrue(seg.detours.isEmpty)
    }

    func testMapSegmentsShortTurnInMiddle() throws {
        // 區間車只開中段 B～D：頭尾兩段淺色
        let mainStops = [s("A", at: 0), s("B", at: 2), s("C", at: 4), s("D", at: 6), s("E", at: 8)]
        let subStops = [s("b", at: 2), s("c", at: 4), s("d", at: 6)]
        let seg = try XCTUnwrap(ShortTurnRoutes.mapSegments(
            mainPath: line(9), mainStops: mainStops, subPath: [], subStops: subStops,
            match: ["B": "b", "C": "c", "D": "d"]))
        XCTAssertEqual(seg.covered.count, 1)
        XCTAssertEqual(seg.mainOnly.count, 2)
    }

    func testMapSegmentsDetourWhenShortTurnLeavesMainLine() throws {
        // 區間車 B → x（主線沒有的站）→ C：主線 B～C 不算區間車有開，另外畫繞行段
        let mainStops = [s("A", at: 0), s("B", at: 2), s("C", at: 4)]
        let x = BusStop(id: "x", name: "x", location: GeoPoint(lat: 25.003, lon: 121.51), sequence: 0, stationID: nil)
        let subStops = [s("a", at: 0), s("b", at: 2), x, s("c", at: 4)]
        let seg = try XCTUnwrap(ShortTurnRoutes.mapSegments(
            mainPath: line(5), mainStops: mainStops, subPath: [], subStops: subStops,
            match: ["A": "a", "B": "b", "C": "c"]))
        XCTAssertEqual(seg.covered.count, 1, "A～B 有開")
        XCTAssertEqual(seg.mainOnly.count, 1, "B～C 區間車繞走別條路")
        XCTAssertEqual(seg.detours.count, 1)
        XCTAssertEqual(seg.detours[0].count, 3, "b → x → c")
    }
}
