import XCTest
@testable import TaiwanTransit

final class CoreTests: XCTestCase {

    // MARK: Gunzip

    func testGunzipDecompressesRealFeed() throws {
        let gz = try Fixture.data("tp_estimate.json.gz")
        XCTAssertTrue(Gunzip.isGzip(gz))
        let plain = try Gunzip.decompress(gz)
        let json = try JSONSerialization.jsonObject(with: plain) as? [String: Any]
        XCTAssertNotNil(json?["BusInfo"])
    }

    func testGunzipPassesThroughPlainData() throws {
        let data = Data("{\"a\":1}".utf8)
        XCTAssertEqual(try Gunzip.decompress(data), data)
    }

    // MARK: Formatting

    func testFormatting() {
        XCTAssertEqual(Fmt.hhmm("0440"), "04:40")
        XCTAssertEqual(Fmt.headway("0715"), "7-15 分")
        XCTAssertEqual(Fmt.headway("1010"), "10 分")
        XCTAssertNil(Fmt.headway("0000"))
        XCTAssertEqual(Fmt.distance(155.4), "155m")
        XCTAssertEqual(Fmt.distance(1234), "1.2km")
        XCTAssertEqual(Fmt.minutes(ofDay: "08:05"), 485)
        XCTAssertEqual(Fmt.duration(minutes: 135), "2 小時 15 分")
    }

    func testFlexString() throws {
        struct T: Decodable { var a: FlexString; var b: FlexString; var c: FlexString? }
        let t = try JSONDecoder().decode(T.self, from: Data(#"{"a": 12, "b": "34", "c": null}"#.utf8))
        XCTAssertEqual(t.a.int, 12)
        XCTAssertEqual(t.b.int, 34)
        XCTAssertNil(t.c)
    }

    func testWKTParsing() {
        let pts = WKT.parsePoints("LINESTRING(121.5 25.0, 121.6 25.1,121.7 25.2)")
        XCTAssertEqual(pts.count, 3)
        XCTAssertEqual(pts[0], GeoPoint(lat: 25.0, lon: 121.5))
        let multi = WKT.parsePoints("MULTILINESTRING((121.5 25.0, 121.6 25.1),(121.7 25.2, 121.8 25.3))")
        XCTAssertEqual(multi.count, 4)
    }

    func testDistance() {
        let a = GeoPoint(lat: 25.0478, lon: 121.5170)
        let b = GeoPoint(lat: 25.0330, lon: 121.5654) // 台北 101 附近
        XCTAssertEqual(a.distance(to: b), 5_150, accuracy: 300)
    }

    // MARK: Arrival display

    func testArrivalDisplay() {
        XCTAssertEqual(ArrivalState.seconds(30).display.text, "進站中")
        XCTAssertEqual(ArrivalState.seconds(30).display.tone, .arriving)
        XCTAssertEqual(ArrivalState.seconds(150).display.text, "將到站")
        XCTAssertEqual(ArrivalState.seconds(150).display.tone, .approaching)
        XCTAssertEqual(ArrivalState.seconds(330).display, ArrivalDisplay(text: "5", unit: "分", tone: .normal))
        XCTAssertEqual(ArrivalState.notDeparted(nil).display.text, "未發車")
        XCTAssertEqual(ArrivalState.lastBusPassed.display.text, "末班駛離")
        XCTAssertEqual(ArrivalState.notOperating.display.text, "未營運")
        XCTAssertLessThan(ArrivalState.seconds(999).sortValue, ArrivalState.notDeparted(nil).sortValue)
    }

    func testArrivalKeyedPrefersEarliest() {
        let list = [
            StopArrival(routeProviderID: "R", stopID: "S", direction: 0, state: .seconds(600)),
            StopArrival(routeProviderID: "R", stopID: "S", direction: 0, state: .seconds(120)),
            StopArrival(routeProviderID: "R", stopID: "T", direction: 0, state: .notOperating),
        ]
        let keyed = list.keyed()
        XCTAssertEqual(keyed[ArrivalKey(routeProviderID: "R", stopID: "S")], .seconds(120))
        XCTAssertEqual(keyed[ArrivalKey(routeProviderID: "R", stopID: "T")], .notOperating)
    }

    func testSearchRanking() {
        func r(_ n: String) -> BusRoute {
            BusRoute(source: .taipeiOpenData, providerID: n, name: n, departure: "", destination: "", city: "Taipei", cityName: "", operatorName: "")
        }
        let ranked = RouteSearchRanking.rank([r("1307"), r("307西藏三民"), r("307"), r("紅3"), r("30")], keyword: "307")
        XCTAssertEqual(ranked.map(\.name), ["307", "307西藏三民", "1307"])
    }

    func testHeadsign() {
        let route = BusRoute(source: .tdx, providerID: "TPE1", name: "307", departure: "板橋", destination: "撫遠街", city: "Taipei", cityName: "臺北市", operatorName: "")
        XCTAssertEqual(route.headsign(direction: 0), "往撫遠街")
        XCTAssertEqual(route.headsign(direction: 1), "往板橋")
    }

    // MARK: Favorites persistence

    func testFavoritesRoundTrip() throws {
        let defaults = try XCTUnwrap(UserDefaults(suiteName: "test.favorites.\(UUID().uuidString)"))
        XCTAssertEqual(FavoritesPersistence.load(from: defaults).groups.count, 2)
        var data = FavoritesData.initial
        let route = BusRoute(source: .taipeiOpenData, providerID: "16111", name: "307", departure: "板橋", destination: "撫遠街", city: "Taipei", cityName: "雙北", operatorName: "臺北客運")
        data.items.append(FavoriteItem(id: UUID(), groupID: FavoritesData.favoritesGroupID, route: route, stopID: "153800", stopName: "行政院", direction: 0, addedAt: Date()))
        FavoritesPersistence.save(data, to: defaults)
        let loaded = FavoritesPersistence.load(from: defaults)
        XCTAssertEqual(loaded.items.count, 1)
        XCTAssertEqual(loaded.items.first?.headsign, "往撫遠街")
        XCTAssertEqual(loaded.items(in: FavoritesData.homeGroupID).count, 0)
    }

    // MARK: TDX helpers

    func testTDXURLEncoding() throws {
        let url = try XCTUnwrap(TDXClient.url(path: "basic/v2/Bus/Route/City/Taipei/\(TDXClient.segment("紅5"))",
                                              query: ["$filter": "contains(RouteName/Zh_tw,'紅5')", "$top": "10"]))
        let s = url.absoluteString
        XCTAssertTrue(s.hasPrefix("https://tdx.transportdata.tw/api/basic/v2/Bus/Route/City/Taipei/%E7%B4%855?"))
        XCTAssertTrue(s.contains("$format=JSON"))
        XCTAssertTrue(s.contains("$top=10"))
        XCTAssertTrue(s.contains("$filter=contains%28RouteName%2FZh_tw%2C%27%E7%B4%855%27%29"))
        XCTAssertEqual(TDXClient.literal("O'Neil"), "'O''Neil'")
    }

    func testTDXCityFromUID() {
        XCTAssertEqual(TDXCity(uid: "TPE10723"), .Taipei)
        XCTAssertEqual(TDXCity(uid: "NWT157462"), .NewTaipei)
        XCTAssertEqual(TDXCity(uid: "THB1815"), .InterCity)
        XCTAssertNil(TDXCity(uid: "XYZ1"))
        XCTAssertEqual(TDXCity.InterCity.busPathComponent, "InterCity")
        XCTAssertEqual(TDXCity.Kaohsiung.busPathComponent, "City/Kaohsiung")
    }

    func testChunked() {
        XCTAssertEqual([1, 2, 3, 4, 5].chunked(into: 2), [[1, 2], [3, 4], [5]])
    }

    // MARK: Weather

    func testWeatherParsing() throws {
        let json = #"{"current":{"temperature_2m":28.4,"weather_code":2,"is_day":1},"daily":{"temperature_2m_max":[31.0],"temperature_2m_min":[25.2],"precipitation_probability_max":[30]}}"#
        let w = try WeatherService.parse(Data(json.utf8))
        XCTAssertEqual(w.temperature, 28.4)
        XCTAssertEqual(w.high, 31.0)
        XCTAssertEqual(w.precipitationProbability, 30)
        XCTAssertEqual(w.summary, "多雲")
        XCTAssertEqual(w.symbolName, "cloud.sun.fill")
    }
}
