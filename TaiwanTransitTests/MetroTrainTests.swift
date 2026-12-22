import XCTest
import MapKit
@testable import TaiwanTransit

/// 捷運地圖上行駛中的列車：軌道、即時倒數與時刻表推算、更新時的銜接
final class MetroTrainTests: XCTestCase {
    private static let network = MetroNetwork.loadBundled(bundle: Bundle(for: TaiwanTransitBundleToken.self))!

    private func line(_ id: String, system: String = "TRTC", trtc: Bool = true) throws -> MetroTrainLine {
        let system = try XCTUnwrap(Self.network.systems.first { $0.id == system })
        return try XCTUnwrap(MetroTrainLine(line: try XCTUnwrap(system.lines.first { $0.id == id }), system: system, trtcConfigured: trtc))
    }

    // MARK: 軌道

    /// 每條線相鄰兩站之間的軌道長度合理：沒有繞路、沒有斷掉
    func testTracksFollowTheLineBetweenStations() throws {
        for system in Self.network.systems {
            let byCode = Dictionary(system.stations.map { ($0.code + $0.name, $0.location) }, uniquingKeysWith: { a, _ in a })
            for metro in system.lines {
                guard let line = MetroTrainLine(line: metro, system: system, trtcConfigured: true) else { continue }
                XCTAssertEqual(line.tracks.count, metro.branches.count, metro.name)
                for track in line.tracks {
                    for i in 1..<track.codes.count {
                        let a = try XCTUnwrap(byCode[track.codes[i - 1] + track.names[i - 1]]), b = try XCTUnwrap(byCode[track.codes[i] + track.names[i]])
                        let length = track.stationMeters[i] - track.stationMeters[i - 1], straight = a.distance(to: b)
                        XCTAssertGreaterThan(length, straight * 0.8 - 80, "\(metro.name) \(track.names[i - 1])→\(track.names[i])")
                        XCTAssertLessThan(length, straight * 1.8 + 150, "\(metro.name) \(track.names[i - 1])→\(track.names[i])")
                        let p = GeoPoint(track.path.point(at: track.stationMeters[i] / track.path.metersPerMapPoint).coordinate)
                        XCTAssertLessThan(p.distance(to: b), 150, "\(metro.name) \(track.names[i]) 不在軌道上")
                    }
                }
            }
        }
    }

    func testEveryLiveSegmentHasOfficialRunTime() throws {
        let times = MetroRunTimes.shared
        for id in MetroLiveService.trtcLiveLineIDs {
            for track in try line(id).tracks {
                for (a, b) in zip(track.codes, track.codes.dropFirst()) {
                    XCTAssertTrue(times.runSeconds["\(a)>\(b)"] != nil || times.runSeconds["\(b)>\(a)"] != nil, "\(a)-\(b)")
                }
            }
        }
    }

    // MARK: 站間行駛

    func testSpeedProfileStartsAndStopsAtRest() {
        // 1.1 公里、94 秒：最高速約時速 50 公里
        let d = 1_100.0, t = 94.0
        XCTAssertEqual(MetroTrainPlan.travelled(distance: d, duration: t, elapsed: 0), 0)
        XCTAssertEqual(MetroTrainPlan.travelled(distance: d, duration: t, elapsed: t), d, accuracy: 0.01)
        XCTAssertEqual(MetroTrainPlan.travelled(distance: d, duration: t, elapsed: t / 2), d / 2, accuracy: 0.01)
        let speeds = (0..<94).map { MetroTrainPlan.travelled(distance: d, duration: t, elapsed: Double($0) + 1) - MetroTrainPlan.travelled(distance: d, duration: t, elapsed: Double($0)) }
        XCTAssertLessThan(speeds[0], 1)
        XCTAssertLessThan(speeds[93], 1)
        XCTAssertEqual(speeds.max()! * 3.6, 49, accuracy: 4)
        // 時間不夠用正常加速度時仍準時到
        XCTAssertEqual(MetroTrainPlan.travelled(distance: 1_000, duration: 40, elapsed: 40), 1_000, accuracy: 0.01)
    }

    // MARK: 即時倒數

    private let leg = MetroLiveSolver.Leg(meters: [0, 1_000, 2_000, 3_000, 4_000], runs: [90, 90, 90, 90], dwells: [25, 25, 25, 25, 25])

    /// 第 2 站比第 1 站早到：前一班車已經開過第 1 站，在兩站之間
    func testTurningPointsAreTrains() {
        let trains = MetroLiveSolver.trains([
            .init(index: 0, time: 300, number: nil), .init(index: 1, time: 200, number: "102"),
            .init(index: 2, time: 45, number: "101"), .init(index: 3, time: 160, number: "101"),
        ], leg: leg, now: 0)
        let running = trains.filter { $0.plan.isRunning(at: 0) }
        XCTAssertEqual(running.map(\.number), ["102", "101"], "起點的下一班（5 分鐘後開）還不畫")
        XCTAssertEqual(running[0].plan.position(at: 0), 0, "200 秒後才到、行駛只要 90 秒：還停在起點")
        XCTAssertEqual(running[1].plan.position(at: 0), 1_500, accuracy: 1, "90 秒的路還剩 45 秒：剛好一半")
        XCTAssertEqual(running[1].plan.position(at: 50), 2_000, "停站")
        XCTAssertEqual(running[1].plan.position(at: 160), 3_000)
    }

    /// 「列車進站」：依下一站的倒數判斷還停著或已經開走
    func testTrainWaitsAtStationUntilItHasToLeave() {
        let trains = MetroLiveSolver.trains([.init(index: 1, time: 0, number: "101"), .init(index: 2, time: 100, number: "101")], leg: leg, now: 0)
        XCTAssertEqual(trains[0].plan.position(at: 9), 1_000)
        XCTAssertGreaterThan(trains[0].plan.position(at: 20), 1_000)
        XCTAssertEqual(trains[0].plan.position(at: 100), 2_000)
    }

    func testDifferentTrainNumbersAreDifferentTrains() {
        let trains = MetroLiveSolver.trains([.init(index: 1, time: 30, number: "1"), .init(index: 2, time: 200, number: "2")], leg: leg, now: 0)
        XCTAssertEqual(trains.map(\.number), ["1", "2"])
    }

    private func snapshot(_ rows: [(String, String, String, String)], at now: Date) -> TRTCRaw.TrackSnapshot {
        .init(tracks: rows.map { .init(TrainNumber: $0.0, StationName: $0.1, DestinationName: $0.2, CountDown: $0.3, NowDateTime: nil) }, fetchedAt: now)
    }

    /// 2026-12-22 12:18 的實際資料：112 次停在劍潭，2 分 11 秒後到士林
    func testRealCountdownsPlaceTheTrainAtJiantan() throws {
        let red = try line("R"), now = Date()
        let found = red.observations(from: snapshot([
            ("113", "圓山站", "淡水站", "07:51"), ("112", "劍潭站", "淡水站", "列車進站"),
            ("112", "士林站", "淡水站", "02:11"), ("112", "芝山站", "淡水站", "03:58"),
        ], at: now), now: now)
        let train = try XCTUnwrap(found.first { $0.number == "112" })
        let track = red.tracks[0], t = now.timeIntervalSinceReferenceDate
        func meters(_ name: String) -> Double { track.stationMeters[track.names.firstIndex(of: name)!] }
        XCTAssertEqual(train.plan.position(at: t), meters("劍潭"), accuracy: 1)
        XCTAssertEqual(train.plan.position(at: t + 30), meters("劍潭"), accuracy: 1, "士林還有 1 分 41 秒，行駛只要 95 秒")
        XCTAssertEqual(train.plan.position(at: t + 131), meters("士林"), accuracy: 1)
        XCTAssertEqual(train.plan.position(at: t + 238), meters("芝山"), accuracy: 1)
    }

    /// 往南勢角的車來自迴龍、蘆洲兩邊：同一班車只畫一次，而且在自己的分支上
    func testZhongheXinluTrainsStayOnTheirBranch() throws {
        let orange = try line("O"), now = Date()
        let found = orange.observations(from: snapshot([
            ("410", "台北橋站", "南勢角站", "03:00"), ("436", "三重國小站", "南勢角站", "列車進站"),
            ("436", "大橋頭站", "南勢角站", "02:36"), ("436", "民權西路站", "南勢角站", "04:15"),
        ], at: now), now: now)
        XCTAssertEqual(found.filter { $0.number == "436" }.count, 1)
        XCTAssertTrue(try XCTUnwrap(found.first { $0.number == "436" }).group.contains("O54"))
    }

    func testFuxingToNangangSplitsBannanAndWenhu() throws {
        let now = Date()
        let rows = snapshot([("", "忠孝復興站", "南港展覽館站", "00:40"), ("220", "忠孝復興站", "南港展覽館站", "列車進站")], at: now)
        XCTAssertEqual(try line("BL").observations(from: rows, now: now).map(\.number), ["220"])
        XCTAssertEqual(try line("BR").observations(from: rows, now: now).map(\.number), [nil])
    }

    // MARK: 更新時的銜接

    private func plan(_ meters: [Double], startingAt t: TimeInterval) -> MetroTrainPlan {
        .init(stops: meters.enumerated().map { .init(meters: $1, arrive: t + Double($0) * 100, depart: t + Double($0) * 100 + 20) })
    }

    func testCorrectionsNeverMoveTrainsBackwards() throws {
        let tracker = MetroTrainTracker()
        tracker.update([.init(group: "a", number: "1", plan: plan([0, 1_000, 2_000], startingAt: 0))], now: 0)
        let id = tracker.trains[0].id
        var last = try XCTUnwrap(tracker.positions(at: 60).first).meters
        // 新資料說車慢了 15 秒
        tracker.update([.init(group: "a", number: "1", plan: plan([0, 1_000, 2_000], startingAt: 15))], now: 60)
        XCTAssertEqual(tracker.trains.map(\.id), [id])
        for t in stride(from: 60.0, through: 115, by: 0.5) {
            let s = try XCTUnwrap(tracker.positions(at: t).first).meters
            XCTAssertGreaterThanOrEqual(s, last)
            XCTAssertLessThan(s - last, 20, "沒有跳動")
            last = s
        }
        XCTAssertEqual(last, 1_000, accuracy: 1)
    }

    func testMissingTrainIsRemovedButLastLegRunsToTheTerminal() {
        let tracker = MetroTrainTracker()
        tracker.update([.init(group: "a", number: "1", plan: plan([0, 1_000, 2_000], startingAt: 0)),
                        .init(group: "b", number: "2", plan: plan([0, 1_000, 2_000, 3_000], startingAt: 0))], now: 100)
        tracker.update([], now: 140)
        XCTAssertEqual(tracker.trains.map(\.group), ["a"])
        tracker.update([], now: 300)
        XCTAssertTrue(tracker.trains.isEmpty)
    }

    // MARK: 時刻表

    func testTimetableDeparturesBecomeTrips() {
        // 兩班車、中間站多一班從那站開始的車；最後一站是終點
        let plans = MetroTimetableSolver.plans(departures: [0: [0, 600], 1: [120, 420, 720], 2: [240, 540, 840]], meters: [0, 1_200, 2_400, 3_600])
        XCTAssertEqual(plans.count, 3)
        XCTAssertEqual(plans.map { $0.stops.count }.sorted(), [3, 4, 4])
        XCTAssertEqual(plans.filter { $0.isRunning(at: 60) }.count, 1)
    }

    func testAirportExpressSkipsStationsAndRunsWithTimetable() throws {
        let airport = try line("A")
        XCTAssertEqual(airport.source, .timetable(operator: "TYMC"))
        let json = """
        [["A1","08:00"],["A3","08:08"],["A8","08:21"],["A12","08:36"]]
        """
        let rows = try JSONDecoder().decode([[String]].self, from: Data(json.utf8)).map { row in
            """
            {"RouteID":"A-2","LineID":"A","StationID":"\(row[0])","Direction":0,"DestinationStaionID":"A13",
             "Timetables":[{"DepartureTime":"\(row[1])","ArrivalTime":"\(row[1])","TrainType":2}]}
            """
        }
        let raw = try JSONDecoder().decode([TDXMetroRaw.StationTimeTable].self, from: Data("[\(rows.joined(separator: ","))]".utf8))
        let now = try XCTUnwrap(ISO8601DateFormatter().date(from: "2026-12-22T08:08:00+08:00"))
        let trains = airport.scheduledTrains(from: raw, now: now)
        XCTAssertEqual(trains.count, 1)
        XCTAssertEqual(trains[0].plan.stops.count, 5, "A1、A3、A8、A12、終點 A13")
        let track = airport.tracks[0]
        XCTAssertEqual(trains[0].plan.position(at: now.timeIntervalSinceReferenceDate), track.stationMeters[track.codes.firstIndex(of: "A3")!], accuracy: 1)
    }

    /// 2026-12-22（平日）08:00～09:14 的 TDX 時刻表片段：機捷普通車與直達車、淡海輕軌兩個分支
    private func realTimetable(line: String) throws -> [TDXMetroRaw.StationTimeTable] {
        let text = String(decoding: try Fixture.data("metro_timetable_sample.txt"), as: UTF8.self)
        let rows = text.split(separator: "\n").map { $0.split(separator: ",", omittingEmptySubsequences: false).map(String.init) }.filter { $0[0] == line }
        let json = rows.map { r -> String in
            let times = r[6].split(separator: " ").compactMap { Int($0) }.map { m in
                String(format: "{\"DepartureTime\":\"%02d:%02d\",\"TrainType\":\(r[5])}", 8 + m / 60, m % 60)
            }
            return "{\"RouteID\":\"\(r[1])\",\"LineID\":\"\(r[0])\",\"Direction\":\(r[2]),\"DestinationStaionID\":\"\(r[3])\",\"StationID\":\"\(r[4])\",\"Timetables\":[\(times.joined(separator: ","))]}"
        }
        return try JSONDecoder().decode([TDXMetroRaw.StationTimeTable].self, from: Data("[\(json.joined(separator: ","))]".utf8))
    }

    /// 淡海輕軌 08:40：18、27 分從崁頂開的，和 30 分從漁人碼頭開的，共 3 班在路上
    func testRealTimetablesBecomePlausibleTrains() throws {
        let now = try XCTUnwrap(ISO8601DateFormatter().date(from: "2026-12-22T08:40:00+08:00")), t = now.timeIntervalSinceReferenceDate
        for (id, running) in [("A", 6...12), ("V", 3...3)] {
            let line = try line(id)
            let trains = line.scheduledTrains(from: try realTimetable(line: id), now: now)
            XCTAssertTrue(running.contains(trains.filter { $0.plan.isRunning(at: t) }.count), "\(id) \(trains.filter { $0.plan.isRunning(at: t) }.count)")
            for train in trains {
                for (a, b) in zip(train.plan.stops, train.plan.stops.dropFirst()) {
                    XCTAssertGreaterThan(b.arrive, a.depart, id)
                    XCTAssertGreaterThanOrEqual(b.depart, b.arrive, id)
                    XCTAssertLessThan(abs(b.meters - a.meters) / (b.arrive - a.depart), 33, "\(id) 平均時速超過 120 公里")
                }
            }
        }
        // 淡海輕軌兩個分支的車各走各的軌道
        let groups = Set(try line("V").scheduledTrains(from: try realTimetable(line: "V"), now: now).map(\.group))
        XCTAssertEqual(groups.count, 2)
    }

    func testLoopLineRunsBothWaysFromLizihnei() throws {
        let track = try XCTUnwrap(try line("C", system: "KRTC").tracks.first)
        XCTAssertEqual([track.codes.first, track.codes.last], ["C1", "C1"])
        let up = try XCTUnwrap(MetroTrainLine.order(on: track, destination: "C1", stations: [], direction: "0"))
        let down = try XCTUnwrap(MetroTrainLine.order(on: track, destination: "C1", stations: [], direction: "1"))
        XCTAssertEqual(track.codes[up[1]], "C2")
        XCTAssertEqual(track.codes[down[1]], "C37")
    }

    // MARK: 車廂擁擠度

    private func crowdingSample() throws -> (crowding: TRTCRaw.Crowding, snapshot: TRTCRaw.TrackSnapshot) {
        let tracks = try TRTCClient.decode([TRTCRaw.Track].self, from: Fixture.data("trtc_trackinfo_crowding.txt"))
        let ex = try TRTCClient.decode([TRTCRaw.Row].self, from: Fixture.data("trtc_carweight_ex.txt"))
        let br = try TRTCClient.decodeResult([TRTCRaw.Row].self, method: "getCarWeightBRInfo", from: Fixture.data("trtc_carweight_br.txt"))
        let date = try XCTUnwrap(TRTCClient.timeFormatter.date(from: try XCTUnwrap(tracks.first?.NowDateTime)))
        return (.init(byTrainNumber: TRTCClient.highCapacityCrowding(ex), wenhu: TRTCClient.wenhuCrowding(br)), .init(tracks: tracks, fetchedAt: date))
    }

    private func crowdingTrains(_ line: MetroTrainLine, _ snapshot: TRTCRaw.TrackSnapshot) -> [MetroTrainCrowding.Train] {
        line.observations(from: snapshot, now: snapshot.fetchedAt).enumerated().map { i, o in
            let parts = o.group.split(separator: ">", maxSplits: 1).map(String.init)
            return .init(id: "\(i)", number: o.number, plan: o.plan, track: line.tracks.first { $0.id == parts[0] }!, destination: parts[1])
        }
    }

    /// 真實資料：有車次號的車都有 6 節車廂的擁擠度，環狀線沒有
    func testHighCapacityTrainsGetSixCars() throws {
        let (crowding, snapshot) = try crowdingSample()
        for id in ["R", "BL", "G", "O"] {
            let line = try line(id), trains = crowdingTrains(line, snapshot)
            var matcher = MetroTrainCrowding()
            let cars = matcher.cars(for: trains, crowding: crowding, system: line.system, now: snapshot.fetchedAt)
            XCTAssertGreaterThan(trains.count, 5, id)
            for train in trains where train.number != nil {
                XCTAssertEqual(cars[train.id], crowding.byTrainNumber[train.number!], "\(id) \(train.number!)")
                XCTAssertEqual(cars[train.id]?.count, 6, "\(id) \(train.number!)")
            }
        }
        let y = try line("Y")
        var matcher = MetroTrainCrowding()
        XCTAssertTrue(matcher.cars(for: crowdingTrains(y, snapshot), crowding: crowding, system: y.system, now: snapshot.fetchedAt).isEmpty)
    }

    /// 文湖線：4 節車廂、同一組車不會對到兩班；對上之後即使推算不出來也跟著同一組車
    func testWenhuTrainsKeepTheirMatch() throws {
        let (crowding, snapshot) = try crowdingSample()
        let line = try line("BR"), trains = crowdingTrains(line, snapshot)
        var matcher = MetroTrainCrowding()
        let cars = matcher.cars(for: trains, crowding: crowding, system: line.system, now: snapshot.fetchedAt)
        print("WENHU matched \(cars.count) of \(trains.count)")
        XCTAssertGreaterThan(cars.count, trains.count / 3)
        XCTAssertTrue(cars.values.allSatisfy { $0.count == 4 })
        // 時間往後 10 分鐘，單靠時刻已經對不到，仍沿用原本的對應
        let later = snapshot.fetchedAt.addingTimeInterval(600)
        XCTAssertEqual(matcher.cars(for: trains, crowding: crowding, system: line.system, now: later), cars)
        var fresh = MetroTrainCrowding()
        XCTAssertLessThan(fresh.cars(for: trains, crowding: crowding, system: line.system, now: later).count, cars.count)
    }

    @MainActor
    func testTrainViewDrawsOneDotPerCar() {
        let view = MetroTrainAnnotationView(annotation: nil, reuseIdentifier: nil)
        func fills() -> [CGColor] {
            (view.layer.sublayers?.first?.sublayers ?? []).compactMap { ($0 as? CAShapeLayer)?.fillColor }.dropFirst().map { $0 }
        }
        XCTAssertTrue(fills().isEmpty)
        view.show(cars: [1, 2, 3, 4])
        XCTAssertEqual(fills(), [1, 2, 3, 4].map { MetroTrainCrowding.color($0).cgColor })
        view.show(cars: [1, 1, 2, 2, 1, 1])
        XCTAssertEqual(fills().count, 6)
        view.show(cars: [])
        XCTAssertTrue(fills().isEmpty)
    }

    // MARK: 開關

    /// 開著時縮到全臺灣也顯示，關著時放到最大也不顯示
    @MainActor
    func testSwitchDecidesVisibilityAtEveryZoom() {
        let map = MKMapView(frame: CGRect(x: 0, y: 0, width: 400, height: 800))
        let center = CLLocationCoordinate2D(latitude: 25.0478, longitude: 121.517)
        for meters in [500.0, 5_000, 50_000, 300_000] {
            map.setRegion(MKCoordinateRegion(center: center, latitudinalMeters: meters, longitudinalMeters: meters), animated: false)
            let layer = MetroTrainLayer(systems: [], isEnabled: true, trtcConfigured: false)
            layer.update(on: map)
            XCTAssertTrue(layer.isActive, "\(meters)")
            layer.setEnabled(false, on: map)
            XCTAssertFalse(layer.isActive, "\(meters)")
            layer.update(on: map)
            XCTAssertFalse(layer.isActive, "關掉後移動、縮放地圖也不會再出現")
            layer.setEnabled(true, on: map)
            XCTAssertTrue(layer.isActive, "\(meters)")
            layer.stop()
        }
    }

    @MainActor
    func testTrainsShrinkWithTheMapButStayVisible() {
        XCTAssertEqual(MetroTrainLayer.scale(atMetersPerPoint: 1), 1)
        XCTAssertEqual(MetroTrainLayer.scale(atMetersPerPoint: 3), 1)
        XCTAssertLessThan(MetroTrainLayer.scale(atMetersPerPoint: 14), 0.7)
        XCTAssertEqual(MetroTrainLayer.scale(atMetersPerPoint: 1_000), MetroTrainLayer.minScale)
    }

    func testLinesWithoutPublicDataHaveNoTrains() throws {
        for system in Self.network.systems {
            for metro in system.lines {
                let source = MetroTrainLine.source(for: metro, trtcConfigured: true)
                XCTAssertEqual(source == nil, system.id == "TMRT" || metro.id == "MK", metro.name)
            }
        }
    }
}
