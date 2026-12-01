import XCTest
@testable import TaiwanTransit

final class THSRTimetableTests: XCTestCase {
    private func ids(_ names: [String]) -> [String] {
        names.map { n in THSRLine.stations.first { $0.name == n }!.id }
    }

    /// 以使用者提供的實際班次截圖驗證車種判斷
    func testTrainKindMatchesRealTrains() {
        XCTAssertEqual(THSRLine.classify(stopIDs: ids(["左營", "台南", "台中", "板橋", "台北", "南港"])), .express)       // 1230 直
        XCTAssertEqual(THSRLine.classify(stopIDs: ids(["左營", "台南", "嘉義", "台中", "新竹", "桃園", "板橋", "台北", "南港"])), .semiExpress) // 642 跳
        XCTAssertEqual(THSRLine.classify(stopIDs: ids(["南港", "台北", "板橋", "桃園", "新竹", "苗栗", "台中", "彰化", "雲林", "嘉義", "台南", "左營"])), .allStop) // 837 站
        XCTAssertEqual(THSRLine.classify(stopIDs: ids(["台中", "苗栗", "新竹", "桃園", "板橋", "台北", "南港"])), .allStop) // 1538 站
        XCTAssertEqual(THSRLine.classify(stopIDs: ids(["南港", "台北", "板橋", "桃園", "新竹", "台中", "嘉義", "台南", "左營"])), .semiExpress) // 655 跳
        XCTAssertEqual(THSRLine.classify(stopIDs: ids(["南港", "台北", "板橋", "台中", "左營"])), .express) // 141 直
        XCTAssertEqual(THSRTrainKind.express.badge, "直")
        XCTAssertEqual(THSRTrainKind.semiExpress.badge, "跳")
        XCTAssertEqual(THSRTrainKind.allStop.badge, "站")
    }

    func testSegmentFollowsDirection() {
        XCTAssertEqual(THSRLine.segment(from: "1040", to: "1000").map(THSRLine.name(of:)), ["台中", "苗栗", "新竹", "桃園", "板橋", "台北"])
        XCTAssertEqual(THSRLine.segment(from: "0990", to: "1010").count, 3)
    }

    func testTDXDailyTimetableMapping() throws {
        let json = #"""
        [{"TrainDate":"2026-11-29","DailyTrainInfo":{"TrainNo":"0642","Direction":1,"StartingStationID":"1070","EndingStationID":"0990"},
          "StopTimes":[{"StopSequence":1,"StationID":"1070","StationName":{"Zh_tw":"左營"},"DepartureTime":"13:40"},
                       {"StopSequence":2,"StationID":"1060","ArrivalTime":"13:52","DepartureTime":"13:53"},
                       {"StopSequence":3,"StationID":"1000","ArrivalTime":"15:01","DepartureTime":"15:02"},
                       {"StopSequence":4,"StationID":"0990","ArrivalTime":"15:09"}]},
         {"DailyTrainInfo":{"TrainNo":"0837","Direction":0},
          "StopTimes":[{"StopSequence":2,"StationID":"1000","ArrivalTime":"15:10","DepartureTime":"15:11"},
                       {"StopSequence":1,"StationID":"0990","ArrivalTime":"15:03","DepartureTime":"15:03"},
                       {"StopSequence":3,"StationID":"1010","ArrivalTime":"15:18","DepartureTime":"15:19"}]},
         {"DailyTrainInfo":{"TrainNo":"9999"},"StopTimes":[{"StationID":"1000"}]}]
        """#
        let raw = try HTTPClient.decode([TDXTHSRRaw.DailyTimetable].self, from: Data(json.utf8))
        let trains = TDXTHSRMapper.trains(raw)
        XCTAssertEqual(trains.count, 2) // 只有一站的資料略過
        let north = trains[0]
        XCTAssertFalse(north.isSouthbound)
        XCTAssertEqual(north.originName, "左營")
        XCTAssertEqual(north.destinationName, "南港")
        XCTAssertNil(north.stops.first?.arrival)
        XCTAssertNil(north.stops.last?.departure)
        XCTAssertEqual(north.stop(at: "1000")?.departure, "15:02")
        // 依站序排序；起站到站時間移除
        let south = trains[1]
        XCTAssertEqual(south.stops.map(\.stationID), ["0990", "1000", "1010"])
        XCTAssertNil(south.stops.first?.arrival)
        XCTAssertEqual(south.stops.first?.departure, "15:03")
    }

    func testBoardInterleavesBothDirectionsAndMarksTerminating() {
        let trains = DemoTHSRTimetableProvider.generate()
        let taipei = THSRBoard.entries(at: "1000", trains: trains)
        XCTAssertTrue(taipei.contains { $0.train.isSouthbound })
        XCTAssertTrue(taipei.contains { !$0.train.isSouthbound })
        let minutes = taipei.compactMap { Fmt.minutes(ofDay: $0.time) }
        XCTAssertEqual(minutes, minutes.sorted())
        XCTAssertFalse(taipei.contains(where: \.isTerminating))
        // 南港：北上列車在此終點
        let nangang = THSRBoard.entries(at: "0990", trains: trains)
        XCTAssertTrue(nangang.filter { !$0.train.isSouthbound }.allSatisfy(\.isTerminating))
        XCTAssertTrue(nangang.filter { $0.train.isSouthbound }.allSatisfy { !$0.isTerminating })
    }

    func testDemoTimetableIsConsistent() {
        let trains = DemoTHSRTimetableProvider.generate()
        XCTAssertGreaterThan(trains.count, 100)
        XCTAssertEqual(Set(trains.map(\.trainNo)).count, trains.count, "車次重複")
        XCTAssertEqual(Set(trains.map(\.kind)), [.express, .semiExpress, .allStop])
        for t in trains {
            // 南下奇數、北上偶數
            XCTAssertEqual((Int(t.trainNo) ?? 0) % 2 == 1, t.isSouthbound, t.trainNo)
            // 時間沿行駛方向遞增
            let times = t.stops.flatMap { [$0.arrival, $0.departure].compactMap { $0 } }.compactMap(Fmt.minutes(ofDay:))
            XCTAssertEqual(times, times.sorted(), t.trainNo)
            // 停靠順序符合方向
            let idx = t.stops.compactMap { THSRLine.index(of: $0.stationID) }
            XCTAssertEqual(idx, t.isSouthbound ? idx.sorted() : idx.sorted(by: >), t.trainNo)
        }
    }

    func testNearestStation() {
        XCTAssertEqual(THSRLine.nearest(to: GeoPoint(lat: 24.14, lon: 120.68)).name, "台中")
        XCTAssertEqual(THSRLine.nearest(to: .taipeiMainStation).name, "台北")
    }
}
