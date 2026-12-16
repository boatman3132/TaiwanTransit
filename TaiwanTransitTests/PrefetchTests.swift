import XCTest
@testable import TaiwanTransit

/// 預先下載：要下載哪些資料、高鐵從整天時刻表找起訖站班次。
final class PrefetchTests: XCTestCase {
    private func route(_ id: String, source: BusSource = .tdx) -> BusRoute {
        BusRoute(source: source, providerID: id, name: id, departure: "", destination: "",
                 city: "Taipei", cityName: "臺北市", operatorName: "")
    }

    private func favorite(_ route: BusRoute, stop: String) -> FavoriteItem {
        FavoriteItem(id: UUID(), groupID: UUID(), route: route, stopID: stop, stopName: stop, direction: 0, addedAt: Date())
    }

    private func saved(_ system: RailSystem, _ from: String, _ to: String, isDefault: Bool = false) -> SavedRailRoute {
        SavedRailRoute(system: system, from: RailStation(id: from, name: from), to: RailStation(id: to, name: to), isDefault: isDefault)
    }

    func testPlanDedupesFavoriteRoutesAndSkipsTaipeiOpenData() {
        let favorites = [
            favorite(route("TPE307"), stop: "A"),
            favorite(route("TPE307"), stop: "B"),
            favorite(route("12345", source: .taipeiOpenData), stop: "C"),
            favorite(route("NWT915"), stop: "D"),
        ]
        let plan = TDXPrefetcher.plan(favorites: favorites, cities: [.Taipei], savedRail: [:])
        XCTAssertEqual(plan.busRoutes.map(\.providerID), ["TPE307", "NWT915"], "同路線只下載一次；臺北開放資料來源的不必下載")
        XCTAssertEqual(plan.cities, [.Taipei])
    }

    func testPlanPutsDefaultRailRouteFirstAndLimitsCount() {
        let tra = [saved(.tra, "1", "2"), saved(.tra, "3", "4"), saved(.tra, "5", "6"), saved(.tra, "7", "8", isDefault: true)]
        let plan = TDXPrefetcher.plan(favorites: [], cities: [], savedRail: [.tra: tra, .thsr: [saved(.thsr, "1000", "1070")]])
        XCTAssertEqual(plan.railRoutes.count, TDXPrefetcher.maxRailRoutes + 1)
        XCTAssertEqual(plan.railRoutes.first?.from.id, "7", "預設路線排第一")
        XCTAssertEqual(plan.railRoutes.last?.system, .thsr)
    }

    func testTHSRTripsFromDailyTimetable() {
        func stop(_ id: String, _ arr: String?, _ dep: String?) -> THSRStopTime {
            THSRStopTime(stationID: id, arrival: arr, departure: dep)
        }
        let south = THSRTrain(trainNo: "803", direction: 0, stops: [
            stop("1000", nil, "08:00"), stop("1010", "08:08", "08:10"), stop("1040", "08:50", "08:52"), stop("1070", "09:35", nil),
        ], note: nil)
        let north = THSRTrain(trainNo: "802", direction: 1, stops: [
            stop("1070", nil, "07:00"), stop("1040", "07:45", "07:47"), stop("1000", "08:35", nil),
        ], note: "加開")
        let express = THSRTrain(trainNo: "601", direction: 0, stops: [
            stop("1000", nil, "07:30"), stop("1070", "09:00", nil),
        ], note: nil)
        let trips = TDXRailMapper.thsrTrips([south, north, express], from: "1010", to: "1040")
        XCTAssertEqual(trips.map(\.trainNo), ["803"], "只有停靠起站、且起站在訖站之前的班次")
        XCTAssertEqual(trips.first?.departureTime, "08:10")
        XCTAssertEqual(trips.first?.arrivalTime, "08:50")
        XCTAssertEqual(trips.first?.endingStation, "左營")

        let northTrips = TDXRailMapper.thsrTrips([south, north, express], from: "1070", to: "1000")
        XCTAssertEqual(northTrips.map(\.trainNo), ["802"])
        XCTAssertEqual(northTrips.first?.note, "加開")

        let both = TDXRailMapper.thsrTrips([south, north, express], from: "1000", to: "1070")
        XCTAssertEqual(both.map(\.trainNo), ["601", "803"], "依發車時間排序")
    }

    func testTHSRStopNamesAfterStation() {
        let train = THSRTrain(trainNo: "803", direction: 0, stops: [
            THSRStopTime(stationID: "1000", arrival: nil, departure: "08:00"),
            THSRStopTime(stationID: "1010", arrival: "08:08", departure: "08:10"),
            THSRStopTime(stationID: "1040", arrival: "08:50", departure: "08:52"),
            THSRStopTime(stationID: "1070", arrival: "09:35", departure: nil),
        ], note: nil)
        XCTAssertEqual(train.stopNames(after: "1010"), [THSRLine.name(of: "1040"), "左營"], "只列本站之後的站")
        XCTAssertEqual(train.stopNames(after: "1070"), [], "終點站之後沒有站")
        XCTAssertEqual(train.stopNames(after: "9999"), train.stopNames, "不停靠本站時列出全部")
    }
}
