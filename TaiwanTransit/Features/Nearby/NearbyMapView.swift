import SwiftUI
import MapKit

@MainActor
@Observable
final class NearbyMapModel {
    var stations: [NearbyStation] = []
    var isLoading = false
    var error: String?
    private(set) var center: GeoPoint?

    func load(around point: GeoPoint, force: Bool = false) async {
        if !force, let c = center, c.distance(to: point) < 120, !stations.isEmpty { return }
        center = point
        isLoading = true
        defer { isLoading = false }
        do {
            stations = try await BusProviders.default.nearbyStations(around: point, radius: 500)
            error = nil
        } catch where !error.isCancellation {
            self.error = error.userMessage
        } catch {}
    }
}

/// 站牌地圖：附近站牌、搜尋地點、規劃路線到目的地。
struct NearbyMapView: View {
    @Environment(LocationManager.self) private var location
    @Environment(AppRouter.self) private var router
    @Environment(AppSettings.self) private var settings
    @Environment(\.theme) private var theme
    @Environment(\.dismiss) private var dismiss

    @State private var model = NearbyMapModel()
    @State private var mapTracker = MapCameraTracker()
    @State private var camera: MapCameraPosition = .userLocation(
        fallback: .region(MKCoordinateRegion(center: GeoPoint.taipeiMainStation.coordinate, latitudinalMeters: 1400, longitudinalMeters: 1400)))
    @State private var detent: SheetDetent = .half
    @State private var selection: String?
    @State private var searchText = ""
    @State private var searchResults: [MKMapItem] = []
    @State private var destination: MKMapItem?
    @State private var showDirections = false
    @FocusState private var searchFocused: Bool

    var body: some View {
        ZStack(alignment: .top) {
            Map(position: $camera, selection: $selection) {
                UserAnnotation {
                    UserHeadingAnnotation(location: location, tracker: mapTracker)
                }
                ForEach(model.stations) { s in
                    Marker(s.name, systemImage: "bus.fill", coordinate: s.location.coordinate)
                        .tint(Color(uiColor: .darkGray))
                        .tag(s.id)
                }
                if let d = destination {
                    Marker(d.name ?? "目的地", systemImage: "flag.fill", coordinate: d.placemark.coordinate)
                        .tint(.red)
                }
            }
            .mapStyle(.standard(pointsOfInterest: .excludingAll))
            .mapControls {
                MapUserLocationButton()
                MapCompass()
            }
            .onMapCameraChange(frequency: .onEnd) { context in
                Task { await model.load(around: GeoPoint(context.region.center)) }
            }
            .onMapCameraChange(frequency: .continuous) { context in
                mapTracker.update(heading: context.camera.heading)
            }
            // 定位、指北針按鈕放在搜尋列下方
            .safeAreaPadding(.top, 124)
            .ignoresSafeArea()

            HStack(alignment: .top, spacing: 8) {
                CircleIconButton(systemName: "chevron.left", size: 46) { dismiss() }
                    .accessibilityLabel("返回")
                VStack(spacing: 8) {
                    searchBar
                    if searchFocused && !searchResults.isEmpty {
                        searchResultsList
                    }
                }
            }
            .padding(.horizontal, 12)
            .padding(.top, 6)

            // 抽屜停在最下方分頁列上方（背景自己延伸到螢幕底部）
            BottomSheet(detent: $detent, collapsedHeight: 62) {
                sheetHeader
            } content: {
                stationList
            }
            .overlay(alignment: .top) {
                if destination != nil {
                    GeometryReader { geo in
                        Button { showDirections = true } label: {
                            Label("規劃路線到目的地", systemImage: "arrow.triangle.turn.up.right.diamond.fill")
                                .font(.subheadline.weight(.semibold))
                                .foregroundStyle(.white)
                                .padding(.horizontal, 16)
                                .padding(.vertical, 10)
                                .background(Capsule().fill(theme.accent).shadow(radius: 3))
                        }
                        .position(x: geo.size.width / 2, y: sheetTop(in: geo.size.height) - 30)
                    }
                }
            }
        }
        .toolbar(.hidden, for: .navigationBar)
        .task {
            await model.load(around: location.effectiveLocation)
        }
        .onChange(of: selection) { _, id in
            guard let id, let st = model.stations.first(where: { $0.id == id }) else { return }
            selection = nil
            router.push(.station(st))
        }
        .confirmationDialog("規劃路線到目的地", isPresented: $showDirections, titleVisibility: .visible) {
            Button("Apple 地圖（大眾運輸）") { openAppleMaps() }
            Button("Google 地圖") { openGoogleMaps() }
            Button("清除目的地", role: .destructive) { destination = nil; searchText = "" }
        }
    }

    private func sheetTop(in height: CGFloat) -> CGFloat {
        switch detent {
        case .collapsed: return height - 62
        case .half: return height * 0.48
        case .expanded: return height * 0.1
        }
    }

    // MARK: Search

    private var searchBar: some View {
        HStack(spacing: 8) {
            Image(systemName: destination == nil ? "magnifyingglass" : "flag.fill")
                .foregroundStyle(destination == nil ? Color.secondary : Color.red)
            TextField("搜尋地點、地標", text: $searchText)
                .focused($searchFocused)
                .submitLabel(.search)
                .onSubmit { Task { await runSearch() } }
            if !searchText.isEmpty {
                Button {
                    searchText = ""
                    searchResults = []
                    destination = nil
                } label: { Image(systemName: "xmark").foregroundStyle(.secondary) }
                .accessibilityLabel("清除搜尋")
            }
            if destination != nil {
                Divider().frame(height: 22)
                Button { showDirections = true } label: {
                    Image(systemName: "arrow.triangle.turn.up.right.diamond").foregroundStyle(theme.accent)
                }
                .accessibilityLabel("規劃路線")
            }
        }
        .padding(.horizontal, 12)
        .frame(height: 46)
        .background(RoundedRectangle(cornerRadius: 12).fill(.regularMaterial).shadow(color: .black.opacity(0.12), radius: 6, y: 2))
        .task(id: searchText) {
            guard searchFocused, searchText.trimmed.count >= 2 else { return }
            try? await Task.sleep(nanoseconds: 350_000_000)
            await runSearch()
        }
    }

    private var searchResultsList: some View {
        VStack(spacing: 0) {
            ForEach(Array(searchResults.prefix(6).enumerated()), id: \.offset) { _, item in
                Button { select(item) } label: {
                    VStack(alignment: .leading, spacing: 2) {
                        Text(item.name ?? "").font(.subheadline.weight(.medium)).foregroundStyle(.primary)
                        if let address = item.placemark.title {
                            Text(address).font(.caption).foregroundStyle(.secondary).lineLimit(1)
                        }
                    }
                    .frame(maxWidth: .infinity, alignment: .leading)
                    .padding(.horizontal, 14)
                    .padding(.vertical, 9)
                    .contentShape(Rectangle())
                }
                .buttonStyle(.plain)
                Divider()
            }
        }
        .background(RoundedRectangle(cornerRadius: 12).fill(.regularMaterial))
    }

    private func runSearch() async {
        let q = searchText.trimmed
        guard !q.isEmpty else { return }
        let request = MKLocalSearch.Request()
        request.naturalLanguageQuery = q
        let center = model.center ?? location.effectiveLocation
        request.region = MKCoordinateRegion(center: center.coordinate, latitudinalMeters: 60_000, longitudinalMeters: 60_000)
        if let response = try? await MKLocalSearch(request: request).start() {
            searchResults = response.mapItems
        }
    }

    private func select(_ item: MKMapItem) {
        destination = item
        searchText = item.name ?? searchText
        searchResults = []
        searchFocused = false
        let coordinate = item.placemark.coordinate
        withAnimation {
            camera = .region(MKCoordinateRegion(center: CLLocationCoordinate2D(latitude: coordinate.latitude - 0.002, longitude: coordinate.longitude),
                                                latitudinalMeters: 1200, longitudinalMeters: 1200))
        }
        Task { await model.load(around: GeoPoint(coordinate), force: true) }
    }

    private func openAppleMaps() {
        destination?.openInMaps(launchOptions: [MKLaunchOptionsDirectionsModeKey: MKLaunchOptionsDirectionsModeTransit])
    }

    private func openGoogleMaps() {
        guard let c = destination?.placemark.coordinate else { return }
        let app = URL(string: "comgooglemaps://?daddr=\(c.latitude),\(c.longitude)&directionsmode=transit")!
        if UIApplication.shared.canOpenURL(app) {
            UIApplication.shared.open(app)
        } else if let web = URL(string: "https://www.google.com/maps/dir/?api=1&destination=\(c.latitude),\(c.longitude)&travelmode=transit") {
            UIApplication.shared.open(web)
        }
    }

    // MARK: Sheet

    private var sheetHeader: some View {
        HStack {
            Text(destination == nil ? "附近公車站牌" : "目的地附近站牌").font(.headline)
            if model.isLoading { ProgressView().controlSize(.small) }
            Spacer()
            Button {
                Task { await model.load(around: model.center ?? location.effectiveLocation, force: true) }
            } label: {
                Image(systemName: "arrow.clockwise")
            }
            .accessibilityLabel("重新整理")
        }
        .foregroundStyle(.primary)
        .padding(.horizontal, 18)
        .padding(.top, 2)
        .padding(.bottom, 10)
        .background(Color(uiColor: .systemBackground))
    }

    @ViewBuilder
    private var stationList: some View {
        if let error = model.error, model.stations.isEmpty {
            ErrorStateView(message: error) { Task { await model.load(around: model.center ?? location.effectiveLocation, force: true) } }
        } else if model.stations.isEmpty && !model.isLoading {
            EmptyStateView(systemImage: "mappin.slash", title: "附近 500 公尺內沒有站牌",
                           message: settings.tdxConfigured ? "移動地圖查看其他地方。" : "免金鑰模式只涵蓋臺北市聯營公車；設定 TDX 金鑰可查詢全台。")
        } else {
            List(model.stations) { station in
                Button {
                    router.push(.station(station))
                } label: {
                    HStack {
                        VStack(alignment: .leading, spacing: 3) {
                            Text(station.name).font(.body.weight(.medium)).foregroundStyle(.primary)
                            Text("\(station.signCount) 個站牌・\(station.stops.count) 條路線")
                                .font(.caption).foregroundStyle(.secondary)
                        }
                        Spacer()
                        Label(Fmt.distance(station.distance), systemImage: "mappin")
                            .font(.caption)
                            .foregroundStyle(.secondary)
                    }
                    .contentShape(Rectangle())
                }
                .buttonStyle(.plain)
            }
            .listStyle(.plain)
        }
    }
}
