import SwiftUI
import MapKit

/// 要地圖移到哪裡：每次要求都是新的 id，同一個要求只執行一次
struct RouteCameraRequest: Equatable {
    let id = UUID()
    var rect: MKMapRect
    var animated: Bool

    static func == (a: Self, b: Self) -> Bool { a.id == b.id }
}

/// 路線動態頁的地圖（UIKit `MKMapView`）：路線（含行駛方向箭頭）、站點圓點、站名、公車、目前位置，
/// 底下墊捷運路線與車站（同 YouBike 地圖、大眾運輸地圖的圖層）。
///
/// 原本用 SwiftUI `Map`，但它沒辦法自訂線條的畫法，箭頭只能每次縮放都重建一個圖層，縮放時會閃。
/// 改用 `MKMapView` 後箭頭由 `RouteArrowRenderer` 直接畫進地圖：縮放時跟著地圖平順地放大縮小，不會閃。
struct RouteMapView: UIViewRepresentable {
    /// 哪一個方向（換方向時整條路線重畫）
    var directionID: Int?
    /// 依行駛方向排好的路線線型
    var path: [GeoPoint]
    /// 有座標的站
    var stops: [BusStop]
    /// 有區間車時：區間車行駛的路段畫深色、只有主線的路段畫淺色，區間車沒停的站畫成淺色小點
    var shortTurn: ShortTurnRoutes.MapSegments? = nil
    var busPins: [RouteDetailViewModel.BusPin]
    /// 多久重新抓一次公車位置（秒）：推算公車移動時用
    var refreshInterval: TimeInterval
    var accent: UIColor
    var cameraRequest: RouteCameraRequest?
    /// 指北針離地圖頂端多遠（放在右上角選單按鈕下方）
    var compassTop: CGFloat
    var location: LocationManager
    var tracker: MapCameraTracker
    var onSelectStop: (BusStop) -> Void

    /// 站點圓點的大小（pt）
    static let stopDotSize: CGFloat = 14
    /// 區間車沒停的站：小一點、淺色外圈
    static let unservedDotSize: CGFloat = 11
    /// 區間車另外繞行的路段：細線
    static let detourLineWidth: CGFloat = 4
    static let detourColor = UIColor(red: 0.85, green: 0.35, blue: 0.19, alpha: 1)

    /// 淺色路段：主題色混白色（不用半透明，線段接頭重疊處才不會變深）
    static func lightColor(of accent: UIColor) -> UIColor {
        var r: CGFloat = 0, g: CGFloat = 0, b: CGFloat = 0, a: CGFloat = 0
        guard accent.getRed(&r, green: &g, blue: &b, alpha: &a) else { return accent.withAlphaComponent(0.5) }
        // 混白的比例：太高在地圖上會太淡看不清楚
        let k: CGFloat = 0.32
        return UIColor(red: r + (1 - r) * k, green: g + (1 - g) * k, blue: b + (1 - b) * k, alpha: 1)
    }

    func makeCoordinator() -> Coordinator { Coordinator(parent: self) }

    func makeUIView(context: Context) -> UIView {
        let container = UIView()
        let map = SizedMapView(frame: .zero)
        map.translatesAutoresizingMaskIntoConstraints = false
        map.showsUserLocation = true
        map.showsCompass = false
        map.showsScale = false
        let configuration = MKStandardMapConfiguration()
        configuration.pointOfInterestFilter = .excludingAll
        map.preferredConfiguration = configuration
        container.addSubview(map)

        // 指北針：地圖轉動時才出現
        let compass = MKCompassButton(mapView: map)
        compass.translatesAutoresizingMaskIntoConstraints = false
        compass.compassVisibility = .adaptive
        container.addSubview(compass)

        let top = compass.topAnchor.constraint(equalTo: container.topAnchor, constant: compassTop)
        NSLayoutConstraint.activate([
            map.topAnchor.constraint(equalTo: container.topAnchor),
            map.bottomAnchor.constraint(equalTo: container.bottomAnchor),
            map.leadingAnchor.constraint(equalTo: container.leadingAnchor),
            map.trailingAnchor.constraint(equalTo: container.trailingAnchor),
            top,
            compass.trailingAnchor.constraint(equalTo: container.trailingAnchor, constant: -16),
        ])
        context.coordinator.compassTopConstraint = top
        context.coordinator.attach(map)
        return container
    }

    func updateUIView(_ view: UIView, context: Context) {
        context.coordinator.parent = self
        context.coordinator.apply(self)
    }

    static func dismantleUIView(_ view: UIView, coordinator: Coordinator) {
        coordinator.stopAnimating()
        coordinator.mapView?.delegate = nil
    }

    // MARK: - Coordinator

    @MainActor
    final class Coordinator: NSObject, MKMapViewDelegate, UIGestureRecognizerDelegate {
        var parent: RouteMapView
        weak var mapView: MKMapView?
        weak var compassTopConstraint: NSLayoutConstraint?

        private var routeOverlays: [MKOverlay] = []
        private var dotOverlays: [MKOverlay] = []
        private var nameAnnotations: [String: StopNameAnnotation] = [:]
        /// 捷運站名（讓位給公車站名）
        private let metroNames = TransitNameController()
        private var busAnnotations: [String: BusPinMapAnnotation] = [:]
        /// 沿著路線推算公車位置（換方向時重建）
        private var motion: BusMotionModel?
        /// 由 `motion` 推算位置的車牌（其他的車照原始位置顯示）
        private var movingPlates = Set<String>()
        /// 每個畫面更新一次公車位置
        private var displayLink: CADisplayLink?
        private var lastDirection: Int??
        private var lastPath: [GeoPoint] = []
        private var lastStops: [BusStop] = []
        private var lastShortTurn: ShortTurnRoutes.MapSegments?
        private var lastAccent: UIColor?
        private var lastCameraID: UUID?
        /// 地圖還沒有大小時收到的移動要求（有大小之後才套用）
        private var pendingCamera: RouteCameraRequest?
        private var isLaidOut = false

        init(parent: RouteMapView) {
            self.parent = parent
        }

        func attach(_ map: SizedMapView) {
            mapView = map
            map.onFirstLayout = { [weak self, weak map] in
                guard let self, let map else { return }
                self.isLaidOut = true
                if let pending = self.pendingCamera {
                    self.pendingCamera = nil
                    map.setVisibleMapRect(pending.rect, animated: false)
                }
                // 排版中不改標註，等這輪排版完再放站名
                DispatchQueue.main.async { [weak self, weak map] in
                    guard let self, let map else { return }
                    self.updateNames(on: map)
                }
            }
            map.delegate = self
            map.register(TransitNameAnnotationView.self, forAnnotationViewWithReuseIdentifier: TransitNameAnnotationView.reuseID)
            map.register(BusPinAnnotationView.self, forAnnotationViewWithReuseIdentifier: BusPinAnnotationView.reuseID)
            // 捷運路線墊在公車路線下面；捷運站圓點在公車路線之上、公車站點之下，路線重疊時車站才不會被蓋住
            for (i, overlay) in TransitMapLayers.metroLines.enumerated() {
                map.insertOverlay(overlay, at: i, level: .aboveRoads)
            }
            map.addOverlays(TransitMapLayers.metroStationDots, level: .aboveLabels)
            // 點地圖上的站點（圓點附近 22pt 內）：定位到這一站
            let tap = UITapGestureRecognizer(target: self, action: #selector(handleTap(_:)))
            tap.delegate = self
            map.addGestureRecognizer(tap)
        }

        /// SwiftUI 每次重新計算畫面都會呼叫：只處理有變的部分
        func apply(_ p: RouteMapView) {
            guard let map = mapView else { return }
            compassTopConstraint?.constant = p.compassTop
            let accentChanged = lastAccent != p.accent
            let shortTurnChanged = lastShortTurn != p.shortTurn
            if accentChanged || shortTurnChanged || lastDirection != .some(p.directionID) || lastPath != p.path {
                updateRoute(p, on: map)
            }
            if accentChanged || shortTurnChanged || lastStops != p.stops {
                updateStops(p, on: map)
            }
            lastAccent = p.accent
            lastDirection = .some(p.directionID)
            lastPath = p.path
            lastStops = p.stops
            lastShortTurn = p.shortTurn
            motion?.horizon = max(p.refreshInterval, 5)
            updateBuses(p.busPins, on: map)

            if let request = p.cameraRequest, request.id != lastCameraID {
                lastCameraID = request.id
                if isLaidOut {
                    map.setVisibleMapRect(request.rect, animated: request.animated)
                } else {
                    pendingCamera = request
                }
            }
        }

        // MARK: 路線與站點

        /// 主題色的線＋白色箭頭（同一層級，箭頭加在線之後所以畫在上面）
        private func updateRoute(_ p: RouteMapView, on map: MKMapView) {
            let old = routeOverlays
            routeOverlays = []
            func polyline(_ parts: [[GeoPoint]], color: UIColor, width: CGFloat) -> StyledMultiPolyline? {
                let lines = parts.filter { $0.count >= 2 }.map { part -> MKPolyline in
                    let coords = part.map(\.coordinate)
                    return MKPolyline(coordinates: coords, count: coords.count)
                }
                guard !lines.isEmpty else { return nil }
                let line = StyledMultiPolyline(lines)
                line.strokeColor = color
                line.lineWidth = width
                return line
            }
            if p.path.count >= 2 {
                if let segments = p.shortTurn {
                    // 區間車另外繞行的細線在最下面，再來淺色（只有主線）、深色（區間車也有開）
                    if let detour = polyline(segments.detours, color: RouteMapView.detourColor,
                                             width: RouteMapView.detourLineWidth) { routeOverlays.append(detour) }
                    if let light = polyline(segments.mainOnly, color: RouteMapView.lightColor(of: p.accent),
                                            width: RouteArrowStyle.lineWidth) { routeOverlays.append(light) }
                    if let dark = polyline(segments.covered, color: p.accent,
                                           width: RouteArrowStyle.lineWidth) { routeOverlays.append(dark) }
                } else if let line = polyline([p.path], color: p.accent, width: RouteArrowStyle.lineWidth) {
                    routeOverlays.append(line)
                }
                if let route = RoutePath(path: p.path) {
                    routeOverlays.append(RouteArrowOverlay(route: route,
                                                           sparseRanges: Self.sparseRanges(p.shortTurn?.mainOnly ?? [], on: route)))
                }
            }
            // 插在捷運路線之上、站點圓點之下
            let base = TransitMapLayers.metroLines.count
            for (i, overlay) in routeOverlays.enumerated() {
                map.insertOverlay(overlay, at: base + i, level: .aboveRoads)
            }
            if !old.isEmpty { map.removeOverlays(old) }
            // 換了路線：公車重新開始推算
            motion = RoutePath(path: p.path).map { BusMotionModel(path: $0, horizon: p.refreshInterval) }
            movingPlates = []
        }

        /// 淺色路段在路線上的距離範圍（箭頭畫稀疏一點）
        static func sparseRanges(_ parts: [[GeoPoint]], on route: RoutePath) -> [ClosedRange<Double>] {
            let slack = 5 / route.metersPerMapPoint
            var ranges: [ClosedRange<Double>] = []
            var hint: Double? = 0
            for part in parts {
                guard let first = part.first, let last = part.last, part.count >= 2 else { continue }
                let a = route.project(MKMapPoint(first.coordinate), near: hint, slack: slack).s
                let b = route.project(MKMapPoint(last.coordinate), near: a, slack: slack).s
                if b > a { ranges.append(a...b) }
                hint = max(a, b)
            }
            return ranges
        }

        /// 站點圓點（主題色外圈＋白色內圈）與站名
        private func updateStops(_ p: RouteMapView, on map: MKMapView) {
            let old = dotOverlays
            var layers = DotLayers()
            // 區間車沒停的站：小一點、淺色外圈（和淺色路段一致）
            let served = p.shortTurn?.servedStopIDs
            let light = RouteMapView.lightColor(of: p.accent)
            for s in p.stops {
                if let served, !served.contains(s.id) {
                    layers.add(s.location, color: light, width: RouteMapView.unservedDotSize)
                } else {
                    layers.add(s.location, color: p.accent, width: RouteMapView.stopDotSize)
                }
            }
            for s in p.stops {
                let size = served.map { $0.contains(s.id) } == false ? RouteMapView.unservedDotSize : RouteMapView.stopDotSize
                layers.add(s.location, color: .white, width: size - 5)
            }
            dotOverlays = layers.overlays
            map.addOverlays(dotOverlays, level: .aboveLabels)
            if !old.isEmpty { map.removeOverlays(old) }

            // 換了一組站：站名全部重放
            map.removeAnnotations(Array(nameAnnotations.values))
            nameAnnotations = [:]
            updateNames(on: map, stops: p.stops)
        }

        /// 站名：互相重疊的只留一個（起訖站優先，其餘依站序），放大後顯示更多。地圖停下來時重新排一次。
        private func updateNames(on map: MKMapView, stops: [BusStop]? = nil) {
            guard isLaidOut else { return }
            let stops = stops ?? parent.stops
            let bounds = map.bounds.insetBy(dx: -60, dy: -30)
            let ordered = stops.count > 2 ? [stops[0], stops[stops.count - 1]] + stops[1..<(stops.count - 1)] : stops
            let dot = RouteMapView.stopDotSize
            var placed: [CGRect] = []
            var keep: [String: StopNameAnnotation] = [:]
            var added: [StopNameAnnotation] = []
            for stop in ordered where keep[stop.id] == nil {
                let p = map.convert(stop.location.coordinate, toPointTo: map)
                guard bounds.contains(p) else { continue }
                let size = TransitNameAnnotationView.labelSize(stop.name)
                let rect = CGRect(x: p.x - size.width / 2, y: p.y + dot / 2 + 1, width: size.width, height: size.height)
                    .insetBy(dx: -3, dy: -1)
                if placed.contains(where: { $0.intersects(rect) }) { continue }
                placed.append(rect)
                if let a = nameAnnotations[stop.id] {
                    keep[stop.id] = a
                } else {
                    let a = StopNameAnnotation(stop: stop)
                    keep[stop.id] = a
                    added.append(a)
                }
            }
            let removed = nameAnnotations.values.filter { keep[$0.stop.id] == nil }
            if !removed.isEmpty { map.removeAnnotations(removed) }
            if !added.isEmpty { map.addAnnotations(added) }
            nameAnnotations = keep

            // 捷運站名放在剩下的空位，避開公車站名與站點圓點
            let dots = stops.map { stop -> CGRect in
                let p = map.convert(stop.location.coordinate, toPointTo: map)
                return CGRect(x: p.x - dot / 2, y: p.y - dot / 2, width: dot, height: dot)
            }.filter(bounds.intersects)
            metroNames.update(on: map, marks: TransitStationMark.metro, satellite: false, avoiding: placed + dots)
        }

        // MARK: 公車

        private func updateBuses(_ pins: [RouteDetailViewModel.BusPin], on map: MKMapView) {
            let now = Date()
            movingPlates = motion?.update(pins, now: now) ?? []
            var keep: [String: BusPinMapAnnotation] = [:]
            var added: [BusPinMapAnnotation] = []
            for pin in pins {
                let moving = motion?.state(of: pin.plate, at: now)
                let coordinate = moving?.point.coordinate ?? pin.location.coordinate
                let bearing = moving.map { $0.bearing ?? pin.bearing } ?? pin.bearing
                if let a = busAnnotations[pin.plate] {
                    if moving == nil, a.coordinate.latitude != coordinate.latitude || a.coordinate.longitude != coordinate.longitude {
                        // 不在路線上的車：直接往新位置滑過去
                        UIView.animate(withDuration: 0.6) { a.coordinate = coordinate }
                    }
                    setBearing(bearing, of: a, on: map)
                    keep[pin.plate] = a
                } else {
                    let a = BusPinMapAnnotation(plate: pin.plate, coordinate: coordinate, bearing: bearing)
                    keep[pin.plate] = a
                    added.append(a)
                }
            }
            let removed = busAnnotations.values.filter { keep[$0.plate] == nil }
            if !removed.isEmpty { map.removeAnnotations(removed) }
            if !added.isEmpty { map.addAnnotations(added) }
            busAnnotations = keep
            if movingPlates.isEmpty { stopAnimating() } else { startAnimating() }
        }

        /// 方向變了 2 度以上才重畫圖示（每個畫面都重畫太耗電）
        private func setBearing(_ bearing: Double?, of a: BusPinMapAnnotation, on map: MKMapView) {
            let changed: Bool
            switch (a.bearing, bearing) {
            case (nil, nil): changed = false
            case let (old?, new?):
                let diff = abs((new - old).truncatingRemainder(dividingBy: 360))
                changed = min(diff, 360 - diff) >= 2
            default: changed = true
            }
            guard changed else { return }
            a.bearing = bearing
            (map.view(for: a) as? BusPinAnnotationView)?.updateBearing(a, tracker: parent.tracker)
        }

        // MARK: 公車沿路線前進

        func startAnimating() {
            guard displayLink == nil else { return }
            let link = CADisplayLink(target: self, selector: #selector(step))
            // 公車移動很慢，每秒 30 次就很順，也比較省電
            link.preferredFrameRateRange = CAFrameRateRange(minimum: 10, maximum: 30, preferred: 30)
            link.add(to: .main, forMode: .common)
            displayLink = link
        }

        func stopAnimating() {
            displayLink?.invalidate()
            displayLink = nil
        }

        @objc private func step() {
            guard let map = mapView, let motion else { return }
            let now = Date()
            for plate in movingPlates {
                guard let a = busAnnotations[plate], let state = motion.state(of: plate, at: now) else { continue }
                a.coordinate = state.point.coordinate
                if let bearing = state.bearing { setBearing(bearing, of: a, on: map) }
            }
        }

        // MARK: 點選站點

        /// 地圖上手指位置附近（22pt 內）最近的站點
        private func stop(near point: CGPoint, on map: MKMapView) -> BusStop? {
            var best: (stop: BusStop, distance: CGFloat)?
            for s in parent.stops {
                let p = map.convert(s.location.coordinate, toPointTo: map)
                let d = hypot(p.x - point.x, p.y - point.y)
                if d <= 22, d < (best?.distance ?? .infinity) { best = (s, d) }
            }
            return best?.stop
        }

        @objc private func handleTap(_ gesture: UITapGestureRecognizer) {
            guard gesture.state == .ended, let map = mapView,
                  let s = stop(near: gesture.location(in: map), on: map) else { return }
            parent.onSelectStop(s)
        }

        func gestureRecognizer(_ g: UIGestureRecognizer, shouldRecognizeSimultaneouslyWith other: UIGestureRecognizer) -> Bool {
            true
        }

        // MARK: MKMapViewDelegate

        func mapViewDidChangeVisibleRegion(_ map: MKMapView) {
            parent.tracker.update(heading: map.camera.heading)
        }

        func mapView(_ map: MKMapView, regionDidChangeAnimated animated: Bool) {
            updateNames(on: map)
        }

        func mapView(_ map: MKMapView, rendererFor overlay: MKOverlay) -> MKOverlayRenderer {
            if let line = overlay as? StyledMultiPolyline {
                let r = MKMultiPolylineRenderer(multiPolyline: line)
                r.strokeColor = line.strokeColor
                r.lineWidth = line.lineWidth
                r.lineCap = .round
                r.lineJoin = .round
                return r
            }
            if overlay is RouteArrowOverlay {
                return RouteArrowRenderer(overlay: overlay)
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
                view.configure(location: parent.location, tracker: parent.tracker)
                return view
            case let a as StopNameAnnotation:
                let view = map.dequeueReusableAnnotationView(withIdentifier: TransitNameAnnotationView.reuseID, for: a)
                (view as? TransitNameAnnotationView)?.configure(name: a.stop.name, dotSize: RouteMapView.stopDotSize,
                                                                satellite: false)
                return view
            case let a as TransitNameAnnotation:
                let view = map.dequeueReusableAnnotationView(withIdentifier: TransitNameAnnotationView.reuseID, for: a)
                (view as? TransitNameAnnotationView)?.configure(a)
                return view
            case let a as BusPinMapAnnotation:
                let view = map.dequeueReusableAnnotationView(withIdentifier: BusPinAnnotationView.reuseID, for: a)
                (view as? BusPinAnnotationView)?.configure(a, tracker: parent.tracker)
                return view
            default:
                return nil
            }
        }
    }
}

// MARK: - 標註

final class StopNameAnnotation: NSObject, MKAnnotation {
    let stop: BusStop
    var coordinate: CLLocationCoordinate2D { stop.location.coordinate }
    var title: String? { stop.name }

    init(stop: BusStop) {
        self.stop = stop
    }
}

final class BusPinMapAnnotation: NSObject, MKAnnotation {
    let plate: String
    var bearing: Double?
    @objc dynamic var coordinate: CLLocationCoordinate2D

    init(plate: String, coordinate: CLLocationCoordinate2D, bearing: Double?) {
        self.plate = plate
        self.bearing = bearing
        self.coordinate = coordinate
    }
}

/// 公車圖示（同一個 SwiftUI 圖示放進 UIKit 標註）：位置對齊外框圓圈的中心，永遠在站名、路線之上。
final class BusPinAnnotationView: MKAnnotationView {
    static let reuseID = "busPin"
    private var host: UIHostingController<BusPinAnnotation>?

    func configure(_ a: BusPinMapAnnotation, tracker: MapCameraTracker) {
        canShowCallout = false
        isEnabled = false
        displayPriority = .required
        zPriority = .init(rawValue: MKAnnotationViewZPriority.max.rawValue - 1)
        let size = BusPinMarker.pointerSize
        // 只改大小，不動位置（改 frame 會讓圖示先跳到畫面左上角）
        bounds = CGRect(x: 0, y: 0, width: size, height: size)
        isAccessibilityElement = true
        accessibilityLabel = "公車 \(a.plate)"
        let root = BusPinAnnotation(bearing: a.bearing, tracker: tracker)
        if let host {
            host.rootView = root
            return
        }
        let h = UIHostingController(rootView: root)
        h.view.backgroundColor = .clear
        h.view.isUserInteractionEnabled = false
        h.view.frame = bounds
        h.view.autoresizingMask = [.flexibleWidth, .flexibleHeight]
        addSubview(h.view)
        host = h
    }

    /// 只換行駛方向（公車移動時每隔一段就會呼叫）
    func updateBearing(_ a: BusPinMapAnnotation, tracker: MapCameraTracker) {
        host?.rootView = BusPinAnnotation(bearing: a.bearing, tracker: tracker)
    }
}
