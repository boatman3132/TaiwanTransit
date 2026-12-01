import XCTest
@testable import TaiwanTransit

/// 雙北分流：TDX 代碼 ↔ 開放資料代碼轉換、站序與附近站牌轉成 TDX 格式、新北 YouBike 解析。
final class TwinCityOpenDataTests: XCTestCase {
    private func loadStatic() throws -> TPStaticData {
        try TPParser.buildStatic(routeData: Fixture.data("tp_route.json"),
                                 stopData: Fixture.data("tp_stop.json"),
                                 locationData: Fixture.data("tp_location.json"))
    }

    private func tdxRoute307() throws -> BusRoute {
        TwinCityBus.tdxRoute(try XCTUnwrap(loadStatic().routes[16111]), city: .Taipei)
    }

    func testTargetMapping() {
        let tpe = TwinCityBus.target(uid: "TPE16111")
        XCTAssertEqual(tpe?.city, .Taipei)
        XCTAssertEqual(tpe?.id, 16111)
        XCTAssertTrue(tpe?.store === TaipeiOpenDataStore.shared)

        let nwt = TwinCityBus.target(uid: "NWT10511")
        XCTAssertEqual(nwt?.city, .NewTaipei)
        XCTAssertEqual(nwt?.id, 10511)
        XCTAssertTrue(nwt?.store === TaipeiOpenDataStore.newTaipei)

        XCTAssertNil(TwinCityBus.target(uid: "KHH100"), "雙北以外仍查 TDX")
        XCTAssertNil(TwinCityBus.target(uid: "THB1817"), "公路客運仍查 TDX")
        XCTAssertNil(TwinCityBus.target(uid: "TPEabc"), "代碼不是數字就不分流")

        XCTAssertEqual(TwinCityBus.rawID("TPE123", city: .Taipei), 123)
        XCTAssertNil(TwinCityBus.rawID("NWT123", city: .Taipei))
    }

    func testRouteConvertedToTDXFormat() throws {
        let route = try tdxRoute307()
        XCTAssertEqual(route.source, .tdx)
        XCTAssertEqual(route.providerID, "TPE16111")
        XCTAssertEqual(route.city, "Taipei")
        XCTAssertEqual(route.cityName, "臺北市")
        XCTAssertEqual(route.name, "307")
        XCTAssertEqual(TDXCity(uid: route.providerID), .Taipei)
        XCTAssertTrue(route.details.contains { $0.title == "營運業者" }, "保留開放資料的首末班、業者等資訊")
    }

    func testDirectionsUseTDXStopIDs() throws {
        let data = try loadStatic()
        let route = try tdxRoute307()
        let target = try XCTUnwrap(TwinCityBus.target(uid: route.providerID))
        let dirs = try XCTUnwrap(TwinCityBus.directions(for: route, target: target, data: data))
        XCTAssertEqual(dirs.map(\.direction), [0, 1])
        XCTAssertEqual(dirs[0].headsign, "往撫遠街")
        XCTAssertEqual(dirs[1].headsign, "往板橋")
        for d in dirs {
            XCTAssertTrue(d.stops.allSatisfy { $0.id.hasPrefix("TPE") && Int($0.id.dropFirst(3)) != nil })
            XCTAssertEqual(d.stops.map(\.sequence), d.stops.map(\.sequence).sorted())
            XCTAssertGreaterThan(d.shape.count, 2)
        }
        // 開放資料到站時間的 key 轉回來要對得上站序
        let raw = try XCTUnwrap(data.stopsByRoute[16111]?[0]?.first?.id)
        XCTAssertEqual(dirs[0].stops.first?.id, "TPE" + raw)

        let missing = try XCTUnwrap(TwinCityBus.target(uid: "TPE99999999"))
        XCTAssertNil(TwinCityBus.directions(for: route, target: missing, data: data), "開放資料沒有的路線交給 TDX")
    }

    func testApplyShapesKeepsStopsAndFallsBack() throws {
        let stops = [BusStop(id: "TPE1", name: "A", location: GeoPoint(lat: 25.0, lon: 121.5), sequence: 1, stationID: nil),
                     BusStop(id: "TPE2", name: "B", location: GeoPoint(lat: 25.1, lon: 121.6), sequence: 2, stationID: nil)]
        let dirs = [RouteDirection(direction: 0, headsign: "往B", stops: stops, shape: stops.map(\.location)),
                    RouteDirection(direction: 1, headsign: "往A", stops: stops.reversed(), shape: stops.reversed().map(\.location))]
        let shapes = try HTTPClient.decode([TDXRaw.Shape].self, from: Data(
            #"[{"Direction":0,"Geometry":"LINESTRING(121.5 25.0, 121.55 25.05, 121.6 25.1)"}]"#.utf8))
        let result = TDXBusProvider.applyShapes(shapes, to: dirs)
        XCTAssertEqual(result[0].shape.count, 3, "有線型就用 TDX 線型")
        XCTAssertEqual(result[1].shape.count, 2, "沒有線型的方向維持站牌連線")
        XCTAssertEqual(result[0].stops, stops)
    }

    func testNearbyStationsConvertedAndMerged() throws {
        let data = try loadStatic()
        let anyStop = try XCTUnwrap(data.stopsByRoute[16111]?[0]?[10])
        let taipei = TaipeiOpenDataProvider.nearby(point: anyStop.location, radius: 300, data: data)
            .map { TwinCityBus.tdxStation($0, city: .Taipei) }
        XCTAssertFalse(taipei.isEmpty)
        let first = try XCTUnwrap(taipei.first)
        XCTAssertTrue(first.id.hasPrefix("TPE-"))
        let stop307 = try XCTUnwrap(first.stops.first { $0.route.name == "307" })
        XCTAssertEqual(stop307.route.providerID, "TPE16111")
        XCTAssertTrue(stop307.stopID.hasPrefix("TPE"))
        XCTAssertEqual(stop307.ref.route.source, .tdx)

        // 新北資料同一路口的站位：同名合併，路線合在一起
        var ntpc = first
        ntpc.id = "NWT-x"
        ntpc.distance = first.distance + 5
        ntpc.stops = [StationRouteStop(route: BusRoute(source: .tdx, providerID: "NWT10511", name: "639", departure: "東昇公園",
                                                       destination: "捷運北門站", city: "NewTaipei", cityName: "新北市", operatorName: ""),
                                       stopID: "NWT37557", stopName: first.name, direction: 0)]
        let merged = TwinCityBus.merge(taipei + [ntpc])
        XCTAssertEqual(merged.count, taipei.count)
        let m = try XCTUnwrap(merged.first)
        XCTAssertEqual(m.id, first.id)
        XCTAssertEqual(m.signCount, first.signCount + 1)
        XCTAssertTrue(m.stops.contains { $0.route.providerID == "NWT10511" })
        XCTAssertEqual(merged.map(\.distance), merged.map(\.distance).sorted())
    }

    // MARK: - 路線軌跡

    private let shapeSample = #"""
    [{"UniRouteId":"0100030700","RouteID":16111,"SubRouteID":-1,"GoBack":0,"utime":"2025-09-18 16:18:59",
      "wkt":"LINESTRING (121.45196581772416 25.022597768187424, 121.452 25.023, 121.46 25.03)"},
     {"UniRouteId":"0100030700","RouteID":16111,"SubRouteID":-1,"GoBack":1,"utime":"2025-09-18 16:19:32",
      "wkt":"LINESTRING (121.56569998202451 25.065265537121562, 121.55 25.06)"},
     {"UniRouteId":"0100030701","RouteID":16111,"SubRouteID":161111,"GoBack":0,"utime":"2025-09-18",
      "wkt":"LINESTRING (121.0 25.0, 121.1 25.1, 121.2 25.2, 121.3 25.3)"},
     {"RouteID":"10511","SubRouteID":"-1","GoBack":"1","wkt":"LINESTRING (121.51 25.05, 121.41 24.98)"},
     {"RouteID":99,"SubRouteID":-1,"GoBack":0,"wkt":"LINESTRING (121.5 25.0)"},
     {"RouteID":98,"SubRouteID":-1,"GoBack":0}]
    """#

    func testParseShapesKeepsMainRoutesOnly() throws {
        let shapes = try TPParser.parseShapes(Data(shapeSample.utf8))
        XCTAssertEqual(shapes[16111]?[0]?.count, 3)
        XCTAssertEqual(shapes[16111]?[1]?.count, 2)
        XCTAssertEqual(shapes[16111]?[0]?.first?.lat ?? 0, 25.0226, accuracy: 0.0001, "WKT 是經度在前")
        XCTAssertEqual(shapes[16111]?[0]?.first?.lon ?? 0, 121.4520, accuracy: 0.0001)
        XCTAssertEqual(shapes[10511]?[1]?.count, 2, "代碼是字串也能讀")
        XCTAssertNil(shapes[99], "只有一點不算線型")
        XCTAssertNil(shapes[98], "沒有 wkt 略過")

        let wrapped = try TPParser.parseShapes(Data(#"{"BusInfo":\#(shapeSample)}"#.utf8))
        XCTAssertEqual(wrapped[16111]?[0]?.count, 3, "外層有 BusInfo 也能讀")
    }

    func testOpenDataShapesAppliedToDirections() throws {
        let data = try loadStatic()
        let route = try tdxRoute307()
        let target = try XCTUnwrap(TwinCityBus.target(uid: route.providerID))
        let dirs = try XCTUnwrap(TwinCityBus.directions(for: route, target: target, data: data))
        let shapes = try TPParser.parseShapes(Data(shapeSample.utf8))

        let full = TwinCityBus.applyShapes(shapes[16111], to: dirs)
        XCTAssertFalse(full.missing, "兩個方向都有軌跡就不必查 TDX")
        XCTAssertEqual(full.directions.map(\.shape.count), [3, 2])
        XCTAssertEqual(full.directions.map(\.stops), dirs.map(\.stops), "站序不變")

        let half = TwinCityBus.applyShapes([0: shapes[16111]![0]!], to: dirs)
        XCTAssertTrue(half.missing, "缺一個方向就向 TDX 補")
        XCTAssertEqual(half.directions[1].shape, dirs[1].shape, "缺的方向維持站牌連線")

        XCTAssertTrue(TwinCityBus.applyShapes(nil, to: dirs).missing, "下載失敗也能顯示站牌連線")
    }

    // MARK: - YouBike

    private let ntpcSample = #"""
    [{"scity":"新北市","sna":"YouBike2.0_下庄市場","sarea":"八里區","ar":"舊城路21號(前)","sno":"500201001",
      "tot_quantity":"20","sbi_quantity":"4","mday":"20261201T101903","lat":"25.14678","lng":"121.3999","bemp":"15",
      "act":"1","yb2_quantity":"3","eyb_quantity":"1"},
     {"scity":"新北市","sna":"YouBike2.0_八里行政中心","sarea":"八里區","ar":"十三行路","sno":"500201002",
      "tot_quantity":"20","sbi_quantity":"13","mday":"20261201T101903","lat":"25.15397","lng":"121.40721","bemp":"7",
      "act":"0","yb2_quantity":"11","eyb_quantity":"2"},
     {"sno":"500201999","sna":"YouBike2.0_沒有座標","lat":"","lng":""}]
    """#

    func testNewTaipeiYouBikeParsing() throws {
        let raw = try HTTPClient.decode([NTPCYouBikeRaw.Station].self, from: Data(ntpcSample.utf8))
        let stations = raw.compactMap(TwinCityYouBike.location)
        XCTAssertEqual(stations.map(\.id), ["ybk-500201001", "ybk-500201002"], "沒有座標的站略過")
        XCTAssertEqual(stations[0].name, "下庄市場")
        XCTAssertEqual(stations[0].capacity, 20)
        XCTAssertFalse(stations[0].isAvailabilityKnown)

        let center = GeoPoint(lat: 25.14678, lon: 121.3999)
        let near = TwinCityYouBike.availability(raw, around: center, radius: 300)
        XCTAssertEqual(Array(near.keys), ["ybk-500201001"], "只回範圍內的站")
        let a = try XCTUnwrap(near["ybk-500201001"])
        XCTAssertEqual(a.availableBikes, 4)
        XCTAssertEqual(a.generalBikes, 3)
        XCTAssertEqual(a.electricBikes, 1)
        XCTAssertEqual(a.emptyDocks, 15)
        XCTAssertTrue(a.isActive)
        XCTAssertNotNil(a.updatedAt)

        let wide = TwinCityYouBike.availability(raw, around: center, radius: 2000)
        XCTAssertEqual(wide["ybk-500201002"]?.isActive, false)
    }

    func testTaipeiYouBikeLocationsMatchAvailabilityIDs() throws {
        let raw = try HTTPClient.decode([YouBikeRaw.Station].self, from: Fixture.data("youbike.json"))
        let locations = TaipeiYouBikeProvider.locations(raw)
        let first = try XCTUnwrap(locations.first)
        let live = TaipeiYouBikeProvider.map(raw, around: first.location, radius: 10)
        XCTAssertEqual(live.first?.id, first.id, "站點清單與即時數量的代碼要一致")
    }

    func testFreeSourceDecision() {
        let p = GeoPoint(lat: 25.04, lon: 121.5)
        let open = BikeStation.location(id: "ybk-500101001", name: "A", address: "", location: p, capacity: 10, systemName: "YouBike 2.0")
        let tdx = BikeStation.location(id: "TAO1234", name: "B", address: "", location: p, capacity: 10, systemName: "YouBike 2.0")
        XCTAssertTrue(BikeModel.isFreeSource(inView: [tdx], hasTDXKey: false), "沒有金鑰一律用開放資料")
        XCTAssertTrue(BikeModel.isFreeSource(inView: [open], hasTDXKey: true), "畫面上全是雙北站點：不等 5 秒")
        XCTAssertFalse(BikeModel.isFreeSource(inView: [open, tdx], hasTDXKey: true), "有外縣市站點照 TDX 規則")
        XCTAssertFalse(BikeModel.isFreeSource(inView: [], hasTDXKey: true))

        XCTAssertEqual(BikeModel.queryRadius(viewRadius: 4000, free: true), 4000, "開放資料查整個畫面")
        XCTAssertEqual(BikeModel.queryRadius(viewRadius: 300, free: true), BikeModel.fetchRadius)
        XCTAssertEqual(BikeModel.queryRadius(viewRadius: 4000, free: false), BikeModel.fetchRadius, "TDX 只查中心 1 公里")
    }

    func testBikePartsUseOpenDataForTwinCities() {
        let parts = TDXBikeProvider().stationParts
        XCTAssertEqual(Array(parts.prefix(2)), TwinCityYouBike.parts)
        XCTAssertFalse(parts.contains("tdx-Taipei"))
        XCTAssertFalse(parts.contains("tdx-NewTaipei"))
        XCTAssertFalse(parts.contains("tdx-Taichung"), "臺中改用市府開放資料")
        XCTAssertTrue(parts.contains("tdx-Tainan"), "沒有開放資料的縣市仍查 TDX")
        XCTAssertEqual(TaipeiYouBikeProvider.shared.stationParts, OpenDataYouBike.parts, "免金鑰也有新北、桃園、臺中、高雄 YouBike")
    }
}
