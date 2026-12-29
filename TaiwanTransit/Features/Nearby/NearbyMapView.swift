import SwiftUI
import MapKit

@MainActor
@Observable
final class NearbyMapModel {
    var stations: [NearbyStation] = []
    var isLoading = false
    var error: String?
    private(set) var center: GeoPoint?
    @ObservationIgnored private var generation = 0

    func load(around point: GeoPoint, force: Bool = false) async {
        if !force, let c = center, c.distance(to: point) < 120, !stations.isEmpty { return }
        center = point
        // 只採用最後一次請求的結果：較早發出（例如打開時預設的臺北車站範圍）但較晚回來的結果不能蓋掉使用者附近的站牌
        generation += 1
        let current = generation
        isLoading = true
        defer { if current == generation { isLoading = false } }
        do {
            let result = try await BusProviders.default.nearbyStations(around: point, radius: DirectBusRoutes.loadRadius)
            guard current == generation else { return }
            stations = result
            error = nil
        } catch where !error.isCancellation {
            guard current == generation else { return }
            self.error = error.userMessage
        } catch {}
    }
}

/// 站牌地圖：附近站牌、搜尋地點、規劃路線到目的地、選起訖站查直達公車。
/// 每個站位的站名直接標在地圖上（像捷運圖的站名：文字加描邊，不用方塊）；
/// 站名依螢幕位置自動放在站點的上下左右，盡量不互相遮住，所有站名都會顯示。
/// 只有站點圖示可以點；站名不攔手勢，在站名上拖曳、縮放地圖都不受影響。
struct NearbyMapView: View {
    @Environment(LocationManager.self) private var location
    @Environment(AppRouter.self) private var router
    @Environment(AppSettings.self) private var settings
    @Environment(\.theme) private var theme
    @Environment(\.dismiss) private var dismiss

    @State private var model = NearbyMapModel()
    @State private var mapTracker = MapCameraTracker()
    @Namespace private var mapScope
    @State private var camera: MapCameraPosition = .region(Self.region(around: .taipeiMainStation))
    /// 已經以使用者位置為中心（打開時定位還沒到，等定位到了再移過去，只做一次）
    @State private var centeredOnUser = false
    /// 打開地圖的時間：定位晚到時，只在剛打開的幾秒內自動移過去，避免打斷使用者自己移動地圖
    @State private var openedAt: Date?
    /// 打開時的範圍（公尺）：以使用者為中心，看得到附近站牌（站牌抓 500 公尺內）
    private static let openingSpan: CLLocationDistance = 1_000

    private static func region(around point: GeoPoint) -> MKCoordinateRegion {
        MKCoordinateRegion(center: point.coordinate, latitudinalMeters: openingSpan, longitudinalMeters: openingSpan)
    }
    /// 每個站位標籤放在哪一側
    @State private var labelSides: [String: NearbyLabelLayout.Side] = [:]
    @State private var mapSize: CGSize = .zero
    /// 目前地圖範圍（只畫這附近的捷運、臺鐵路網）
    @State private var visibleRegion: MKCoordinateRegion?
    /// 要顯示站名的捷運、臺鐵車站（規則同 YouBike 地圖，見 `StationNameLayout`）
    @State private var transitNames: Set<String> = []
    /// 捷運車站編號牌的大小（太擠或壓到公車站點時縮成沒有字的小長方形）
    @State private var metroBadges: [String: MetroBadgeSize] = [:]
    /// 上方搜尋列、下方分頁列蓋住的高度（站名避開這些區域）
    private static let topCovered: CGFloat = 150
    private static let bottomCovered: CGFloat = 100
    @State private var searchText = ""
    @State private var searchResults: [MKMapItem] = []
    @State private var destination: MKMapItem?
    @State private var showDirections = false
    /// 「起訖站」選站中（nil＝平常模式，點站牌看到站時間）
    @State private var stopPair: StopPairSelection?
    @State private var stopPairHeight: CGFloat = 0
    @FocusState private var searchFocused: Bool

    var body: some View {
        ZStack(alignment: .top) {
            MapReader { proxy in
                Map(position: $camera, scope: mapScope) {
                    // 捷運、臺鐵路網（跟 YouBike 地圖一樣）：只畫畫面附近的線段與車站
                    if let region = visibleRegion {
                        ForEach(NearbyTransitLayer.segments(in: region)) { seg in
                            MapPolyline(coordinates: seg.coordinates)
                                .stroke(seg.color, style: StrokeStyle(lineWidth: seg.width, lineCap: .round, lineJoin: .round))
                        }
                    }
                    // 目前位置：在路網線條上面、所有站點下面
                    UserLocationMapContent(location: location, tracker: mapTracker)
                    if let region = visibleRegion {
                        ForEach(NearbyTransitLayer.marks(in: region)) { mark in
                            Annotation("", coordinate: mark.point.coordinate, anchor: .center) {
                                NearbyTransitMarkView(mark: mark, badgeSize: metroBadges[mark.id] ?? .mini,
                                                      showsName: transitNames.contains(mark.id))
                            }
                            .annotationTitles(.hidden)
                        }
                    }
                    ForEach(shownStations) { s in
                        Annotation("", coordinate: s.location.coordinate, anchor: .center) {
                            NearbyStationAnnotation(station: s, side: labelSides[s.id] ?? .top, role: stopPair?.role(of: s)) {
                                tap(s)
                            }
                        }
                        .annotationTitles(.hidden)
                    }
                    if let d = destination {
                        Marker(d.name ?? "目的地", systemImage: "flag.fill", coordinate: d.placemark.coordinate)
                            .tint(.red)
                    }
                }
                .mapStyle(.standard(pointsOfInterest: .excludingAll))
                .mapControls {
                    MapCompass()
                }
                .onMapCameraChange(frequency: .onEnd) { context in
                    visibleRegion = context.region
                    layoutLabels(proxy)
                    Task { await model.load(around: GeoPoint(context.region.center)) }
                }
                .onMapCameraChange(frequency: .continuous) { context in
                    mapTracker.update(heading: context.camera.heading)
                }
                .onChange(of: model.stations) { _, _ in layoutLabels(proxy) }
                .onChange(of: stopPair) { _, _ in layoutLabels(proxy) }
                .onChange(of: stopPairHeight) { _, _ in layoutLabels(proxy) }
                .dismissesKeyboardOnTap()
                .background(GeometryReader { geo in
                    Color.clear
                        .onAppear { mapSize = geo.size }
                        .onChange(of: geo.size) { _, size in mapSize = size }
                })
                // 指北針放在搜尋列下方（定位鈕在右下角，見 bottomBar）
                .safeAreaPadding(.top, 124)
                .ignoresSafeArea()
            }

            HStack(alignment: .top, spacing: 8) {
                CircleIconButton(systemName: "chevron.left", size: 46) { dismiss() }
                    .accessibilityLabel("返回")
                VStack(spacing: 8) {
                    searchBar
                    if searchFocused && !searchResults.isEmpty {
                        searchResultsList
                    }
                }
            }
            .padding(.horizontal, 12)
            .padding(.top, 6)

            bottomBar
                .frame(maxHeight: .infinity, alignment: .bottom)
                .padding(.horizontal, 16)
                .padding(.bottom, 12)
        }
        .mapScope(mapScope)
        .toolbar(.hidden, for: .navigationBar)
        .onAppear {
            guard openedAt == nil else { return }
            openedAt = Date()
            location.start()
            // 已經知道使用者在哪：直接以使用者為中心
            if location.location != nil { centerOnUser(animated: false) }
        }
        .onChange(of: location.location) { _, _ in
            // 打開時還沒定位到：定位一到就移到使用者這裡（只做一次，且使用者還沒搜尋地點）
            guard !centeredOnUser, destination == nil,
                  let openedAt, Date().timeIntervalSince(openedAt) < 8 else { return }
            centerOnUser(animated: true)
        }
        .task {
            // 定位還沒到：先顯示預設位置附近的站牌
            if !centeredOnUser { await model.load(around: location.effectiveLocation) }
        }
        .confirmationDialog("規劃路線到目的地", isPresented: $showDirections, titleVisibility: .visible) {
            Button("Apple 地圖（大眾運輸）") { openAppleMaps() }
            Button("Google 地圖") { openGoogleMaps() }
            Button("清除目的地", role: .destructive) { destination = nil; searchText = "" }
        }
    }

    /// 要畫的站位：附近站牌，加上已選好、但地圖移走後不在附近清單裡的起訖站
    private var shownStations: [NearbyStation] {
        guard let stopPair else { return model.stations }
        return model.stations + [stopPair.from, stopPair.to].compactMap { $0 }.filter { chosen in
            !model.stations.contains { $0.isSameStation(as: chosen) }
        }
    }

    /// 點站牌：平常打開到站時間；選起訖站時放進起點或終點，兩站都選好就查詢
    private func tap(_ station: NearbyStation) {
        guard stopPair != nil else { return router.push(.station(station)) }
        if stopPair?.pick(station) == true { searchStopPair() }
    }

    private func searchStopPair() {
        guard let pair = stopPair?.pair else { return }
        router.push(.stopPair(from: pair.from, to: pair.to))
    }

    /// 依目前畫面上各站位的位置重新安排標籤（近的站位優先選位置）。
    private func layoutLabels(_ proxy: MapProxy) {
        let items: [NearbyLabelLayout.Item] = shownStations
            .sorted { $0.distance < $1.distance }
            .compactMap { s in
                guard let point = proxy.convert(s.location.coordinate, to: .local) else { return nil }
                return NearbyLabelLayout.Item(id: s.id, point: point, size: NearbyLabelLayout.labelSize(for: s))
            }
        // 避開：上方搜尋列、下方分頁列、目前位置的藍點；也盡量不要超出畫面
        var obstacles: [CGRect] = []
        if mapSize != .zero {
            obstacles.append(CGRect(x: 0, y: 0, width: mapSize.width, height: Self.topCovered))
            let bottom = Self.bottomCovered + stopPairHeight
            obstacles.append(CGRect(x: 0, y: mapSize.height - bottom, width: mapSize.width, height: bottom))
        }
        if let here = location.location, let p = proxy.convert(here.coordinate, to: .local) {
            obstacles.append(CGRect(x: p.x - 14, y: p.y - 14, width: 28, height: 28))
        }
        // 捷運、臺鐵站名：同 YouBike 地圖的規則挑出不重疊的，並避開公車站點圖示
        if let region = visibleRegion {
            let all = NearbyTransitLayer.marks(in: region)
            let pins = items.map {
                CGRect(x: $0.point.x - NearbyLabelLayout.pinSize / 2, y: $0.point.y - NearbyLabelLayout.pinSize / 2,
                       width: NearbyLabelLayout.pinSize, height: NearbyLabelLayout.pinSize)
            }
            let badges = MetroBadgeController.place(all.compactMap { mark in
                guard let content = mark.badge, let p = proxy.convert(mark.point.coordinate, to: .local) else { return nil }
                return (mark.id, p, content)
            }, size: .small, avoiding: pins)
            metroBadges = badges.mapValues(\.size)
            let marks = all.map { mark -> TransitStationMark in
                var copy = mark
                if mark.badge != nil { copy.badgeHeight = badges[mark.id]?.rect.height ?? mark.size }
                return copy
            }
            let shown = StationNameLayout.place(marks.filter(\.showsName).map(\.nameCandidate), in: region, avoiding: pins) {
                proxy.convert($0.coordinate, to: .local)
            }
            transitNames = Set(shown.map(\.id))
            // 公車站名避開車站圓點與顯示出來的站名
            for mark in marks {
                guard let p = proxy.convert(mark.point.coordinate, to: .local) else { continue }
                obstacles.append(contentsOf: NearbyTransitMarkView.rects(for: mark, at: p, showsName: transitNames.contains(mark.id)))
            }
        } else {
            transitNames = []
        }
        labelSides = NearbyLabelLayout.place(items, bounds: mapSize == .zero ? nil : CGRect(origin: .zero, size: mapSize),
                                             obstacles: obstacles)
    }

    // MARK: Bottom（規劃路線；出錯或附近沒有站牌時才顯示說明）

    private var bottomBar: some View {
        VStack(spacing: 8) {
            HStack {
                if stopPair == nil { stopPairButton }
                Spacer(minLength: 0)
                MapLocationButton(scope: mapScope)
            }
            if destination != nil {
                Button { showDirections = true } label: {
                    Label("規劃路線到目的地", systemImage: "arrow.triangle.turn.up.right.diamond.fill")
                        .font(.subheadline.weight(.semibold))
                        .foregroundStyle(.white)
                        .padding(.horizontal, 16)
                        .padding(.vertical, 10)
                        .background(Capsule().fill(theme.accent).shadow(radius: 3))
                }
            }
            if let problem = problemText {
                HStack(spacing: 10) {
                    Text(problem)
                        .font(.caption)
                        .foregroundStyle(.secondary)
                        .lineLimit(2)
                    Button("重試") {
                        Task { await model.load(around: model.center ?? location.effectiveLocation, force: true) }
                    }
                    .font(.caption.weight(.semibold))
                }
                .padding(.horizontal, 14)
                .padding(.vertical, 8)
                .background(Capsule().fill(.regularMaterial).shadow(color: .black.opacity(0.15), radius: 6, y: 2))
            }
            if let current = stopPair {
                StopPairPanel(selection: Binding(get: { stopPair ?? current }, set: { stopPair = $0 }),
                              onSearch: searchStopPair, onClose: { stopPair = nil })
                    .reportsHeight(to: $stopPairHeight)
            }
        }
    }

    /// 進入選站模式
    private var stopPairButton: some View {
        Button {
            searchFocused = false
            stopPair = StopPairSelection()
        } label: {
            Label("起訖站", systemImage: "arrow.left.arrow.right")
                .font(.subheadline.weight(.semibold))
                .foregroundStyle(theme.accent)
                .padding(.horizontal, 16)
                .frame(minHeight: MapControlStyle.buttonSize)
                .background(Capsule().fill(.regularMaterial).shadow(color: .black.opacity(0.12), radius: 4, y: 1))
        }
        .buttonStyle(.plain)
        .accessibilityHint("選起點和終點，查直達的公車")
        .accessibilityIdentifier("nearby.stopPair")
    }

    /// 載入失敗或附近沒有站牌時的說明；正常時不顯示任何東西
    private var problemText: String? {
        guard model.stations.isEmpty, !model.isLoading else { return nil }
        if let error = model.error { return error }
        guard model.center != nil else { return nil }
        return settings.tdxConfigured ? "附近 500 公尺內沒有站牌，移動地圖查看其他地方" : "附近沒有站牌（免金鑰模式只涵蓋臺北市聯營公車）"
    }

    // MARK: Search

    private var searchBar: some View {
        HStack(spacing: 8) {
            Image(systemName: destination == nil ? "magnifyingglass" : "flag.fill")
                .foregroundStyle(destination == nil ? Color.secondary : Color.red)
            TextField("搜尋地點、地標", text: $searchText)
                .focused($searchFocused)
                .submitLabel(.search)
                .onSubmit { Task { await runSearch() } }
            if !searchText.isEmpty {
                Button {
                    searchText = ""
                    searchResults = []
                    destination = nil
                } label: { Image(systemName: "xmark").foregroundStyle(.secondary) }
                .accessibilityLabel("清除搜尋")
            }
            if destination != nil {
                Divider().frame(height: 22)
                Button { showDirections = true } label: {
                    Image(systemName: "arrow.triangle.turn.up.right.diamond").foregroundStyle(theme.accent)
                }
                .accessibilityLabel("規劃路線")
            }
        }
        .padding(.horizontal, 12)
        .frame(height: 46)
        .background(RoundedRectangle(cornerRadius: 12).fill(.regularMaterial).shadow(color: .black.opacity(0.12), radius: 6, y: 2))
        .task(id: searchText) {
            guard searchFocused, searchText.trimmed.count >= 2 else { return }
            try? await Task.sleep(nanoseconds: 350_000_000)
            await runSearch()
        }
    }

    private var searchResultsList: some View {
        VStack(spacing: 0) {
            ForEach(Array(searchResults.prefix(6).enumerated()), id: \.offset) { _, item in
                Button { select(item) } label: {
                    VStack(alignment: .leading, spacing: 2) {
                        Text(item.name ?? "").font(.subheadline.weight(.medium)).foregroundStyle(.primary)
                        if let address = item.placemark.title {
                            Text(address).font(.caption).foregroundStyle(.secondary).lineLimit(1)
                        }
                    }
                    .frame(maxWidth: .infinity, alignment: .leading)
                    .padding(.horizontal, 14)
                    .padding(.vertical, 9)
                    .contentShape(Rectangle())
                }
                .buttonStyle(.plain)
                Divider()
            }
        }
        .background(RoundedRectangle(cornerRadius: 12).fill(.regularMaterial))
    }

    /// 以使用者位置為中心，載入使用者附近的站牌
    private func centerOnUser(animated: Bool) {
        guard let user = location.location else { return }
        centeredOnUser = true
        if animated {
            withAnimation { camera = .region(Self.region(around: user)) }
        } else {
            camera = .region(Self.region(around: user))
        }
        Task { await model.load(around: user, force: true) }
    }

    private func runSearch() async {
        let q = searchText.trimmed
        guard !q.isEmpty else { return }
        let request = MKLocalSearch.Request()
        request.naturalLanguageQuery = q
        let center = model.center ?? location.effectiveLocation
        request.region = MKCoordinateRegion(center: center.coordinate, latitudinalMeters: 60_000, longitudinalMeters: 60_000)
        if let response = try? await MKLocalSearch(request: request).start() {
            searchResults = response.mapItems
        }
    }

    private func select(_ item: MKMapItem) {
        destination = item
        searchText = item.name ?? searchText
        searchResults = []
        searchFocused = false
        let coordinate = item.placemark.coordinate
        withAnimation {
            camera = .region(MKCoordinateRegion(center: CLLocationCoordinate2D(latitude: coordinate.latitude - 0.002, longitude: coordinate.longitude),
                                                latitudinalMeters: 1200, longitudinalMeters: 1200))
        }
        Task { await model.load(around: GeoPoint(coordinate), force: true) }
    }

    private func openAppleMaps() {
        destination?.openInMaps(launchOptions: [MKLaunchOptionsDirectionsModeKey: MKLaunchOptionsDirectionsModeTransit])
    }

    private func openGoogleMaps() {
        guard let c = destination?.placemark.coordinate else { return }
        let app = URL(string: "comgooglemaps://?daddr=\(c.latitude),\(c.longitude)&directionsmode=transit")!
        if UIApplication.shared.canOpenURL(app) {
            UIApplication.shared.open(app)
        } else if let web = URL(string: "https://www.google.com/maps/dir/?api=1&destination=\(c.latitude),\(c.longitude)&travelmode=transit") {
            UIApplication.shared.open(web)
        }
    }

}

/// 地圖上的站位：可點的站點圖示＋站名。站名用 overlay 畫在圖示外面（不佔標註的點擊範圍），
/// 依 `side` 放在圖示的上下左右。
struct NearbyStationAnnotation: View {
    let station: NearbyStation
    let side: NearbyLabelLayout.Side
    /// 選為起點、終點時改成綠色「起」、紅色「迄」
    var role: StopPairSelection.Role?
    let onTap: () -> Void

    var body: some View {
        let size = NearbyLabelLayout.labelSize(for: station)
        Button(action: onTap) {
            symbol
                .foregroundStyle(.white)
                .frame(width: NearbyLabelLayout.pinSize, height: NearbyLabelLayout.pinSize)
                .background(Circle().fill(role?.color ?? Color(uiColor: .darkGray)))
                .overlay(Circle().strokeBorder(.white, lineWidth: 2))
                .scaleEffect(role == nil ? 1 : 1.25)
                .shadow(color: .black.opacity(0.25), radius: 2, y: 1)
        }
        .buttonStyle(.plain)
        .overlay {
            NearbyStationName(name: station.name)
                .fixedSize()
                .offset(NearbyLabelLayout.offset(side: side, labelSize: size))
                .allowsHitTesting(false)
        }
        .accessibilityLabel("\(role.map { "\($0.title)，" } ?? "")\(station.name)，\(station.signCount) 個站牌，\(station.stops.count) 條路線")
    }

    @ViewBuilder
    private var symbol: some View {
        if let role {
            Text(role.badge).font(.system(size: 11, weight: .bold))
        } else {
            Image(systemName: "bus.fill").font(.system(size: 10, weight: .bold))
        }
    }
}

/// 站名：像地圖／捷運圖的地名，文字加一圈背景色描邊，不用方塊
struct NearbyStationName: View {
    let name: String
    var size: CGFloat = NearbyLabelLayout.nameFontSize
    var weight: Font.Weight = .semibold
    var color: Color = .primary

    var body: some View {
        let text = Text(name).font(.system(size: size, weight: weight))
        ZStack {
            // 描邊：背景色往八個方向各偏 1pt
            ForEach(0..<8, id: \.self) { i in
                let angle = Double(i) * .pi / 4
                text.foregroundStyle(Color(uiColor: .systemBackground))
                    .offset(x: cos(angle) * 1.2, y: sin(angle) * 1.2)
            }
            text.foregroundStyle(color)
        }
    }
}

/// 臺鐵車站：白底圓點加深藍外框；捷運車站：帶圓角的編號牌。站名在下方（樣式同 YouBike 地圖）。不能點、不攔手勢。
struct NearbyTransitMarkView: View {
    let mark: TransitStationMark
    var badgeSize: MetroBadgeSize = .mini
    var showsName = false

    var body: some View {
        marker
            .allowsHitTesting(false)
            .accessibilityHidden(true)
    }

    @ViewBuilder
    private var marker: some View {
        if let badge = mark.badge {
            Image(uiImage: MetroBadgeRenderer.image(badge, size: badgeSize))
                .stationName(showsName ? mark.name : nil, dotSize: MetroBadgeRenderer.size(of: badge, badgeSize).height)
        } else {
            Circle()
                .fill(.white)
                .overlay(Circle().strokeBorder(mark.ring, lineWidth: mark.ringWidth))
                .frame(width: mark.size, height: mark.size)
                .stationName(showsName ? mark.name : nil, dotSize: mark.size)
        }
    }

    /// 圓點與站名在螢幕上佔的範圍（公車站名避開這些地方）
    static func rects(for mark: TransitStationMark, at p: CGPoint, showsName: Bool) -> [CGRect] {
        let size = mark.markerHeight
        var rects = [CGRect(x: p.x - size / 2, y: p.y - size / 2, width: size, height: size)]
        if showsName {
            rects.append(StationNameStyle.rect(name: mark.name, dotSize: size, at: p))
        }
        return rects
    }
}

/// 疊在附近站牌地圖上的捷運、臺鐵路網（App 內建路網，跟 YouBike 地圖同一份資料）。
/// SwiftUI 地圖每條線都是一個圖層，全台路網一次畫上去會很卡，所以只畫目前畫面附近的線段與車站；
/// 地圖縮得很小（範圍超過 `maxSpan`）時不畫。
enum NearbyTransitLayer {
    struct Segment: Identifiable {
        let id: Int
        let coordinates: [CLLocationCoordinate2D]
        let color: Color
        let width: CGFloat
        let minLat: Double, maxLat: Double, minLon: Double, maxLon: Double
    }

    /// 地圖範圍（緯度跨度）超過這個值就不畫路網
    static let maxSpan = 0.25

    static let segments: [Segment] = {
        var result: [Segment] = []
        func add(_ points: [GeoPoint], color: Color, width: CGFloat) {
            guard points.count >= 2 else { return }
            let lats = points.map(\.lat), lons = points.map(\.lon)
            result.append(Segment(id: result.count, coordinates: points.map(\.coordinate), color: color, width: width,
                                  minLat: lats.min()!, maxLat: lats.max()!, minLon: lons.min()!, maxLon: lons.max()!))
        }
        for line in TRANetwork.shared?.lines ?? [] {
            for seg in line.segments {
                add(seg, color: Color(hex: line.color).opacity(0.85), width: line.main ? 3.5 : 2.5)
            }
        }
        for system in MetroNetwork.loadBundled()?.systems ?? [] {
            for line in system.lines {
                for (color, segments) in line.styledPaths {
                    for seg in segments { add(seg, color: Color(lineColor: color).opacity(0.85), width: 4) }
                }
            }
        }
        return result
    }()

    /// 畫面範圍往外擴一倍（拖曳時邊緣也有線）
    private static func bounds(_ region: MKCoordinateRegion) -> (minLat: Double, maxLat: Double, minLon: Double, maxLon: Double)? {
        guard region.span.latitudeDelta <= maxSpan else { return nil }
        let dLat = region.span.latitudeDelta, dLon = region.span.longitudeDelta
        return (region.center.latitude - dLat, region.center.latitude + dLat,
                region.center.longitude - dLon, region.center.longitude + dLon)
    }

    static func segments(in region: MKCoordinateRegion) -> [Segment] {
        guard let b = bounds(region) else { return [] }
        return segments.filter { $0.maxLat >= b.minLat && $0.minLat <= b.maxLat && $0.maxLon >= b.minLon && $0.minLon <= b.maxLon }
    }

    static func marks(in region: MKCoordinateRegion) -> [TransitStationMark] {
        guard let b = bounds(region) else { return [] }
        return TransitStationMark.all.filter {
            $0.point.lat >= b.minLat && $0.point.lat <= b.maxLat && $0.point.lon >= b.minLon && $0.point.lon <= b.maxLon
        }
    }
}

/// 站名的擺放：每個站名試上、下、右、左四個位置，選跟已放好的站名與其他站點重疊最少的；
/// 近的站位先選。不會隱藏任何站名（真的擠不下時選重疊最少的位置）。
enum NearbyLabelLayout {
    enum Side: CaseIterable, Hashable { case top, bottom, right, left }

    struct Item {
        var id: String
        var point: CGPoint
        var size: CGSize
    }

    static let pinSize: CGFloat = 22
    static let gap: CGFloat = 2
    static let nameFontSize: CGFloat = 12
    static let labelHeight: CGFloat = 16

    /// 估計站名大小（中文字約一個字寬、英數約半個字寬，加上描邊）
    nonisolated static func labelSize(for station: NearbyStation) -> CGSize {
        let width = station.name.reduce(0) { $0 + ($1.isASCII ? nameFontSize * 0.6 : nameFontSize) }
        return CGSize(width: ceil(width) + 4, height: labelHeight)
    }

    /// 站名中心相對站點中心的位移
    nonisolated static func offset(side: Side, labelSize: CGSize) -> CGSize {
        let half = pinSize / 2
        switch side {
        case .top: return CGSize(width: 0, height: -(half + gap + labelSize.height / 2))
        case .bottom: return CGSize(width: 0, height: half + gap + labelSize.height / 2)
        case .right: return CGSize(width: half + gap + labelSize.width / 2, height: 0)
        case .left: return CGSize(width: -(half + gap + labelSize.width / 2), height: 0)
        }
    }

    /// 站名在螢幕上的位置（站點在 `point`）
    nonisolated static func labelRect(at point: CGPoint, size: CGSize, side: Side) -> CGRect {
        let o = offset(side: side, labelSize: size)
        return CGRect(x: point.x + o.width - size.width / 2, y: point.y + o.height - size.height / 2,
                      width: size.width, height: size.height)
    }

    /// `items` 依優先順序（先放的先選位置）。`bounds` 外與 `obstacles` 內的部分都算重疊。
    nonisolated static func place(_ items: [Item], bounds: CGRect? = nil, obstacles: [CGRect] = []) -> [String: Side] {
        let pins = items.map { CGRect(x: $0.point.x - pinSize / 2, y: $0.point.y - pinSize / 2, width: pinSize, height: pinSize) }
        var placed: [CGRect] = []
        var result: [String: Side] = [:]
        for (index, item) in items.enumerated() {
            var best: (side: Side, overlap: CGFloat)?
            for side in Side.allCases {
                let rect = labelRect(at: item.point, size: item.size, side: side)
                var overlap: CGFloat = 0
                for other in placed { overlap += area(rect.intersection(other)) }
                for (j, pin) in pins.enumerated() where j != index { overlap += area(rect.intersection(pin)) }
                for o in obstacles { overlap += area(rect.intersection(o)) }
                if let bounds { overlap += area(rect) - area(rect.intersection(bounds)) }
                if overlap == 0 { best = (side, 0); break }
                if best == nil || overlap < best!.overlap { best = (side, overlap) }
            }
            let side = best?.side ?? .top
            result[item.id] = side
            placed.append(labelRect(at: item.point, size: item.size, side: side))
        }
        return result
    }

    private nonisolated static func area(_ r: CGRect) -> CGFloat {
        r.isNull || r.isEmpty ? 0 : r.width * r.height
    }
}
