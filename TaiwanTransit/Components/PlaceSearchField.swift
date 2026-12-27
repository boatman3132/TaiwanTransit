import SwiftUI
import MapKit

/// 搜尋到的地點（名稱、地址、座標）。
struct PlaceResult: Identifiable, Hashable {
    var id = UUID()
    var name: String
    var address: String
    var location: GeoPoint
}

/// 地圖上的地點搜尋框：輸入地名、捷運站、店家、景點（例如「忠孝復興」「小巨蛋」「稅捐處豆花」），
/// 用 Apple 地圖的地點搜尋（不經過 TDX），選了結果就交給 `onSelect` 移動地圖。
struct PlaceSearchField: View {
    var placeholder = "搜尋地點、捷運站、店家、景點"
    /// 優先找這附近的結果
    let near: GeoPoint
    let onSelect: (PlaceResult) -> Void
    var onClear: () -> Void = {}
    /// 附近找不到時改找的範圍（預設全台灣）
    var fallbackRegion = Self.taiwanRegion
    /// App 內建資料裡的結果（例如日本、韓國、中國的車站），排在地點搜尋結果前面
    var bundledResults: (String) -> [PlaceResult] = { _ in [] }

    nonisolated static let taiwanRegion = MKCoordinateRegion(center: CLLocationCoordinate2D(latitude: 23.7, longitude: 120.95),
                                                 span: MKCoordinateSpan(latitudeDelta: 4.5, longitudeDelta: 3.5))

    @State private var text = ""
    @State private var results: [PlaceResult] = []
    @State private var isSearching = false
    @FocusState private var focused: Bool

    var body: some View {
        VStack(spacing: 8) {
            HStack(spacing: 8) {
                Image(systemName: "magnifyingglass").foregroundStyle(.secondary)
                TextField(placeholder, text: $text)
                    .focused($focused)
                    .submitLabel(.search)
                    .autocorrectionDisabled()
                    .onSubmit {
                        Task {
                            await search()
                            // 直接按搜尋：跳到第一個結果
                            if let first = results.first { choose(first) }
                        }
                    }
                    .accessibilityIdentifier("place.search")
                if isSearching {
                    ProgressView().controlSize(.small)
                } else if !text.isEmpty {
                    Button {
                        text = ""
                        results = []
                        onClear()
                    } label: { Image(systemName: "xmark.circle.fill").foregroundStyle(.secondary) }
                    .accessibilityLabel("清除搜尋")
                }
            }
            .padding(.horizontal, 12)
            .frame(height: 42)
            .background(Capsule().fill(.regularMaterial).shadow(color: .black.opacity(0.12), radius: 6, y: 2))

            if focused && !results.isEmpty {
                VStack(spacing: 0) {
                    ForEach(results.prefix(6)) { place in
                        Button { choose(place) } label: {
                            VStack(alignment: .leading, spacing: 2) {
                                Text(place.name).font(.subheadline.weight(.medium)).foregroundStyle(.primary)
                                if !place.address.isEmpty {
                                    Text(place.address).font(.caption).foregroundStyle(.secondary).lineLimit(1)
                                }
                            }
                            .frame(maxWidth: .infinity, alignment: .leading)
                            .padding(.horizontal, 14)
                            .padding(.vertical, 9)
                            .contentShape(Rectangle())
                        }
                        .buttonStyle(.plain)
                        .accessibilityIdentifier("place.result")
                        Divider()
                    }
                }
                .background(RoundedRectangle(cornerRadius: 14).fill(.regularMaterial))
            }
        }
        // 打字時稍等一下再搜尋，不必每打一個字就查
        .task(id: text) {
            guard focused, text.trimmed.count >= 2 else { return }
            try? await Task.sleep(nanoseconds: 350_000_000)
            guard !Task.isCancelled else { return }
            await search()
        }
    }

    private func choose(_ place: PlaceResult) {
        text = place.name
        results = []
        focused = false
        onSelect(place)
    }

    private func search() async {
        let q = text.trimmed
        guard !q.isEmpty else { return }
        isSearching = true
        defer { isSearching = false }
        let bundled = bundledResults(q)
        if !bundled.isEmpty { results = bundled }
        results = bundled + (await Self.search(q, near: near, fallback: fallbackRegion))
    }

    /// 先找目前位置附近（60 公里內）的結果；找不到再找全台灣（或 `fallback` 的範圍）。
    static func search(_ query: String, near: GeoPoint, fallback: MKCoordinateRegion = taiwanRegion) async -> [PlaceResult] {
        let nearby = await run(query, region: MKCoordinateRegion(center: near.coordinate,
                                                                 latitudinalMeters: 60_000, longitudinalMeters: 60_000))
        if !nearby.isEmpty { return nearby }
        return await run(query, region: fallback)
    }

    private static func run(_ query: String, region: MKCoordinateRegion) async -> [PlaceResult] {
        let request = MKLocalSearch.Request()
        request.naturalLanguageQuery = query
        request.region = region
        request.resultTypes = [.pointOfInterest, .address]
        guard let response = try? await MKLocalSearch(request: request).start() else { return [] }
        return response.mapItems.map(place)
    }

    private static func place(_ item: MKMapItem) -> PlaceResult {
        if #available(iOS 26.0, *) {
            return PlaceResult(name: item.name ?? "", address: item.address?.shortAddress ?? item.address?.fullAddress ?? "",
                               location: GeoPoint(item.location.coordinate))
        }
        return PlaceResult(name: item.name ?? "", address: item.placemark.title ?? "",
                           location: GeoPoint(item.placemark.coordinate))
    }
}

/// 地圖頁上方的浮動搜尋列，樣式與 YouBike 相同：地圖鋪滿到頂端，搜尋框與圓形按鈕直接浮在地圖上（沒有色帶底色）。
/// 地圖以外、需要讓出搜尋列空間的內容（例如列表）請加上 `mapSearchBarInset` 的上方留白。
struct MapSearchHeader<Leading: View, Trailing: View, Content: View>: View {
    /// 優先找這附近的結果
    let near: GeoPoint
    let onSelect: (PlaceResult) -> Void
    var onClear: () -> Void = {}
    var fallbackRegion = PlaceSearchField.taiwanRegion
    var bundledResults: (String) -> [PlaceResult] = { _ in [] }
    @ViewBuilder var leading: () -> Leading
    @ViewBuilder var trailing: () -> Trailing
    @ViewBuilder var content: () -> Content

    var body: some View {
        ZStack(alignment: .top) {
            content()
            HStack(alignment: .top) {
                leading()
                PlaceSearchField(near: near, onSelect: onSelect, onClear: onClear,
                                 fallbackRegion: fallbackRegion, bundledResults: bundledResults)
                trailing()
            }
            .padding(.horizontal, 14)
            .padding(.top, 6)
        }
    }
}

/// 浮動搜尋列佔用的高度（上方 6 ＋搜尋框 42 ＋間距），列表等內容用來往下讓開
let mapSearchBarInset: CGFloat = 56
