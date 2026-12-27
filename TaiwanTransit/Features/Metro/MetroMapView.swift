import SwiftUI
import MapKit

/// 選了出發站時，車站編號牌改寫的時間／票價
struct MetroStationValue: Equatable {
    let value: MetroBadgeContent.Value
    let isOrigin: Bool
}

/// 捷運頁的地圖（UIKit `MKMapView`，畫法同 YouBike 地圖）。
///
/// 路線是圖層（`StyledMultiPolyline`），車站是帶圓角的編號牌（`MetroBadgeController`，寫 R10、BL12…；縮小到放不下時全部改成圓點），站名是 UIKit 標註，
/// 字體跟 YouBike 地圖一樣（見 `StationNameStyle`、`StationNameLayout`）；縮小時依進出站人數留下車站（見 `StationTier`）。
/// 選了出發站後，編號牌的框裡改寫到各站的時間或票價；出發站的牌子塗滿路線色。
struct MetroMapView: UIViewRepresentable {
    /// 全部路網（臺北・機捷、臺中、高雄）畫在同一張地圖上
    var systems: [MetroSystem]
    /// 點選的車站 ID（站名優先顯示）
    var selectedID: String?
    /// 車站點 ID → 框裡的時間／票價；沒選出發站時是空的（框裡寫站碼）
    var values: [String: MetroStationValue]
    var cameraRequest: BikeCameraRequest?
    var searchedPlace: PlaceResult?
    /// 顯示行駛中的列車（右上角的按鈕開關）
    var showsTrains = true
    /// 有北捷 API 的帳號密碼（列車位置用即時資料，沒有時依時刻表）
    var trtcConfigured: Bool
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
        // 指北針在右上角兩個按鈕下方
        context.coordinator.controls?.setTopObstruction(MetroView.topButtonsHeight)

        context.coordinator.attach(map)
        return container
    }

    func updateUIView(_ view: UIView, context: Context) {
        context.coordinator.parent = self
        context.coordinator.apply(self)
    }

    static func dismantleUIView(_ view: UIView, coordinator: Coordinator) {
        coordinator.trains?.stop()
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

        private var systemIDs: [String] = []
        private var layout: MetroMapLayout?
        private var overlays: [MKOverlay] = []
        /// 轉乘通道（黑框白芯）圖層；縮小到只留部分車站時一起隱藏
        private var linkOverlays: [StyledMultiPolyline] = []
        private var hidesLinks = false
        private var names: [String: MetroNameAnnotation] = [:]
        private var lastSelected: String?
        /// 車站編號牌：位置、站碼（依優先順序：轉乘站、端點站、其他站）
        private var badgeItems: [MetroBadgeController.Item] = []
        private let badges = MetroBadgeController()
        /// 目前畫在地圖上的車站點、其中不管縮多小都要留著的
        private var visibleDots: Set<String> = []
        private var pinnedDots: Set<String> = []
        private var lastValues: [String: MetroStationValue] = [:]
        private var lastCameraID: UUID?
        private var pendingRegion: (region: MKCoordinateRegion, animated: Bool)?
        private var isLaidOut = false
        private var immediateTap: UITapGestureRecognizer?
        private var delayedTap: UITapGestureRecognizer?
        /// 放大到車站時的出口標示
        private var exits: StationExitLayer?
        /// 行駛中的列車
        fileprivate var trains: MetroTrainLayer?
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
            MetroTrainLayer.register(on: map)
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
            let ids = p.systems.map(\.id)
            if systemIDs != ids {
                systemIDs = ids
                applySystems(p.systems, to: map)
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
            trains?.setEnabled(p.showsTrains, on: map)
            if let trains, trains.trtcConfigured != p.trtcConfigured {
                // 剛設定或清除帳號密碼：列車換成另一種資料來源
                trains.stop()
                self.trains = trainLayer(for: p.systems)
                if isLaidOut { self.trains?.update(on: map) }
            }
            var labelsChanged = false
            if lastSelected != p.selectedID {
                lastSelected = p.selectedID
                labelsChanged = true
            }
            if lastValues != p.values {
                lastValues = p.values
                labelsChanged = true
            }
            if labelsChanged { updateLabels(on: map) }
        }

        // MARK: 路網

        private func applySystems(_ systems: [MetroSystem], to map: MKMapView) {
            map.removeOverlays(overlays)
            map.removeAnnotations(Array(names.values))
            badges.removeAll(from: map)
            exits?.reset(on: map)
            trains?.stop()
            trains = trainLayer(for: systems)
            names = [:]
            lastSelected = nil
            lastValues = [:]
            // 各路網分開排版（不同城市有同名的車站，例如臺北、臺中的「市政府」），再放在一起
            let layouts = systems.map { ($0, MetroMapLayout.cached(for: $0, singleInterchangeDot: true)) }
            guard var layout = layouts.first?.1 else { return }
            for (_, other) in layouts.dropFirst() { layout.dots += other.dots }
            self.layout = layout
            badgeItems = layouts.flatMap { Self.badgeItems(for: $0.0, layout: $0.1) }
            // 有站體資料的車站點（點 ID → 資料的鍵）：合併的路網要對到原本的路網 ID，台北捷運、機捷的「台北車站」各有站體
            let exitDots = systems.flatMap { system in MetroMapLayout.cached(for: system).dots.map { (dot: $0, system: system.id) } }
            let pointsByID = Dictionary(uniqueKeysWithValues: layout.dots.map { ($0.id, $0.point) })
            let stations = StationExitLayer.stations(from: exitDots, key: {
                StationExitData.metroKey(stationIDs: $0.dot.stationIDs, name: $0.dot.name, system: $0.system)
            }, nameID: { $0.dot.id }, name: { MetroMapLayout.displayName(stationID: $0.dot.id, name: $0.dot.name) },
               point: { pointsByID[$0.dot.id] ?? $0.dot.point })
            let exits = StationExitLayer(stations: stations, stationDots: [], showsStationBody: false,
                                         showsUndergroundMalls: systems.contains { $0.id == "TRTC" })
            self.exits = exits
            linkOverlays = layouts.flatMap { Self.linkOverlays($0.1) }
            overlays = Self.lineOverlays(for: systems) + linkOverlays
            map.addOverlays(overlays, level: .aboveRoads)
            updateLabels(on: map)
        }

        private func trainLayer(for systems: [MetroSystem]) -> MetroTrainLayer {
            MetroTrainLayer(systems: systems, isEnabled: parent.showsTrains, trtcConfigured: parent.trtcConfigured)
        }

        private static func badgeItems(for system: MetroSystem, layout: MetroMapLayout) -> [MetroBadgeController.Item] {
            let terminals = Set(system.lines.flatMap(\.branches).flatMap { [$0.first, $0.last].compactMap { $0 } })
            func rank(_ dot: MetroMapLayout.Dot) -> Int {
                if dot.isInterchange { return 0 }
                return dot.stationIDs.contains(where: terminals.contains) ? 1 : 2
            }
            return [0, 1, 2].flatMap { r in layout.dots.filter { rank($0) == r } }.map {
                MetroBadgeController.Item(id: $0.id, name: $0.name, point: $0.point,
                                          content: MetroBadgeContent(dot: $0, system: system), system: system.id,
                                          tier: MetroRidership.shared.tier(of: $0), priority: MetroRidership.shared.priority(of: $0))
            }
        }

        /// 路線（同色同粗合成一層），上面再疊轉乘通道（`linkOverlays`）。車站另外用編號牌標註（見 `updateBadges`）。
        private static func lineOverlays(for systems: [MetroSystem]) -> [MKOverlay] {
            var result: [MKOverlay] = []
            var groups: [String: [MKPolyline]] = [:]
            var order: [String] = []
            for line in systems.flatMap(\.lines) {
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
            return result
        }

        /// 轉乘通道：黑框白芯
        private static func linkOverlays(_ layout: MetroMapLayout) -> [StyledMultiPolyline] {
            let links = layout.links.map { link in
                let coords = link.points.map(\.coordinate)
                return MKPolyline(coordinates: coords, count: coords.count)
            }
            guard !links.isEmpty else { return [] }
            let outer = StyledMultiPolyline(links)
            outer.strokeColor = UIColor.black.withAlphaComponent(0.7)
            outer.lineWidth = 7
            let inner = StyledMultiPolyline(links)
            inner.strokeColor = .white
            inner.lineWidth = 3
            return [outer, inner]
        }

        private func alpha(for overlay: MKOverlay) -> CGFloat {
            let hidden = hidesLinks && linkOverlays.contains { $0 === overlay }
            return hidden ? 0 : (exits?.alpha(for: overlay) ?? 1)
        }

        // MARK: 標註

        /// 地圖停下來、換出發站時：先放車站編號牌，站名再避開編號牌與出口
        private func updateLabels(on map: MKMapView) {
            guard isLaidOut, let layout else { return }
            trains?.update(on: map)
            let exitRects = exits?.update(on: map) ?? []
            let detail = StationTierLimits.metro.detail(atMetersPerPoint: StationExitLayer.metersPerPoint(on: map))
            let thinned = updateVisibleDots(on: map, layout: layout, detail: detail)
            let badgeRects = updateBadges(on: map, detail: detail).map { $0.insetBy(dx: 1, dy: 1) }
            if let thinned {
                updateNames(on: map, layout: layout, offsets: thinned.mapValues(\.offset))
                return
            }
            var fixed = exits?.placeNames(on: map, avoiding: exitRects + badgeRects)
                .filter { id, _ in layout.dots.contains { $0.id == id } } ?? [:]
            let moved = StationNameLayout.placeAround(layout.dots.filter { $0.isPrimary && fixed[$0.id] == nil }
                                                          .map { nameCandidate($0, dotSize: nameDotSize($0)) },
                                                      in: map.region, bounds: map.bounds,
                                                      avoiding: badgeRects + exitRects + fixed.values.map(\.rect),
                                                      badge: { badges.rects[$0.id]?.size ?? CGSize(width: $0.dotSize, height: $0.dotSize) },
                                                      shift: { badges.offset(of: $0.id) },
                                                      project: { map.convert($0.coordinate, toPointTo: map) })
            for name in moved { fixed[name.candidate.id] = (name.offset, name.rect) }
            updateNames(on: map, layout: layout, offsets: fixed.mapValues(\.offset))
        }

        /// 點選的車站標站名的點（轉乘站另一條線的點也算）：同一個路網裡同名的第一個點
        private var selectedDotID: String? {
            guard let id = lastSelected, let system = parent.systems.first(where: { $0.station(id) != nil }) else { return nil }
            let own = MetroMapLayout.cached(for: system, singleInterchangeDot: true).dots
            guard let dot = own.first(where: { $0.stationIDs.contains(id) }) else { return nil }
            return own.first { $0.name == dot.name && $0.isPrimary }?.id
        }

        private func nameCandidate(_ dot: MetroMapLayout.Dot, dotSize: CGFloat) -> StationNameLayout.Candidate {
            StationNameLayout.Candidate(id: dot.id, name: dot.name, point: dot.point, dotSize: dotSize, isKey: true,
                                        priority: pinnedDots.contains(dot.id) ? 10 : MetroRidership.shared.priority(of: dot))
        }

        /// 決定這個縮放程度留下哪些車站（見 `StationTier`）；點選的車站、出發站一直留著。
        /// 縮小後依進出站人數一站一站放，圓點（或時間的框）和站名有一個放不下就整站不畫；回傳站名的位置。
        /// 全部車站都顯示時回傳 nil（站名之後再避開編號牌、出口排）
        private func updateVisibleDots(on map: MKMapView, layout: MetroMapLayout, detail: StationDetail)
            -> [String: (offset: CGPoint, rect: CGRect)]? {
            pinnedDots = Set(layout.dots.filter { $0.isPrimary && lastValues[$0.id]?.isOrigin == true }.map(\.id))
            if let selectedDotID { pinnedDots.insert(selectedDotID) }
            guard detail != .all else {
                visibleDots = Set(layout.dots.map(\.id))
                return nil
            }
            let box = MetroBadgeContent(cells: [], isInterchange: false, value: .init(top: "", bottom: ""))
            func badgeSize(_ dot: MetroMapLayout.Dot) -> CGSize {
                if lastValues[dot.id] != nil { return MetroBadgeRenderer.size(of: box, .small) }
                return MetroBadgeRenderer.size(of: MetroBadgeContent(cells: [], isInterchange: dot.isInterchange), .dot)
            }
            let dots = layout.dots.filter { pinnedDots.contains($0.id) || detail.shows(MetroRidership.shared.tier(of: $0)) }
            let sizes = Dictionary(dots.map { ($0.id, badgeSize($0)) }, uniquingKeysWith: { a, _ in a })
            let placed = StationNameLayout.placeAround(dots.map { nameCandidate($0, dotSize: sizes[$0.id]?.height ?? 0) },
                                                       in: map.region, bounds: .infinite, avoiding: [],
                                                       badge: { sizes[$0.id] ?? .zero }, claimsBadge: { _ in true },
                                                       project: { map.convert($0.coordinate, toPointTo: map) })
            visibleDots = Set(placed.map(\.candidate.id))
            return Dictionary(placed.map { ($0.candidate.id, ($0.offset, $0.rect)) }, uniquingKeysWith: { a, _ in a })
        }

        /// 車站編號牌：沒選出發站時寫站碼（整個路網都放得下才寫，否則全部是圓點）；選了就改寫時間／票價，
        /// 出發站最優先，其次是進出站人數多的
        private func updateBadges(on map: MKMapView, detail: StationDetail) -> [CGRect] {
            var items = badgeItems.filter { visibleDots.contains($0.id) }
            if !lastValues.isEmpty {
                for i in items.indices {
                    guard let v = lastValues[items[i].id] else { continue }
                    items[i].content.value = v.value
                    items[i].content.isOrigin = v.isOrigin
                }
                items = items.filter(\.content.isOrigin) + items.filter { !$0.content.isOrigin }.sorted { $0.priority > $1.priority }
            }
            // 時間／票價：縮小到整個市區時用小一號的框，才放得下比較多站
            let rects = badges.updateAllOrDots(on: map, items: items, showsCodes: detail == .all,
                                               valueSize: detail == .all ? .regular : .small)
            hidesLinks = detail != .all
            for link in linkOverlays { map.renderer(for: link)?.alpha = alpha(for: link) }
            return Array(rects.values)
        }

        /// 更新站名標註：`offsets` 是要顯示的站名（站名中心相對車站點的位移），只增減有變的
        private func updateNames(on map: MKMapView, layout: MetroMapLayout, offsets: [String: CGPoint]) {
            let byID = Dictionary(layout.dots.map { ($0.id, $0) }, uniquingKeysWith: { a, _ in a })
            var keep: [String: MetroNameAnnotation] = [:]
            var added: [MetroNameAnnotation] = []
            for (id, offset) in offsets {
                guard let dot = byID[id] else { continue }
                if let a = names[id] {
                    if a.offset != offset {
                        a.offset = offset
                        if let view = map.view(for: a) as? TransitNameAnnotationView { Self.configure(view, a) }
                    }
                    keep[id] = a
                } else {
                    let a = MetroNameAnnotation(dot: dot, offset: offset)
                    keep[id] = a
                    added.append(a)
                }
            }
            let removed = names.values.filter { keep[$0.dot.id] !== $0 }
            if !removed.isEmpty { map.removeAnnotations(removed) }
            if !added.isEmpty { map.addAnnotations(added) }
            names = keep
        }

        /// 站名上方的編號牌多高（沒顯示編號牌的車站，站名直接貼著路線）
        private func nameDotSize(_ dot: MetroMapLayout.Dot) -> CGFloat {
            badges.rects[dot.id]?.height ?? MetroMapStyle.lineWidth
        }

        // MARK: 點擊

        /// 用點擊位置找車站：點在編號牌上，或離車站中心 22pt 內最近的
        private func nearestStation(to point: CGPoint, on map: MKMapView) -> MetroStation? {
            guard let layout else { return nil }
            var best: (id: String, distance: CGFloat)?
            // 縮小時收起來的車站不能點
            for dot in layout.dots where visibleDots.contains(dot.id) {
                var p = map.convert(dot.point.coordinate, toPointTo: map)
                let shift = badges.offset(of: dot.id)
                p = CGPoint(x: p.x + shift.x, y: p.y + shift.y)
                let d = hypot(p.x - point.x, p.y - point.y)
                let onBadge = badges.rects[dot.id]
                    .map { CGRect(x: p.x - $0.width / 2, y: p.y - $0.height / 2, width: $0.width, height: $0.height).contains(point) } ?? false
                if d <= 22 || onBadge, d < (best?.distance ?? .infinity) { best = (dot.id, d) }
            }
            return best.flatMap { b in parent.systems.lazy.compactMap { $0.station(b.id) }.first }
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
                r.alpha = alpha(for: overlay)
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
            case let a as MetroTrainAnnotation:
                return a.view(on: map)
            case let a as PlaceAnnotation:
                return a.view(on: map)
            default:
                return nil
            }
        }

        /// 站名放在排好的位置、一定顯示
        static func configure(_ view: TransitNameAnnotationView, _ a: MetroNameAnnotation) {
            view.configure(name: a.dot.name, dotSize: 0, satellite: false)
            view.centerOffset = a.offset
            view.displayPriority = .required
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
    /// 站名中心相對車站點的位移
    var offset: CGPoint
    var coordinate: CLLocationCoordinate2D { dot.point.coordinate }
    var title: String? { dot.name }

    init(dot: MetroMapLayout.Dot, offset: CGPoint) {
        self.dot = dot
        self.offset = offset
    }
}
