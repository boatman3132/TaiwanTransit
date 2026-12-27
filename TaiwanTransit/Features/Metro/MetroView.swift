import SwiftUI
import MapKit

/// 捷運路線圖：台北、桃園機捷、台中、高雄。
struct MetroView: View {
    @Environment(\.theme) private var theme
    @Environment(AppSettings.self) private var settings
    @Environment(LocationManager.self) private var location
    @Environment(AppRouter.self) private var router
    /// 已經拉近到使用者附近的車站
    @State private var centeredOnUser = false
    /// 已依使用者位置自動選過路網（每次開 App 只做一次，之後尊重使用者自己選的）
    @State private var didAutoSelectSystem = false
    /// 已經設定過地圖位置：之後切換分頁回來，維持使用者自己移動、縮放後的地圖
    @State private var didPositionCamera = false
    /// 第一次打開地圖的時間：定位晚到時，只在剛打開的幾秒內自動移過去
    @State private var openedAt: Date?
    /// 使用者在這個距離（公尺）內有車站，才算在這個捷運路網附近
    static let nearbyDistance: Double = 3_000
    @State private var network = MetroNetwork.loadBundled()
    /// 目前操作的路網（列表顯示、計算時間與票價用）；地圖上一直都畫出全部路網
    @AppStorage("metro.system") private var systemID = "TRTC"
    @State private var selected: MetroStation?
    @AppStorage("metro.showList") private var showList = false
    /// 地圖上顯示列車目前的位置（右上角的按鈕，記住上次的選擇）
    @AppStorage("metro.showTrains") private var showTrains = true
    /// 按了列車按鈕但還沒有資料來源：說明要設定什麼
    @State private var explainsTrains = false
    /// 右上角兩個按鈕（列表、列車）從安全區域頂端算起的高度
    static let topButtonsHeight: CGFloat = 6 + 40 + 10 + 40
    /// 要地圖移到哪裡（每次要求都是新的 id）
    @State private var cameraRequest: BikeCameraRequest?
    /// 地圖最後停下來的範圍：地圖重新建立（例如從列表切回地圖）時回到這裡
    @State private var lastRegion: MKCoordinateRegion?
    @State private var origin = MetroOriginModel()
    /// 車站浮動卡片是否顯示（關掉卡片後，地圖上到各站的時間／票價仍保留）
    @State private var showCard = false
    /// 車站卡片的高度（定位鈕要移到卡片上方）
    @State private var cardHeight: CGFloat = 0
    /// 搜尋到的地點（地圖上插紅色標記）
    @State private var searchedPlace: PlaceResult?
    /// 搜尋地點離最近的捷運站超過這個距離（公尺），就不換路網
    static let searchSystemDistance: Double = 30_000


    private var system: MetroSystem? {
        network?.systems.first { $0.id == systemID } ?? network?.systems.first
    }

    /// 已合併的路網（例如舊設定存的是「桃園機捷」）會落到合併後的路網
    private var currentSystemID: String? { system?.id }

    var body: some View {
        MapSearchHeader(near: lastRegion.map { GeoPoint($0.center) } ?? location.effectiveLocation,
                        onSelect: jump(to:),
                        onClear: { searchedPlace = nil }) {
            EmptyView()
        } trailing: {
            VStack(spacing: 10) {
                CircleIconButton(systemName: showList ? "map" : "list.bullet") {
                    if !showList { showSystemOnMap() }
                    withAnimation { showList.toggle() }
                }
                .accessibilityLabel(showList ? "地圖模式" : "列表模式")
                if !showList { trainToggle }
            }
        } content: {
            if let system {
                ZStack(alignment: .bottom) {
                    if showList {
                        VStack(spacing: 0) {
                            systemPicker
                            MetroLineListView(system: system, origin: origin) { selectStation($0) }
                        }
                        .safeAreaPadding(.top, mapSearchBarInset)
                        .background(Color(.systemGroupedBackground))
                    } else {
                        mapView(system)
                    }
                    stationCard
                }
            } else {
                ErrorStateView(message: "無法載入捷運路網資料")
            }
        }
        .toolbar(.hidden, for: .navigationBar)
        .onAppear {
            // 只有第一次打開時定位；切到別的分頁再回來，維持原本查看的位置與縮放
            guard !didPositionCamera else { return }
            didPositionCamera = true
            openedAt = Date()
            selectNearbySystemOnce()
            positionCamera(animated: false)
        }
        .onChange(of: location.location) { _, _ in
            // 打開地圖時還沒定位到：定位一到就拉近到附近車站（只做一次，且還沒選車站）
            guard !centeredOnUser, selected == nil, let openedAt, Date().timeIntervalSince(openedAt) < 5 else { return }
            selectNearbySystemOnce()
            positionCamera(animated: true)
        }
        .onChange(of: selected) { _, station in
            // 點選車站＝設為出發站，地圖與列表顯示到各站的時間或票價
            origin.select(station, in: system)
            // 換站或清除時先關卡片；同一站再點一次才打開（見 selectStation）
            showCard = false
        }
        .task(id: selected?.id) {
            await origin.loadTDX(enabled: settings.tdxConfigured)
        }
    }

    /// 有列車位置的來源：北捷 API（即時位置），或 TDX 金鑰（依時刻表推算）
    private var hasTrainSource: Bool { settings.trtcConfigured || settings.tdxConfigured }

    /// 開關地圖上的列車位置：開著時是主題色，關著時跟其他按鈕一樣是灰底、圖示加斜線。
    /// 還沒有資料來源時一律是關著的樣子，按了說明要設定什麼。
    private var trainToggle: some View {
        let isOn = showTrains && hasTrainSource
        return Button {
            if hasTrainSource { showTrains.toggle() } else { explainsTrains = true }
        } label: {
            Image(systemName: "tram.fill")
                .font(.system(size: 17, weight: .semibold))
                .foregroundStyle(.white.opacity(isOn ? 1 : 0.75))
                .overlay {
                    if !isOn {
                        Capsule().fill(.white).frame(width: 2, height: 25).rotationEffect(.degrees(-45))
                    }
                }
                .frame(width: 40, height: 40)
                .background(Circle().fill(isOn ? theme.accent : Color.black.opacity(0.45)))
        }
        .buttonStyle(.plain)
        .accessibilityLabel("顯示列車目前位置")
        .accessibilityValue(isOn ? "開啟" : "關閉")
        .accessibilityIdentifier("metro.trains")
        .alert("列車位置需要先設定", isPresented: $explainsTrains) {
            Button("取消", role: .cancel) {}
            Button("前往設定") { router.openSettings() }
        } message: {
            Text("設定臺北捷運金鑰，可以看到即時位置與車廂擁擠度。只設定 TDX 金鑰時，依時刻表推算位置。")
        }
    }

    /// 點地圖空白處：第一次關掉卡片（保留到各站的時間／票價），再點一次才清除、回到空白圓圈
    private func handleBackgroundTap() {
        if showCard {
            withAnimation(.spring(response: 0.35, dampingFraction: 0.86)) { showCard = false }
        } else if selected != nil {
            selected = nil
        }
    }

    /// 點車站：第一次只設為出發站（路網上顯示到各站的時間或票價）；再點同一站才打開浮窗
    private func selectStation(_ station: MetroStation) {
        let stationSystem = metroSystem(of: station)
        if let current = selected, metroSystem(of: current)?.id == stationSystem?.id, mapName(for: current) == mapName(for: station) {
            withAnimation(.spring(response: 0.35, dampingFraction: 0.86)) { showCard = true }
        } else {
            // 點到別的城市的車站：時間、票價改用那個路網計算
            if let stationSystem, stationSystem.id != currentSystemID { systemID = stationSystem.id }
            selected = station
        }
    }

    private func metroSystem(of station: MetroStation) -> MetroSystem? {
        network?.systems.first { $0.station(station.id) != nil }
    }

    /// 列表模式上方：切換要看哪個城市的車站
    private var systemPicker: some View {
        Picker("捷運路網", selection: Binding(get: { currentSystemID ?? "" }, set: { id in
            guard id != currentSystemID else { return }
            selected = nil
            systemID = id
            // 切回地圖時看到同一個城市
            lastRegion = nil
            positionCamera(animated: false)
        })) {
            ForEach(network?.systems ?? []) { Text($0.name).tag($0.id) }
        }
        .pickerStyle(.segmented)
        .padding(.horizontal, 20)
        .padding(.vertical, 8)
        .accessibilityIdentifier("metro.systemPicker")
    }

    /// 從地圖切到列表：沒有選車站時，列表顯示地圖正在看的那個城市
    private func showSystemOnMap() {
        guard selected == nil, let lastRegion, let nearest = nearestSystem(to: GeoPoint(lastRegion.center)),
              nearest.distance <= Self.searchSystemDistance else { return }
        systemID = nearest.id
    }

    private func nearestSystem(to point: GeoPoint) -> (id: String, distance: Double)? {
        (network?.systems ?? []).compactMap { sys -> (id: String, distance: Double)? in
            guard let d = sys.stations.map({ $0.location.distance(to: point) }).min() else { return nil }
            return (sys.id, d)
        }.min { $0.distance < $1.distance }
    }

    /// 浮在地圖／列表下方的車站卡片
    @ViewBuilder
    private var stationCard: some View {
        if showCard, let station = selected, let system {
            MetroStationSheet(station: station, system: system, origin: origin) {
                withAnimation(.spring(response: 0.35, dampingFraction: 0.86)) { showCard = false }
            }
            .id(station.id)
            .padding(.horizontal, 12)
            .padding(.bottom, 10)
            .reportsHeight(to: $cardHeight)
            .transition(.move(edge: .bottom).combined(with: .opacity))
        }
    }

    /// 選了搜尋結果：換到離那裡最近的捷運路網（台北・機捷／台中／高雄），地圖移到那附近並插上標記
    private func jump(to place: PlaceResult) {
        searchedPlace = place
        if let nearest = nearestSystem(to: place.location), nearest.distance <= Self.searchSystemDistance, nearest.id != currentSystemID {
            selected = nil
            systemID = nearest.id
        }
        showList = false
        cameraRequest = BikeCameraRequest(region: MKCoordinateRegion(center: place.location.coordinate,
                                                                     latitudinalMeters: 1_000, longitudinalMeters: 1_000),
                                          animated: true)
    }

    private func mapName(for station: MetroStation) -> String {
        station.placeName
    }

    private func mapView(_ system: MetroSystem) -> some View {
        // 地圖用 UIKit MKMapView（見 MetroMapView）：路線、圓點是圖層，站名是標註，樣式與 YouBike 地圖相同
        MetroMapView(systems: network?.systems ?? [system],
                     selectedID: selected?.id,
                     values: stationValues(system),
                     cameraRequest: cameraRequest,
                     searchedPlace: searchedPlace,
                     showsTrains: showTrains,
                     trtcConfigured: settings.trtcConfigured,
                     tint: UIColor(theme.accent),
                     location: location,
                     cardHeight: showCard ? cardHeight : 0,
                     onCameraSettled: { lastRegion = $0 },
                     onSelect: { selectStation($0) },
                     onTapBackground: { handleBackgroundTap() })
            .ignoresSafeArea(edges: .top)
            .onAppear {
                // 從列表切回地圖：回到上次的位置
                if let lastRegion, cameraRequest?.region.center.latitude != lastRegion.center.latitude {
                    cameraRequest = BikeCameraRequest(region: lastRegion, animated: false)
                }
            }
    }

    /// 選了出發站時，每站編號牌的框裡改寫的時間／票價
    private func stationValues(_ system: MetroSystem) -> [String: MetroStationValue] {
        guard origin.origin != nil else { return [:] }
        // 看票價時，查不到票價的站（例如要經過機場捷運）寫「?」，不要留站碼，免得「O 14」被看成 14 元；
        // 整個路網都沒有票價時才全部維持站碼
        let missing: MetroBadgeContent.Value? = origin.mode == .fare && origin.hasFares ? .init(top: "?", bottom: "元") : nil
        var result: [String: MetroStationValue] = [:]
        for dot in MetroMapLayout.cached(for: system, singleInterchangeDot: true).dots {
            guard let station = system.station(dot.id), let value = origin.badgeValue(for: station) ?? missing else { continue }
            result[dot.id] = MetroStationValue(value: value, isOrigin: origin.isOrigin(station))
        }
        return result
    }

    /// 第一次有定位時：使用者附近有車站、但不在目前選的路網（例如人在高雄），就切到附近的路網
    private func selectNearbySystemOnce() {
        guard !didAutoSelectSystem, let user = location.location else { return }
        didAutoSelectSystem = true
        if let nearest = nearestSystem(to: user), nearest.distance <= Self.nearbyDistance, nearest.id != currentSystemID {
            systemID = nearest.id
        }
    }

    /// 使用者在這個路網附近就拉近到附近車站，否則顯示整個路網
    private func positionCamera(animated: Bool) {
        guard let system else { return }
        if let user = location.location,
           let region = NearbyCamera.userRegion(user: user, stations: system.stations.map(\.location),
                                                maxDistance: Self.nearbyDistance, span: NearbyCamera.metroSpan) {
            centeredOnUser = true
            cameraRequest = BikeCameraRequest(region: region, animated: animated)
        } else {
            fit(animated: animated)
        }
    }

    private func fit(animated: Bool) {
        guard let system else { return }
        var rect = MKMapRect.null
        for s in system.stations {
            let p = MKMapPoint(s.location.coordinate)
            rect = rect.union(MKMapRect(x: p.x, y: p.y, width: 1, height: 1))
        }
        guard !rect.isNull else { return }
        let padded = rect.insetBy(dx: -rect.width * 0.08 - 500, dy: -rect.height * 0.08 - 500)
        cameraRequest = BikeCameraRequest(region: MKCoordinateRegion(padded), animated: animated)
    }
}

/// 列表模式：每條路線依序列出車站；選了出發站時，右側顯示到各站的時間或票價。
struct MetroLineListView: View {
    let system: MetroSystem
    let origin: MetroOriginModel
    let onSelect: (MetroStation) -> Void
    @Environment(\.theme) private var theme

    var body: some View {
        List {
            ForEach(system.lines) { line in
                Section {
                    ForEach(Array(stationIDs(of: line).enumerated()), id: \.element) { _, sid in
                        if let st = system.station(sid) {
                            Button { onSelect(st) } label: {
                                HStack(spacing: 12) {
                                    LineCodeBadge(code: st.code, color: Color(lineColor: line.color(of: st.id)))
                                    Text(st.placeName).foregroundStyle(.primary)
                                    Spacer()
                                    let others = system.lines(serving: st).filter { $0.id != line.id }
                                    ForEach(others) { o in
                                        Circle().fill(Color(lineColor: o.color)).frame(width: 9, height: 9)
                                    }
                                    if let value = origin.label(for: st) {
                                        Text(value)
                                            .font(.subheadline.weight(.semibold))
                                            .monospacedDigit()
                                            .foregroundStyle(origin.isOrigin(st) ? theme.accent : .secondary)
                                            .frame(minWidth: 44, alignment: .trailing)
                                    }
                                }
                                // 整列（含空白處）都可點擊
                                .contentShape(Rectangle())
                            }
                            .buttonStyle(.plain)
                            .listRowBackground(origin.isOrigin(st) ? theme.accent.opacity(0.1) : nil)
                        }
                    }
                } header: {
                    HStack(spacing: 8) {
                        Capsule().fill(Color(lineColor: line.color)).frame(width: 26, height: 8)
                        Text("\(line.id)  \(line.name)").font(.subheadline.weight(.semibold)).foregroundStyle(.primary)
                    }
                }
            }
        }
        .listStyle(.insetGrouped)
    }

    /// 主線＋支線（去除重複）
    private func stationIDs(of line: MetroLine) -> [String] {
        var seen = Set<String>()
        return line.branches.flatMap { $0 }.filter { seen.insert($0).inserted }
    }
}

struct LineCodeBadge: View {
    let code: String
    let color: Color

    var body: some View {
        Text(code)
            .font(.system(size: 11, weight: .bold, design: .rounded))
            .foregroundStyle(Self.isLight(color) ? Color.black.opacity(0.8) : .white)
            .padding(.horizontal, 5)
            .frame(minWidth: 34, minHeight: 22)
            .background(RoundedRectangle(cornerRadius: 5).fill(color))
    }

    /// 很淺的線色（淡海輕軌的淺粉紅、環狀線黃）白字看不清楚，改用深色字
    static func isLight(_ color: Color) -> Bool {
        var r: CGFloat = 0, g: CGFloat = 0, b: CGFloat = 0, a: CGFloat = 0
        guard UIColor(color).getRed(&r, green: &g, blue: &b, alpha: &a) else { return false }
        func linear(_ c: CGFloat) -> CGFloat { c <= 0.04045 ? c / 12.92 : pow((c + 0.055) / 1.055, 2.4) }
        let luminance = 0.2126 * linear(r) + 0.7152 * linear(g) + 0.0722 * linear(b)
        return luminance > 0.56
    }
}
