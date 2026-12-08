import XCTest
@testable import TaiwanTransit

final class TRANetworkTests: XCTestCase {
    private func network() throws -> TRANetwork {
        try XCTUnwrap(TRANetwork.loadBundled(bundle: Bundle(for: TaiwanTransitBundleToken.self)), "內建臺鐵路網載入失敗")
    }

    func testBundledNetworkLoads() throws {
        let n = try network()
        XCTAssertEqual(n.lines.count, 15)
        XCTAssertEqual(Set(n.lines.filter(\.main).map(\.id)), ["WL", "WLC", "TCL", "PTL", "SL", "TTL", "NL", "YL"])
        XCTAssertGreaterThan(n.stations.count, 230)
        // 車站代碼皆為 4 碼且不重複（即 TDX StationID）
        XCTAssertTrue(n.stations.allSatisfy { $0.id.count == 4 && Int($0.id) != nil })
        XCTAssertEqual(Set(n.stations.map(\.id)).count, n.stations.count)
        XCTAssertEqual(n.station(id: "0900")?.name, "基隆")
        XCTAssertEqual(n.station(id: "1000")?.name, "臺北")
        XCTAssertEqual(n.station(id: "4340")?.name, "新左營")
        XCTAssertEqual(n.station(id: "7030")?.name, "新城")
        XCTAssertFalse(n.stations.contains { $0.name.contains("(") || $0.name.contains("（") })
    }

    func testBuiltinStationCodesMatchNetwork() throws {
        let n = try network()
        for st in RailProviders.builtinStations(for: .tra) {
            XCTAssertEqual(n.station(id: st.id)?.name, st.name, "內建車站 \(st.name) 代碼 \(st.id) 不符")
        }
    }

    func testPrecomputedMapPointsMatchRuntimeSnapping() throws {
        let n = try network()
        for st in n.stations {
            let pre = try XCTUnwrap(st.mapPoint, "\(st.name) 缺少預先計算的位置")
            XCTAssertLessThan(pre.distance(to: n.displayPoint(of: st)), 2, "\(st.name) 預先計算位置與即時計算不符")
        }
    }

    func testStationsSitOnLines() throws {
        let n = try network()
        for st in n.stations {
            let p = n.displayPoint(of: st)
            let onLine = n.lines.contains { line in
                MetroMapLayout.snap(p, to: line.segments, maxMeters: .infinity).distance(to: p) < 1
            }
            XCTAssertTrue(onLine, "\(st.name) 沒有對齊在路線上")
            XCTAssertLessThan(p.distance(to: st.location), 80)
        }
    }

    func testSearchTreatsTaiAndTaiAsSame() throws {
        let n = try network()
        XCTAssertEqual(n.search("台北").first?.name, "臺北")
        XCTAssertEqual(n.search("臺中").first?.name, "臺中")
        XCTAssertTrue(n.search("花蓮").contains { $0.name == "花蓮" })
        XCTAssertTrue(n.search("").isEmpty)
        XCTAssertEqual(n.search("1000").first?.name, "臺北")
    }

    func testLinesServingStation() throws {
        let n = try network()
        let taipei = try XCTUnwrap(n.station(id: "1000"))
        XCTAssertTrue(n.lines(serving: taipei).contains { $0.id == "WL" })
        let shifen = try XCTUnwrap(n.stations.first { $0.name == "十分" })
        XCTAssertEqual(n.lines(serving: shifen).map(\.id), ["PX"])
    }

    // MARK: 路網路徑（示範停靠站）

    private func names(_ n: TRANetwork, _ path: [TRANetwork.PathNode]) -> [String] {
        path.compactMap { n.station(id: $0.stationID)?.name }
    }

    func testEveryStationReachableFromTaipei() throws {
        let n = try network()
        let adjacency = n.buildAdjacency()
        let unreachable = n.stations.filter { $0.id != "1000" && n.path(from: "1000", to: $0.id, adjacency: adjacency) == nil }
        XCTAssertTrue(unreachable.isEmpty, "到不了的車站：\(unreachable.map(\.name))")
    }

    func testPathFollowsTracksInOrder() throws {
        let n = try network()
        let adjacency = n.buildAdjacency()
        let keelung = try XCTUnwrap(n.path(from: "1000", to: "0900", adjacency: adjacency))
        let kn = names(n, keelung)
        XCTAssertEqual(kn.first, "臺北")
        XCTAssertEqual(kn.last, "基隆")
        let expected = ["松山", "南港", "汐止", "七堵", "八堵"]
        let positions = expected.compactMap { kn.firstIndex(of: $0) }
        XCTAssertEqual(positions.count, expected.count, "臺北→基隆 少了車站：\(kn)")
        XCTAssertEqual(positions, positions.sorted(), "臺北→基隆 車站順序錯誤：\(kn)")
        XCTAssertEqual(try XCTUnwrap(keelung.last).km, 28.3, accuracy: 4)

        let kaohsiung = try XCTUnwrap(n.path(from: "1000", to: "4400", adjacency: adjacency))
        let gn = names(n, kaohsiung)
        XCTAssertTrue(gn.contains("新竹") && gn.contains("臺南") && gn.contains("嘉義"), "\(gn)")
        XCTAssertEqual(try XCTUnwrap(kaohsiung.last).km, 371, accuracy: 30)
        // 沿線距離遞增
        XCTAssertEqual(kaohsiung.map(\.km), kaohsiung.map(\.km).sorted())

        let hualien = try XCTUnwrap(n.path(from: "1000", to: "7000", adjacency: adjacency))
        let hn = names(n, hualien)
        XCTAssertTrue(hn.contains("宜蘭") && hn.contains("蘇澳新"), "\(hn)")
        XCTAssertFalse(hn.contains("蘇澳"), "不應繞進蘇澳支線：\(hn)")
        XCTAssertEqual(try XCTUnwrap(hualien.last).km, 195, accuracy: 15) // 實際約 195 公里（八堵–蘇澳新–花蓮）

        let shifen = try XCTUnwrap(n.stations.first { $0.name == "十分" })
        let sn = names(n, try XCTUnwrap(n.path(from: "1000", to: shifen.id, adjacency: adjacency)))
        XCTAssertTrue(sn.contains("三貂嶺"), "\(sn)")
        XCTAssertEqual(sn.suffix(3), ["三貂嶺", "大華", "十分"], "平溪線應從三貂嶺分岐：\(sn)")

        // 海線：竹南 → 大甲 → 彰化（不應亂接到山線）
        let dajia = try XCTUnwrap(n.stations.first { $0.name == "大甲" })
        let dn = names(n, try XCTUnwrap(n.path(from: dajia.id, to: "3360", adjacency: adjacency)))
        XCTAssertTrue(dn.contains("清水") && dn.contains("追分"), "\(dn)")
        XCTAssertFalse(dn.contains("臺中"), "\(dn)")
    }

    func testDemoTrainStopsByType() throws {
        let n = try network()
        let adjacency = n.buildAdjacency()
        let taipei = try XCTUnwrap(n.station(id: "1000")).railStation
        let keelung = try XCTUnwrap(n.station(id: "0900")).railStation
        let kaohsiung = try XCTUnwrap(n.station(id: "4400")).railStation

        // 區間車：每站停，時間遞增，頭尾與班次一致
        let local = TrainTrip(trainNo: "1208", typeName: "區間", departureTime: "15:38", arrivalTime: "16:25", endingStation: "基隆")
        let ls = DemoTrainStops.make(trip: local, from: taipei, to: keelung, network: n, adjacency: adjacency)
        let path = try XCTUnwrap(n.path(from: "1000", to: "0900", adjacency: adjacency))
        XCTAssertEqual(ls.count, path.count)
        XCTAssertEqual(ls.first?.departure, "15:38")
        XCTAssertNil(ls.first?.arrival)
        XCTAssertEqual(ls.last?.arrival, "16:25")
        XCTAssertNil(ls.last?.departure)
        let times = ls.compactMap { $0.time.flatMap(Fmt.minutes(ofDay:)) }
        XCTAssertEqual(times.count, ls.count)
        XCTAssertEqual(times, times.sorted(), "停靠時間沒有遞增")

        // 自強：只停主要車站
        let express = TrainTrip(trainNo: "122", typeName: "自強", departureTime: "08:00", arrivalTime: "12:30", endingStation: "高雄")
        let es = DemoTrainStops.make(trip: express, from: taipei, to: kaohsiung, network: n, adjacency: adjacency)
        XCTAssertGreaterThan(es.count, 4)
        XCTAssertLessThan(es.count, try XCTUnwrap(n.path(from: "1000", to: "4400", adjacency: adjacency)).count / 2)
        for s in es.dropFirst().dropLast() {
            XCTAssertEqual(n.station(id: s.stationID)?.major, true, "\(s.name) 不是主要車站")
        }
        let et = es.compactMap { $0.time.flatMap(Fmt.minutes(ofDay:)) }
        XCTAssertEqual(et, et.sorted())
    }

    func testTDXStopTimesMapping() throws {
        let json = """
        {"TrainTimetables":[{"TrainInfo":{"TrainNo":"1214","TrainTypeName":{"Zh_tw":"區間","En":"Local"},"TrainTypeCode":"6",
          "StartingStationName":{"Zh_tw":"新竹"},"EndingStationName":{"Zh_tw":"基隆"},"TripLine":0,"BikeFlag":1},
          "StopTimes":[
            {"StopSequence":2,"StationID":"1010","StationName":{"Zh_tw":"萬華"},"ArrivalTime":"16:02","DepartureTime":"16:03"},
            {"StopSequence":1,"StationID":"1020","StationName":{"Zh_tw":"板橋"},"ArrivalTime":"15:55","DepartureTime":"15:56"},
            {"StopSequence":3,"StationID":"1000","StationName":{"Zh_tw":"臺北"},"ArrivalTime":"16:06","DepartureTime":"16:07"},
            {"StopSequence":4,"StationID":"0900","StationName":{"Zh_tw":"基隆"},"ArrivalTime":"16:50","DepartureTime":"16:50"}]}]}
        """
        let list = try JSONDecoder().decode(TDXRailRaw.TRATimetableList.self, from: Data(json.utf8))
        let trips = TDXRailMapper.traTrips(list.TrainTimetables ?? [], from: "1000", to: "0900", delays: ["1214": 4], fares: ["6": 41])
        let trip = try XCTUnwrap(trips.first)
        XCTAssertEqual(trip.departureTime, "16:07")
        XCTAssertEqual(trip.arrivalTime, "16:50")
        XCTAssertEqual(trip.startingStation, "新竹")
        XCTAssertNil(trip.tripLine)
        XCTAssertEqual(trip.stops.map(\.name), ["板橋", "萬華", "臺北", "基隆"])
        XCTAssertEqual(trip.stops.first?.departure, "15:56")

        let live = """
        {"TrainLiveBoards":[{"TrainNo":"1212","StationID":"1000","TrainStationStatus":1,"DelayTime":3},
          {"TrainNo":"1214","StationID":"1010","StationName":{"Zh_tw":"萬華"},"TrainStationStatus":2,"DelayTime":4}]}
        """
        let boards = try JSONDecoder().decode(TDXRailRaw.TRALiveBoardList.self, from: Data(live.utf8))
        let pos = try XCTUnwrap(TDXRailMapper.livePosition(boards.TrainLiveBoards ?? [], trainNo: "1214"))
        XCTAssertEqual(pos.stationName, "萬華")
        XCTAssertEqual(pos.statusText, "已離站")
        XCTAssertEqual(pos.delayMinutes, 4)
        XCTAssertEqual(TDXRailMapper.tripLineName("2"), "海線")
    }

    func testFareMapPicksRegularRouteFare() throws {
        // 臺北→高雄：每個車種兩筆（西部幹線 994、繞行東部 1286），應取 994
        let json = """
        {"ODFares":[
          {"TrainType":11,"Fares":[{"TicketType":1,"FareClass":1,"CabinClass":1,"Price":994},{"TicketType":1,"FareClass":3,"CabinClass":1,"Price":497}]},
          {"TrainType":11,"Fares":[{"TicketType":1,"FareClass":1,"CabinClass":1,"Price":1286},{"TicketType":1,"FareClass":3,"CabinClass":1,"Price":643}]},
          {"TrainType":6,"Fares":[{"TicketType":1,"FareClass":1,"CabinClass":1,"Price":829}]},
          {"TrainType":6,"Fares":[{"TicketType":1,"FareClass":1,"CabinClass":1,"Price":640}]}]}
        """
        let raw = try JSONDecoder().decode(TDXRailRaw.TRAFareList.self, from: Data(json.utf8))
        let map = TDXRailMapper.traFareMap(raw.ODFares ?? [])
        XCTAssertEqual(map["11"], 994)
        XCTAssertEqual(map["6"], 640)
    }

    func testDemoTripsUseDistance() async throws {
        let n = try network()
        let taipei = try XCTUnwrap(n.station(id: "1000")).railStation
        let kaohsiung = try XCTUnwrap(n.station(id: "4400")).railStation
        let banqiao = try XCTUnwrap(n.station(id: "1020")).railStation
        let provider = DemoRailProvider(system: .tra)
        let far = provider.demoDistanceKm(from: taipei, to: kaohsiung)
        XCTAssertEqual(far, 371, accuracy: 60) // 實際鐵路距離約 371 公里
        let near = provider.demoDistanceKm(from: taipei, to: banqiao)
        XCTAssertLessThan(near, 15)
        let trips = try await provider.trips(from: taipei, to: kaohsiung, date: Date())
        let express = try XCTUnwrap(trips.first { $0.typeName == "自強" })
        XCTAssertGreaterThan(express.durationMinutes ?? 0, 200)
        XCTAssertEqual(Double(express.fare ?? 0), 843, accuracy: 150) // 實際自強號票價 843 元
        let stations = try await provider.stations()
        XCTAssertEqual(stations.count, n.stations.count)
    }

    func testMountainSeaSection() throws {
        let n = try network()
        let adjacency = n.buildAdjacency()
        let branch = n.mountainSeaBranchStations()
        func id(_ name: String) throws -> String { try XCTUnwrap(n.stations.first { $0.name == name }).id }
        for name in ["苗栗", "豐原", "臺中", "大甲", "沙鹿", "談文", "追分"] {
            XCTAssertTrue(branch.contains(try id(name)), name)
        }
        for name in ["竹南", "彰化", "新竹", "嘉義", "臺北"] {
            XCTAssertFalse(branch.contains(try id(name)), name)
        }
        func passes(_ a: String, _ b: String) throws -> Bool {
            n.passesMountainSeaSection(from: try id(a), to: try id(b), adjacency: adjacency, branch: branch)
        }
        XCTAssertTrue(try passes("臺北", "嘉義"))
        XCTAssertTrue(try passes("臺北", "苗栗"))
        XCTAssertTrue(try passes("彰化", "七堵"))
        XCTAssertTrue(try passes("大甲", "臺北"))
        XCTAssertFalse(try passes("臺北", "基隆"))
        XCTAssertFalse(try passes("臺北", "新竹"))
        XCTAssertFalse(try passes("臺北", "竹南"))
        XCTAssertFalse(try passes("彰化", "嘉義"))
        XCTAssertFalse(try passes("臺北", "花蓮"))
    }

    /// 車站卡片左右欄：接下來三站平均經度偏東的方向放右邊
    func testNextStationsHeadingEastWest() throws {
        let n = try network()
        let adjacency = n.buildAdjacency()
        func id(_ name: String) throws -> String { try XCTUnwrap(n.stations.first { $0.name == name }, name).id }
        func lon(_ from: String, _ to: String) throws -> Double {
            try XCTUnwrap(n.nextStationsLongitude(from: try id(from), toward: try id(to), adjacency: adjacency), "\(from)→\(to)")
        }
        XCTAssertEqual(n.nextStations(from: try id("臺北"), toward: try id("基隆"), adjacency: adjacency).count, 3)
        XCTAssertGreaterThan(try lon("臺北", "基隆"), try lon("臺北", "新竹"), "臺北：往基隆在右")
        XCTAssertGreaterThan(try lon("屏東", "潮州"), try lon("屏東", "新左營"), "屏東：往潮州在右、北上在左")
        XCTAssertGreaterThan(try lon("高雄", "潮州"), try lon("高雄", "新左營"), "高雄：往潮州在右、北上在左")
        // 離終點不到三站時，有幾站算幾站
        XCTAssertEqual(n.nextStations(from: try id("七堵"), toward: try id("基隆"), adjacency: adjacency).last?.name, "基隆")
    }

    /// 欄位標題：下一站，加上下一站之後最近的特等／一等站
    func testHeadingStationNames() throws {
        let n = try network()
        let adjacency = n.buildAdjacency()
        func id(_ name: String) throws -> String { try XCTUnwrap(n.stations.first { $0.name == name }, name).id }
        func names(_ from: String, _ to: String) throws -> [String] {
            n.headingStationNames(from: try id(from), toward: try id(to), adjacency: adjacency)
        }
        XCTAssertEqual(try names("臺北", "基隆"), ["松山", "南港"], "下一站松山是一等站：再往後找南港")
        XCTAssertEqual(try names("臺北", "新竹"), ["萬華", "板橋"])
        XCTAssertEqual(try names("屏東", "潮州"), ["歸來", "潮州"])
        XCTAssertEqual(try names("屏東", "新左營").last, "高雄")
        XCTAssertEqual(try names("八堵", "基隆"), ["三坑", "基隆"])
        XCTAssertTrue(TRAStationClass.isFirstClassOrAbove("台北"), "台／臺視為相同")
        XCTAssertFalse(TRAStationClass.isFirstClassOrAbove("鳳山"))
    }
}
