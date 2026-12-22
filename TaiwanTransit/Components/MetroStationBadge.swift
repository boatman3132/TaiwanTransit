import SwiftUI
import MapKit

/// 捷運車站編號牌的內容：帶圓角的長方形，裡面分兩行寫站碼（「R」「10」），樣式同車站裡的路線圖。
/// 選了出發站之後，同一個框改寫到這一站的時間（「12」「分」）或票價（「25」「元」），字體、大小、外框都一樣。
struct MetroBadgeContent: Hashable {
    /// 一格：一條路線的站碼
    struct Cell: Hashable {
        var code: String
        /// 路線顏色（十六進位）
        var color: String
    }

    /// 框裡要寫的時間／票價（上下兩行）
    struct Value: Hashable {
        var top: String
        var bottom: String
    }

    var cells: [Cell]
    /// 轉乘站：外面再包一層黑框，一條線一格
    var isInterchange: Bool
    var value: Value? = nil
    /// 出發站：整格塗滿路線色
    var isOrigin = false

    /// 站碼分兩行：「BL12」→「BL」「12」、「R22A」→「R」「22A」；沒有英文字首的（臺中捷運「103a」）只有一行
    static func lines(of code: String) -> [String] {
        let prefix = code.prefix { $0.isLetter }
        let rest = code.dropFirst(prefix.count)
        return [String(prefix), String(rest)].filter { !$0.isEmpty }
    }

    init(cells: [Cell], isInterchange: Bool, value: Value? = nil, isOrigin: Bool = false) {
        self.cells = cells
        self.isInterchange = isInterchange
        self.value = value
        self.isOrigin = isOrigin
    }

    /// 地圖上的車站點 → 編號牌（合併在同一點的每條路線各一格）
    init(dot: MetroMapLayout.Dot, system: MetroSystem) {
        var cells: [Cell] = []
        for id in dot.stationIDs {
            guard let station = system.station(id) else { continue }
            let line = system.lines.first { $0.branches.contains { $0.contains(id) } }
            let cell = Cell(code: station.code, color: line?.color(of: id) ?? "#888888")
            if !cells.contains(cell) { cells.append(cell) }
        }
        self.init(cells: cells, isInterchange: dot.isInterchange)
    }
}

/// 編號牌的大小：捷運頁用標準大小，其他地圖（YouBike、公車路線、大眾運輸…）用小一號；
/// 太擠時縮成沒有字的小長方形。`dot` 是捷運頁縮小後用的圓點（空心圓圈，轉乘站大一點、黑框）
enum MetroBadgeSize: Hashable {
    case regular, small, mini, dot

    /// 有寫字的牌子
    var showsText: Bool { self == .regular || self == .small }

    fileprivate var scale: CGFloat {
        switch self {
        case .regular: return 1
        case .small: return 0.82
        case .mini, .dot: return 1
        }
    }
}

/// 畫編號牌的圖（同樣內容只畫一次）
@MainActor
enum MetroBadgeRenderer {
    private struct Key: Hashable {
        let content: MetroBadgeContent
        let size: MetroBadgeSize
    }
    private static var cache: [Key: UIImage] = [:]
    private static let cellSize = CGSize(width: 22, height: 27)
    private static let miniSize = CGSize(width: 9, height: 12)
    private static let dotDiameter: CGFloat = 11
    private static let interchangeDotDiameter: CGFloat = 14
    /// 轉乘站黑框的粗細、兩格之間的距離
    private static let frameWidth: CGFloat = 2.5
    private static let cellGap: CGFloat = 1.5
    private static let frameColor = UIColor(white: 0.1, alpha: 1)

    static func font(size: CGFloat) -> UIFont {
        UIFont(name: "HelveticaNeue-Medium", size: size) ?? .systemFont(ofSize: size, weight: .medium)
    }

    static func size(of content: MetroBadgeContent, _ size: MetroBadgeSize) -> CGSize {
        if size == .mini {
            return content.isInterchange ? CGSize(width: miniSize.width + 2, height: miniSize.height + 2) : miniSize
        }
        if size == .dot {
            let d = content.isInterchange ? interchangeDotDiameter : dotDiameter
            return CGSize(width: d, height: d)
        }
        let s = size.scale
        // 寫時間／票價時，轉乘站和一般車站的框一樣大
        if content.value != nil { return CGSize(width: cellSize.width * s, height: cellSize.height * s) }
        let count = CGFloat(max(content.cells.count, 1))
        let cells = CGSize(width: (cellSize.width * count + cellGap * (count - 1)) * s, height: cellSize.height * s)
        guard content.isInterchange else { return cells }
        return CGSize(width: cells.width + frameWidth * 2 * s, height: cells.height + frameWidth * 2 * s)
    }

    static func image(_ content: MetroBadgeContent, size: MetroBadgeSize) -> UIImage {
        var content = content
        if !size.showsText {
            content.value = nil
            content.isOrigin = false
        }
        let key = Key(content: content, size: size)
        if let image = cache[key] { return image }
        let bounds = CGRect(origin: .zero, size: self.size(of: content, size))
        let image = UIGraphicsImageRenderer(size: bounds.size).image { context in
            switch size {
            case .mini: drawMini(content, in: bounds)
            case .dot: drawDot(content, in: bounds)
            case .regular, .small: draw(content, in: bounds, scale: size.scale, context: context.cgContext)
            }
        }
        cache[key] = image
        return image
    }

    private static func color(_ hex: String) -> UIColor { UIColor(Color(lineColor: hex)) }

    private static func drawMini(_ content: MetroBadgeContent, in rect: CGRect) {
        let line: CGFloat = 2
        let path = UIBezierPath(roundedRect: rect.insetBy(dx: line / 2, dy: line / 2), cornerRadius: 2.5)
        UIColor.white.setFill()
        path.fill()
        (content.isInterchange ? frameColor : color(content.cells.first?.color ?? "#888888")).setStroke()
        path.lineWidth = line
        path.stroke()
    }

    private static func drawDot(_ content: MetroBadgeContent, in rect: CGRect) {
        let line: CGFloat = content.isInterchange ? 3 : 2.5
        let path = UIBezierPath(ovalIn: rect.insetBy(dx: line / 2, dy: line / 2))
        UIColor.white.setFill()
        path.fill()
        (content.isInterchange ? frameColor : color(content.cells.first?.color ?? "#888888")).setStroke()
        path.lineWidth = line
        path.stroke()
    }

    private static func draw(_ content: MetroBadgeContent, in rect: CGRect, scale s: CGFloat, context: CGContext) {
        // 寫時間／票價時只有一格，大小和一般車站相同；轉乘站的框線左右各是一條路線的顏色
        if let value = content.value {
            drawCell(lines: [value.top, value.bottom], colors: content.cells.map(\.color), filled: content.isOrigin,
                     in: rect, scale: s, context: context)
            return
        }
        var inner = rect
        if content.isInterchange {
            frameColor.setFill()
            UIBezierPath(roundedRect: rect, cornerRadius: 8 * s).fill()
            inner = rect.insetBy(dx: frameWidth * s, dy: frameWidth * s)
        }
        for (i, cell) in content.cells.enumerated() {
            let frame = CGRect(x: inner.minX + CGFloat(i) * (cellSize.width + cellGap) * s, y: inner.minY,
                               width: cellSize.width * s, height: cellSize.height * s)
            drawCell(lines: MetroBadgeContent.lines(of: cell.code), colors: [cell.color], filled: content.isOrigin,
                     in: frame, scale: s, context: context)
        }
    }

    private static func drawCell(lines: [String], colors: [String], filled: Bool, in rect: CGRect, scale s: CGFloat, context: CGContext) {
        let border = 2 * s
        let path = UIBezierPath(roundedRect: rect.insetBy(dx: border / 2, dy: border / 2), cornerRadius: 5.5 * s)
        path.lineWidth = border
        let colors = colors.isEmpty ? ["#888888"] : colors
        let step = rect.width / CGFloat(colors.count)
        for (i, hex) in colors.enumerated() {
            context.saveGState()
            context.clip(to: CGRect(x: rect.minX + CGFloat(i) * step, y: rect.minY, width: step, height: rect.height))
            (filled ? color(hex) : .white).setFill()
            path.fill()
            color(hex).setStroke()
            path.stroke()
            context.restoreGState()
        }

        let darkText = !filled || colors.contains { LineCodeBadge.isLight(Color(lineColor: $0)) }
        let textColor: UIColor = darkText ? UIColor(white: 0.08, alpha: 1) : .white
        let available = rect.width - border * 2 - 1 * s
        let lineHeight = 10.5 * s
        var y = rect.midY - lineHeight * CGFloat(lines.count) / 2
        for text in lines {
            var font = font(size: 10.5 * s)
            var size = (text as NSString).size(withAttributes: [.font: font])
            if size.width > available {
                font = self.font(size: font.pointSize * available / size.width)
                size = (text as NSString).size(withAttributes: [.font: font])
            }
            // 以大寫字母的高度置中，英文、數字、中文上下才會平均
            let baseline = y + lineHeight / 2 + font.capHeight / 2
            (text as NSString).draw(at: CGPoint(x: rect.midX - size.width / 2, y: baseline - font.ascender),
                                    withAttributes: [.font: font, .foregroundColor: textColor])
            y += lineHeight
        }
    }
}

/// 地圖標註的前後順序（由下往上）：目前位置的藍點 → 站名 → 捷運編號牌 → 出口 → 公車站點、YouBike → 公車。
/// 藍點放在最下面，才不會蓋住站點、讓站點點不到。
enum MapMarkerLevel {
    static let userLocation = MKAnnotationViewZPriority(rawValue: 0)
    static let name = MKAnnotationViewZPriority(rawValue: 100)
    static let metroBadge = MKAnnotationViewZPriority(rawValue: 200)
    static let metroBadgeSelected = MKAnnotationViewZPriority(rawValue: 250)
    /// 行駛中的列車：蓋在編號牌上面，停站時才看得到
    static let metroTrain = MKAnnotationViewZPriority(rawValue: 300)
    static let busStop = MKAnnotationViewZPriority(rawValue: 600)
    /// 公車站名蓋在別站的圓點上面，字才不會缺一塊
    static let busStopName = MKAnnotationViewZPriority(rawValue: 620)
    static let busStopBadge = MKAnnotationViewZPriority(rawValue: 650)
}

final class MetroBadgeAnnotation: NSObject, MKAnnotation {
    let id: String
    let name: String
    let coordinate: CLLocationCoordinate2D
    fileprivate(set) var content: MetroBadgeContent
    fileprivate(set) var size: MetroBadgeSize
    /// 牌子中心相對車站點的位移（兩站太近時把其中一個挪開）
    fileprivate(set) var offset: CGPoint
    var title: String? { name }

    fileprivate init(item: MetroBadgeController.Item, size: MetroBadgeSize, offset: CGPoint) {
        id = item.id
        name = item.name
        coordinate = item.point.coordinate
        content = item.content
        self.size = size
        self.offset = offset
    }
}

final class MetroBadgeAnnotationView: MKAnnotationView {
    static let reuseID = "metroBadge"

    override init(annotation: MKAnnotation?, reuseIdentifier: String?) {
        super.init(annotation: annotation, reuseIdentifier: reuseIdentifier)
        canShowCallout = false
        isEnabled = false
        // 點擊由地圖的手勢依螢幕距離判斷（見各地圖的 handleTap）
        isUserInteractionEnabled = false
        displayPriority = .required
        // 站名由我們自己排開；交給地圖判斷的話，緊貼在下面的站名會被當成重疊而藏起來
        collisionMode = .none
    }

    required init?(coder: NSCoder) { fatalError("init(coder:) has not been implemented") }

    func configure(_ a: MetroBadgeAnnotation) {
        image = MetroBadgeRenderer.image(a.content, size: a.size)
        centerOffset = a.offset
        zPriority = a.content.isOrigin ? MapMarkerLevel.metroBadgeSelected : MapMarkerLevel.metroBadge
        let code = a.content.cells.map(\.code).joined(separator: "、")
        accessibilityLabel = ["\(a.name) \(code)", a.content.value.map { $0.top + $0.bottom }].compactMap { $0 }.joined(separator: " ")
    }
}

/// 管理地圖上的捷運車站編號牌。
/// - 捷運頁、大眾運輸地圖（`updateAllOrDots`）：整個路網的編號都放得下才顯示編號，否則全部是圓點；
///   再縮小時只留進出站人數多的車站，最後只剩路線（見 `StationTier`）
/// - 其他地圖（`update`）：依順序放，跟已放好的重疊就縮成沒有字的小長方形，放大地圖後再換回編號
@MainActor
final class MetroBadgeController {
    struct Item {
        let id: String
        let name: String
        let point: GeoPoint
        var content: MetroBadgeContent
        /// 屬於哪個路網（臺北、臺中、高雄…）：同一張地圖有好幾個路網時，各自決定要顯示站碼還是圓點
        var system = ""
        /// 縮小地圖時留不留這一站、放不下時誰優先（見 `StationTier`）
        var tier: StationTier = .regular
        var priority: Double = 0
    }

    private var annotations: [String: MetroBadgeAnnotation] = [:]
    /// 目前畫面上每個編號牌的範圍（螢幕座標）
    private(set) var rects: [String: CGRect] = [:]

    static func register(on map: MKMapView) {
        map.register(MetroBadgeAnnotationView.self, forAnnotationViewWithReuseIdentifier: MetroBadgeAnnotationView.reuseID)
    }

    /// 每個項目該用多大的牌子。`items` 的順序＝優先順序；`obstacles` 上不放有字的牌子。
    /// 連小長方形都幾乎被別的牌子蓋住時不放（回傳裡沒有）。
    static func place(_ items: [(id: String, center: CGPoint, content: MetroBadgeContent)], size: MetroBadgeSize,
                      avoiding obstacles: [CGRect]) -> [String: (size: MetroBadgeSize, rect: CGRect)] {
        func rect(_ i: Int, _ size: MetroBadgeSize) -> CGRect {
            let s = MetroBadgeRenderer.size(of: items[i].content, size)
            return CGRect(x: items[i].center.x - s.width / 2, y: items[i].center.y - s.height / 2, width: s.width, height: s.height)
        }
        var result: [String: (size: MetroBadgeSize, rect: CGRect)] = [:]
        var placed: [CGRect] = []
        var crowded: [Int] = []
        for i in items.indices {
            let r = rect(i, size)
            let padded = r.insetBy(dx: -1.5, dy: -1.5)
            // 出發站排在最前面，一定放有字的牌子
            if !(items[i].content.isOrigin && placed.isEmpty),
               placed.contains(where: { $0.intersects(padded) }) || obstacles.contains(where: { $0.intersects(r) }) {
                crowded.append(i)
                continue
            }
            placed.append(r)
            result[items[i].id] = (size, r)
        }
        for i in crowded {
            let r = rect(i, .mini)
            let core = r.insetBy(dx: r.width * 0.3, dy: r.height * 0.3)
            if placed.contains(where: { $0.intersects(core) }) { continue }
            placed.append(r)
            result[items[i].id] = (.mini, r)
        }
        return result
    }

    /// 同一個地方的兩站（轉乘但分開標示，例如十四張的環狀線與安坑輕軌）：距離在這以內時，牌子可以整個挪到旁邊
    static let samePlaceDistance: Double = 220

    /// 所有站碼能不能同時放得下：放得下時回傳每個牌子要挪多少（大多是 0），只要有一個放不下就回傳 nil。
    /// 兩站靠得太近時把後面那個挪開一點，但不會離開自己的車站點太遠。
    static func fitAll(_ items: [(center: CGPoint, point: GeoPoint, content: MetroBadgeContent)], size: MetroBadgeSize) -> [CGPoint]? {
        func rect(_ i: Int, _ offset: CGPoint = .zero) -> CGRect {
            let s = MetroBadgeRenderer.size(of: items[i].content, size)
            return CGRect(x: items[i].center.x + offset.x - s.width / 2, y: items[i].center.y + offset.y - s.height / 2,
                          width: s.width, height: s.height)
        }
        var offsets = [CGPoint](repeating: .zero, count: items.count)
        var placed: [(index: Int, rect: CGRect)] = []
        var crowded: [Int] = []
        for i in items.indices {
            let padded = rect(i).insetBy(dx: -1, dy: -1)
            if placed.contains(where: { $0.rect.intersects(padded) }) {
                crowded.append(i)
            } else {
                placed.append((i, rect(i)))
            }
        }
        let directions: [CGPoint] = [(1, 0), (-1, 0), (0, 1), (0, -1), (0.71, 0.71), (-0.71, 0.71), (0.71, -0.71), (-0.71, -0.71)]
            .map { CGPoint(x: $0.0, y: $0.1) }
        for i in crowded {
            let own = rect(i)
            let overlapped = placed.filter { $0.rect.intersects(own.insetBy(dx: -1, dy: -1)) }
            let samePlace = overlapped.contains { items[$0.index].point.distance(to: items[i].point) <= samePlaceDistance }
            let limit = samePlace ? max(own.width, own.height) * 1.5 : own.width / 2 + 4
            var found: CGPoint?
            search: for distance in stride(from: CGFloat(1), through: limit, by: 1) {
                for d in directions {
                    let offset = CGPoint(x: d.x * distance, y: d.y * distance)
                    let padded = rect(i, offset).insetBy(dx: -1, dy: -1)
                    if !placed.contains(where: { $0.rect.intersects(padded) }) {
                        found = offset
                        break search
                    }
                }
            }
            guard let found else { return nil }
            offsets[i] = found
            placed.append((i, rect(i, found)))
        }
        return offsets
    }

    /// 捷運頁、大眾運輸地圖：整個路網的站碼都放得下才寫站碼，否則全部是圓點。
    /// 用整個路網（不只畫面上的站）判斷，所以只跟縮放程度有關，移動地圖時不會忽然切換。
    /// 選了出發站（框裡是時間／票價）時，放得下的站寫時間，其他的站是圓點。
    /// 縮小地圖時 `items` 只有留下來的車站（見 `StationTier`），`showsCodes` 是 false：一律是圓點。
    @discardableResult
    func updateAllOrDots(on map: MKMapView, items: [Item], showsCodes: Bool, valueSize: MetroBadgeSize = .regular) -> [String: CGRect] {
        var placed: [String: Placement] = [:]
        for group in Dictionary(grouping: items, by: \.system).values {
            placed.merge(Self.placeAllOrDots(on: map, items: group, showsCodes: showsCodes, valueSize: valueSize)) { a, _ in a }
        }
        return apply(placed, items: items, on: map)
    }

    private static func placeAllOrDots(on map: MKMapView, items: [Item], showsCodes: Bool, valueSize: MetroBadgeSize) -> [String: Placement] {
        let area = area(of: map)
        // 整個路網都不在畫面附近（例如看臺北時的高雄捷運）就不用算
        guard items.contains(where: { area.contains(map.convert($0.point.coordinate, toPointTo: map)) }) else { return [:] }
        let showsValues = items.contains { $0.content.value != nil }
        let all = items.map { (id: $0.id, center: map.convert($0.point.coordinate, toPointTo: map), point: $0.point, content: $0.content) }
        var placed: [String: Placement] = [:]
        let sizes: [MetroBadgeSize] = showsValues ? [valueSize] : showsCodes ? [.regular, .small] : []
        for size in sizes where !showsValues || placed.isEmpty {
            guard let offsets = Self.fitAll(all.map { ($0.center, $0.point, $0.content) }, size: size) else { continue }
            for (item, offset) in zip(all, offsets) {
                let s = MetroBadgeRenderer.size(of: item.content, size)
                placed[item.id] = Placement(size: size, offset: offset, rect: CGRect(x: item.center.x + offset.x - s.width / 2,
                                                                                   y: item.center.y + offset.y - s.height / 2,
                                                                                   width: s.width, height: s.height))
            }
        }
        if placed.isEmpty {
            let texts = showsValues ? Self.place(all.filter { $0.content.value != nil }.map { ($0.id, $0.center, $0.content) },
                                                 size: valueSize, avoiding: []).filter { $0.value.size.showsText } : [:]
            placed = texts.mapValues { Placement(size: $0.size, offset: .zero, rect: $0.rect) }
            let boxes = texts.values.map(\.rect)
            for item in all where placed[item.id] == nil {
                let s = MetroBadgeRenderer.size(of: item.content, .dot)
                let r = CGRect(x: item.center.x - s.width / 2, y: item.center.y - s.height / 2, width: s.width, height: s.height)
                // 圓點大半被時間的框蓋住就不畫
                if boxes.contains(where: { $0.contains(item.center) }) { continue }
                placed[item.id] = Placement(size: .dot, offset: .zero, rect: r)
            }
        }
        let visible = Set(all.filter { area.contains($0.center) }.map(\.id))
        return placed.filter { visible.contains($0.key) }
    }

    private struct Placement {
        var size: MetroBadgeSize
        var offset: CGPoint
        var rect: CGRect
    }

    /// 畫面外多算一圈：移動地圖時邊緣已經有牌子，大小也不會因為畫面外的站進來而改變
    private static func area(of map: MKMapView) -> CGRect {
        map.bounds.insetBy(dx: -map.bounds.width * 0.5, dy: -map.bounds.height * 0.5)
    }

    /// 這一站的牌子目前挪了多少
    func offset(of id: String) -> CGPoint { annotations[id]?.offset ?? .zero }

    @discardableResult
    func update(on map: MKMapView, items: [Item], size: MetroBadgeSize, avoiding obstacles: [CGRect] = []) -> [String: CGRect] {
        let area = Self.area(of: map)
        var visible: [(id: String, center: CGPoint, content: MetroBadgeContent)] = []
        for item in items {
            let p = map.convert(item.point.coordinate, toPointTo: map)
            guard area.contains(p) else { continue }
            visible.append((item.id, p, item.content))
        }
        let placed = Self.place(visible, size: size, avoiding: obstacles)
        return apply(placed.mapValues { Placement(size: $0.size, offset: .zero, rect: $0.rect) }, items: items, on: map)
    }

    private func apply(_ placed: [String: Placement], items: [Item], on map: MKMapView) -> [String: CGRect] {
        let byID = Dictionary(items.map { ($0.id, $0) }, uniquingKeysWith: { a, _ in a })
        var keep: [String: MetroBadgeAnnotation] = [:]
        var added: [MetroBadgeAnnotation] = []
        for (id, p) in placed {
            guard let item = byID[id] else { continue }
            if let a = annotations[id] {
                if a.content != item.content || a.size != p.size || a.offset != p.offset {
                    a.content = item.content
                    a.size = p.size
                    a.offset = p.offset
                    (map.view(for: a) as? MetroBadgeAnnotationView)?.configure(a)
                }
                keep[id] = a
            } else {
                let a = MetroBadgeAnnotation(item: item, size: p.size, offset: p.offset)
                keep[id] = a
                added.append(a)
            }
        }
        let removed = annotations.values.filter { keep[$0.id] == nil }
        if !removed.isEmpty { map.removeAnnotations(removed) }
        if !added.isEmpty { map.addAnnotations(added) }
        annotations = keep
        rects = placed.mapValues(\.rect)
        return rects
    }

    func removeAll(from map: MKMapView) {
        map.removeAnnotations(Array(annotations.values))
        annotations = [:]
        rects = [:]
    }

    /// 這個標註是編號牌的話回傳它的 view
    static func view(for annotation: MKAnnotation, on map: MKMapView) -> MKAnnotationView? {
        guard let a = annotation as? MetroBadgeAnnotation else { return nil }
        let view = map.dequeueReusableAnnotationView(withIdentifier: MetroBadgeAnnotationView.reuseID, for: a)
        (view as? MetroBadgeAnnotationView)?.configure(a)
        return view
    }
}
