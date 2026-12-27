import SwiftUI
import MapKit

/// 要地圖移到哪裡：每次要求都是新的 id，同一個要求只執行一次
struct BikeCameraRequest: Equatable {
    /// 地圖要怎麼動
    enum Target {
        case region(MKCoordinateRegion)
        /// 整段都放進畫面（讓開上方指示與下方卡片）
        case fit(MKMapRect)
        /// 跟著使用者移動、朝向轉動（導航中）
        case follow(near: GeoPoint)
    }

    let id = UUID()
    var target: Target
    var animated: Bool

    init(region: MKCoordinateRegion, animated: Bool) {
        target = .region(region)
        self.animated = animated
    }

    /// 這次要求大約會看到的範圍（大眾運輸地圖只用這個）
    var region: MKCoordinateRegion {
        switch target {
        case .region(let region): return region
        case .fit(let rect): return MKCoordinateRegion(rect)
        case .follow(let point):
            return MKCoordinateRegion(center: point.coordinate, latitudinalMeters: 450, longitudinalMeters: 450)
        }
    }

    init(_ target: Target) {
        self.target = target
        animated = true
    }

    static func == (a: BikeCameraRequest, b: BikeCameraRequest) -> Bool { a.id == b.id }
}

/// YouBike 頁的地圖（UIKit `MKMapView`）。
///
/// 原本用 SwiftUI `Map` 時，每條捷運／臺鐵線段、每個車站圓點、每個 YouBike 小圓點都是一個 `MapPolyline`，
/// 加起來上千個圖層，移動、縮放地圖時非常卡。這裡改成：
/// - 捷運、臺鐵路線：同顏色、同粗細的線段合成一個 `MKMultiPolyline`（幾十個圖層）
/// - 車站圓點、YouBike 小圓點：同顏色、同大小的點合成一個圖層（`DotLayers`），總共只有幾十層
/// - 標數量的站點、站名：UIKit 標註（`MKAnnotationView`），地圖只建立畫面上看得到的、而且會重複使用
/// - SwiftUI 重新計算畫面時只比對資料有沒有變，沒變就不碰地圖
struct BikeMapView: UIViewRepresentable {
    var mode: BikeMapMode
    var stations: [BikeStation]
    var isCompact: Bool
    var focusedID: String?
    var searchedPlace: PlaceResult?
    var cameraRequest: BikeCameraRequest?
    /// 導航路線（預覽或導航中才有）
    var navigation: BikeMapNavigation?
    var tint: UIColor
    /// 「目前位置」標記讀取手機朝向
    var location: LocationManager
    /// 下方浮動卡片佔掉的高度（定位鈕移到卡片上方）
    var cardHeight: CGFloat = 0
    /// 上方導航指示佔掉的高度（指北針移到它下面）
    var bannerHeight: CGFloat = 0
    var onCameraChanging: (MKCoordinateRegion) -> Void
    var onCameraSettled: (MKCoordinateRegion) -> Void
    var onSelect: (BikeStation) -> Void
    var onTapBackground: () -> Void
    /// 長按地圖上某一點（導航到那裡）；nil 時不接受長按
    var onLongPress: ((GeoPoint) -> Void)?

    static let defaultRegion = MKCoordinateRegion(center: GeoPoint.taipeiMainStation.coordinate,
                                                  latitudinalMeters: 1400, longitudinalMeters: 1400)

    func makeCoordinator() -> Coordinator { Coordinator(parent: self) }

    func makeUIView(context: Context) -> UIView {
        let container = UIView()
        let map = SizedMapView(frame: .zero)
        map.translatesAutoresizingMaskIntoConstraints = false
        map.showsUserLocation = true
        map.showsCompass = false
        map.showsScale = false
        map.isPitchEnabled = false
        container.addSubview(map)

        NSLayoutConstraint.activate([
            map.topAnchor.constraint(equalTo: container.topAnchor),
            map.bottomAnchor.constraint(equalTo: container.bottomAnchor),
            map.leadingAnchor.constraint(equalTo: container.leadingAnchor),
            map.trailingAnchor.constraint(equalTo: container.trailingAnchor),
        ])
        context.coordinator.controls = MapCornerControls(map: map, in: container, tint: tint, extendsUnderTabBar: true)

        let coordinator = context.coordinator
        coordinator.attach(map)
        return container
    }

    func updateUIView(_ view: UIView, context: Context) {
        context.coordinator.parent = self
        context.coordinator.apply(self)
    }

    static func dismantleUIView(_ view: UIView, coordinator: Coordinator) {
        coordinator.mapView?.delegate = nil
    }

    // MARK: - Coordinator

    @MainActor
    final class Coordinator: NSObject, MKMapViewDelegate, UIGestureRecognizerDelegate {
        var parent: BikeMapView
        weak var mapView: MKMapView?
        /// 定位鈕（右下角）、指北針
        var controls: MapCornerControls?
        /// 地圖旋轉角度（「目前位置」的朝向扇形要扣掉）
        let mapTracker = MapCameraTracker()

        private var mode: BikeMapMode?
        /// 目前有沒有畫捷運、臺鐵路網（還沒決定時是 nil）
        private var showsTransit: Bool?
        private var transitOnSatellite = false
        /// 捷運、臺鐵路線與車站圓點（大眾運輸／衛星模式才有）
        private var transitOverlays: [MKOverlay] = []
        private var bikeDots: [MKOverlay] = []
        private var bikeAnnotations: [String: BikeAnnotation] = [:]
        private let names = TransitNameController()
        /// 放大到車站時顯示出口；出口標示在 YouBike 站點下面
        private let exits = StationExitLayer(marks: TransitStationMark.all)
        private var placeAnnotation: PlaceAnnotation?
        private var lastStations: [BikeStation]?
        private var lastCompact = false
        private var lastFocused: String?
        private var lastCameraID: UUID?
        /// 上一次手指碰到地圖的時間：手指點的站點由下面的點擊手勢處理，地圖自己的選取（晚約 0.3 秒才到）這段時間內忽略
        private var lastTouch: Date?
        /// 詳細站點模式點到標數量的站點：放開手指馬上打開，不等雙擊判斷
        private var immediateTap: UITapGestureRecognizer?
        /// 其他點擊（小圓點模式的任何地方、詳細模式的空白處）：確定不是雙擊放大（約 0.3 秒）才處理
        private var delayedTap: UITapGestureRecognizer?
        /// 長按地圖：把那一點當目的地
        private var longPress: UILongPressGestureRecognizer?
        /// 長按放開的時間：同一次按壓的點擊（雙擊判斷完才到）不要再當成點擊
        private var lastLongPressEnd: Date?
        /// 地圖還沒有大小時收到的移動要求（有大小之後才套用，不然算出來的範圍不對）
        private var pendingRegion: (region: MKCoordinateRegion, animated: Bool)? = (BikeMapView.defaultRegion, false)
        private var isLaidOut = false
        private var lastNavigation: BikeMapNavigation?
        private var routeOverlays: [MKOverlay] = []
        /// 跟著使用者移動時地圖一直在變：站名最多每秒重排一次
        private var lastNameUpdate = Date.distantPast
        private var pendingNameUpdate = false
        /// 導航跟隨時鏡頭離地面多遠（公尺）
        private static let followDistance: CLLocationDistance = 1_500

        init(parent: BikeMapView) {
            self.parent = parent
        }

        func attach(_ map: SizedMapView) {
            mapView = map
            map.onFirstLayout = { [weak self, weak map] in
                guard let self, let map else { return }
                self.isLaidOut = true
                if let pending = self.pendingRegion {
                    self.pendingRegion = nil
                    map.setRegion(pending.region, animated: false)
                }
                // 第一次的範圍直接回報（setRegion 跟原本一樣時地圖不會通知）；排版中不改資料，等這輪排版完再回報
                DispatchQueue.main.async { [weak self, weak map] in
                    guard let self, let map else { return }
                    self.parent.onCameraSettled(map.region)
                    self.updateNames(on: map)
                }
            }
            map.delegate = self
            MetroBadgeController.register(on: map)
            map.register(BikeMarkerAnnotationView.self, forAnnotationViewWithReuseIdentifier: BikeMarkerAnnotationView.reuseID)
            map.register(TransitNameAnnotationView.self, forAnnotationViewWithReuseIdentifier: TransitNameAnnotationView.reuseID)
            PlaceAnnotation.register(on: map)
            StationExitLayer.register(on: map)
            // 詳細站點模式點到站點：放開手指就打開（不等地圖自己的選取，那要等雙擊縮放判斷完，慢約 0.3 秒）
            let immediate = UITapGestureRecognizer(target: self, action: #selector(handleTap(_:)))
            immediate.delegate = self
            map.addGestureRecognizer(immediate)
            immediateTap = immediate
            // 小圓點模式（不論有沒有點到小圓點）、詳細模式點空白處：等確定不是雙擊才處理，雙擊時只放大地圖
            // 自己的雙擊手勢只拿來判斷，和地圖的雙擊放大同時辨識，放大仍由地圖處理
            let doubleTap = UITapGestureRecognizer()
            doubleTap.numberOfTapsRequired = 2
            doubleTap.delegate = self
            map.addGestureRecognizer(doubleTap)
            let delayed = UITapGestureRecognizer(target: self, action: #selector(handleTap(_:)))
            delayed.delegate = self
            delayed.require(toFail: doubleTap)
            map.addGestureRecognizer(delayed)
            delayedTap = delayed
            let hold = UILongPressGestureRecognizer(target: self, action: #selector(handleLongPress(_:)))
            hold.minimumPressDuration = 0.5
            hold.delegate = self
            map.addGestureRecognizer(hold)
            longPress = hold
        }

        /// SwiftUI 每次重新計算畫面都會呼叫：只處理有變的部分
        func apply(_ p: BikeMapView) {
            guard let map = mapView else { return }
            controls?.tint = p.tint
            controls?.setBottomObstruction(p.cardHeight)
            controls?.setTopObstruction(p.bannerHeight)
            if mode != p.mode {
                mode = p.mode
                map.preferredConfiguration = Self.configuration(p.mode)
            }
            // 導航中不畫捷運、臺鐵路網，只留導航路線
            applyTransit(p.mode.showsRailLines && p.navigation?.isActive != true, satellite: p.mode == .satellite, to: map)
            if let request = p.cameraRequest, request.id != lastCameraID {
                lastCameraID = request.id
                move(map, to: request)
            }
            let pinnedChanged = lastNavigation?.stations != p.navigation?.stations
            if lastNavigation != p.navigation {
                let old = lastNavigation
                lastNavigation = p.navigation
                updateRoute(p.navigation, old: old, on: map)
            }
            if lastStations != p.stations || lastCompact != p.isCompact || lastFocused != p.focusedID || pinnedChanged {
                updateBikes(p, on: map)
            }
            PlaceAnnotation.sync(&placeAnnotation, to: p.searchedPlace, on: map)
        }

        private func move(_ map: MKMapView, to request: BikeCameraRequest) {
            guard isLaidOut else {
                pendingRegion = (request.region, false)
                if case .follow = request.target { map.setUserTrackingMode(.followWithHeading, animated: false) }
                return
            }
            switch request.target {
            case .region(let region):
                limitZoom(false, on: map)
                map.setRegion(region, animated: request.animated)
            case .fit(let rect):
                map.setUserTrackingMode(.none, animated: false)
                limitZoom(false, on: map)
                let insets = UIEdgeInsets(top: map.safeAreaInsets.top + 130, left: 40,
                                          bottom: map.safeAreaInsets.bottom + AppTabBar.barHeight + parent.cardHeight + 20, right: 40)
                map.setVisibleMapRect(rect, edgePadding: insets, animated: request.animated)
            case .follow:
                // 先放大到看得清楚路口，再交給地圖自己跟著走
                map.setRegion(request.region, animated: false)
                limitZoom(true, on: map)
                map.setUserTrackingMode(.followWithHeading, animated: true)
            }
        }

        /// 導航跟隨時，地圖會一直自己縮小到看不清路口的程度，所以限制最遠的距離；不跟隨時解除
        private func limitZoom(_ limited: Bool, on map: MKMapView) {
            map.setCameraZoomRange(limited ? MKMapView.CameraZoomRange(maxCenterCoordinateDistance: Self.followDistance) : nil,
                                   animated: false)
        }

        /// 使用者拖動地圖（不再跟隨），或按右下角定位鈕重新跟隨
        func mapView(_ map: MKMapView, didChange mode: MKUserTrackingMode, animated: Bool) {
            limitZoom(mode != .none && parent.navigation?.isActive == true, on: map)
        }

        // MARK: 導航路線

        private func updateRoute(_ navigation: BikeMapNavigation?, old: BikeMapNavigation?, on map: MKMapView) {
            if navigation?.legs != old?.legs || navigation?.current != old?.current {
                map.removeOverlays(routeOverlays)
                routeOverlays = navigation?.overlays ?? []
                map.addOverlays(routeOverlays, level: .aboveRoads)
            }
            // 導航結束：地圖轉回正北，不再跟著走
            if old?.isActive == true, navigation?.isActive != true {
                map.setUserTrackingMode(.none, animated: false)
                limitZoom(false, on: map)
                let camera = map.camera.copy() as? MKMapCamera ?? map.camera
                camera.heading = 0
                map.setCamera(camera, animated: true)
            }
        }

        /// 站名重排：平常地圖停下來就排；跟著使用者移動時最多每秒一次
        private func settleNames(on map: MKMapView) {
            guard map.userTrackingMode != .none else {
                updateNames(on: map)
                return
            }
            let wait = 1 - Date().timeIntervalSince(lastNameUpdate)
            guard wait > 0 else {
                lastNameUpdate = Date()
                updateNames(on: map)
                return
            }
            guard !pendingNameUpdate else { return }
            pendingNameUpdate = true
            DispatchQueue.main.asyncAfter(deadline: .now() + wait) { [weak self, weak map] in
                guard let self, let map else { return }
                self.pendingNameUpdate = false
                self.lastNameUpdate = Date()
                self.updateNames(on: map)
            }
        }

        // MARK: 底圖與大眾運輸圖層

        private static func configuration(_ mode: BikeMapMode) -> MKMapConfiguration {
            switch mode {
            case .transit:
                let c = MKStandardMapConfiguration(elevationStyle: .flat, emphasisStyle: .muted)
                c.pointOfInterestFilter = .excludingAll
                return c
            case .standard:
                let c = MKStandardMapConfiguration()
                c.pointOfInterestFilter = .excludingAll
                return c
            case .satellite:
                let c = MKHybridMapConfiguration()
                c.pointOfInterestFilter = .excludingAll
                return c
            }
        }

        /// 捷運、臺鐵路線與車站（圓點、編號牌、站名、出口）：全部顯示或全部拿掉
        private func applyTransit(_ shows: Bool, satellite: Bool, to map: MKMapView) {
            guard showsTransit != shows || (shows && transitOnSatellite != satellite) else { return }
            showsTransit = shows
            transitOnSatellite = satellite
            map.removeOverlays(transitOverlays)
            transitOverlays = []
            names.removeAll(from: map)
            exits.reset(on: map)
            guard shows else { return }
            // 插在最下面：YouBike 小圓點永遠畫在路線、站體、車站圓點上面
            transitOverlays = TransitMapLayers.lines + TransitMapLayers.stationDots
            for (i, overlay) in transitOverlays.enumerated() {
                map.insertOverlay(overlay, at: i, level: .aboveRoads)
            }
            updateNames(on: map)
        }

        /// 放大到車站時顯示出口，站名避開出口與車站圓圈；
        /// 其他站名規則見 `StationNameLayout`（所有地圖共用），擋到 YouBike 站點時地圖會先藏起來
        private func updateNames(on map: MKMapView) {
            guard isLaidOut, let showsTransit else { return }
            let exitRects = exits.update(on: map, enabled: showsTransit)
            guard showsTransit else { return }
            let (marks, badgeRects) = names.updateBadges(on: map, marks: TransitStationMark.all, size: .small)
            let fixed = exits.placeNames(on: map, avoiding: exitRects + badgeRects, stationMarks: marks)
            names.update(on: map, marks: marks, satellite: transitOnSatellite,
                         fixed: fixed.mapValues(\.offset), avoiding: exitRects + badgeRects + fixed.values.map(\.rect))
        }

        // MARK: YouBike 站點

        private func updateBikes(_ p: BikeMapView, on map: MKMapView) {
            // 小圓點只跟站點、模式有關；只換點開的站時不重建（點開的站有標數量的標示蓋在小圓點上面）
            let dotsChanged = lastStations != p.stations || lastCompact != p.isCompact
            lastStations = p.stations
            lastCompact = p.isCompact
            lastFocused = p.focusedID

            // 標數量的站點（小圓點模式只有點開的那站）
            // 導航要去的站一定顯示，而且用大的標示（地圖上有更新的數量就用地圖的）
            let pinned = (p.navigation?.stations ?? []).map { s in
                p.stations.first { $0.id == s.id && $0.isAvailabilityKnown } ?? s
            }
            let pinnedIDs = Set(pinned.map(\.id))
            let listed = p.isCompact ? p.stations.filter { $0.id == p.focusedID } : p.stations
            let markers = listed.filter { !pinnedIDs.contains($0.id) } + pinned
            var keep: [String: BikeAnnotation] = [:]
            var added: [BikeAnnotation] = []
            for s in markers {
                let focused = s.id == p.focusedID || pinnedIDs.contains(s.id)
                if let a = bikeAnnotations[s.id] {
                    if a.station != s || a.isFocused != focused {
                        a.station = s
                        a.isFocused = focused
                        (map.view(for: a) as? BikeMarkerAnnotationView)?.configure(a)
                    }
                    keep[s.id] = a
                } else {
                    let a = BikeAnnotation(station: s, isFocused: focused)
                    keep[s.id] = a
                    added.append(a)
                }
            }
            let removed = bikeAnnotations.values.filter { keep[$0.station.id] == nil }
            if !removed.isEmpty { map.removeAnnotations(removed) }
            if !added.isEmpty { map.addAnnotations(added) }
            bikeAnnotations = keep

            // 縮小時的小圓點：白底＋依可借數量著色，同顏色的點合成一個圖層（總共最多 5 層）
            guard dotsChanged else { return }
            let old = bikeDots
            if p.isCompact {
                var layers = DotLayers()
                for s in p.stations { layers.add(s.location, color: .white, width: 10) }
                for s in p.stations { layers.add(s.location, color: BikeColors.dot(for: s), width: 7) }
                bikeDots = layers.overlays
                map.addOverlays(bikeDots, level: .aboveRoads)
                // 新的一層畫好前先留著舊的，避免小圓點閃一下
                if !old.isEmpty {
                    DispatchQueue.main.asyncAfter(deadline: .now() + 0.4) { [weak map] in map?.removeOverlays(old) }
                }
            } else {
                bikeDots = []
                if !old.isEmpty { map.removeOverlays(old) }
            }
        }

        /// 小圓點畫在圖層裡、本身點不到：用點擊位置找螢幕上 22pt 內最近的小圓點
        private func nearestDot(to point: CGPoint, on map: MKMapView) -> BikeStation? {
            let hitRadius: CGFloat = 22
            var best: (station: BikeStation, distance: CGFloat)?
            for s in parent.stations {
                let p = map.convert(s.location.coordinate, toPointTo: map)
                let d = hypot(p.x - point.x, p.y - point.y)
                if d <= hitRadius, d < (best?.distance ?? .infinity) { best = (s, d) }
            }
            return best?.station
        }

        /// 點擊位置上的標數量站點（沒有就是 nil）
        private func bikeMarker(at point: CGPoint, on map: MKMapView) -> BikeAnnotation? {
            var view = map.hitTest(point, with: nil)
            while let v = view, v !== map {
                if let marker = v as? BikeMarkerAnnotationView { return marker.annotation as? BikeAnnotation }
                view = v.superview
            }
            return nil
        }

        @objc private func handleTap(_ gesture: UITapGestureRecognizer) {
            guard gesture.state == .ended, let map = mapView else { return }
            // 剛長按完（或還按著）：這次按壓已經當成長按處理了
            if let state = longPress?.state, state == .began || state == .changed { return }
            if let end = lastLongPressEnd, Date().timeIntervalSince(end) < 0.6 { return }
            let point = gesture.location(in: map)
            if let a = bikeMarker(at: point, on: map) {
                parent.onSelect(a.station)
            } else if parent.isCompact, let s = nearestDot(to: point, on: map) {
                parent.onSelect(s)
            } else {
                parent.onTapBackground()
            }
        }

        /// 長按：震動一下，把按的那一點交出去（導航中不接受）
        @objc private func handleLongPress(_ gesture: UILongPressGestureRecognizer) {
            switch gesture.state {
            case .began:
                guard let map = mapView, let onLongPress = parent.onLongPress else { return }
                let coordinate = map.convert(gesture.location(in: map), toCoordinateFrom: map)
                guard CLLocationCoordinate2DIsValid(coordinate) else { return }
                UIImpactFeedbackGenerator(style: .medium).impactOccurred()
                onLongPress(GeoPoint(coordinate))
            case .ended, .cancelled:
                // 短按放開時長按是 .failed，不算
                lastLongPressEnd = Date()
            default:
                break
            }
        }

        // MARK: UIGestureRecognizerDelegate

        /// 詳細站點模式點到站點 → 馬上處理；其他情況 → 等雙擊判斷完
        func gestureRecognizerShouldBegin(_ g: UIGestureRecognizer) -> Bool {
            if g === longPress { return parent.onLongPress != nil }
            guard g === immediateTap || g === delayedTap, let map = mapView else { return true }
            let instant = !parent.isCompact && bikeMarker(at: g.location(in: map), on: map) != nil
            return g === immediateTap ? instant : !instant
        }

        func gestureRecognizer(_ g: UIGestureRecognizer, shouldRecognizeSimultaneouslyWith other: UIGestureRecognizer) -> Bool {
            true
        }

        /// 點到其他標註（目前位置、搜尋地點、站名）時交給地圖處理；標數量的站點由 handleTap 馬上打開
        func gestureRecognizer(_ g: UIGestureRecognizer, shouldReceive touch: UITouch) -> Bool {
            lastTouch = Date()
            var view = touch.view
            while let v = view {
                if v is BikeMarkerAnnotationView { return true }
                if v is MKAnnotationView { return false }
                view = v.superview
            }
            return true
        }

        // MARK: MKMapViewDelegate

        func mapViewDidChangeVisibleRegion(_ map: MKMapView) {
            mapTracker.update(heading: map.camera.heading)
            guard isLaidOut else { return }
            parent.onCameraChanging(map.region)
        }

        func mapView(_ map: MKMapView, regionDidChangeAnimated animated: Bool) {
            guard isLaidOut else { return }
            parent.onCameraSettled(map.region)
            settleNames(on: map)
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
                r.lineDashPattern = line.dash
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
            case let a as BikeAnnotation:
                let view = map.dequeueReusableAnnotationView(withIdentifier: BikeMarkerAnnotationView.reuseID, for: a)
                (view as? BikeMarkerAnnotationView)?.configure(a)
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

        func mapView(_ map: MKMapView, didSelect view: MKAnnotationView) {
            guard let a = view.annotation as? BikeAnnotation else { return }
            // 取消選取，同一站可以再點一次
            map.deselectAnnotation(a, animated: false)
            // 手指點的由 handleTap 處理（雙擊時不打開）；這裡只處理 VoiceOver 等其他方式的選取
            if let t = lastTouch, Date().timeIntervalSince(t) < 1 { return }
            parent.onSelect(a.station)
        }
    }
}

/// 第一次有大小時通知（地圖還沒排版前的範圍不準）
final class SizedMapView: MKMapView {
    var onFirstLayout: (() -> Void)?

    override init(frame: CGRect) {
        super.init(frame: frame)
        addGestureRecognizer(KeyboardDismissTap())
    }

    required init?(coder: NSCoder) {
        super.init(coder: coder)
        addGestureRecognizer(KeyboardDismissTap())
    }

    override func layoutSubviews() {
        super.layoutSubviews()
        guard bounds.width > 0, bounds.height > 0, let callback = onFirstLayout else { return }
        onFirstLayout = nil
        callback()
    }
}

// MARK: - 大眾運輸圖層（App 內建路網，只建立一次）

enum TransitMapLayers {
    /// YouBike 地圖的路線：臺鐵黑白相間（跟大眾運輸地圖一樣），捷運畫在上面
    static let lines: [MKOverlay] = traRailways + metroLines

    /// 捷運路線：同顏色、同粗細的線段合成一個圖層
    static let metroLines: [MKOverlay] = styledMetroLines()

    private static func styledMetroLines() -> [MKOverlay] {
        var groups: [String: (color: UIColor, width: CGFloat, polylines: [MKPolyline])] = [:]
        var order: [String] = []
        func add(_ segment: [GeoPoint], colorKey: String, color: @autoclosure () -> UIColor, width: CGFloat) {
            guard segment.count >= 2 else { return }
            let key = "\(colorKey)|\(width)"
            if groups[key] == nil {
                groups[key] = (color(), width, [])
                order.append(key)
            }
            let coords = segment.map(\.coordinate)
            groups[key]?.polylines.append(MKPolyline(coordinates: coords, count: coords.count))
        }
        for system in MetroNetwork.loadBundled()?.systems ?? [] {
            for line in system.lines {
                for (color, segments) in line.styledPaths {
                    for segment in segments {
                        add(segment, colorKey: "metro-" + color, color: UIColor(Color(lineColor: color)),
                            width: MetroMapStyle.lineWidth)
                    }
                }
            }
        }
        return order.compactMap { key in
            guard let g = groups[key] else { return nil }
            let overlay = StyledMultiPolyline(g.polylines)
            overlay.strokeColor = g.color
            overlay.lineWidth = g.width
            return overlay
        }
    }

    /// 車站圓點（外框色＋白色內圈）：同顏色、同大小的點合成一個圖層；外圈全部畫完再畫內圈。
    /// 捷運車站不在這裡：改用編號牌標註（見 `MetroBadgeController`）
    static let stationDots: [MKOverlay] = dots(for: TransitStationMark.all)

    /// 大眾運輸地圖的鐵路線：臺鐵黑白相間、高鐵橘白相間、阿里山林業鐵路紅白相間（見 `RailwayOverlay`）。
    /// 高鐵跟臺鐵共用路廊的路段（台北地下段、新竹、苗栗、台南、左營）、林鐵出嘉義站的一小段畫在臺鐵旁邊，兩條線並排
    static let railways: [MKOverlay] = traRailways + alishanRailways + hsrRailways

    /// 臺鐵：支線細一點、幹線畫在支線上面
    static let traRailways: [MKOverlay] = {
        let tra = TRANetwork.shared?.lines ?? []
        return [false, true].map { main in
            let segments = tra.filter { $0.main == main }.flatMap(\.segments).map { seg in seg.map { ($0, 0.0) } }
            return RailwayOverlay(segments: segments, width: main ? 5 : 4,
                                  dashColor: UIColor(white: 0.1, alpha: 1), outlineColor: UIColor(white: 0.1, alpha: 1))
        }
    }()

    private static let hsrRailways: [MKOverlay] = {
        var result: [MKOverlay] = []
        let hsr = THSRNetwork.shared
        let hsrSegments = zip(hsr.segments, hsr.shifts).map { seg, shifts in Array(zip(seg, shifts)) }
        if !hsrSegments.isEmpty {
            // 線寬 5：平移 5.5pt，跟臺鐵幹線剛好並排、中間留一點縫
            result.append(RailwayOverlay(segments: hsrSegments, width: 5, dashColor: UIColor(THSRNetwork.color),
                                         outlineColor: UIColor(THSRNetwork.color), shift: 5.5))
        }
        return result
    }()

    /// 阿里山林業鐵路（762 mm 窄軌）：線寬同臺鐵支線
    private static let alishanRailways: [MKOverlay] = {
        let afr = AlishanNetwork.shared
        let segments = zip(afr.segments, afr.shifts).map { seg, shifts in Array(zip(seg, shifts)) }
        guard !segments.isEmpty else { return [] }
        // 線寬 4：平移 5pt，跟臺鐵幹線（線寬 5）並排、中間留一點縫
        return [RailwayOverlay(segments: segments, width: 4, dashColor: UIColor(AlishanNetwork.color),
                               outlineColor: UIColor(AlishanNetwork.color), shift: 5)]
    }()

    /// 臺鐵、阿里山林鐵、高鐵車站圓點（大眾運輸地圖用）：同一個分級一組，縮小時一起隱藏；級別高的畫在上面
    static let railwayDots: [(marks: [TransitStationMark], overlays: [MKOverlay])] =
        [TransitStationMark.tra, TransitStationMark.alishan, TransitStationMark.hsr].flatMap { marks in
            [StationTier.regular, .important, .primary].map { tier in marks.filter { $0.tier == tier } }
        }
        .filter { !$0.isEmpty }
        .map { ($0, dots(for: $0)) }

    static func dots(for marks: [TransitStationMark]) -> [MKOverlay] {
        let marks = marks.filter { $0.badge == nil }
        var layers = DotLayers()
        for m in marks { layers.add(m.point, color: UIColor(m.ring), width: m.size) }
        for m in marks { layers.add(m.point, color: .white, width: m.size - m.ringWidth * 2) }
        return layers.overlays
    }
}

extension StationExitLayer {
    /// YouBike 地圖、大眾運輸地圖：用車站點（`TransitStationMark`）找出有站體資料的車站
    convenience init(marks: [TransitStationMark]) {
        let stations = Self.stations(from: marks, key: { $0.showsName ? $0.exitKey : nil },
                                     nameID: { $0.id }, name: { $0.name }, point: { $0.point })
        self.init(stations: stations, stationDots: [], showsStationBody: false)
    }

    func placeNames(on map: MKMapView, avoiding obstacles: [CGRect], stationMarks: [TransitStationMark])
        -> [String: (offset: CGPoint, rect: CGRect)] {
        guard isShown else { return [:] }
        let dotRects = stationMarks.compactMap { mark -> CGRect? in
            let point = map.convert(mark.point.coordinate, toPointTo: map)
            guard map.bounds.contains(point) else { return nil }
            // 捷運編號牌的範圍由呼叫端放在 obstacles
            guard mark.badge == nil else { return nil }
            return CGRect(x: point.x - mark.size / 2, y: point.y - mark.size / 2, width: mark.size, height: mark.size)
        }
        return placeNames(on: map, avoiding: obstacles + dotRects)
    }

}

/// 管理地圖上的捷運、臺鐵、高鐵站名標註（YouBike 地圖、大眾運輸地圖共用）：
/// 依 `StationNameLayout` 挑出要顯示的站名，只增減有變的標註
@MainActor
final class TransitNameController {
    private var annotations: [String: TransitNameAnnotation] = [:]
    private var satellite = false
    private let badges = MetroBadgeController()

    /// `fixed`：顯示出口的車站（站名標註 ID → 站名中心相對車站點的位移），站名一定顯示在這個位置
    /// （見 `StationExitLayer.placeNames`）；其他站名依 `StationNameLayout` 挑選，並避開 `obstacles`
    ///
    /// 捷運車站的編號牌先用 `updateBadges` 放好，再把回傳的 marks 交給這裡
    /// `movesKeyNames`：站名正下方放不下時改放旁邊（大眾運輸地圖，同捷運頁）
    func update(on map: MKMapView, marks: [TransitStationMark], satellite: Bool,
                fixed: [String: CGPoint] = [:], avoiding obstacles: [CGRect] = [], movesKeyNames: Bool = false) {
        if satellite != self.satellite {
            removeAll(from: map)
            self.satellite = satellite
        }
        let byID = Dictionary(marks.map { ($0.id, $0) }, uniquingKeysWith: { a, _ in a })
        var fixed = fixed
        func place(_ list: [StationNameLayout.Candidate], avoiding taken: [CGRect]) -> [StationNameLayout.Candidate] {
            StationNameLayout.place(list, in: map.region, avoiding: taken) { map.convert($0.coordinate, toPointTo: map) }
        }
        var candidates = marks.filter { $0.showsName && fixed[$0.id] == nil }
            .map { movesKeyNames ? $0.tieredNameCandidate : $0.nameCandidate }
        var shown: [StationNameLayout.Candidate] = []
        var taken = obstacles
        if movesKeyNames {
            // 正下方被擋住時改放四周找得到空位的地方（國外車站很多，只有大站這樣排）；編號牌挪開過的車站，站名跟著牌子走
            let first = candidates.filter { $0.isKey || $0.priority != nil }
            candidates.removeAll { $0.isKey || $0.priority != nil }
            for name in StationNameLayout.placeAround(first, in: map.region, bounds: map.bounds, avoiding: taken,
                                                      badge: { badges.rects[$0.id]?.size ?? CGSize(width: $0.dotSize, height: $0.dotSize) },
                                                      shift: { badges.offset(of: $0.id) },
                                                      project: { map.convert($0.coordinate, toPointTo: map) }) {
                fixed[name.candidate.id] = name.offset
                taken.append(name.rect)
            }
        }
        shown += place(candidates, avoiding: taken)
        var keep: [String: TransitNameAnnotation] = [:]
        var added: [TransitNameAnnotation] = []
        for (id, offset) in fixed {
            guard let mark = byID[id] else { continue }
            if let a = annotations[id], a.fixedOffset != nil {
                if a.fixedOffset != offset {
                    a.fixedOffset = offset
                    (map.view(for: a) as? TransitNameAnnotationView)?.configure(a)
                }
                keep[id] = a
            } else {
                let a = TransitNameAnnotation(mark: mark, satellite: satellite)
                a.fixedOffset = offset
                keep[id] = a
                added.append(a)
            }
        }
        for c in shown {
            if let a = annotations[c.id], a.fixedOffset == nil, a.mark.markerHeight == c.dotSize {
                keep[c.id] = a
            } else if let mark = byID[c.id] {
                let a = TransitNameAnnotation(mark: mark, satellite: satellite)
                keep[c.id] = a
                added.append(a)
            }
        }
        let removed = annotations.values.filter { keep[$0.mark.id] !== $0 }
        if !removed.isEmpty { map.removeAnnotations(removed) }
        if !added.isEmpty { map.addAnnotations(added) }
        annotations = keep
    }

    /// 放好捷運車站的編號牌。回傳的 marks 記下牌子在畫面上的高度（站名放在它下面），rects 是站名、出口要避開的範圍
    func updateBadges(on map: MKMapView, marks: [TransitStationMark], size: MetroBadgeSize,
                      avoiding obstacles: [CGRect] = []) -> (marks: [TransitStationMark], rects: [CGRect]) {
        sized(marks, rects: badges.update(on: map, items: marks.compactMap(\.badgeItem), size: size, avoiding: obstacles),
              hiddenHeight: nil)
    }

    /// 大眾運輸地圖：規則同捷運頁——整個路網的站碼都放得下才顯示，否則全部是圓點，再縮小就只留進出站人數多的車站（`showsCodes` 是 false）
    func updateBadgesAllOrDots(on map: MKMapView, marks: [TransitStationMark], showsCodes: Bool) -> (marks: [TransitStationMark], rects: [CGRect]) {
        sized(marks, rects: badges.updateAllOrDots(on: map, items: marks.compactMap(\.badgeItem), showsCodes: showsCodes),
              hiddenHeight: MetroMapStyle.lineWidth)
    }

    /// `hiddenHeight`：沒畫牌子的車站，站名離車站點多遠（nil 時照圓點大小）
    private func sized(_ marks: [TransitStationMark], rects: [String: CGRect],
                       hiddenHeight: CGFloat?) -> (marks: [TransitStationMark], rects: [CGRect]) {
        let sized = marks.map { mark -> TransitStationMark in
            guard mark.badge != nil else { return mark }
            var copy = mark
            copy.badgeHeight = rects[mark.id]?.height ?? hiddenHeight ?? mark.size
            return copy
        }
        // 內縮 1pt：站名剛好貼在自己的牌子下面，不算壓到
        return (sized, rects.values.map { $0.insetBy(dx: 1, dy: 1) })
    }

    func removeAll(from map: MKMapView) {
        map.removeAnnotations(Array(annotations.values))
        annotations = [:]
        badges.removeAll(from: map)
    }
}

/// 把很多個固定大小的圓點依顏色、大小分組，每組合成一個 `StyledMultiPolyline`。
/// 每個點是一段極短的線，配合圓頭線端畫成圓點（向量繪製，縮放時大小固定在螢幕上）。
struct DotLayers {
    private struct Key: Hashable {
        let color: UIColor
        let width: CGFloat
    }
    private var groups: [Key: [MKPolyline]] = [:]
    private var order: [Key] = []

    mutating func add(_ point: GeoPoint, color: UIColor, width: CGFloat) {
        guard width > 0 else { return }
        let key = Key(color: color, width: width)
        if groups[key] == nil { order.append(key) }
        var coords = [point.coordinate, CLLocationCoordinate2D(latitude: point.lat + 0.000_000_5, longitude: point.lon)]
        groups[key, default: []].append(MKPolyline(coordinates: &coords, count: 2))
    }

    var overlays: [MKOverlay] {
        order.compactMap { key in
            guard let polylines = groups[key] else { return nil }
            let overlay = StyledMultiPolyline(polylines)
            overlay.strokeColor = key.color
            overlay.lineWidth = key.width
            return overlay
        }
    }
}

/// 帶線條樣式的多段折線
final class StyledMultiPolyline: MKMultiPolyline {
    var strokeColor: UIColor = .gray
    var lineWidth: CGFloat = 3
    var dash: [NSNumber]?
}

/// 地圖上的導航路線：步行是藍色點線，騎車是紫色實線（避開捷運各線與站點標示的顏色）；走完的變灰色
struct BikeMapNavigation: Equatable {
    struct Leg: Equatable {
        var mode: TravelMode
        var points: [GeoPoint]
    }

    var legs: [Leg]
    /// 目前在第幾段；預覽時是 nil（每段都一樣清楚）
    var current: Int?
    /// 借車站、還車站，或步行要去的站
    var stations: [BikeStation]

    var isActive: Bool { current != nil }

    @MainActor
    init?(_ navigator: BikeNavigator) {
        guard let plan = navigator.plan else { return nil }
        legs = plan.legs.map { Leg(mode: $0.route.mode, points: $0.route.points) }
        current = navigator.isNavigating ? navigator.legIndex : nil
        stations = plan.legs.compactMap(\.station) + [navigator.destinationStation].compactMap { $0 }
    }

    /// 地圖上要顯示哪些站點：導航中只留借車站、還車站（或步行要去的站），其他都隱藏
    func visible(_ all: [BikeStation]) -> [BikeStation] {
        guard isActive else { return all }
        let ids = Set(stations.map(\.id))
        return all.filter { ids.contains($0.id) }
    }

    /// 整趟路線的範圍
    var rect: MKMapRect {
        legs.flatMap(\.points).reduce(MKMapRect.null) {
            $0.union(MKMapRect(origin: MKMapPoint($1.coordinate), size: MKMapSize(width: 1, height: 1)))
        }
    }

    static let walkColor = UIColor(red: 0.04, green: 0.45, blue: 0.95, alpha: 1)
    static let rideColor = UIColor(Color(hex: "#7A3DF0"))

    var overlays: [MKOverlay] {
        // 目前這段最後畫，蓋在最上面
        let order = legs.indices.sorted { a, b in (a == current ? 1 : 0, a) < (b == current ? 1 : 0, b) }
        return order.flatMap { i -> [MKOverlay] in
            let leg = legs[i]
            guard leg.points.count >= 2 else { return [] }
            let line = MKPolyline(coordinates: leg.points.map(\.coordinate), count: leg.points.count)
            func layer(_ color: UIColor, _ width: CGFloat, dash: [NSNumber]? = nil) -> StyledMultiPolyline {
                let overlay = StyledMultiPolyline([line])
                overlay.strokeColor = color
                overlay.lineWidth = width
                overlay.dash = dash
                return overlay
            }
            let done = current.map { i < $0 } ?? false
            let color = done ? UIColor.systemGray2 : (leg.mode == .ride ? Self.rideColor : Self.walkColor)
            if leg.mode == .walk {
                return [layer(.white, 10), layer(color, 6, dash: [0.1, 10])]
            }
            return [layer(.white, 10), layer(color, 6)]
        }
    }
}

// MARK: - 標註

final class BikeAnnotation: NSObject, MKAnnotation {
    var station: BikeStation
    var isFocused: Bool
    let coordinate: CLLocationCoordinate2D

    init(station: BikeStation, isFocused: Bool) {
        self.station = station
        self.isFocused = isFocused
        self.coordinate = station.location.coordinate
    }

    var title: String? { station.name }
}

final class TransitNameAnnotation: NSObject, MKAnnotation {
    let mark: TransitStationMark
    let satellite: Bool
    /// 畫出站體時：站名中心相對車站點的位移（一定顯示）；nil 時照一般站名放圓點下方
    var fixedOffset: CGPoint?
    var coordinate: CLLocationCoordinate2D { mark.point.coordinate }

    init(mark: TransitStationMark, satellite: Bool) {
        self.mark = mark
        self.satellite = satellite
    }

    var title: String? { mark.name }
}

/// 搜尋到的地點：紅色大頭針＋名稱（YouBike 地圖、大眾運輸地圖、捷運路網圖共用）
final class PlaceAnnotation: NSObject, MKAnnotation {
    static let reuseID = "place"
    let place: PlaceResult
    var coordinate: CLLocationCoordinate2D { place.location.coordinate }
    var title: String? { place.name }

    init(_ place: PlaceResult) {
        self.place = place
    }

    static func register(on map: MKMapView) {
        map.register(MKMarkerAnnotationView.self, forAnnotationViewWithReuseIdentifier: reuseID)
    }

    /// 地圖上的標記換成 `place`（nil 就拿掉）
    @MainActor
    static func sync(_ current: inout PlaceAnnotation?, to place: PlaceResult?, on map: MKMapView) {
        guard current?.place.id != place?.id else { return }
        if let old = current { map.removeAnnotation(old) }
        current = place.map(PlaceAnnotation.init)
        if let new = current { map.addAnnotation(new) }
    }

    @MainActor
    func view(on map: MKMapView) -> MKAnnotationView {
        let view = map.dequeueReusableAnnotationView(withIdentifier: Self.reuseID, for: self)
        if let marker = view as? MKMarkerAnnotationView {
            marker.markerTintColor = .systemRed
            marker.glyphImage = UIImage(systemName: "mappin")
            marker.displayPriority = .required
            marker.titleVisibility = .visible
            marker.accessibilityLabel = place.name
        }
        return view
    }
}

/// 地圖上標數量的站點：上方是可借車輛、下方是可還空位（UIKit 版，比 SwiftUI 標註輕很多）。
final class BikeMarkerAnnotationView: MKAnnotationView {
    static let reuseID = "bike"
    private let box = UIView()
    private let topBand = UIView()
    private let bottomBand = UIView()
    private let bikesLabel = UILabel()
    private let docksLabel = UILabel()

    override init(annotation: MKAnnotation?, reuseIdentifier: String?) {
        super.init(annotation: annotation, reuseIdentifier: reuseIdentifier)
        canShowCallout = false
        displayPriority = .required
        collisionMode = .rectangle
        box.layer.cornerCurve = .continuous
        box.layer.masksToBounds = true
        box.layer.borderWidth = 1.5
        bottomBand.backgroundColor = .white
        for label in [bikesLabel, docksLabel] {
            label.textAlignment = .center
            label.adjustsFontSizeToFitWidth = true
            label.minimumScaleFactor = 0.6
            label.lineBreakMode = .byClipping
        }
        bikesLabel.textColor = .white
        topBand.addSubview(bikesLabel)
        bottomBand.addSubview(docksLabel)
        box.addSubview(topBand)
        box.addSubview(bottomBand)
        addSubview(box)
        layer.shadowColor = UIColor.black.cgColor
        layer.shadowOpacity = 0.25
        layer.shadowRadius = 1.5
        layer.shadowOffset = CGSize(width: 0, height: 0.5)
        isAccessibilityElement = true
    }

    required init?(coder: NSCoder) { fatalError("init(coder:) has not been implemented") }

    private static func font(size: CGFloat) -> UIFont {
        let base = UIFont.monospacedDigitSystemFont(ofSize: size, weight: .bold)
        guard let rounded = base.fontDescriptor.withDesign(.rounded) else { return base }
        return UIFont(descriptor: rounded, size: size)
    }

    private static let smallFont = font(size: 11)
    private static let largeFont = font(size: 14)

    func configure(_ a: BikeAnnotation) {
        let s = a.station
        let focused = a.isFocused
        let known = s.isAvailabilityKnown
        let width: CGFloat = focused ? 38 : 30
        let half: CGFloat = focused ? 21 : 16
        let corner: CGFloat = focused ? 9 : 7
        let bikeColor = known ? BikeColors.bikes(count: s.availableBikes, active: s.isActive) : .systemGray

        let size = CGSize(width: width, height: half * 2)
        frame.size = size
        box.frame = CGRect(origin: .zero, size: size)
        topBand.frame = CGRect(x: 0, y: 0, width: width, height: half)
        bottomBand.frame = CGRect(x: 0, y: half, width: width, height: half)
        bikesLabel.frame = topBand.bounds.insetBy(dx: 2, dy: 0)
        docksLabel.frame = bottomBand.bounds.insetBy(dx: 2, dy: 0)
        // 錨點在下緣中間（同 SwiftUI Annotation 預設）
        centerOffset = CGPoint(x: 0, y: -half)

        box.layer.cornerRadius = corner
        box.layer.borderColor = bikeColor.cgColor
        topBand.backgroundColor = bikeColor
        let font = focused ? Self.largeFont : Self.smallFont
        bikesLabel.font = font
        docksLabel.font = font
        bikesLabel.text = known ? "\(s.availableBikes)" : "?"
        docksLabel.text = known ? "\(s.emptyDocks)" : "?"
        docksLabel.textColor = known ? BikeColors.docks(count: s.emptyDocks, active: s.isActive) : .systemGray
        layer.shadowPath = UIBezierPath(roundedRect: CGRect(origin: .zero, size: size), cornerRadius: corner).cgPath
        zPriority = focused ? .max : .defaultUnselected
        accessibilityLabel = known
            ? "\(s.name)，可借 \(s.availableBikes) 台，可還 \(s.emptyDocks) 位\(s.cachedAt != nil ? "（上一次的資料）" : "")"
            : "\(s.name)，數量暫時查不到"
    }
}

/// 捷運、臺鐵站名（畫在車站圓點下方，樣式見 `StationNameStyle`；擋到其他標示時地圖會先藏起來）。
final class TransitNameAnnotationView: MKAnnotationView {
    static let reuseID = "transitName"
    private let text = StationNameTextView()

    override init(annotation: MKAnnotation?, reuseIdentifier: String?) {
        super.init(annotation: annotation, reuseIdentifier: reuseIdentifier)
        canShowCallout = false
        isEnabled = false
        isUserInteractionEnabled = false
        displayPriority = .defaultLow
        collisionMode = .rectangle
        zPriority = MapMarkerLevel.name
        addSubview(text)
    }

    required init?(coder: NSCoder) { fatalError("init(coder:) has not been implemented") }

    func configure(_ a: TransitNameAnnotation) {
        configure(name: a.mark.name, dotSize: a.mark.markerHeight, satellite: a.satellite)
        if let offset = a.fixedOffset {
            centerOffset = offset
            displayPriority = .required
        }
    }

    /// 站名放在大小 `dotSize` 的圓點正下方（路線動態頁的公車站名也用這個）
    func configure(name: String, dotSize: CGFloat, satellite: Bool) {
        displayPriority = .defaultLow
        text.configure(name: name, satellite: satellite)
        let size = StationNameStyle.labelSize(name)
        frame.size = size
        text.frame = CGRect(origin: .zero, size: size)
        centerOffset = CGPoint(x: 0, y: StationNameStyle.centerOffset(name: name, dotSize: dotSize))
        accessibilityLabel = name
    }

    /// 站名標示的大小（排除互相重疊的站名用）
    static func labelSize(_ name: String) -> CGSize { StationNameStyle.labelSize(name) }
}

/// 站點顏色（UIKit）：同 `BikeMarker.color` / `BikeMarker.dockColor`
enum BikeColors {
    static let green = UIColor(Color(hex: "#3BA57A"))
    static let red = UIColor(Color.etaRed)
    static let dark = UIColor(Color(hex: "#3A3A3C"))

    static func bikes(count: Int, active: Bool) -> UIColor {
        if !active { return .systemGray }
        if count == 0 { return red }
        if count <= 3 { return .systemOrange }
        return green
    }

    static func docks(count: Int, active: Bool) -> UIColor {
        if !active { return .systemGray }
        if count == 0 { return red }
        if count <= 3 { return .systemOrange }
        return dark
    }

    static func dot(for s: BikeStation) -> UIColor {
        guard s.isAvailabilityKnown else { return .systemGray }
        return bikes(count: s.availableBikes, active: s.isActive)
    }
}
