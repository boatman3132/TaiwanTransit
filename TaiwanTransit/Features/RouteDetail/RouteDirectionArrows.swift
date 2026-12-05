import MapKit

/// 路線上指向行駛方向的箭頭紋（＞＞＞＞）的樣式。
///
/// 樣式：主題色的粗線（`MKPolylineRenderer`，向量繪製），裡面一路排著白色箭頭，箭頭尖端指向公車前進的方向。
/// 箭頭由 `RouteArrowRenderer` 直接畫進地圖的圖層：縮放時地圖自己把畫好的箭頭跟著放大縮小，
/// 換到新的縮放層級再重畫成標準大小，舊的圖塊在新的畫好之前都會留著，所以不會閃爍。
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

/// 依行駛方向排好的路線，給箭頭圖層用。資料建立後不再改變，可以在背景執行緒繪製。
final class RouteArrowOverlay: NSObject, MKOverlay, @unchecked Sendable {
    let route: RoutePath
    let boundingMapRect: MKMapRect
    /// 箭頭畫得比較稀疏的路段（離起點的距離範圍，地圖點）
    let sparseRanges: [ClosedRange<Double>]

    var coordinate: CLLocationCoordinate2D {
        MKMapPoint(x: boundingMapRect.midX, y: boundingMapRect.midY).coordinate
    }

    init(route: RoutePath, sparseRanges: [ClosedRange<Double>] = []) {
        self.route = route
        self.sparseRanges = sparseRanges
        // 箭頭會伸出線外一點：外擴一圈，邊緣的箭頭才不會被切掉
        let rect = route.bounds
        let margin = max(rect.width, rect.height) * 0.05 + 200
        boundingMapRect = rect.insetBy(dx: -margin, dy: -margin)
    }
}

/// 畫白色箭頭的圖層。箭頭的位置只由「離起點多遠」決定，所以相鄰圖塊畫出來的箭頭會剛好接起來。
final class RouteArrowRenderer: MKOverlayRenderer {
    var fillColor: UIColor = .white

    override func draw(_ mapRect: MKMapRect, zoomScale: MKZoomScale, in context: CGContext) {
        guard let arrows = overlay as? RouteArrowOverlay, zoomScale > 0 else { return }
        let route = arrows.route, sparse = arrows.sparseRanges
        typealias S = RouteArrowStyle
        // 每個螢幕點等於多少地圖點
        let perPoint = 1 / Double(zoomScale)
        let step = S.spacing * perPoint
        guard route.total / step < Double(S.maxCount) else { return }
        let h = S.halfHeight * perPoint, d = S.depth * perPoint, k = S.thickness * perPoint
        let margin = step + d + k + h
        let area = mapRect.insetBy(dx: -margin, dy: -margin)

        // 箭頭的六個角（沿線方向 along、側向 side），尖端朝前
        let shape: [(along: Double, side: Double)] = [
            (-d / 2, h), (-d / 2 + k, h), (d / 2 + k, 0), (-d / 2 + k, -h), (-d / 2, -h), (d / 2, 0),
        ]
        let path = CGMutablePath()
        let points = route.points, cumulative = route.cumulative
        for i in 0..<(points.count - 1) {
            let a = points[i], b = points[i + 1]
            let segmentRect = MKMapRect(x: min(a.x, b.x), y: min(a.y, b.y), width: abs(a.x - b.x), height: abs(a.y - b.y))
            guard segmentRect.insetBy(dx: -1, dy: -1).intersects(area) else { continue }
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
        context.setFillColor(fillColor.cgColor)
        context.fillPath()
    }
}
