import MapKit
import UIKit

/// 鐵路線：鐵道地圖常見的「細黑框＋兩色相間」樣式（臺鐵黑白、高鐵橘白）。
///
/// 線寬、相間長度、往旁邊平移的距離都以螢幕點數計算，縮放地圖時看起來一樣粗。
/// 每個轉折點可以帶一個平移比例（0～1）：跟另一條鐵路共用路廊的路段（例如高鐵與臺鐵在台北地下段）
/// 往行進方向左側平移 `shift`，兩條線就並排顯示、不會互相蓋住；比例在路段兩端漸變，線不會突然跳開。
final class RailwayOverlay: NSObject, MKOverlay {
    struct Line {
        let points: [MKMapPoint]
        /// 每個點的平移比例（0：在原位，1：平移 `shift`）
        let shifts: [CGFloat]
        let rect: MKMapRect
    }

    let lines: [Line]
    let boundingMapRect: MKMapRect
    let coordinate: CLLocationCoordinate2D
    /// 線寬（螢幕點數，含黑框）
    let width: CGFloat
    /// 相間的顏色（另一色是白）
    let dashColor: UIColor
    /// 外框顏色
    let outlineColor: UIColor
    /// 共用路廊時往左平移多少（螢幕點數）
    let shift: CGFloat

    /// `segments`：每段是 (經緯度, 平移比例) 的陣列
    init(segments: [[(GeoPoint, Double)]], width: CGFloat, dashColor: UIColor, outlineColor: UIColor, shift: CGFloat = 0) {
        var lines: [Line] = []
        var bounds = MKMapRect.null
        for seg in segments where seg.count >= 2 {
            let points = seg.map { MKMapPoint($0.0.coordinate) }
            var rect = MKMapRect.null
            for p in points { rect = rect.union(MKMapRect(x: p.x, y: p.y, width: 0, height: 0)) }
            lines.append(Line(points: points, shifts: seg.map { CGFloat($0.1) }, rect: rect))
            bounds = bounds.union(rect)
        }
        self.lines = lines
        // 外擴一點：平移、線寬在最縮小時也不會被裁掉
        boundingMapRect = bounds.isNull ? .null : bounds.insetBy(dx: -bounds.width * 0.02 - 2_000, dy: -bounds.height * 0.02 - 2_000)
        coordinate = bounds.isNull ? CLLocationCoordinate2D() : MKMapPoint(x: bounds.midX, y: bounds.midY).coordinate
        self.width = width
        self.dashColor = dashColor
        self.outlineColor = outlineColor
        self.shift = shift
    }
}

final class RailwayRenderer: MKOverlayRenderer {
    /// 外框粗細、每一段相間的長度（螢幕點數）
    static let outline: CGFloat = 1
    static let dashLength: CGFloat = 7

    override func draw(_ mapRect: MKMapRect, zoomScale: MKZoomScale, in context: CGContext) {
        guard let rail = overlay as? RailwayOverlay else { return }
        // 一個螢幕點等於多少地圖點
        let unit = 1 / zoomScale
        let margin = Double((rail.width + abs(rail.shift)) * unit * 2)
        let clip = mapRect.insetBy(dx: -margin, dy: -margin)
        let path = CGMutablePath()
        let shift = Double(rail.shift * unit)
        for line in rail.lines where line.rect.intersects(clip) {
            let pts = line.points
            for i in pts.indices {
                var p = pts[i]
                let f = Double(line.shifts[i])
                if f > 0, shift != 0 {
                    // 前後兩點的方向當切線，往左手邊（地圖點座標 y 向下）平移
                    let a = pts[max(i - 1, 0)], b = pts[min(i + 1, pts.count - 1)]
                    let dx = b.x - a.x, dy = b.y - a.y
                    let len = (dx * dx + dy * dy).squareRoot()
                    if len > 0 {
                        p = MKMapPoint(x: p.x + dy / len * shift * f, y: p.y - dx / len * shift * f)
                    }
                }
                let cg = point(for: p)
                if i == 0 { path.move(to: cg) } else { path.addLine(to: cg) }
            }
        }
        guard !path.isEmpty else { return }

        context.setLineJoin(.round)
        // 1. 外框
        context.addPath(path)
        context.setLineCap(.round)
        context.setStrokeColor(rail.outlineColor.cgColor)
        context.setLineWidth(rail.width * unit)
        context.strokePath()
        // 2. 白底
        let inner = max(rail.width - Self.outline * 2, 1) * unit
        context.addPath(path)
        context.setStrokeColor(UIColor.white.cgColor)
        context.setLineWidth(inner)
        context.strokePath()
        // 3. 相間的色段
        context.addPath(path)
        context.setLineCap(.butt)
        context.setStrokeColor(rail.dashColor.cgColor)
        context.setLineWidth(inner)
        context.setLineDash(phase: 0, lengths: [Self.dashLength * unit, Self.dashLength * unit])
        context.strokePath()
    }
}
