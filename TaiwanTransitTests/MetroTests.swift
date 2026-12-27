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

    func testTamsuiUsesTheRegisteredOutlineWithMixedBorders() throws {
        let data = try XCTUnwrap(StationExitData.bundledByKey["TRTC|淡水"])
        // 刻意換中心點，官方輪廓與出口都應保留地理座標。
        let plan = StationExitPlan(station: data, center: .taipeiMainStation)
        let footprint = try XCTUnwrap(plan.footprints.first)
        XCTAssertEqual(plan.footprints, data.footprints)
        XCTAssertTrue(plan.concourses.isEmpty && plan.passages.isEmpty)
        XCTAssertEqual(plan.exits.map(\.ref), ["1", "2", "3"])
        for style in [StationFootprint.Edge.solid, .dashed, .open] {
            let count = footprint.edges.filter { $0 == style }.count
            XCTAssertGreaterThan(count, 0)
            XCTAssertEqual(footprint.lines(for: style).reduce(0) { $0 + $1.count - 1 }, count)
        }
    }

    /// 北捷官方出入口座標補上的車站：單一出口的站顯示「出口」，多出口的照官方編號
    func testOfficialTRTCExitsFillPreviouslyMissingStations() throws {
        for name in ["中山國中", "六張犁", "辛亥", "萬芳醫院", "新店", "景安", "台北橋", "三重國小"] {
            let data = try XCTUnwrap(StationExitData.bundledByKey["TRTC|\(name)"], name)
            XCTAssertEqual(data.exits.map(\.ref), ["出口"], name)
        }
        let industrialPark = try XCTUnwrap(StationExitData.bundledByKey["TRTC|新北產業園區"])
        XCTAssertFalse(industrialPark.exits.isEmpty)
        XCTAssertEqual(StationExitData.bundledByKey["TRTC|忠孝敦化"]?.exits.map(\.ref), ["1", "2", "3", "4", "5", "6", "7", "8"])
        XCTAssertEqual(StationExitData.bundledByKey["TRTC|象山"]?.exits.map(\.ref), ["1", "2", "3"])
    }

    /// 信義線東延段：象山 R02 仍在，終點廣慈/奉天宮是 R01
    func testXinyiLineEndsXiangshanThenGuangci() throws {
        let raw = try XCTUnwrap(MetroNetwork.loadBundled(bundle: Bundle(for: TaiwanTransitBundleToken.self), merged: false))
        let trtc = try XCTUnwrap(raw.systems.first { $0.id == "TRTC" })
        let codes = Dictionary(trtc.stations.map { ($0.name, $0.code) }, uniquingKeysWith: { a, _ in a })
        XCTAssertEqual(codes["象山"], "R02")
        XCTAssertEqual(codes["廣慈/奉天宮"], "R01")
    }

    /// 新北投支線、小碧潭支線用自己的顏色畫線、標站
    func testBranchLinesHaveTheirOwnColour() throws {
        let trtc = try XCTUnwrap(network().systems.first)
        let red = try XCTUnwrap(trtc.lines.first { $0.id == "R" })
        let green = try XCTUnwrap(trtc.lines.first { $0.id == "G" })
        XCTAssertEqual(red.color(of: "TRTC-R22A"), "#FD92A3")
        XCTAssertEqual(red.color(of: "TRTC-R22"), red.color)
        XCTAssertEqual(green.color(of: "TRTC-G03A"), "#CFDB00")
        XCTAssertEqual(green.color(of: "TRTC-G03"), green.color)
        for line in [red, green] {
            XCTAssertEqual(line.styledPaths.count, 2)
            XCTAssertFalse(line.styledPaths[1].segments.isEmpty)
        }
        let layout = MetroMapLayout(system: trtc)
        XCTAssertEqual(layout.dots.first { $0.stationIDs.contains("TRTC-R22A") }?.lineColors, ["#FD92A3"])
        XCTAssertEqual(layout.dots.first { $0.stationIDs.contains("TRTC-G03A") }?.lineColors, ["#CFDB00"])
    }

    /// 貓空纜車：四站，動物園站跟文湖線轉乘，搭到貓空約 3 段
    func testMaokongGondola() throws {
        let trtc = try XCTUnwrap(network().systems.first)
        let mk = try XCTUnwrap(trtc.lines.first { $0.id == "MK" })
        XCTAssertEqual(mk.branches, [["TRTC-MK01", "TRTC-MK02", "TRTC-MK03", "TRTC-MK04"]])
        let zoo = try XCTUnwrap(trtc.station("TRTC-BR01"))
        XCTAssertEqual(Set(trtc.lines(serving: zoo).map(\.id)), ["BR", "MK"])
        let maokong = try XCTUnwrap(trtc.station("TRTC-MK04"))
        let journey = try XCTUnwrap(MetroRouter.journey(in: trtc, from: zoo, to: maokong))
        XCTAssertEqual(journey.legs.map(\.lineID), ["MK"])
        XCTAssertEqual(journey.totalStops, 3)
        // 纜車票價另計，不用捷運公式估算
        XCTAssertFalse(MetroFareEstimator.canEstimate(system: trtc, lines: ["BR", "MK"]))
    }

    /// 地下街出口：中山、東區、西門、台北地下街都有出口，而且不會跟捷運站出口重疊（東區 1–8 就是忠孝敦化站出口）
    func testUndergroundMallExits() throws {
        let malls = Dictionary(uniqueKeysWithValues: UndergroundMall.bundled.map { ($0.name, $0) })
        XCTAssertEqual(malls["中山地下街"]?.exits.map(\.ref), ["R1", "R2", "R4", "R5", "R7", "R9", "R10", "R10"])
        XCTAssertEqual(malls["東區地下街"]?.exits.map(\.ref), (9...17).map(String.init))
        XCTAssertEqual(malls["西門地下街"]?.exits.count, 5)
        XCTAssertTrue(malls["台北地下街"]?.exits.contains { $0.ref == "Y1" } ?? false)
        let stationExits = (StationExitData.bundled?.stations ?? []).flatMap(\.exits)
        XCTAssertFalse(stationExits.isEmpty)
        for mall in malls.values {
            for exit in mall.exits {
                let nearest = stationExits.map { $0.location.distance(to: exit.location) }.min() ?? .infinity
                XCTAssertGreaterThan(nearest, 10, "\(mall.name) \(exit.ref) 跟捷運站出口重疊")
            }
        }
    }

    func testBundledNetworkIsComplete() throws {
        let net = try network()
        // 臺北捷運與桃園機場捷運合併成同一張圖
        XCTAssertEqual(net.systems.map(\.id), ["TRTC", "TMRT", "KRTC"])
        let trtc = try XCTUnwrap(net.systems.first)
        XCTAssertEqual(trtc.name, "台北捷運・機捷")
        XCTAssertEqual(Set(trtc.lines.map(\.id)), ["BR", "R", "G", "O", "BL", "Y", "V", "K", "LB", "MK", "A"])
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
        // 板南線 11 站×2 分＋轉乘機捷 10 分＋機捷 11 站×4 分
        XCTAssertEqual(j.estimatedMinutes, 76)
        let dests = MetroGraph(system: system).destinations(from: from)
        XCTAssertEqual(dests["機場第一航廈"]?.estimatedMinutes, j.estimatedMinutes)
    }

    /// 機捷台北車站（A1）與北捷台北車站分開算：中間轉乘 10 分鐘，之後的機捷各站跟著加
    func testAirportTaipeiStationNeedsTransferTime() throws {
        let system = try trtc()
        func st(_ id: String) throws -> MetroStation { try XCTUnwrap(system.station(id), id) }
        let minquan = try st("TRTC-R13"), main = try st("TRTC-R10"), a1 = try st("TYMC-A1"), a2 = try st("TYMC-A2")
        let taishan = try XCTUnwrap(system.stations.first { $0.code == "A6" })
        let graph = MetroGraph(system: system)

        // 站數估算：地圖（MetroGraph）與卡片（MetroRouter）一致
        let dests = graph.destinations(from: minquan)
        XCTAssertEqual(dests["台北車站"]?.minutes, 6)
        XCTAssertEqual(dests["機捷台北車站"]?.minutes, 16)
        for origin in [minquan, main, a1] {
            let dests = graph.destinations(from: origin)
            for to in system.stations {
                let j = try XCTUnwrap(MetroRouter.journey(in: system, from: origin, to: to))
                XCTAssertEqual(j.estimatedMinutes, dests[to.placeName]?.minutes, "\(origin.placeName)→\(to.placeName)")
            }
        }

        // 兩個台北車站之間用走的；從北捷台北車站到機捷各站多 10 分鐘，從機捷站出發不用
        let walk = try XCTUnwrap(MetroRouter.journey(in: system, from: main, to: a1))
        XCTAssertTrue(walk.legs.isEmpty)
        XCTAssertEqual(walk.estimatedMinutes, 10)
        XCTAssertEqual(graph.destinations(from: main)[taishan.name]?.minutes, 10 + 5 * 4)
        XCTAssertEqual(graph.destinations(from: a1)[taishan.name]?.minutes, 5 * 4)
        XCTAssertEqual(graph.destinations(from: a1)["台北車站"]?.minutes, 10)

        // 北捷官方時間：台北車站 6 分照用，機捷沒有官方時間的站接著加
        let official = graph.minutes(from: minquan, official: ["TRTC-R10": 6, "TRTC-BL12": 6, "TRTC-O15": 11])
        XCTAssertEqual(official["台北車站"], 6)
        XCTAssertEqual(official["機捷台北車站"], 16)
        XCTAssertEqual(official["三重"], 11)
        // 三重轉乘 5 分＋機捷 4 站，比繞到台北車站快
        XCTAssertEqual(official[taishan.name], 11 + 5 + 4 * 4)

        // 從機捷站出發：台北橋在三重轉乘比走去北捷快，不套用「先走 10 分鐘」的官方時間
        let bridge = try XCTUnwrap(system.stations.first { $0.name == "台北橋" })
        let fromA1 = graph.minutes(from: a1, official: [bridge.id: 24, "TRTC-R11": 12, a2.id: 5])
        XCTAssertEqual(fromA1["中山"], 12)
        XCTAssertEqual(fromA1["三重"], 5)
        XCTAssertLessThan(try XCTUnwrap(fromA1["台北橋"]), 24)
        XCTAssertNil(MetroLiveService.walkMinutes(from: a1, boarding: main, alighting: bridge, to: bridge, system: system))
        XCTAssertEqual(MetroLiveService.walkMinutes(from: a1, boarding: main, alighting: minquan, to: minquan, system: system), 10)
        XCTAssertEqual(MetroLiveService.walkMinutes(from: minquan, boarding: minquan, alighting: main, to: a1, system: system), 10)
        XCTAssertEqual(MetroLiveService.walkMinutes(from: minquan, boarding: minquan, alighting: main, to: main, system: system), 0)
        // 一般轉乘維持 5 分鐘
        XCTAssertEqual(MetroTiming.transferMinutes(from: try st("TRTC-R13"), to: try st("TRTC-O11")), 5)
    }

    @MainActor
    func testMapShowsDifferentTimesForBothTaipeiStations() throws {
        let system = try trtc()
        let model = MetroOriginModel()
        model.select(try XCTUnwrap(system.station("TRTC-R13")), in: system)
        let main = try XCTUnwrap(system.station("TRTC-R10")), a1 = try XCTUnwrap(system.station("TYMC-A1"))
        XCTAssertEqual(model.label(for: main), "6分")
        XCTAssertEqual(model.label(for: a1), "16分")
        model.select(main, in: system)
        XCTAssertTrue(model.isOrigin(main))
        XCTAssertFalse(model.isOrigin(a1))
        XCTAssertEqual(model.label(for: a1), "10分")
    }

    func testDanhaiBlueCoastLineReachesFishermansWharf() throws {
        let system = try trtc()
        func st(_ name: String) throws -> MetroStation { try XCTUnwrap(system.stations.first { $0.name == name }, name) }
        // 藍海線：紅樹林 → 濱海沙崙 → 台北海洋大學 → 沙崙 → 淡水漁人碼頭（不必轉乘）
        let j = try XCTUnwrap(MetroRouter.journey(in: system, from: try st("紅樹林"), to: try st("淡水漁人碼頭")))
        XCTAssertEqual(j.transfers, 0)
        XCTAssertEqual(j.totalStops, 11)
        XCTAssertEqual(j.legs.first?.lineID, "V")
        // 綠山線的崁頂到漁人碼頭要經過濱海沙崙
        let k = try XCTUnwrap(MetroRouter.journey(in: system, from: try st("崁頂"), to: try st("淡水漁人碼頭")))
        XCTAssertEqual(k.totalStops, 5)
        XCTAssertTrue(try st("沙崙").location.isValid)
    }

    func testAirportLineShowsTrainTypeAndDepartureTime() throws {
        let json = """
        [
          {"LineID":"A","StationID":"A1","DestinationStationName":{"Zh_tw":"機場第二航廈站"},
           "ServiceDay":{"Monday":true,"Tuesday":true,"Wednesday":true,"Thursday":true,"Friday":true,"Saturday":false,"Sunday":false},
           "Timetables":[{"DepartureTime":"17:15","TrainType":2},{"DepartureTime":"17:30","TrainType":2},{"DepartureTime":"17:20","TrainType":1}]},
          {"LineID":"A","StationID":"A1","DestinationStationName":{"Zh_tw":"老街溪站"},
           "Timetables":[{"DepartureTime":"17:08","TrainType":1},{"DepartureTime":"17:23","TrainType":1}]}
        ]
        """
        let raw = try JSONDecoder().decode([TDXMetroRaw.StationTimeTable].self, from: Data(json.utf8))
        let now = try XCTUnwrap(ISO8601DateFormatter().date(from: "2026-12-01T17:10:30+08:00"))
        let board = MetroLiveService.nextDepartures(raw, now: now)
        // 每個目的地、每個車種各一班
        XCTAssertEqual(board.map(\.destination), ["機場第二航廈站", "機場第二航廈站", "老街溪站"])
        XCTAssertEqual(board.map(\.trainType), [.express, .commuter, .commuter])
        XCTAssertEqual(board.map(\.minutes), [5, 10, 13])
        let express = try XCTUnwrap(ISO8601DateFormatter().date(from: "2026-12-01T17:15:00+08:00"))
        XCTAssertEqual(board.first?.departure, express)

        // 機場捷運以時刻表為準（有車種、開車時間），即時資料不覆蓋
        let live = [MetroArrival(lineID: "A", destination: "機場第二航廈站", minutes: 0)]
        let merged = MetroLiveService.merge(live: live, scheduled: board)
        XCTAssertEqual(merged.count, 3)
        XCTAssertTrue(merged.allSatisfy { $0.trainType != nil })

        // 欄位較窄時去掉「站」字，但「台北車站」不能變成「台北車」
        XCTAssertEqual(MetroStationSheet.shortName("機場第二航廈站"), "機場第二航廈")
        XCTAssertEqual(MetroStationSheet.shortName("台北車站"), "台北車站")
        XCTAssertEqual(MetroStationSheet.shortName("老街溪站"), "老街溪")
    }

    func testArrivalSidesSplitByDirection() throws {
        let system = try trtc()
        func st(_ name: String) throws -> MetroStation { try XCTUnwrap(system.stations.first { $0.name == name }, name) }
        let taipei = try st("台北車站")
        let red = try XCTUnwrap(system.line(forArrivalLineID: "R", at: taipei))
        XCTAssertEqual(red.id, "R")
        // 往淡水、北投在右；往大安、廣慈/奉天宮在左
        XCTAssertEqual(system.side(toward: "淡水", from: taipei, on: red), .right)
        XCTAssertEqual(system.side(toward: "北投", from: taipei, on: red), .right)
        XCTAssertEqual(system.side(toward: "大安", from: taipei, on: red), .left)
        XCTAssertEqual(system.side(toward: "廣慈/奉天宮", from: taipei, on: red), .left)
        XCTAssertEqual(system.side(toward: "淡水站", from: taipei, on: red), .right)
        XCTAssertNil(system.side(toward: "不存在", from: taipei, on: red))
        // 板南線：往南港展覽館（BL23）在右、往頂埔（BL01）在左
        let blue = try XCTUnwrap(system.line(forArrivalLineID: "BL", at: taipei))
        XCTAssertEqual(system.side(toward: "南港展覽館", from: taipei, on: blue), .right)
        XCTAssertEqual(system.side(toward: "頂埔", from: taipei, on: blue), .left)
        // 端點站：機場捷運台北車站（A1）只有一個方向；淡水信義線台北車站不是
        let airport = try XCTUnwrap(system.line(forArrivalLineID: "A", at: taipei))
        XCTAssertTrue(system.isTerminal(taipei, on: airport))
        XCTAssertFalse(system.isTerminal(taipei, on: red))
        XCTAssertTrue(system.isTerminal(try st("淡水"), on: red))
        // 北投是新北投支線的頭，但在主線中間，不算端點站
        XCTAssertFalse(system.isTerminal(try st("北投"), on: red))
        // 不經過這一站的路線不會被配到
        XCTAssertNil(system.line(forArrivalLineID: "BR", at: taipei))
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
        XCTAssertEqual(Set(dests.keys), Set(system.stations.map(\.placeName)))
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

    // MARK: 官方票價表

    /// 臺北捷運與環狀線的每一站都在票價表裡，來回同價，優惠票是全票的四折
    func testOfficialFareTableCoversEveryStation() throws {
        let system = try trtc()
        let table = try XCTUnwrap(MetroFareTable.shared)
        XCTAssertNotNil(table.effectiveText.wholeMatch(of: /20\d\d\/\d{1,2}\/\d{1,2}/), table.effectiveText)
        let names = Set(system.stations.filter { MetroLiveService.isTRTCLive($0, system: system) }.map(\.name)).sorted()
        XCTAssertGreaterThan(names.count, 100)
        for (i, a) in names.enumerated() {
            XCTAssertNil(table.fare(from: a, to: a))
            for b in names[..<i] {
                let fare = try XCTUnwrap(table.fare(from: a, to: b), "\(a)→\(b)")
                XCTAssertEqual(table.fare(from: b, to: a), fare)
                XCTAssertTrue((20...65).contains(fare.full), "\(a)→\(b) \(fare)")
                XCTAssertEqual(fare.concession * 5, fare.full * 2, "\(a)→\(b) \(fare)")
            }
        }
    }

    /// 與臺北捷運公司公布的票價表核對幾組；機場捷運、輕軌、三鶯線、貓纜與其他城市不適用
    func testOfficialFares() throws {
        let system = try trtc()
        func place(_ name: String) throws -> MetroStation { try XCTUnwrap(system.stations.first { $0.placeName == name }, name) }
        func fare(_ a: String, _ b: String) throws -> Int? { MetroFareTable.official(from: try place(a), to: try place(b), system: system)?.full }
        XCTAssertEqual(try fare("台北車站", "西門"), 20)
        XCTAssertEqual(try fare("台北車站", "三重"), 25)
        XCTAssertEqual(try fare("台北車站", "淡水"), 50)
        // 用距離公式會算成 60 元
        XCTAssertEqual(try fare("六張犁", "淡水"), 55)
        XCTAssertEqual(try fare("南港展覽館", "淡水"), 65)
        // 環狀線（新北捷運營運）與臺北捷運是同一套票價
        XCTAssertEqual(try fare("新北產業園區", "大坪林"), 40)
        XCTAssertEqual(try fare("新北產業園區", "西門"), 30)
        // 從機捷台北車站走到北捷再上車
        XCTAssertEqual(try fare("機捷台北車站", "西門"), 20)
        // 兩站都在機場捷運上：搭的是機捷
        XCTAssertNil(try fare("機捷台北車站", "三重"))
        XCTAssertNil(try fare("三重", "新北產業園區"))
        XCTAssertNil(try fare("台北車站", "機場第一航廈"))
        XCTAssertNil(try fare("紅樹林", "淡水漁人碼頭"))
        XCTAssertNil(try fare("動物園", "貓空"))
        let other = try XCTUnwrap(network().systems.first { $0.id == "TMRT" })
        XCTAssertNil(MetroFareTable.official(from: other.stations[0], to: other.stations[1], system: other))
    }

    /// 地圖、列表上的票價：官方票價表優先，不在表裡的輕軌才估算
    @MainActor
    func testOriginModelUsesOfficialFares() throws {
        let system = try trtc()
        func place(_ name: String) throws -> MetroStation { try XCTUnwrap(system.stations.first { $0.placeName == name }, name) }
        let model = MetroOriginModel()
        model.mode = .fare
        model.select(try place("六張犁"), in: system)
        XCTAssertEqual(model.label(for: try place("淡水")), "$55")
        XCTAssertEqual(model.fare(to: try place("淡水"))?.isEstimate, false)
        XCTAssertEqual(model.fare(to: try place("淡水漁人碼頭"))?.isEstimate, true)
        XCTAssertNil(model.fare(to: try place("機場第一航廈")))
        model.select(try place("機場第一航廈"), in: system)
        XCTAssertNil(model.fare(to: try place("淡水")), "換出發站後不能留著上一站的票價")
        XCTAssertFalse(model.hasFares)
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

    /// 轉乘站合成一點時，各線不相交的車站（南港展覽館、十四張）每條線上都要有圓點
    func testSingleInterchangeDotCoversEveryLine() throws {
        for system in try network().systems {
            let layout = MetroMapLayout(system: system, singleInterchangeDot: true)
            var lineOf: [String: MetroLine] = [:]
            for line in system.lines { for b in line.branches { for sid in b where lineOf[sid] == nil { lineOf[sid] = line } } }
            XCTAssertEqual(Set(layout.dots.flatMap(\.stationIDs)), Set(system.stations.map(\.id)), system.id)
            for dot in layout.dots {
                for sid in dot.stationIDs {
                    let line = try XCTUnwrap(lineOf[sid])
                    XCTAssertLessThanOrEqual(MetroMapLayout.distance(from: dot.point, to: line.segments), 35,
                                             "\(system.id) \(dot.name)（\(sid)）的圓點不在 \(line.id) 線上")
                }
            }
        }
        let trtc = MetroMapLayout(system: try trtc(), singleInterchangeDot: true)
        XCTAssertGreaterThanOrEqual(trtc.dots.filter { $0.name == "南港展覽館" }.count, 2)
        XCTAssertGreaterThanOrEqual(trtc.dots.filter { $0.name == "十四張" }.count, 2)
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

    func testStationBoardFromTimetableAndLive() throws {
        let json = """
        [
          {"LineID":"R","StationID":"R16","Direction":0,"DestinationStationName":{"Zh_tw":"淡水"},
           "ServiceDay":{"Monday":1,"Tuesday":1,"Wednesday":1,"Thursday":1,"Friday":1,"Saturday":0,"Sunday":0},
           "Timetables":[{"DepartureTime":"17:58"},{"DepartureTime":"18:04"},{"DepartureTime":"18:10"}]},
          {"LineID":"R","StationID":"R16","Direction":0,"DestinationStationName":{"Zh_tw":"淡水"},
           "ServiceDay":{"Monday":0,"Tuesday":0,"Wednesday":0,"Thursday":0,"Friday":0,"Saturday":1,"Sunday":1},
           "Timetables":[{"DepartureTime":"18:01"}]},
          {"LineID":"R","StationID":"R16","Direction":0,"DestinationStationName":{"Zh_tw":"北投"},
           "ServiceDay":{"Monday":true,"Tuesday":true,"Wednesday":true,"Thursday":true,"Friday":true,"Saturday":true,"Sunday":true},
           "Timetables":[{"DepartureTime":"18:12"}]},
          {"LineID":"R","StationID":"R16","Direction":1,"DestinationStationName":{"Zh_tw":"廣慈/奉天宮"},
           "Timetables":[{"DepartureTime":"18:03"},{"DepartureTime":"00:20"}]},
          {"LineID":"R","StationID":"R16","Direction":1,"DestinationStationName":{"Zh_tw":"大安"},
           "Timetables":[{"DepartureTime":"07:30"}]}
        ]
        """
        let raw = try JSONDecoder().decode([TDXMetroRaw.StationTimeTable].self, from: Data(json.utf8))
        // 2026-12-01（星期二）18:00 臺灣時間
        let now = try XCTUnwrap(ISO8601DateFormatter().date(from: "2026-12-01T18:00:00+08:00"))
        let board = MetroLiveService.nextDepartures(raw, now: now)
        // 星期二不用週末時刻表；「大安」今天已沒有班次
        XCTAssertEqual(board.map(\.destination), ["廣慈/奉天宮", "淡水", "北投"])
        XCTAssertEqual(board.map(\.minutes), [3, 4, 12])
        XCTAssertTrue(board.allSatisfy { !$0.isLive })

        // 凌晨 00:10 仍算前一天的營運日：00:20 的末班車還有 10 分
        let lateNight = try XCTUnwrap(ISO8601DateFormatter().date(from: "2026-12-02T00:10:00+08:00"))
        XCTAssertEqual(MetroLiveService.nextDepartures(raw, now: lateNight).map(\.minutes), [10])

        // 即時資料優先（站名有無「站」字都算同一個目的地），其餘由時刻表補上
        let live = [MetroArrival(lineID: "R", destination: "淡水站", minutes: 0)]
        let merged = MetroLiveService.merge(live: live, scheduled: board)
        XCTAssertEqual(merged.map(\.destination), ["淡水站", "廣慈/奉天宮", "北投"])
        XCTAssertEqual(merged.map(\.isLive), [true, false, false])
    }
}
