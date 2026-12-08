import XCTest
@testable import TaiwanTransit

/// 臺鐵地圖點車站：車站時刻表的解析、排序與「現在之後」的班次。
final class TRAStationBoardTests: XCTestCase {
    private func dep(_ no: String, _ time: String, delay: Int? = nil) -> StationDeparture {
        StationDeparture(trainNo: no, typeName: "區間", departureTime: time, destinationName: "基隆", delayMinutes: delay)
    }

    func testSortedPutsAfterMidnightLast() {
        let list = [dep("3", "00:20"), dep("1", "05:10"), dep("2", "23:50"), dep("4", "12:00")]
        XCTAssertEqual(TRAStationBoard.sorted(list).map(\.trainNo), ["1", "4", "2", "3"], "凌晨 3 點前的班次排在當天最後")
    }

    func testUpcomingFiltersPastTrains() {
        let list = [dep("1", "08:00"), dep("2", "08:30"), dep("3", "09:00"), dep("4", "07:59")]
        let next = TRAStationBoard.upcoming(list, nowMinute: 8 * 60)
        XCTAssertEqual(next.map(\.trainNo), ["1", "2", "3"], "剛好現在開的車還要顯示，已開走的不顯示")
        XCTAssertEqual(TRAStationBoard.upcoming(list, nowMinute: 8 * 60, limit: 2).map(\.trainNo), ["1", "2"])
    }

    func testDepartedListsPastTrainsInOrder() {
        let list = [dep("1", "07:50", delay: 15), dep("2", "07:30"), dep("3", "08:30"), dep("4", "07:40", delay: 5), dep("5", "06:00")]
        let past = TRAStationBoard.departed(list, nowMinute: 8 * 60)
        XCTAssertEqual(past.map(\.trainNo), ["5", "2", "4"], "依實際開車時間排；誤點還沒開的 07:50 車不算已開走")
        XCTAssertEqual(TRAStationBoard.departed(list, nowMinute: 8 * 60, limit: 2).map(\.trainNo), ["2", "4"], "只留最近的幾班")
        XCTAssertEqual(TRAStationBoard.departed(list, nowMinute: 60), [], "凌晨改顯示清晨班次時，沒有已開走的車")
    }

    func testDelayedTrainStillUpcoming() {
        let list = [dep("1", "08:00", delay: 10), dep("2", "08:03", delay: 0), dep("3", "08:20")]
        let next = TRAStationBoard.upcoming(list, nowMinute: 8 * 60 + 5)
        XCTAssertEqual(next.map(\.trainNo), ["1", "3"], "誤點 10 分的 08:00 車還沒開；準點的 08:03 已開走")
        XCTAssertEqual(TRAStationBoard.minutesUntil(next[0], nowMinute: 8 * 60 + 5), 5)
        XCTAssertEqual(TRAStationBoard.minutesUntil(next[1], nowMinute: 8 * 60 + 5), 15)
    }

    func testDelayedTrainSortsByActualDeparture() {
        // 實際資料：09:56 晚 12 分（10:08 開）應排在準點的 09:59 之後
        let list = [dep("3167", "09:56", delay: 12), dep("2174", "09:59", delay: 0), dep("2123", "10:24")]
        XCTAssertEqual(TRAStationBoard.upcoming(list, nowMinute: 9 * 60 + 41).map(\.trainNo), ["2174", "3167", "2123"])
    }

    func testLateNightIncludesAfterMidnightTrains() {
        let list = [dep("1", "05:00"), dep("2", "23:50"), dep("3", "00:20")]
        XCTAssertEqual(TRAStationBoard.upcoming(list, nowMinute: 23 * 60 + 40).map(\.trainNo), ["2", "3"])
        XCTAssertEqual(TRAStationBoard.minutesUntil(list[2], nowMinute: 23 * 60 + 40), 40, "跨過午夜")
        // 已過午夜：還有跨午夜的 00:20 車
        XCTAssertEqual(TRAStationBoard.upcoming(list, nowMinute: 10).map(\.trainNo), ["3"])
        // 末班都開走了：改列清晨開始的班次
        let early = TRAStationBoard.upcoming(list, nowMinute: 60)
        XCTAssertEqual(early.first?.trainNo, "1")
        XCTAssertEqual(TRAStationBoard.minutesUntil(early[0], nowMinute: 60), 240)
    }

    func testMapsTDXStationTimetable() throws {
        let json = """
        {"StationTimetables":[
          {"StationID":"1000","Direction":0,"TimeTables":[
            {"Sequence":2,"TrainNo":"1234","DestinationStationID":"4400","DestinationStationName":{"Zh_tw":"高雄"},
             "TrainTypeCode":"2","TrainTypeName":{"Zh_tw":"自強(3000)(EMU3000 型電車)"},"ArrivalTime":"10:28","DepartureTime":"10:30"},
            {"Sequence":1,"TrainNo":"4001","DestinationStationID":"1000","DestinationStationName":{"Zh_tw":"臺北"},
             "TrainTypeName":{"Zh_tw":"區間"},"ArrivalTime":"09:00","DepartureTime":"09:00"}
          ]},
          {"StationID":"1000","Direction":1,"TimeTables":[
            {"Sequence":1,"TrainNo":"1111","DestinationStationID":"0900","DestinationStationName":{"Zh_tw":"基隆"},
             "TrainTypeCode":6,"TrainTypeName":{"Zh_tw":"區間"},"ArrivalTime":"08:58","DepartureTime":"09:00:00"},
            {"Sequence":2,"TrainNo":"1234","DepartureTime":"10:30"}
          ]}
        ]}
        """
        let raw = try JSONDecoder().decode(TDXRailRaw.TRAStationTimetableList.self, from: Data(json.utf8))
        let list = TDXRailMapper.stationDepartures(raw.StationTimetables ?? [], stationID: "1000", delays: ["1234": 5])
        XCTAssertEqual(list.map(\.trainNo), ["1111", "1234"], "終點是本站的 4001 不算，重複的車次只留一筆，依時間排序")
        XCTAssertEqual(list[0].departureTime, "09:00", "秒數去掉")
        XCTAssertEqual(list[0].direction, 1)
        XCTAssertEqual(list[0].typeCode, "6")
        XCTAssertNil(list[0].delayMinutes)
        XCTAssertEqual(list[1].typeName, "自強3000")
        XCTAssertEqual(list[1].destinationName, "高雄")
        XCTAssertEqual(list[1].delayedDepartureTime, "10:35")

        let trip = list[1].trip()
        XCTAssertEqual(trip.trainNo, "1234")
        XCTAssertEqual(trip.departureTime, "10:30")
        XCTAssertEqual(trip.endingStation, "高雄")
        XCTAssertEqual(trip.delayMinutes, 5)
    }

    // MARK: 依方向分欄

    /// 假想的車站位置：本站在中間，北邊基隆、南邊高雄、東邊菁桐（支線）
    private let points: [String: GeoPoint] = [
        "S": GeoPoint(lat: 24.0, lon: 120.6),
        "N1": GeoPoint(lat: 25.1, lon: 121.7), "N2": GeoPoint(lat: 24.8, lon: 121.0),
        "S1": GeoPoint(lat: 22.6, lon: 120.3), "S2": GeoPoint(lat: 23.5, lon: 120.4),
        "E1": GeoPoint(lat: 24.05, lon: 121.4),
    ]

    private func dep(_ no: String, _ time: String, dir: Int?, to dest: String, name: String, delay: Int? = nil) -> StationDeparture {
        StationDeparture(trainNo: no, typeName: "區間", departureTime: time, destinationID: dest, destinationName: name,
                         direction: dir, delayMinutes: delay)
    }

    func testGroupsSplitByDirectionWestLeft() {
        let list = [
            dep("1", "08:00", dir: 0, to: "S1", name: "高雄"), dep("2", "08:10", dir: 1, to: "N1", name: "基隆"),
            dep("3", "08:20", dir: 0, to: "S2", name: "嘉義"), dep("4", "08:30", dir: 0, to: "S1", name: "高雄"),
            dep("5", "07:00", dir: 1, to: "N2", name: "新竹"), dep("6", "09:00", dir: 1, to: "N1", name: "基隆"),
        ]
        let groups = TRAStationBoard.directionGroups(list, stationID: "S", nowMinute: 8 * 60 + 5) { self.points[$0] }
        XCTAssertEqual(groups.count, 2)
        XCTAssertEqual(groups.map(\.bound), [.south, .north], "往西（高雄）在左、往東（基隆）在右，不管 Direction 是 0 還是 1")
        XCTAssertEqual(groups.map(\.title), ["南下", "北上"])
        XCTAssertEqual(groups[1].departures.map(\.trainNo), ["2", "6"], "每欄只放同方向、現在之後的車")
        XCTAssertEqual(groups[0].departures.map(\.trainNo), ["3", "4"])
        XCTAssertEqual(groups[0].destinations, ["高雄", "嘉義"], "終點依班次多寡")
        XCTAssertEqual(groups[0].subtitle, "往高雄・嘉義")
        XCTAssertEqual(groups[1].subtitle, "往基隆・新竹", "標題依全天班次，已開走的車也算")
    }

    func testBranchLineUsesDestinationTitle() {
        // 支線：往東的菁桐沒有南北之分，另一邊往北
        let list = [
            dep("1", "08:00", dir: 0, to: "E1", name: "菁桐"), dep("2", "08:10", dir: 1, to: "N1", name: "基隆"),
            dep("3", "08:20", dir: 0, to: "E1", name: "菁桐"),
        ]
        let groups = TRAStationBoard.directionGroups(list, stationID: "S", nowMinute: 7 * 60) { self.points[$0] }
        XCTAssertEqual(groups.map(\.title), ["往菁桐", "北上"], "基隆比菁桐更東邊，放右欄")
        XCTAssertNil(groups[0].subtitle, "標題已經是「往菁桐」，不重複")
    }

    func testMixedDestinationsHaveNoBound() {
        // 分岔站：同一方向的車有往北也有往南 → 不標南北
        let list = [
            dep("1", "08:00", dir: 0, to: "N1", name: "基隆"), dep("2", "08:10", dir: 0, to: "S1", name: "高雄"),
            dep("3", "08:20", dir: 1, to: "N1", name: "基隆"),
        ]
        let groups = TRAStationBoard.directionGroups(list, stationID: "S", nowMinute: 7 * 60) { self.points[$0] }
        XCTAssertEqual(groups.map(\.id), [0, 1], "平均起來偏西（有往高雄的車）的那欄放左邊")
        XCTAssertNil(groups[0].bound)
        XCTAssertEqual(groups[1].bound, .north)
        XCTAssertEqual(groups[0].title, "往基隆・高雄")

        // 兩個方向都沒有南北之分：一樣偏西的在左
        let branch = [dep("1", "08:00", dir: 1, to: "E1", name: "菁桐"), dep("2", "08:10", dir: 0, to: "N1", name: "基隆"),
                      dep("3", "08:20", dir: 0, to: "S1", name: "高雄")]
        let g2 = TRAStationBoard.directionGroups(branch, stationID: "S", nowMinute: 7 * 60) { self.points[$0] }
        XCTAssertEqual(g2.map(\.id), [0, 1])
        XCTAssertEqual(g2.map(\.title), ["往基隆・高雄", "往菁桐"])
    }

    func testNorthLeftWhenEastWestTied() {
        // 正南北（終點經度和本站一樣）分不出東西：北上在左
        let pts: [String: GeoPoint] = ["S": GeoPoint(lat: 24, lon: 121), "N": GeoPoint(lat: 25, lon: 121.001), "X": GeoPoint(lat: 23, lon: 121)]
        let list = [dep("1", "08:00", dir: 0, to: "X", name: "南"), dep("2", "08:10", dir: 1, to: "N", name: "北")]
        let groups = TRAStationBoard.directionGroups(list, stationID: "S", nowMinute: 7 * 60) { pts[$0] }
        XCTAssertEqual(groups.map(\.bound), [.north, .south])
    }

    func testNextStationsDecideEastWest() {
        // 終點都在西邊（高雄比潮州西），但往潮州接下來的站在東邊：往潮州放右欄
        let pts: [String: GeoPoint] = ["S": GeoPoint(lat: 22.67, lon: 120.49), "N": GeoPoint(lat: 25.0, lon: 121.5),
                                       "C": GeoPoint(lat: 22.55, lon: 120.54), "K": GeoPoint(lat: 22.64, lon: 120.30)]
        let list = [dep("1", "08:00", dir: 0, to: "C", name: "潮州"), dep("2", "08:10", dir: 1, to: "K", name: "高雄")]
        let byDestination = TRAStationBoard.directionGroups(list, stationID: "S", nowMinute: 7 * 60) { pts[$0] }
        XCTAssertEqual(byDestination.map(\.id), [1, 0])
        let byNext = TRAStationBoard.directionGroups(list, stationID: "S", nowMinute: 7 * 60) { pts[$0] } nextLongitude: { dest in
            dest == "C" ? 120.52 : 120.46
        }
        XCTAssertEqual(byNext.map(\.id), [1, 0], "往高雄接下來的站偏西：左欄")
        let flipped = TRAStationBoard.directionGroups(list, stationID: "S", nowMinute: 7 * 60) { pts[$0] } nextLongitude: { dest in
            dest == "C" ? 120.46 : 120.52
        }
        XCTAssertEqual(flipped.map(\.id), [0, 1], "以接下來的站為準，不看終點")
    }

    func testHeadingNamesReplaceDestinations() {
        let list = [dep("1", "08:00", dir: 0, to: "S1", name: "高雄"), dep("2", "08:10", dir: 0, to: "S2", name: "嘉義"),
                    dep("3", "08:20", dir: 0, to: "S1", name: "高雄")]
        let groups = TRAStationBoard.directionGroups(list, stationID: "S", nowMinute: 7 * 60, point: { self.points[$0] },
                                                     headingNames: { dest in dest == "S1" ? ["下一站", "一等站"] : [] })
        XCTAssertEqual(groups[0].destinations, ["下一站", "一等站"], "用最常見的終點（高雄）往前看")
        XCTAssertEqual(groups[0].subtitle, "往下一站・一等站")
    }

    func testBranchTrainsGetTheirOwnColumnOnTheRight() {
        // 分岔站：Direction 0 裡往菁桐（下一站 B）的車另成一欄，放在主線兩欄右邊
        let list = [
            dep("1", "08:00", dir: 0, to: "S1", name: "高雄"), dep("2", "08:10", dir: 0, to: "S1", name: "高雄"),
            dep("3", "08:20", dir: 0, to: "S2", name: "嘉義"), dep("4", "08:30", dir: 0, to: "S1", name: "高雄"),
            dep("5", "08:05", dir: 0, to: "E1", name: "菁桐"), dep("6", "08:35", dir: 0, to: "E1", name: "菁桐"),
            dep("7", "09:05", dir: 0, to: "E1", name: "菁桐"),
            dep("8", "08:15", dir: 1, to: "N1", name: "基隆"), dep("9", "08:45", dir: 1, to: "N1", name: "基隆"),
            // 環島繞另一邊：Direction 0 但下一站和北上一樣 → 併回 Direction 0 的主線欄
            dep("10", "09:15", dir: 0, to: "N2", name: "新竹"),
        ]
        let next: [String: [String]] = ["S1": ["A", "高雄"], "S2": ["A", "嘉義"], "E1": ["B", "菁桐"],
                                        "N1": ["C", "基隆"], "N2": ["C", "新竹"]]
        let groups = TRAStationBoard.directionGroups(list, stationID: "S", nowMinute: 7 * 60, point: { self.points[$0] },
                                                     headingNames: { next[$0] ?? [] })
        XCTAssertEqual(groups.count, 3)
        XCTAssertEqual(groups.map(\.destinations), [["A", "高雄"], ["C", "基隆"], ["B", "菁桐"]], "主線西左東右，支線在最右")
        XCTAssertEqual(groups[0].departures.map(\.trainNo), ["1", "2", "3", "4", "10"])
        XCTAssertEqual(groups[2].departures.map(\.trainNo), ["5", "6", "7"])
        XCTAssertEqual(groups[2].title, "往B・菁桐")

        // 支線班次太少（不到 3 班）就不另成一欄
        let few = list.filter { $0.trainNo != "7" }
        XCTAssertEqual(TRAStationBoard.directionGroups(few, stationID: "S", nowMinute: 7 * 60, point: { self.points[$0] },
                                                       headingNames: { next[$0] ?? [] }).count, 2)
    }

    func testTerminalStationHasOneColumnAndEmptyDirectionStays() {
        let list = [dep("1", "08:00", dir: 1, to: "N1", name: "基隆"), dep("2", "06:00", dir: 0, to: "S1", name: "高雄")]
        let groups = TRAStationBoard.directionGroups(list, stationID: "S", nowMinute: 7 * 60) { self.points[$0] }
        XCTAssertEqual(groups.count, 2)
        XCTAssertEqual(groups[0].title, "南下")
        XCTAssertTrue(groups[0].departures.isEmpty, "這個方向今天已經沒車，欄位還在")
        let terminal = TRAStationBoard.directionGroups([list[0]], stationID: "S", nowMinute: 7 * 60) { self.points[$0] }
        XCTAssertEqual(terminal.count, 1, "終點站只有一個方向")
    }

    func testTripLineCacheWaitsAfterFailure() async {
        let cache = TRATripLineCache()
        let t0 = Date(timeIntervalSince1970: 1_000_000)
        let failed = await cache.lines(day: "2026-12-08", now: t0) { nil }
        XCTAssertNil(failed)
        // 失敗後 10 分鐘內不再下載
        let soon = await cache.lines(day: "2026-12-08", now: t0.addingTimeInterval(60)) { ["1": "山線"] }
        XCTAssertNil(soon, "剛失敗，不重抓")
        let cachedBefore = await cache.cached(day: "2026-12-08")
        XCTAssertNil(cachedBefore)
        let later = await cache.lines(day: "2026-12-08", now: t0.addingTimeInterval(11 * 60)) { ["1": "山線"] }
        XCTAssertEqual(later, ["1": "山線"])
        let cached = await cache.cached(day: "2026-12-08")
        XCTAssertEqual(cached, ["1": "山線"])
        let otherDay = await cache.cached(day: "2026-12-09")
        XCTAssertNil(otherDay, "換日要重新下載")
    }

    func testDemoStagesYieldCompleteList() async throws {
        let provider = DemoRailProvider(system: .tra)
        var stages: [StationDepartureUpdate.Stage] = []
        var last: [StationDeparture] = []
        for try await update in provider.stationDepartureStages(at: RailStation(id: "1000", name: "臺北")) {
            stages.append(update.stage)
            last = update.departures
        }
        XCTAssertEqual(stages, [.complete], "示範資料一次給完")
        XCTAssertFalse(last.isEmpty)
    }

    func testDemoBoardHasDeparturesBothWays() async throws {
        let list = try await DemoRailProvider(system: .tra).stationDepartures(at: RailStation(id: "1000", name: "臺北"))
        XCTAssertFalse(list.isEmpty)
        XCTAssertEqual(Set(list.map(\.destinationName)), ["高雄", "基隆"])
        XCTAssertEqual(list, TRAStationBoard.sorted(list))
    }

    func testSecondsUntilAndCountdownText() {
        let list = [
            StationDeparture(trainNo: "1", typeName: "區間", departureTime: "08:10", destinationName: "基隆"),
            StationDeparture(trainNo: "2", typeName: "區間", departureTime: "08:10", destinationName: "基隆", delayMinutes: 3),
        ]
        let now = 8 * 3600 + 5 * 60 + 20   // 08:05:20
        XCTAssertEqual(TRAStationBoard.secondsUntil(list[0], nowSecond: now), 280)
        XCTAssertEqual(TRAStationBoard.secondsUntil(list[1], nowSecond: now), 460, "含誤點")
        XCTAssertEqual(TRAStationBoard.secondsUntil(list[0], nowSecond: 8 * 3600 + 11 * 60), 0, "已過")
        XCTAssertEqual(TRAStationBoard.countdownText(seconds: 280), "4分鐘後")
        XCTAssertEqual(TRAStationBoard.countdownText(seconds: 4530), "75分鐘後")
        XCTAssertEqual(TRAStationBoard.countdownText(seconds: 5), "0分鐘後")
    }

    func testCountdownStatus() {
        XCTAssertEqual(TRAStationBoard.Countdown(seconds: 0).text, "即將發車")
        XCTAssertEqual(TRAStationBoard.Countdown(seconds: 119).text, "即將發車")
        XCTAssertEqual(TRAStationBoard.Countdown(seconds: 120).text, "進站中")
        XCTAssertEqual(TRAStationBoard.Countdown(seconds: 179).text, "進站中")
        XCTAssertEqual(TRAStationBoard.Countdown(seconds: 180).text, "3分鐘後")
        XCTAssertEqual(TRAStationBoard.Countdown(seconds: 239).text, "3分鐘後")
        XCTAssertTrue(TRAStationBoard.Countdown(seconds: 90).isStatus)
        XCTAssertFalse(TRAStationBoard.Countdown(seconds: 300).isStatus)
    }
    func testTripLineMapFromTodayTrains() throws {
        let json = """
        {"TrainTimetables":[
          {"TrainInfo":{"TrainNo":"1153","TripLine":1},"StopTimes":[{"StationID":"1000"}]},
          {"TrainInfo":{"TrainNo":"2185","TripLine":"2"}},
          {"TrainInfo":{"TrainNo":"1152","TripLine":0}},
          {"TrainInfo":{"TrainNo":"408"}}
        ]}
        """
        let list = try JSONDecoder().decode(TDXRailRaw.TRATrainLineList.self, from: Data(json.utf8))
        XCTAssertEqual(TDXRailMapper.tripLineMap(list.TrainTimetables ?? []), ["1153": "山線", "2185": "海線"])
        XCTAssertEqual(TripLineTag.shortName("山線"), "山")
        XCTAssertEqual(TripLineTag.shortName("海線"), "海")
        XCTAssertNil(TripLineTag.shortName("成追線"))
    }
}
