import UIKit
import MapKit

/// 地圖放大到車站時畫的「站體（大廳＋通道）＋出口標示」，捷運路線圖、YouBike 地圖、大眾運輸地圖共用這一份，
/// 三張地圖共用出口的顯示比例尺與樣式，可個別關閉站體圖層：
///
/// - 放大到每點 `metersPerPoint` 公尺以內時出現，縮小就收起來
/// - 站體：官方輪廓用亮黃底、紅實線或虛線；推算的站體用黃底橘框
/// - 出口：紅字「出口1」；畫面上任兩個「出口N」會重疊時，全部改寫圈號（①②③），不會兩種寫法混在一起
/// - 地下街出口：紫色圓點與編號，按出口座標顯示；擠的時候跟車站出口一起改寫圈號
/// - 站名：一定顯示，先放在車站點正中間（站體上），會壓到出口文字或其他標示就往周圍找最近的空位
///
/// 站體和有站體的車站圓點一直留在地圖上，只換透明度顯示／隱藏（加入、移除圖層時 MapKit 會重畫、淡入，看起來會閃一下）。
///
/// 使用方式（每張地圖一個）：
/// 1. 用 `overlays` 放在路線圖層上面、車站圓點下面；有站體的車站圓點另外做一組，傳給 `init` 的 `stationDots`
/// 2. 地圖的 `rendererFor` 先問 `renderer(for:)`；其他圖層的 renderer 建好後設 `alpha(for:)`
/// 3. 地圖停下來時呼叫 `update(on:)`，再用 `placeNames(on:avoiding:)` 決定有站體的車站站名放哪裡
/// 4. 地圖的 `viewFor` 先問 `view(for:on:)`
@MainActor
final class StationExitLayer {
    /// 地圖上一個有站體資料的車站
    struct Station {
        /// 地圖上站名標註的 ID（同名車站的主要圓點）
        var nameID: String
        /// 地圖上顯示的站名
        var name: String
        /// 車站點（站體以這裡為中心）
        var point: GeoPoint
        var plan: StationExitPlan
    }

    /// 放大到每點幾公尺以內時畫站體（iPhone 直式寬約 1.2 公里，大約看得到相鄰的一兩站）
    static let metersPerPoint = 3.0

    let stations: [Station]
    /// 站體圖層（外框層＋底色層）
    let overlays: [MKOverlay]
    /// 有站體的車站圓點（畫出站體時變透明）
    private let stationDots: [MKOverlay]
    /// 出口標示的前後順序（同一張地圖上，YouBike 站點等標示要蓋在出口上面時，設比這個大的值）
    private let exitZPriority: MKAnnotationViewZPriority
    private(set) var isShown = false
    /// 目前地圖上的出口標示（只放畫面附近車站的，全台幾千個出口不會一次都加到地圖上）
    private var annotationsByStation: [Int: [StationExitAnnotation]] = [:]
    private let mallAnnotations: [StationExitAnnotation]
    private var visibleMallExits: Set<Int> = []
    private var annotations: [StationExitAnnotation] {
        annotationsByStation.values.flatMap { $0 } + visibleMallExits.sorted().map { mallAnnotations[$0] }
    }
    private let stationNames: Set<String>

    init(stations: [Station], stationDots: [MKOverlay], exitZPriority: MKAnnotationViewZPriority = StationExitLayer.defaultExitZPriority,
         showsStationBody: Bool = true, showsUndergroundMalls: Bool = true) {
        self.stations = stations
        self.stationDots = stationDots
        self.exitZPriority = exitZPriority
        self.stationNames = Set(stations.map(\.name))
        mallAnnotations = (showsUndergroundMalls ? UndergroundMall.bundled : []).flatMap { mall in
            mall.exits.map {
                StationExitAnnotation(exit: $0, station: mall.name, zPriority: exitZPriority, mallShortName: mall.shortName)
            }
        }
        overlays = showsStationBody ? Self.bodyOverlays(for: stations.map(\.plan)) : []
    }

    /// 出口標示預設的前後順序：在站名之上、YouBike 站點（`.defaultUnselected`）之下
    nonisolated static let defaultExitZPriority = MKAnnotationViewZPriority(rawValue: 300)

    /// 在地圖上註冊出口標示的 view
    static func register(on map: MKMapView) {
        map.register(StationExitAnnotationView.self, forAnnotationViewWithReuseIdentifier: StationExitAnnotationView.reuseID)
    }

    // MARK: 資料

    /// 從地圖上的車站點找出有站體資料的車站。`key` 回傳車站的 `StationExits.key`（不是站名主要點的回傳 nil）
    static func stations<T>(from items: [T], key: (T) -> String?, nameID: (T) -> String, name: (T) -> String,
                            point: (T) -> GeoPoint) -> [Station] {
        let byKey = StationExitData.bundledByKey
        guard !byKey.isEmpty else { return [] }
        return items.compactMap { item in
            guard let k = key(item), let data = byKey[k] else { return nil }
            let p = point(item)
            return Station(nameID: nameID(item), name: name(item), point: p, plan: StationExitPlan(station: data, center: p))
        }
    }

    /// 這個鍵的車站有沒有站體資料（決定車站圓點要不要另外放一組）
    nonisolated static func hasExits(key: String?) -> Bool {
        guard let key else { return false }
        return StationExitData.bundledByKey[key] != nil
    }

    func hasStation(named name: String) -> Bool { stationNames.contains(name) }

    /// 站體：先畫一層外框色、稍粗的形狀，再把同樣的形狀用底色蓋上去，大廳和通道合成一塊，只留外圍的框線
    private static func bodyOverlays(for plans: [StationExitPlan]) -> [MKOverlay] {
        let shapes = plans.flatMap { plan in
            (plan.concourses + plan.passages).map { ring in
                let coords = ring.map(\.coordinate)
                return MKPolygon(coordinates: coords, count: coords.count)
            }
        }
        var overlays: [MKOverlay] = []
        if !shapes.isEmpty {
            let outline = StyledMultiPolygon(shapes)
            outline.fillColor = StationExitStyle.outline
            outline.strokeColor = StationExitStyle.outline
            outline.lineWidth = 3
            let fill = StyledMultiPolygon(shapes)
            fill.fillColor = StationExitStyle.fill
            overlays += [outline, fill]
        }
        let footprints = plans.flatMap(\.footprints)
        guard !footprints.isEmpty else { return overlays }
        let fill = StyledMultiPolygon(footprints.map { footprint in
            let coords = footprint.ring.map(\.coordinate)
            return MKPolygon(coordinates: coords, count: coords.count)
        })
        fill.fillColor = UIColor(red: 1, green: 0.84, blue: 0, alpha: 1)
        overlays.append(fill)
        for style in [StationFootprint.Edge.solid, .dashed] {
            let lines = footprints.flatMap { $0.lines(for: style) }.map { line in
                let coords = line.map(\.coordinate)
                return MKPolyline(coordinates: coords, count: coords.count)
            }
            guard !lines.isEmpty else { continue }
            let border = StationBorderOverlay(lines)
            border.isDashed = style == .dashed
            overlays.append(border)
        }
        return overlays
    }

    // MARK: 圖層

    /// 站體、有站體的車站圓點目前該有的透明度；不是這裡管的圖層回傳 nil
    func alpha(for overlay: MKOverlay) -> CGFloat? {
        if overlays.contains(where: { $0 === overlay }) { return isShown ? 1 : 0 }
        if stationDots.contains(where: { $0 === overlay }) { return isShown ? 0 : 1 }
        return nil
    }

    /// 站體的 renderer（不是站體回傳 nil）
    func renderer(for overlay: MKOverlay) -> MKOverlayRenderer? {
        guard overlays.contains(where: { $0 === overlay }) else { return nil }
        if let border = overlay as? StationBorderOverlay {
            let r = MKMultiPolylineRenderer(multiPolyline: border)
            r.strokeColor = UIColor(red: 0.89, green: 0.08, blue: 0.06, alpha: 1)
            r.lineWidth = StationExitStyle.officialBorderWidth
            r.lineJoin = .round
            r.lineCap = .butt
            if border.isDashed { r.lineDashPattern = [5, 4] }
            r.alpha = isShown ? 1 : 0
            return r
        }
        guard let shape = overlay as? StyledMultiPolygon else { return nil }
        let r = MKMultiPolygonRenderer(multiPolygon: shape)
        r.fillColor = shape.fillColor
        r.strokeColor = shape.strokeColor
        r.lineWidth = shape.lineWidth
        r.lineJoin = .round
        r.alpha = isShown ? 1 : 0
        return r
    }

    // MARK: 顯示

    static func metersPerPoint(on map: MKMapView) -> Double {
        guard map.bounds.width > 0 else { return .infinity }
        let region = map.region
        let west = CLLocation(latitude: region.center.latitude, longitude: region.center.longitude - region.span.longitudeDelta / 2)
        let east = CLLocation(latitude: region.center.latitude, longitude: region.center.longitude + region.span.longitudeDelta / 2)
        return west.distance(from: east) / map.bounds.width
    }

    /// 地圖停下來時呼叫：依比例尺顯示／隱藏站體與出口，再決定出口文字的寫法。
    /// `enabled` 為 false（例如 YouBike 地圖的「標準」模式沒有畫車站）時一律收起來。
    /// 回傳出口文字在畫面上的範圍（站名要避開）
    @discardableResult
    func update(on map: MKMapView, enabled: Bool = true) -> [CGRect] {
        setVisible(enabled && (!stations.isEmpty || !mallAnnotations.isEmpty)
                   && Self.metersPerPoint(on: map) <= Self.metersPerPoint, on: map)
        syncAnnotations(on: map)
        return layoutLabels(on: map)
    }

    /// 地圖上的圖層、標註都被拿掉時（換路網、換底圖）呼叫：狀態回到「沒有畫出站體」
    func reset(on map: MKMapView) {
        let old = annotations
        if !old.isEmpty { map.removeAnnotations(old) }
        annotationsByStation = [:]
        visibleMallExits = []
        isShown = false
    }

    private func setVisible(_ visible: Bool, on map: MKMapView) {
        guard visible != isShown else { return }
        isShown = visible
        for overlay in overlays + stationDots {
            guard let renderer = map.renderer(for: overlay), let alpha = alpha(for: overlay) else { continue }
            renderer.alpha = alpha
            renderer.setNeedsDisplay()
        }
    }

    /// 畫出站體時，只放畫面（往外多半個畫面）裡車站的出口標示；移到別處時增減
    private func syncAnnotations(on map: MKMapView) {
        let visible = map.visibleMapRect
        let area = visible.insetBy(dx: -visible.width / 2, dy: -visible.height / 2)
        let wanted = isShown ? Set(stations.indices.filter { area.contains(MKMapPoint(stations[$0].point.coordinate)) }) : []
        // 地下街可橫跨多站，依各出口本身的座標載入。
        let wantedMallExits = isShown ? Set(mallAnnotations.indices.filter {
            area.contains(MKMapPoint(mallAnnotations[$0].coordinate))
        }) : []
        let current = Set(annotationsByStation.keys)
        let removed = current.subtracting(wanted).flatMap { annotationsByStation.removeValue(forKey: $0) ?? [] }
            + visibleMallExits.subtracting(wantedMallExits).map { mallAnnotations[$0] }
        var added = wantedMallExits.subtracting(visibleMallExits).sorted().map { mallAnnotations[$0] }
        visibleMallExits = wantedMallExits
        for i in wanted.subtracting(current) {
            let list = stations[i].plan.exits.map {
                StationExitAnnotation(exit: $0, station: stations[i].name, zPriority: exitZPriority)
            }
            annotationsByStation[i] = list
            added += list
        }
        if !removed.isEmpty { map.removeAnnotations(removed) }
        if !added.isEmpty { map.addAnnotations(added) }
    }

    /// 出口文字的寫法：畫面上的出口用「出口1」寫會有任兩個重疊時，全部改寫圈號（①②③），
    /// 同一個畫面不會兩種寫法混在一起。回傳出口文字在畫面上的範圍
    private func layoutLabels(on map: MKMapView) -> [CGRect] {
        let annotations = self.annotations
        guard !annotations.isEmpty else { return [] }
        let area = map.bounds.insetBy(dx: -60, dy: -60)
        func rect(_ a: StationExitAnnotation, compact: Bool) -> CGRect {
            let p = map.convert(a.coordinate, toPointTo: map)
            return StationExitAnnotationView.contentRect(at: p, text: a.label(compact: compact))
        }
        let full = annotations.map { rect($0, compact: false).insetBy(dx: -1, dy: 0) }.filter { area.intersects($0) }
        let compact = full.indices.contains { i in full.indices.contains { j in j > i && full[i].intersects(full[j]) } }
        for a in annotations where a.isCompact != compact {
            a.isCompact = compact
            (map.view(for: a) as? StationExitAnnotationView)?.configure(a)
        }
        return annotations.map { rect($0, compact: compact) }
    }

    // MARK: 站名

    /// 畫出站體的車站：站名一定要顯示，位置自己找——先放在車站點正中間（站體上），
    /// 會壓到出口文字或其他標示時，再往下、上、右、左、斜角一圈一圈往外找空位；都找不到就放正中間。
    /// 回傳每個車站（`Station.nameID`）站名中心相對車站點的位移與畫面範圍；沒有畫出站體時是空的
    func placeNames(on map: MKMapView, avoiding obstacles: [CGRect]) -> [String: (offset: CGPoint, rect: CGRect)] {
        guard isShown else { return [:] }
        var result: [String: (offset: CGPoint, rect: CGRect)] = [:]
        var taken = obstacles
        let area = map.bounds.insetBy(dx: -60, dy: -60)
        let directions: [CGPoint] = [[0, 1], [0, -1], [1, 0], [-1, 0], [1, 1], [-1, 1], [1, -1], [-1, -1]]
            .map { CGPoint(x: $0[0], y: $0[1]) }
        for st in stations {
            let p = map.convert(st.point.coordinate, toPointTo: map)
            guard area.contains(p) else { continue }
            let size = StationNameStyle.labelSize(st.name)
            func rect(_ o: CGPoint) -> CGRect {
                CGRect(x: p.x + o.x - size.width / 2, y: p.y + o.y - size.height / 2, width: size.width, height: size.height)
            }
            var offsets = [CGPoint.zero]
            for ring in 1...6 {
                let r = CGFloat(ring)
                offsets += directions.map { CGPoint(x: $0.x * (size.width / 2 + 6) * r, y: $0.y * (size.height + 2) * r) }
            }
            let offset = offsets.first { o in !taken.contains { $0.intersects(rect(o).insetBy(dx: -2, dy: -1)) } } ?? .zero
            let r = rect(offset)
            taken.append(r)
            result[st.nameID] = (offset, r)
        }
        return result
    }

    // MARK: 標註

    func view(for annotation: MKAnnotation, on map: MKMapView) -> MKAnnotationView? {
        guard let a = annotation as? StationExitAnnotation else { return nil }
        let view = map.dequeueReusableAnnotationView(withIdentifier: StationExitAnnotationView.reuseID, for: a)
        (view as? StationExitAnnotationView)?.configure(a)
        return view
    }
}

/// 站體與出口的配色：大廳、通道用黃底橘框（同捷運站內的車站位置圖），出口文字用紅字
enum StationExitStyle {
    static let officialBorderWidth: CGFloat = 1.25
    static let fill = UIColor(red: 1.0, green: 0.82, blue: 0.24, alpha: 1)
    static let outline = UIColor(red: 0.86, green: 0.52, blue: 0.05, alpha: 1)
    static let text = UIColor(red: 0.84, green: 0.12, blue: 0.10, alpha: 1)
    static let mallText = UIColor(red: 0.44, green: 0.21, blue: 0.64, alpha: 1)
}

/// 帶填色、框線樣式的多邊形
final class StyledMultiPolygon: MKMultiPolygon {
    var fillColor: UIColor?
    var strokeColor: UIColor?
    var lineWidth: CGFloat = 0
}

private final class StationBorderOverlay: MKMultiPolyline {
    var isDashed = false
}

final class StationExitAnnotation: NSObject, MKAnnotation {
    let exit: StationExit
    let station: String
    let zPriority: MKAnnotationViewZPriority
    let mallShortName: String?
    /// 畫面上的出口太擠：只寫圈號編號（③）
    var isCompact = false
    var coordinate: CLLocationCoordinate2D { exit.location.coordinate }
    var title: String? {
        if mallShortName != nil { return "\(station) \(exit.ref) 號出口" }
        return StationExitAnnotationView.isNumbered(exit.ref) ? "\(station)站 \(exit.ref) 號出口" : "\(station)站 \(exit.ref)"
    }

    func label(compact: Bool) -> String {
        if let mallShortName {
            // 跟車站出口同一套縮寫：純數字編號平常寫「東區街9」，擠的時候改圈號（⑨，紫色跟紅色的車站出口分得開）
            guard Int(exit.ref) != nil else { return exit.ref }
            return compact ? StationExitAnnotationView.text(exit.ref, compact: true) : "\(mallShortName)\(exit.ref)"
        }
        return StationExitAnnotationView.text(exit.ref, compact: compact)
    }

    init(exit: StationExit, station: String, zPriority: MKAnnotationViewZPriority, mallShortName: String? = nil) {
        self.exit = exit
        self.station = station
        self.zPriority = zPriority
        self.mallShortName = mallShortName
    }
}

/// 出口圓點置於座標上，紅字或圈號顯示在圓點上方。
final class StationExitAnnotationView: MKAnnotationView {
    static let reuseID = "stationExit"
    static let font = UIFont.systemFont(ofSize: 13, weight: .heavy)
    private static let dotSize: CGFloat = 8
    private static let dotGap: CGFloat = 2
    private let dot = UIView()
    private let halo = UILabel()
    private let label = UILabel()

    /// 出口是編號（「1」「M3」「2A」）還是名稱（臺鐵「前站」「後站出口」）
    static func isNumbered(_ ref: String) -> Bool {
        ref.range(of: #"^[A-Za-z]?[0-9]{1,2}[A-Za-z]?$"#, options: .regularExpression) != nil
    }

    /// 編號：「出口1」，擠的時候縮寫成圈號數字（③），跟旁邊的「出口2」才不會連成「出口23」；沒有圈號的編號（如 M3）照原樣。
    /// 名稱（臺鐵「前站」）兩種情況都照原名
    static func text(_ ref: String, compact: Bool) -> String {
        guard isNumbered(ref) else { return ref }
        guard compact else { return "出口\(ref)" }
        guard let n = Int(ref), (1...20).contains(n), let circled = UnicodeScalar(0x2460 + n - 1) else { return ref }
        return String(Character(circled))
    }

    private static func labelSize(_ text: String) -> CGSize {
        let t = (text as NSString).size(withAttributes: [.font: font])
        return CGSize(width: ceil(t.width) + 4, height: ceil(t.height) + 2)
    }

    /// 地圖座標對齊圓心，避讓範圍包含文字和圓點。
    static func contentRect(at point: CGPoint, text: String) -> CGRect {
        let label = labelSize(text)
        let width = max(label.width, dotSize)
        return CGRect(x: point.x - width / 2, y: point.y - dotSize / 2 - dotGap - label.height,
                      width: width, height: label.height + dotGap + dotSize)
    }

    override init(annotation: MKAnnotation?, reuseIdentifier: String?) {
        super.init(annotation: annotation, reuseIdentifier: reuseIdentifier)
        canShowCallout = false
        isUserInteractionEnabled = false
        displayPriority = .required
        collisionMode = .rectangle
        for l in [halo, label] {
            l.textAlignment = .center
            addSubview(l)
        }
        dot.layer.cornerRadius = Self.dotSize / 2
        dot.layer.borderWidth = 1
        dot.layer.borderColor = UIColor.white.cgColor
        addSubview(dot)
    }

    required init?(coder: NSCoder) { fatalError("init(coder:) has not been implemented") }

    func configure(_ a: StationExitAnnotation) {
        let text = a.label(compact: a.isCompact)
        let size = Self.labelSize(text)
        let color = a.mallShortName == nil ? StationExitStyle.text : StationExitStyle.mallText
        label.attributedText = NSAttributedString(string: text, attributes: [.font: Self.font, .foregroundColor: color])
        dot.backgroundColor = color
        halo.attributedText = NSAttributedString(string: text, attributes: [
            .font: Self.font, .foregroundColor: UIColor.white, .strokeColor: UIColor.white, .strokeWidth: 22,
        ])
        let content = Self.contentRect(at: .zero, text: text)
        frame.size = content.size
        label.frame = CGRect(x: (content.width - size.width) / 2, y: 0, width: size.width, height: size.height)
        halo.frame = label.frame
        dot.frame = CGRect(x: (content.width - Self.dotSize) / 2, y: size.height + Self.dotGap,
                           width: Self.dotSize, height: Self.dotSize)
        centerOffset = CGPoint(x: content.midX, y: content.midY)
        zPriority = a.zPriority
        accessibilityLabel = a.title
    }
}
