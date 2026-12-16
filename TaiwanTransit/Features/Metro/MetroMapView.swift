import SwiftUI
import MapKit

/// 選了出發站時，車站編號牌改寫的時間／票價
struct MetroStationValue: Equatable {
    let value: MetroBadgeContent.Value
    let isOrigin: Bool
}

/// 捷運頁的地圖（UIKit `MKMapView`，畫法同 YouBike 地圖）。
///
/// 路線是圖層（`StyledMultiPolyline`），車站是帶圓角的編號牌（`MetroBadgeController`，寫 R10、BL12…），站名是 UIKit 標註，
/// 字體、縮小時還顯示哪些站名都跟 YouBike 地圖一樣（見 `StationNameStyle`、`StationNameLayout`）。
/// 選了出發站後，編號牌的框裡改寫到各站的時間或票價；出發站的牌子塗滿路線色。
struct MetroMapView: UIViewRepresentable {
    var system: MetroSystem
    /// 點選的車站名（站名優先顯示）
    var selectedName: String?
    /// 車站點 ID → 框裡的時間／票價；沒選出發站時是空的（框裡寫站碼）
    var values: [String: MetroStationValue]
    var cameraRequest: BikeCameraRequest?
    var searchedPlace: PlaceResult?
    var tint: UIColor
    var location: LocationManager
    /// 下方浮動卡片佔掉的高度（定位鈕移到卡片上方）
    var cardHeight: CGFloat = 0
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

        NSLayoutConstraint.activate([
            map.topAnchor.constraint(equalTo: container.topAnchor),
            map.bottomAnchor.constraint(equalTo: container.bottomAnchor),
            map.leadingAnchor.constraint(equalTo: container.leadingAnchor),
            map.trailingAnchor.constraint(equalTo: container.trailingAnchor),
        ])
        context.coordinator.controls = MapCornerControls(map: map, in: container, tint: tint, extendsUnderTabBar: false)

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

    // MARK: - Coordinator

    @MainActor
    final class Coordinator: NSObject, MKMapViewDelegate, UIGestureRecognizerDelegate {
        var parent: MetroMapView
        weak var mapView: MKMapView?
        /// 定位鈕（右下角）、指北針
        var controls: MapCornerControls?
        let mapTracker = MapCameraTracker()

        private var systemID: String?
        private var layout: MetroMapLayout?
        private var overlays: [MKOverlay] = []
        private var names: [String: MetroNameAnnotation] = [:]
        private var lastSelected: String?
        /// 車站編號牌：位置、站碼（依優先順序：轉乘站、端點站、其他站）
        private var badgeItems: [MetroBadgeController.Item] = []
        private let badges = MetroBadgeController()
        private var lastValues: [String: MetroStationValue] = [:]
        private var lastCameraID: UUID?
        private var pendingRegion: (region: MKCoordinateRegion, animated: Bool)?
        private var isLaidOut = false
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
            MetroBadgeController.register(on: map)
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
            controls?.tint = p.tint
            controls?.setBottomObstruction(p.cardHeight)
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
                labelsChanged = true
            }
            if lastValues != p.values {
                lastValues = p.values
                labelsChanged = true
            }
            if labelsChanged { updateLabels(on: map) }
        }

        // MARK: 路網

        private func applySystem(_ system: MetroSystem, to map: MKMapView) {
            map.removeOverlays(overlays)
            map.removeAnnotations(Array(names.values))
            badges.removeAll(from: map)
            exits?.reset(on: map)
            names = [:]
            lastSelected = nil
            lastValues = [:]
            let layout = MetroMapLayout.cached(for: system, singleInterchangeDot: true)
            self.layout = layout
            badgeItems = Self.badgeItems(for: system, layout: layout)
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

        private static func badgeItems(for system: MetroSystem, layout: MetroMapLayout) -> [MetroBadgeController.Item] {
            let terminals = Set(system.lines.flatMap(\.branches).flatMap { [$0.first, $0.last].compactMap { $0 } })
            func rank(_ dot: MetroMapLayout.Dot) -> Int {
                if dot.isInterchange { return 0 }
                return dot.stationIDs.contains(where: terminals.contains) ? 1 : 2
            }
            return [0, 1, 2].flatMap { r in layout.dots.filter { rank($0) == r } }.map {
                MetroBadgeController.Item(id: $0.id, name: $0.name, point: $0.point,
                                          content: MetroBadgeContent(dot: $0, system: system))
            }
        }

        /// 路線（同色同粗合成一層）→ 轉乘通道（黑框白芯）。車站另外用編號牌標註（見 `updateBadges`）。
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
            return result
        }

        // MARK: 標註

        /// 地圖停下來、換路網、換出發站時：先放車站編號牌，站名再避開編號牌與出口
        private func updateLabels(on map: MKMapView) {
            guard isLaidOut, let layout else { return }
            let exitRects = exits?.update(on: map) ?? []
            let badgeRects = updateBadges(on: map).map { $0.insetBy(dx: 1, dy: 1) }
            let fixed = exits?.placeNames(on: map, avoiding: exitRects + badgeRects)
                .filter { id, _ in layout.dots.contains { $0.id == id } } ?? [:]
            updateNames(on: map, layout: layout, fixed: fixed, avoiding: badgeRects + exitRects + fixed.values.map(\.rect))
        }

        /// 車站編號牌：沒選出發站時寫站碼；選了就改寫時間／票價，出發站最優先
        private func updateBadges(on map: MKMapView) -> [CGRect] {
            var items = badgeItems
            if !lastValues.isEmpty {
                for i in items.indices {
                    guard let v = lastValues[items[i].id] else { continue }
                    items[i].content.value = v.value
                    items[i].content.isOrigin = v.isOrigin
                }
                items = items.filter(\.content.isOrigin) + items.filter { !$0.content.isOrigin }
            }
            // 縮小到整個市區時用小一號的牌子，才放得下比較多站
            let size: MetroBadgeSize = StationExitLayer.metersPerPoint(on: map) > 28 ? .small : .regular
            return Array(badges.update(on: map, items: items, size: size).values)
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
            func place(_ list: [StationNameLayout.Candidate], avoiding taken: [CGRect]) -> [StationNameLayout.Candidate] {
                StationNameLayout.place(list, in: map.region, avoiding: taken) { map.convert($0.coordinate, toPointTo: map) }
            }
            func rect(_ c: StationNameLayout.Candidate) -> CGRect {
                StationNameStyle.rect(name: c.name, dotSize: c.dotSize, at: map.convert(c.point.coordinate, toPointTo: map))
            }
            // 轉乘站、點選的車站先排：下方被旁邊的編號牌擋住時，改放四周找得到空位的地方
            let keys = candidates.filter(\.isKey)
            var shown = place(keys, avoiding: obstacles)
            var fixed = fixed
            var taken = obstacles + shown.map(rect)
            let shownIDs = Set(shown.map(\.id))
            for c in keys where !shownIDs.contains(c.id) {
                let p = map.convert(c.point.coordinate, toPointTo: map)
                guard map.bounds.contains(p) else { continue }
                let label = StationNameStyle.labelSize(c.name)
                let badge = badges.rects[c.id]?.size ?? CGSize(width: c.dotSize, height: c.dotSize)
                for offset in MetroMapStyle.nameOffsets(label: label, badge: badge) {
                    let rect = CGRect(x: p.x + offset.x - label.width / 2, y: p.y + offset.y - label.height / 2,
                                      width: label.width, height: label.height)
                    if taken.contains(where: { $0.intersects(rect) }) { continue }
                    taken.append(rect)
                    fixed[c.id] = (offset, rect)
                    break
                }
            }
            // 其他車站放在剩下的空位
            shown += place(candidates.filter { !$0.isKey }, avoiding: taken)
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

        /// 站名上方的編號牌多高（沒顯示編號牌的車站當成小長方形）
        private func nameDotSize(_ dot: MetroMapLayout.Dot) -> CGFloat {
            badges.rects[dot.id]?.height ?? MetroMapStyle.size(of: dot)
        }

        // MARK: 點擊

        /// 用點擊位置找車站：點在編號牌上，或離車站中心 22pt 內最近的
        private func nearestStation(to point: CGPoint, on map: MKMapView) -> MetroStation? {
            guard let layout else { return nil }
            var best: (id: String, distance: CGFloat)?
            for dot in layout.dots {
                let p = map.convert(dot.point.coordinate, toPointTo: map)
                let d = hypot(p.x - point.x, p.y - point.y)
                let onBadge = badges.rects[dot.id]
                    .map { CGRect(x: p.x - $0.width / 2, y: p.y - $0.height / 2, width: $0.width, height: $0.height).contains(point) } ?? false
                if d <= 22 || onBadge, d < (best?.distance ?? .infinity) { best = (dot.id, d) }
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
            case is MetroBadgeAnnotation:
                return MetroBadgeController.view(for: annotation, on: map)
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

/// 捷運路線與車站的基本樣式（車站編號牌見 `MetroBadgeRenderer`）
enum MetroMapStyle {
    static let lineWidth: CGFloat = 4.5
    /// 站名除了編號牌正下方之外還能放哪裡（站名中心相對車站點的位移，依序嘗試）：
    /// 上、右、左，接著是下方／上方往旁邊錯開、左右往上下錯開
    static func nameOffsets(label: CGSize, badge: CGSize) -> [CGPoint] {
        let v = (badge.height + label.height) / 2 + 1, h = (badge.width + label.width) / 2 + 2
        let straight = [CGPoint(x: 0, y: -v), CGPoint(x: h, y: 0), CGPoint(x: -h, y: 0)]
        let shifted = [0.25, 0.5, 0.75].flatMap { k in
            [(k, v), (-k, v), (k, -v), (-k, -v)].map { CGPoint(x: h * $0.0, y: $0.1) }
        }
        let aside = [0.25, 0.5].flatMap { k in
            [(h, k), (h, -k), (-h, k), (-h, -k)].map { CGPoint(x: $0.0, y: badge.height * $0.1) }
        }
        return straight + shifted + aside
    }

    static func isInterchange(_ dot: MetroMapLayout.Dot) -> Bool { dot.isInterchange || dot.lineColors.count > 1 }
    static func size(of dot: MetroMapLayout.Dot) -> CGFloat { isInterchange(dot) ? 15 : 11 }
    static func ringWidth(of dot: MetroMapLayout.Dot) -> CGFloat { isInterchange(dot) ? 3 : 2.5 }
    static func ring(of dot: MetroMapLayout.Dot) -> UIColor {
        isInterchange(dot) ? UIColor.black.withAlphaComponent(0.75) : UIColor(Color(lineColor: dot.lineColors.first ?? "gray"))
    }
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
