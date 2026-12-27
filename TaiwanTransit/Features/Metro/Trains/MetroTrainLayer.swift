import SwiftUI
import MapKit

/// 捷運地圖上行駛中的列車，照實際的行車時間沿著軌道前進。由地圖右上角的按鈕開關（`isEnabled`），
/// 開著時不管地圖縮到多小都顯示，關掉時放到多大都不顯示。
///
/// - 臺北捷運、環狀線：北捷 API 的各站到站倒數，每 15 秒更新一次（見 `MetroLiveSolver`）
/// - 機場捷運、高雄捷運與輕軌、淡海／安坑輕軌、三鶯線：TDX 逐站時刻表（見 `MetroTimetableSolver`）
/// - 臺北捷運（環狀線除外）的車身上每節車廂一個點，顏色是擁擠程度（見 `MetroTrainCrowding`）
/// - 台中捷運、貓空纜車沒有公開的即時資料與逐站時刻表，不畫
///
/// 使用方式：地圖停下來時呼叫 `update(on:)`，地圖收掉時呼叫 `stop()`。只有開著、而且畫面裡有路線時才查資料與動畫。
@MainActor
final class MetroTrainLayer {
    /// 放大到每點這麼多公尺以內時列車是原本的大小（士林、芝山兩站同時在畫面上時約 3），再縮小就跟著變小
    static let fullSizeMetersPerPoint = 4.5
    /// 縮到整個路網時列車最小縮成幾倍，還看得出位置與方向
    static let minScale = 0.45
    /// 北捷倒數每 15 秒更新一次
    static let refreshInterval: TimeInterval = 15
    /// 即時資料中斷這麼久就收起列車，不再推算
    static let staleLimit: TimeInterval = 90
    /// 時刻表下載失敗後多久再試
    static let retryInterval: TimeInterval = 60
    /// 擁擠度這麼久沒更新成功就不顯示
    static let crowdingStaleLimit: TimeInterval = 180

    private weak var map: MKMapView?
    private let systems: [MetroSystem]
    private let trtcConfigured: Bool
    private var lines: [MetroTrainLine] = []
    private var bounds: [String: MKMapRect] = [:]
    private var tracks: [String: MetroTrack] = [:]
    /// 畫面裡有軌道的路線
    private var visible: Set<String> = []

    private var trackers: [String: MetroTrainTracker] = [:]
    private var lastLive: Date?
    private var lastLiveAttempt: Date?
    private var crowding: (date: Date, value: TRTCRaw.Crowding)?
    private var crowdingMatcher: [String: MetroTrainCrowding] = [:]
    /// 列車 → 各車廂擁擠度（從車頭起排）
    private var cars: [String: [Int]] = [:]
    /// 路線 → 今天的列車（`day`：營運日的零點）
    private var schedules: [String: (day: Date, trains: [MetroTrainLine.ScheduledTrain])] = [:]
    private var scheduleAttempts: [String: Date] = [:]

    private var annotations: [String: MetroTrainAnnotation] = [:]
    private var displayLink: CADisplayLink?
    private var prepareTask: Task<Void, Never>?
    private var refreshTask: Task<Void, Never>?
    private(set) var isActive = false
    /// 使用者開啟了列車位置
    private(set) var isEnabled: Bool
    private var scale = 1.0

    init(systems: [MetroSystem], isEnabled: Bool, trtcConfigured: Bool = TRTCClient.shared.isConfigured) {
        self.systems = systems
        self.isEnabled = isEnabled
        self.trtcConfigured = trtcConfigured
    }

    static func register(on map: MKMapView) {
        map.register(MetroTrainAnnotationView.self, forAnnotationViewWithReuseIdentifier: MetroTrainAnnotationView.reuseID)
    }

    // MARK: 開始、停止

    func setEnabled(_ enabled: Bool, on map: MKMapView) {
        guard isEnabled != enabled else { return }
        isEnabled = enabled
        update(on: map)
    }

    /// 地圖每點幾公尺 → 列車縮成幾倍
    static func scale(atMetersPerPoint metersPerPoint: Double) -> Double {
        min(max(pow(fullSizeMetersPerPoint / metersPerPoint, 0.42), minScale), 1)
    }

    func update(on map: MKMapView) {
        self.map = map
        guard isEnabled else {
            stop()
            return
        }
        isActive = true
        scale = Self.scale(atMetersPerPoint: StationExitLayer.metersPerPoint(on: map))
        prepare()
        updateVisibleLines()
        if displayLink == nil {
            let link = CADisplayLink(target: WeakTarget(self), selector: #selector(WeakTarget.step))
            // 列車在畫面上每秒只移動幾點，每秒 30 次就很順
            link.preferredFrameRateRange = CAFrameRateRange(minimum: 10, maximum: 30, preferred: 30)
            link.add(to: .main, forMode: .common)
            displayLink = link
        }
        if refreshTask == nil {
            refreshTask = Task { [weak self] in
                while !Task.isCancelled {
                    await self?.refreshIfNeeded()
                    try? await Task.sleep(for: .seconds(1))
                }
            }
        }
    }

    func stop() {
        isActive = false
        displayLink?.invalidate()
        displayLink = nil
        refreshTask?.cancel()
        refreshTask = nil
        if let map, !annotations.isEmpty { map.removeAnnotations(Array(annotations.values)) }
        annotations = [:]
    }

    /// 第一次開啟時才接軌道（在背景算）
    private func prepare() {
        guard prepareTask == nil else { return }
        let systems = systems, trtc = trtcConfigured
        prepareTask = Task { [weak self] in
            let lines = await Task.detached(priority: .userInitiated) {
                systems.flatMap { system in system.lines.compactMap { MetroTrainLine(line: $0, system: system, trtcConfigured: trtc) } }
            }.value
            guard let self else { return }
            self.lines = lines
            for line in lines {
                for track in line.tracks { self.tracks[track.id] = track }
                self.bounds[line.id] = line.tracks.reduce(MKMapRect.null) { $0.union($1.path.bounds) }
            }
            self.updateVisibleLines()
        }
    }

    private func updateVisibleLines() {
        guard let map else { return }
        let rect = map.visibleMapRect
        visible = Set(lines.filter { bounds[$0.id]?.intersects(rect) ?? false }.map(\.id))
    }

    // MARK: 資料

    private func refreshIfNeeded() async {
        // 切到別的分頁、App 在背景時不查
        guard isActive, map?.window != nil, UIApplication.shared.applicationState == .active else { return }
        let now = Date()
        let needed = lines.filter { visible.contains($0.id) }
        if needed.contains(where: { $0.source == .live }), now.timeIntervalSince(lastLiveAttempt ?? .distantPast) >= Self.refreshInterval {
            lastLiveAttempt = now
            async let crowdingResult = TRTCClient.shared.crowdingInfo()
            if let snapshot = try? await TRTCClient.shared.trackInfo() { apply(snapshot) }
            // 擁擠度抓不到不影響列車位置
            if let value = try? await crowdingResult { crowding = (Date(), value) }
            updateCrowding()
        }
        for line in needed {
            guard case .timetable(let op) = line.source, TDXCredentialsStore.hasCredentials else { continue }
            let day = MetroTrainLine.serviceDay(at: now).midnight
            guard schedules[line.id]?.day != day, now.timeIntervalSince(scheduleAttempts[line.id] ?? .distantPast) >= Self.retryInterval else { continue }
            scheduleAttempts[line.id] = now
            guard let raw = try? await MetroTrainLine.timetable(lineID: line.line.id, operator: op, now: now) else { continue }
            let trains = await Task.detached(priority: .userInitiated) { line.scheduledTrains(from: raw, now: now) }.value
            schedules[line.id] = (day, trains)
        }
    }

    /// 倒數一次給全路網：所有即時路線一起更新，移動地圖時馬上就有車
    private func apply(_ snapshot: TRTCRaw.TrackSnapshot) {
        let now = Date()
        // 中斷太久：不接續舊的位置
        if let lastLive, now.timeIntervalSince(lastLive) > Self.staleLimit { trackers = [:] }
        lastLive = now
        for line in lines where line.source == .live {
            let tracker = trackers[line.id] ?? MetroTrainTracker()
            trackers[line.id] = tracker
            tracker.update(line.observations(from: snapshot, now: now), now: now.timeIntervalSinceReferenceDate)
        }
    }

    private func updateCrowding() {
        let now = Date()
        guard let crowding, now.timeIntervalSince(crowding.date) <= Self.crowdingStaleLimit else {
            cars = [:]
            return
        }
        var result: [String: [Int]] = [:]
        for line in lines where line.source == .live {
            let trains = (trackers[line.id]?.trains ?? []).compactMap { train -> MetroTrainCrowding.Train? in
                let parts = train.group.split(separator: ">", maxSplits: 1).map(String.init)
                guard parts.count == 2, let track = tracks[parts[0]] else { return nil }
                return .init(id: "\(line.id)#\(train.id)", number: train.number, plan: train.plan, track: track, destination: parts[1])
            }
            result.merge(crowdingMatcher[line.id, default: .init()].cars(for: trains, crowding: crowding.value, system: line.system, now: now)) { $1 }
        }
        cars = result
    }

    // MARK: 動畫

    private struct Shown {
        var id: String
        var group: String
        var meters: Double
        var forward: Bool
    }

    private func trains(at now: Date) -> [Shown] {
        let t = now.timeIntervalSinceReferenceDate
        let liveIsFresh = lastLive.map { now.timeIntervalSince($0) <= Self.staleLimit } ?? false
        func forward(_ plan: MetroTrainPlan) -> Bool { (plan.stops.last?.meters ?? 0) >= (plan.stops.first?.meters ?? 0) }
        return lines.filter { visible.contains($0.id) }.flatMap { line -> [Shown] in
            if line.source == .live {
                guard liveIsFresh, let tracker = trackers[line.id] else { return [] }
                return tracker.positions(at: t).map {
                    Shown(id: "\(line.id)#\($0.train.id)", group: $0.train.group, meters: $0.meters, forward: forward($0.train.plan))
                }
            }
            return (schedules[line.id]?.trains ?? []).enumerated().filter { $0.element.plan.isRunning(at: t) }.map { i, train in
                Shown(id: "\(line.id)#\(i)", group: train.group, meters: train.plan.position(at: t), forward: forward(train.plan))
            }
        }
    }

    fileprivate func step() {
        guard let map, map.window != nil else { return }
        // 畫面外多留一點，移動地圖時車已經在那裡
        let rect = map.visibleMapRect.insetBy(dx: -map.visibleMapRect.width * 0.2, dy: -map.visibleMapRect.height * 0.2)
        // 在螢幕上移動不到這麼多（地圖點）就不必更新位置：縮小時上百班車也不費力
        let step = map.bounds.width > 0 ? map.visibleMapRect.width / map.bounds.width * 0.2 : 0
        var keep: [String: MetroTrainAnnotation] = [:]
        var added: [MetroTrainAnnotation] = []
        for train in trains(at: Date()) {
            let parts = train.group.split(separator: ">", maxSplits: 1).map(String.init)
            guard parts.count == 2, let track = tracks[parts[0]] else { continue }
            let s = train.meters / track.path.metersPerMapPoint
            let point = track.path.point(at: s)
            guard rect.contains(point) else { continue }
            var bearing = track.path.bearing(at: s, window: 25 / track.path.metersPerMapPoint) ?? 0
            if !train.forward { bearing += 180 }
            let annotation: MetroTrainAnnotation
            if let old = annotations[train.id] {
                annotation = old
                if hypot(annotation.point.x - point.x, annotation.point.y - point.y) >= step {
                    annotation.point = point
                    annotation.coordinate = point.coordinate
                }
            } else {
                annotation = MetroTrainAnnotation(point: point, color: UIColor(Color(lineColor: track.color)),
                                                  title: "\(track.lineName)列車，往\(parts[1])")
                added.append(annotation)
            }
            annotation.bearing = bearing
            annotation.scale = scale
            annotation.cars = cars[train.id] ?? []
            keep[train.id] = annotation
            if let view = map.view(for: annotation) as? MetroTrainAnnotationView {
                view.show(cars: annotation.cars)
                view.turn(to: bearing - map.camera.heading, scale: scale)
            }
        }
        let removed = annotations.filter { keep[$0.key] == nil }.map(\.value)
        annotations = keep
        if !removed.isEmpty { map.removeAnnotations(removed) }
        if !added.isEmpty { map.addAnnotations(added) }
    }

    /// `CADisplayLink` 會抓住 target，用弱參考避免地圖收掉後還留著
    private final class WeakTarget: NSObject {
        weak var layer: MetroTrainLayer?
        init(_ layer: MetroTrainLayer) { self.layer = layer }
        @MainActor @objc func step(_ link: CADisplayLink) {
            if let layer { layer.step() } else { link.invalidate() }
        }
    }
}

// MARK: - 標註

final class MetroTrainAnnotation: NSObject, MKAnnotation {
    @objc dynamic var coordinate: CLLocationCoordinate2D
    let color: UIColor
    let title: String?
    /// 行駛方向（正北 0、順時針）
    var bearing: Double = 0
    /// 縮小地圖時跟著變小
    var scale: Double = 1
    /// 各車廂擁擠度（從車頭起排），沒有資料時是空的
    var cars: [Int] = []
    /// 目前畫在哪裡
    fileprivate var point: MKMapPoint

    init(point: MKMapPoint, color: UIColor, title: String) {
        self.point = point
        coordinate = point.coordinate
        self.color = color
        self.title = title
    }

    @MainActor
    func view(on map: MKMapView) -> MKAnnotationView {
        let view = map.dequeueReusableAnnotationView(withIdentifier: MetroTrainAnnotationView.reuseID, for: self)
        if let view = view as? MetroTrainAnnotationView {
            view.configure(self)
            view.turn(to: bearing - map.camera.heading, scale: scale)
        }
        return view
    }
}

/// 從上往下看的列車：路線色車身、白框，車頭有擋風玻璃。靠行駛方向的右側，對向兩班車交會時並排、不會疊在一起。
/// 有擁擠度資料時，車身上每節車廂一個有色圓點，從車頭排到車尾。
final class MetroTrainAnnotationView: MKAnnotationView {
    static let reuseID = "metroTrain"
    /// 沒有擁擠度資料時的車身
    static let body = CGSize(width: 10, height: 28)
    /// 車廂圓點的直徑、間隔，以及車頭（擋風玻璃）佔的長度
    static let dot: CGFloat = 5
    static let dotSpacing: CGFloat = 6
    static let nose: CGFloat = 7.5
    /// 車身中心離軌道中心多遠（右側）
    static let sideOffset: CGFloat = 5.5

    private let train = CAShapeLayer()
    private let windshield = CAShapeLayer()
    private var dots: [CAShapeLayer] = []
    private var cars: [Int]?
    private var angle: Double?
    private var scale = 1.0

    override init(annotation: MKAnnotation?, reuseIdentifier: String?) {
        super.init(annotation: annotation, reuseIdentifier: reuseIdentifier)
        let side = Self.length(cars: 6) + Self.sideOffset * 2
        frame = CGRect(x: 0, y: 0, width: side, height: side)
        canShowCallout = false
        isEnabled = false
        isUserInteractionEnabled = false
        displayPriority = .required
        collisionMode = .none
        zPriority = MapMarkerLevel.metroTrain
        isAccessibilityElement = true

        train.frame = bounds
        train.strokeColor = UIColor.white.cgColor
        train.lineWidth = 1.5
        train.shadowColor = UIColor.black.cgColor
        train.shadowOpacity = 0.35
        train.shadowRadius = 1.5
        train.shadowOffset = .zero
        windshield.fillColor = UIColor.white.cgColor
        train.addSublayer(windshield)
        layer.addSublayer(train)
        show(cars: [])
    }

    static func length(cars: Int) -> CGFloat {
        cars == 0 ? body.height : nose + CGFloat(cars) * dotSpacing + 1.5
    }

    /// 車身長度跟著車廂數（文湖線 4 節、其他 6 節），每節一個擁擠度圓點
    func show(cars: [Int]) {
        guard self.cars != cars else { return }
        self.cars = cars
        updateAccessibility()
        CATransaction.begin()
        CATransaction.setDisableActions(true)
        defer { CATransaction.commit() }
        let length = Self.length(cars: cars.count)
        let rect = CGRect(x: bounds.midX + Self.sideOffset - Self.body.width / 2, y: bounds.midY - length / 2,
                          width: Self.body.width, height: length)
        train.path = UIBezierPath(roundedRect: rect, cornerRadius: 4).cgPath
        train.shadowPath = train.path
        windshield.path = UIBezierPath(roundedRect: CGRect(x: rect.minX + 2.2, y: rect.minY + 2.5, width: rect.width - 4.4, height: 3.5),
                                       cornerRadius: 1.2).cgPath
        dots.forEach { $0.removeFromSuperlayer() }
        dots = cars.enumerated().map { i, level in
            let dot = CAShapeLayer()
            let y = rect.minY + Self.nose + CGFloat(i) * Self.dotSpacing
            dot.path = UIBezierPath(ovalIn: CGRect(x: rect.midX - Self.dot / 2, y: y, width: Self.dot, height: Self.dot)).cgPath
            dot.fillColor = MetroTrainCrowding.color(level).cgColor
            // 白邊：綠線上的綠點、黃線上的黃點也看得出來
            dot.strokeColor = UIColor.white.cgColor
            dot.lineWidth = 0.8
            train.addSublayer(dot)
            return dot
        }
    }

    private func updateAccessibility() {
        let title = (annotation as? MetroTrainAnnotation)?.title
        let levels = (cars ?? []).enumerated().map { "第\($0.offset + 1)節\(MetroCrowdingBar.title($0.element))" }
        accessibilityLabel = ([title].compactMap { $0 } + (levels.isEmpty ? [] : ["從車頭起" + levels.joined(separator: "、")])).joined(separator: "，")
    }

    required init?(coder: NSCoder) { fatalError("init(coder:) has not been implemented") }

    override func prepareForReuse() {
        super.prepareForReuse()
        angle = nil
    }

    func configure(_ a: MetroTrainAnnotation) {
        train.fillColor = a.color.cgColor
        show(cars: a.cars)
        updateAccessibility()
    }

    /// 車頭在螢幕上的方向（正上方 0、順時針，度）
    func turn(to degrees: Double, scale: Double) {
        if let angle, abs(angle - degrees) < 0.5, self.scale == scale { return }
        angle = degrees
        self.scale = scale
        CATransaction.begin()
        CATransaction.setDisableActions(true)
        train.transform = CATransform3DScale(CATransform3DMakeRotation(degrees * .pi / 180, 0, 0, 1), scale, scale, 1)
        CATransaction.commit()
    }
}
