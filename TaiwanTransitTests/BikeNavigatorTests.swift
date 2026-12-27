import XCTest
import AVFoundation
@testable import TaiwanTransit

/// YouBike 導航：挑站、三段行程、到站自動換段、偏離重算、沒車／沒位換站
@MainActor
final class BikeNavigatorTests: XCTestCase {
    /// 沿著一條南北向的直路：位置用「往北幾公尺」表示
    private static func at(_ north: Double, east: Double = 0) -> GeoPoint {
        GeoPoint(lat: 25 + north / 111_195, lon: 121.5 + east / (111_195 * cos(25 * .pi / 180)))
    }

    private static func station(_ id: String, _ north: Double) -> BikeStation {
        .location(id: id, name: id, address: "", location: at(north), capacity: 20, systemName: "YouBike 2.0")
    }

    private static func count(bikes: Int, docks: Int, active: Bool = true) -> BikeAvailability {
        BikeAvailability(availableBikes: bikes, emptyDocks: docks, isActive: active)
    }

    /// 直線路線；`detours`：到某個緯度的步行要繞路
    private final class FakeDirections: DirectionsProvider, @unchecked Sendable {
        var detourTo: GeoPoint?
        var requests: [(from: GeoPoint, to: GeoPoint, mode: TravelMode)] = []
        private let lock = NSLock()

        func route(from: GeoPoint, to: GeoPoint, mode: TravelMode) async throws -> NavRoute {
            lock.withLock { requests.append((from, to, mode)) }
            var points = [from]
            if to == detourTo { points.append(GeoPoint(lat: from.lat, lon: from.lon + 0.02)) }
            points.append(to)
            let length = zip(points, points.dropFirst()).reduce(0) { $0 + $1.0.distance(to: $1.1) }
            return NavRoute(mode: mode, segments: [("抵達目的地", points)], duration: length / (mode == .ride ? 4 : 1.2))
        }
    }

    private final class Counts: @unchecked Sendable {
        var value: [String: BikeAvailability]
        /// 幾分鐘前下載的數量（nil：跟最新的一樣）
        var recent: [String: BikeAvailability]?
        var error: Error?
        /// 查最新數量要等多久（模擬下載）
        var delay: UInt64 = 0
        init(_ value: [String: BikeAvailability]) { self.value = value }
    }

    private final class SilentVoice: VoiceGuide {
        var spoken: [String] = []
        func say(_ text: String) { spoken.append(text) }
        func stop() {}
    }

    private let home = at(0)
    private let place = PlaceResult(name: "目的地", address: "", location: at(5_000))
    private let directions = FakeDirections()
    private let voice = SilentVoice()
    private let counts = Counts([
        "A": count(bikes: 0, docks: 9), "B": count(bikes: 5, docks: 3), "B2": count(bikes: 2, docks: 3),
        "Y": count(bikes: 1, docks: 4), "Z": count(bikes: 9, docks: 0),
    ])
    private let stations = [station("A", 100), station("B", 200), station("B2", 400), station("Y", 4_700), station("Z", 4_900), station("Y2", 4_500)]

    private var planner: BikeTripPlanner {
        BikeTripPlanner(directions: directions, stations: { [stations] in stations }, availability: { [counts, stations] point, radius, maxAge in
            if let e = counts.error { throw e }
            let usesRecent = maxAge > BikeDataAge.live && counts.recent != nil
            if !usesRecent, counts.delay > 0 { try await Task.sleep(nanoseconds: counts.delay) }
            return (usesRecent ? counts.recent! : counts.value).filter { id, _ in stations.contains { $0.id == id && $0.location.distance(to: point) <= radius } }
        })
    }

    private func wait(_ what: String, until condition: () -> Bool) async throws {
        for _ in 0..<300 {
            if condition() { return }
            try await Task.sleep(nanoseconds: 10_000_000)
        }
        XCTFail("等不到：\(what)")
    }

    private func navigating() async throws -> BikeNavigator {
        let navigator = BikeNavigator(planner: planner, voice: voice)
        navigator.select(place, from: home)
        try await wait("規劃") { navigator.phase == .preview }
        navigator.start(using: LocationManager())
        return navigator
    }

    private func assertError(_ expected: BikeTripError, _ make: () async throws -> BikeTripPlan) async {
        do { _ = try await make(); XCTFail("應該丟出 \(expected)") } catch { XCTAssertEqual(error as? BikeTripError, expected) }
    }

    // MARK: 路線

    func testStepsHappenAtTheEndOfEachSegment() {
        let route = NavRoute(mode: .walk, segments: [("出發", [Self.at(0)]), ("右轉", [Self.at(0), Self.at(100)]),
                                                     ("抵達目的地", [Self.at(100), Self.at(100, east: 50)])], duration: 120).arriving("抵達 X")
        XCTAssertEqual(route.length, 150, accuracy: 0.5)
        XCTAssertEqual(route.steps.map(\.instruction), ["出發", "右轉", "抵達 X"])
        XCTAssertEqual(route.nextStep(after: 0)?.step.instruction, "右轉", "起點的「出發」不算下一個指示")
        XCTAssertEqual(route.nextStep(after: 99)?.step.instruction, "抵達 X")
        XCTAssertEqual(route.remainingTime(from: 75), 60, accuracy: 1)
    }

    func testPositionStaysNearbyWhenRouteReturnsAlongTheSameRoad() throws {
        // 往北 1000 公尺再原路折返
        let route = NavRoute(mode: .ride, segments: [("迴轉", [Self.at(0), Self.at(1_000)]), ("抵達", [Self.at(1_000), Self.at(0)])], duration: 500)
        let out = try XCTUnwrap(route.position(of: Self.at(200, east: 5), last: 180))
        XCTAssertEqual(out.offset, 200, accuracy: 2)
        XCTAssertEqual(out.distance, 5, accuracy: 0.5)
        let back = try XCTUnwrap(route.position(of: Self.at(200), last: 1_780))
        XCTAssertEqual(back.offset, 1_800, accuracy: 2)
    }

    // MARK: 規劃

    func testPicksNearestStationWithBikesAndNearestWithDocks() async throws {
        let plan = try await planner.plan(from: home, to: place)
        XCTAssertEqual(plan.legs.compactMap { $0.station?.id }, ["B", "Y"], "A 沒車、Z 沒空位，都要跳過")
        XCTAssertEqual(plan.legs.map(\.route.mode), [.walk, .ride, .walk])
        XCTAssertEqual(plan.legs[0].station?.availableBikes, 5, "要帶著剛查到的數量")
        XCTAssertNil(plan.walkInstead)
    }

    func testComparesRealWalkingDistance() async throws {
        directions.detourTo = Self.at(200)
        let plan = try await planner.plan(from: home, to: place)
        XCTAssertEqual(plan.legs[0].station?.id, "B2", "直線最近的 B 要繞路，改走真正最近的 B2")
    }

    func testSkipsInactiveStations() async throws {
        counts.value["B"] = Self.count(bikes: 5, docks: 5, active: false)
        let plan = try await planner.plan(from: home, to: place)
        XCTAssertEqual(plan.legs[0].station?.id, "B2")
    }

    func testSearchesFartherWhenNothingWithinOneKilometre() async throws {
        let far = GeoPoint(lat: Self.at(-1_500).lat, lon: home.lon)
        let plan = try await planner.plan(from: far, to: place)
        XCTAssertEqual(plan.legs[0].station?.id, "B")
    }

    func testPlanErrors() async {
        await assertError(.tooFar) { try await planner.plan(from: home, to: PlaceResult(name: "", address: "", location: Self.at(40_000))) }
        counts.value["B"]?.availableBikes = 0
        counts.value["B2"]?.availableBikes = 0
        await assertError(.noBikes) { try await planner.plan(from: home, to: place) }
        counts.error = TransitError.offline
        await assertError(.noAvailability) { try await planner.plan(from: home, to: place) }
    }

    func testWalksWhenBorrowAndReturnAreTheSameStation() async throws {
        let plan = try await planner.plan(from: Self.at(150), to: PlaceResult(name: "近", address: "", location: Self.at(260)), noDocks: ["A"])
        XCTAssertEqual(plan.legs.map(\.route.mode), [.walk])
        XCTAssertFalse(plan.usesBike)
    }

    func testSuggestsWalkingWhenItIsFaster() async throws {
        let near = PlaceResult(name: "近", address: "", location: Self.at(120))
        let plan = try await planner.plan(from: Self.at(90), to: near, noDocks: ["B"])
        XCTAssertTrue(plan.usesBike)
        XCTAssertNotNil(plan.walkInstead)
    }

    // MARK: 導航

    func testAdvancesThroughAllThreeLegs() async throws {
        let navigator = try await navigating()
        XCTAssertEqual(navigator.legIndex, 0)
        navigator.handle(Self.at(100))
        XCTAssertEqual(navigator.offset, 100, accuracy: 2)
        navigator.handle(Self.at(180))
        XCTAssertEqual(navigator.legIndex, 1, "走到借車站 30 公尺內自動換成騎車")
        XCTAssertTrue(navigator.isAtBorrowStation)
        navigator.handle(Self.at(2_000))
        XCTAssertFalse(navigator.isAtBorrowStation)
        navigator.handle(Self.at(4_690))
        XCTAssertEqual(navigator.legIndex, 2, "騎到還車站自動換成步行")
        navigator.handle(Self.at(4_985))
        XCTAssertEqual(navigator.phase, .arrived)
        XCTAssertEqual(voice.spoken.count { $0.contains("請借車") || $0.contains("請還車") || $0.contains("導航結束") }, 3)
        navigator.stop()
        XCTAssertEqual(navigator.phase, .idle)
        XCTAssertNil(navigator.plan)
    }

    func testPlansFromRecentCountsThenConfirms() async throws {
        counts.recent = counts.value
        counts.value["B"]?.availableBikes = 9
        counts.delay = 300_000_000
        let navigator = BikeNavigator(planner: planner, voice: voice)
        navigator.select(place, from: home)
        try await wait("規劃") { navigator.phase == .preview }
        XCTAssertTrue(navigator.isConfirming, "不必等最新數量下載完就看得到路線")
        XCTAssertEqual(navigator.plan?.legs[0].station?.availableBikes, 5)
        let id = navigator.plan?.id
        try await wait("確認") { !navigator.isConfirming }
        XCTAssertEqual(navigator.plan?.legs[0].station?.availableBikes, 9, "換上最新的數量")
        XCTAssertEqual(navigator.plan?.id, id, "站點還能用，路線不變")
        XCTAssertNil(navigator.notice)
    }

    func testReplansWhenRecentCountsAreOutdated() async throws {
        counts.recent = counts.value
        counts.value["B"]?.availableBikes = 0
        counts.delay = 50_000_000
        let navigator = BikeNavigator(planner: planner, voice: voice)
        navigator.select(place, from: home)
        try await wait("規劃") { navigator.phase == .preview }
        XCTAssertEqual(navigator.plan?.legs[0].station?.id, "B")
        try await wait("確認") { !navigator.isConfirming }
        XCTAssertEqual(navigator.plan?.legs.compactMap { $0.station?.id }, ["B2", "Y"], "B 剛被借光：改到 B2")
        XCTAssertNotNil(navigator.notice)
    }

    func testConfirmingDoesNotDisturbNavigation() async throws {
        counts.recent = counts.value
        counts.delay = 200_000_000
        let navigator = BikeNavigator(planner: planner, voice: voice)
        navigator.select(place, from: home)
        try await wait("規劃") { navigator.phase == .preview }
        navigator.start(using: LocationManager())
        XCTAssertFalse(navigator.isConfirming, "開始導航就不再確認預覽")
        navigator.advance()
        try await Task.sleep(nanoseconds: 400_000_000)
        XCTAssertEqual(navigator.phase, .navigating)
        XCTAssertEqual(navigator.legIndex, 1, "已經開始導航，確認結果不能把行程換掉")
        navigator.stop()
    }

    func testChecksLatestWhenRecentCountsShowNothing() async throws {
        counts.recent = counts.value.mapValues { _ in Self.count(bikes: 0, docks: 0) }
        let navigator = BikeNavigator(planner: planner, voice: voice)
        navigator.select(place, from: home)
        try await wait("規劃") { navigator.phase == .preview || navigator.phase == .failed }
        XCTAssertEqual(navigator.plan?.legs.compactMap { $0.station?.id }, ["B", "Y"], "幾分鐘前沒車，最新的有車就要規劃得出來")
    }

    func testMapShowsOnlyTheTripStationsWhileNavigating() async throws {
        let navigator = BikeNavigator(planner: planner, voice: voice)
        navigator.select(place, from: home)
        try await wait("規劃") { navigator.phase == .preview }
        XCTAssertEqual(BikeMapNavigation(navigator)?.visible(stations), stations, "還沒開始導航：站點都顯示")
        navigator.start(using: LocationManager())
        XCTAssertEqual(BikeMapNavigation(navigator)?.visible(stations).map(\.id), ["B", "Y"], "導航中只留借車站與還車站")
        navigator.advance()
        XCTAssertEqual(BikeMapNavigation(navigator)?.visible(stations).map(\.id), ["B", "Y"])
        navigator.stop()
    }

    func testWalksToAStationFromItsCard() async throws {
        let navigator = BikeNavigator(planner: planner, voice: voice)
        // 沒車的站也能走過去（例如要去還車）
        navigator.walk(to: stations[0], from: home)
        try await wait("規劃") { navigator.phase == .preview }
        XCTAssertEqual(navigator.plan?.legs.map(\.route.mode), [.walk])
        XCTAssertEqual(directions.requests.count, 1, "不必找其他站")
        navigator.start(using: LocationManager())
        await navigator.checkStation()
        XCTAssertEqual(navigator.destination?.name, "A", "站點沒車也不換站")
        navigator.handle(Self.at(80))
        XCTAssertEqual(navigator.phase, .arrived)
        navigator.stop()
        XCTAssertNil(navigator.destinationStation)
    }

    func testRetryKeepsWalkingToTheStation() async throws {
        let navigator = BikeNavigator(planner: planner, voice: voice)
        navigator.walk(to: stations[1], from: nil)
        XCTAssertEqual(navigator.phase, .failed)
        navigator.retry(from: home)
        try await wait("規劃") { navigator.phase == .preview }
        XCTAssertEqual(navigator.plan?.legs.map(\.route.mode), [.walk])
        XCTAssertEqual(navigator.destinationStation?.id, "B")
        navigator.stop()
    }

    func testBadFixesAreIgnored() async throws {
        let navigator = try await navigating()
        navigator.handle(Self.at(200), accuracy: 500)
        XCTAssertEqual(navigator.legIndex, 0, "誤差 500 公尺的定位不能當成已到站")
        XCTAssertTrue(navigator.isSignalWeak)
        navigator.handle(Self.at(50))
        XCTAssertFalse(navigator.isSignalWeak)
        navigator.stop()
    }

    func testReroutesOnlyAfterLeavingTheRoute() async throws {
        let navigator = try await navigating()
        navigator.advance()
        navigator.handle(Self.at(1_000))
        let before = directions.requests.count
        navigator.handle(Self.at(1_050, east: 200))
        navigator.handle(Self.at(1_100))
        navigator.handle(Self.at(1_150, east: 200))
        navigator.handle(Self.at(1_200, east: 200))
        XCTAssertFalse(navigator.isReplanning, "偶爾飄移不重新規劃")
        navigator.handle(Self.at(1_250, east: 200))
        XCTAssertTrue(navigator.isReplanning)
        try await wait("重新規劃") { !navigator.isReplanning }
        XCTAssertEqual(directions.requests.count, before + 1)
        XCTAssertEqual(directions.requests.last?.mode, .ride)
        XCTAssertEqual(navigator.leg?.station?.id, "Y", "還車站不變")
        XCTAssertEqual(navigator.leg?.route.points.first, Self.at(1_250, east: 200))
        XCTAssertEqual(navigator.leg?.route.steps.last?.instruction, "抵達還車站「Y」")
        navigator.stop()
    }

    func testReroutesAgainEvenWhenTheRiderStops() async throws {
        let navigator = try await navigating()
        navigator.advance()
        navigator.handle(Self.at(900))
        // 剛重新規劃過（假裝過了 14.9 秒），又偏離，之後停下來不再有新的定位
        let start = Date().addingTimeInterval(-14.9)
        for north in [1_000.0, 1_010, 1_020] { navigator.handle(Self.at(north, east: 200), now: start) }
        XCTAssertTrue(navigator.isReplanning)
        try await wait("第一次重新規劃") { !navigator.isReplanning }
        let before = directions.requests.count
        for north in [1_000.0, 1_010, 1_020] { navigator.handle(Self.at(north, east: -200)) }
        XCTAssertFalse(navigator.isReplanning)
        try await wait("時間到自動再算") { directions.requests.count == before + 1 && !navigator.isReplanning }
        XCTAssertEqual(navigator.leg?.route.points.first, Self.at(1_020, east: -200))
        navigator.stop()
    }

    func testSwitchesWhenBorrowStationRunsOut() async throws {
        let navigator = try await navigating()
        navigator.handle(Self.at(20))
        counts.value["B"]?.availableBikes = 0
        await navigator.checkStation()
        try await wait("換站") { navigator.leg?.station?.id == "B2" }
        XCTAssertEqual(navigator.legIndex, 0)
        XCTAssertEqual(navigator.notice?.contains("B2"), true)
        navigator.stop()
    }

    func testSwitchesWhenReturnStationFillsUp() async throws {
        counts.value["Y2"] = Self.count(bikes: 1, docks: 6)
        let navigator = try await navigating()
        navigator.advance()
        navigator.handle(Self.at(1_000))
        counts.value["Y"]?.emptyDocks = 0
        await navigator.checkStation()
        try await wait("換站") { navigator.leg?.station?.id == "Y2" }
        XCTAssertEqual(navigator.legIndex, 1, "仍在騎車這段")
        XCTAssertEqual(navigator.plan?.legs.count, 3)
        navigator.stop()
    }

    func testReportingNoBikesAtTheStation() async throws {
        let navigator = try await navigating()
        navigator.handle(Self.at(190))
        XCTAssertTrue(navigator.isAtBorrowStation)
        navigator.switchStation()
        try await wait("換站") { navigator.leg?.station?.id == "B2" }
        XCTAssertEqual(navigator.legIndex, 0, "回到步行去借車")
        navigator.stop()
    }

    func testKeepsGoingWhenNoOtherStation() async throws {
        let navigator = try await navigating()
        navigator.advance()
        navigator.handle(Self.at(1_000))
        navigator.switchStation()
        try await wait("找完") { !navigator.isReplanning }
        XCTAssertEqual(navigator.leg?.station?.id, "Y", "沒有別的站就照原本的走")
        XCTAssertNotNil(navigator.notice)
        navigator.stop()
    }

    func testMutedStaysQuiet() async throws {
        let navigator = BikeNavigator(planner: planner, voice: voice)
        navigator.isMuted = true
        navigator.select(place, from: home)
        try await wait("規劃") { navigator.phase == .preview }
        navigator.start(using: LocationManager())
        navigator.handle(Self.at(190))
        XCTAssertTrue(voice.spoken.isEmpty)
        navigator.stop()
    }

    func testPrefersHighQualityTaiwaneseVoice() {
        func option(_ id: String, _ language: String, _ quality: AVSpeechSynthesisVoiceQuality) -> NavigationVoice.Option {
            .init(id: id, language: language, quality: quality)
        }
        let basic = [option("a", "zh-TW", .default), option("cn", "zh-CN", .premium), option("hk", "zh-HK", .enhanced)]
        XCTAssertNil(NavigationVoice.better(in: basic, than: .default), "沒有下載高音質的台灣語音：照系統預設，不用其他口音")
        let enhanced = basic + [option("b", "zh-TW", .enhanced)]
        XCTAssertEqual(NavigationVoice.better(in: enhanced, than: .default)?.id, "b")
        XCTAssertEqual(NavigationVoice.better(in: enhanced + [option("c", "zh-TW", .premium)], than: .default)?.id, "c")
        XCTAssertNil(NavigationVoice.better(in: enhanced, than: .enhanced), "系統預設已經一樣好，就尊重使用者的選擇")
        XCTAssertEqual(NavigationVoice.current()?.language, "zh-TW")
    }

    func testNeedsLocation() {
        let navigator = BikeNavigator(planner: planner, voice: voice)
        navigator.select(place, from: nil)
        XCTAssertEqual(navigator.phase, .failed)
        XCTAssertNotNil(navigator.error)
    }

    func testManeuverIcons() {
        XCTAssertEqual(ManeuverIcon.name(for: "右轉進入復興南路一段"), "arrow.turn.up.right")
        XCTAssertEqual(ManeuverIcon.name(for: "使用行人穿越道和左轉進入復興南路一段"), "arrow.turn.up.left")
        XCTAssertEqual(ManeuverIcon.name(for: "稍向左轉進入忠孝東路一段"), "arrow.up.left")
        XCTAssertEqual(ManeuverIcon.name(for: "走下階梯並穿過隧道"), "figure.stairs")
        XCTAssertEqual(ManeuverIcon.name(for: "抵達還車站「左營站」"), "flag.checkered")
    }
}
