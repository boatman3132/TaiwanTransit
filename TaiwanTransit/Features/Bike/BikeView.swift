import SwiftUI
import MapKit
import os

/// YouBike 頁的資料：
/// - 站點位置：全部存在手機（`BikeStationIndex`），地圖移動、縮放時直接在本機找畫面上的站點，不查網路
/// - 即時數量：
///   - 免費開放資料（沒有 TDX 金鑰，或畫面上全是有開放資料縣市（雙北、桃園、臺中、高雄）的站點）：地圖一停下來就馬上查整個畫面的站點（小圓點模式也查，
///     顏色跟著即時數量）。開放資料是整市一個檔案、30 秒內重用，查詢只是在手機裡篩選，不必等也不怕流量
///   - TDX：地圖停下來 5 秒後，才查地圖中心方圓 1 公里內各站的可借／可還
///   - 停在這頁時每分鐘更新一次
/// - 還沒查到的站先顯示上一次查到的數量（`BikeHistory`），沒有紀錄的顯示「?」
@MainActor
@Observable
final class BikeModel {
    var stations: [BikeStation] = []
    /// 正在查詢即時數量
    var isLoading = false
    /// 第一次使用：正在下載全部站點位置
    var isPreparingStations = false
    var error: String?
    var lastUpdated: Date?
    /// 地圖目前（停下來時）的中心
    private(set) var center: GeoPoint?
    /// 上一次實際去查詢的時間（成功或失敗都算，避免失敗時一直重試）
    private(set) var lastAttempt: Date?
    /// 上一次查詢的地圖中心
    @ObservationIgnored private(set) var lastFetchCenter: GeoPoint?
    /// 畫面上看得到的範圍（半徑，公尺）
    private(set) var viewRadius = BikeModel.fetchRadius
    // 以下只給 model 自己用，畫面不讀：不納入觀察，地圖移動時每一格畫面都會改到也不會讓 SwiftUI 重算
    @ObservationIgnored private var settledRegion: MKCoordinateRegion?
    @ObservationIgnored private var isMoving = false
    @ObservationIgnored private var allStations: [BikeStation] = []
    /// 站點位置還有幾份沒下載成功（每分鐘自動更新時再補）
    @ObservationIgnored private var missingStationParts = 0
    /// 這次開著頁面時查到的即時數量（站點 id → 數量與查詢時間）
    @ObservationIgnored private var live: [String: (availability: BikeAvailability, fetchedAt: Date)] = [:]
    /// 各站上一次查到的數量（存在手機）：還沒查到或查詢失敗時先顯示這些
    @ObservationIgnored private var history = BikeHistory.load()
    /// 地圖停下來後才送出的查詢（TDX 等 5 秒；開放資料馬上送）
    @ObservationIgnored private var pendingFetch: Task<Void, Never>?

    /// 每隔多久重新查詢目前地圖中心附近的即時數量
    static let refreshInterval: TimeInterval = 60
    /// 即時數量查地圖中心方圓多少公尺
    static let fetchRadius: Double = 1_000
    /// 地圖停下來多久之後才查詢
    static let settleDelay: TimeInterval = 5
    /// 地圖中心移動不到這個距離、又剛查過，就不重新查
    static let refetchDistance: Double = 150
    /// 地圖上最多顯示幾站（縮小時只顯示離中心最近的這些）
    static let maxVisible = 150
    /// 地圖縮小到畫面半徑超過這個距離（公尺）時，站點改用小圓點、不標數量，避免擠在一起
    /// （畫面裡的站超過 `maxVisible` 時也會改用小圓點，這樣整個畫面都看得到站點，不會只有中間一塊）
    static let compactRadius: Double = 2_500
    /// 小圓點的間隔：畫面半徑切成幾格（越小越稀疏）；直式手機畫面約 8 × 16 格，每格最多一點
    static let dotGridDivisions: Double = 9
    /// 小圓點模式最多顯示幾站（格子本身就限制了點數，這只是保險）
    static let maxVisibleCompact = 400

    /// 現在是不是小圓點模式
    private(set) var isCompact = false
    /// 導航中地圖一直跟著使用者移動：站點最多每秒更新一次、即時數量照「移動 150 公尺或滿一分鐘」的規則查
    @ObservationIgnored var isNavigating = false
    @ObservationIgnored private var lastSettled = Date.distantPast
    /// 畫面上的站點即時數量是不是查免費開放資料（是的話不必等 5 秒、整個畫面一起查）
    @ObservationIgnored private(set) var usesFreeSource = !TDXCredentialsStore.hasCredentials
    /// 這次查到的數量多久內算「最新」（超過就當成上一次的資料）
    static let liveMaxAge: TimeInterval = 5 * 60
    /// 除錯用：記錄什麼時候查了即時數量（Console.app 篩選 subsystem 即可看到）
    static let log = Logger(subsystem: "com.louishsueh.TaiwanTransit", category: "YouBike")

    /// 距離下一次自動更新還有幾秒（地圖移動或手動重新整理後，從那次重新計算）
    nonisolated static func secondsUntilRefresh(lastAttempt: Date?, now: Date) -> TimeInterval {
        guard let lastAttempt else { return refreshInterval }
        return max(1, lastAttempt.addingTimeInterval(refreshInterval).timeIntervalSince(now))
    }

    /// 要不要重新查即時數量：一分鐘內查過、而且地圖中心沒移動超過 150 公尺就不查
    nonisolated static func needsFetch(center: GeoPoint, lastFetchCenter: GeoPoint?, lastAttempt: Date?, now: Date) -> Bool {
        guard let lastFetchCenter, let lastAttempt else { return true }
        return center.distance(to: lastFetchCenter) >= refetchDistance
            || now.timeIntervalSince(lastAttempt) >= refreshInterval
    }

    /// 畫面上的站點能不能全用免費開放資料查即時數量：沒有 TDX 金鑰（本來就只用開放資料），
    /// 或畫面上的站點全是縣市開放資料的站（雙北、桃園、臺中、高雄，代碼 `ybk-`）；有其他縣市的站（交界處）就照 TDX 的規則
    nonisolated static func isFreeSource(inView: [BikeStation], hasTDXKey: Bool) -> Bool {
        guard hasTDXKey else { return true }
        return !inView.isEmpty && inView.allSatisfy { BikeProviders.isOpenData(stationID: $0.id) }
    }

    /// 這次查即時數量的範圍：開放資料查整個畫面（至少 1 公里）；TDX 只查中心 1 公里
    nonisolated static func queryRadius(viewRadius: Double, free: Bool) -> Double {
        free ? max(viewRadius, fetchRadius) : fetchRadius
    }

    /// 兩次回報的地圖範圍是不是同一個（同一個位置重複回報不算移動）
    nonisolated static func isSameRegion(_ a: MKCoordinateRegion, _ b: MKCoordinateRegion) -> Bool {
        abs(a.center.latitude - b.center.latitude) < 1e-6
            && abs(a.center.longitude - b.center.longitude) < 1e-6
            && abs(a.span.latitudeDelta - b.span.latitudeDelta) <= a.span.latitudeDelta * 0.001
    }

    /// 小圓點的格子大小（公尺）：跟著畫面縮放，但只取 √2 倍數的固定級距，
    /// 稍微縮放或平移時格子不變，小點不會一直跳來跳去
    nonisolated static func dotCellMeters(viewRadius: Double) -> Double {
        let base = max(viewRadius / dotGridDivisions, 1)
        return pow(2, (log2(base) * 2).rounded() / 2)
    }

    /// 小圓點模式：把整個畫面切成格子（格子固定在經緯度上），每格只留最靠近格子中心的一站。
    /// 點不會疊在一起、整個畫面分布平均，而且不是先挑離中心最近的站，所以畫面邊緣也有點。
    nonisolated static func thinned(_ stations: [BikeStation], cellMeters: Double, limit: Int) -> [BikeStation] {
        guard cellMeters > 0 else { return Array(stations.prefix(limit)) }
        struct Cell: Hashable { let row: Int; let col: Int }
        var best: [Cell: (index: Int, offset: Double)] = [:]
        for (i, s) in stations.enumerated() {
            let y = s.location.lat * 110_540 / cellMeters
            // 經度用固定緯度（臺灣中部）換算，格子才不會因為站點緯度不同而歪掉
            let x = s.location.lon * 111_320 * cos(23.7 * .pi / 180) / cellMeters
            let cell = Cell(row: Int(y.rounded(.down)), col: Int(x.rounded(.down)))
            let dy = y - y.rounded(.down) - 0.5, dx = x - x.rounded(.down) - 0.5
            let offset = dx * dx + dy * dy
            if let current = best[cell], current.offset <= offset { continue }
            best[cell] = (i, offset)
        }
        // 維持原本的順序（離地圖中心由近到遠）
        let kept = best.values.map(\.index).sorted()
        return kept.prefix(limit).map { stations[$0] }
    }

    /// 地圖範圍的半徑（中心到角落，公尺）
    nonisolated static func visibleRadius(of region: MKCoordinateRegion) -> Double {
        let corner = GeoPoint(lat: region.center.latitude + region.span.latitudeDelta / 2,
                              lon: region.center.longitude + region.span.longitudeDelta / 2)
        return max(GeoPoint(region.center).distance(to: corner), 300)
    }

    // MARK: 頁面

    /// 打開這頁：讀手機裡的全部站點（第一次會下載），顯示附近站點，並查一次附近的即時數量
    func start(at point: GeoPoint) async {
        if center == nil { center = point }
        await loadStations()
        updateVisible()
        await fetchAvailability(force: false)
    }

    /// 搜尋地點後跳過去：馬上用手機裡的站點更新畫面，並立刻查那附近的即時數量（使用者主動跳轉，不必等 5 秒）
    func jump(to point: GeoPoint) async {
        pendingFetch?.cancel()
        pendingFetch = nil
        center = point
        updateVisible()
        await fetchAvailability(force: false)
    }

    /// 離開 App 再回來：先套用背景更新存下來的數量，再馬上查最新的
    func returnToForeground() async {
        history.merge(BikeHistory.load())
        updateVisible()
        await fetchAvailability(force: false)
    }

    /// 離開這頁：還沒送出的查詢就不送了
    func stop() {
        pendingFetch?.cancel()
        pendingFetch = nil
    }

    private func loadStations() async {
        isPreparingStations = allStations.isEmpty
        defer { isPreparingStations = false }
        let result = await BikeStationIndex.shared.stations(from: BikeProviders.default)
        allStations = result.stations
        missingStationParts = result.missingParts
        if result.stations.isEmpty, let e = result.error, !e.isCancellation {
            error = e.userMessage
        }
    }

    // MARK: 地圖

    /// 地圖移動、縮放中：只取消還沒送出的查詢，不查網路
    func cameraChanging(_ region: MKCoordinateRegion) {
        if let settled = settledRegion, Self.isSameRegion(settled, region) { return }
        isMoving = true
        pendingFetch?.cancel()
        pendingFetch = nil
    }

    /// 地圖停下來：馬上用手機裡的站點更新畫面；開放資料馬上查整個畫面的即時數量，TDX 停 5 秒後才查地圖中心附近
    func cameraSettled(_ region: MKCoordinateRegion) {
        if isNavigating {
            guard Date().timeIntervalSince(lastSettled) >= 1 else { return }
            lastSettled = Date()
        }
        settledRegion = region
        isMoving = false
        center = GeoPoint(region.center)
        viewRadius = Self.visibleRadius(of: region)
        updateVisible()
        pendingFetch?.cancel()
        if usesFreeSource {
            Self.log.debug("地圖停下來：開放資料，馬上查畫面上的即時數量")
            pendingFetch = Task { [weak self] in
                guard !Task.isCancelled, let self else { return }
                self.pendingFetch = nil
                await self.fetchAvailability(force: true)
            }
            return
        }
        Self.log.debug("地圖停下來：\(Int(Self.settleDelay), privacy: .public) 秒後再查即時數量")
        pendingFetch = Task { [weak self] in
            try? await Task.sleep(nanoseconds: UInt64(Self.settleDelay * 1_000_000_000))
            guard !Task.isCancelled, let self else { return }
            self.pendingFetch = nil
            await self.fetchAvailability(force: false)
        }
    }

    // MARK: 即時數量

    /// 查即時數量：開放資料查整個畫面，TDX 查地圖中心方圓 1 公里
    func fetchAvailability(force: Bool) async {
        guard let center else { return }
        let free = usesFreeSource
        // TDX：小圓點模式不標數量，也就不查即時數量（避免縮小地圖時一直打 TDX，流量爆掉）；放大回來停下後才查。
        // 開放資料不佔 TDX 流量，小圓點模式也查，顏色跟著即時數量
        guard free || !isCompact else {
            Self.log.debug("小圓點模式：不查即時數量")
            return
        }
        guard (force || free) && !isNavigating || Self.needsFetch(center: center, lastFetchCenter: lastFetchCenter,
                                                                  lastAttempt: lastAttempt, now: Date()) else { return }
        lastFetchCenter = center
        lastAttempt = Date()
        let radius = Self.queryRadius(viewRadius: viewRadius, free: free)
        Self.log.debug("查詢即時數量（\(free ? "開放資料" : "TDX", privacy: .public)）：中心 \(center.lat, privacy: .public), \(center.lon, privacy: .public) 方圓 \(Int(radius), privacy: .public) 公尺")
        isLoading = true
        defer { isLoading = false }
        do {
            let fresh = free
                ? try await OpenDataYouBike.availability(around: center, radius: radius)
                : try await BikeProviders.default.availability(around: center, radius: radius)
            let now = Date()
            for (id, a) in fresh { live[id] = (a, now) }
            history.record(allStations.compactMap { s in fresh[s.id].map { s.applying($0) } }, at: now)
            // 寫檔不佔主執行緒
            let snapshot = history
            Task.detached(priority: .utility) { snapshot.save() }
            error = nil
            lastUpdated = now
        } catch where !error.isCancellation {
            self.error = error.userMessage
        } catch {}
        updateVisible()
    }

    /// 畫面上的站點：手機裡的站點位置＋這次查到的數量；還沒查到的用上一次的數量
    private func updateVisible() {
        guard let center else { return }
        let now = Date()
        // 畫面裡的全部站（半徑算到畫面角落，整個畫面都涵蓋）
        let inView = BikeStationIndex.stations(allStations, near: center, radius: viewRadius, limit: .max)
        usesFreeSource = Self.isFreeSource(inView: inView, hasTDXKey: TDXCredentialsStore.hasCredentials)
        let withLive = inView.map { s -> BikeStation in
            guard let l = live[s.id], now.timeIntervalSince(l.fetchedAt) < Self.liveMaxAge else { return s }
            return s.applying(l.availability)
        }
        // 暫停營運的站點不顯示在地圖上（先濾掉再抽稀，小圓點才不會因此空一格）
        let operating = history.apply(to: withLive, now: now).filter(\.isActive)
        // 縮小到一定程度、或站多到標數量會只剩中間一塊時，改用小圓點
        let compact = viewRadius > Self.compactRadius || operating.count > Self.maxVisible
        if compact != isCompact { isCompact = compact }
        let visible = compact
            ? Self.thinned(operating, cellMeters: Self.dotCellMeters(viewRadius: viewRadius), limit: Self.maxVisibleCompact)
            : operating
        // 沒有變就不要通知畫面（地圖不用重新比對）
        if visible != stations { stations = visible }
    }

    /// 停在這頁時每分鐘重新查詢一次（離開頁面時自動停止）。地圖正在移動、或等著查詢時不搶先查。
    func runAutoRefresh() async {
        while !Task.isCancelled {
            let wait = Self.secondsUntilRefresh(lastAttempt: lastAttempt, now: Date())
            try? await Task.sleep(nanoseconds: UInt64(wait * 1_000_000_000))
            if Task.isCancelled { return }
            // 等待期間地圖移動過（已經重新查過）就等下一輪
            if Self.secondsUntilRefresh(lastAttempt: lastAttempt, now: Date()) > 1 { continue }
            if isMoving || pendingFetch != nil { continue }
            // TDX 小圓點模式不查即時數量：等一輪再看（不要每秒空轉）
            if isCompact && !usesFreeSource {
                try? await Task.sleep(nanoseconds: UInt64(Self.refreshInterval * 1_000_000_000))
                continue
            }
            // 上次有幾份站點位置沒下載成功：補下載（只下載缺的）
            if missingStationParts > 0 {
                await loadStations()
                updateVisible()
            }
            await fetchAvailability(force: true)
        }
    }
}

/// YouBike 地圖的底圖模式。MapKit 沒有開放 Apple 地圖的「大眾運輸」圖層，
/// 所以「大眾運輸」模式用淡色底圖，再疊上內建的臺鐵＋捷運路線、車站圓點與站名（樣式同臺鐵、捷運地圖）。
enum BikeMapMode: String, CaseIterable, Identifiable {
    case transit, standard, satellite
    var id: String { rawValue }

    var title: String {
        switch self {
        case .transit: return "大眾運輸"
        case .standard: return "標準"
        case .satellite: return "衛星"
        }
    }

    var icon: String {
        switch self {
        case .transit: return "tram.fill"
        case .standard: return "map"
        case .satellite: return "globe.asia.australia.fill"
        }
    }

    /// 要不要畫捷運、臺鐵路線
    var showsRailLines: Bool { self != .standard }
}

/// 大眾運輸模式的車站：臺鐵（深藍外框，主要車站較大）＋捷運（路線色外框，轉乘站黑框較大），樣式同臺鐵、捷運地圖。
struct TransitStationMark: Identifiable {
    let id: String
    let name: String
    let point: GeoPoint
    let ring: Color
    let size: CGFloat
    let ringWidth: CGFloat
    /// 同名車站只在第一個點顯示站名
    let showsName: Bool
    /// 對應站體出口資料的鍵（`StationExits.key`：捷運「路網 ID|站名」、臺鐵「TRA|站名」、高鐵「THSR|站名」）；
    /// 放大地圖時用這個鍵查找出口（見 `StationExitLayer`）
    var exitKey: String? = nil
    /// 捷運車站：帶圓角的編號牌（用標註畫，見 `MetroBadgeController`）；臺鐵、高鐵、林鐵為 nil，照樣畫圓點
    var badge: MetroBadgeContent? = nil
    /// 捷運車站屬於哪個路網（臺北、臺中、高雄…）
    var metroSystem: String? = nil
    /// 編號牌或圓點目前在畫面上的高度（縮小時會變小；站名要放在它下面）；nil 時就是 `size`
    var badgeHeight: CGFloat? = nil
    /// 大眾運輸地圖縮小時留不留這一站、站名重疊時誰優先（見 `StationTier`）
    var tier: StationTier = .regular
    var priority: Double = 0
    /// 在哪個比例尺換級；nil 時不分級（日本、韓國、中國的車站）
    var limits: StationTierLimits? = nil

    /// 臺鐵＋捷運
    static let all: [TransitStationMark] = tra + metro

    static let tra: [TransitStationMark] = {
        var result: [TransitStationMark] = []
        if let tra = TRANetwork.shared {
            for st in tra.stations {
                result.append(TransitStationMark(id: "tra-\(st.id)", name: st.name,
                                                 point: TRANetwork.sharedDisplayPoints[st.id] ?? st.location,
                                                 ring: Color(hex: "#1F3A68"), size: st.major ? 13 : 10,
                                                 ringWidth: st.major ? 3 : 2, showsName: true,
                                                 exitKey: StationExits.key(system: "TRA", name: st.name),
                                                 tier: st.tier, priority: st.priority, limits: .tra))
            }
        }
        return result
    }()

    /// 捷運（含輕軌、機捷）；公車路線地圖只畫這一組
    static let metro: [TransitStationMark] = {
        var result: [TransitStationMark] = []
        for system in MetroNetwork.loadBundled()?.systems ?? [] {
            for dot in MetroMapLayout(system: system, singleInterchangeDot: true).dots {
                let stationName = system.station(dot.id)?.name ?? dot.name
                result.append(TransitStationMark(id: "metro-\(system.id)-\(dot.id)", name: dot.name, point: dot.point,
                                                 ring: Color(uiColor: MetroMapStyle.ring(of: dot)),
                                                 size: MetroMapStyle.size(of: dot), ringWidth: MetroMapStyle.ringWidth(of: dot),
                                                 showsName: dot.isPrimary,
                                                 exitKey: StationExitData.metroKey(stationIDs: dot.stationIDs, name: stationName, system: system.id),
                                                 badge: MetroBadgeContent(dot: dot, system: system),
                                                 metroSystem: system.id,
                                                 tier: MetroRidership.shared.tier(of: dot),
                                                 priority: MetroRidership.shared.priority(of: dot), limits: .metro))
            }
        }
        // 轉乘站優先放有字的編號牌
        return result.filter { $0.badge?.isInterchange == true } + result.filter { $0.badge?.isInterchange != true }
    }()

    /// 高鐵車站（橘色外框；只有大眾運輸地圖畫高鐵）。站名加「高鐵」，跟同名的臺鐵站分開
    static let hsr: [TransitStationMark] = THSRNetwork.shared.stations.map { st in
        TransitStationMark(id: "hsr-\(st.id)", name: "高鐵" + st.name, point: st.location,
                           ring: THSRNetwork.color, size: 13, ringWidth: 3, showsName: true,
                           exitKey: StationExits.key(system: "THSR", name: st.name),
                           tier: st.tier, priority: st.priority, limits: .hsr)
    }

    /// 阿里山林業鐵路車站（紅色外框；只有大眾運輸地圖畫林鐵）。嘉義站與臺鐵共站，沿用臺鐵的圓點與站名
    static let alishan: [TransitStationMark] = AlishanNetwork.shared.stations
        .filter { !AlishanNetwork.sharedWithTRA.contains($0.name) }
        .map { st in
            TransitStationMark(id: "afr-\(st.name)", name: st.name, point: st.location,
                               ring: AlishanNetwork.color, size: st.major ? 13 : 10,
                               ringWidth: st.major ? 3 : 2, showsName: true,
                               tier: st.major ? .important : .regular, priority: st.major ? 1 : 0, limits: .alishan)
        }

    /// 轉乘站、主要車站（圓點較大）：站名優先顯示
    var isKey: Bool { size >= 13 }

    /// 站名上方的圓點（或編號牌）有多高
    var markerHeight: CGFloat { badgeHeight ?? size }

    var nameCandidate: StationNameLayout.Candidate {
        StationNameLayout.Candidate(id: id, name: name, point: point, dotSize: markerHeight, isKey: isKey)
    }

    /// 有分級的車站（大眾運輸地圖）：重疊時依分級、等級、進出站人數決定留哪一個站名
    var tieredNameCandidate: StationNameLayout.Candidate {
        guard limits != nil else { return nameCandidate }
        return StationNameLayout.Candidate(id: id, name: name, point: point, dotSize: markerHeight,
                                           isKey: tier >= .important, priority: priority)
    }

    var badgeItem: MetroBadgeController.Item? {
        badge.map {
            MetroBadgeController.Item(id: id, name: name, point: point, content: $0, system: metroSystem ?? "",
                                      tier: tier, priority: priority)
        }
    }
}

/// 公共自行車：地圖上每個站點上方標示可借車輛、下方標示可還空位（每分鐘自動更新）；點站點以浮動卡片顯示詳情。
struct BikeView: View {
    /// 作為最下方「YouBike」分頁的根畫面（不顯示返回、保留分頁列）
    var isRoot = false
    @Environment(LocationManager.self) private var location
    @Environment(AppSettings.self) private var settings
    @Environment(BikeNavigator.self) private var navigator
    @Environment(\.theme) private var theme
    @Environment(\.dismiss) private var dismiss

    @State private var model = BikeModel()
    /// 要地圖移到哪裡（一開始在臺北車站附近，取得定位後移到使用者位置）
    @State private var cameraRequest: BikeCameraRequest?
    @State private var focused: BikeStation?
    /// 站點卡片的高度（定位鈕要移到卡片上方）
    @State private var cardHeight: CGFloat = 0
    /// 已經把地圖移到使用者位置（只在第一次打開時做；之後維持使用者自己移動的位置）
    @State private var centeredOnUser = false
    /// 搜尋到的地點（地圖上插紅色標記）
    @State private var searchedPlace: PlaceResult?
    /// 導航卡片的高度
    @State private var tripHeight: CGFloat = 0
    /// 上方導航指示的高度（指北針要移到它下面）
    @State private var bannerHeight: CGFloat = 0
    /// 導航中按了「全程」：地圖顯示整條路線，不跟著使用者
    @State private var showsWholeTrip = false
    /// 長按地圖選的目的地：規劃好後把整段路放進畫面
    @State private var fitsTripWhenReady = false
    /// 長按後查地名（再長按別處就取消）
    @State private var pinLookup: Task<Void, Never>?
    /// 地圖模式（預設「大眾運輸」，記住上次選的）
    @AppStorage("bike.mapMode") private var mapModeRaw = BikeMapMode.transit.rawValue
    private var mapMode: BikeMapMode { BikeMapMode(rawValue: mapModeRaw) ?? .transit }

    /// 浮動卡片顯示最新一次載入的資料（地圖移動後會重抓）
    private var focusedStation: BikeStation? {
        guard let focused else { return nil }
        return model.stations.first { $0.id == focused.id } ?? focused
    }

    var body: some View {
        let navigation = BikeMapNavigation(navigator)
        ZStack(alignment: .top) {
            // 地圖用 UIKit MKMapView（見 BikeMapView）：路線、車站圓點、YouBike 小圓點都合成少數幾個圖層，移動、縮放才順
            // 移動、縮放中不查網路；停下來時先用手機裡的站點更新畫面，開放資料馬上查整個畫面、TDX 停 5 秒後才查附近 1 公里的即時數量
            BikeMapView(mode: mapMode,
                        stations: navigation?.visible(model.stations) ?? model.stations,
                        // 導航中沒有小圓點，只剩要去的站
                        isCompact: model.isCompact && !navigator.isNavigating,
                        focusedID: focused?.id,
                        searchedPlace: navigator.destinationStation == nil ? navigator.destination ?? searchedPlace : nil,
                        cameraRequest: cameraRequest,
                        navigation: navigation,
                        tint: UIColor(theme.accent),
                        location: location,
                        cardHeight: focused != nil ? cardHeight : (navigator.phase == .idle ? 0 : tripHeight),
                        bannerHeight: navigator.isNavigating ? bannerHeight : 0,
                        onCameraChanging: { model.cameraChanging($0) },
                        onCameraSettled: { model.cameraSettled($0) },
                        onSelect: { focus($0) },
                        onTapBackground: { if focused != nil { closeCard() } },
                        onLongPress: navigator.isNavigating ? nil : { dropPin(at: $0) })
                .ignoresSafeArea()

            if navigator.isNavigating {
                BikeGuidanceBanner(navigator: navigator)
                    .padding(.horizontal, 12)
                    .padding(.top, 6)
                    .reportsHeight(to: $bannerHeight)
            } else {
                header
            }

            // 抽屜拿掉後，載入失敗或附近沒有站點時以浮動提示告知
            if focused == nil, navigator.phase == .idle {
                if model.isPreparingStations {
                    floatingNote {
                        HStack(spacing: 10) {
                            ProgressView()
                            Text("第一次使用：正在下載全部站點位置，之後移動地圖就不必再上網查站點。")
                                .foregroundStyle(.secondary)
                        }
                    }
                } else if let error = model.error, model.stations.isEmpty {
                    floatingNote {
                        HStack(spacing: 10) {
                            Label(error, systemImage: "exclamationmark.triangle")
                                .foregroundStyle(.secondary)
                            Spacer(minLength: 0)
                            Button("重試", action: refresh)
                                .font(.footnote.weight(.semibold))
                                .tint(theme.accent)
                        }
                    }
                } else if model.stations.isEmpty, !model.isLoading, model.lastAttempt != nil {
                    floatingNote {
                        VStack(alignment: .leading, spacing: 4) {
                            Label("附近沒有公共自行車站", systemImage: "bicycle")
                            if !settings.tdxConfigured {
                                Text("免金鑰模式只涵蓋臺北市 YouBike；設定 TDX 金鑰可查詢全台。")
                                    .font(.caption)
                                    .foregroundStyle(.secondary)
                            }
                        }
                    }
                }
            }

            // 站點詳情：浮在地圖上（分頁列上方）
            if let station = focusedStation {
                VStack {
                    Spacer()
                    BikeStationCard(station: station,
                                    distance: location.location.map { $0.distance(to: station.location) },
                                    onWalk: navigator.isNavigating ? nil : { walk(to: station) },
                                    onClose: closeCard)
                        .padding(.horizontal, 12)
                        .padding(.bottom, 10)
                        .reportsHeight(to: $cardHeight)
                }
                .transition(.move(edge: .bottom).combined(with: .opacity))
                .zIndex(1)
            } else if navigator.phase != .idle {
                VStack {
                    Spacer()
                    tripCard
                        .padding(.horizontal, 12)
                        .padding(.bottom, 10)
                        .reportsHeight(to: $tripHeight)
                }
                .transition(.move(edge: .bottom).combined(with: .opacity))
            }
        }
        .toolbar(.hidden, for: .navigationBar)
        .onAppear {
            model.isNavigating = navigator.isNavigating
            if navigator.isNavigating { follow() }
            centerOnUserOnce()
        }
        .onChange(of: navigator.isNavigating) { _, navigating in
            model.isNavigating = navigating
            showsWholeTrip = false
            if navigating { follow() }
        }
        .onChange(of: navigator.phase) { _, phase in
            if phase == .preview, navigator.destinationStation != nil || fitsTripWhenReady { showWholeTrip() }
            if phase != .planning { fitsTripWhenReady = false }
        }
        .onChange(of: location.location) { _, _ in centerOnUserOnce() }
        .task {
            await model.start(at: location.effectiveLocation)
            await model.runAutoRefresh()
        }
        .onReturnToForeground { Task { await model.returnToForeground() } }
        .onDisappear { model.stop() }
    }

    /// 上方的搜尋框與按鈕（導航中改成顯示指示）
    private var header: some View {
        VStack(spacing: 8) {
            HStack(alignment: .top) {
                if isRoot {
                    Color.clear.frame(width: 40, height: 40)
                } else {
                    CircleIconButton(systemName: "chevron.left") { dismiss() }
                        .accessibilityLabel("返回")
                }
                // 地點搜尋：輸入地名、捷運站、店家、景點，選了就跳到那附近
                PlaceSearchField(near: model.center ?? location.effectiveLocation,
                                 onSelect: jump(to:),
                                 onClear: {
                                     searchedPlace = nil
                                     navigator.stop()
                                 })
                // 地圖模式：大眾運輸（預設）／標準／衛星
                Menu {
                    Picker("地圖模式", selection: $mapModeRaw) {
                        ForEach(BikeMapMode.allCases) { mode in
                            Label(mode.title, systemImage: mode.icon).tag(mode.rawValue)
                        }
                    }
                } label: {
                    Image(systemName: mapMode.icon)
                        .font(.system(size: 16, weight: .semibold))
                        .foregroundStyle(.white)
                        .frame(width: 40, height: 40)
                        .background(Circle().fill(Color.black.opacity(0.45)))
                }
                .accessibilityLabel("地圖模式：\(mapMode.title)")
                .accessibilityIdentifier("bike.mapMode")
                Button(action: refresh) {
                    ZStack {
                        if model.isLoading {
                            ProgressView().tint(.white)
                        } else {
                            Image(systemName: "arrow.clockwise")
                                .font(.system(size: 17, weight: .semibold))
                                .foregroundStyle(.white)
                        }
                    }
                    .frame(width: 40, height: 40)
                    .background(Circle().fill(Color.black.opacity(0.45)))
                }
                .buttonStyle(.plain)
                .disabled(model.isLoading)
                .accessibilityLabel("重新整理")
                .accessibilityIdentifier("bike.refresh")
            }
        }
        .padding(.horizontal, 14)
        .padding(.top, 6)
    }

    /// 規劃中、預覽、導航中、已抵達的卡片
    @ViewBuilder
    private var tripCard: some View {
        switch navigator.phase {
        case .navigating:
            BikeGuidanceCard(navigator: navigator, isOverview: showsWholeTrip, onToggleOverview: {
                showsWholeTrip.toggle()
                if showsWholeTrip { showWholeTrip() } else { follow() }
            }, onEnd: endTrip)
        case .arrived:
            BikeArrivedCard(name: navigator.destination?.name ?? "", onDone: endTrip)
        default:
            BikeTripCard(navigator: navigator,
                         onStart: { navigator.start(using: location) },
                         onOverview: showWholeTrip,
                         onRetry: { navigator.retry(from: location.location) },
                         onClose: { navigator.stop() })
        }
    }

    private func showWholeTrip() {
        guard let rect = BikeMapNavigation(navigator)?.rect else { return }
        cameraRequest = BikeCameraRequest(.fit(rect))
    }

    /// 地圖跟著使用者移動、依朝向轉動
    private func follow() {
        centeredOnUser = true
        showsWholeTrip = false
        cameraRequest = BikeCameraRequest(.follow(near: location.effectiveLocation))
    }

    private func endTrip() {
        navigator.stop()
        searchedPlace = nil
    }

    /// 長按地圖：先插上標記，查到地名後規劃從目前位置到那裡的路線（導航中不接受長按）
    private func dropPin(at point: GeoPoint) {
        guard !navigator.isNavigating else { return }
        if focused != nil { closeCard() }
        pinLookup?.cancel()
        let pin = PlaceResult(name: MapPointName.placeholder, address: "", location: point)
        searchedPlace = pin
        navigator.stop()
        pinLookup = Task {
            let named = await MapPointName.lookup(point)
            guard !Task.isCancelled, searchedPlace?.id == pin.id, !navigator.isNavigating else { return }
            let place = named.map { PlaceResult(name: $0.name, address: $0.address, location: point) } ?? pin
            searchedPlace = place
            fitsTripWhenReady = true
            navigator.select(place, from: location.location)
        }
    }

    /// 打開時用 App 已經取得的位置定位地圖（不必等地圖自己定位）
    private func centerOnUserOnce() {
        guard !centeredOnUser, let p = location.location else { return }
        centeredOnUser = true
        cameraRequest = BikeCameraRequest(region: MKCoordinateRegion(center: p.coordinate, latitudinalMeters: 1400, longitudinalMeters: 1400),
                                          animated: false)
    }

    /// 選了搜尋結果：地圖移到那個地點附近（約 1 公里範圍），插上標記，查那附近的即時數量，並規劃騎 YouBike 過去的路線
    private func jump(to place: PlaceResult) {
        pinLookup?.cancel()
        fitsTripWhenReady = false
        searchedPlace = place
        focused = nil
        cameraRequest = BikeCameraRequest(region: MKCoordinateRegion(center: place.location.coordinate,
                                                                     latitudinalMeters: 1200, longitudinalMeters: 1200),
                                          animated: true)
        Task { await model.jump(to: place.location) }
        navigator.select(place, from: location.location)
    }

    /// 點站點：只顯示詳情卡片，地圖維持原本的位置與縮放
    private func focus(_ s: BikeStation) {
        withAnimation(.spring(response: 0.28, dampingFraction: 0.88)) { focused = s }
    }

    /// 站點卡片的「步行前往」：規劃步行路線，規劃好後把整段路放進畫面
    private func walk(to station: BikeStation) {
        closeCard()
        navigator.walk(to: station, from: location.location)
    }

    /// 重新整理：馬上查地圖中心附近的即時數量
    private func refresh() {
        Task { await model.fetchAvailability(force: true) }
    }

    /// 浮在地圖下方（分頁列上方）的提示。
    private func floatingNote<Content: View>(@ViewBuilder _ content: () -> Content) -> some View {
        VStack {
            Spacer()
            content()
                .font(.footnote)
                .padding(14)
                .frame(maxWidth: .infinity, alignment: .leading)
                .background(RoundedRectangle(cornerRadius: 16, style: .continuous).fill(.regularMaterial))
                .shadow(color: .black.opacity(0.12), radius: 10, y: 3)
                .padding(.horizontal, 12)
                .padding(.bottom, 10)
        }
        .transition(.opacity)
    }

    private func closeCard() {
        withAnimation(.spring(response: 0.35, dampingFraction: 0.86)) { focused = nil }
    }
}

/// 長按地圖選的點：用 Apple 地圖反查地名（查不到就用「地圖上的位置」）
enum MapPointName {
    static let placeholder = "地圖上的位置"
    /// 最多等這麼久，查不到就用預設名稱，不讓使用者一直等
    static let timeout: TimeInterval = 2

    static func lookup(_ point: GeoPoint) async -> (name: String, address: String)? {
        await withTaskGroup(of: (name: String, address: String)?.self) { group in
            group.addTask { await reverseGeocode(point) }
            group.addTask {
                try? await Task.sleep(nanoseconds: UInt64(timeout * 1_000_000_000))
                return nil
            }
            let first = await group.next() ?? nil
            group.cancelAll()
            return first
        }
    }

    private static func reverseGeocode(_ point: GeoPoint) async -> (name: String, address: String)? {
        let location = CLLocation(latitude: point.lat, longitude: point.lon)
        let locale = Locale(identifier: "zh_Hant_TW")
        if #available(iOS 26.0, *) {
            guard let request = MKReverseGeocodingRequest(location: location) else { return nil }
            request.preferredLocale = locale
            guard let item = try? await request.mapItems.first else { return nil }
            let address = item.address?.shortAddress ?? item.address?.fullAddress ?? ""
            return label(name: item.name, address: address)
        }
        guard let mark = try? await CLGeocoder().reverseGeocodeLocation(location, preferredLocale: locale).first else { return nil }
        let street = [mark.thoroughfare, mark.subThoroughfare].compactMap { $0 }.joined()
        let address = [mark.locality, mark.subLocality, street].compactMap { $0 }.filter { !$0.isEmpty }.joined()
        return label(name: mark.name, address: address)
    }

    private static func label(name: String?, address: String) -> (name: String, address: String)? {
        let name = name?.trimmingCharacters(in: .whitespaces) ?? ""
        if !name.isEmpty { return (name, address) }
        return address.isEmpty ? nil : (address, address)
    }
}

/// 點地圖上的站點時，浮在地圖上的站點詳情卡片。
struct BikeStationCard: View {
    let station: BikeStation
    /// 與目前位置的距離（未取得定位時不顯示）
    let distance: Double?
    /// 「步行前往」；已經在導航時是 nil（不顯示按鈕）
    let onWalk: (() -> Void)?
    let onClose: () -> Void
    @Environment(\.theme) private var theme

    private var bikeBreakdown: String? {
        guard let g = station.generalBikes, let e = station.electricBikes else { return nil }
        return "一般 \(g)・電輔 \(e)"
    }

    var body: some View {
        VStack(alignment: .leading, spacing: 12) {
            HStack(alignment: .top, spacing: 10) {
                VStack(alignment: .leading, spacing: 4) {
                    Text(station.name)
                        .font(.headline)
                        .lineLimit(2)
                        .fixedSize(horizontal: false, vertical: true)
                    HStack(spacing: 6) {
                        Text(station.systemName)
                        if let distance { Text("・\(Fmt.distance(distance))") }
                        if !station.isActive {
                            Text("暫停營運").fontWeight(.semibold).foregroundStyle(Color.etaRed)
                        }
                    }
                    .font(.caption)
                    .foregroundStyle(.secondary)
                }
                Spacer(minLength: 0)
                Button(action: onClose) {
                    Image(systemName: "xmark")
                        .font(.system(size: 13, weight: .bold))
                        .foregroundStyle(.secondary)
                        .frame(width: 30, height: 30)
                        .background(Circle().fill(Color(uiColor: .tertiarySystemFill)))
                }
                .buttonStyle(.plain)
                .accessibilityLabel("關閉")
                .accessibilityIdentifier("bike.card.close")
            }

            HStack(spacing: 10) {
                stat(label: "可借車輛", value: station.isAvailabilityKnown ? "\(station.availableBikes)" : "—",
                     detail: station.isAvailabilityKnown ? bikeBreakdown : nil,
                     color: station.isAvailabilityKnown ? BikeMarker.color(count: station.availableBikes, active: station.isActive) : .secondary)
                stat(label: "可還空位", value: station.isAvailabilityKnown ? "\(station.emptyDocks)" : "—",
                     detail: station.capacity.map { "共 \($0) 位" },
                     color: station.isAvailabilityKnown && station.emptyDocks == 0 ? .etaRed : (station.isAvailabilityKnown ? .primary : .secondary))
            }
            .fixedSize(horizontal: false, vertical: true)

            if !station.address.isEmpty {
                Label(station.address, systemImage: "mappin.and.ellipse")
                    .font(.footnote)
                    .foregroundStyle(.secondary)
                    .lineLimit(2)
            }

            HStack {
                if !station.isAvailabilityKnown {
                    Text("數量暫時查不到").font(.caption).foregroundStyle(.orange)
                } else if let t = station.updatedAt {
                    Text("資料時間 \(Fmt.time(t))").font(.caption).foregroundStyle(.tertiary)
                }
                Spacer()
                if let onWalk {
                    Button(action: onWalk) {
                        Label("步行前往", systemImage: "figure.walk")
                            .font(.subheadline.weight(.semibold))
                    }
                    .buttonStyle(.borderedProminent)
                    .buttonBorderShape(.capsule)
                    .tint(theme.accent)
                    .accessibilityIdentifier("bike.card.walk")
                }
            }
        }
        .padding(16)
        .background(RoundedRectangle(cornerRadius: 20, style: .continuous).fill(Color(uiColor: .systemBackground)))
        .shadow(color: .black.opacity(0.18), radius: 14, y: 4)
        // 裡面的按鈕保留自己的識別碼
        .accessibilityElement(children: .contain)
        .accessibilityIdentifier("bike.card")
    }

    private func stat(label: String, value: String, detail: String?, color: Color) -> some View {
        VStack(alignment: .leading, spacing: 2) {
            Text(label).font(.caption).foregroundStyle(.secondary)
            Text(value)
                .font(.system(size: 30, weight: .semibold, design: .rounded))
                .monospacedDigit()
                .foregroundStyle(color)
            if let detail {
                Text(detail).font(.caption2).foregroundStyle(.secondary)
            }
        }
        .frame(maxWidth: .infinity, maxHeight: .infinity, alignment: .topLeading)
        .padding(.horizontal, 12)
        .padding(.vertical, 10)
        .background(RoundedRectangle(cornerRadius: 12, style: .continuous).fill(Color(uiColor: .secondarySystemBackground)))
        .accessibilityElement(children: .combine)
    }
}

/// 站點數量的顏色（地圖上的標示見 `BikeMarkerAnnotationView`、`BikeColors`）。
/// 小圓點顏色同可借車輛：綠＝有車、橘＝3 台以下、紅＝沒車、灰＝數量未知（暫停營運的站點不顯示在地圖上）。
enum BikeMarker {
    /// 可借車輛的顏色：沒車紅色、3 台以下橘色、暫停營運灰色
    static func color(count: Int, active: Bool) -> Color {
        if !active { return .gray }
        if count == 0 { return .etaRed }
        if count <= 3 { return .orange }
        return Color(hex: "#3BA57A")
    }

    /// 可還空位的文字顏色：沒有空位紅色、3 位以下橘色
    static func dockColor(count: Int, active: Bool) -> Color {
        if !active { return .gray }
        if count == 0 { return .etaRed }
        if count <= 3 { return .orange }
        return Color(hex: "#3A3A3C")
    }
}
