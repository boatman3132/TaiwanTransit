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
/// 底下墊捷運路線與車站編號牌。公車和捷運走同一條路時，捷運線不動，公車線平行移到旁邊（見 `RouteLanes`）。
///
/// 原本用 SwiftUI `Map`，但它沒辦法自訂線條的畫法，箭頭只能每次縮放都重建一個圖層，縮放時會閃。
/// 改用 `MKMapView` 後箭頭由 `RouteLineRenderer` 直接畫進地圖：縮放時跟著地圖平順地放大縮小，不會閃。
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
    /// 點選一站後，同一班車到這站與後面各站還要多久（站點改成寫分鐘數的方框）
    var forecast: BusTripForecast?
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
        // `RouteCameraRequest` 的範圍是照整個螢幕算的；不關掉的話 MapKit 會再扣一次安全區，
        // 範圍被縮小又往下移，路線下半段會跑到時刻表後面
        map.insetsLayoutMarginsFromSafeArea = false
        map.layoutMargins = .zero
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

        private var routeOverlay: RouteLineOverlay?
        /// 一個螢幕點等於多少地圖點（地圖停下來時更新；線寬、平移都依它換算）
        private var unit = 12.0
        /// 站點：畫成標註，才能放在「目前位置」藍點上面
        private var stopAnnotations: [String: BusStopAnnotation] = [:]
        /// 每一站在路線上離起點多遠（站點跟著路線平移）；離路線太遠的站沒有
        private var stopDistances: [String: Double] = [:]
        /// 站點在畫面上的範圍
        private var stopRects: [String: CGRect] = [:]
        private var lastForecast: BusTripForecast?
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
                    self.updateUnit(on: map, tolerance: 0)
                    self.updateLabels(on: map)
                }
            }
            map.delegate = self
            map.register(TransitNameAnnotationView.self, forAnnotationViewWithReuseIdentifier: TransitNameAnnotationView.reuseID)
            map.register(BusPinAnnotationView.self, forAnnotationViewWithReuseIdentifier: BusPinAnnotationView.reuseID)
            map.register(BusStopAnnotationView.self, forAnnotationViewWithReuseIdentifier: BusStopAnnotationView.reuseID)
            MetroBadgeController.register(on: map)
            // 捷運路線墊在公車路線下面；捷運站編號牌是標註，在公車路線之上、公車站點之下
            for (i, overlay) in TransitMapLayers.metroLines.enumerated() {
                map.insertOverlay(overlay, at: i, level: .aboveRoads)
            }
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
            let routeChanged = lastDirection != .some(p.directionID) || lastPath != p.path
            if accentChanged || shortTurnChanged || routeChanged {
                updateRoute(p, on: map)
            }
            if accentChanged || shortTurnChanged || routeChanged || lastStops != p.stops {
                locateStops(p)
                updateStops(p, on: map)
                updateLabels(on: map)
            } else if lastForecast != p.forecast {
                updateLabels(on: map)
            }
            lastForecast = p.forecast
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

        /// 主題色的線＋白色箭頭（同一個圖層，見 `RouteLineOverlay`）
        private func updateRoute(_ p: RouteMapView, on map: MKMapView) {
            let old = routeOverlay
            routeOverlay = nil
            if let route = RoutePath(path: p.path) {
                typealias Part = RouteLineOverlay.Part
                var parts: [Part] = []
                if let segments = p.shortTurn {
                    // 區間車另外繞行的細線在最下面，再來淺色（只有主線）、深色（區間車也有開）
                    parts += segments.detours.map { Part(points: $0, color: RouteMapView.detourColor, width: RouteMapView.detourLineWidth) }
                    parts += segments.mainOnly.map { Part(points: $0, color: RouteMapView.lightColor(of: p.accent), width: RouteArrowStyle.lineWidth) }
                    parts += segments.covered.map { Part(points: $0, color: p.accent, width: RouteArrowStyle.lineWidth) }
                } else {
                    parts = [Part(points: p.path, color: p.accent, width: RouteArrowStyle.lineWidth)]
                }
                let overlay = RouteLineOverlay(lanes: RouteLanes(route: route), parts: parts,
                                               sparse: p.shortTurn?.mainOnly ?? [], unit: unit)
                routeOverlay = overlay
                // 插在捷運路線之上
                map.insertOverlay(overlay, at: TransitMapLayers.metroLines.count, level: .aboveRoads)
            }
            if let old { map.removeOverlay(old) }
            // 換了路線：公車重新開始推算
            motion = RoutePath(path: p.path).map { BusMotionModel(path: $0, horizon: p.refreshInterval) }
            movingPlates = []
        }

        /// 兩線至少隔多少地圖點
        private var laneTarget: Double { routeOverlay?.target(unit: unit) ?? 0 }

        /// 地圖縮放後重新換算線寬與平移；比例差不到 `tolerance` 就不重畫
        private func updateUnit(on map: MKMapView, tolerance: Double) {
            guard isLaidOut, map.bounds.width > 0 else { return }
            let center = CGPoint(x: map.bounds.midX, y: map.bounds.midY)
            let a = MKMapPoint(map.convert(center, toCoordinateFrom: map))
            let b = MKMapPoint(map.convert(CGPoint(x: center.x + 100, y: center.y), toCoordinateFrom: map))
            let new = hypot(a.x - b.x, a.y - b.y) / 100
            guard new > 0, new.isFinite, abs(log(new / unit)) > tolerance else { return }
            unit = new
            guard let overlay = routeOverlay else { return }
            overlay.setUnit(new)
            map.renderer(for: overlay)?.setNeedsDisplay()
            guard !overlay.lanes.isEmpty else { return }
            // 站點、站名跟著路線一起移；公車由 updateBuses／step 依新的比例放
            for a in stopAnnotations.values { a.coordinate = displayCoordinate(of: a.stop) }
            for a in nameAnnotations.values { a.coordinate = displayCoordinate(of: a.stop) }
            step()
        }

        /// 每一站在路線上的位置：依站序往前找，路線繞回同一條路時才不會對到另一趟
        private func locateStops(_ p: RouteMapView) {
            stopDistances = [:]
            guard let route = routeOverlay?.lanes.route else { return }
            let m = route.metersPerMapPoint
            var hint: Double? = 0
            for stop in p.stops {
                let hit = route.project(MKMapPoint(stop.location.coordinate), near: hint, slack: 30 / m)
                guard hit.distance * m <= 60 else { continue }
                stopDistances[stop.id] = hit.s
                hint = hit.s
            }
        }

        /// 站點在地圖上的位置（路線移到捷運線旁邊的路段，站點跟著移）
        private func displayCoordinate(of stop: BusStop) -> CLLocationCoordinate2D {
            guard let lanes = routeOverlay?.lanes, !lanes.isEmpty, let s = stopDistances[stop.id] else { return stop.location.coordinate }
            return MKMapPoint(stop.location.coordinate).moved(by: lanes.shift(at: s, target: laneTarget)).coordinate
        }

        /// 站點（主題色外圈＋白色內圈的圓點）；區間車沒停的站小一點、淺色外圈（和淺色路段一致）
        private func updateStops(_ p: RouteMapView, on map: MKMapView) {
            map.removeAnnotations(Array(stopAnnotations.values))
            map.removeAnnotations(Array(nameAnnotations.values))
            nameAnnotations = [:]
            stopAnnotations = [:]
            let served = p.shortTurn?.servedStopIDs
            for stop in p.stops where stopAnnotations[stop.id] == nil {
                let isServed = served?.contains(stop.id) ?? true
                let a = BusStopAnnotation(stop: stop, color: isServed ? p.accent : RouteMapView.lightColor(of: p.accent),
                                          dotSize: isServed ? RouteMapView.stopDotSize : RouteMapView.unservedDotSize)
                a.coordinate = displayCoordinate(of: stop)
                stopAnnotations[stop.id] = a
            }
            map.addAnnotations(Array(stopAnnotations.values))
        }

        /// 地圖停下來、換站、換預估時間時：站點（圓點或分鐘數方框）→ 公車站名 → 捷運編號牌 → 捷運站名，後放的避開先放的
        private func updateLabels(on map: MKMapView) {
            guard isLaidOut else { return }
            let stops = parent.stops.filter { stopAnnotations[$0.id] != nil }
            updateStopMarkers(stops, on: map)
            updateNames(stops, on: map)
        }

        /// 點選一站後，這一站與後面各站的圓點改成寫分鐘數的方框（樣式同捷運編號牌）；互相重疊的維持圓點
        private func updateStopMarkers(_ stops: [BusStop], on map: MKMapView) {
            let points = Dictionary(stops.map { ($0.id, map.convert(displayCoordinate(of: $0), toPointTo: map)) }, uniquingKeysWith: { a, _ in a })
            var badges: [String: (size: MetroBadgeSize, rect: CGRect)] = [:]
            var contents: [String: MetroBadgeContent] = [:]
            if let forecast = parent.forecast {
                let color = parent.accent.hexString
                let ordered = stops.filter { $0.id == forecast.originStopID } + stops.filter { $0.id != forecast.originStopID }
                let items = ordered.compactMap { stop -> (id: String, center: CGPoint, content: MetroBadgeContent)? in
                    guard let seconds = forecast.seconds[stop.id], let p = points[stop.id] else { return nil }
                    let content = MetroBadgeContent(cells: [.init(code: "", color: color)], isInterchange: false,
                                                    value: BusTripForecast.badgeValue(seconds: seconds),
                                                    isOrigin: stop.id == forecast.originStopID)
                    contents[stop.id] = content
                    return (stop.id, p, content)
                }
                badges = MetroBadgeController.place(items, size: .regular, avoiding: []).filter { $0.value.size != .mini }
            }
            stopRects = [:]
            for stop in stops {
                guard let a = stopAnnotations[stop.id], let p = points[stop.id] else { continue }
                let badge = badges[stop.id].flatMap { b in contents[stop.id].map { (content: $0, size: b.size) } }
                if a.badge?.content != badge?.content || a.badge?.size != badge?.size {
                    a.badge = badge
                    (map.view(for: a) as? BusStopAnnotationView)?.configure(a)
                }
                stopRects[stop.id] = badges[stop.id]?.rect
                    ?? CGRect(x: p.x - a.dotSize / 2, y: p.y - a.dotSize / 2, width: a.dotSize, height: a.dotSize)
            }
        }

        /// 站名：互相重疊的只留一個（起訖站優先，其餘依站序），放大後顯示更多。
        private func updateNames(_ stops: [BusStop], on map: MKMapView) {
            let bounds = map.bounds.insetBy(dx: -60, dy: -30)
            var ordered = stops.count > 2 ? [stops[0], stops[stops.count - 1]] + stops[1..<(stops.count - 1)] : stops
            // 點選的站、寫了分鐘數的站：站名優先
            if let forecast = parent.forecast {
                let badged = Set(stops.map(\.id).filter { stopAnnotations[$0]?.badge != nil })
                ordered = ordered.filter { $0.id == forecast.originStopID }
                    + ordered.filter { $0.id != forecast.originStopID && badged.contains($0.id) }
                    + ordered.filter { $0.id != forecast.originStopID && !badged.contains($0.id) }
            }
            let badgeRects = stops.compactMap { stop in stopAnnotations[stop.id]?.badge != nil ? stopRects[stop.id] : nil }
                .map { $0.insetBy(dx: 1, dy: 1) }
            var placed: [CGRect] = []
            var keep: [String: StopNameAnnotation] = [:]
            var added: [StopNameAnnotation] = []
            for stop in ordered where keep[stop.id] == nil {
                guard let marker = stopRects[stop.id], bounds.contains(CGPoint(x: marker.midX, y: marker.midY)) else { continue }
                let size = TransitNameAnnotationView.labelSize(stop.name)
                let rect = CGRect(x: marker.midX - size.width / 2, y: marker.maxY + 1, width: size.width, height: size.height)
                    .insetBy(dx: -3, dy: -1)
                if placed.contains(where: { $0.intersects(rect) }) || badgeRects.contains(where: { $0.intersects(rect) }) { continue }
                placed.append(rect)
                if let a = nameAnnotations[stop.id], a.markerHeight == marker.height {
                    keep[stop.id] = a
                } else {
                    let a = StopNameAnnotation(stop: stop, coordinate: displayCoordinate(of: stop), markerHeight: marker.height)
                    keep[stop.id] = a
                    added.append(a)
                }
            }
            let removed = nameAnnotations.values.filter { keep[$0.stop.id] !== $0 }
            if !removed.isEmpty { map.removeAnnotations(removed) }
            if !added.isEmpty { map.addAnnotations(added) }
            nameAnnotations = keep

            // 捷運編號牌、站名放在剩下的空位，避開公車站名與站點；放不下的編號牌縮成小長方形
            let taken = placed + stopRects.values.filter(bounds.intersects)
            let (marks, metroRects) = metroNames.updateBadges(on: map, marks: TransitStationMark.metro, size: .small, avoiding: taken)
            metroNames.update(on: map, marks: marks, satellite: false, avoiding: taken + metroRects)
        }

        // MARK: 公車

        private func updateBuses(_ pins: [RouteDetailViewModel.BusPin], on map: MKMapView) {
            let now = Date()
            movingPlates = motion?.update(pins, now: now) ?? []
            var keep: [String: BusPinMapAnnotation] = [:]
            var added: [BusPinMapAnnotation] = []
            for pin in pins {
                let moving = motion?.state(of: pin.plate, at: now)
                let coordinate = moving.map { displayCoordinate(at: $0.s, $0.point) } ?? pin.location.coordinate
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

        /// 公車在路線上的位置：路線移到捷運線旁邊的路段，公車跟著移
        private func displayCoordinate(at s: Double, _ point: MKMapPoint) -> CLLocationCoordinate2D {
            guard let lanes = routeOverlay?.lanes, !lanes.isEmpty else { return point.coordinate }
            return point.moved(by: lanes.shift(at: s, target: laneTarget)).coordinate
        }

        @objc private func step() {
            guard let map = mapView, let motion else { return }
            let now = Date()
            for plate in movingPlates {
                guard let a = busAnnotations[plate], let state = motion.state(of: plate, at: now) else { continue }
                a.coordinate = displayCoordinate(at: state.s, state.point)
                if let bearing = state.bearing { setBearing(bearing, of: a, on: map) }
            }
        }

        // MARK: 點選站點

        /// 地圖上手指位置附近（22pt 內）最近的站點
        private func stop(near point: CGPoint, on map: MKMapView) -> BusStop? {
            var best: (stop: BusStop, distance: CGFloat)?
            for s in parent.stops {
                let p = map.convert(displayCoordinate(of: s), toPointTo: map)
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
            // 縮放中：比例差太多才重畫，停下來後再換算成剛好的大小
            updateUnit(on: map, tolerance: 0.3)
        }

        func mapView(_ map: MKMapView, regionDidChangeAnimated animated: Bool) {
            updateUnit(on: map, tolerance: 0.01)
            updateLabels(on: map)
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
            if overlay is RouteLineOverlay {
                return RouteLineRenderer(overlay: overlay)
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
                (view as? TransitNameAnnotationView)?.configure(name: a.stop.name, dotSize: a.markerHeight, satellite: false)
                view.zPriority = MapMarkerLevel.busStopName
                return view
            case let a as BusStopAnnotation:
                let view = map.dequeueReusableAnnotationView(withIdentifier: BusStopAnnotationView.reuseID, for: a)
                (view as? BusStopAnnotationView)?.configure(a)
                return view
            case is MetroBadgeAnnotation:
                return MetroBadgeController.view(for: annotation, on: map)
            case let a as TransitNameAnnotation:
                let view = map.dequeueReusableAnnotationView(withIdentifier: TransitNameAnnotationView.reuseID, for: a)
                (view as? TransitNameAnnotationView)?.configure(a)
                view.zPriority = MapMarkerLevel.name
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
    /// 站名上方的圓點（或分鐘數方框）有多高
    let markerHeight: CGFloat
    @objc dynamic var coordinate: CLLocationCoordinate2D
    var title: String? { stop.name }

    init(stop: BusStop, coordinate: CLLocationCoordinate2D, markerHeight: CGFloat) {
        self.stop = stop
        self.coordinate = coordinate
        self.markerHeight = markerHeight
    }
}

/// 公車站點：白底圓點；點選一站後，這一站與後面各站改成寫分鐘數的方框
final class BusStopAnnotation: NSObject, MKAnnotation {
    let stop: BusStop
    let color: UIColor
    let dotSize: CGFloat
    var badge: (content: MetroBadgeContent, size: MetroBadgeSize)?
    @objc dynamic var coordinate: CLLocationCoordinate2D
    var title: String? { stop.name }

    init(stop: BusStop, color: UIColor, dotSize: CGFloat) {
        self.stop = stop
        self.color = color
        self.dotSize = dotSize
        coordinate = stop.location.coordinate
    }
}

final class BusStopAnnotationView: MKAnnotationView {
    static let reuseID = "busStop"
    private static var dots: [String: UIImage] = [:]

    override init(annotation: MKAnnotation?, reuseIdentifier: String?) {
        super.init(annotation: annotation, reuseIdentifier: reuseIdentifier)
        canShowCallout = false
        isEnabled = false
        // 點擊由地圖的手勢依螢幕距離判斷（handleTap）
        isUserInteractionEnabled = false
        displayPriority = .required
        // 站名由我們自己排開；交給地圖判斷的話，緊貼在下面的站名會被當成重疊而藏起來
        collisionMode = .none
    }

    required init?(coder: NSCoder) { fatalError("init(coder:) has not been implemented") }

    func configure(_ a: BusStopAnnotation) {
        if let badge = a.badge {
            image = MetroBadgeRenderer.image(badge.content, size: badge.size)
        } else {
            image = Self.dot(color: a.color, size: a.dotSize)
        }
        centerOffset = .zero
        zPriority = a.badge == nil ? MapMarkerLevel.busStop : MapMarkerLevel.busStopBadge
        accessibilityLabel = [a.stop.name, a.badge?.content.value.map { $0.top + $0.bottom }].compactMap { $0 }.joined(separator: " ")
    }

    private static func dot(color: UIColor, size: CGFloat) -> UIImage {
        let key = "\(color.hexString)-\(size)"
        if let image = dots[key] { return image }
        let image = UIGraphicsImageRenderer(size: CGSize(width: size, height: size)).image { _ in
            let rect = CGRect(x: 0, y: 0, width: size, height: size)
            color.setFill()
            UIBezierPath(ovalIn: rect).fill()
            UIColor.white.setFill()
            UIBezierPath(ovalIn: rect.insetBy(dx: 2.5, dy: 2.5)).fill()
        }
        dots[key] = image
        return image
    }
}

extension UIColor {
    /// 「#3BA57A」
    var hexString: String {
        var r: CGFloat = 0, g: CGFloat = 0, b: CGFloat = 0, a: CGFloat = 0
        getRed(&r, green: &g, blue: &b, alpha: &a)
        func byte(_ v: CGFloat) -> Int { Int((min(max(v, 0), 1) * 255).rounded()) }
        return String(format: "#%02X%02X%02X", byte(r), byte(g), byte(b))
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
        // 不理會安全區：這裡會留著螢幕頂端（瀏海、動態島）的安全區，把圖示往下推半個高度，看起來就偏離實際位置
        h.safeAreaRegions = []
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
