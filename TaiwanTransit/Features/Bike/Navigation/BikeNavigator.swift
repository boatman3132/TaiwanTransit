import Foundation
import CoreLocation
import Observation
import UIKit

/// App 內的 YouBike 導航：步行到最近有車的站 → 騎到離目的地最近有空位的站 → 步行到目的地。
///
/// - 選了目的地就先規劃好（`select`）：先用幾分鐘內的數量馬上規劃，再用最新的數量確認（`confirm`）
/// - 按「開始導航」後依定位自動前進（`handle`）：到站自動換下一段
/// - 偏離路線會重新規劃；每分鐘查一次要去的站，車被借光或空位停滿時自動改到下一個最近的站
/// - 放在 App 最上層，切到其他分頁、鎖定螢幕時仍繼續（導航中才在背景使用定位）
@MainActor
@Observable
final class BikeNavigator {
    enum Phase: Equatable {
        case idle, planning, failed, preview, navigating, arrived
    }

    private(set) var phase: Phase = .idle
    private(set) var destination: PlaceResult?
    /// 目的地就是某個站點（從站點卡片按「步行前往」）：全程步行，地圖上直接標那一站
    private(set) var destinationStation: BikeStation?
    private(set) var plan: BikeTripPlan?
    private(set) var legIndex = 0
    /// 在目前這段路線上走了多遠（公尺）
    private(set) var offset: Double = 0
    /// 規劃失敗的原因
    private(set) var error: String?
    /// 導航中的提示（換站、重新規劃）
    private(set) var notice: String?
    /// 定位誤差太大（室內、地下道，或沒開「精確位置」），暫時無法判斷走到哪裡
    private(set) var isSignalWeak = false
    private(set) var isReplanning = false
    /// 預覽先用幾分鐘內的數量規劃，正在用最新的數量確認
    private(set) var isConfirming = false
    var isMuted = false {
        didSet { if isMuted { voice.stop() } }
    }

    // MARK: 可調整的門檻

    /// 離站點或目的地多近算到了（公尺）
    static let arrivalRadius: Double = 30
    /// 離路線多遠算偏離（公尺）
    static func offRouteDistance(_ mode: TravelMode) -> Double { mode == .ride ? 50 : 40 }
    /// 連續幾次定位都偏離才重新規劃（避免定位飄移）
    static let offRouteFixes = 3
    /// 兩次重新規劃至少隔多久
    static let replanInterval: TimeInterval = 15
    /// 每隔多久檢查要去的站還有沒有車／空位
    static let stationCheckInterval: TimeInterval = 60
    /// 已經在站點旁邊（公尺）時不自動換站：現場看得到實際狀況
    static let nearStation: Double = 80
    /// 定位誤差超過這麼多就不採用（公尺）
    static let maxAccuracy: Double = 80
    /// 離轉彎處多遠時語音提示（公尺，由近到遠）
    static func promptDistances(_ mode: TravelMode) -> [Double] { mode == .ride ? [50, 200] : [30] }

    @ObservationIgnored private let planner: BikeTripPlanner
    @ObservationIgnored private let voice: VoiceGuide
    @ObservationIgnored private weak var location: LocationManager?
    @ObservationIgnored private var work: Task<Void, Never>?
    @ObservationIgnored private var stationChecks: Task<Void, Never>?
    @ObservationIgnored private var rerouteRetry: Task<Void, Never>?
    @ObservationIgnored private var here: GeoPoint?
    @ObservationIgnored private var offRouteCount = 0
    /// 路線起點常在離人一段距離的路上（例如人在大樓裡）：走上路線之前容許多這段距離
    @ObservationIgnored private var startGap: Double = 0
    @ObservationIgnored private var lastReplan: Date?
    @ObservationIgnored private var spoken: Set<String> = []
    /// 使用者說沒車／沒位、或查到沒有的站：這趟不再選
    @ObservationIgnored private var noBikes: Set<String> = []
    @ObservationIgnored private var noDocks: Set<String> = []

    init(planner: BikeTripPlanner = BikeTripPlanner(), voice: VoiceGuide? = nil) {
        self.planner = planner
        self.voice = voice ?? SpeechVoiceGuide()
    }

    // MARK: 給畫面用

    var isNavigating: Bool { phase == .navigating }

    var leg: BikeTripLeg? {
        guard let plan, plan.legs.indices.contains(legIndex) else { return nil }
        return plan.legs[legIndex]
    }

    /// 下一個指示與距離
    var nextStep: (instruction: String, distance: Double)? {
        guard let leg, let next = leg.route.nextStep(after: offset) else { return nil }
        return (next.step.instruction, max(0, next.step.offset - offset))
    }

    private var laterLegs: ArraySlice<BikeTripLeg> { plan?.legs.dropFirst(legIndex + 1) ?? [] }

    /// 到目的地還要多久、多遠
    var remainingTime: TimeInterval {
        (leg?.route.remainingTime(from: offset) ?? 0) + laterLegs.reduce(0) { $0 + $1.route.duration }
    }

    var remainingDistance: Double {
        (leg?.route.remainingDistance(from: offset) ?? 0) + laterLegs.reduce(0) { $0 + $1.route.length }
    }

    /// 剛到借車站、還沒騎走：可以回報「這站沒車」
    var isAtBorrowStation: Bool {
        guard isNavigating, case .ride(let from, _)? = leg?.kind else { return false }
        return offset < 60 && (here.map { $0.distance(to: from.location) < Self.nearStation } ?? true)
    }

    // MARK: 規劃

    /// 選了目的地：規劃整趟路線（導航中不會被打斷）
    func select(_ place: PlaceResult, from origin: GeoPoint?) {
        prepare(place, station: nil, from: origin)
    }

    /// 走到某個站點（不騎車）
    func walk(to station: BikeStation, from origin: GeoPoint?) {
        prepare(PlaceResult(name: station.name, address: station.address, location: station.location), station: station, from: origin)
    }

    /// 規劃失敗後再試一次
    func retry(from origin: GeoPoint?) {
        guard let destination else { return }
        prepare(destination, station: destinationStation, from: origin)
    }

    private func prepare(_ place: PlaceResult, station: BikeStation?, from origin: GeoPoint?) {
        guard !isNavigating else { return }
        work?.cancel()
        reset()
        destination = place
        destinationStation = station
        guard let origin else {
            fail(BikeTripError.noLocation)
            return
        }
        phase = .planning
        work = Task { [planner] in
            do {
                let plan = station == nil
                    ? try await Self.quickPlan(planner, from: origin, to: place)
                    : try await planner.planWalk(from: origin, to: place)
                guard !Task.isCancelled else { return }
                self.plan = plan
                self.here = origin
                self.phase = .preview
                if station == nil { await self.confirm(plan, from: origin) }
            } catch {
                guard !Task.isCancelled else { return }
                self.fail(error)
            }
        }
    }

    /// 先用幾分鐘內的數量規劃；附近看起來都沒車／沒位時，再用最新的查一次
    nonisolated private static func quickPlan(_ planner: BikeTripPlanner, from origin: GeoPoint, to place: PlaceResult) async throws -> BikeTripPlan {
        do {
            return try await planner.plan(from: origin, to: place, maxAge: BikeDataAge.recent)
        } catch let error as BikeTripError where error == .noBikes || error == .noDocks {
            return try await planner.plan(from: origin, to: place)
        }
    }

    /// 預覽出現後，用最新的數量確認借車站、還車站；沒車／沒位了就換站。
    /// 這期間使用者開始導航（`start` 會自己檢查借車站）、改成走路或關掉，就不動它。
    private func confirm(_ first: BikeTripPlan, from origin: GeoPoint) async {
        isConfirming = true
        let result: Result<BikeTripPlan, Error>
        do { result = .success(try await planner.refreshed(first, from: origin)) } catch { result = .failure(error) }
        guard !Task.isCancelled else { return }
        isConfirming = false
        guard phase == .preview, plan?.id == first.id else { return }
        switch result {
        case .success(let fresh):
            plan = fresh
            if fresh.id != first.id { show("原本的站剛剛沒車或沒空位了，已重新規劃") }
        case .failure(let error):
            fail(error)
        }
    }

    private func fail(_ error: Error) {
        self.error = error.userMessage
        phase = .failed
    }

    /// 預覽時改成全程走路
    func walkInstead() {
        guard phase == .preview, let plan, let route = plan.walkInstead else { return }
        self.plan = .walking(to: plan.destination, route: route)
    }

    /// 關掉預覽、結束導航
    func stop() {
        work?.cancel()
        endGuidance()
        voice.stop()
        reset()
    }

    private func reset() {
        phase = .idle
        destination = nil
        destinationStation = nil
        plan = nil
        legIndex = 0
        offset = 0
        error = nil
        notice = nil
        isSignalWeak = false
        isReplanning = false
        isConfirming = false
        here = nil
        lastReplan = nil
        noBikes = []
        noDocks = []
        spoken = []
    }

    // MARK: 開始／結束

    func start(using location: LocationManager) {
        guard phase == .preview, let plan else { return }
        // 預覽的確認還沒完成就開始：下面的 `checkStation` 會自己查，不等它
        work?.cancel()
        isConfirming = false
        notice = nil
        self.location = location
        phase = .navigating
        beginLeg(0)
        let first = plan.legs[0]
        if let station = first.station {
            say("開始導航。先步行到\(station.name)借車，\(Self.minutes(first.route.duration))。")
        } else {
            say("開始導航，步行到\(plan.destination.name)，\(Self.minutes(first.route.duration))。")
        }
        UIApplication.shared.isIdleTimerDisabled = true
        location.beginNavigation { [weak self] fix in
            self?.handle(GeoPoint(fix.coordinate), accuracy: fix.horizontalAccuracy)
        }
        stationChecks = Task { [weak self] in
            // 看預覽看了一陣子才開始：先確認借車站還有車
            await self?.checkStation()
            while !Task.isCancelled {
                try? await Task.sleep(nanoseconds: UInt64(Self.stationCheckInterval * 1_000_000_000))
                guard !Task.isCancelled, let self else { return }
                await self.checkStation()
            }
        }
    }

    private func endGuidance() {
        stationChecks?.cancel()
        stationChecks = nil
        rerouteRetry?.cancel()
        rerouteRetry = nil
        location?.endNavigation()
        location = nil
        UIApplication.shared.isIdleTimerDisabled = false
    }

    private func beginLeg(_ index: Int) {
        legIndex = index
        offset = 0
        offRouteCount = 0
        spoken = []
        startGap = here.flatMap { p in leg?.route.position(of: p)?.distance } ?? 0
    }

    // MARK: 沿路前進

    /// 收到新的定位
    func handle(_ point: GeoPoint, accuracy: Double = 5, now: Date = Date()) {
        guard isNavigating, accuracy >= 0 else { return }
        let weak = accuracy > Self.maxAccuracy
        if weak != isSignalWeak { isSignalWeak = weak }
        guard !weak, let leg,
              let position = leg.route.position(of: point, last: offset) else { return }
        here = point

        // 到了：站點旁邊，或沿路線走到底（目的地可能在大樓、公園中間，路線只到旁邊的路）
        let onRoute = position.distance <= 25
        if point.distance(to: leg.target) <= Self.arrivalRadius
            || (onRoute && leg.route.remainingDistance(from: position.offset) <= 20) {
            advance()
            return
        }

        let limit = Self.offRouteDistance(leg.route.mode)
        if position.distance <= limit { startGap = 0 }
        if position.distance > max(limit, accuracy, startGap + limit) {
            offRouteCount += 1
            if offRouteCount >= Self.offRouteFixes {
                let wait = lastReplan.map { Self.replanInterval - now.timeIntervalSince($0) } ?? 0
                if wait <= 0 {
                    lastReplan = now
                    reroute(from: point)
                } else {
                    retryReroute(after: wait)
                }
            }
            return
        }
        offRouteCount = 0
        offset = position.offset
        announceNextStep()
    }

    /// 換到下一段（自動到站，或使用者自己按「已借到車」「已還車」）
    func advance() {
        guard isNavigating, let plan else { return }
        // 還在算的路線是給上一段用的
        work?.cancel()
        isReplanning = false
        notice = nil
        let finished = legIndex
        guard plan.legs.indices.contains(finished + 1) else {
            arrive()
            return
        }
        beginLeg(finished + 1)
        switch plan.legs[finished + 1].kind {
        case .ride(let from, let to):
            say("已到達\(from.name)，請借車。接著騎到\(to.name)還車，\(Self.minutes(plan.legs[finished + 1].route.duration))。")
            Task { await checkStation() }
        case .walkToDestination:
            let name = plan.legs[finished].station?.name ?? "還車站"
            say("已到達\(name)，請還車。接著步行到\(plan.destination.name)，\(Self.minutes(plan.legs[finished + 1].route.duration))。")
        case .walkToBike:
            break
        }
    }

    private func arrive() {
        say("已到達\(destination?.name ?? "目的地")，導航結束。")
        phase = .arrived
        endGuidance()
    }

    private func announceNextStep() {
        guard let leg, let next = leg.route.nextStep(after: offset) else { return }
        let distance = next.step.offset - offset
        let prompts = Self.promptDistances(leg.route.mode)
        guard let threshold = prompts.first(where: { distance <= $0 }) else { return }
        let key = "\(next.index)-\(Int(threshold))"
        guard !spoken.contains(key) else { return }
        // 已經很近了，較遠的那次提示就不必再講
        for t in prompts where t >= threshold { spoken.insert("\(next.index)-\(Int(t))") }
        let rounded = Int((distance / 10).rounded()) * 10
        say(rounded >= 20 ? "前方 \(rounded) 公尺，\(next.step.instruction)" : next.step.instruction)
    }

    // MARK: 重新規劃

    /// 剛重新規劃過又偏離：等間隔時間到了再算。人停下來時不會再收到定位，不能只靠下一次定位觸發
    private func retryReroute(after wait: TimeInterval) {
        guard rerouteRetry == nil else { return }
        rerouteRetry = Task { [weak self] in
            try? await Task.sleep(nanoseconds: UInt64(wait * 1_000_000_000))
            guard !Task.isCancelled, let self else { return }
            self.rerouteRetry = nil
            guard self.isNavigating, self.offRouteCount >= Self.offRouteFixes, let here = self.here else { return }
            self.lastReplan = Date()
            self.reroute(from: here)
        }
    }

    /// 偏離路線：從目前位置重新算這一段
    private func reroute(from point: GeoPoint) {
        guard !isReplanning, let current = leg else { return }
        replan(message: "已重新規劃路線") { [planner] in
            let route = try await planner.route(from: point, to: current.target, mode: current.route.mode)
            return .currentLeg(current, route: route)
        }
    }

    /// 目前要去的站沒車／沒空位（使用者回報）：改到下一個最近的站
    func switchStation() {
        guard isNavigating, let leg else { return }
        switch leg.kind {
        case .walkToBike(let s):
            changeStation(from: s, need: .bike)
        case .ride(let from, let to):
            // 剛到借車站還沒騎走：是借車站沒車；已經在騎：換還車站
            if isAtBorrowStation { changeStation(from: from, need: .bike) } else { changeStation(from: to, need: .dock) }
        case .walkToDestination:
            break
        }
    }

    private func changeStation(from station: BikeStation, need: BikeTripPlanner.Need) {
        guard !isReplanning, let here, let plan, let leg else { return }
        let place = plan.destination
        if need == .bike {
            noBikes.insert(station.id)
            let noBikes = noBikes, noDocks = noDocks
            replan(message: "\(station.name)沒有車，已改到下一個最近的站") { [planner] in
                .all(try await planner.plan(from: here, to: place, noBikes: noBikes, noDocks: noDocks))
            }
        } else {
            guard case .ride(let from, _) = leg.kind else { return }
            noDocks.insert(station.id)
            let noDocks = noDocks
            replan(message: "\(station.name)沒有空位，已改到下一個最近的站") { [planner] in
                .fromCurrentLeg(try await planner.planReturn(from: here, borrowedAt: from, to: place, noDocks: noDocks))
            }
        }
    }

    private enum Replanned: Sendable {
        /// 只換目前這段的路線
        case currentLeg(BikeTripLeg, route: NavRoute)
        /// 換掉目前這段與後面
        case fromCurrentLeg([BikeTripLeg])
        case all(BikeTripPlan)
    }

    private func replan(message: String, _ make: @escaping @Sendable () async throws -> Replanned) {
        isReplanning = true
        work?.cancel()
        work = Task {
            do {
                let result = try await make()
                guard !Task.isCancelled, isNavigating, var plan else { return }
                switch result {
                case .currentLeg(let leg, let route):
                    var copy = leg
                    copy.route = route.arriving(leg.route.steps.last?.instruction ?? "抵達")
                    plan.legs[legIndex] = copy
                    self.plan = plan
                    beginLeg(legIndex)
                case .fromCurrentLeg(let legs):
                    plan.legs.replaceSubrange(legIndex..., with: legs)
                    self.plan = plan
                    beginLeg(legIndex)
                case .all(let new):
                    self.plan = new
                    beginLeg(0)
                }
                isReplanning = false
                var text = message
                if case .currentLeg = result {} else if let name = leg?.station?.name { text += "「\(name)」" }
                show(text)
                say(text)
            } catch {
                guard !Task.isCancelled else { return }
                isReplanning = false
                // 找不到更好的：照原本的路線繼續
                show(error.userMessage)
            }
        }
    }

    /// 查要去的那一站現在有沒有車／空位；沒有了就自動改到下一站。查不到時照原本的走。
    func checkStation() async {
        guard isNavigating, !isReplanning, let leg, let station = leg.station,
              let fresh = await planner.latest(station),
              // 查詢期間可能已經到站或換了路線
              isNavigating, !isReplanning, self.leg?.id == leg.id else { return }
        plan?.legs[legIndex].update(station: fresh)
        guard !leg.isUsable(fresh), (here?.distance(to: station.location) ?? .infinity) > Self.nearStation else { return }
        if case .ride = leg.kind { changeStation(from: fresh, need: .dock) } else { changeStation(from: fresh, need: .bike) }
    }

    /// 提示顯示幾秒後自動收起
    private func show(_ text: String) {
        notice = text
        Task { [weak self] in
            try? await Task.sleep(nanoseconds: 8_000_000_000)
            if self?.notice == text { self?.notice = nil }
        }
    }

    // MARK: 語音

    private func say(_ text: String) {
        guard !isMuted else { return }
        voice.say(text)
    }

    nonisolated static func minutes(_ seconds: TimeInterval) -> String {
        "約 \(max(1, Int((seconds / 60).rounded()))) 分鐘"
    }
}
