import SwiftUI
import MapKit

/// 捷運路線圖：台北、桃園機捷、台中、高雄。
struct MetroView: View {
    @Environment(\.theme) private var theme
    @Environment(AppSettings.self) private var settings
    @Environment(LocationManager.self) private var location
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
    @AppStorage("metro.system") private var systemID = "TRTC"
    @State private var selected: MetroStation?
    @AppStorage("metro.showList") private var showList = false
    @State private var camera: MapCameraPosition = .automatic
    @State private var origin = MetroOriginModel()
    /// 車站浮動卡片是否顯示（關掉卡片後，地圖上到各站的時間／票價仍保留）
    @State private var showCard = false
    /// 目前在地圖上不互相重疊、可以顯示時間／票價標籤的車站
    @State private var visibleLabels: Set<String> = []
    @State private var mapTracker = MapCameraTracker()


    private var system: MetroSystem? {
        network?.systems.first { $0.id == systemID } ?? network?.systems.first
    }

    /// 已合併的路網（例如舊設定存的是「桃園機捷」）會落到合併後的路網
    private var currentSystemID: String? { system?.id }

    var body: some View {
        VStack(spacing: 0) {
            header
            if let system {
                ZStack(alignment: .bottom) {
                    if showList {
                        MetroLineListView(system: system, origin: origin) { selectStation($0) }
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
        .onChange(of: systemID) { _, _ in
            selected = nil
            positionCamera(animated: true)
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
        if let current = selected, current.name == station.name {
            withAnimation(.spring(response: 0.35, dampingFraction: 0.86)) { showCard = true }
        } else {
            selected = station
        }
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
            .transition(.move(edge: .bottom).combined(with: .opacity))
        }
    }

    private var header: some View {
        HStack(spacing: 8) {
            ScrollView(.horizontal, showsIndicators: false) {
                HStack(spacing: 6) {
                    ForEach(network?.systems ?? []) { s in
                        Button { systemID = s.id } label: {
                            Text(s.name)
                                .font(.subheadline.weight(s.id == currentSystemID ? .semibold : .regular))
                                .foregroundStyle(s.id == currentSystemID ? theme.accent : .white)
                                .padding(.horizontal, 12)
                                .padding(.vertical, 7)
                                .background(Capsule().fill(s.id == currentSystemID ? Color.white : Color.white.opacity(0.18)))
                        }
                        .buttonStyle(.plain)
                        .accessibilityIdentifier("metro.\(s.id)")
                    }
                }
                .padding(.horizontal, 12)
            }
            Button { withAnimation { showList.toggle() } } label: {
                Image(systemName: showList ? "map" : "list.bullet")
                    .font(.system(size: 17, weight: .semibold))
                    .foregroundStyle(.white)
                    .frame(width: 38, height: 34)
            }
            .accessibilityLabel(showList ? "地圖模式" : "列表模式")
            .padding(.trailing, 6)
        }
        .padding(.vertical, 10)
        .background(theme.gradient.ignoresSafeArea(edges: .top))
    }

    private func mapView(_ system: MetroSystem) -> some View {
        let layout = MetroMapLayout.cached(for: system)
        return MapReader { proxy in
            Map(position: $camera) {
                ForEach(system.lines) { line in
                    ForEach(Array(line.segments.enumerated()), id: \.offset) { _, segment in
                        MapPolyline(coordinates: segment.map(\.coordinate))
                            .stroke(Color(lineColor: line.color), style: StrokeStyle(lineWidth: 4.5, lineCap: .round, lineJoin: .round))
                    }
                }
                // 月台相距較遠的轉乘站：以轉乘通道連接各線的站點
                ForEach(layout.links) { link in
                    MapPolyline(coordinates: link.points.map(\.coordinate))
                        .stroke(Color.black.opacity(0.7), style: StrokeStyle(lineWidth: 7, lineCap: .round, lineJoin: .round))
                    MapPolyline(coordinates: link.points.map(\.coordinate))
                        .stroke(Color.white, style: StrokeStyle(lineWidth: 3, lineCap: .round, lineJoin: .round))
                }
                ForEach(layout.dots) { dot in
                    // anchor .center：圓點中心正好落在路線中心線上；標籤以 overlay 浮在上方，不影響對齊
                    Annotation(dot.isPrimary ? dot.name : "", coordinate: dot.point.coordinate, anchor: .center) {
                        MetroStationDot(colors: dot.lineColors.map { Color(lineColor: $0) },
                                        isInterchange: dot.isInterchange,
                                        isSelected: selected?.name == dot.name)
                            .overlay(alignment: .top) {
                                if dot.isPrimary, visibleLabels.contains(dot.name),
                                   let station = system.station(dot.id), let value = origin.label(for: station) {
                                    MetroValueBubble(text: value, isOrigin: origin.isOrigin(station), accent: theme.accent)
                                        .alignmentGuide(.top) { $0[.bottom] - 4 }
                                }
                            }
                            .onTapGesture {
                                if let station = system.station(dot.id) { selectStation(station) }
                            }
                            .accessibilityLabel(dot.name)
                    }
                    .annotationTitles(dot.isPrimary ? .automatic : .hidden)
                }
                UserAnnotation {
                    UserHeadingAnnotation(location: location, tracker: mapTracker)
                }
            }
            .mapStyle(.standard(emphasis: .muted, pointsOfInterest: .excludingAll))
            // 點地圖空白處：先關卡片，再點一次清除出發站
            .onTapGesture { handleBackgroundTap() }
            .mapControls {
                MapUserLocationButton()
                MapCompass()
            }
            .onMapCameraChange(frequency: .onEnd) { _ in updateVisibleLabels(proxy, system) }
            .onMapCameraChange(frequency: .continuous) { context in
                mapTracker.update(heading: context.camera.heading)
            }
            .onChange(of: origin.origin?.id) { _, _ in updateVisibleLabels(proxy, system) }
            .onChange(of: origin.mode) { _, _ in updateVisibleLabels(proxy, system) }
            .onChange(of: origin.tdxFares.count) { _, _ in updateVisibleLabels(proxy, system) }
        }
    }

    /// 依畫面位置挑出不重疊的標籤：出發站優先，其次轉乘站與端點站，再依離出發站的站數由近到遠。
    private func updateVisibleLabels(_ proxy: MapProxy, _ system: MetroSystem) {
        guard origin.origin != nil else {
            visibleLabels = []
            return
        }
        let layout = MetroMapLayout.cached(for: system)
        var keyStations = Set(layout.dots.filter(\.isInterchange).map(\.name))
        for line in system.lines {
            for branch in line.branches {
                for sid in [branch.first, branch.last].compactMap({ $0 }) {
                    if let name = system.station(sid)?.name { keyStations.insert(name) }
                }
            }
        }
        let primaries: [(dot: MetroMapLayout.Dot, station: MetroStation)] = layout.dots.compactMap { dot in
            guard dot.isPrimary, let st = system.station(dot.id) else { return nil }
            return (dot, st)
        }
        func priority(_ s: MetroStation) -> (Int, Int) {
            if origin.isOrigin(s) { return (0, 0) }
            let stops = origin.destinations[s.name]?.stops ?? 999
            return (keyStations.contains(s.name) ? 1 : 2, stops)
        }
        var accepted: [CGRect] = []
        var result = Set<String>()
        for (dot, station) in primaries.sorted(by: { priority($0.station) < priority($1.station) }) {
            guard let text = origin.label(for: station),
                  let point = proxy.convert(dot.point.coordinate, to: .local) else { continue }
            let size = MetroValueBubble.estimatedSize(text)
            // 標籤底部在圓點上緣再往上約 2pt（圓點半徑約 6–8pt）
            let bottom = point.y - (dot.isInterchange ? 9.5 : 7.5)
            let rect = CGRect(x: point.x - size.width / 2, y: bottom - size.height,
                              width: size.width, height: size.height).insetBy(dx: -2, dy: -1)
            if accepted.contains(where: { $0.intersects(rect) }) { continue }
            accepted.append(rect)
            result.insert(station.name)
        }
        visibleLabels = result
    }

    /// 第一次有定位時：使用者附近有車站、但不在目前選的路網（例如人在高雄），就切到附近的路網
    private func selectNearbySystemOnce() {
        guard !didAutoSelectSystem, let user = location.location, let network else { return }
        didAutoSelectSystem = true
        let nearest = network.systems.compactMap { sys -> (id: String, distance: Double)? in
            guard let d = sys.stations.map({ $0.location.distance(to: user) }).min() else { return nil }
            return (sys.id, d)
        }.min { $0.distance < $1.distance }
        if let nearest, nearest.distance <= Self.nearbyDistance, nearest.id != currentSystemID {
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
            if animated {
                withAnimation(.easeInOut(duration: 0.5)) { camera = .region(region) }
            } else {
                camera = .region(region)
            }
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
        if animated {
            withAnimation(.easeInOut(duration: 0.5)) { camera = .rect(padded) }
        } else {
            camera = .rect(padded)
        }
    }
}

/// 車站圓點：一般站為路線色外框；轉乘站為黑框（較大）。圓點置中，周圍留點擊空間。
struct MetroStationDot: View {
    let colors: [Color]
    var isInterchange: Bool = false
    let isSelected: Bool

    var body: some View {
        let interchange = isInterchange || colors.count > 1
        let size: CGFloat = interchange ? 15 : 11
        ZStack {
            Circle().fill(.white).frame(width: size, height: size)
            Circle()
                .strokeBorder(
                    interchange ? AnyShapeStyle(Color.black.opacity(0.75)) : AnyShapeStyle(colors.first ?? .gray),
                    lineWidth: interchange ? 3 : 2.5)
                .frame(width: size, height: size)
        }
        .scaleEffect(isSelected ? 1.6 : 1)
        .padding(6)
        .contentShape(Rectangle())
    }
}

/// 地圖上車站上方的時間／票價標籤。
struct MetroValueBubble: View {
    let text: String
    let isOrigin: Bool
    let accent: Color

    var body: some View {
        Text(text)
            .font(.system(size: 10, weight: .bold, design: .rounded))
            .monospacedDigit()
            .foregroundStyle(.white)
            .padding(.horizontal, 5)
            .padding(.vertical, 2)
            .background(Capsule().fill(isOrigin ? accent : Color.black.opacity(0.72)))
            .fixedSize()
    }

    /// 估計標籤大小（用來判斷地圖上是否重疊）：數字約 6.5pt、中文字約 10.5pt 寬。
    static func estimatedSize(_ text: String) -> CGSize {
        let width = text.reduce(CGFloat(10)) { w, ch in
            w + (ch.isASCII ? 6.5 : 10.5)
        }
        return CGSize(width: width, height: 16)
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
                                    LineCodeBadge(code: st.code, color: Color(lineColor: line.color))
                                    Text(st.name).foregroundStyle(.primary)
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
            .foregroundStyle(.white)
            .padding(.horizontal, 5)
            .frame(minWidth: 34, minHeight: 22)
            .background(RoundedRectangle(cornerRadius: 5).fill(color))
    }
}
