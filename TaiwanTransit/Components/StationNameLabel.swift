import SwiftUI
import MapKit

/// 地圖上車站站名的共同樣式（YouBike、捷運、臺鐵、附近站牌、大眾運輸地圖都用這一份）：
/// 12pt 半粗體、外加一圈背景色描邊，放在車站圓點正下方 1pt。
enum StationNameStyle {
    static let font = UIFont.systemFont(ofSize: 12, weight: .semibold)
    /// 圓點下緣到站名上緣的距離
    static let gap: CGFloat = 1

    private static var sizes: [String: CGSize] = [:]

    /// 站名標示的大小（含描邊）
    static func labelSize(_ name: String) -> CGSize {
        if let size = sizes[name] { return size }
        let text = (name as NSString).size(withAttributes: [.font: font])
        let size = CGSize(width: ceil(text.width) + 4, height: ceil(text.height))
        sizes[name] = size
        return size
    }

    /// 站名中心在圓點中心下方多少
    static func centerOffset(name: String, dotSize: CGFloat) -> CGFloat {
        dotSize / 2 + gap + labelSize(name).height / 2
    }

    /// 站名在螢幕上佔的範圍（`point` 是圓點中心）
    static func rect(name: String, dotSize: CGFloat, at point: CGPoint) -> CGRect {
        let size = labelSize(name)
        return CGRect(x: point.x - size.width / 2, y: point.y + dotSize / 2 + gap, width: size.width, height: size.height)
    }
}

/// 站名怎麼排才不會互相重疊：所有地圖用同一套規則。
/// 臺鐵、捷運、大眾運輸地圖會先依縮放程度決定留哪些車站（見 `StationTier`），再交給這裡排版。
/// - 只看畫面範圍內的車站
/// - 轉乘站、主要車站優先，其次 `priority` 高的；沒有 `priority` 時離畫面中心近的優先
/// - 跟已經放好的站名重疊就不放；最多 `limit` 個
enum StationNameLayout {
    struct Candidate {
        let id: String
        let name: String
        let point: GeoPoint
        /// 圓點大小（站名放在圓點正下方）
        let dotSize: CGFloat
        /// 轉乘站、主要車站：優先顯示
        let isKey: Bool
        /// 車站的重要程度（等級、進出站人數）：移動地圖時不會變，重疊時留下的站名才不會跳來跳去
        var priority: Double? = nil
    }

    static let limit = 250

    /// 地圖範圍的半徑（中心到角落，公尺）
    static func radius(of region: MKCoordinateRegion) -> Double {
        let corner = GeoPoint(lat: region.center.latitude + region.span.latitudeDelta / 2,
                              lon: region.center.longitude + region.span.longitudeDelta / 2)
        return max(GeoPoint(region.center).distance(to: corner), 300)
    }

    /// 挑出要顯示的站名（回傳順序＝優先順序）；`project` 把經緯度換成畫面上的位置
    static func place(_ candidates: [Candidate], in region: MKCoordinateRegion,
                      limit: Int = limit, avoiding obstacles: [CGRect] = [],
                      project: (GeoPoint) -> CGPoint?) -> [Candidate] {
        var placed: [CGRect] = []
        var result: [Candidate] = []
        for c in ordered(candidates, in: region) {
            guard result.count < limit, let p = project(c.point) else { continue }
            let rect = StationNameStyle.rect(name: c.name, dotSize: c.dotSize, at: p).insetBy(dx: -2, dy: -1)
            if placed.contains(where: { $0.intersects(rect) }) || obstacles.contains(where: { $0.intersects(rect) }) { continue }
            placed.append(rect)
            result.append(c)
        }
        return result
    }

    /// 畫面附近的車站，依優先順序排好
    private static func ordered(_ candidates: [Candidate], in region: MKCoordinateRegion) -> [Candidate] {
        let center = GeoPoint(region.center)
        let maxDistance = radius(of: region) * 1.15
        return candidates
            .map { ($0, $0.point.distance(to: center)) }
            .filter { $0.1 <= maxDistance }
            .sorted { a, b in
                if a.0.isKey != b.0.isKey { return a.0.isKey }
                if let p = a.0.priority, let q = b.0.priority, p != q { return p > q }
                return a.1 < b.1
            }
            .map(\.0)
    }

    /// 依優先順序一個一個放，正下方被擋住時改放四周找得到空位的地方；真的放不下才不顯示。
    /// 回傳站名中心相對車站點的位移。
    /// - `badge`：車站點上的圓點或編號牌多大；`shift`：編號牌挪開了多少（站名跟著牌子走）
    /// - `obstacles`：站名要避開的範圍
    /// - `claimsBadge`：這一站的圓點也要一起排。圓點或站名有一個放不下，整站就不放（縮小地圖時用：留下的車站一定有站名，
    ///   擠的地方留優先的站）
    static func placeAround(_ candidates: [Candidate], in region: MKCoordinateRegion, bounds: CGRect, avoiding obstacles: [CGRect],
                            badge: (Candidate) -> CGSize, shift: (Candidate) -> CGPoint = { _ in .zero },
                            claimsBadge: (Candidate) -> Bool = { _ in false },
                            project: (GeoPoint) -> CGPoint?) -> [(candidate: Candidate, offset: CGPoint, rect: CGRect)] {
        struct Spot { let candidate: Candidate; let point: CGPoint; let badge: CGRect; let claims: Bool }
        let spots = ordered(candidates, in: region).compactMap { c -> Spot? in
            guard let p = project(c.point), bounds.contains(p) else { return nil }
            let size = badge(c)
            return Spot(candidate: c, point: p, badge: CGRect(x: p.x - size.width / 2, y: p.y - size.height / 2,
                                                              width: size.width, height: size.height), claims: claimsBadge(c))
        }
        var taken: [CGRect] = []
        var result: [(candidate: Candidate, offset: CGPoint, rect: CGRect)] = []
        for (i, spot) in spots.enumerated() {
            let c = spot.candidate, p = spot.point
            if spot.claims, taken.contains(where: { $0.intersects(spot.badge.insetBy(dx: -1.5, dy: -1.5)) }) { continue }
            let label = StationNameStyle.labelSize(c.name), shift = shift(c)
            let below = CGPoint(x: 0, y: shift == .zero ? StationNameStyle.centerOffset(name: c.name, dotSize: c.dotSize)
                                                        : (spot.badge.height + label.height) / 2)
            // 還沒排的站裡，站名會蓋到的第一個（最重要的）；盡量選都不會蓋到的位置，不然就蓋最不重要的
            var best: (offset: CGPoint, rect: CGRect, covers: Int)?
            for base in [below] + MetroMapStyle.nameOffsets(label: label, badge: spot.badge.size) {
                let offset = CGPoint(x: base.x + shift.x, y: base.y + shift.y)
                let rect = CGRect(x: p.x + offset.x - label.width / 2, y: p.y + offset.y - label.height / 2,
                                  width: label.width, height: label.height)
                if taken.contains(where: { $0.intersects(rect) }) || obstacles.contains(where: { $0.intersects(rect) }) { continue }
                let covers = spots[(i + 1)...].firstIndex { $0.claims && $0.badge.insetBy(dx: -1.5, dy: -1.5).intersects(rect) } ?? .max
                if covers > best?.covers ?? -1 { best = (offset, rect, covers) }
                if covers == .max { break }
            }
            guard let best else { continue }
            taken.append(best.rect)
            if spot.claims { taken.append(spot.badge) }
            result.append((c, best.offset, best.rect))
        }
        return result
    }
}

/// 站名文字（UIKit）：文字下面墊一層同樣的字、加粗描邊當背景，地圖上不論底色都看得清楚
final class StationNameTextView: UIView {
    private let halo = UILabel()
    private let label = UILabel()
    private(set) var name = ""

    override init(frame: CGRect) {
        super.init(frame: frame)
        isUserInteractionEnabled = false
        for l in [halo, label] {
            l.textAlignment = .center
            addSubview(l)
        }
    }

    required init?(coder: NSCoder) { fatalError("init(coder:) has not been implemented") }

    /// `satellite`：衛星圖上改用白字黑描邊
    func configure(name: String, satellite: Bool = false) {
        self.name = name
        let textColor: UIColor = satellite ? .white : .label
        let haloColor: UIColor = satellite ? .black : .systemBackground
        let font = StationNameStyle.font
        label.attributedText = NSAttributedString(string: name, attributes: [.font: font, .foregroundColor: textColor])
        halo.attributedText = NSAttributedString(string: name, attributes: [
            .font: font, .foregroundColor: haloColor, .strokeColor: haloColor, .strokeWidth: 24,
        ])
        let size = StationNameStyle.labelSize(name)
        bounds.size = size
        label.frame = CGRect(origin: .zero, size: size)
        halo.frame = label.frame
        invalidateIntrinsicContentSize()
    }

    override var intrinsicContentSize: CGSize { StationNameStyle.labelSize(name) }
}

/// 站名（SwiftUI 版，給 SwiftUI `Map` 的車站標註用；樣式同 `StationNameTextView`）
struct StationNameLabel: UIViewRepresentable {
    let name: String
    var satellite = false

    func makeUIView(context: Context) -> StationNameTextView {
        let view = StationNameTextView()
        view.setContentHuggingPriority(.required, for: .horizontal)
        view.setContentHuggingPriority(.required, for: .vertical)
        return view
    }

    func updateUIView(_ view: StationNameTextView, context: Context) {
        view.configure(name: name, satellite: satellite)
    }

    func sizeThatFits(_ proposal: ProposedViewSize, uiView: StationNameTextView, context: Context) -> CGSize? {
        StationNameStyle.labelSize(name)
    }
}

extension View {
    /// 在大小 `dotSize` 的圓點正下方放站名（`self` 的中心要是圓點中心）；`offset`：改放在離圓點中心這麼遠的地方
    func stationName(_ name: String?, dotSize: CGFloat, offset: CGPoint? = nil) -> some View {
        overlay {
            if let name {
                StationNameLabel(name: name)
                    .frame(width: StationNameStyle.labelSize(name).width, height: StationNameStyle.labelSize(name).height)
                    .offset(x: offset?.x ?? 0, y: offset?.y ?? StationNameStyle.centerOffset(name: name, dotSize: dotSize))
                    .allowsHitTesting(false)
                    .accessibilityHidden(true)
            }
        }
    }
}
