import XCTest
@testable import TaiwanTransit

final class MetroTests: XCTestCase {
    private func network() throws -> MetroNetwork {
        try XCTUnwrap(MetroNetwork.loadBundled(bundle: Bundle(for: TaiwanTransitBundleToken.self)), "內建捷運路網載入失敗")
    }

    func testRawBundledDataHasFourSystems() throws {
        let raw = try XCTUnwrap(MetroNetwork.loadBundled(bundle: Bundle(for: TaiwanTransitBundleToken.self), merged: false))
        XCTAssertEqual(raw.systems.map(\.id), ["TRTC", "TYMC", "TMRT", "KRTC"])
    }

    func testBundledNetworkIsComplete() throws {
        let net = try network()
        // 臺北捷運與桃園機場捷運合併成同一張圖
        XCTAssertEqual(net.systems.map(\.id), ["TRTC", "TMRT", "KRTC"])
        let trtc = try XCTUnwrap(net.systems.first)
        XCTAssertEqual(trtc.name, "台北捷運・機捷")
        XCTAssertEqual(Set(trtc.lines.map(\.id)), ["BR", "R", "G", "O", "BL", "Y", "V", "K", "LB", "A"])
        XCTAssertEqual(trtc.stations.filter { $0.tdxOperator == "TYMC" }.count, 22)
        for system in net.systems {
            let ids = Set(system.stations.map(\.id))
            for line in system.lines {
                XCTAssertFalse(line.branches.isEmpty)
                XCTAssertFalse(line.segments.isEmpty, "\(system.id) \(line.id) 沒有線型")
                for branch in line.branches {
                    XCTAssertGreaterThanOrEqual(branch.count, 2)
                    for sid in branch { XCTAssertTrue(ids.contains(sid), "\(sid) 不在車站清單") }
                }
            }
            XCTAssertTrue(system.stations.allSatisfy { !$0.code.isEmpty && $0.location.isValid })
        }
    }

    func testTransferStationLines() throws {
        let trtc = try XCTUnwrap(try network().systems.first { $0.id == "TRTC" })
        let mainStation = try XCTUnwrap(trtc.stations.first { $0.name == "台北車站" })
        XCTAssertEqual(Set(trtc.lines(serving: mainStation).map(\.id)), ["BL", "R", "A"])
    }

    func testAirportLineTransferStations() throws {
        let system = try trtc()
        func lines(_ name: String) throws -> Set<String> {
            Set(system.lines(serving: try XCTUnwrap(system.stations.first { $0.name == name }, name)).map(\.id))
        }
        XCTAssertEqual(try lines("三重"), ["O", "A"])
        XCTAssertEqual(try lines("新北產業園區"), ["Y", "A"])
        // 地圖上轉乘站只畫一個點
        XCTAssertEqual(system.uniqueStations.filter { $0.name == "台北車站" }.count, 1)
    }

    func testJourneyToAirportUsesAirportLineTiming() throws {
        let system = try trtc()
        let from = try XCTUnwrap(system.stations.first { $0.name == "南港展覽館" })
        let to = try XCTUnwrap(system.stations.first { $0.name == "機場第一航廈" })
        let j = try XCTUnwrap(MetroRouter.journey(in: system, from: from, to: to))
        XCTAssertEqual(j.legs.last?.lineID, "A")
        XCTAssertEqual(j.transfers, 1)
        // 板南線 11 站×2 分＋轉乘 5 分＋機捷 11 站×4 分
        XCTAssertEqual(j.estimatedMinutes, 71)
        let dests = MetroGraph(system: system).destinations(from: from)
        XCTAssertEqual(dests["機場第一航廈"]?.estimatedMinutes, j.estimatedMinutes)
    }

    func testNoFareEstimateAcrossAirportLine() throws {
        let system = try trtc()
        let origin = try XCTUnwrap(system.stations.first { $0.name == "台北車站" })
        let dests = MetroGraph(system: system).destinations(from: origin)
        let airport = try XCTUnwrap(dests["機場第一航廈"])
        XCTAssertTrue(airport.fareLines.contains("A"))
        XCTAssertFalse(MetroFareEstimator.canEstimate(system: system, lines: airport.fareLines))
        XCTAssertTrue(MetroFareEstimator.canEstimate(system: system, lines: try XCTUnwrap(dests["淡水"]).fareLines))
    }

    func testTDXOperatorPairing() throws {
        let system = try trtc()
        func st(_ name: String) throws -> MetroStation { try XCTUnwrap(system.stations.first { $0.name == name }, name) }
        // 台北車站→機場：用機捷站碼 A1 查 TYMC
        let pair = try XCTUnwrap(MetroLiveService.commonOperatorPair(from: try st("台北車站"), to: try st("機場第一航廈"), system: system))
        XCTAssertEqual(pair.from.code, "A1")
        XCTAssertEqual(pair.from.tdxOperator, "TYMC")
        XCTAssertEqual(pair.to.code, "A12")
        // 淡水→機場：沒有共同營運單位
        XCTAssertNil(MetroLiveService.commonOperatorPair(from: try st("淡水"), to: try st("機場第一航廈"), system: system))
        // 台北車站跨兩個營運單位，各查一次
        XCTAssertEqual(Set(MetroLiveService.originsByOperator(try st("台北車站"), system: system).map(\.tdxOperator)), ["TRTC", "TYMC"])
    }

    func testJourneyWithTransfer() throws {
        let trtc = try XCTUnwrap(try network().systems.first { $0.id == "TRTC" })
        let from = try XCTUnwrap(trtc.stations.first { $0.name == "西門" })
        let to = try XCTUnwrap(trtc.stations.first { $0.name == "動物園" })
        let j = try XCTUnwrap(MetroRouter.journey(in: trtc, from: from, to: to))
        XCTAssertGreaterThanOrEqual(j.transfers, 1)
        XCTAssertEqual(j.legs.first?.from, "西門")
        XCTAssertEqual(j.legs.last?.to, "動物園")
        XCTAssertGreaterThan(j.estimatedMinutes, 20)
        XCTAssertLessThan(j.estimatedMinutes, 70)
    }

    func testJourneySameLine() throws {
        let trtc = try XCTUnwrap(try network().systems.first { $0.id == "TRTC" })
        let from = try XCTUnwrap(trtc.stations.first { $0.code == "BL01" })
        let to = try XCTUnwrap(trtc.stations.first { $0.code == "BL05" })
        let j = try XCTUnwrap(MetroRouter.journey(in: trtc, from: from, to: to))
        XCTAssertEqual(j.transfers, 0)
        XCTAssertEqual(j.totalStops, 4)
    }

    // MARK: 從某站到所有車站

    private func trtc() throws -> MetroSystem {
        try XCTUnwrap(try network().systems.first { $0.id == "TRTC" })
    }

    func testDestinationsFromMainStationCoverWholeNetwork() throws {
        let system = try trtc()
        let origin = try XCTUnwrap(system.stations.first { $0.name == "台北車站" })
        let dests = MetroGraph(system: system).destinations(from: origin)
        // 每個車站都算得到
        XCTAssertEqual(Set(dests.keys), Set(system.stations.map(\.name)))
        // 出發站
        XCTAssertEqual(dests["台北車站"]?.stops, 0)
        XCTAssertEqual(dests["台北車站"]?.distanceKm ?? -1, 0, accuracy: 0.001)
        // 同線直達：台北車站 → 淡水（R10→R28，18 站，免轉乘）
        let tamsui = try XCTUnwrap(dests["淡水"])
        XCTAssertEqual(tamsui.stops, 18)
        XCTAssertEqual(tamsui.transfers, 0)
        XCTAssertEqual(tamsui.estimatedMinutes, 36)
        // 起點在轉乘站，往板南線方向不算轉乘
        XCTAssertEqual(dests["南港展覽館"]?.transfers, 0)
        XCTAssertEqual(dests["南港展覽館"]?.stops, 11)
        // 需轉乘
        XCTAssertGreaterThanOrEqual(dests["動物園"]?.transfers ?? 0, 1)
    }

    func testDestinationsMatchSingleJourney() throws {
        let system = try trtc()
        let origin = try XCTUnwrap(system.stations.first { $0.name == "南港展覽館" })
        let dests = MetroGraph(system: system).destinations(from: origin)
        let tamsuiStation = try XCTUnwrap(system.stations.first { $0.name == "淡水" })
        let journey = try XCTUnwrap(MetroRouter.journey(in: system, from: origin, to: tamsuiStation))
        XCTAssertEqual(dests["淡水"]?.stops, journey.totalStops)
        XCTAssertEqual(dests["淡水"]?.transfers, journey.transfers)
        XCTAssertEqual(dests["淡水"]?.estimatedMinutes, journey.estimatedMinutes)
    }

    func testFareEstimateRules() {
        XCTAssertEqual(MetroFareEstimator.taipei(distanceKm: 0), 20)
        XCTAssertEqual(MetroFareEstimator.taipei(distanceKm: 5), 20)
        XCTAssertEqual(MetroFareEstimator.taipei(distanceKm: 5.1), 25)
        XCTAssertEqual(MetroFareEstimator.taipei(distanceKm: 8), 25)
        XCTAssertEqual(MetroFareEstimator.taipei(distanceKm: 8.1), 30)
        XCTAssertEqual(MetroFareEstimator.taipei(distanceKm: 29), 60)
        XCTAssertEqual(MetroFareEstimator.taipei(distanceKm: 120), 65)
    }

    func testFareEstimatesAreReasonable() throws {
        let system = try trtc()
        let origin = try XCTUnwrap(system.stations.first { $0.name == "台北車站" })
        let dests = MetroGraph(system: system).destinations(from: origin)
        // 相鄰站最低票價
        XCTAssertEqual(MetroFareEstimator.taipei(distanceKm: try XCTUnwrap(dests["善導寺"]).distanceKm), 20)
        // 台北車站→淡水實際票價 50 元，路網距離約 21 公里
        let tamsuiKm = try XCTUnwrap(dests["淡水"]).distanceKm
        XCTAssertEqual(tamsuiKm, 21, accuracy: 3)
        XCTAssertEqual(MetroFareEstimator.taipei(distanceKm: tamsuiKm), 50, accuracy: 5)
        // 票價隨距離遞增
        let near = MetroFareEstimator.taipei(distanceKm: try XCTUnwrap(dests["中山"]).distanceKm)
        XCTAssertLessThanOrEqual(near, MetroFareEstimator.taipei(distanceKm: tamsuiKm))
    }

    func testTDXFaresFromOriginMapping() throws {
        let system = try trtc()
        let json = #"""
        [{"OriginStationID":"BL12","DestinationStationID":"BL13","Fares":[{"TicketType":1,"FareClass":1,"Price":20},{"TicketType":3,"FareClass":4,"Price":8}],"TravelTime":2},
         {"OriginStationID":"BL12","DestinationStationID":"BL23","Fares":[{"TicketType":3,"FareClass":1,"Price":30},{"TicketType":1,"FareClass":1,"Price":35}],"TravelTime":21},
         {"OriginStationID":"BL12","DestinationStationID":"ZZ99","Fares":[{"TicketType":1,"FareClass":1,"Price":99}]}]
        """#
        let raw = try HTTPClient.decode([TDXMetroRaw.ODFare].self, from: Data(json.utf8))
        let result = MetroLiveService.mapOrigin(raw, system: system, operator: "TRTC")
        XCTAssertEqual(result.fares["善導寺"], 20)
        XCTAssertEqual(result.fares["南港展覽館"], 35) // 單程票優先於電子票證
        XCTAssertEqual(result.minutes["南港展覽館"], 21)
        XCTAssertEqual(result.fares.count, 2) // 未知站碼略過
    }

    // MARK: 地圖站點對齊

    func testSnapProjectsOntoSegment() {
        // 東西向線段，點在線北邊約 11 公尺
        let seg = [GeoPoint(lat: 25.0, lon: 121.50), GeoPoint(lat: 25.0, lon: 121.51)]
        let p = GeoPoint(lat: 25.0001, lon: 121.505)
        let s = MetroMapLayout.snap(p, to: [seg])
        XCTAssertEqual(s.lat, 25.0, accuracy: 1e-7)
        XCTAssertEqual(s.lon, 121.505, accuracy: 1e-7)
        // 太遠（> 80 公尺）不移動
        let far = GeoPoint(lat: 25.01, lon: 121.505)
        XCTAssertEqual(MetroMapLayout.snap(far, to: [seg]), far)
    }

    func testEveryDotSitsOnItsLineCenterline() throws {
        for system in try network().systems {
            let layout = MetroMapLayout(system: system)
            var lineOf: [String: MetroLine] = [:]
            for line in system.lines { for b in line.branches { for sid in b where lineOf[sid] == nil { lineOf[sid] = line } } }
            for dot in layout.dots {
                for sid in dot.stationIDs {
                    let line = try XCTUnwrap(lineOf[sid])
                    let onLine = MetroMapLayout.snap(dot.point, to: line.segments, maxMeters: .infinity)
                    // 單站點應完全在線上；多線合併點（月台相距 ≤35m）距各線不超過 20 公尺
                    let tolerance = dot.stationIDs.count == 1 ? 0.5 : 20
                    XCTAssertLessThanOrEqual(dot.point.distance(to: onLine), tolerance,
                                             "\(system.id) \(dot.name)（\(sid)）偏離 \(line.id) 線 \(Int(dot.point.distance(to: onLine))) 公尺")
                }
            }
        }
    }

    func testEveryStationAppearsExactlyOnceAndOnePrimaryPerName() throws {
        for system in try network().systems {
            let layout = MetroMapLayout(system: system)
            let ids = layout.dots.flatMap(\.stationIDs)
            XCTAssertEqual(ids.count, system.stations.count, system.id)
            XCTAssertEqual(Set(ids), Set(system.stations.map(\.id)), system.id)
            for name in Set(system.stations.map(\.name)) {
                XCTAssertEqual(layout.dots.filter { $0.name == name && $0.isPrimary }.count, 1, "\(name) 主要站點數量不對")
            }
        }
    }

    func testFarApartTransferPlatformsAreLinked() throws {
        let layout = MetroMapLayout(system: try trtc())
        // 台北車站三條線月台相距數百公尺：各線各一點，並以轉乘線連接
        let main = layout.dots.filter { $0.name == "台北車站" }
        XCTAssertGreaterThanOrEqual(main.count, 2)
        XCTAssertTrue(main.allSatisfy(\.isInterchange))
        let link = try XCTUnwrap(layout.links.first { $0.id == "link-台北車站" })
        XCTAssertEqual(link.points.count, main.count)
        // 一般站不會有轉乘線
        XCTAssertNil(layout.links.first { $0.id == "link-善導寺" })
        XCTAssertFalse(try XCTUnwrap(layout.dots.first { $0.name == "善導寺" }).isInterchange)
    }

    func testMetroFareMapping() throws {
        let raw = try HTTPClient.decode([TDXMetroRaw.ODFare].self, from: Data(#"[{"Fares":[{"TicketType":1,"FareClass":1,"Price":25},{"TicketType":3,"FareClass":1,"Price":25},{"TicketType":3,"FareClass":4,"Price":10}],"TravelTime":18}]"#.utf8))
        let fares = MetroLiveService.mapFares(raw)
        XCTAssertEqual(fares.map(\.label), ["單程票・成人", "電子票證・成人", "電子票證・敬老"])
        XCTAssertEqual(raw.first?.TravelTime, 18)
    }
}
