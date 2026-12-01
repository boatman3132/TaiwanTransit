import XCTest
@testable import TaiwanTransit

/// 首頁自動更新：推薦頁只更新有到站提醒的收藏站牌，收藏群組分頁全部更新。
final class HomeRefreshTests: XCTestCase {
    private func item(_ stop: String) -> FavoriteItem {
        let route = BusRoute(source: .tdx, providerID: "TPE307", name: "307", departure: "", destination: "",
                             city: "Taipei", cityName: "臺北市", operatorName: "")
        return FavoriteItem(id: UUID(), groupID: UUID(), route: route, stopID: stop, stopName: stop, direction: 0, addedAt: Date())
    }

    func testRecommendTabOnlyRefreshesStopsWithReminders() {
        let all = [item("A"), item("B"), item("C")]
        let refreshed = HomeViewModel.itemsToRefresh(all, onRecommend: true) { $0.stopID == "B" }
        XCTAssertEqual(refreshed.map(\.stopID), ["B"])
    }

    func testRecommendTabWithoutRemindersMakesNoRequests() {
        let refreshed = HomeViewModel.itemsToRefresh([item("A"), item("B")], onRecommend: true) { _ in false }
        XCTAssertTrue(refreshed.isEmpty, "沒有提醒就不查詢")
    }

    func testFavoriteGroupTabsRefreshEverything() {
        let all = [item("A"), item("B")]
        let refreshed = HomeViewModel.itemsToRefresh(all, onRecommend: false) { _ in false }
        XCTAssertEqual(refreshed.map(\.stopID), ["A", "B"])
    }
}

/// 公車路線動態：定位到使用者附近最近的站牌。
final class NearestBusStopTests: XCTestCase {
    private func stop(_ id: String, _ lat: Double, _ lon: Double) -> BusStop {
        BusStop(id: id, name: id, location: GeoPoint(lat: lat, lon: lon), sequence: 0, stationID: nil)
    }

    func testPicksNearestStopWithinRange() {
        let dir = RouteDirection(direction: 0, headsign: "往故宮", stops: [
            stop("A", 25.060, 121.490), stop("B", 25.090, 121.520), stop("C", 25.100, 121.548),
        ], shape: [])
        let user = GeoPoint(lat: 25.0905, lon: 121.5195)
        XCTAssertEqual(RouteDetailViewModel.nearestStop(in: dir, to: user)?.id, "B")
    }

    func testFarAwayUserGetsNoStop() {
        let dir = RouteDirection(direction: 0, headsign: "", stops: [stop("A", 25.060, 121.490)], shape: [])
        XCTAssertNil(RouteDetailViewModel.nearestStop(in: dir, to: GeoPoint(lat: 22.63, lon: 120.30)), "人在高雄時不定位")
    }
}

/// 公車路線動態：換方向時維持已定位的站（換成對向的同一站）。
final class DirectionSwitchFocusTests: XCTestCase {
    private func stop(_ id: String, _ name: String, _ lat: Double, _ lon: Double) -> BusStop {
        BusStop(id: id, name: name, location: GeoPoint(lat: lat, lon: lon), sequence: 0, stationID: nil)
    }

    private let outbound = RouteDirection(direction: 0, headsign: "往撫遠街", stops: [
        BusStop(id: "o1", name: "新月橋", location: GeoPoint(lat: 25.0200, lon: 121.4600), sequence: 1, stationID: nil),
        BusStop(id: "o2", name: "板橋國中", location: GeoPoint(lat: 25.0250, lon: 121.4650), sequence: 2, stationID: nil),
        BusStop(id: "o3", name: "港尾", location: GeoPoint(lat: 25.0300, lon: 121.4700), sequence: 3, stationID: nil),
    ], shape: [])

    private let inbound = RouteDirection(direction: 1, headsign: "往板橋", stops: [
        BusStop(id: "i1", name: "港尾", location: GeoPoint(lat: 25.0301, lon: 121.4702), sequence: 1, stationID: nil),
        BusStop(id: "i2", name: "板橋國中(對面)", location: GeoPoint(lat: 25.0251, lon: 121.4652), sequence: 2, stationID: nil),
        BusStop(id: "i3", name: "新月橋", location: GeoPoint(lat: 25.0201, lon: 121.4601), sequence: 3, stationID: nil),
    ], shape: [])

    func testSameNameStopIsTheCounterpart() {
        XCTAssertEqual(RouteDetailViewModel.counterpart(of: outbound.stops[0], in: inbound)?.id, "i3")
        XCTAssertEqual(RouteDetailViewModel.counterpart(of: outbound.stops[2], in: inbound)?.id, "i1")
    }

    func testNearbyStopWhenNameDiffers() {
        XCTAssertEqual(RouteDetailViewModel.counterpart(of: outbound.stops[1], in: inbound)?.id, "i2", "名稱不同時找附近的對向站")
    }

    func testSameStationIDWins() {
        let a = BusStop(id: "a", name: "甲", location: GeoPoint(lat: 25.0, lon: 121.5), sequence: 1, stationID: "S1")
        let dir = RouteDirection(direction: 1, headsign: "", stops: [
            BusStop(id: "x", name: "甲", location: GeoPoint(lat: 25.1, lon: 121.6), sequence: 1, stationID: "S9"),
            BusStop(id: "y", name: "乙", location: GeoPoint(lat: 25.0, lon: 121.5), sequence: 2, stationID: "S1"),
        ], shape: [])
        XCTAssertEqual(RouteDetailViewModel.counterpart(of: a, in: dir)?.id, "y")
    }

    func testNoCounterpartFarAway() {
        let far = stop("f", "不存在的站", 25.20, 121.60)
        XCTAssertNil(RouteDetailViewModel.counterpart(of: far, in: inbound))
    }

    @MainActor
    func testSwitchingDirectionKeepsTheSelectedStop() {
        let route = BusRoute(source: .taipeiOpenData, providerID: "307", name: "307", departure: "板橋", destination: "撫遠街",
                             city: "Taipei", cityName: "臺北市", operatorName: "")
        let model = RouteDetailViewModel(route: route, focusStopID: nil, direction: nil)
        model.detail = RouteDetail(route: route, directions: [outbound, inbound])
        model.focusStopID = "o1"

        model.selectDirection(1, userLocation: nil)
        XCTAssertEqual(model.directionIndex, 1)
        XCTAssertEqual(model.focusStopID, "i3", "換到返程後仍定位在新月橋")

        model.switchDirection(userLocation: nil)
        XCTAssertEqual(model.directionIndex, 0)
        XCTAssertEqual(model.focusStopID, "o1", "換回去程後回到原本的新月橋")
    }

    @MainActor
    func testSwitchingWithoutSelectionUsesNearestStopToUser() {
        let route = BusRoute(source: .taipeiOpenData, providerID: "307", name: "307", departure: "板橋", destination: "撫遠街",
                             city: "Taipei", cityName: "臺北市", operatorName: "")
        let model = RouteDetailViewModel(route: route, focusStopID: nil, direction: nil)
        model.detail = RouteDetail(route: route, directions: [outbound, inbound])

        model.selectDirection(1, userLocation: GeoPoint(lat: 25.0302, lon: 121.4703))
        XCTAssertEqual(model.focusStopID, "i1")
    }
}

/// 地圖上的公車：指針尖端的行駛方向。
final class BusTravelBearingTests: XCTestCase {
    private func stop(_ id: String, _ lat: Double, _ lon: Double) -> BusStop {
        BusStop(id: id, name: id, location: GeoPoint(lat: lat, lon: lon), sequence: 0, stationID: nil)
    }

    func testGeoBearing() {
        let o = GeoPoint(lat: 25.0, lon: 121.5)
        XCTAssertEqual(o.bearing(to: GeoPoint(lat: 25.01, lon: 121.5)), 0, accuracy: 0.5, "往北")
        XCTAssertEqual(o.bearing(to: GeoPoint(lat: 25.0, lon: 121.51)), 90, accuracy: 0.5, "往東")
        XCTAssertEqual(o.bearing(to: GeoPoint(lat: 24.99, lon: 121.5)), 180, accuracy: 0.5, "往南")
        XCTAssertEqual(o.bearing(to: GeoPoint(lat: 25.0, lon: 121.49)), 270, accuracy: 0.5, "往西")
    }

    /// 往東走、到中間轉往北的路線
    private let stops = [
        BusStop(id: "A", name: "A", location: GeoPoint(lat: 25.000, lon: 121.500), sequence: 1, stationID: nil),
        BusStop(id: "B", name: "B", location: GeoPoint(lat: 25.000, lon: 121.505), sequence: 2, stationID: nil),
        BusStop(id: "C", name: "C", location: GeoPoint(lat: 25.000, lon: 121.510), sequence: 3, stationID: nil),
        BusStop(id: "D", name: "D", location: GeoPoint(lat: 25.005, lon: 121.510), sequence: 4, stationID: nil),
        BusStop(id: "E", name: "E", location: GeoPoint(lat: 25.010, lon: 121.510), sequence: 5, stationID: nil),
    ]
    private var shape: [GeoPoint] {
        [GeoPoint(lat: 25.000, lon: 121.500), GeoPoint(lat: 25.000, lon: 121.510), GeoPoint(lat: 25.010, lon: 121.510)]
    }

    func testBearingFollowsRouteShape() {
        let dir = RouteDirection(direction: 0, headsign: "", stops: stops, shape: shape)
        let path = RouteDetailViewModel.orientedPath(of: dir)
        let east = RouteDetailViewModel.travelBearing(at: GeoPoint(lat: 25.0001, lon: 121.503), stopID: nil, heading: nil,
                                                      path: path, stops: stops)
        XCTAssertEqual(east ?? -1, 90, accuracy: 1, "東西向那段要朝東")
        let north = RouteDetailViewModel.travelBearing(at: GeoPoint(lat: 25.006, lon: 121.5101), stopID: nil, heading: nil,
                                                       path: path, stops: stops)
        XCTAssertEqual(north ?? -1, 0, accuracy: 1, "轉彎後那段要朝北")
    }

    func testReversedShapeIsOrientedByStops() {
        // TDX 線型點序和行駛方向相反時，要倒過來
        let dir = RouteDirection(direction: 0, headsign: "", stops: stops, shape: shape.reversed())
        let path = RouteDetailViewModel.orientedPath(of: dir)
        XCTAssertEqual(path.first, shape.first)
        let east = RouteDetailViewModel.travelBearing(at: GeoPoint(lat: 25.0001, lon: 121.503), stopID: nil, heading: nil,
                                                      path: path, stops: stops)
        XCTAssertEqual(east ?? -1, 90, accuracy: 1)
    }

    func testFallsBackToNextStopThenHeading() {
        // 離線型太遠（或沒有線型）：改用公車所在站往下一站的方向
        let far = GeoPoint(lat: 25.05, lon: 121.55)
        let byStop = RouteDetailViewModel.travelBearing(at: far, stopID: "C", heading: 200, path: shape, stops: stops)
        XCTAssertEqual(byStop ?? -1, 0, accuracy: 1, "C → D 朝北")
        let byHeading = RouteDetailViewModel.travelBearing(at: far, stopID: nil, heading: 200, path: [], stops: stops)
        XCTAssertEqual(byHeading, 200, "最後才用車機方位角")
    }
}
