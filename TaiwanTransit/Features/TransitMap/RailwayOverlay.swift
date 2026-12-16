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
        /// 從起點到每個點的距離（地圖點）：只畫畫面附近的路段時，用來接續相間色段的位置
        let distances: [Double]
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
            var distances = [0.0]
            for (a, b) in zip(points, points.dropFirst()) {
                distances.append(distances[distances.count - 1] + ((b.x - a.x) * (b.x - a.x) + (b.y - a.y) * (b.y - a.y)).squareRoot())
            }
            lines.append(Line(points: points, shifts: seg.map { CGFloat($0.1) }, rect: rect, distances: distances))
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
        // 色段要從路線起點算起，相鄰圖磚才接得起來：每一段記下自己的起始位置，分開畫
        var dashes: [(path: CGPath, phase: CGFloat)] = []
        for line in rail.lines where line.rect.intersects(clip) {
            let pts = line.points
            for run in Self.visibleRuns(of: line, in: clip, unit: Double(unit), shifted: rail.shift != 0) {
                let piece = CGMutablePath()
                var last: MKMapPoint?
                for i in run {
                    var p = pts[i]
                    // 縮小時很多點擠在同一個像素裡：不到半點的略過
                    if let last, i != run.upperBound, abs(p.x - last.x) + abs(p.y - last.y) < Double(unit) / 2 { continue }
                    last = p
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
                    if piece.isEmpty { piece.move(to: cg) } else { piece.addLine(to: cg) }
                }
                path.addPath(piece)
                dashes.append((piece, CGFloat(line.distances[run.lowerBound])))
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
        context.setLineCap(.butt)
        context.setStrokeColor(rail.dashColor.cgColor)
        context.setLineWidth(inner)
        let dash = Self.dashLength * unit
        for piece in dashes {
            context.setLineDash(phase: piece.phase.truncatingRemainder(dividingBy: dash * 2), lengths: [dash, dash])
            context.addPath(piece.path)
            context.strokePath()
        }
    }

    /// 這塊圖磚要畫的路段（點的範圍）。放大後整條線遠比畫面長（例如京廣高鐵 2,000 多公里），
    /// 只取經過畫面附近的線段，不必每塊圖磚都算完整條線的相間色段。
    static func visibleRuns(of line: RailwayOverlay.Line, in clip: MKMapRect, unit: Double, shifted: Bool) -> [ClosedRange<Int>] {
        let pts = line.points
        let whole = [0...(pts.count - 1)]
        // 會平移的線（高鐵與臺鐵並排）或整條還不到幾個畫面長：整條畫
        guard !shifted, let total = line.distances.last, total / unit > 4_000 else { return whole }
        var runs: [ClosedRange<Int>] = []
        var start: Int?
        for i in 1..<pts.count {
            let a = pts[i - 1], b = pts[i]
            let box = MKMapRect(x: min(a.x, b.x), y: min(a.y, b.y), width: abs(a.x - b.x), height: abs(a.y - b.y))
            // 水平或垂直的線段寬、高可能是 0，`intersects` 會當成沒有交集，所以自己比
            let visible = box.minX <= clip.maxX && box.maxX >= clip.minX && box.minY <= clip.maxY && box.maxY >= clip.minY
            if visible {
                if start == nil { start = i - 1 }
            } else if let s = start {
                runs.append(s...(i - 1))
                start = nil
            }
        }
        if let s = start { runs.append(s...(pts.count - 1)) }
        return runs
    }
}
