import SwiftUI
import MapKit

/// 大眾運輸地圖（首頁左上選單進入）：高鐵、臺鐵、阿里山林業鐵路，以及台北、桃園機捷、台中、高雄捷運路網合在同一張地圖。
/// 路線、車站圓點、站名的樣式與 YouBike 地圖相同（站名規則見 `StationNameLayout`）。
/// 上方是地點搜尋列（同 YouBike 地圖）：選了結果就移過去，並插上紅色大頭針。
struct TransitMapView: View {
    @Environment(\.theme) private var theme
    @Environment(\.dismiss) private var dismiss
    @Environment(LocationManager.self) private var location

    @State private var cameraRequest: BikeCameraRequest?
    /// 已經設定過地圖位置：之後回到這頁維持使用者自己移動的位置
    @State private var didPositionCamera = false
    /// 搜尋到的地點（地圖上插紅色標記）
    @State private var searchedPlace: PlaceResult?
    /// 地圖目前的中心（搜尋時優先找這附近）
    @State private var center: GeoPoint?

    var body: some View {
        MapSearchHeader(near: center ?? location.effectiveLocation,
                        onSelect: jump(to:),
                        onClear: { searchedPlace = nil }) {
            CircleIconButton(systemName: "chevron.left") { dismiss() }
                .accessibilityLabel("返回")
        } trailing: {
            EmptyView()
        } content: {
            TransitNetworkMapView(cameraRequest: cameraRequest, searchedPlace: searchedPlace,
                                  tint: UIColor(theme.accent), location: location,
                                  onCameraSettled: { center = GeoPoint($0.center) })
                .ignoresSafeArea()
                .accessibilityIdentifier("transitMap.map")
        }
        .toolbar(.hidden, for: .navigationBar)
        .onAppear {
            guard !didPositionCamera else { return }
            didPositionCamera = true
            // 使用者在臺灣：拉近到附近；否則顯示全臺路網
            if let user = location.location, TransitNetworkMapView.taiwanRegion.contains(user) {
                cameraRequest = BikeCameraRequest(region: MKCoordinateRegion(center: user.coordinate, latitudinalMeters: 9_000,
                                                                             longitudinalMeters: 9_000),
                                                  animated: false)
            } else {
                cameraRequest = BikeCameraRequest(region: TransitNetworkMapView.taiwanRegion, animated: false)
            }
        }
    }

    /// 選了搜尋結果：地圖移到那附近（約 1 公里，看得到車站出口），插上標記
    private func jump(to place: PlaceResult) {
        searchedPlace = place
        cameraRequest = BikeCameraRequest(region: MKCoordinateRegion(center: place.location.coordinate,
                                                                     latitudinalMeters: 1_000, longitudinalMeters: 1_000),
                                          animated: true)
    }
}

private extension MKCoordinateRegion {
    func contains(_ p: GeoPoint) -> Bool {
        abs(p.lat - center.latitude) <= span.latitudeDelta / 2 && abs(p.lon - center.longitude) <= span.longitudeDelta / 2
    }
}

/// 大眾運輸地圖本體（UIKit `MKMapView`，畫法同 YouBike 地圖：同色同粗的線段、圓點合成少數圖層，站名用 UIKit 標註）
struct TransitNetworkMapView: UIViewRepresentable {
    var cameraRequest: BikeCameraRequest?
    var searchedPlace: PlaceResult?
    var tint: UIColor
    var location: LocationManager
    var onCameraSettled: (MKCoordinateRegion) -> Void = { _ in }

    /// 全臺範圍（也是地圖可以移動的範圍）
    static let taiwanRegion = MKCoordinateRegion(center: CLLocationCoordinate2D(latitude: 23.70, longitude: 120.95),
                                                 span: MKCoordinateSpan(latitudeDelta: 3.4, longitudeDelta: 2.2))

    func makeCoordinator() -> Coordinator { Coordinator(parent: self) }

    func makeUIView(context: Context) -> UIView {
        let container = UIView()
        let map = SizedMapView(frame: .zero)
        map.translatesAutoresizingMaskIntoConstraints = false
        map.showsUserLocation = true
        map.showsCompass = false
        map.showsScale = true
        map.isPitchEnabled = false
        let configuration = MKStandardMapConfiguration(elevationStyle: .flat, emphasisStyle: .muted)
        configuration.pointOfInterestFilter = .excludingAll
        map.preferredConfiguration = configuration
        map.cameraBoundary = MKMapView.CameraBoundary(coordinateRegion: Self.taiwanRegion)
        map.cameraZoomRange = MKMapView.CameraZoomRange(minCenterCoordinateDistance: 400, maxCenterCoordinateDistance: 1_400_000)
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

    @MainActor
    final class Coordinator: NSObject, MKMapViewDelegate {
        var parent: TransitNetworkMapView
        weak var mapView: MKMapView?
        weak var trackingButton: MKUserTrackingButton?
        let mapTracker = MapCameraTracker()
        private let names = TransitNameController()
        private var lastCameraID: UUID?
        private var pendingRegion: (region: MKCoordinateRegion, animated: Bool)?
        private var isLaidOut = false
        private var placeAnnotation: PlaceAnnotation?

        /// 臺鐵、捷運、阿里山林鐵、高鐵車站（站名候選）
        private static let marks = TransitStationMark.all + TransitStationMark.alishan + TransitStationMark.hsr
        /// 放大到車站時顯示出口
        private let exits = StationExitLayer(marks: Coordinator.marks)

        init(parent: TransitNetworkMapView) {
            self.parent = parent
        }

        func attach(_ map: SizedMapView) {
            mapView = map
            map.delegate = self
            map.register(TransitNameAnnotationView.self, forAnnotationViewWithReuseIdentifier: TransitNameAnnotationView.reuseID)
            StationExitLayer.register(on: map)
            PlaceAnnotation.register(on: map)
            // 路線在下、車站圓點在上：捷運路線 → 臺鐵、阿里山林鐵、高鐵（鐵道樣式）→ 所有車站圓點
            let overlays = TransitMapLayers.metroLines + TransitMapLayers.railways + TransitMapLayers.allStationDots
            for (i, overlay) in overlays.enumerated() {
                map.insertOverlay(overlay, at: i, level: .aboveRoads)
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
            trackingButton?.tintColor = p.tint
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
            let fixed = exits.placeNames(on: map, avoiding: exitRects, stationMarks: Self.marks)
            names.update(on: map, marks: Self.marks, satellite: false,
                         fixed: fixed.mapValues(\.offset), avoiding: exitRects + fixed.values.map(\.rect))
        }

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
