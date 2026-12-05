import SwiftUI
import MapKit

/// 臺鐵時刻查詢（臺鐵分頁的主畫面）：上方只有出發／抵達站與搜尋車站；在地圖上依序點選出發站、抵達站，選好就直接查詢時刻。
struct TRAMapStationPicker: View {
    enum Target: String, Identifiable {
        case from, to
        var id: String { rawValue }
    }

    @Binding var from: RailStation?
    @Binding var to: RailStation?
    /// 目前查詢來源的車站清單（TDX 或內建），用來帶出完整車站資料
    var availableStations: [RailStation] = []
    /// 有提供時，左上角顯示返回鍵
    var onBack: (() -> Void)? = nil
    /// 出發時間按鈕上的文字（馬上出發、今天 18:30…）
    var departureLabel: String
    var onPickDeparture: () -> Void
    var onShowSaved: () -> Void
    /// 起訖站都選好了：直接查詢時刻
    var onComplete: () -> Void

    @Environment(\.theme) private var theme
    @Environment(\.dynamicTypeSize) private var typeSize
    /// 使用者把字體調大時，起訖站與搜尋列改成上下排，避免文字被擠成「…」
    private var isLargeText: Bool { typeSize >= .xxLarge }
    @Environment(LocationManager.self) private var location

    @State private var network = TRANetwork.shared
    @State private var camera: MapCameraPosition = .automatic
    @State private var mapTracker = MapCameraTracker()
    @State private var didSetCamera = false
    /// 已經拉近到使用者附近的車站（只自動做一次）
    @State private var centeredOnUser = false
    /// 第一次打開地圖的時間：定位晚到時，只在剛打開的幾秒內自動移過去，避免打斷使用者自己移動地圖
    @State private var openedAt: Date?
    @State private var selected: TRANetwork.Station?
    @State private var query = ""
    @State private var showMinorStations = false
    /// 目前要顯示站名的車站（規則同 YouBike 地圖，見 `StationNameLayout`）
    @State private var visibleNames: Set<String> = []
    @State private var visibleRegion: MKCoordinateRegion?
    /// 目前要選的是出發站還是抵達站
    @State private var step: Target = .from
    /// 這一輪需要選的站（點上方的出發／抵達只改那一站）
    @State private var required: Set<Target> = [.from, .to]
    /// 這一輪已經選好的站
    @State private var picked: Set<Target> = []
    @FocusState private var searchFocused: Bool

    private static let fromColor = Color(hex: "#2E9E5B")
    private static let toColor = Color.etaRed
    private static let stationColor = Color(hex: "#1F3A68")

    var body: some View {
        ZStack(alignment: .top) {
            if let network {
                map(network)
                topBar
                    .padding(.horizontal, 12)
                    .padding(.top, 6)
                // 出發／抵達、搜尋車站、出發時間放在下方（分頁列上方），不擋住地圖上方的路線
                VStack(spacing: 8) {
                    Spacer()
                    if let selected {
                        stationCard(selected, network: network)
                    }
                    VStack(spacing: 8) {
                        selectionSummary
                        if isLargeText {
                            VStack(spacing: 8) {
                                searchBar(network)
                                departureButton
                            }
                        } else {
                            ViewThatFits(in: .horizontal) {
                                HStack(alignment: .bottom, spacing: 8) {
                                    searchBar(network)
                                        .frame(minWidth: 150)
                                    departureButton
                                }
                                VStack(spacing: 8) {
                                    searchBar(network)
                                    departureButton
                                }
                            }
                        }
                    }
                    .padding(.horizontal, 12)
                    .padding(.bottom, 8)
                }
            } else {
                ErrorStateView(message: "無法載入臺鐵路網資料")
            }
        }
        .onAppear {
            // 從時刻表返回時保留原本的地圖位置
            guard !didSetCamera else { return }
            didSetCamera = true
            openedAt = Date()
            setInitialCamera()
        }
        .onChange(of: location.location) { _, _ in
            // 打開地圖時還沒定位到：定位一到就拉近到附近車站（只做一次，且使用者還沒開始選站）
            guard didSetCamera, !centeredOnUser, selected == nil, picked.isEmpty,
                  let openedAt, Date().timeIntervalSince(openedAt) < 5 else { return }
            centerOnUser(animated: true)
        }
    }

    // MARK: Map

    /// 限制地圖範圍在台灣附近（最遠可看到全台路網）
    private static let taiwanBounds = MapCameraBounds(
        centerCoordinateBounds: MKCoordinateRegion(center: CLLocationCoordinate2D(latitude: 23.65, longitude: 120.95),
                                                   span: MKCoordinateSpan(latitudeDelta: 3.2, longitudeDelta: 2.0)),
        minimumDistance: 1_500, maximumDistance: 1_100_000)

    private func map(_ network: TRANetwork) -> some View {
        MapReader { proxy in
            mapContent(network, proxy: proxy)
        }
    }

    private func mapContent(_ network: TRANetwork, proxy: MapProxy) -> some View {
        Map(position: $camera, bounds: Self.taiwanBounds) {
            ForEach(network.lines) { line in
                ForEach(Array(line.segments.enumerated()), id: \.offset) { _, segment in
                    MapPolyline(coordinates: segment.map(\.coordinate))
                        .stroke(Color(hex: line.color), style: StrokeStyle(lineWidth: line.main ? 4 : 3, lineCap: .round, lineJoin: .round))
                }
            }
            ForEach(visibleStations(network)) { st in
                let dot = TRAStationDot(major: st.major, role: role(of: st), isSelected: selected?.id == st.id)
                Annotation(st.name, coordinate: (TRANetwork.sharedDisplayPoints[st.id] ?? st.location).coordinate, anchor: .center) {
                    dot
                        // 站名：同 YouBike 地圖的樣式，放在圓點正下方
                        .stationName(visibleNames.contains(st.id) ? st.name : nil, dotSize: dot.displayedSize)
                        .onTapGesture { select(st) }
                        .accessibilityLabel("\(st.name)站")
                        .accessibilityAddTraits(.isButton)
                }
                .annotationTitles(.hidden)
            }
            UserAnnotation {
                UserHeadingAnnotation(location: location, tracker: mapTracker)
            }
        }
        .mapStyle(.standard(emphasis: .muted, pointsOfInterest: .excludingAll))
        .mapControls {
            MapUserLocationButton()
            MapCompass()
            MapScaleView()
        }
        // 地圖控制按鈕避開上方的標題、起訖摘要與搜尋列，以及下方的卡片與分頁列
        .safeAreaPadding(.top, 120)
        .safeAreaPadding(.bottom, (selected == nil ? 210 : 400) + (isLargeText ? 160 : 0))
        .onMapCameraChange(frequency: .continuous) { context in
            mapTracker.update(heading: context.camera.heading)
        }
        .onMapCameraChange(frequency: .onEnd) { context in
            // 縮小到全台時只顯示主要車站，放大後顯示所有車站
            showMinorStations = context.region.span.latitudeDelta < 0.9
            visibleRegion = context.region
            updateNames(network, proxy: proxy)
        }
        .onChange(of: from?.id) { _, _ in updateNames(network, proxy: proxy) }
        .onChange(of: to?.id) { _, _ in updateNames(network, proxy: proxy) }
        .ignoresSafeArea()
    }

    /// 站名：畫面上有圓點的車站依 `StationNameLayout` 挑出不重疊的（主要車站、起訖站優先）
    private func updateNames(_ network: TRANetwork, proxy: MapProxy) {
        guard let region = visibleRegion else { return }
        let candidates = visibleStations(network).map { st in
            let r = role(of: st)
            return StationNameLayout.Candidate(id: st.id, name: st.name, point: TRANetwork.sharedDisplayPoints[st.id] ?? st.location,
                                               dotSize: TRAStationDot(major: st.major, role: r, isSelected: false).displayedSize,
                                               isKey: st.major || r != .normal)
        }
        visibleNames = Set(StationNameLayout.place(candidates, in: region) { proxy.convert($0.coordinate, to: .local) }.map(\.id))
    }

    private func visibleStations(_ network: TRANetwork) -> [TRANetwork.Station] {
        network.stations.filter { st in
            st.major || showMinorStations || st.id == from?.id || st.id == to?.id || st.id == selected?.id
        }
    }

    private func role(of st: TRANetwork.Station) -> TRAStationDot.Role {
        if st.id == from?.id { return .from }
        if st.id == to?.id { return .to }
        return .normal
    }

    // MARK: Overlays

    private var topBar: some View {
        HStack {
            if let onBack {
                CircleIconButton(systemName: "chevron.left", action: onBack)
                    .accessibilityLabel("返回")
            } else {
                Color.clear.frame(width: 40, height: 40)
            }
            Spacer()
            Text("臺鐵時刻查詢")
                .font(.headline)
                .lineLimit(1)
                .minimumScaleFactor(0.6)
                // 標題只是標示，字體上限設在 xxLarge，避免大字體時蓋到旁邊的按鈕
                .dynamicTypeSize(...DynamicTypeSize.xxLarge)
                .padding(.horizontal, 14)
                .padding(.vertical, 8)
                .background(Capsule().fill(.regularMaterial))
            Spacer()
            CircleIconButton(systemName: "star", action: onShowSaved)
                .accessibilityLabel("常用路線")
                .accessibilityIdentifier("rail.saved")
        }
    }

    private var selectionSummary: some View {
        Group {
            if isLargeText {
                stackedSummary
            } else {
                // 一般字體也可能放不下（螢幕放大顯示、站名較長）：放不下就自動改成上下排
                ViewThatFits(in: .horizontal) {
                    inlineSummary
                    stackedSummary
                }
            }
        }
        .padding(6)
        .background(RoundedRectangle(cornerRadius: 12).fill(.regularMaterial).shadow(color: .black.opacity(0.1), radius: 4, y: 2))
    }

    /// 出發、交換、抵達、查詢排成一列
    private var inlineSummary: some View {
        HStack(spacing: 6) {
            summaryChip(.from, title: "出發", station: from, color: Self.fromColor)
            swapButton(systemName: "arrow.left.arrow.right")
            summaryChip(.to, title: "抵達", station: to, color: Self.toColor)
            if from != nil, to != nil {
                // 起訖站已經有了（預設或上次查過的）：直接查詢
                searchButton.fixedSize()
            }
        }
    }

    /// 大字體：出發、抵達各一列，交換鈕在右邊，查詢鈕放在最下面整列
    private var stackedSummary: some View {
        VStack(spacing: 6) {
            HStack(spacing: 6) {
                VStack(spacing: 4) {
                    summaryChip(.from, title: "出發", station: from, color: Self.fromColor)
                    summaryChip(.to, title: "抵達", station: to, color: Self.toColor)
                }
                swapButton(systemName: "arrow.up.arrow.down")
            }
            if from != nil, to != nil {
                searchButton
            }
        }
    }

    private func swapButton(systemName: String) -> some View {
        Button {
            swap(&from, &to)
        } label: {
            Image(systemName: systemName)
                .font(.caption.weight(.bold))
                .foregroundStyle(.secondary)
                .frame(minWidth: 30, minHeight: 30)
        }
        .buttonStyle(.plain)
        .accessibilityLabel("交換起訖站")
    }

    private var searchButton: some View {
        Button(action: finish) {
            Label("查詢", systemImage: "magnifyingglass")
                .font(.subheadline.weight(.semibold))
                .lineLimit(1)
                .frame(maxWidth: .infinity)
        }
        .buttonStyle(.borderedProminent)
        .buttonBorderShape(.capsule)
        .tint(theme.accent)
        .accessibilityIdentifier("rail.search")
    }

    /// 點出發或抵達：這一輪只改那一站（另一站還沒選時，兩站都要選）
    private func summaryChip(_ target: Target, title: String, station: RailStation?, color: Color) -> some View {
        let isActive = step == target && selected == nil
        return Button {
            let other = target == .from ? to : from
            required = other == nil ? [.from, .to] : [target]
            picked = []
            selected = nil
            step = target
        } label: {
            HStack(spacing: 6) {
                Text(title).font(.caption2.weight(.bold)).foregroundStyle(.white)
                    .lineLimit(1)
                    .fixedSize()
                    .padding(.horizontal, 6).padding(.vertical, 2)
                    .background(Capsule().fill(color))
                Text(station?.name ?? "未選擇")
                    .font(.subheadline.weight(.semibold))
                    .foregroundStyle(station == nil ? .secondary : .primary)
                    .lineLimit(1)
                    .minimumScaleFactor(0.6)
                if isLargeText { Spacer(minLength: 0) }
            }
            .padding(.horizontal, isLargeText ? 8 : 0)
            .frame(maxWidth: .infinity)
            .frame(minHeight: 36)
            .background(RoundedRectangle(cornerRadius: 9).strokeBorder(isActive ? color : .clear, lineWidth: 2))
            .contentShape(Rectangle())
        }
        .buttonStyle(.plain)
        .accessibilityElement(children: .combine)
        .accessibilityIdentifier("tra.map.\(title)")
    }

    private func searchBar(_ network: TRANetwork) -> some View {
        let results = Array(network.search(query).prefix(6))
        return VStack(spacing: 0) {
            // 搜尋欄在下方：結果往上展開
            if searchFocused && !results.isEmpty {
                ForEach(results.reversed()) { st in
                    Button { select(st, zoom: true) } label: {
                        HStack {
                            Text(st.name).foregroundStyle(.primary)
                            if st.major { Image(systemName: "star.fill").font(.caption2).foregroundStyle(.orange) }
                            Spacer()
                            Text(st.id).font(.caption).foregroundStyle(.secondary).monospacedDigit()
                        }
                        .padding(.horizontal, 12)
                        .frame(minHeight: 40)
                        .contentShape(Rectangle())
                    }
                    .buttonStyle(.plain)
                    .accessibilityIdentifier("tra.map.result.\(st.name)")
                }
                Divider()
            }
            HStack(spacing: 8) {
                Image(systemName: "magnifyingglass").foregroundStyle(.secondary)
                TextField("搜尋車站", text: $query)
                    .focused($searchFocused)
                    .submitLabel(.search)
                    .onSubmit { if let first = results.first { select(first, zoom: true) } }
                    .accessibilityIdentifier("tra.map.search")
                if !query.isEmpty {
                    Button { query = "" } label: { Image(systemName: "xmark.circle.fill").foregroundStyle(.secondary) }
                }
            }
            .padding(.horizontal, 12)
            .frame(minHeight: 42)
        }
        .background(RoundedRectangle(cornerRadius: 12).fill(.regularMaterial).shadow(color: .black.opacity(0.1), radius: 4, y: 2))
    }

    private var departureButton: some View {
        Button(action: onPickDeparture) {
            Label(departureLabel, systemImage: "clock")
                .font(.subheadline.weight(.medium))
                .lineLimit(1)
                .minimumScaleFactor(0.7)
                .padding(.horizontal, 12)
                .frame(maxWidth: isLargeText ? .infinity : nil, minHeight: 42)
                .background(RoundedRectangle(cornerRadius: 12).fill(.regularMaterial).shadow(color: .black.opacity(0.1), radius: 4, y: 2))
        }
        .buttonStyle(.plain)
        .fixedSize(horizontal: !isLargeText, vertical: false)
        .accessibilityIdentifier("rail.departure")
    }

    private func stationCard(_ st: TRANetwork.Station, network: TRANetwork) -> some View {
        let lineNames = network.lines(serving: st).map(\.name)
        return VStack(alignment: .leading, spacing: 12) {
            HStack(alignment: .firstTextBaseline) {
                Text("\(st.name)站").font(.title2.bold())
                Text(st.id).font(.caption).foregroundStyle(.secondary).monospacedDigit()
                Spacer()
                Button { selected = nil } label: {
                    Image(systemName: "xmark.circle.fill").font(.title3).foregroundStyle(.secondary)
                }
                .accessibilityLabel("關閉")
            }
            if !lineNames.isEmpty {
                Text(lineNames.joined(separator: "・")).font(.caption).foregroundStyle(.secondary)
            }
            HStack(spacing: 10) {
                Button { assign(st, to: .from) } label: {
                    Label("設為出發站", systemImage: "figure.walk.departure")
                        .frame(maxWidth: .infinity)
                }
                .buttonStyle(.borderedProminent)
                .tint(Self.fromColor)
                .opacity(step == .from ? 1 : 0.75)
                .accessibilityIdentifier("tra.map.setFrom")
                Button { assign(st, to: .to) } label: {
                    Label("設為抵達站", systemImage: "flag.checkered")
                        .frame(maxWidth: .infinity)
                }
                .buttonStyle(.borderedProminent)
                .tint(Self.toColor)
                .opacity(step == .to ? 1 : 0.75)
                .accessibilityIdentifier("tra.map.setTo")
            }
            .controlSize(.large)
        }
        .padding(16)
        .background(RoundedRectangle(cornerRadius: 18).fill(.regularMaterial).shadow(color: .black.opacity(0.15), radius: 8, y: 2))
        .padding(.horizontal, 12)
        .padding(.bottom, 12)
    }

    // MARK: Actions

    private func select(_ st: TRANetwork.Station, zoom: Bool = false) {
        selected = st
        searchFocused = false
        query = ""
        if zoom {
            withAnimation {
                camera = .region(MKCoordinateRegion(center: st.location.coordinate, latitudinalMeters: 12_000, longitudinalMeters: 12_000))
            }
        }
    }

    private func assign(_ st: TRANetwork.Station, to target: Target) {
        let station = availableStations.first { $0.id == st.id } ?? st.railStation
        switch target {
        case .from:
            if to?.id == st.id { to = from }
            from = station
        case .to:
            if from?.id == st.id { from = to }
            to = station
        }
        selected = nil
        picked.insert(target)
        if required.isSubset(of: picked), from != nil, to != nil {
            finish()
        } else {
            step = required.subtracting(picked).contains(.from) ? .from : .to
        }
    }

    /// 查詢時刻，並重設成下一輪從出發站開始選
    private func finish() {
        guard from != nil, to != nil else { return }
        picked = []
        required = [.from, .to]
        step = .from
        selected = nil
        onComplete()
    }

    /// 拉近到使用者位置附近的車站（附近 20 公里內沒有臺鐵車站時不動）
    @discardableResult
    private func centerOnUser(animated: Bool) -> Bool {
        guard let user = location.location, let network,
              let region = NearbyCamera.userRegion(user: user, stations: network.stations.map(\.location),
                                                   maxDistance: 20_000, span: NearbyCamera.traSpan,
                                                   southShift: NearbyCamera.traSouthShift) else { return false }
        centeredOnUser = true
        showMinorStations = true
        if animated {
            withAnimation { camera = .region(region) }
        } else {
            camera = .region(region)
        }
        return true
    }

    private func setInitialCamera() {
        if centerOnUser(animated: false) { return }
        if let id = from?.id, let st = network?.station(id: id) {
            let shift = 60_000 * NearbyCamera.traSouthShift / 111_000
            camera = .region(MKCoordinateRegion(center: CLLocationCoordinate2D(latitude: st.location.lat - shift, longitude: st.location.lon),
                                                latitudinalMeters: 60_000, longitudinalMeters: 60_000))
            showMinorStations = true
        } else {
            camera = .region(MKCoordinateRegion(center: CLLocationCoordinate2D(latitude: 23.75, longitude: 120.95),
                                                span: MKCoordinateSpan(latitudeDelta: 3.6, longitudeDelta: 2.6)))
        }
    }
}

/// 臺鐵車站圓點：主要車站較大；出發／抵達站以綠、紅標示。
struct TRAStationDot: View {
    enum Role { case normal, from, to }
    let major: Bool
    let role: Role
    let isSelected: Bool

    /// 畫面上圓點（或起訖標示）的大小（站名放在它正下方）
    var displayedSize: CGFloat {
        switch role {
        case .from, .to: return 24 * (isSelected ? 1.2 : 1)
        case .normal: return (major ? 13 : 9) * (isSelected ? 1.7 : 1)
        }
    }

    var body: some View {
        Group {
            switch role {
            case .from: badge("起", color: Color(hex: "#2E9E5B"))
            case .to: badge("迄", color: .etaRed)
            case .normal:
                let size: CGFloat = major ? 13 : 9
                Circle()
                    .fill(.white)
                    .frame(width: size, height: size)
                    .overlay(Circle().strokeBorder(Color(hex: "#1F3A68"), lineWidth: major ? 3 : 2))
                    .scaleEffect(isSelected ? 1.7 : 1)
            }
        }
        .padding(6)
        .contentShape(Rectangle())
    }

    private func badge(_ text: String, color: Color) -> some View {
        Text(text)
            .font(.system(size: 12, weight: .bold))
            .foregroundStyle(.white)
            .frame(width: 24, height: 24)
            .background(Circle().fill(color))
            .overlay(Circle().strokeBorder(.white, lineWidth: 2))
            .shadow(radius: 1.5)
            .scaleEffect(isSelected ? 1.2 : 1)
    }
}
