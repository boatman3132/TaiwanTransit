import SwiftUI
import MapKit

/// 要地圖移到哪裡：每次要求都是新的 id，同一個要求只執行一次
struct BikeCameraRequest: Equatable {
    let id = UUID()
    var region: MKCoordinateRegion
    var animated: Bool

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
    var tint: UIColor
    /// 「目前位置」標記讀取手機朝向
    var location: LocationManager
    /// 定位、指北針按鈕離地圖頂端多遠（放在標題列下方）
    var controlsTop: CGFloat = 118
    var onCameraChanging: (MKCoordinateRegion) -> Void
    var onCameraSettled: (MKCoordinateRegion) -> Void
    var onSelect: (BikeStation) -> Void
    var onTapBackground: () -> Void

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

        // 定位按鈕（圓形底）＋指北針（地圖轉動時才出現）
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

        let top = trackingBackground.topAnchor.constraint(equalTo: container.topAnchor, constant: controlsTop)
        NSLayoutConstraint.activate([
            map.topAnchor.constraint(equalTo: container.topAnchor),
            map.bottomAnchor.constraint(equalTo: container.bottomAnchor),
            map.leadingAnchor.constraint(equalTo: container.leadingAnchor),
            map.trailingAnchor.constraint(equalTo: container.trailingAnchor),
            top,
            trackingBackground.trailingAnchor.constraint(equalTo: container.trailingAnchor, constant: -14),
            trackingBackground.widthAnchor.constraint(equalToConstant: 46),
            trackingBackground.heightAnchor.constraint(equalToConstant: 46),
            tracking.centerXAnchor.constraint(equalTo: trackingBackground.contentView.centerXAnchor),
            tracking.centerYAnchor.constraint(equalTo: trackingBackground.contentView.centerYAnchor),
            compass.topAnchor.constraint(equalTo: trackingBackground.bottomAnchor, constant: 10),
            compass.centerXAnchor.constraint(equalTo: trackingBackground.centerXAnchor),
        ])

        let coordinator = context.coordinator
        coordinator.attach(map)
        coordinator.controlsTopConstraint = top
        coordinator.trackingButton = tracking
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
        weak var controlsTopConstraint: NSLayoutConstraint?
        weak var trackingButton: MKUserTrackingButton?
        /// 地圖旋轉角度（「目前位置」的朝向扇形要扣掉）
        let mapTracker = MapCameraTracker()

        private var mode: BikeMapMode?
        /// 捷運、臺鐵路線與車站圓點（大眾運輸／衛星模式才有）
        private var transitOverlays: [MKOverlay] = []
        private var bikeDots: [MKOverlay] = []
        private var bikeAnnotations: [String: BikeAnnotation] = [:]
        private var nameAnnotations: [String: TransitNameAnnotation] = [:]
        private var placeAnnotation: PlaceAnnotation?
        private var lastStations: [BikeStation]?
        private var lastCompact = false
        private var lastFocused: String?
        private var lastCameraID: UUID?
        /// 地圖還沒有大小時收到的移動要求（有大小之後才套用，不然算出來的範圍不對）
        private var pendingRegion: (region: MKCoordinateRegion, animated: Bool)? = (BikeMapView.defaultRegion, false)
        private var isLaidOut = false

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
            map.register(BikeMarkerAnnotationView.self, forAnnotationViewWithReuseIdentifier: BikeMarkerAnnotationView.reuseID)
            map.register(TransitNameAnnotationView.self, forAnnotationViewWithReuseIdentifier: TransitNameAnnotationView.reuseID)
            map.register(MKMarkerAnnotationView.self, forAnnotationViewWithReuseIdentifier: PlaceAnnotation.reuseID)
            // 小圓點模式：點到小圓點附近就打開那站；點地圖空白處關閉站點卡片
            let tap = UITapGestureRecognizer(target: self, action: #selector(handleTap(_:)))
            tap.delegate = self
            map.addGestureRecognizer(tap)
        }

        /// SwiftUI 每次重新計算畫面都會呼叫：只處理有變的部分
        func apply(_ p: BikeMapView) {
            guard let map = mapView else { return }
            controlsTopConstraint?.constant = p.controlsTop
            trackingButton?.tintColor = p.tint
            if mode != p.mode {
                mode = p.mode
                applyMode(p.mode, to: map)
            }
            if let request = p.cameraRequest, request.id != lastCameraID {
                lastCameraID = request.id
                if isLaidOut {
                    map.setRegion(request.region, animated: request.animated)
                } else {
                    pendingRegion = (request.region, false)
                }
            }
            if lastStations != p.stations || lastCompact != p.isCompact || lastFocused != p.focusedID {
                updateBikes(p, on: map)
            }
            if placeAnnotation?.place.id != p.searchedPlace?.id {
                if let old = placeAnnotation { map.removeAnnotation(old) }
                placeAnnotation = p.searchedPlace.map(PlaceAnnotation.init)
                if let new = placeAnnotation { map.addAnnotation(new) }
            }
        }

        // MARK: 底圖與大眾運輸圖層

        private func applyMode(_ mode: BikeMapMode, to map: MKMapView) {
            let configuration: MKMapConfiguration
            switch mode {
            case .transit:
                let c = MKStandardMapConfiguration(elevationStyle: .flat, emphasisStyle: .muted)
                c.pointOfInterestFilter = .excludingAll
                configuration = c
            case .standard:
                let c = MKStandardMapConfiguration()
                c.pointOfInterestFilter = .excludingAll
                configuration = c
            case .satellite:
                let c = MKHybridMapConfiguration()
                c.pointOfInterestFilter = .excludingAll
                configuration = c
            }
            map.preferredConfiguration = configuration

            map.removeOverlays(transitOverlays)
            transitOverlays = []
            map.removeAnnotations(Array(nameAnnotations.values))
            nameAnnotations = [:]
            guard mode.showsRailLines else { return }
            // 插在最下面：YouBike 小圓點永遠畫在路線、車站圓點上面
            transitOverlays = TransitMapLayers.lines + TransitMapLayers.stationDots
            for (i, overlay) in transitOverlays.enumerated() {
                map.insertOverlay(overlay, at: i, level: .aboveRoads)
            }
            updateNames(on: map)
        }

        /// 站名：畫面範圍內離中心最近的 250 站，互相重疊的只留一個；擋到 YouBike 站點時地圖會先藏起來
        private func updateNames(on map: MKMapView) {
            guard isLaidOut, mode?.showsRailLines == true else { return }
            let region = map.region
            let candidates = TransitStationMark.visible(around: GeoPoint(region.center),
                                                        radius: BikeModel.visibleRadius(of: region))
                .filter(\.showsName)
            // 站名互相重疊時只留一個：轉乘站、主要車站優先，其次離畫面中心近的
            let ordered = candidates.filter { $0.size >= 13 } + candidates.filter { $0.size < 13 }
            var placed: [CGRect] = []
            var marks: [TransitStationMark] = []
            for m in ordered {
                let p = map.convert(m.point.coordinate, toPointTo: map)
                let size = TransitNameAnnotationView.labelSize(m.name)
                let rect = CGRect(x: p.x - size.width / 2, y: p.y + m.size / 2 + 1, width: size.width, height: size.height)
                    .insetBy(dx: -2, dy: -1)
                if placed.contains(where: { $0.intersects(rect) }) { continue }
                placed.append(rect)
                marks.append(m)
            }
            let satellite = mode == .satellite
            var keep: [String: TransitNameAnnotation] = [:]
            var added: [TransitNameAnnotation] = []
            for m in marks {
                if let a = nameAnnotations[m.id] {
                    keep[m.id] = a
                } else {
                    let a = TransitNameAnnotation(mark: m, satellite: satellite)
                    keep[m.id] = a
                    added.append(a)
                }
            }
            let removed = nameAnnotations.values.filter { keep[$0.mark.id] == nil }
            if !removed.isEmpty { map.removeAnnotations(removed) }
            if !added.isEmpty { map.addAnnotations(added) }
            nameAnnotations = keep
        }

        // MARK: YouBike 站點

        private func updateBikes(_ p: BikeMapView, on map: MKMapView) {
            lastStations = p.stations
            lastCompact = p.isCompact
            lastFocused = p.focusedID

            // 標數量的站點（小圓點模式只有點開的那站）
            let markers = p.isCompact ? p.stations.filter { $0.id == p.focusedID } : p.stations
            var keep: [String: BikeAnnotation] = [:]
            var added: [BikeAnnotation] = []
            for s in markers {
                let focused = s.id == p.focusedID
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
            let old = bikeDots
            if p.isCompact {
                var layers = DotLayers()
                let dotStations = p.stations.filter { $0.id != p.focusedID }
                for s in dotStations { layers.add(s.location, color: .white, width: 10) }
                for s in dotStations { layers.add(s.location, color: BikeColors.dot(for: s), width: 7) }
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

        @objc private func handleTap(_ gesture: UITapGestureRecognizer) {
            guard gesture.state == .ended, let map = mapView else { return }
            if parent.isCompact, let s = nearestDot(to: gesture.location(in: map), on: map) {
                parent.onSelect(s)
            } else {
                parent.onTapBackground()
            }
        }

        // MARK: UIGestureRecognizerDelegate

        func gestureRecognizer(_ g: UIGestureRecognizer, shouldRecognizeSimultaneouslyWith other: UIGestureRecognizer) -> Bool {
            true
        }

        /// 點到標數量的站點時交給站點自己處理
        func gestureRecognizer(_ g: UIGestureRecognizer, shouldReceive touch: UITouch) -> Bool {
            var view = touch.view
            while let v = view {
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
            case let a as PlaceAnnotation:
                let view = map.dequeueReusableAnnotationView(withIdentifier: PlaceAnnotation.reuseID, for: a)
                if let marker = view as? MKMarkerAnnotationView {
                    marker.markerTintColor = .systemRed
                    marker.glyphImage = UIImage(systemName: "mappin")
                    marker.displayPriority = .required
                    marker.titleVisibility = .visible
                    marker.accessibilityLabel = a.place.name
                }
                return view
            default:
                return nil
            }
        }

        func mapView(_ map: MKMapView, didSelect view: MKAnnotationView) {
            guard let a = view.annotation as? BikeAnnotation else { return }
            parent.onSelect(a.station)
            // 取消選取，同一站可以再點一次
            map.deselectAnnotation(a, animated: false)
        }
    }
}

/// 第一次有大小時通知（地圖還沒排版前的範圍不準）
final class SizedMapView: MKMapView {
    var onFirstLayout: (() -> Void)?

    override func layoutSubviews() {
        super.layoutSubviews()
        guard bounds.width > 0, bounds.height > 0, let callback = onFirstLayout else { return }
        onFirstLayout = nil
        callback()
    }
}

// MARK: - 大眾運輸圖層（App 內建路網，只建立一次）

enum TransitMapLayers {
    /// 捷運、臺鐵路線：同顏色、同粗細的線段合成一個圖層
    static let lines: [MKOverlay] = {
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
        for line in TRANetwork.shared?.lines ?? [] {
            for segment in line.segments {
                add(segment, colorKey: "tra-" + line.color, color: UIColor(Color(hex: line.color)).withAlphaComponent(0.85),
                    width: line.main ? 3.5 : 2.5)
            }
        }
        for system in MetroNetwork.loadBundled()?.systems ?? [] {
            for line in system.lines {
                for segment in line.segments {
                    add(segment, colorKey: "metro-" + line.color, color: UIColor(Color(lineColor: line.color)).withAlphaComponent(0.85),
                        width: 4)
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
    }()

    /// 車站圓點（外框色＋白色內圈）：同顏色、同大小的點合成一個圖層；外圈全部畫完再畫內圈
    static let stationDots: [MKOverlay] = {
        var layers = DotLayers()
        for m in TransitStationMark.all { layers.add(m.point, color: UIColor(m.ring), width: m.size) }
        for m in TransitStationMark.all { layers.add(m.point, color: .white, width: m.size - m.ringWidth * 2) }
        return layers.overlays
    }()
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
    var coordinate: CLLocationCoordinate2D { mark.point.coordinate }

    init(mark: TransitStationMark, satellite: Bool) {
        self.mark = mark
        self.satellite = satellite
    }

    var title: String? { mark.name }
}

final class PlaceAnnotation: NSObject, MKAnnotation {
    static let reuseID = "place"
    let place: PlaceResult
    var coordinate: CLLocationCoordinate2D { place.location.coordinate }
    var title: String? { place.name }

    init(_ place: PlaceResult) {
        self.place = place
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

/// 捷運、臺鐵站名（畫在車站圓點下方，白色外框；擋到其他標示時地圖會先藏起來）。
final class TransitNameAnnotationView: MKAnnotationView {
    static let reuseID = "transitName"
    private let halo = UILabel()
    private let label = UILabel()
    static let font = UIFont.systemFont(ofSize: 12, weight: .semibold)

    override init(annotation: MKAnnotation?, reuseIdentifier: String?) {
        super.init(annotation: annotation, reuseIdentifier: reuseIdentifier)
        canShowCallout = false
        isEnabled = false
        isUserInteractionEnabled = false
        displayPriority = .defaultLow
        collisionMode = .rectangle
        zPriority = .min
        addSubview(halo)
        addSubview(label)
    }

    required init?(coder: NSCoder) { fatalError("init(coder:) has not been implemented") }

    func configure(_ a: TransitNameAnnotation) {
        configure(name: a.mark.name, dotSize: a.mark.size, satellite: a.satellite)
    }

    /// 站名放在大小 `dotSize` 的圓點正下方（路線動態頁的公車站名也用這個）
    func configure(name: String, dotSize: CGFloat, satellite: Bool) {
        let textColor: UIColor = satellite ? .white : .label
        let haloColor: UIColor = satellite ? .black : .systemBackground
        label.attributedText = NSAttributedString(string: name, attributes: [.font: Self.font, .foregroundColor: textColor])
        halo.attributedText = NSAttributedString(string: name, attributes: [
            .font: Self.font, .foregroundColor: haloColor, .strokeColor: haloColor, .strokeWidth: 24,
        ])
        let size = Self.labelSize(name)
        frame.size = size
        label.frame = CGRect(origin: .zero, size: size)
        halo.frame = label.frame
        label.textAlignment = .center
        halo.textAlignment = .center
        // 站名放在圓點正下方
        centerOffset = CGPoint(x: 0, y: dotSize / 2 + 1 + size.height / 2)
        accessibilityLabel = name
    }

    private static var sizes: [String: CGSize] = [:]

    /// 站名標示的大小（排除互相重疊的站名用）
    static func labelSize(_ name: String) -> CGSize {
        if let size = sizes[name] { return size }
        let text = (name as NSString).size(withAttributes: [.font: font])
        let size = CGSize(width: ceil(text.width) + 4, height: ceil(text.height))
        sizes[name] = size
        return size
    }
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
