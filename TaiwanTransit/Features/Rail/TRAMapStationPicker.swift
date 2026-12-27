import SwiftUI
import MapKit

/// 臺鐵時刻查詢（臺鐵分頁的主畫面）：上方只有出發／抵達站與搜尋車站；在地圖上依序點選出發站、抵達站，選好就直接查詢時刻。
/// 點車站時，卡片上同時列出這一站接下來開出的班次（點班次看停靠站）。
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
    /// 點車站卡片上的班次：班次、上車站（本站）、終點站
    var onOpenTrain: ((TrainTrip, RailStation, RailStation) -> Void)? = nil

    @Environment(\.theme) private var theme
    @Environment(\.dynamicTypeSize) private var typeSize
    /// 使用者把字體調大時，起訖站與搜尋列改成上下排，避免文字被擠成「…」
    private var isLargeText: Bool { typeSize >= .xxLarge }
    @Environment(LocationManager.self) private var location
    @Environment(AppSettings.self) private var settings

    @State private var network = TRANetwork.shared
    @State private var camera: MapCameraPosition = .automatic
    @State private var mapTracker = MapCameraTracker()
    @Namespace private var mapScope
    @State private var didSetCamera = false
    /// 已經拉近到使用者附近的車站（只自動做一次）
    @State private var centeredOnUser = false
    /// 第一次打開地圖的時間：定位晚到時，只在剛打開的幾秒內自動移過去，避免打斷使用者自己移動地圖
    @State private var openedAt: Date?
    @State private var selected: TRANetwork.Station?
    @State private var query = ""
    /// 這個縮放程度留下哪些車站：全部 → 一等站以上 → 特等站 → 只有路線（見 `StationTier`）
    @State private var detail: StationDetail = .primary
    /// 目前要顯示站名的車站，與站名中心離圓點中心多遠（見 `StationNameLayout`）
    @State private var visibleNames: [String: CGPoint] = [:]
    @State private var visibleRegion: MKCoordinateRegion?
    /// 目前要選的是出發站還是抵達站
    @State private var step: Target = .from
    /// 這一輪需要選的站（點上方的出發／抵達只改那一站）
    @State private var required: Set<Target> = [.from, .to]
    /// 這一輪已經選好的站
    @State private var picked: Set<Target> = []
    @FocusState private var searchFocused: Bool
    /// 點選車站接下來的班次
    @State private var departures: [StationDeparture] = []
    @State private var departuresStationID: String?
    @State private var departuresLoading = false
    @State private var departuresError: String?
    @State private var departuresDemo = false
    /// 目前顯示到哪個載入階段：只有時刻表時每欄先顯示最近 3 班，誤點資料到了再顯示全部
    @State private var departuresStage: StationDepartureUpdate.Stage?
    @State private var now = Date()
    /// 班次列表的高度上限（隨動態字級放大）
    @ScaledMetric(relativeTo: .subheadline) private var departureListHeight: CGFloat = 196
    /// 「時間、月台、倒數」排成一行至少需要的欄寬（隨動態字級放大）
    @ScaledMetric(relativeTo: .title3) private var inlineRowWidth = TRAMapStationPicker.inlineRowWidth
    static let inlineRowWidth: CGFloat = 143
    /// 班次各欄合計的可用寬度
    @State private var columnsWidth: CGFloat = 0
    /// 多欄（有支線）時的左右捲動位置
    @State private var columnsOffset: CGFloat = 0

    /// 打開地圖時，最近的車站在這個距離（公尺）內就直接顯示它的班次
    private static let autoSelectDistance: Double = 20_000

    private static let fromColor = Color(hex: "#2E9E5B")
    private static let toColor = Color.etaRed
    private static let stationColor = Color(hex: "#1F3A68")

    var body: some View {
        ZStack(alignment: .top) {
            if let network {
                // 放在 GeometryReader 裡，地圖才不會影響版面高度：有卡片時地圖下方留白很大，
                // 鍵盤打開後會超過剩下的高度，把整個畫面撐高，標題與搜尋欄就跑到螢幕外、鍵盤後面
                GeometryReader { geo in map(network, margins: mapMargins(in: geo)) }
                    .ignoresSafeArea(.keyboard)
                topBar
                    .padding(.horizontal, 12)
                    .padding(.top, 6)
                // 出發／抵達、搜尋車站、出發時間放在下方（分頁列上方），不擋住地圖上方的路線
                VStack(spacing: 8) {
                    Spacer()
                    // 正在搜尋時先收起定位鈕與卡片：鍵盤上方放不下，搜尋欄會被擠到鍵盤後面
                    if !searchFocused {
                        // 定位鈕在右下角：查詢列（與車站卡片）上方
                        MapLocationButton(scope: mapScope)
                            .frame(maxWidth: .infinity, alignment: .trailing)
                            .padding(.trailing, MapControlStyle.sideMargin)
                        if let selected {
                            stationCard(selected, network: network)
                                // 卡片能用的高度有限：再大的字會超出畫面、擠到看不見班次，上限設在一般調整的最大一級
                                .dynamicTypeSize(...DynamicTypeSize.xxxLarge)
                        }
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
                    // 開著車站卡片時，超大字級先讓出高度給班次
                    .dynamicTypeSize(...(selected == nil ? DynamicTypeSize.accessibility5 : .accessibility1))
                    // 先排這一區，上面的空白只拿剩下的高度；不然搜尋結果只分得到一半的空間
                    .layoutPriority(1)
                }
                // 上面留給標題列：大字體時卡片縮短一點，定位鈕不會疊到星號鈕（搜尋時空間不夠，不用留）
                .padding(.top, searchFocused ? 0 : 40)
            } else {
                ErrorStateView(message: "無法載入臺鐵路網資料")
            }
        }
        .mapScope(mapScope)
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

    /// 地圖上方避開標題、下方避開卡片與查詢列，選到的車站才會落在看得到的地方。
    /// 螢幕較矮或字體較大時卡片會自動縮短，留白也跟著減少，中間至少留 100 點高：
    /// 留白比螢幕還高的話，地圖會縮到最遠
    static func mapMargins(height: CGFloat, topInset: CGFloat, panel: CGFloat) -> (top: CGFloat, bottom: CGFloat) {
        let bottom = min(panel, max(0, height - topInset - 130))
        return (min(120, max(0, height - bottom - 100)), bottom)
    }

    private func mapMargins(in geo: GeometryProxy) -> (top: CGFloat, bottom: CGFloat) {
        let insets = geo.safeAreaInsets
        return Self.mapMargins(height: geo.size.height + insets.top + insets.bottom, topInset: insets.top,
                               panel: (selected == nil ? 210 : 400 + departureListHeight) + (isLargeText ? 160 : 0))
    }

    private func map(_ network: TRANetwork, margins: (top: CGFloat, bottom: CGFloat)) -> some View {
        MapReader { proxy in
            mapContent(network, proxy: proxy, margins: margins)
        }
    }

    private func mapContent(_ network: TRANetwork, proxy: MapProxy, margins: (top: CGFloat, bottom: CGFloat)) -> some View {
        Map(position: $camera, bounds: Self.taiwanBounds, scope: mapScope) {
            ForEach(network.lines) { line in
                ForEach(Array(line.segments.enumerated()), id: \.offset) { _, segment in
                    MapPolyline(coordinates: segment.map(\.coordinate))
                        .stroke(Color(hex: line.color), style: StrokeStyle(lineWidth: line.main ? 4 : 3, lineCap: .round, lineJoin: .round))
                }
            }
            // 目前位置：在路線上面、車站下面
            UserLocationMapContent(location: location, tracker: mapTracker)
            ForEach(visibleStations(network)) { st in
                let dot = TRAStationDot(major: st.major, role: role(of: st), isSelected: selected?.id == st.id)
                Annotation(st.name, coordinate: (TRANetwork.sharedDisplayPoints[st.id] ?? st.location).coordinate, anchor: .center) {
                    dot
                        // 站名：同 YouBike 地圖的樣式，放在圓點正下方（大站被擋住時放旁邊）
                        .stationName(visibleNames[st.id] == nil ? nil : st.name, dotSize: dot.displayedSize, offset: visibleNames[st.id])
                        .onTapGesture { select(st) }
                        .accessibilityLabel("\(st.name)站")
                        .accessibilityAddTraits(.isButton)
                }
                .annotationTitles(.hidden)
            }
        }
        .mapStyle(.standard(emphasis: .muted, pointsOfInterest: .excludingAll))
        .mapControls {
            MapCompass()
            MapScaleView()
        }
        // 地圖控制按鈕避開上方的標題、起訖摘要與搜尋列，以及下方的卡片與分頁列
        .safeAreaPadding(.top, margins.top)
        .safeAreaPadding(.bottom, margins.bottom)
        .onMapCameraChange(frequency: .continuous) { context in
            mapTracker.update(heading: context.camera.heading)
        }
        .onMapCameraChange(frequency: .onEnd) { context in
            if let scale = Self.metersPerPoint(region: context.region, proxy: proxy) {
                detail = StationTierLimits.tra.detail(atMetersPerPoint: scale)
            }
            visibleRegion = context.region
            updateNames(network, proxy: proxy)
        }
        .onChange(of: from?.id) { _, _ in updateNames(network, proxy: proxy) }
        .onChange(of: to?.id) { _, _ in updateNames(network, proxy: proxy) }
        .dismissesKeyboardOnTap()
        .ignoresSafeArea()
    }

    /// 地圖比例尺：螢幕上每一點代表幾公尺
    private static func metersPerPoint(region: MKCoordinateRegion, proxy: MapProxy) -> Double? {
        let south = region.center
        let north = CLLocationCoordinate2D(latitude: south.latitude + region.span.latitudeDelta / 4, longitude: south.longitude)
        guard let a = proxy.convert(south, to: .local), let b = proxy.convert(north, to: .local) else { return nil }
        let points = hypot(a.x - b.x, a.y - b.y)
        return points > 0 ? GeoPoint(south).distance(to: GeoPoint(north)) / points : nil
    }

    /// 站名：目前留著的車站依 `StationNameLayout` 挑出不重疊的（起訖站最優先，其次依車站等級）
    private func updateNames(_ network: TRANetwork, proxy: MapProxy) {
        guard let region = visibleRegion else { return }
        let candidates = visibleStations(network).map { st in
            let r = role(of: st)
            return StationNameLayout.Candidate(id: st.id, name: st.name, point: TRANetwork.sharedDisplayPoints[st.id] ?? st.location,
                                               dotSize: TRAStationDot(major: st.major, role: r, isSelected: false).displayedSize,
                                               isKey: st.tier >= .important || r != .normal,
                                               priority: r == .normal ? st.priority : 10)
        }
        func project(_ p: GeoPoint) -> CGPoint? { proxy.convert(p.coordinate, to: .local) }
        // 正下方放不下就放旁邊，也不要被別站的圓點蓋住
        let dots = candidates.compactMap { c in
            project(c.point).map { CGRect(x: $0.x - c.dotSize / 2, y: $0.y - c.dotSize / 2, width: c.dotSize, height: c.dotSize) }
        }
        let names = StationNameLayout.placeAround(candidates, in: region, bounds: .infinite, avoiding: dots,
                                                  badge: { CGSize(width: $0.dotSize, height: $0.dotSize) }, project: project)
        visibleNames = Dictionary(uniqueKeysWithValues: names.map { ($0.candidate.id, $0.offset) })
    }

    private func visibleStations(_ network: TRANetwork) -> [TRANetwork.Station] {
        network.stations.filter { st in
            detail.shows(st.tier) || st.id == from?.id || st.id == to?.id || st.id == selected?.id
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
            // 搜尋欄在下方：結果往上展開。鍵盤上方放不下時（螢幕較矮、字體較大）改成可以捲動，
            // 搜尋欄與起訖站才不會被擠出畫面
            if searchFocused && !results.isEmpty {
                ViewThatFits(in: .vertical) {
                    searchResults(results)
                    ScrollView { searchResults(results) }
                        .defaultScrollAnchor(.bottom)
                        .scrollDismissesKeyboard(.never)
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

    /// 搜尋結果：最符合的在最下面（最靠近搜尋欄）
    private func searchResults(_ results: [TRANetwork.Station]) -> some View {
        VStack(spacing: 0) {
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
        }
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
        VStack(alignment: .leading, spacing: 12) {
            // 站名右側直接放「設為出發／設為抵達」；放不下時（站名長或大字體）先拿掉圖示、再縮小這一行的字，
            // 還是放不下才改到下一行：多佔一行，矮的手機就看不到班次了
            ViewThatFits(in: .horizontal) {
                titleRow(st, showsIcons: true)
                titleRow(st, showsIcons: false)
                titleRow(st, showsIcons: false).dynamicTypeSize(...DynamicTypeSize.xLarge)
                titleRow(st, showsIcons: false).dynamicTypeSize(...DynamicTypeSize.large)
                VStack(alignment: .leading, spacing: 8) {
                    HStack(spacing: 8) {
                        stationTitle(st)
                        Spacer(minLength: 4)
                        closeButton
                    }
                    assignButtons(st, showsIcons: true)
                }
            }
            departuresSection(st)
        }
        .padding(16)
        .background(RoundedRectangle(cornerRadius: 18).fill(.regularMaterial).shadow(color: .black.opacity(0.15), radius: 8, y: 2))
        .padding(.horizontal, 12)
        .padding(.bottom, 12)
        .task(id: st.id) { await departuresLoop(st) }
    }

    private func titleRow(_ st: TRANetwork.Station, showsIcons: Bool) -> some View {
        HStack(spacing: 8) {
            stationTitle(st)
            Spacer(minLength: 4)
            assignButtons(st, showsIcons: showsIcons)
            closeButton
        }
    }

    private func stationTitle(_ st: TRANetwork.Station) -> some View {
        Text(st.name)
            .font(.title2.bold())
            .lineLimit(1)
            .fixedSize()
            .accessibilityLabel("\(st.name)站")
    }

    private var closeButton: some View {
        Button { selected = nil } label: {
            Image(systemName: "xmark.circle.fill").font(.title3).foregroundStyle(.secondary)
        }
        .accessibilityLabel("關閉")
    }

    private func assignButtons(_ st: TRANetwork.Station, showsIcons: Bool) -> some View {
        HStack(spacing: 6) {
            Button { assign(st, to: .from) } label: {
                assignLabel("設為出發", systemImage: "figure.walk.departure", showsIcon: showsIcons)
            }
            .buttonStyle(.borderedProminent)
            .tint(Self.fromColor)
            .opacity(step == .from ? 1 : 0.75)
            .accessibilityLabel("設為出發站")
            .accessibilityIdentifier("tra.map.setFrom")
            Button { assign(st, to: .to) } label: {
                assignLabel("設為抵達", systemImage: "flag.checkered", showsIcon: showsIcons)
            }
            .buttonStyle(.borderedProminent)
            .tint(Self.toColor)
            .opacity(step == .to ? 1 : 0.75)
            .accessibilityLabel("設為抵達站")
            .accessibilityIdentifier("tra.map.setTo")
        }
        .font(.footnote.weight(.semibold))
        .labelStyle(.titleAndIcon)
        .buttonBorderShape(.capsule)
        .controlSize(.small)
        .lineLimit(1)
        .fixedSize()
    }

    @ViewBuilder
    private func assignLabel(_ title: String, systemImage: String, showsIcon: Bool) -> some View {
        if showsIcon { Label(title, systemImage: systemImage) } else { Text(title) }
    }

    // MARK: 接下來的班次

    /// 依行車方向分成左右兩欄（只顯示目前這一站的資料，換站時舊資料不留著）
    private func directionGroups(_ st: TRANetwork.Station) -> [TRAStationBoard.DirectionGroup] {
        guard departuresStationID == st.id else { return [] }
        let groups = TRAStationBoard.directionGroups(departures, stationID: st.id, nowMinute: TRAStationBoard.nowMinute(now)) { id in
            network?.station(id: id)?.location
        } nextLongitude: { dest in
            TRANextStationsHeading.longitude(from: st.id, toward: dest)
        } headingNames: { dest in
            TRANextStationsHeading.names(from: st.id, toward: dest)
        }
        guard departuresPartial else { return groups }
        // 第一階段：每欄只放最近的幾班，其他班次（含已開走的）等下一階段
        return groups.map { g in
            var g = g
            g.departures = Array(g.departures.prefix(Self.firstStageTrains))
            g.past = []
            return g
        }
    }

    /// 第一階段每欄先顯示幾班
    private static let firstStageTrains = 3

    /// 還在第一階段（只有時刻表、每欄只顯示最近幾班）
    private var departuresPartial: Bool { departuresStage == .timetable }

    private func departuresSection(_ st: TRANetwork.Station) -> some View {
        let groups = directionGroups(st)
        return VStack(alignment: .leading, spacing: 6) {
            if departuresDemo {
                Text("示範資料")
                    .font(.caption2.weight(.semibold))
                    .foregroundStyle(.orange)
                    .padding(.horizontal, 5).padding(.vertical, 1)
                    .overlay(Capsule().strokeBorder(Color.orange.opacity(0.7)))
            }
            Group {
                if groups.isEmpty {
                    if departuresLoading || departuresStationID != st.id {
                        HStack(spacing: 8) {
                            ProgressView().controlSize(.small)
                            Text("載入班次…").font(.caption).foregroundStyle(.secondary)
                        }
                    } else if let departuresError {
                        HStack(spacing: 8) {
                            Text(departuresError).font(.caption).foregroundStyle(.secondary).lineLimit(2)
                            Spacer()
                            Button("重試") { Task { await loadDepartures(st) } }.font(.caption.weight(.semibold))
                        }
                    } else {
                        Text("今天已無從本站開出的班次").font(.caption).foregroundStyle(.secondary)
                    }
                } else {
                    directionColumns(groups, station: st)
                    if departuresPartial {
                        HStack(spacing: 6) {
                            ProgressView().controlSize(.mini)
                            Text("載入其他班次與誤點…").font(.caption2).foregroundStyle(.secondary)
                        }
                        .frame(maxWidth: .infinity)
                        .accessibilityElement(children: .combine)
                    }
                }
            }
            .frame(minHeight: 36, alignment: .leading)
        }
        .frame(maxWidth: .infinity, alignment: .leading)
        .onGeometryChange(for: CGFloat.self) { $0.size.width } action: { columnsWidth = $0 }
        .accessibilityIdentifier("tra.map.departures")
    }

    /// 左右兩欄：每欄一個行車方向，標題固定在上方，兩欄一起捲動。
    /// 已開走的班次排在上方（淡色），一開始捲到下一班；往上滑才看得到
    /// 欄與欄之間的距離（分隔線左右各 8）
    private let columnGap: CGFloat = 17

    /// 一欄放不下「時間、月台、倒數」時（窄手機、大字級），月台移到倒數上方。
    /// 那一行本來就留給誤點班次劃掉的原定時間，列高幾乎不變。整張表用同一種排法，左右兩欄才對得齊
    private func stacksPlatform(columns: Int) -> Bool {
        guard columnsWidth > 0 else { return false }
        let visible = CGFloat(min(columns, 2))
        return (columnsWidth - columnGap * (visible - 1)) / visible < inlineRowWidth
    }

    /// 有支線的車站（例如中洲、二水）超過兩欄：一次顯示兩欄，左右滑動看其他欄
    @ViewBuilder
    private func directionColumns(_ groups: [TRAStationBoard.DirectionGroup], station st: TRANetwork.Station) -> some View {
        if groups.count > 2 {
            let width = columnsWidth > 0 ? columnsWidth : 340
            let columnWidth = max(80, (width - columnGap) / 2)
            let step = columnWidth + columnGap
            let page = min(max(0, Int((-columnsOffset / step).rounded())), groups.count - 2)
            VStack(spacing: 6) {
                ScrollView(.horizontal) {
                    columnsBody(groups, station: st, columnWidth: columnWidth)
                        .background(GeometryReader { g in
                            Color.clear.preference(key: ColumnsOffsetKey.self, value: g.frame(in: .named("tra.map.columns")).minX)
                        })
                }
                .coordinateSpace(name: "tra.map.columns")
                .scrollIndicators(.hidden)
                .scrollTargetBehavior(ColumnSnapBehavior(step: step))
                .onPreferenceChange(ColumnsOffsetKey.self) { columnsOffset = $0 }
                .modifier(HorizontalScrollOffsetReader(offset: $columnsOffset))
                .id(st.id)
                // 頁面點：看得出右邊還有支線欄
                HStack(spacing: 6) {
                    ForEach(0..<(groups.count - 1), id: \.self) { i in
                        Circle()
                            .fill(i == page ? theme.accent : Color.secondary.opacity(0.35))
                            .frame(width: 6, height: 6)
                    }
                }
                .accessibilityElement(children: .ignore)
                .accessibilityLabel("共 \(groups.count) 個方向，左右滑動切換")
            }
            .frame(maxWidth: .infinity)
        } else {
            columnsBody(groups, station: st, columnWidth: nil)
        }
    }

    /// 欄位標題與班次（columnWidth 有值時每欄固定寬度，用在可左右滑動的多欄）
    private func columnsBody(_ groups: [TRAStationBoard.DirectionGroup], station st: TRANetwork.Station,
                             columnWidth: CGFloat?) -> some View {
        let maxPast = groups.map(\.past.count).max() ?? 0
        let maxRows = maxPast + (groups.map(\.departures.count).max() ?? 0)
        let template = groups.lazy.compactMap { $0.departures.first ?? $0.past.first }.first
        let totalWidth = columnWidth.map { $0 * CGFloat(groups.count) + columnGap * CGFloat(groups.count - 1) }
        let stacksPlatform = stacksPlatform(columns: groups.count)
        return VStack(spacing: 4) {
            // 標題一行、兩行（「南下」＋「往○○」）混在一起時，下緣仍對齊同一條線
            HStack(alignment: .lastTextBaseline, spacing: 0) {
                ForEach(Array(groups.enumerated()), id: \.element.id) { index, g in
                    if index > 0 { Spacer().frame(width: columnGap, height: 0) }
                    directionHeader(g)
                        .frame(width: columnWidth)
                }
            }
            Divider()
            ScrollViewReader { proxy in
                ScrollView {
                    HStack(alignment: .top, spacing: 0) {
                        ForEach(Array(groups.enumerated()), id: \.element.id) { index, g in
                            if index > 0 { Divider().padding(.horizontal, (columnGap - 1) / 2) }
                            VStack(spacing: 0) {
                                // 已開走的班次比另一欄少時，上方補空白列，讓各欄的下一班對齊
                                if let template {
                                    ForEach(0..<(maxPast - g.past.count), id: \.self) { _ in
                                        rowTemplate(template, stacksPlatform: stacksPlatform).padding(.vertical, 4)
                                        Divider().hidden()
                                    }
                                }
                                ForEach(g.past) { d in
                                    departureRow(d, station: st, stacksPlatform: stacksPlatform, departed: true)
                                    Divider()
                                }
                                if index == 0 {
                                    Color.clear.frame(height: 0).id(upcomingAnchor)
                                }
                                if g.departures.isEmpty {
                                    Text("今天已無班次")
                                        .font(.caption).foregroundStyle(.secondary)
                                        .frame(maxWidth: .infinity, alignment: .leading)
                                        .padding(.vertical, 8)
                                }
                                ForEach(g.departures) { d in
                                    departureRow(d, station: st, stacksPlatform: stacksPlatform)
                                    if d.id != g.departures.last?.id { Divider() }
                                }
                            }
                            .frame(width: columnWidth)
                            .frame(maxWidth: columnWidth == nil ? .infinity : nil, alignment: .top)
                            .accessibilityElement(children: .contain)
                            .accessibilityLabel(g.title)
                        }
                    }
                }
                .scrollIndicators(.visible)
                .frame(maxHeight: departureListHeight)
                .fixedSize(horizontal: false, vertical: maxRows <= 2)
                .onAppear { scrollToUpcoming(proxy) }
                .onChange(of: departuresStationID) { scrollToUpcoming(proxy) }
                // 第二階段補上已開走的班次（排在上方）後，仍停在下一班
                .onChange(of: departuresPartial) { scrollToUpcoming(proxy) }
            }
        }
        .frame(width: totalWidth)
    }

    private let upcomingAnchor = "tra.map.departures.upcoming"

    /// 捲到下一班（已開走的班次留在上方）
    private func scrollToUpcoming(_ proxy: ScrollViewProxy) {
        Task { @MainActor in proxy.scrollTo(upcomingAnchor, anchor: .top) }
    }

    private func directionHeader(_ g: TRAStationBoard.DirectionGroup) -> some View {
        directionTitle(g)
        .frame(maxWidth: .infinity, alignment: .leading)
        .accessibilityElement(children: .combine)
        .accessibilityAddTraits(.isHeader)
    }

    private func directionTitle(_ g: TRAStationBoard.DirectionGroup) -> some View {
        // 「北上」「南下」與下方的「往○○・○○」同樣是綠色、同樣大小
        VStack(alignment: .leading, spacing: 0) {
            HStack(spacing: 3) {
                if let bound = g.bound {
                    Image(systemName: bound == .north ? "arrow.up" : "arrow.down")
                }
                Text(g.title)
            }
            if let sub = g.subtitle {
                Text(sub)
            }
        }
        .font(.footnote.weight(.bold))
        .foregroundStyle(theme.accent)
        .lineLimit(1)
        .minimumScaleFactor(0.75)
        .frame(maxWidth: .infinity, alignment: .leading)
    }

    /// 發車倒數「X分鐘後」，每秒重算（只重畫這段文字）；
    /// 不到 3 分鐘「進站中」、不到 2 分鐘「即將發車」（只有即將發車微微閃爍）
    private func countdown(_ d: StationDeparture) -> some View {
        TimelineView(.periodic(from: .now, by: 1)) { context in
            CountdownLabel(seconds: TRAStationBoard.secondsUntil(d, nowSecond: TRAStationBoard.nowSecond(context.date)) ?? 0)
        }
    }

    /// 窄欄位的一班車：開車時間（誤點時原定時間劃掉）與發車倒數／車種、車次與終點
    private func departureRow(_ d: StationDeparture, station st: TRANetwork.Station, stacksPlatform: Bool,
                              departed: Bool = false) -> some View {
        let delayed = d.delayedDepartureTime
        let minutes = departed ? nil : TRAStationBoard.minutesUntil(d, nowMinute: TRAStationBoard.nowMinute(now))
        return Button {
            let from = availableStations.first { $0.id == st.id } ?? st.railStation
            let destID = d.destinationID ?? ""
            let to = availableStations.first { $0.id == destID }
                ?? network?.station(id: destID)?.railStation
                ?? RailStation(id: destID, name: d.destinationName)
            onOpenTrain?(d.trip(), from, to)
        } label: {
            // 每一班都和「誤點（多一行劃掉的原定時間）」的班次一樣高，內容上下置中：
            // 左右兩欄不論哪邊有誤點，列高都一致、對得齊
            ZStack(alignment: .leading) {
                rowTemplate(d, stacksPlatform: stacksPlatform)
                rowContent(d, delayed: delayed, stacksPlatform: stacksPlatform, showsCountdown: minutes != nil, departed: departed)
                    .opacity(departed ? 0.45 : 1)
            }
            .padding(.vertical, 4)
            .contentShape(Rectangle())
        }
        .buttonStyle(.plain)
        .disabled(onOpenTrain == nil)
        .accessibilityElement(children: .combine)
        .accessibilityLabel(departureAccessibilityLabel(d, delayed: delayed, minutes: minutes, departed: departed))
        .accessibilityIdentifier("tra.map.departure.\(d.trainNo)")
    }

    private func departureAccessibilityLabel(_ d: StationDeparture, delayed: String?, minutes: Int?, departed: Bool) -> String {
        var parts: [String] = []
        let line = d.tripLine.map { "（\($0)）" } ?? ""
        parts.append("\(d.typeName) \(d.trainNo) 車次\(line)")
        parts.append("往\(d.destinationName)")
        parts.append("\(delayed ?? d.departureTime) 開車")
        if let platform = d.platform { parts.append("第 \(platform) 月台") }
        if departed { parts.append("已發車") }
        if let m = minutes { parts.append(m < 2 ? "即將發車" : m < 3 ? "進站中" : "\(m) 分後") }
        if delayed != nil { parts.append("原定 \(d.departureTime)") }
        return parts.joined(separator: "，")
    }

    /// 看不見的一列，撐出「誤點（多一行劃掉的原定時間）、有月台」班次的高度
    private func rowTemplate(_ d: StationDeparture, stacksPlatform: Bool) -> some View {
        var tallest = d
        tallest.platform = "1A"
        return rowContent(tallest, delayed: "88:88", stacksPlatform: stacksPlatform, showsCountdown: false, departed: true)
            .hidden()
            .accessibilityHidden(true)
    }

    /// 一班車的內容（開車時間與發車倒數／車種、車次與終點）
    private func rowContent(_ d: StationDeparture, delayed: String?, stacksPlatform: Bool, showsCountdown: Bool,
                            departed: Bool = false) -> some View {
        VStack(alignment: .leading, spacing: 2) {
            HStack(alignment: .lastTextBaseline, spacing: 4) {
                // 預計發車時間靠左；誤點時原定時間劃掉、以小字放在上方，下方紅字是誤點後的時間。
                // 時間一定要完整，空間不夠時縮小右邊的倒數
                DelayedTimeText(scheduled: d.departureTime, delayed: delayed, scheduledFont: .caption2, axis: .vertical)
                    .layoutPriority(2)
                // 出發月台緊接在時間後面（快到站、月台確定後才有）
                if !stacksPlatform, let platform = d.platform {
                    PlatformTag(platform: platform)
                }
                Spacer(minLength: 0)
                VStack(alignment: .trailing, spacing: 1) {
                    if stacksPlatform, let platform = d.platform {
                        PlatformTag(platform: platform)
                    }
                    if departed {
                        Text("已發車")
                            .font(.caption)
                            .foregroundStyle(.secondary)
                    } else if showsCountdown {
                        countdown(d)
                    }
                }
                .minimumScaleFactor(0.5)
            }
            .lineLimit(1)
            // 開往方向與車次同一行、靠右對齊（對齊上方的發車倒數）；空間不夠時整行一起縮小
            ShrinkingRow(spacing: 4, pinsLast: !d.destinationName.isEmpty) {
                let typeStyle = TrainTypeBadge.style(for: d.typeName)
                Text(d.typeName)
                    .font(.caption2.weight(.bold))
                    .foregroundStyle(typeStyle.foreground)
                    .padding(.horizontal, 4).padding(.vertical, 1)
                    .background(RoundedRectangle(cornerRadius: 4).fill(typeStyle.background))
                    .overlay {
                        if let border = typeStyle.border {
                            RoundedRectangle(cornerRadius: 4).strokeBorder(border, lineWidth: 1)
                        }
                    }
                Text(d.trainNo)
                    .font(.caption.weight(.semibold))
                    .monospacedDigit()
                // 走山線／海線的車次，車次後面標「山」「海」
                TripLineTag(tripLine: d.tripLine, shrinks: true)
                if !d.destinationName.isEmpty {
                    Text("往\(d.destinationName)")
                        .font(.caption)
                        .foregroundStyle(.secondary)
                }
            }
            .lineLimit(1)
            .minimumScaleFactor(0.4)
        }
        // 用自己的高度：左右兩欄會平分高度，差一點點就會讓倒數縮成最小
        .fixedSize(horizontal: false, vertical: true)
    }

    /// 載入並每分鐘更新（「幾分後」與誤點）
    private func departuresLoop(_ st: TRANetwork.Station) async {
        while !Task.isCancelled {
            await loadDepartures(st)
            try? await Task.sleep(nanoseconds: 60_000_000_000)
        }
    }

    private func loadDepartures(_ st: TRANetwork.Station) async {
        let provider = RailProviders.provider(for: .tra, demo: !settings.tdxConfigured)
        departuresLoading = true
        defer { departuresLoading = false }
        let station = availableStations.first { $0.id == st.id } ?? st.railStation
        do {
            for try await update in provider.stationDepartureStages(at: station) {
                guard !Task.isCancelled else { return }
                // 每分鐘更新時已經有這一站的完整資料：不退回「只有時刻表」的畫面（會暫時少了誤點）
                if departuresStationID == st.id, let shown = departuresStage, update.stage < shown,
                   update.stage == .timetable {
                    continue
                }
                departures = update.departures
                departuresStationID = st.id
                departuresStage = update.stage
                departuresDemo = provider.isDemo
                departuresError = nil
                now = Date()
            }
        } catch where !error.isCancellation {
            if departuresStationID != st.id { departures = []; departuresStage = nil }
            departuresStationID = st.id
            departuresError = error.userMessage
        } catch {}
    }

    // MARK: Actions

    private func select(_ st: TRANetwork.Station, zoom: Bool = false) {
        selected = st
        searchFocused = false
        query = ""
        guard zoom else { return }
        // 等地圖下方的留白換成有卡片的高度再移動：一起做的話，地圖會照舊的留白置中，車站落在卡片後面
        Task { @MainActor in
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
              var region = NearbyCamera.userRegion(user: user, stations: network.stations.map(\.location),
                                                   maxDistance: 20_000, span: NearbyCamera.traSpan,
                                                   southShift: NearbyCamera.traSouthShift) else { return false }
        centeredOnUser = true
        detail = .all
        // 直接打開離使用者最近的車站，顯示接下來的班次；地圖框住使用者與這一站（顯示在卡片上方）
        if selected == nil, picked.isEmpty, let nearest = network.nearest(to: user),
           nearest.location.distance(to: user) <= Self.autoSelectDistance {
            selected = nearest
            region = NearbyCamera.region(user: user, stations: [nearest.location], nearest: 1,
                                         maxDistance: Self.autoSelectDistance, minSpan: 12_000) ?? region
        }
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
            // 大約 33 公里寬：附近的小站也看得到（見 `StationTierLimits.tra`）
            let shift = 33_000 * NearbyCamera.traSouthShift / 111_000
            camera = .region(MKCoordinateRegion(center: CLLocationCoordinate2D(latitude: st.location.lat - shift, longitude: st.location.lon),
                                                latitudinalMeters: 33_000, longitudinalMeters: 33_000))
            detail = .all
        } else {
            camera = .region(MKCoordinateRegion(center: CLLocationCoordinate2D(latitude: 23.75, longitude: 120.95),
                                                // 依寬度決定範圍：各種螢幕都停在看得到特等站的比例尺
                                                span: MKCoordinateSpan(latitudeDelta: 1, longitudeDelta: 2.2)))
            detail = .primary
        }
    }
}

/// 出發月台的小標籤，例如「2A 月台」
private struct PlatformTag: View {
    let platform: String

    var body: some View {
        HStack(alignment: .firstTextBaseline, spacing: 1) {
            Text(platform)
                .font(.caption.weight(.bold))
                .monospacedDigit()
            Text("月台")
                .font(.system(size: 9, weight: .semibold))
        }
        .foregroundStyle(.secondary)
        .padding(.horizontal, 4)
        .padding(.vertical, 1)
        .overlay(RoundedRectangle(cornerRadius: 4).strokeBorder(Color.secondary.opacity(0.6), lineWidth: 1))
        .fixedSize()
        .layoutPriority(1)
        .accessibilityHidden(true)
    }
}

/// 車站卡片的發車倒數：X分鐘後；「進站中」「即將發車」紅字微微閃爍（開啟「減少動態效果」時不閃）
/// 多欄左右滑動時停在欄的邊界上（一次移動一欄）
private struct ColumnSnapBehavior: ScrollTargetBehavior {
    var step: CGFloat

    func updateTarget(_ target: inout ScrollTarget, context: TargetContext) {
        guard step > 0 else { return }
        target.rect.origin.x = (target.rect.minX / step).rounded() * step
    }
}

/// 左右捲動位置（iOS 18 起直接讀捲動位置；iOS 17 靠 ColumnsOffsetKey）
private struct HorizontalScrollOffsetReader: ViewModifier {
    @Binding var offset: CGFloat

    func body(content: Content) -> some View {
        if #available(iOS 18.0, *) {
            content.onScrollGeometryChange(for: CGFloat.self) { $0.contentOffset.x } action: { _, x in
                offset = -x
            }
        } else {
            content
        }
    }
}

private struct ColumnsOffsetKey: PreferenceKey {
    static let defaultValue: CGFloat = 0
    static func reduce(value: inout CGFloat, nextValue: () -> CGFloat) { value = nextValue() }
}

private struct CountdownLabel: View {
    let seconds: Int
    @Environment(\.accessibilityReduceMotion) private var reduceMotion

    var body: some View {
        let state = TRAStationBoard.Countdown(seconds: seconds)
        let text = Text(state.text)
            .font(.caption.weight(.semibold))
            .monospacedDigit()
            .foregroundStyle(seconds <= 180 ? Color.etaRed : .secondary)
        // 只有「即將發車」微微閃爍；「進站中」不閃
        if state == .departing, !reduceMotion {
            text
                .id(state.text)
                .phaseAnimator([1.0, 0.35]) { content, opacity in
                    content.opacity(opacity)
                } animation: { _ in
                    .easeInOut(duration: 0.8)
                }
        } else {
            text.contentTransition(.numericText(countsDown: true))
                .animation(.default, value: state.text)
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
