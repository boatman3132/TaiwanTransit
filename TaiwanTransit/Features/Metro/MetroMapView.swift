import SwiftUI
import MapKit

/// 車站上方的時間／票價標籤（陣列順序＝優先順序：出發站、轉乘站與端點站、再依站數由近到遠）
struct MetroMapBubble: Equatable {
    let dotID: String
    let text: String
    let isOrigin: Bool
}

/// 捷運頁的地圖（UIKit `MKMapView`，畫法同 YouBike 地圖）。
///
/// 路線、車站圓點都是圖層（`StyledMultiPolyline` / `DotLayers`），站名是 UIKit 標註，所以站名永遠畫在所有圓點上面，
/// 字體、與圓點的距離、縮小時還顯示哪些站名都跟 YouBike 地圖一樣（見 `StationNameStyle`、`StationNameLayout`）。
/// 點選的車站放大顯示、時間／票價標籤也是標註，蓋在站名上面（擋到的站名地圖會先藏起來）。
struct MetroMapView: UIViewRepresentable {
    var system: MetroSystem
    /// 點選的車站名（同名的圓點都放大）
    var selectedName: String?
    var bubbles: [MetroMapBubble]
    var cameraRequest: BikeCameraRequest?
    var searchedPlace: PlaceResult?
    var tint: UIColor
    var location: LocationManager
    var onCameraSettled: (MKCoordinateRegion) -> Void
    var onSelect: (MetroStation) -> Void
    var onTapBackground: () -> Void

    func makeCoordinator() -> Coordinator { Coordinator(parent: self) }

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
        container.addSubview(map)

        // 定位按鈕（圓形底）＋指北針（地圖轉動時才出現），同 YouBike 地圖
        let trackingBackground = UIVisualEffectView(effect: UIBlurEffect(style: .systemThickMaterial))
        trackingBackground.translatesAutoresizingMaskIntoConstraints = false
        trackingBackground.layer.cornerRadius = 23
        trackingBackground.clipsToBounds = true
        let tracking = MKUserTrackingButton(mapView: map)
        tracking.translatesAutoresizingMaskIntoConstraints = false
        tracking.tintColor = tint
        trackingBackground.contentView.addSubview(tracking)
        let compass = MKCompassButton(mapView: map)
        compass.translatesAutoresizingMaskIntoConstraints = false
        compass.compassVisibility = .adaptive
        container.addSubview(trackingBackground)
        container.addSubview(compass)

        NSLayoutConstraint.activate([
            map.topAnchor.constraint(equalTo: container.topAnchor),
            map.bottomAnchor.constraint(equalTo: container.bottomAnchor),
            map.leadingAnchor.constraint(equalTo: container.leadingAnchor),
            map.trailingAnchor.constraint(equalTo: container.trailingAnchor),
            trackingBackground.topAnchor.constraint(equalTo: container.topAnchor, constant: 118), // 與 YouBike 相同：放在浮動搜尋列下方
            trackingBackground.trailingAnchor.constraint(equalTo: container.trailingAnchor, constant: -14),
            trackingBackground.widthAnchor.constraint(equalToConstant: 46),
            trackingBackground.heightAnchor.constraint(equalToConstant: 46),
            tracking.centerXAnchor.constraint(equalTo: trackingBackground.contentView.centerXAnchor),
            tracking.centerYAnchor.constraint(equalTo: trackingBackground.contentView.centerYAnchor),
            compass.topAnchor.constraint(equalTo: trackingBackground.bottomAnchor, constant: 10),
            compass.centerXAnchor.constraint(equalTo: trackingBackground.centerXAnchor),
        ])

        context.coordinator.attach(map)
        context.coordinator.trackingButton = tracking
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
        var parent: MetroMapView
        weak var mapView: MKMapView?
        weak var trackingButton: MKUserTrackingButton?
        let mapTracker = MapCameraTracker()

        private var systemID: String?
        private var layout: MetroMapLayout?
        private var overlays: [MKOverlay] = []
        private var names: [String: MetroNameAnnotation] = [:]
        private var selectedAnnotations: [MetroSelectedAnnotation] = []
        private var lastSelected: String?
        private var bubbleAnnotations: [String: MetroBubbleAnnotation] = [:]
        private var lastBubbles: [MetroMapBubble] = []
        private var lastCameraID: UUID?
        private var pendingRegion: (region: MKCoordinateRegion, animated: Bool)?
        private var isLaidOut = false
        private var lastTouch: Date?
        private var immediateTap: UITapGestureRecognizer?
        private var delayedTap: UITapGestureRecognizer?
        /// 放大到車站時的出口標示（換路網時重建）
        private var exits: StationExitLayer?
        private var placeAnnotation: PlaceAnnotation?

        init(parent: MetroMapView) {
            self.parent = parent
        }

        func attach(_ map: SizedMapView) {
            mapView = map
            map.delegate = self
            map.register(TransitNameAnnotationView.self, forAnnotationViewWithReuseIdentifier: TransitNameAnnotationView.reuseID)
            map.register(MetroSelectedDotView.self, forAnnotationViewWithReuseIdentifier: MetroSelectedDotView.reuseID)
            map.register(MetroBubbleAnnotationView.self, forAnnotationViewWithReuseIdentifier: MetroBubbleAnnotationView.reuseID)
            StationExitLayer.register(on: map)
            PlaceAnnotation.register(on: map)
            map.onFirstLayout = { [weak self, weak map] in
                guard let self, let map else { return }
                self.isLaidOut = true
                if let pending = self.pendingRegion {
                    self.pendingRegion = nil
                    map.setRegion(pending.region, animated: false)
                }
                DispatchQueue.main.async { [weak self, weak map] in
                    guard let self, let map else { return }
                    self.parent.onCameraSettled(map.region)
                    self.updateLabels(on: map)
                }
            }
            // 點到車站：放開手指就處理；點空白處：確定不是雙擊放大才處理（同 YouBike 地圖）
            let immediate = UITapGestureRecognizer(target: self, action: #selector(handleTap(_:)))
            immediate.delegate = self
            map.addGestureRecognizer(immediate)
            immediateTap = immediate
            let doubleTap = UITapGestureRecognizer()
            doubleTap.numberOfTapsRequired = 2
            doubleTap.delegate = self
            map.addGestureRecognizer(doubleTap)
            let delayed = UITapGestureRecognizer(target: self, action: #selector(handleTap(_:)))
            delayed.delegate = self
            delayed.require(toFail: doubleTap)
            map.addGestureRecognizer(delayed)
            delayedTap = delayed
        }

        func apply(_ p: MetroMapView) {
            guard let map = mapView else { return }
            trackingButton?.tintColor = p.tint
            if systemID != p.system.id {
                systemID = p.system.id
                applySystem(p.system, to: map)
            }
            if let request = p.cameraRequest, request.id != lastCameraID {
                lastCameraID = request.id
                if isLaidOut {
                    map.setRegion(request.region, animated: request.animated)
                } else {
                    pendingRegion = (request.region, false)
                }
            }
            PlaceAnnotation.sync(&placeAnnotation, to: p.searchedPlace, on: map)
            var labelsChanged = false
            if lastSelected != p.selectedName {
                lastSelected = p.selectedName
                updateSelection(on: map)
                labelsChanged = true
            }
            if lastBubbles != p.bubbles {
                lastBubbles = p.bubbles
                labelsChanged = true
            }
            if labelsChanged { updateLabels(on: map) }
        }

        // MARK: 路網

        private func applySystem(_ system: MetroSystem, to map: MKMapView) {
            map.removeOverlays(overlays)
            map.removeAnnotations(Array(names.values) + selectedAnnotations + Array(bubbleAnnotations.values))
            exits?.reset(on: map)
            names = [:]
            selectedAnnotations = []
            bubbleAnnotations = [:]
            lastSelected = nil
            lastBubbles = []
            let layout = MetroMapLayout.cached(for: system, singleInterchangeDot: true)
            self.layout = layout
            // 有站體資料的車站點（點 ID → 資料的鍵）：合併的路網要對到原本的路網 ID，台北捷運、機捷的「台北車站」各有站體
            let exitDots = MetroMapLayout.cached(for: system).dots
            let pointsByID = Dictionary(uniqueKeysWithValues: layout.dots.map { ($0.id, $0.point) })
            let stations = StationExitLayer.stations(from: exitDots, key: {
                StationExitData.metroKey(stationIDs: $0.stationIDs, name: $0.name, system: system.id)
            }, nameID: { $0.id }, name: { MetroMapLayout.displayName(stationID: $0.id, name: $0.name) }, point: { pointsByID[$0.id] ?? $0.point })
            let exits = StationExitLayer(stations: stations, stationDots: [], showsStationBody: false,
                                         showsUndergroundMalls: system.id == "TRTC")
            self.exits = exits
            overlays = Self.overlays(for: system, layout: layout)
            map.addOverlays(overlays, level: .aboveRoads)
            updateLabels(on: map)
        }

        /// 路線（同色同粗合成一層）→ 轉乘通道（黑框白芯）→ 車站圓點（外框色＋白色內圈）。
        private static func overlays(for system: MetroSystem, layout: MetroMapLayout) -> [MKOverlay] {
            var result: [MKOverlay] = []
            var groups: [String: [MKPolyline]] = [:]
            var order: [String] = []
            for line in system.lines {
                for (color, segments) in line.styledPaths {
                    for segment in segments where segment.count >= 2 {
                        if groups[color] == nil { order.append(color) }
                        let coords = segment.map(\.coordinate)
                        groups[color, default: []].append(MKPolyline(coordinates: coords, count: coords.count))
                    }
                }
            }
            for color in order {
                let overlay = StyledMultiPolyline(groups[color] ?? [])
                overlay.strokeColor = UIColor(Color(lineColor: color))
                overlay.lineWidth = MetroMapStyle.lineWidth
                result.append(overlay)
            }
            let links = layout.links.map { link in
                let coords = link.points.map(\.coordinate)
                return MKPolyline(coordinates: coords, count: coords.count)
            }
            if !links.isEmpty {
                let outer = StyledMultiPolyline(links)
                outer.strokeColor = UIColor.black.withAlphaComponent(0.7)
                outer.lineWidth = 7
                let inner = StyledMultiPolyline(links)
                inner.strokeColor = .white
                inner.lineWidth = 3
                result += [outer, inner]
            }
            func dotLayers(_ dots: [MetroMapLayout.Dot]) -> [MKOverlay] {
                var layers = DotLayers()
                for dot in dots { layers.add(dot.point, color: MetroMapStyle.ring(of: dot), width: MetroMapStyle.size(of: dot)) }
                for dot in dots {
                    layers.add(dot.point, color: .white, width: MetroMapStyle.size(of: dot) - MetroMapStyle.ringWidth(of: dot) * 2)
                }
                return layers.overlays
            }
            return result + dotLayers(layout.dots)
        }

        // MARK: 標註

        /// 地圖停下來、換路網、換出發站時：先放時間／票價標籤，站名再避開標籤與點選的車站
        private func updateLabels(on map: MKMapView) {
            guard isLaidOut, let layout else { return }
            let exitRects = exits?.update(on: map) ?? []
            let bubbles = updateBubbles(on: map)
            let dotRects = exits?.isShown == true ? layout.dots.compactMap { dot -> CGRect? in
                let point = map.convert(dot.point.coordinate, toPointTo: map)
                guard map.bounds.contains(point) else { return nil }
                let size = nameDotSize(dot)
                return CGRect(x: point.x - size / 2, y: point.y - size / 2, width: size, height: size)
            } : []
            let fixed = exits?.placeNames(on: map, avoiding: exitRects + bubbles + dotRects)
                .filter { id, _ in layout.dots.contains { $0.id == id } } ?? [:]
            updateNames(on: map, layout: layout, fixed: fixed, avoiding: bubbles + exitRects + fixed.values.map(\.rect))
        }

        /// 站名：規則同 YouBike 地圖（`StationNameLayout`）；同名車站只標第一個點
        /// `fixed`：顯示出口的車站，站名一定顯示、位置已經決定好（見 `StationExitLayer.placeNames`）
        private func updateNames(on map: MKMapView, layout: MetroMapLayout,
                                 fixed: [String: (offset: CGPoint, rect: CGRect)], avoiding obstacles: [CGRect]) {
            let dots = layout.dots.filter(\.isPrimary)
            let byID = Dictionary(layout.dots.map { ($0.id, $0) }, uniquingKeysWith: { a, _ in a })
            let candidates = dots.filter { fixed[$0.id] == nil }.map { dot in
                StationNameLayout.Candidate(id: dot.id, name: dot.name, point: dot.point, dotSize: nameDotSize(dot),
                                            isKey: MetroMapStyle.isInterchange(dot) || dot.name == lastSelected)
            }
            let shown = StationNameLayout.place(candidates, in: map.region, avoiding: obstacles) {
                map.convert($0.coordinate, toPointTo: map)
            }
            var keep: [String: MetroNameAnnotation] = [:]
            var added: [MetroNameAnnotation] = []
            for (id, f) in fixed {
                guard let dot = byID[id] else { continue }
                if let a = names[id], a.fixedOffset != nil {
                    if a.fixedOffset != f.offset {
                        a.fixedOffset = f.offset
                        if let view = map.view(for: a) as? TransitNameAnnotationView { Self.configure(view, a) }
                    }
                    keep[id] = a
                } else {
                    let a = MetroNameAnnotation(dot: dot, dotSize: 0)
                    a.fixedOffset = f.offset
                    keep[id] = a
                    added.append(a)
                }
            }
            for c in shown {
                if let a = names[c.id], a.dotSize == c.dotSize, a.fixedOffset == nil {
                    keep[c.id] = a
                } else if let dot = byID[c.id] {
                    let a = MetroNameAnnotation(dot: dot, dotSize: c.dotSize)
                    keep[c.id] = a
                    added.append(a)
                }
            }
            let removed = names.values.filter { keep[$0.dot.id] !== $0 }
            if !removed.isEmpty { map.removeAnnotations(removed) }
            if !added.isEmpty { map.addAnnotations(added) }
            names = keep
        }

        /// 站名下方的圓點大小（點選的車站圓點放大，站名跟著往下）
        private func nameDotSize(_ dot: MetroMapLayout.Dot) -> CGFloat {
            MetroMapStyle.size(of: dot) * (dot.name == lastSelected ? MetroMapStyle.selectedScale : 1)
        }

        private func updateSelection(on map: MKMapView) {
            if !selectedAnnotations.isEmpty { map.removeAnnotations(selectedAnnotations) }
            selectedAnnotations = []
            guard let name = lastSelected, let layout else { return }
            selectedAnnotations = layout.dots.filter { $0.name == name }.map(MetroSelectedAnnotation.init)
            map.addAnnotations(selectedAnnotations)
        }

        /// 時間／票價標籤：依優先順序放，跟已放好的重疊就不放；回傳放好的範圍
        private func updateBubbles(on map: MKMapView) -> [CGRect] {
            guard let layout else { return [] }
            let byID = Dictionary(layout.dots.map { ($0.id, $0) }, uniquingKeysWith: { a, _ in a })
            var placed: [CGRect] = []
            var keep: [String: MetroBubbleAnnotation] = [:]
            var added: [MetroBubbleAnnotation] = []
            var changed: [MetroBubbleAnnotation] = []
            for bubble in lastBubbles {
                guard let dot = byID[bubble.dotID] else { continue }
                let p = map.convert(dot.point.coordinate, toPointTo: map)
                let size = MetroBubbleAnnotationView.size(of: bubble.text)
                let bottom = p.y - MetroMapStyle.size(of: dot) / 2 - 2
                let rect = CGRect(x: p.x - size.width / 2, y: bottom - size.height, width: size.width, height: size.height)
                    .insetBy(dx: -2, dy: -1)
                guard map.bounds.insetBy(dx: -40, dy: -40).intersects(rect),
                      !placed.contains(where: { $0.intersects(rect) }) else { continue }
                placed.append(rect)
                if let a = bubbleAnnotations[bubble.dotID] {
                    if a.bubble != bubble {
                        a.bubble = bubble
                        changed.append(a)
                    }
                    keep[bubble.dotID] = a
                } else {
                    let a = MetroBubbleAnnotation(bubble: bubble, dot: dot)
                    keep[bubble.dotID] = a
                    added.append(a)
                }
            }
            let removed = bubbleAnnotations.values.filter { keep[$0.bubble.dotID] == nil }
            if !removed.isEmpty { map.removeAnnotations(removed) }
            if !added.isEmpty { map.addAnnotations(added) }
            for a in changed { (map.view(for: a) as? MetroBubbleAnnotationView)?.configure(a, accent: parent.tint) }
            bubbleAnnotations = keep
            return placed
        }

        // MARK: 點擊

        /// 圓點畫在圖層裡、本身點不到：用點擊位置找螢幕上 22pt 內最近的車站
        private func nearestStation(to point: CGPoint, on map: MKMapView) -> MetroStation? {
            guard let layout else { return nil }
            var best: (id: String, distance: CGFloat)?
            for dot in layout.dots {
                let p = map.convert(dot.point.coordinate, toPointTo: map)
                let d = hypot(p.x - point.x, p.y - point.y)
                if d <= 22, d < (best?.distance ?? .infinity) { best = (dot.id, d) }
            }
            return best.flatMap { parent.system.station($0.id) }
        }

        @objc private func handleTap(_ gesture: UITapGestureRecognizer) {
            guard gesture.state == .ended, let map = mapView else { return }
            if let station = nearestStation(to: gesture.location(in: map), on: map) {
                parent.onSelect(station)
            } else {
                parent.onTapBackground()
            }
        }

        /// 點到車站 → 馬上處理；點空白處 → 等雙擊判斷完
        func gestureRecognizerShouldBegin(_ g: UIGestureRecognizer) -> Bool {
            guard g === immediateTap || g === delayedTap, let map = mapView else { return true }
            let onStation = nearestStation(to: g.location(in: map), on: map) != nil
            return g === immediateTap ? onStation : !onStation
        }

        func gestureRecognizer(_ g: UIGestureRecognizer, shouldRecognizeSimultaneouslyWith other: UIGestureRecognizer) -> Bool {
            true
        }

        /// 點到「目前位置」等其他標註時交給地圖處理
        func gestureRecognizer(_ g: UIGestureRecognizer, shouldReceive touch: UITouch) -> Bool {
            lastTouch = Date()
            var view = touch.view
            while let v = view {
                if v is MKUserLocationView || v is UserHeadingAnnotationView { return false }
                view = v.superview
            }
            return true
        }

        // MARK: MKMapViewDelegate

        func mapViewDidChangeVisibleRegion(_ map: MKMapView) {
            mapTracker.update(heading: map.camera.heading)
        }

        func mapView(_ map: MKMapView, regionDidChangeAnimated animated: Bool) {
            guard isLaidOut else { return }
            parent.onCameraSettled(map.region)
            updateLabels(on: map)
        }

        func mapView(_ map: MKMapView, rendererFor overlay: MKOverlay) -> MKOverlayRenderer {
            if let line = overlay as? StyledMultiPolyline {
                let r = MKMultiPolylineRenderer(multiPolyline: line)
                r.strokeColor = line.strokeColor
                r.lineWidth = line.lineWidth
                r.lineCap = .round
                r.lineJoin = .round
                r.alpha = exits?.alpha(for: overlay) ?? 1
                return r
            }
            if let r = exits?.renderer(for: overlay) { return r }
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
            case let a as MetroNameAnnotation:
                let view = map.dequeueReusableAnnotationView(withIdentifier: TransitNameAnnotationView.reuseID, for: a)
                if let view = view as? TransitNameAnnotationView { Self.configure(view, a) }
                return view
            case let a as MetroSelectedAnnotation:
                let view = map.dequeueReusableAnnotationView(withIdentifier: MetroSelectedDotView.reuseID, for: a)
                (view as? MetroSelectedDotView)?.configure(a.dot)
                return view
            case let a as MetroBubbleAnnotation:
                let view = map.dequeueReusableAnnotationView(withIdentifier: MetroBubbleAnnotationView.reuseID, for: a)
                (view as? MetroBubbleAnnotationView)?.configure(a, accent: parent.tint)
                return view
            case let a as StationExitAnnotation:
                return exits?.view(for: a, on: map)
            case let a as PlaceAnnotation:
                return a.view(on: map)
            default:
                return nil
            }
        }

        /// 一般站名放圓點下方、可被其他標註擠掉；畫出站體的車站站名放在算好的位置、一定顯示
        static func configure(_ view: TransitNameAnnotationView, _ a: MetroNameAnnotation) {
            view.configure(name: a.dot.name, dotSize: a.dotSize, satellite: false)
            if let offset = a.fixedOffset {
                view.centerOffset = offset
                view.displayPriority = .required
            } else {
                view.displayPriority = .defaultLow
            }
        }

        func mapView(_ map: MKMapView, didSelect view: MKAnnotationView) {
            guard let annotation = view.annotation, !(annotation is MKUserLocation) else { return }
            map.deselectAnnotation(annotation, animated: false)
        }
    }
}

/// 捷運車站圓點的樣式（同 YouBike 地圖的捷運站）：一般站路線色外框；轉乘站黑框、較大
enum MetroMapStyle {
    static let lineWidth: CGFloat = 4.5
    static func isInterchange(_ dot: MetroMapLayout.Dot) -> Bool { dot.isInterchange || dot.lineColors.count > 1 }
    static func size(of dot: MetroMapLayout.Dot) -> CGFloat { isInterchange(dot) ? 15 : 11 }
    static func ringWidth(of dot: MetroMapLayout.Dot) -> CGFloat { isInterchange(dot) ? 3 : 2.5 }
    static func ring(of dot: MetroMapLayout.Dot) -> UIColor {
        isInterchange(dot) ? UIColor.black.withAlphaComponent(0.75) : UIColor(Color(lineColor: dot.lineColors.first ?? "gray"))
    }
    /// 點選的車站放大的倍數
    static let selectedScale: CGFloat = 1.6
}

// MARK: - 標註

final class MetroNameAnnotation: NSObject, MKAnnotation {
    let dot: MetroMapLayout.Dot
    let dotSize: CGFloat
    /// 畫出站體時：站名中心相對車站點的位移（一定顯示）；nil 時照一般站名放圓點下方
    var fixedOffset: CGPoint?
    var coordinate: CLLocationCoordinate2D { dot.point.coordinate }
    var title: String? { dot.name }

    init(dot: MetroMapLayout.Dot, dotSize: CGFloat) {
        self.dot = dot
        self.dotSize = dotSize
    }
}

final class MetroSelectedAnnotation: NSObject, MKAnnotation {
    let dot: MetroMapLayout.Dot
    var coordinate: CLLocationCoordinate2D { dot.point.coordinate }
    var title: String? { dot.name }

    init(dot: MetroMapLayout.Dot) {
        self.dot = dot
    }
}

final class MetroBubbleAnnotation: NSObject, MKAnnotation {
    var bubble: MetroMapBubble
    let dot: MetroMapLayout.Dot
    var coordinate: CLLocationCoordinate2D { dot.point.coordinate }

    init(bubble: MetroMapBubble, dot: MetroMapLayout.Dot) {
        self.bubble = bubble
        self.dot = dot
    }
}

/// 點選的車站：放大的圓點（蓋在圖層的圓點上）
final class MetroSelectedDotView: MKAnnotationView {
    static let reuseID = "metroSelected"
    private let ring = CAShapeLayer()

    override init(annotation: MKAnnotation?, reuseIdentifier: String?) {
        super.init(annotation: annotation, reuseIdentifier: reuseIdentifier)
        canShowCallout = false
        isUserInteractionEnabled = false
        displayPriority = .required
        collisionMode = .circle
        zPriority = .defaultSelected
        ring.fillColor = UIColor.white.cgColor
        layer.addSublayer(ring)
    }

    required init?(coder: NSCoder) { fatalError("init(coder:) has not been implemented") }

    func configure(_ dot: MetroMapLayout.Dot) {
        let size = MetroMapStyle.size(of: dot) * MetroMapStyle.selectedScale
        let width = MetroMapStyle.ringWidth(of: dot) * MetroMapStyle.selectedScale
        frame.size = CGSize(width: size, height: size)
        centerOffset = .zero
        let inset = width / 2
        ring.frame = bounds
        ring.path = UIBezierPath(ovalIn: bounds.insetBy(dx: inset, dy: inset)).cgPath
        ring.lineWidth = width
        ring.strokeColor = MetroMapStyle.ring(of: dot).cgColor
        accessibilityLabel = dot.name
    }
}

/// 車站上方的時間／票價標籤（出發站用主題色，其他深灰）
final class MetroBubbleAnnotationView: MKAnnotationView {
    static let reuseID = "metroBubble"
    private let label = UILabel()
    static let font: UIFont = {
        let base = UIFont.monospacedDigitSystemFont(ofSize: 10, weight: .bold)
        guard let rounded = base.fontDescriptor.withDesign(.rounded) else { return base }
        return UIFont(descriptor: rounded, size: 10)
    }()

    override init(annotation: MKAnnotation?, reuseIdentifier: String?) {
        super.init(annotation: annotation, reuseIdentifier: reuseIdentifier)
        canShowCallout = false
        isUserInteractionEnabled = false
        displayPriority = .required
        collisionMode = .rectangle
        zPriority = .max
        label.font = Self.font
        label.textColor = .white
        label.textAlignment = .center
        label.layer.masksToBounds = true
        addSubview(label)
    }

    required init?(coder: NSCoder) { fatalError("init(coder:) has not been implemented") }

    static func size(of text: String) -> CGSize {
        let t = (text as NSString).size(withAttributes: [.font: font])
        return CGSize(width: ceil(t.width) + 10, height: ceil(t.height) + 4)
    }

    func configure(_ a: MetroBubbleAnnotation, accent: UIColor) {
        let size = Self.size(of: a.bubble.text)
        frame.size = size
        label.frame = bounds
        label.text = a.bubble.text
        label.layer.cornerRadius = size.height / 2
        label.backgroundColor = a.bubble.isOrigin ? accent : UIColor.black.withAlphaComponent(0.72)
        // 標籤下緣在圓點上緣再往上 2pt
        centerOffset = CGPoint(x: 0, y: -(MetroMapStyle.size(of: a.dot) / 2 + 2 + size.height / 2))
        accessibilityLabel = "\(a.dot.name) \(a.bubble.text)"
    }
}
