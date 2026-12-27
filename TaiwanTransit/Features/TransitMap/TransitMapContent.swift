import SwiftUI
import MapKit

/// 大眾運輸地圖上的一組路網：路線圖層、車站圓點、站名候選、可以移動的範圍
@MainActor
final class TransitMapContent {
    /// 一起顯示、一起隱藏的車站圓點
    struct DotGroup {
        let marks: [TransitStationMark]
        let overlays: [MKOverlay]
        let visibility: Visibility

        enum Visibility {
            /// 台灣：依車站分級，縮小到一定程度就收起來（見 `StationTier`）
            case tier(StationTier, StationTierLimits)
            /// 日本、韓國、中國：相鄰車站的典型距離（公尺），縮小到圓點大多疊在一起時整組不畫
            case spacing(Double)
        }

        func isHidden(atMetersPerPoint scale: Double) -> Bool {
            switch visibility {
            case .tier(let tier, let limits): return !limits.detail(atMetersPerPoint: scale).shows(tier)
            case .spacing(let spacing): return spacing / scale < (marks.map(\.size).min() ?? 10)
            }
        }
    }

    let network: WorldRailNetwork?
    let boundary: MKCoordinateRegion
    let maxCameraDistance: CLLocationDistance
    let lines: [MKOverlay]
    let dotGroups: [DotGroup]
    let marks: [TransitStationMark]

    /// 台灣：捷運路線 → 臺鐵、阿里山林鐵、高鐵（鐵道樣式）→ 所有車站圓點
    static let taiwan = TransitMapContent()

    private init() {
        network = nil
        boundary = TransitNetworkMapView.taiwanRegion
        maxCameraDistance = 1_400_000
        lines = TransitMapLayers.metroLines + TransitMapLayers.railways
        dotGroups = TransitMapLayers.railwayDots.compactMap { marks, overlays in
            guard let first = marks.first, let limits = first.limits else { return nil }
            return DotGroup(marks: marks, overlays: overlays, visibility: .tier(first.tier, limits))
        }
        marks = TransitStationMark.all + TransitStationMark.alishan + TransitStationMark.hsr
    }

    /// 日本、韓國、中國：一般鐵路在下、高速鐵路在上，樣式同台灣的臺鐵、高鐵（細框＋兩色相間）
    init(network: WorldRailNetwork) {
        self.network = network
        let region = network.region
        boundary = MKCoordinateRegion(center: region.center,
                                      span: MKCoordinateSpan(latitudeDelta: region.span.latitudeDelta * 1.2,
                                                             longitudeDelta: region.span.longitudeDelta * 1.2))
        // 直式螢幕的高約是寬的 2.2 倍：整個國家的寬度放得進畫面時，鏡頭要多高
        let height = region.span.latitudeDelta * 111_000
        let width = region.span.longitudeDelta * 111_000 * cos(region.center.latitude * .pi / 180)
        maxCameraDistance = max(height, width * 2.2) * 2.8

        func overlay(_ highSpeed: Bool) -> MKOverlay? {
            let group = network.lines.filter { ($0.kind == .highspeed) == highSpeed }
            guard let color = group.first.map({ UIColor(Color(hex: $0.color)) }) else { return nil }
            return RailwayOverlay(segments: group.flatMap(\.segments).map { $0.map { ($0, 0) } },
                                  width: highSpeed ? 5 : 4, dashColor: color, outlineColor: color)
        }
        lines = [overlay(false), overlay(true)].compactMap { $0 }

        var highSpeed: [TransitStationMark] = [], conventional: [TransitStationMark] = []
        for (i, st) in network.stations.enumerated() {
            let fast = network.isHighSpeed(stationAt: i)
            let color = network.lines.first { ($0.kind == .highspeed) == fast }?.color ?? "#0B5FA5"
            let mark = TransitStationMark(id: st.id, name: st.name, point: st.location, ring: Color(hex: color),
                                          size: st.major ? 13 : 10, ringWidth: st.major ? 3 : 2, showsName: true)
            if fast { highSpeed.append(mark) } else { conventional.append(mark) }
        }
        dotGroups = [(conventional, false), (highSpeed, true)].compactMap { marks, fast in
            guard !marks.isEmpty else { return nil }
            return DotGroup(marks: marks, overlays: TransitMapLayers.dots(for: marks), visibility: .spacing(network.typicalSpacing(highSpeed: fast)))
        }
        marks = highSpeed + conventional
    }
}

extension WorldRailNetwork {
    /// 整個路網的範圍（四周留一點空間）
    var region: MKCoordinateRegion {
        let lats = stations.map(\.location.lat), lons = stations.map(\.location.lon)
        guard let south = lats.min(), let north = lats.max(), let west = lons.min(), let east = lons.max() else {
            return TransitNetworkMapView.taiwanRegion
        }
        return MKCoordinateRegion(center: CLLocationCoordinate2D(latitude: (south + north) / 2, longitude: (west + east) / 2),
                                  span: MKCoordinateSpan(latitudeDelta: (north - south) * 1.1 + 0.2,
                                                         longitudeDelta: (east - west) * 1.1 + 0.2))
    }

    /// 同一條線上相鄰兩站距離的中位數（公尺）
    func typicalSpacing(highSpeed: Bool) -> Double {
        let gaps = lines.filter { ($0.kind == .highspeed) == highSpeed }.flatMap(\.sequences).flatMap { seq in
            zip(seq, seq.dropFirst()).map { stations[$0].location.distance(to: stations[$1].location) }
        }.sorted()
        return gaps.isEmpty ? 0 : gaps[gaps.count / 2]
    }
}
