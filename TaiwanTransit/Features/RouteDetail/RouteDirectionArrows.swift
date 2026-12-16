import MapKit

/// 路線上指向行駛方向的箭頭紋（＞＞＞＞）的樣式。
///
/// 樣式：主題色的粗線，裡面一路排著白色箭頭，箭頭尖端指向公車前進的方向。
/// 線和箭頭由 `RouteLineRenderer` 直接畫進地圖的圖層：縮放時地圖先把畫好的跟著放大縮小，再重畫成標準大小。
enum RouteArrowStyle {
    /// 底下主題色路線的寬度（pt）
    static let lineWidth: CGFloat = 10
    /// 相鄰兩個箭頭的間距（pt）
    static let spacing = 13.0
    /// 箭頭的半高（往路線兩側各伸出多少，pt）
    static let halfHeight = 3.5
    /// 箭頭尖端比兩個尾端往前多少（pt）：約 45 度
    static let depth = 3.5
    /// 箭頭的粗細（沿著路線量，pt）
    static let thickness = 3.6
    /// 一次最多畫幾個箭頭：再多表示地圖縮得很小，箭頭小到看不見，不畫
    static let maxCount = 20_000
    /// 稀疏路段（只有普通車、沒有區間車的淺色路段）每幾個箭頭只畫一個
    static let sparseEvery = 3
}

/// 公車路線的圖層：主題色粗線（可分段不同顏色）＋上面一路排著的白色箭頭。
///
/// 和捷運線走同一條路的地方會移到捷運線旁邊（見 `RouteLanes`）。要移多少依螢幕點數決定，
/// 所以地圖縮放後由 `setUnit` 重新算好線型，再請地圖重畫；同一個圖層就地重畫，舊的圖塊在新的畫好之前都會留著，不會閃。
final class RouteLineOverlay: NSObject, MKOverlay, @unchecked Sendable {
    struct Part {
        var points: [GeoPoint]
        var color: UIColor
        /// 線寬（螢幕點數）
        var width: CGFloat
    }

    /// 某個縮放比例下要畫的東西
    struct Drawing {
        var strokes: [(points: [MKMapPoint], color: UIColor, width: CGFloat)]
        var arrows: RoutePath?
        /// 箭頭畫得比較稀疏的路段（離起點的距離範圍，地圖點）
        var sparseRanges: [ClosedRange<Double>]
        /// 一個螢幕點等於多少地圖點
        var unit: Double
    }

    let lanes: RouteLanes
    let boundingMapRect: MKMapRect
    private let parts: [(part: Part, range: ClosedRange<Double>?)]
    private let sparseRanges: [ClosedRange<Double>]
    private let lock = NSLock()
    private var current: Drawing

    var coordinate: CLLocationCoordinate2D {
        MKMapPoint(x: boundingMapRect.midX, y: boundingMapRect.midY).coordinate
    }

    /// `parts`：由下往上畫的線段；`sparse`：箭頭畫稀疏一點的路段
    init(lanes: RouteLanes, parts: [Part], sparse: [[GeoPoint]], unit: Double) {
        self.lanes = lanes
        /// 同一種線段依行駛順序排：下一段從上一段結束的地方往後找
        func ranges(_ list: [[GeoPoint]]) -> [ClosedRange<Double>?] {
            var start = 0.0
            return list.map { points in
                guard points.count >= 2, let s = lanes.locate(points, after: start), let a = s.first, let b = s.last, b > a else { return nil }
                start = b
                return a...b
            }
        }
        let usable = parts.filter { $0.points.count >= 2 }
        var located: [(part: Part, range: ClosedRange<Double>?)] = usable.map { ($0, nil) }
        for (_, indices) in Dictionary(grouping: usable.indices, by: { usable[$0].color.hexString }) {
            let sorted = indices.sorted()
            for (i, range) in zip(sorted, ranges(sorted.map { usable[$0].points })) { located[i].range = range }
        }
        self.parts = located
        sparseRanges = ranges(sparse).compactMap { $0 }
        // 線寬、箭頭、平移都會伸出線外：外擴一圈，邊緣才不會被切掉
        var rect = lanes.route.bounds
        for part in self.parts where part.range == nil {
            for p in part.part.points {
                let m = MKMapPoint(p.coordinate)
                rect = rect.union(MKMapRect(x: m.x, y: m.y, width: 0, height: 0))
            }
        }
        let margin = max(rect.width, rect.height) * 0.1 + 3_000
        boundingMapRect = rect.insetBy(dx: -margin, dy: -margin)
        current = Drawing(strokes: [], arrows: nil, sparseRanges: [], unit: 0)
        super.init()
        setUnit(unit)
    }

    var drawing: Drawing {
        lock.lock()
        defer { lock.unlock() }
        return current
    }

    /// 兩線中心至少隔多少地圖點（縮得很小時最多 500 公尺，不然線會離馬路太遠）
    func target(unit: Double) -> Double {
        min(RouteLanes.separation * unit, 500 / lanes.route.metersPerMapPoint)
    }

    func setUnit(_ unit: Double) {
        let target = target(unit: unit)
        let strokes = parts.map { item -> (points: [MKMapPoint], color: UIColor, width: CGFloat) in
            let points: [MKMapPoint]
            if lanes.isEmpty || item.range == nil {
                points = item.part.points.map { MKMapPoint($0.coordinate) }
            } else {
                points = lanes.displayPath(from: item.range!.lowerBound, to: item.range!.upperBound, target: target)
            }
            return (points, item.part.color, item.part.width)
        }
        var arrows: RoutePath? = lanes.route
        var sparse = sparseRanges
        if !lanes.isEmpty, let shifted = RoutePath(points: lanes.displayPath(target: target)) {
            arrows = shifted
            // 稀疏路段的範圍換成移好之後的距離
            let stations = lanes.stations
            func converted(_ s: Double) -> Double {
                let i = stations.firstIndex { $0 >= s } ?? stations.count - 1
                return shifted.cumulative[min(i, shifted.cumulative.count - 1)]
            }
            sparse = sparseRanges.map { converted($0.lowerBound)...max(converted($0.upperBound), converted($0.lowerBound)) }
        }
        lock.lock()
        current = Drawing(strokes: strokes, arrows: arrows, sparseRanges: sparse, unit: unit)
        lock.unlock()
    }
}

/// 畫路線與白色箭頭。箭頭的位置只由「離起點多遠」決定，所以相鄰圖塊畫出來的箭頭會剛好接起來。
final class RouteLineRenderer: MKOverlayRenderer {
    override func draw(_ mapRect: MKMapRect, zoomScale: MKZoomScale, in context: CGContext) {
        guard let line = overlay as? RouteLineOverlay else { return }
        let drawing = line.drawing
        guard drawing.unit > 0 else { return }
        context.setLineCap(.round)
        context.setLineJoin(.round)
        for stroke in drawing.strokes {
            let width = Double(stroke.width) * drawing.unit
            let area = mapRect.insetBy(dx: -width, dy: -width)
            let path = CGMutablePath()
            var connected = false
            for (a, b) in zip(stroke.points, stroke.points.dropFirst()) {
                guard Self.rect(a, b).intersects(area) else { connected = false; continue }
                if !connected { path.move(to: point(for: a)) }
                path.addLine(to: point(for: b))
                connected = true
            }
            guard !path.isEmpty else { continue }
            context.addPath(path)
            context.setStrokeColor(stroke.color.cgColor)
            context.setLineWidth(CGFloat(width))
            context.strokePath()
        }
        if let arrows = drawing.arrows { drawArrows(arrows, drawing: drawing, in: mapRect, context: context) }
    }

    private static func rect(_ a: MKMapPoint, _ b: MKMapPoint) -> MKMapRect {
        MKMapRect(x: min(a.x, b.x), y: min(a.y, b.y), width: abs(a.x - b.x), height: abs(a.y - b.y)).insetBy(dx: -1, dy: -1)
    }

    private func drawArrows(_ route: RoutePath, drawing: RouteLineOverlay.Drawing, in mapRect: MKMapRect, context: CGContext) {
        typealias S = RouteArrowStyle
        let sparse = drawing.sparseRanges
        let step = S.spacing * drawing.unit
        guard route.total / step < Double(S.maxCount) else { return }
        let h = S.halfHeight * drawing.unit, d = S.depth * drawing.unit, k = S.thickness * drawing.unit
        let margin = step + d + k + h
        let area = mapRect.insetBy(dx: -margin, dy: -margin)

        // 箭頭的六個角（沿線方向 along、側向 side），尖端朝前
        let shape: [(along: Double, side: Double)] = [
            (-d / 2, h), (-d / 2 + k, h), (d / 2 + k, 0), (-d / 2 + k, -h), (-d / 2, -h), (d / 2, 0),
        ]
        let path = CGMutablePath()
        let points = route.points, cumulative = route.cumulative
        for i in 0..<(points.count - 1) {
            guard Self.rect(points[i], points[i + 1]).intersects(area) else { continue }
            let s0 = cumulative[i], s1 = cumulative[i + 1]
            // 第 n 個箭頭在 (n + 0.5) × step 的位置：找出落在這一段 [s0, s1) 裡的
            var s = (ceil(s0 / step - 0.5) + 0.5) * step
            while s < s1 {
                defer { s += step }
                // 稀疏路段只畫第 0、3、6… 個（依離起點的距離編號，相鄰圖塊才接得起來）
                if !sparse.isEmpty, sparse.contains(where: { $0.contains(s) }),
                   Int((s / step - 0.5).rounded()) % S.sparseEvery != 0 { continue }
                let center = route.point(at: s)
                guard area.contains(center) else { continue }
                // 前後各取半個間距算方向，轉彎處的箭頭比較順
                let back = route.point(at: s - step / 2), ahead = route.point(at: s + step / 2)
                let dx = ahead.x - back.x, dy = ahead.y - back.y
                let len = hypot(dx, dy)
                guard len > 0 else { continue }
                let tx = dx / len, ty = dy / len      // 前進方向
                let nx = -ty, ny = tx                 // 側向
                let corners = shape.map { c in
                    point(for: MKMapPoint(x: center.x + tx * c.along + nx * c.side,
                                          y: center.y + ty * c.along + ny * c.side))
                }
                path.addLines(between: corners)
                path.closeSubpath()
            }
        }
        context.addPath(path)
        context.setFillColor(UIColor.white.cgColor)
        context.fillPath()
    }
}
