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

    func testDefaultGroupFoundByName() {
        var data = FavoritesData.initial
        XCTAssertEqual(data.ensureDefaultGroup(), FavoritesData.favoritesGroupID)
        XCTAssertEqual(data.groups.count, 2)

        // 原本的「最愛」被改名後，會新建一個「最愛」放在最前面
        data.groups[0].name = "上班"
        let newID = data.ensureDefaultGroup()
        XCTAssertNotEqual(newID, FavoritesData.favoritesGroupID)
        XCTAssertEqual(data.groups.map(\.name), ["最愛", "上班", "回家"])
        XCTAssertEqual(data.ensureDefaultGroup(), newID)

        // 使用者自己建的「最愛」（不是原本的 ID）也算
        var renamed = FavoritesData(groups: [FavoriteGroup(id: UUID(), name: "回家", emoji: nil),
                                             FavoriteGroup(id: UUID(), name: "最愛", emoji: "⭐️")], items: [])
        XCTAssertEqual(renamed.ensureDefaultGroup(), renamed.groups[1].id)
        XCTAssertEqual(renamed.groups.count, 2)
    }

    func testFavoritesSortedByArrival() {
        let route = BusRoute(source: .tdx, providerID: "TPE1", name: "307", departure: "板橋", destination: "撫遠街", city: "Taipei", cityName: "臺北市", operatorName: "")
        func item(_ stop: String) -> FavoriteItem {
            FavoriteItem(id: UUID(), groupID: FavoritesData.favoritesGroupID, route: route, stopID: stop, stopName: stop, direction: 0, addedAt: Date())
        }
        let items = ["A", "B", "C", "D", "E"].map(item)
        let arrivals: [ArrivalKey: ArrivalState] = [
            items[0].key: .seconds(600),
            items[1].key: .notOperating,
            items[2].key: .seconds(30),
            // D 沒有資料
            items[4].key: .seconds(600),
        ]
        let sorted = HomeViewModel.sortedByArrival(items, arrivals: arrivals)
        XCTAssertEqual(sorted.map(\.stopID), ["C", "A", "E", "B", "D"])
        // 還沒有任何到站資料時維持原順序
        XCTAssertEqual(HomeViewModel.sortedByArrival(items, arrivals: [:]).map(\.stopID), ["A", "B", "C", "D", "E"])
    }

    func testFavoritesGroupedByStop() {
        let route = BusRoute(source: .tdx, providerID: "TPE1", name: "307", departure: "板橋", destination: "撫遠街", city: "Taipei", cityName: "臺北市", operatorName: "")
        func item(_ stopID: String, _ name: String) -> FavoriteItem {
            FavoriteItem(id: UUID(), groupID: FavoritesData.favoritesGroupID, route: route, stopID: stopID, stopName: name, direction: 0, addedAt: Date())
        }
        // 自訂順序：士林、劍潭、士林、捷運站、劍潭
        let items = [item("1", "士林"), item("2", "劍潭"), item("3", "士林"), item("4", "捷運站"), item("5", "劍潭")]
        let arrivals: [ArrivalKey: ArrivalState] = [
            items[0].key: .seconds(600),
            items[2].key: .seconds(60),
            items[1].key: .seconds(300),
            items[4].key: .seconds(120),
        ]
        let sections = HomeViewModel.stopSections(items, arrivals: arrivals)
        // 站的順序照第一次出現的位置；每站內最快到站在前
        XCTAssertEqual(sections.map(\.stopName), ["士林", "劍潭", "捷運站"])
        XCTAssertEqual(sections[0].items.map(\.stopID), ["3", "1"])
        XCTAssertEqual(sections[1].items.map(\.stopID), ["5", "2"])
        XCTAssertEqual(sections[2].items.map(\.stopID), ["4"])
        XCTAssertTrue(HomeViewModel.stopSections([], arrivals: [:]).isEmpty)
    }

    func testFavoritesMoveStops() {
        let route = BusRoute(source: .tdx, providerID: "TPE1", name: "307", departure: "板橋", destination: "撫遠街", city: "Taipei", cityName: "臺北市", operatorName: "")
        func item(_ stopID: String, _ name: String) -> FavoriteItem {
            FavoriteItem(id: UUID(), groupID: FavoritesData.favoritesGroupID, route: route, stopID: stopID, stopName: name, direction: 0, addedAt: Date())
        }
        // 自訂順序：士林國中、捷運士林站交錯加入
        let items = [item("1", "士林國中"), item("2", "捷運士林站"), item("3", "士林國中"), item("4", "陽明高中"), item("5", "捷運士林站")]
        XCTAssertEqual(items.stopNamesInOrder, ["士林國中", "捷運士林站", "陽明高中"])

        // 捷運士林站拖到最上面：同一站的路線整批移動，站內順序不變
        let moved = items.movingStops(fromOffsets: IndexSet(integer: 1), toOffset: 0)
        XCTAssertEqual(moved.map(\.stopID), ["2", "5", "1", "3", "4"])
        XCTAssertEqual(HomeViewModel.stopSections(moved, arrivals: [:]).map(\.stopName), ["捷運士林站", "士林國中", "陽明高中"])

        // 士林國中拖到最下面
        XCTAssertEqual(items.movingStops(fromOffsets: IndexSet(integer: 0), toOffset: 3).stopNamesInOrder,
                       ["捷運士林站", "陽明高中", "士林國中"])
    }

    func testHomeGroupLocatorPicksMainStopAndNearestGroup() {
        let route = BusRoute(source: .tdx, providerID: "TPE1", name: "307", departure: "板橋", destination: "撫遠街", city: "Taipei", cityName: "臺北市", operatorName: "")
        func item(_ stop: String, _ name: String) -> FavoriteItem {
            FavoriteItem(id: UUID(), groupID: UUID(), route: route, stopID: stop, stopName: name, direction: 0, addedAt: Date())
        }
        // 「陽明高中」三條路線（不同站牌 ID）比「士林」多 → 代表站是陽明高中
        let items = [item("1", "士林"), item("2", "陽明高中"), item("3", "陽明高中"), item("4", "陽明高中")]
        XCTAssertEqual(HomeGroupLocator.mainStop(of: items)?.stopName, "陽明高中")
        XCTAssertEqual(HomeGroupLocator.mainStop(of: [item("1", "A"), item("2", "B")])?.stopName, "A")
        XCTAssertNil(HomeGroupLocator.mainStop(of: []))

        let near = UUID(), far = UUID()
        let here = GeoPoint(lat: 25.0950, lon: 121.5250)
        let stops = [(groupID: far, location: GeoPoint(lat: 25.0930, lon: 121.5260)),   // 約 240 m
                     (groupID: near, location: GeoPoint(lat: 25.0952, lon: 121.5251))]  // 約 25 m
        XCTAssertEqual(HomeGroupLocator.nearestGroup(stops, to: here), near)
        // 都超過 1 公里就不自動切換
        XCTAssertNil(HomeGroupLocator.nearestGroup(stops, to: GeoPoint(lat: 25.0478, lon: 121.5170)))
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

    // MARK: 拖曳時刻表時定位的站保持在正中間

    func testFocusStaysCenteredWhileDraggingSheet() {
        let row: CGFloat = 64
        let content = row * 30 + 60
        let center = row * 10 + row / 2          // 第 11 站
        func onScreen(_ visible: CGFloat, rest: CGFloat) -> CGFloat {
            // 定位的站在露出範圍中的高度＝中心 − 停住時的捲動位置 ＋ 位移
            let resting = FocusCenteringOffset.scrollOffset(focusCenter: center, visible: rest, contentHeight: content)
            let shift = FocusCenteringOffset.shift(focusCenter: center, scrolledHeight: rest,
                                                   visible: visible, contentHeight: content)
            return center - resting + shift
        }
        // 從第一段往上拉、從第二段往下拉，站都在露出範圍的正中間
        for visible: CGFloat in [64, 100, 200, 320] {
            XCTAssertEqual(onScreen(visible, rest: row), visible / 2, accuracy: 0.01)
            XCTAssertEqual(onScreen(visible, rest: row * 5), visible / 2, accuracy: 0.01)
        }
        // 停住時不位移
        XCTAssertEqual(FocusCenteringOffset.shift(focusCenter: center, scrolledHeight: row, visible: row, contentHeight: content), 0)
        // 沒有定位的站不位移
        XCTAssertEqual(FocusCenteringOffset.shift(focusCenter: nil, scrolledHeight: row, visible: 164, contentHeight: content), 0)
        // 第一站：上面沒有站可以露出，列表不往下移（不露出空白）
        XCTAssertEqual(FocusCenteringOffset.shift(focusCenter: row / 2, scrolledHeight: row, visible: row * 5, contentHeight: content), 0)
    }
}

// MARK: - 虛擬站

final class VirtualStopTests: XCTestCase {
    private func stop(_ id: String, _ name: String, lon: Double) -> BusStop {
        BusStop(id: id, name: name, location: GeoPoint(lat: 25, lon: lon), sequence: 0, stationID: nil)
    }

    private func bus(_ plate: String, at stopID: String?, direction: Int?) -> BusVehicle {
        BusVehicle(plate: plate, direction: direction, location: nil, stopID: stopID, isAtStop: true, isAccessible: false, heading: nil)
    }

    private var detail: RouteDetail {
        let stops = [stop("a", "國道3號50Km(虛擬站不停靠)", lon: 121.1), stop("b", "大學城", lon: 121.2),
                     stop("c", "國道3號46Km(虛擬站不停靠)", lon: 121.3), stop("d", "國道3號42Km(虛擬站不停靠)", lon: 121.4),
                     stop("e", "鄧公里", lon: 121.5)]
        let route = BusRoute(source: .tdx, providerID: "NWT1", name: "932", departure: "", destination: "",
                             city: "NewTaipei", cityName: "", operatorName: "")
        return RouteDetail(route: route, directions: [
            RouteDirection(direction: 0, headsign: "", stops: stops, shape: stops.map(\.location)),
            RouteDirection(direction: 1, headsign: "", stops: [stop("z", "大學城", lon: 121.2)], shape: []),
        ])
    }

    func testVirtualStopsAreRemovedButShapeIsKept() {
        let result = SkippedStops.remove(from: detail).detail
        XCTAssertEqual(result.directions[0].stops.map(\.id), ["b", "e"])
        XCTAssertEqual(result.directions[0].shape.count, 5, "路線照樣沿著國道畫")
        XCTAssertEqual(result.directions[1], detail.directions[1])
    }

    func testBusAtVirtualStopMovesToPreviousRealStop() {
        let skipped = SkippedStops.remove(from: detail).skipped
        let moved = skipped.relocate([bus("1", at: "d", direction: 0), bus("2", at: "a", direction: 0),
                                      bus("3", at: "e", direction: 0), bus("4", at: "c", direction: nil),
                                      bus("5", at: nil, direction: 0)])
        XCTAssertEqual(moved.map(\.stopID), ["b", "b", "e", "b", nil], "前面沒有實際停靠的站時用下一站")
        XCTAssertEqual(moved.map(\.isAtStop), [false, false, true, false, true])
    }

    /// 官方標「不停靠」的站：時刻表與地圖都不顯示，定位換到最近的站；恢復停靠後放回來
    @MainActor
    func testUnservedStopsAreHiddenUntilServedAgain() {
        let stops = [stop("a", "福林國小", lon: 121.530), stop("b", "士林官邸(中正)", lon: 121.533), stop("c", "泰北國際雙語學校", lon: 121.535)]
        let route = BusRoute(source: .taipeiOpenData, providerID: "557", name: "557", departure: "", destination: "",
                             city: "Taipei", cityName: "", operatorName: "")
        let full = RouteDetail(route: route, directions: [RouteDirection(direction: 0, headsign: "", stops: stops, shape: stops.map(\.location))])
        let model = RouteDetailViewModel(route: route, focusStopID: "b", direction: 0)
        model.fullDetail = full
        model.detail = full

        model.arrivals = ["a": .seconds(60), "b": .noStop, "c": .seconds(300)]
        model.hideUnservedStops()
        XCTAssertEqual(model.currentDirection?.stops.map(\.id), ["a", "c"])
        XCTAssertEqual(model.currentDirection?.shape.count, 3, "路線線型不變")
        XCTAssertEqual(model.focusStopID, "c", "定位換到最近的站")
        XCTAssertEqual(model.unservedFocusMoves, 1)

        model.arrivals["b"] = .seconds(120)
        model.hideUnservedStops()
        XCTAssertEqual(model.currentDirection?.stops.map(\.id), ["a", "b", "c"])
        XCTAssertEqual(model.focusStopID, "c")

        model.arrivals = ["a": .noStop, "b": .noStop, "c": .noStop]
        model.hideUnservedStops()
        XCTAssertEqual(model.currentDirection?.stops.count, 3, "整個方向都不停靠時照樣列出")
    }

    /// 前面的站還有車要來、後面卻「末班駛離」：之後的班次不繞那一段，略過。末班車真的開過去的站照樣顯示
    func testStopsSkippedByRemainingBuses() {
        let stops = (0..<6).map { stop("\($0)", "站\($0)", lon: 121.5 + Double($0) * 0.01) }
        func unserved(_ states: [ArrivalState]) -> [String] {
            RouteDetailViewModel.unservedStopIDs(stops, arrivals: Dictionary(uniqueKeysWithValues: zip(stops.map(\.id), states))).sorted()
        }
        // 北環幹線 21:05：遠雄商舟大樓 27 分，士科路、文承承信路口末班駛離，兒童新樂園 35 秒
        XCTAssertEqual(unserved([.seconds(1556), .seconds(1596), .lastBusPassed, .lastBusPassed, .seconds(35), .seconds(90)]), ["2", "3"])
        XCTAssertEqual(unserved([.notDeparted(nil), .lastBusPassed, .seconds(30), .seconds(60), .seconds(90), .seconds(120)]), ["1"])
        // 末班車已經開到第 3 站：前兩站沒有車了，照樣顯示
        XCTAssertEqual(unserved([.lastBusPassed, .lastBusPassed, .lastBusPassed, .seconds(30), .seconds(60), .seconds(90)]), [])
        XCTAssertEqual(unserved(Array(repeating: .lastBusPassed, count: 6)), [])
        // 暫時裁撤的站標「未營運」；整條路線今天都沒開就不略過
        XCTAssertEqual(unserved([.notOperating, .seconds(30), .seconds(60), .notOperating, .seconds(90), .seconds(120)]), ["0", "3"])
        XCTAssertEqual(unserved(Array(repeating: .notOperating, count: 6)), [])
    }

    func testMetroLayerForRouteMapHasNoTRAStations() {
        XCTAssertFalse(TransitStationMark.metro.isEmpty)
        XCTAssertTrue(TransitStationMark.metro.allSatisfy { $0.id.hasPrefix("metro-") })
        XCTAssertGreaterThan(TransitStationMark.all.count, TransitStationMark.metro.count)
        XCTAssertFalse(TransitMapLayers.metroLines.isEmpty)
    }
}
