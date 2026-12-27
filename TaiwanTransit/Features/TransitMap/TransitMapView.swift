import SwiftUI
import MapKit

/// 大眾運輸地圖（首頁左上選單進入）：高鐵、臺鐵、阿里山林業鐵路，以及台北、桃園機捷、台中、高雄捷運路網合在同一張地圖。
/// 右上角可以切換到日本（新幹線、JR 主要幹線）、韓國與中國（高速鐵路）的內建路網（見 `WorldRailNetwork`）。
/// 路線、車站圓點、站名的樣式與 YouBike 地圖相同（站名規則見 `StationNameLayout`）。
/// 上方是地點搜尋列（同 YouBike 地圖）：選了結果就移過去，並插上紅色大頭針。
struct TransitMapView: View {
    @Environment(\.theme) private var theme
    @Environment(\.dismiss) private var dismiss
    @Environment(LocationManager.self) private var location

    @State private var country: TransitMapCountry
    /// 日本、韓國、中國的路網：切到那個國家時才讀檔
    @State private var networks: [TransitMapCountry: WorldRailNetwork] = [:]
    @State private var loadFailed = false
    @State private var cameraRequest: BikeCameraRequest?
    /// 已經設定過地圖位置的國家：之後回到這頁維持使用者自己移動的位置
    @State private var positionedCountry: TransitMapCountry?
    /// 搜尋到的地點（地圖上插紅色標記）
    @State private var searchedPlace: PlaceResult?
    /// 地圖目前的中心（搜尋時優先找這附近）
    @State private var center: GeoPoint?
    /// 點選的日本、韓國、中國車站（下方卡片）
    @State private var selected: WorldRailNetwork.Station?
    @State private var cardHeight: CGFloat = 0

    init(country: TransitMapCountry = .taiwan) {
        _country = State(initialValue: country)
    }

    private var network: WorldRailNetwork? { networks[country] }
    private var isReady: Bool { country == .taiwan || network != nil }

    var body: some View {
        MapSearchHeader(near: center ?? location.effectiveLocation,
                        onSelect: jump(to:),
                        onClear: { searchedPlace = nil },
                        fallbackRegion: network?.region ?? PlaceSearchField.taiwanRegion,
                        bundledResults: bundledResults) {
            CircleIconButton(systemName: "chevron.left") { dismiss() }
                .accessibilityLabel("返回")
        } trailing: {
            countryMenu
        } content: {
            ZStack(alignment: .bottom) {
                if isReady {
                    // 換國家時整張地圖重建（圖層、可移動範圍都不同）
                    TransitNetworkMapView(country: country, network: network,
                                          cameraRequest: cameraRequest, searchedPlace: searchedPlace,
                                          tint: UIColor(theme.accent), location: location, user: location.location,
                                          cardHeight: selected == nil ? 0 : cardHeight,
                                          onCameraSettled: { center = GeoPoint($0.center) },
                                          onSelectStation: select)
                        .id(country)
                        .ignoresSafeArea()
                        .accessibilityIdentifier("transitMap.map")
                } else if loadFailed {
                    ErrorStateView(message: "無法載入\(country.title)鐵路資料")
                } else {
                    ProgressView().frame(maxWidth: .infinity, maxHeight: .infinity)
                }
                if let selected, let network {
                    WorldStationCard(station: selected, stops: network.stops(at: selected),
                                     onSelect: { show($0) }, onClose: { select(nil) })
                        .padding(.horizontal, 12)
                        .padding(.bottom, 10)
                        .reportsHeight(to: $cardHeight)
                        .transition(.move(edge: .bottom).combined(with: .opacity))
                }
            }
        }
        .toolbar(.hidden, for: .navigationBar)
        .task(id: country) { await prepare(country) }
    }

    /// 右上角：切換國家
    private var countryMenu: some View {
        Menu {
            Picker("國家", selection: $country) {
                ForEach(TransitMapCountry.allCases) { Text($0.title).tag($0) }
            }
        } label: {
            HStack(spacing: 4) {
                Text(country.title)
                Image(systemName: "chevron.down").font(.system(size: 10, weight: .bold))
            }
            .font(.subheadline.weight(.semibold))
            .foregroundStyle(.white)
            .padding(.horizontal, 12)
            .frame(height: 40)
            .background(Capsule().fill(Color.black.opacity(0.45)))
        }
        .accessibilityLabel("切換國家，目前\(country.title)")
        .accessibilityIdentifier("transitMap.country")
    }

    /// 讀取路網（日本、韓國、中國），並把地圖移到那個國家
    private func prepare(_ country: TransitMapCountry) async {
        guard positionedCountry != country else { return }
        selected = nil
        searchedPlace = nil
        center = nil
        loadFailed = false
        if country != .taiwan, networks[country] == nil {
            let loaded = await Task.detached(priority: .userInitiated) { WorldRailNetwork.loadBundled(country) }.value
            guard !Task.isCancelled else { return }
            networks[country] = loaded
            loadFailed = loaded == nil
            guard loaded != nil else { return }
        }
        positionedCountry = country
        let region = networks[country]?.region ?? TransitNetworkMapView.taiwanRegion
        center = GeoPoint(region.center)
        // 使用者就在這個國家：拉近到附近；否則顯示整個路網
        if let user = location.location, isNearby(user, in: country) {
            cameraRequest = BikeCameraRequest(region: MKCoordinateRegion(center: user.coordinate, latitudinalMeters: 9_000,
                                                                         longitudinalMeters: 9_000),
                                              animated: false)
        } else {
            cameraRequest = BikeCameraRequest(region: region, animated: false)
        }
    }

    private func isNearby(_ user: GeoPoint, in country: TransitMapCountry) -> Bool {
        guard let network = networks[country] else { return TransitNetworkMapView.taiwanRegion.contains(user) }
        return network.stations.contains { $0.location.distance(to: user) < 20_000 }
    }

    private func select(_ station: WorldRailNetwork.Station?) {
        withAnimation(.spring(response: 0.35, dampingFraction: 0.86)) { selected = station }
    }

    /// 從卡片點前後站：換到那一站，地圖跟著移過去
    private func show(_ station: WorldRailNetwork.Station) {
        select(station)
        let current = cameraRequest?.region.span.latitudeDelta ?? 1
        cameraRequest = cardCamera(station.location, meters: min(max(current * 111_000, 4_000), 30_000))
    }

    /// 車站放在卡片上方露出來的地圖中間：地圖中心往南移，車站才不會被卡片蓋住
    private func cardCamera(_ point: GeoPoint, meters: Double) -> BikeCameraRequest {
        let center = CLLocationCoordinate2D(latitude: point.lat - meters * 0.4 / 111_000, longitude: point.lon)
        return BikeCameraRequest(region: MKCoordinateRegion(center: center, latitudinalMeters: meters, longitudinalMeters: meters),
                                 animated: true)
    }

    private func bundledResults(_ query: String) -> [PlaceResult] {
        guard let network else { return [] }
        return network.search(query).map { st in
            let lines = network.stops(at: st).map(\.line.name).joined(separator: "、")
            return PlaceResult(name: st.name + "站", address: lines, location: st.location)
        }
    }

    /// 選了搜尋結果：地圖移到那附近（約 1 公里，看得到車站出口），插上標記；是內建的車站就打開車站卡片
    private func jump(to place: PlaceResult) {
        let station = network?.stations.first { $0.location == place.location }
        select(station)
        searchedPlace = station == nil ? place : nil
        if let station {
            cameraRequest = cardCamera(station.location, meters: 4_000)
        } else {
            cameraRequest = BikeCameraRequest(region: MKCoordinateRegion(center: place.location.coordinate,
                                                                         latitudinalMeters: 1_000, longitudinalMeters: 1_000),
                                              animated: true)
        }
    }
}

private extension MKCoordinateRegion {
    func contains(_ p: GeoPoint) -> Bool {
        abs(p.lat - center.latitude) <= span.latitudeDelta / 2 && abs(p.lon - center.longitude) <= span.longitudeDelta / 2
    }
}

/// 大眾運輸地圖本體（UIKit `MKMapView`，畫法同 YouBike 地圖：同色同粗的線段、圓點合成少數圖層，站名用 UIKit 標註）
struct TransitNetworkMapView: UIViewRepresentable {
    var country: TransitMapCountry = .taiwan
    /// 日本、韓國、中國的路網；台灣是 nil
    var network: WorldRailNetwork?
    var cameraRequest: BikeCameraRequest?
    var searchedPlace: PlaceResult?
    var tint: UIColor
    var location: LocationManager
    /// 目前位置；在這張地圖移動不到的地方（例如人在台灣看日本地圖）時不顯示定位鈕，
    /// 不然按下去地圖會停在最靠近的邊界，只看到一片海
    var user: GeoPoint?
    /// 下方車站卡片佔掉的高度（定位鈕移到卡片上方）
    var cardHeight: CGFloat = 0
    var onCameraSettled: (MKCoordinateRegion) -> Void = { _ in }
    /// 點到日本、韓國、中國的車站；點空白處是 nil
    var onSelectStation: (WorldRailNetwork.Station?) -> Void = { _ in }

    /// 全臺範圍（也是地圖可以移動的範圍）
    static let taiwanRegion = MKCoordinateRegion(center: CLLocationCoordinate2D(latitude: 23.70, longitude: 120.95),
                                                 span: MKCoordinateSpan(latitudeDelta: 3.4, longitudeDelta: 2.2))

    func makeCoordinator() -> Coordinator {
        Coordinator(parent: self, content: network.map(TransitMapContent.init(network:)) ?? .taiwan)
    }

    func makeUIView(context: Context) -> UIView {
        let container = UIView()
        let map = SizedMapView(frame: .zero)
        map.translatesAutoresizingMaskIntoConstraints = false
        map.showsUserLocation = true
        map.showsCompass = false
        map.showsScale = false
        map.isPitchEnabled = false
        let configuration = MKStandardMapConfiguration(elevationStyle: .flat, emphasisStyle: .muted)
        configuration.pointOfInterestFilter = .excludingAll
        map.preferredConfiguration = configuration
        let content = context.coordinator.content
        map.cameraBoundary = MKMapView.CameraBoundary(coordinateRegion: content.boundary)
        map.cameraZoomRange = MKMapView.CameraZoomRange(minCenterCoordinateDistance: 400,
                                                        maxCenterCoordinateDistance: content.maxCameraDistance)
        container.addSubview(map)

        NSLayoutConstraint.activate([
            map.topAnchor.constraint(equalTo: container.topAnchor),
            map.bottomAnchor.constraint(equalTo: container.bottomAnchor),
            map.leadingAnchor.constraint(equalTo: container.leadingAnchor),
            map.trailingAnchor.constraint(equalTo: container.trailingAnchor),
        ])
        context.coordinator.controls = MapCornerControls(map: map, in: container, tint: tint, extendsUnderTabBar: true, showsScale: true)

        context.coordinator.attach(map)
        return container
    }

    func updateUIView(_ view: UIView, context: Context) {
        context.coordinator.parent = self
        context.coordinator.apply(self)
    }

    static func dismantleUIView(_ view: UIView, coordinator: Coordinator) {
        coordinator.mapView?.delegate = nil
    }

    @MainActor
    final class Coordinator: NSObject, MKMapViewDelegate, UIGestureRecognizerDelegate {
        var parent: TransitNetworkMapView
        weak var mapView: MKMapView?
        /// 定位鈕（右下角）、指北針
        var controls: MapCornerControls?
        let mapTracker = MapCameraTracker()
        private let names = TransitNameController()
        private var lastCameraID: UUID?
        private var pendingRegion: (region: MKCoordinateRegion, animated: Bool)?
        private var isLaidOut = false
        private var placeAnnotation: PlaceAnnotation?

        /// 這張地圖的路線、車站（台灣，或日本、韓國、中國）
        let content: TransitMapContent
        /// 放大到車站時顯示出口（只有台灣有資料）
        private let exits: StationExitLayer
        /// 目前隱藏的車站圓點圖層（臺鐵、高鐵、林鐵，或國外鐵路）
        private var hiddenDots: Set<ObjectIdentifier> = []

        init(parent: TransitNetworkMapView, content: TransitMapContent) {
            self.parent = parent
            self.content = content
            exits = StationExitLayer(marks: content.marks)
        }

        func attach(_ map: SizedMapView) {
            mapView = map
            map.delegate = self
            map.register(TransitNameAnnotationView.self, forAnnotationViewWithReuseIdentifier: TransitNameAnnotationView.reuseID)
            MetroBadgeController.register(on: map)
            StationExitLayer.register(on: map)
            PlaceAnnotation.register(on: map)
            // 路線在下、車站圓點在上
            let overlays = content.lines + content.dotGroups.flatMap(\.overlays)
            for (i, overlay) in overlays.enumerated() {
                map.insertOverlay(overlay, at: i, level: .aboveRoads)
            }
            if content.network != nil {
                // 點車站看路線；雙擊放大時不算點選
                let doubleTap = UITapGestureRecognizer()
                doubleTap.numberOfTapsRequired = 2
                doubleTap.delegate = self
                map.addGestureRecognizer(doubleTap)
                let tap = UITapGestureRecognizer(target: self, action: #selector(handleTap(_:)))
                tap.delegate = self
                tap.require(toFail: doubleTap)
                map.addGestureRecognizer(tap)
            }
            map.onFirstLayout = { [weak self, weak map] in
                guard let self, let map else { return }
                self.isLaidOut = true
                if let pending = self.pendingRegion {
                    self.pendingRegion = nil
                    map.setRegion(pending.region, animated: false)
                }
                DispatchQueue.main.async { [weak self, weak map] in
                    guard let self, let map else { return }
                    self.updateLabels(on: map)
                }
            }
        }

        func apply(_ p: TransitNetworkMapView) {
            guard let map = mapView else { return }
            controls?.tint = p.tint
            controls?.showsLocation = p.user.map(content.boundary.contains) ?? true
            controls?.setBottomObstruction(p.cardHeight)
            if let request = p.cameraRequest, request.id != lastCameraID {
                lastCameraID = request.id
                if isLaidOut {
                    map.setRegion(request.region, animated: request.animated)
                } else {
                    pendingRegion = (request.region, false)
                }
            }
            PlaceAnnotation.sync(&placeAnnotation, to: p.searchedPlace, on: map)
        }

        func mapViewDidChangeVisibleRegion(_ map: MKMapView) {
            mapTracker.update(heading: map.camera.heading)
        }

        /// 放大到車站時顯示出口，站名避開出口與車站圓圈
        private func updateLabels(on map: MKMapView) {
            let exitRects = exits.update(on: map)
            let scale = StationExitLayer.metersPerPoint(on: map)
            let hiddenStations = updateRailwayDots(on: map, scale: scale)
            // 台灣：縮小後收起來的車站，圓點、站名都不畫（見 `StationTier`）
            let visible = content.marks.filter { $0.limits?.detail(atMetersPerPoint: scale).shows($0.tier) ?? true }
            if content.network == nil, StationTierLimits.metro.detail(atMetersPerPoint: scale) != .all {
                updateThinnedLabels(on: map, marks: visible)
                return
            }
            let (sized, badgeRects) = names.updateBadgesAllOrDots(on: map, marks: visible, showsCodes: true)
            let marks = sized.map { mark -> TransitStationMark in
                guard hiddenStations.contains(mark.id) else { return mark }
                var copy = mark
                copy.badgeHeight = MetroMapStyle.lineWidth
                return copy
            }
            let fixed = exits.placeNames(on: map, avoiding: exitRects + badgeRects, stationMarks: marks)
            names.update(on: map, marks: marks, satellite: false,
                         fixed: fixed.mapValues(\.offset), avoiding: exitRects + badgeRects + fixed.values.map(\.rect),
                         movesKeyNames: true)
        }

        /// 縮小後：依分級、等級、進出站人數一站一站放站名。捷運站的圓點跟站名一起排，放不下就整站不畫
        private func updateThinnedLabels(on map: MKMapView, marks: [TransitStationMark]) {
            func point(_ p: GeoPoint) -> CGPoint { map.convert(p.coordinate, toPointTo: map) }
            let metro = Set(marks.filter { $0.badge != nil }.map(\.id))
            let railwayDots = marks.filter { $0.badge == nil }.map { mark -> CGRect in
                let p = point(mark.point), size = mark.size - 2
                return CGRect(x: p.x - size / 2, y: p.y - size / 2, width: size, height: size)
            }
            let placed = StationNameLayout.placeAround(marks.filter(\.showsName).map(\.tieredNameCandidate), in: map.region,
                                                       bounds: .infinite, avoiding: railwayDots,
                                                       badge: { CGSize(width: $0.dotSize, height: $0.dotSize) },
                                                       claimsBadge: { metro.contains($0.id) }, project: point)
            let offsets = Dictionary(placed.map { ($0.candidate.id, $0.offset) }, uniquingKeysWith: { a, _ in a })
            let kept = marks.filter { offsets[$0.id] != nil }
            _ = names.updateBadgesAllOrDots(on: map, marks: kept, showsCodes: false)
            names.update(on: map, marks: kept, satellite: false, fixed: offsets, movesKeyNames: true)
        }

        /// 臺鐵、高鐵、林鐵依分級，國外鐵路依疏密，縮小時整組圓點不畫。回傳圓點被隱藏的車站
        private func updateRailwayDots(on map: MKMapView, scale: Double) -> Set<String> {
            var hidden: Set<String> = []
            for group in content.dotGroups {
                let isHidden = group.isHidden(atMetersPerPoint: scale)
                if isHidden { hidden.formUnion(group.marks.map(\.id)) }
                for overlay in group.overlays {
                    let id = ObjectIdentifier(overlay)
                    guard hiddenDots.contains(id) != isHidden else { continue }
                    if isHidden { hiddenDots.insert(id) } else { hiddenDots.remove(id) }
                    map.renderer(for: overlay)?.alpha = isHidden ? 0 : 1
                }
            }
            return hidden
        }

        // MARK: 點選車站（日本、韓國、中國）

        /// 點到車站附近（含站名）就選那一站；都不在附近就是點空白處
        @objc private func handleTap(_ gesture: UITapGestureRecognizer) {
            guard let map = mapView, let network = content.network else { return }
            let tap = gesture.location(in: map)
            var best: (distance: CGFloat, id: String)?
            for mark in content.marks {
                let p = map.convert(mark.point.coordinate, toPointTo: map)
                guard abs(p.x - tap.x) < 40, abs(p.y - tap.y) < 40 else { continue }
                // 站名寫在圓點下方，點站名也算；縮小到很擠時，大站優先
                let distance = min(hypot(p.x - tap.x, p.y - tap.y), hypot(p.x - tap.x, p.y + 14 - tap.y)) - (mark.isKey ? 6 : 0)
                if distance < 22, distance < best?.distance ?? .infinity { best = (distance, mark.id) }
            }
            parent.onSelectStation(best.flatMap { network.station(id: $0.id) })
        }

        func gestureRecognizer(_ gesture: UIGestureRecognizer,
                               shouldRecognizeSimultaneouslyWith other: UIGestureRecognizer) -> Bool { true }

        func mapView(_ map: MKMapView, regionDidChangeAnimated animated: Bool) {
            guard isLaidOut else { return }
            updateLabels(on: map)
            parent.onCameraSettled(map.region)
        }

        func mapView(_ map: MKMapView, rendererFor overlay: MKOverlay) -> MKOverlayRenderer {
            if overlay is RailwayOverlay {
                return RailwayRenderer(overlay: overlay)
            }
            if let line = overlay as? StyledMultiPolyline {
                let r = MKMultiPolylineRenderer(multiPolyline: line)
                r.strokeColor = line.strokeColor
                r.lineWidth = line.lineWidth
                r.lineCap = .round
                r.lineJoin = .round
                r.alpha = hiddenDots.contains(ObjectIdentifier(line)) ? 0 : 1
                return r
            }
            return MKOverlayRenderer(overlay: overlay)
        }

        func mapView(_ map: MKMapView, viewFor annotation: MKAnnotation) -> MKAnnotationView? {
            switch annotation {
            case is MKUserLocation:
                let view = map.dequeueReusableAnnotationView(withIdentifier: UserHeadingAnnotationView.reuseID)
                    as? UserHeadingAnnotationView
                    ?? UserHeadingAnnotationView(annotation: annotation, reuseIdentifier: UserHeadingAnnotationView.reuseID)
                view.annotation = annotation
                view.configure(location: parent.location, tracker: mapTracker)
                return view
            case let a as TransitNameAnnotation:
                let view = map.dequeueReusableAnnotationView(withIdentifier: TransitNameAnnotationView.reuseID, for: a)
                (view as? TransitNameAnnotationView)?.configure(a)
                return view
            case is MetroBadgeAnnotation:
                return MetroBadgeController.view(for: annotation, on: map)
            case let a as StationExitAnnotation:
                return exits.view(for: a, on: map)
            case let a as PlaceAnnotation:
                return a.view(on: map)
            default:
                return nil
            }
        }
    }
}
