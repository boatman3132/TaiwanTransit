import SwiftUI
import MapKit

/// 路線動態：上方地圖（路線、站牌、公車位置），下方可拖曳的站牌時刻表。
///
/// 時刻表只有兩段高度：
/// - 第一段：只露出已定位（或離使用者最近）的那一站
/// - 第二段（預設）：露出 5 站，定位的站在第 3 列
/// 地圖會把定位的站放在時刻表上方露出區域的中間。
struct RouteDetailView: View {
    @Environment(ReminderManager.self) private var reminders
    @Environment(FavoritesStore.self) private var favorites
    @Environment(AppRouter.self) private var router
    @Environment(\.theme) private var theme
    @Environment(\.dismiss) private var dismiss
    @Environment(LocationManager.self) private var location
    /// 離開 App 再回來的次數：每次回來都重新開始更新（立刻查一次）
    @State private var foregroundCount = 0

    @State private var model: RouteDetailViewModel
    @State private var detent: SheetDetent = .half
    /// 要地圖移到哪裡（由 RouteMapView 執行）
    @State private var cameraRequest: RouteCameraRequest?
    @State private var selectedStop: BusStop?
    @State private var showInfo = false
    /// 時刻表標題列（路線名稱＋方向分頁）的實際高度
    @State private var headerHeight: CGFloat = 76
    /// 畫面大小與安全區，用來算出地圖露出的範圍
    @State private var viewport = Viewport()
    /// 要時刻表捲到定位的站
    @State private var scrollRequest: ScrollRequest?
    /// 已經自動定位過最近的站（只做一次）
    @State private var didAutoLocate = false
    /// 長按站點時的震動回饋
    @State private var longPressFeedback = 0
    /// 地圖目前的鏡頭（只有公車圖層讀取，移動地圖時不會重畫整個畫面）
    @State private var mapTracker = MapCameraTracker()
    /// 時刻表內容的總高度（拖曳抽屜時，定位的站不要被推過列表底端）
    @State private var listContentHeight: CGFloat = 0
    /// 時刻表目前的捲動位置是依哪一段抽屜高度排的（定位的站在那個高度的正中間）。
    /// 抽屜移動中只用位移補差距；停穩後才真的捲動並改成目前段位。
    @State private var scrolledDetent: SheetDetent = .half
    /// 抽屜停穩後把位移換成真正的捲動
    @State private var settleTask: Task<Void, Never>?
    /// 左右滑動換方向：時刻表跟著手指的水平位移
    @State private var swipeOffset: CGFloat = 0
    /// 這次拖曳是左右滑（換方向）還是上下捲動：拖曳開始時決定一次
    @State private var swipeAxis: Axis?
    @GestureState private var swipeActive = false
    /// 左右滑換方向：已放手、預覽蓋在上面，底下的列表正在換方向並捲到定位的站
    @State private var swipeSwitching = false
    /// 左右滑時貼在目前列表旁邊的另一個方向
    @State private var swipePreview: SwipePreview?

    private struct SwipePreview: Equatable {
        var index: Int
        var focusID: String?
        /// 預覽在哪一側：1 右邊、-1 左邊、0 已滑到原位
        var side: CGFloat
    }

    /// 時刻表每一列的高度（與 `StopRow` 相同）
    static let rowHeight: CGFloat = 64

    private struct Viewport: Equatable {
        var size = CGSize(width: 402, height: 778)
        var top: CGFloat = 62
        var bottom: CGFloat = 34
    }

    private struct ScrollRequest: Equatable {
        let id = UUID()
        var animated = true
        /// 抽屜停穩：把拖曳／收合時的位移換成真正的捲動（畫面上不會有任何變化）
        var settle = false
        /// 左右滑換方向：列表藏在預覽底下，捲好之後才拿掉預覽
        var revealSwipe = false
    }

    init(route: BusRoute, focusStopID: String?, direction: Int?) {
        _model = State(initialValue: RouteDetailViewModel(route: route, focusStopID: focusStopID, direction: direction))
    }

    var body: some View {
        ZStack(alignment: .top) {
            mapLayer
                .ignoresSafeArea()

            HStack {
                CircleIconButton(systemName: "xmark") { dismiss() }
                    .accessibilityLabel("關閉")
                Spacer()
                Menu {
                    Button { showInfo = true } label: { Label("路線資訊", systemImage: "info.circle") }
                    Button { model.switchDirection(userLocation: location.location) } label: {
                        Label("切換方向", systemImage: "arrow.left.arrow.right")
                    }
                    ShareLink(item: shareText) { Label("分享路線", systemImage: "square.and.arrow.up") }
                } label: {
                    Image(systemName: "ellipsis")
                        .font(.system(size: 17, weight: .bold))
                        .foregroundStyle(.white)
                        .frame(width: 40, height: 40)
                        .background(Circle().fill(Color.black.opacity(0.45)))
                }
            }
            .padding(.horizontal, 14)
            .padding(.top, 6)

            // 不忽略底部安全區：最後一列停在最下方分頁列上方，抽屜背景自己延伸到螢幕底部
            BottomSheet(detent: $detent, detents: [.collapsed, .half],
                        customHeight: { d, _ in sheetHeight(d) },
                        handleBackground: theme.accent) {
                sheetHeader
            } content: {
                stopList
            }

            if let toast = router.toast {
                ToastView(message: toast).padding(.top, 60).transition(.opacity)
            }
        }
        .onGeometryChange(for: Viewport.self) { proxy in
            Viewport(size: proxy.size, top: proxy.safeAreaInsets.top, bottom: proxy.safeAreaInsets.bottom)
        } action: { viewport = $0 }
        .toolbar(.hidden, for: .navigationBar)
        .task(id: foregroundCount) {
            await model.run(reminders: reminders)
        }
        .onReturnToForeground { foregroundCount += 1 }
        .onChange(of: model.detail) { old, new in
            if old != nil, new != nil {
                // 有站變成不停靠（或恢復停靠）：列數變了，重新捲到定位的站；地圖不動，除非定位的站換了
                if model.focusStopID != nil { scrollRequest = ScrollRequest(animated: false) }
                return
            }
            // 從搜尋進來（沒有指定站牌）：使用者附近有站就定位到最近的站
            autoLocateIfNeeded()
            showFocusOnMap(animated: false)
        }
        .onChange(of: model.unservedFocusMoves) { _, _ in showFocusOnMap(animated: true) }
        .onChange(of: model.directionIndex) { _, _ in
            // 換方向：定位已換成對向的同一站（見 selectDirection），地圖與時刻表都跟著過去
            showFocusOnMap(animated: true)
            // 左右滑換方向：列表藏在預覽底下，直接捲好（不用動畫），捲完才拿掉預覽
            scrollRequest = swipeSwitching ? ScrollRequest(animated: false, revealSwipe: true) : ScrollRequest()
        }
        .onChange(of: detent) { _, _ in
            // 時刻表高度改變，地圖露出的範圍也變了：把定位的站重新放到中間。
            // 時刻表不在這時捲動（捲動動畫無法和抽屜的彈簧同步，放開時會跳一下）：
            // 抽屜移動中由 FocusCenteringOffset 的位移讓定位的站保持在正中間，與抽屜同一個動畫；
            // 停穩後再一次把位移換成捲動。
            showFocusOnMap(animated: true)
            settleTask?.cancel()
            settleTask = Task { @MainActor in
                try? await Task.sleep(for: .milliseconds(700))
                guard !Task.isCancelled else { return }
                scrollRequest = ScrollRequest(animated: false, settle: true)
            }
        }
        .onChange(of: location.location) { _, _ in
            // 定位比路線資料晚到：補做一次自動定位
            guard model.detail != nil, autoLocateIfNeeded() else { return }
            showFocusOnMap(animated: true)
            scrollRequest = ScrollRequest()
        }
        .sensoryFeedback(.impact(weight: .medium), trigger: longPressFeedback)
        .sheet(item: $selectedStop) { stop in
            StopActionSheet(route: model.displayRoute, stop: stop, direction: model.currentDirection?.direction ?? 0,
                            state: model.arrivals[stop.id], vehicles: model.vehicles(at: stop.id),
                            companions: model.favoriteCompanions(for: stop))
                .presentationDetents([.height(380), .medium])
        }
        .sheet(isPresented: $showInfo) {
            RouteInfoSheet(route: model.displayRoute)
        }
    }

    private var shareText: String {
        let r = model.displayRoute
        return "\(r.name)（\(r.endpointsText)）"
    }

    /// 時刻表高度：第一段露出 1 站，第二段露出 5 站（不含 Home 指示條區域）
    private func sheetHeight(_ d: SheetDetent) -> CGFloat {
        BottomSheetMetrics.handleHeight + headerHeight + visibleListHeight(d)
    }

    /// 時刻表列表露出的高度。兩段都是奇數列，定位的站停住時剛好在正中間（第 1 列／第 3 列）。
    private func visibleListHeight(_ d: SheetDetent) -> CGFloat {
        Self.rowHeight * (d == .collapsed ? 1 : 5)
    }

    private var focusedStop: BusStop? {
        guard let f = model.focusStopID else { return nil }
        return model.currentDirection?.stops.first { $0.id == f }
    }

    /// 還沒有定位的站時，定位到使用者附近最近的站；有定位到回傳 true
    @discardableResult
    private func autoLocateIfNeeded() -> Bool {
        guard !didAutoLocate, model.focusStopID == nil, let nearest = nearestStopToUser() else { return false }
        didAutoLocate = true
        model.focusStopID = nearest.id
        return true
    }

    /// 點地圖上的站：不跳出選單，時刻表直接捲到這一站，並顯示下一班到這站與後面各站的時間（之後換方向也會維持這個定位）
    private func selectFromMap(_ stop: BusStop) {
        model.tapStop(stop)
        scrollRequest = ScrollRequest()
    }

    /// 長按時刻表上的站點：定位到這一站，並跳出站牌選單（加入收藏、到站提醒）
    private func openStopMenu(_ stop: BusStop) {
        model.focusStopID = stop.id
        longPressFeedback += 1
        selectedStop = stop
    }

    // MARK: Map

    private var mapLayer: some View {
        let dir = model.currentDirection
        return RouteMapView(
            directionID: dir?.id,
            path: dir.map(RouteDetailViewModel.orientedPath(of:)) ?? [],
            stops: dir?.stops.filter(\.location.isValid) ?? [],
            shortTurn: model.currentShortTurnSegments,
            busPins: model.busPins,
            forecast: model.tripForecast,
            refreshInterval: TimeInterval(RouteDetailViewModel.refreshInterval),
            accent: UIColor(theme.accent),
            cameraRequest: cameraRequest,
            compassTop: viewport.top + 56,
            location: location,
            tracker: mapTracker,
            onSelectStop: selectFromMap
        )
    }

    /// 目前方向上離使用者最近的站牌（2 公里內）
    private func nearestStopToUser() -> BusStop? {
        guard let user = location.location, let dir = model.currentDirection else { return nil }
        return RouteDetailViewModel.nearestStop(in: dir, to: user)
    }

    /// 有定位的站就把它放到地圖露出區域的中間，否則顯示整條路線
    private func showFocusOnMap(animated: Bool) {
        if let stop = focusedStop {
            focus(on: stop, animated: animated)
        } else {
            fitRoute(animated: animated)
        }
    }

    /// 地圖露出的範圍（螢幕座標，由上往下）：上方按鈕以下、時刻表以上
    private var visibleMapBand: (top: CGFloat, bottom: CGFloat) {
        let top = viewport.top + 52
        let bottom = viewport.top + viewport.size.height - sheetHeight(detent)
        return (top, max(bottom, top + 80))
    }

    /// 讓地圖上的 `center` 落在螢幕高度 `screenY`，比例為每個螢幕點 `perPoint` 個地圖點。
    /// 範圍與整個地圖（全螢幕）同比例，地圖會原樣顯示，不會再自行置中。
    private func cameraRect(center: MKMapPoint, screenY: CGFloat, perPoint: Double) -> MKMapRect {
        let width = Double(viewport.size.width)
        let fullHeight = Double(viewport.size.height + viewport.top + viewport.bottom)
        return MKMapRect(x: center.x - width / 2 * perPoint, y: center.y - Double(screenY) * perPoint,
                         width: width * perPoint, height: fullHeight * perPoint)
    }

    private func fitRoute(animated: Bool) {
        guard let dir = model.currentDirection else { return }
        let points = (dir.shape.count >= 2 ? dir.shape : dir.stops.map(\.location)).filter(\.isValid)
        guard let first = points.first else { return }
        var rect = MKMapRect.null
        for p in points {
            let mp = MKMapPoint(p.coordinate)
            rect = rect.union(MKMapRect(x: mp.x, y: mp.y, width: 1, height: 1))
        }
        // 整條路線放進時刻表上方露出的區域
        let band = visibleMapBand
        let padding: CGFloat = 28
        // 到站時間載入後，標題列常會多出「下一班…」那一行，時刻表跟著變高：先把那一行的高度空下來
        let bottom = band.bottom - 24
        let availableWidth = Double(max(viewport.size.width - padding * 2, 100))
        let availableHeight = Double(max(bottom - band.top - padding * 2, 60))
        let minPerPoint = MKMapPointsPerMeterAtLatitude(first.lat) * 1_000 / Double(viewport.size.width)
        let perPoint = max(rect.width / availableWidth, rect.height / availableHeight, minPerPoint)
        let target = cameraRect(center: MKMapPoint(x: rect.midX, y: rect.midY),
                                screenY: (band.top + bottom) / 2, perPoint: perPoint)
        setCamera(target, animated: animated)
    }

    private func focus(on stop: BusStop, animated: Bool) {
        guard stop.location.isValid else { return }
        let band = visibleMapBand
        // 畫面寬約 1.3 公里
        let perPoint = MKMapPointsPerMeterAtLatitude(stop.location.lat) * 1_300 / Double(viewport.size.width)
        let target = cameraRect(center: MKMapPoint(stop.location.coordinate),
                                screenY: (band.top + band.bottom) / 2, perPoint: perPoint)
        setCamera(target, animated: animated)
    }

    private func setCamera(_ rect: MKMapRect, animated: Bool) {
        cameraRequest = RouteCameraRequest(rect: rect, animated: animated)
    }

    // MARK: Sheet

    private var sheetHeader: some View {
        VStack(spacing: 6) {
            HStack {
                Button {
                    withAnimation(BottomSheetMetrics.spring) { detent = detent == .collapsed ? .half : .collapsed }
                } label: {
                    Image(systemName: detent == .collapsed ? "chevron.up" : "chevron.down")
                        .font(.system(size: 18, weight: .semibold))
                        .frame(width: 36, height: 30)
                }
                .accessibilityLabel(detent == .collapsed ? "展開時刻表" : "收合時刻表")
                Spacer()
                VStack(spacing: 0) {
                    Text(model.displayRoute.name).font(.system(size: 22, weight: .semibold))
                    if !model.displayRoute.cityName.isEmpty {
                        Text(model.displayRoute.cityName).font(.system(size: 10)).opacity(0.75)
                    }
                }
                Spacer()
                Button { showInfo = true } label: {
                    Image(systemName: "info.circle").font(.system(size: 20)).frame(width: 36, height: 30)
                }
                .accessibilityLabel("路線資訊")
            }
            .padding(.horizontal, 8)

            if let detail = model.detail {
                HStack(spacing: 0) {
                    ForEach(Array(detail.directions.enumerated()), id: \.element.id) { index, dir in
                        Button {
                            model.selectDirection(index, userLocation: location.location)
                        } label: {
                            VStack(spacing: 5) {
                                Text(dir.headsign)
                                    .font(.system(size: 16, weight: index == model.directionIndex ? .semibold : .regular))
                                    .lineLimit(1)
                                    .minimumScaleFactor(0.7)
                                    .foregroundStyle(index == model.directionIndex ? theme.highlight : .white.opacity(0.7))
                                Capsule()
                                    .fill(index == model.directionIndex ? theme.highlight : .clear)
                                    .frame(width: 72, height: 3)
                            }
                            .frame(maxWidth: .infinity)
                        }
                        .buttonStyle(.plain)
                        .accessibilityIdentifier("direction.\(index)")
                    }
                }
            } else {
                Text(model.displayRoute.endpointsText).font(.subheadline).opacity(0.8).padding(.bottom, 8)
            }

            if let text = tripText ?? model.nextDepartureText {
                Label(text, systemImage: model.showsTripForecast ? "bus" : "clock")
                    .font(.system(size: 12, weight: .medium))
                    .lineLimit(1)
                    .minimumScaleFactor(0.75)
                    .padding(.horizontal, 14)
                    .padding(.bottom, 2)
                    .accessibilityIdentifier("nextDeparture")
            }
            if let link = model.shortTurn {
                shortTurnLegend(link)
            }
        }
        .foregroundStyle(.white)
        .padding(.bottom, 2)
        .frame(maxWidth: .infinity)
        .background(theme.accent)
        .onGeometryChange(for: CGFloat.self) { $0.size.height } action: { headerHeight = $0 }
    }

    /// 點選一站後，標題列說明下面的時間是哪一班車
    private var tripText: String? {
        guard model.showsTripForecast, let stop = focusedStop, model.lastUpdated != nil else { return nil }
        guard let trip = model.tripForecast, let seconds = trip.seconds[stop.id] else {
            return "\(stop.name)目前沒有可預估的班次"
        }
        let arrival = seconds < ArrivalState.arrivingThreshold ? "進站中" : "\(seconds / 60) 分後到"
        let bus = trip.isScheduled ? "下一班（\(trip.isUnsure ? "不一定開" : "尚未發車")）" : "下一班 \(trip.plate ?? "")".trimmingCharacters(in: .whitespaces)
        return "\(bus)：\(arrival)\(stop.name)，往後各站為同一班車"
    }

    /// 有區間車時，時刻表兩欄的標題：左欄主線、右欄區間車（與 StopRow 的兩個到站膠囊對齊）
    private func shortTurnLegend(_ link: ShortTurnLink) -> some View {
        let serves = model.currentDirection.map { link.serves(direction: $0.direction) } ?? true
        return HStack(spacing: 0) {
            Text(model.displayRoute.name)
                .frame(width: StopRow.compactPillWidth)
            Spacer(minLength: 8)
            if !serves {
                Text("此方向無\(link.route.name)").opacity(0.7)
                Spacer(minLength: 8)
            }
            Text(link.route.name)
                .frame(width: StopRow.compactPillWidth)
                .opacity(serves ? 1 : 0.5)
        }
        .font(.system(size: 12, weight: .semibold))
        .lineLimit(1)
        .minimumScaleFactor(0.7)
        .padding(.leading, StopRow.leadingInset)
        .padding(.trailing, StopRow.shortTurnTrailingInset)
        .padding(.bottom, 2)
        .accessibilityElement(children: .ignore)
        .accessibilityLabel("左欄\(model.displayRoute.name)，右欄\(link.route.name)")
    }

    @ViewBuilder
    private var stopList: some View {
        if model.isLoading && model.detail == nil {
            LoadingStateView(text: "載入路線…")
        } else if let error = model.loadError, model.detail == nil {
            ErrorStateView(message: error) { Task { await model.load() } }
        } else if let dir = model.currentDirection {
            ZStack(alignment: .top) {
                mainStopList(dir)
                    // 左右滑換好方向後，目前的列表先藏在預覽底下捲到定位的站，捲好才換回來（畫面上看不出交換）
                    .opacity(swipeSwitching ? 0 : 1)
                if let preview = swipePreview, let previewDir = model.detail?.directions[safe: preview.index] {
                    directionPreview(previewDir, focusID: preview.focusID)
                        .offset(x: preview.side * max(viewport.size.width, 1) + swipeOffset)
                        .allowsHitTesting(false)
                        .id(preview.index)
                }
            }
        } else {
            EmptyStateView(systemImage: "mappin.slash", title: "此路線沒有站牌資料")
        }
    }

    /// 一列站牌（目前的列表與左右滑時另一個方向的預覽共用，兩邊畫出來一模一樣）
    private func stopRow(_ stop: BusStop, index: Int, in dir: RouteDirection, focusID: String?,
                         trip: BusTripForecast? = nil) -> StopRow {
        StopRow(stop: stop,
                state: model.arrivals[stop.id] ?? (model.lastUpdated == nil ? nil : .unknown),
                vehicles: model.vehicles(at: stop.id, direction: dir.direction),
                shortTurn: model.shortTurnCell(at: stop.id, direction: dir.direction).map {
                    StopRow.ShortTurnColumn(mainName: model.displayRoute.name,
                                            name: model.shortTurn?.route.name ?? "", cell: $0)
                },
                tripSeconds: trip.flatMap { $0.originStopID == stop.id ? nil : $0.seconds[stop.id] },
                isFirst: index == 0,
                isLast: index == dir.stops.count - 1,
                isFocused: stop.id == focusID,
                isFavorite: favorites.isFavorite(route: model.displayRoute, stopID: stop.id),
                hasReminder: reminders.isActive(route: model.displayRoute, stopID: stop.id))
    }

    @ViewBuilder
    private var arrivalErrorRow: some View {
        if let error = model.arrivalError {
            Text("到站時間更新失敗：\(error)")
                .font(.footnote)
                .foregroundStyle(.secondary)
                .frame(maxWidth: .infinity, alignment: .leading)
                .padding(.horizontal, 16)
                .padding(.vertical, 8)
        }
    }

    private var refreshFooter: some View {
        RouteRefreshFooter(model: model)
            .padding(.horizontal, 16)
            .padding(.vertical, 10)
            .padding(.bottom, 20)
    }

    /// 左右滑時，緊貼在目前列表旁邊的另一個方向：已捲到換過去後會定位的站，手指一滑就直接看到，不會有空白
    private func directionPreview(_ dir: RouteDirection, focusID: String?) -> some View {
        ScrollViewReader { proxy in
            ScrollView {
                VStack(spacing: 0) {
                    arrivalErrorRow
                    ForEach(Array(dir.stops.enumerated()), id: \.element.id) { index, stop in
                        stopRow(stop, index: index, in: dir, focusID: focusID).id(stop.id)
                    }
                    refreshFooter
                }
            }
            .scrollDisabled(true)
            .scrollIndicators(.hidden)
            .onAppear {
                if let id = scrollTopID(in: dir.stops, focusID: focusID) { proxy.scrollTo(id, anchor: .top) }
            }
        }
        .background(Color(uiColor: .systemBackground))
    }

    private func mainStopList(_ dir: RouteDirection) -> some View {
        let trip = model.tripForecast
        return ScrollViewReader { proxy in
            // 用 ScrollView（不用 List）：捲動動畫由 SwiftUI 執行，才能和抽屜高度用同一個彈簧動畫同步。
            // 不用 LazyVStack：拖曳抽屜時整個列表會位移，原本在畫面外的列要已經畫好，才不會露出空白。
            ScrollView {
                VStack(spacing: 0) {
                    arrivalErrorRow
                    ForEach(Array(dir.stops.enumerated()), id: \.element.id) { index, stop in
                        stopRow(stop, index: index, in: dir, focusID: model.focusStopID, trip: trip)
                            .id(stop.id)
                            .contentShape(Rectangle())
                            // 點一下定位（地圖移到這一站），並顯示下一班到這站與後面各站的時間；長按才跳出站牌選單
                            .onTapGesture {
                                model.tapStop(stop)
                                focus(on: stop, animated: true)
                            }
                            .onLongPressGesture(minimumDuration: 0.4) {
                                focus(on: stop, animated: true)
                                openStopMenu(stop)
                            }
                            .accessibilityAction(named: "站牌選項") { openStopMenu(stop) }
                            .accessibilityIdentifier("stopRow")
                    }
                    refreshFooter
                }
                .onGeometryChange(for: CGFloat.self) { $0.size.height } action: { listContentHeight = $0 }
                .modifier(FocusCenteringOffset(
                    focusCenter: dir.stops.firstIndex { $0.id == model.focusStopID }
                        .map { CGFloat($0) * Self.rowHeight + Self.rowHeight / 2 },
                    scrolledHeight: visibleListHeight(scrolledDetent),
                    restingHeight: visibleListHeight(detent),
                    contentHeight: listContentHeight))
                .offset(x: swipeOffset)
            }
            .refreshable { await model.refresh(reminders: reminders) }
            // 在站牌列表上左右滑：往右滑看左邊的方向、往左滑看右邊的方向（和上方方向分頁同順序）
            .simultaneousGesture(directionSwipe)
            .onChange(of: swipeActive) { _, active in
                guard !active else { return }
                // 手勢被取消（例如被上下捲動接手）時不會呼叫 onEnded：彈回原位
                Task { @MainActor in
                    await Task.yield()
                    guard swipeAxis != nil else { return }
                    swipeAxis = nil
                    cancelSwipe()
                }
            }
            .onChange(of: scrollRequest) { _, request in
                guard let request else { return }
                if request.settle {
                    // 捲動與拿掉位移在同一次更新完成，畫面不動
                    var transaction = Transaction()
                    transaction.disablesAnimations = true
                    withTransaction(transaction) {
                        if model.focusStopID != nil {
                            scrollToFocus(proxy, animation: nil)
                        } else {
                            scrolledDetent = detent
                        }
                    }
                    return
                }
                Task { @MainActor in
                    // 換方向時等新的站牌列表排好再捲
                    try? await Task.sleep(nanoseconds: 60_000_000)
                    scrollToFocus(proxy, animation: request.animated ? .easeInOut(duration: 0.3) : nil)
                    if request.revealSwipe { finishSwipe() }
                }
            }
            .task(id: model.detail?.route.id) {
                // 第一次顯示：捲到指定的站或最近的站
                try? await Task.sleep(nanoseconds: 300_000_000)
                if model.focusStopID != nil { scrollToFocus(proxy, animation: nil) }
            }
        }
    }

    /// 往右滑（dx > 0）→ 左邊的方向；往左滑 → 右邊的方向；那一側沒有方向就回傳 nil
    private func swipeTarget(_ dx: CGFloat) -> Int? {
        guard let count = model.detail?.directions.count, count > 1, dx != 0 else { return nil }
        let target = model.directionIndex + (dx > 0 ? -1 : 1)
        return (0..<count).contains(target) ? target : nil
    }

    private var directionSwipe: some Gesture {
        DragGesture(minimumDistance: 15, coordinateSpace: .global)
            .updating($swipeActive) { _, state, _ in state = true }
            .onChanged { value in
                guard !swipeSwitching else { return }
                let dx = value.translation.width, dy = value.translation.height
                if swipeAxis == nil {
                    swipeAxis = abs(dx) > abs(dy) * 1.2 ? .horizontal : .vertical
                }
                guard swipeAxis == .horizontal else { return }
                var transaction = Transaction()
                transaction.disablesAnimations = true
                withTransaction(transaction) {
                    if let target = swipeTarget(dx) {
                        // 另一個方向的列表貼在旁邊，跟著手指一起進來
                        if swipePreview?.index != target {
                            swipePreview = SwipePreview(
                                index: target,
                                focusID: model.focusStopID(inDirection: target, userLocation: location.location),
                                side: dx < 0 ? 1 : -1)
                        }
                        swipeOffset = dx
                    } else {
                        // 那一側沒有方向：加阻力，只能拉一點點
                        swipePreview = nil
                        swipeOffset = dx * 0.2
                    }
                }
            }
            .onEnded { value in
                guard swipeAxis == .horizontal else { swipeAxis = nil; return }
                swipeAxis = nil
                let dx = value.translation.width
                let projected = value.predictedEndTranslation.width
                let width = max(viewport.size.width, 1)
                guard let preview = swipePreview, swipeTarget(dx) == preview.index,
                      abs(dx) > width * 0.25 || (abs(projected) > width * 0.5 && projected * dx > 0) else {
                    cancelSwipe()
                    return
                }
                // 兩個列表一起滑到底：新的方向剛好停在原位
                withAnimation(.easeOut(duration: 0.22)) {
                    swipeOffset = -preview.side * width
                } completion: {
                    var transaction = Transaction()
                    transaction.disablesAnimations = true
                    withTransaction(transaction) {
                        // 預覽留在原位蓋住；底下的列表換方向、捲到定位的站之後再換回來（見 finishSwipe）
                        swipeSwitching = true
                        swipePreview?.side = 0
                        swipeOffset = 0
                        model.selectDirection(preview.index, userLocation: location.location)
                        model.focusStopID = preview.focusID
                    }
                    // 保險：列表沒有捲動請求時也要拿掉預覽
                    Task { @MainActor in
                        try? await Task.sleep(for: .milliseconds(400))
                        if swipeSwitching { finishSwipe() }
                    }
                }
            }
    }

    /// 沒滑過門檻：彈回原位，再拿掉旁邊的預覽
    private func cancelSwipe() {
        withAnimation(.spring(duration: 0.3)) {
            swipeOffset = 0
        } completion: {
            if swipeAxis == nil, !swipeSwitching { swipePreview = nil }
        }
    }

    /// 底下的列表已換好方向並捲到定位的站（和預覽一模一樣）：拿掉預覽
    private func finishSwipe() {
        var transaction = Transaction()
        transaction.disablesAnimations = true
        withTransaction(transaction) {
            swipeSwitching = false
            swipePreview = nil
        }
    }

    /// 捲到定位的站時，要放在列表最上面的那一站
    private func scrollTopID(in stops: [BusStop], focusID: String?) -> String? {
        guard !stops.isEmpty else { return nil }
        var topIndex = 0
        if let f = focusID, let index = stops.firstIndex(where: { $0.id == f }) {
            topIndex = detent == .collapsed ? index : max(index - 2, 0)
        }
        return stops[topIndex].id
    }

    /// 第一段：定位的站在最上面（只露出這一站）；第二段：定位的站在第 3 列（前後各露出 2 站）。
    /// 沒有定位的站就捲回第一站。
    private func scrollToFocus(_ proxy: ScrollViewProxy, animation: Animation?) {
        guard let stops = model.currentDirection?.stops,
              let id = scrollTopID(in: stops, focusID: model.focusStopID) else { return }
        // 捲動位置改成依目前段位排，位移同時歸零
        if let animation {
            withAnimation(animation) {
                scrolledDetent = detent
                proxy.scrollTo(id, anchor: .top)
            }
        } else {
            scrolledDetent = detent
            proxy.scrollTo(id, anchor: .top)
        }
    }
}

/// 抽屜移動時移動整個時刻表，讓定位的站一直停在露出範圍的正中間。
///
/// 列表的捲動位置是依 `scrolledHeight`（某一段抽屜的露出高度）排好的；抽屜拖曳、放開、收合展開時，
/// 露出高度改變，只用位移補上差距。位移與抽屜高度在同一個動畫裡變化，所以整段過程都對得上，
/// 不會像「抽屜先動、列表再捲」那樣跳一下。抽屜停穩後由路線頁把位移換成真正的捲動。
/// 只讀取拖曳量的小元件：拖曳時只重算這裡。
struct FocusCenteringOffset: ViewModifier {
    /// 定位的站在列表內容中的中心高度；沒有定位的站為 nil
    var focusCenter: CGFloat?
    /// 列表目前捲動位置所依據的露出高度
    var scrolledHeight: CGFloat
    /// 抽屜目前段位停住時的露出高度（拖曳量另外加上）
    var restingHeight: CGFloat
    /// 列表內容的總高度
    var contentHeight: CGFloat
    @Environment(\.bottomSheetLift) private var lift

    func body(content: Content) -> some View {
        content.offset(y: Self.shift(focusCenter: focusCenter, scrolledHeight: scrolledHeight,
                                     visible: restingHeight + lift, contentHeight: contentHeight))
    }

    /// 露出 `visible` 高度時，列表要往下移多少（負值往上）
    static func shift(focusCenter: CGFloat?, scrolledHeight: CGFloat, visible: CGFloat, contentHeight: CGFloat) -> CGFloat {
        guard let focusCenter, visible != scrolledHeight else { return 0 }
        return scrollOffset(focusCenter: focusCenter, visible: scrolledHeight, contentHeight: contentHeight)
            - scrollOffset(focusCenter: focusCenter, visible: visible, contentHeight: contentHeight)
    }

    /// 露出 `visible` 高度時，讓定位的站在正中間的捲動位置（不超出列表頭尾）
    static func scrollOffset(focusCenter: CGFloat, visible: CGFloat, contentHeight: CGFloat) -> CGFloat {
        max(min(focusCenter - visible / 2, contentHeight - visible), 0)
    }
}

/// 時刻表最下方的更新倒數。獨立成一個畫面：每秒倒數時只重畫這一列，不會重畫整個地圖與時刻表。
private struct RouteRefreshFooter: View {
    let model: RouteDetailViewModel

    var body: some View {
        RefreshFooter(countdown: model.countdown, lastUpdated: model.lastUpdated,
                      source: model.displayRoute.source.displayName)
    }
}

// MARK: - Row

struct StopRow: View {
    /// 有區間車時右側多一欄
    struct ShortTurnColumn {
        var mainName: String
        var name: String
        var cell: RouteDetailViewModel.ShortTurnCell
    }

    let stop: BusStop
    let state: ArrivalState?
    let vehicles: [BusVehicle]
    var shortTurn: ShortTurnColumn? = nil
    /// 點選前面某一站後：那一班車幾秒後到這一站
    var tripSeconds: Int? = nil
    let isFirst: Bool
    let isLast: Bool
    let isFocused: Bool
    let isFavorite: Bool
    let hasReminder: Bool
    @Environment(\.theme) private var theme

    static let leadingInset: CGFloat = 14
    static let trailingInset: CGFloat = 10
    static let timelineWidth: CGFloat = 22
    /// 兩欄時用小一號的膠囊（ETAPill compact 寬度），站名才放得下
    static let compactPillWidth: CGFloat = 62
    static let shortTurnSpacing: CGFloat = 10
    /// 右欄膠囊到列尾的距離（時間軸＋間距＋右邊界）
    static let shortTurnTrailingInset: CGFloat = timelineWidth + shortTurnSpacing + trailingInset

    var body: some View {
        HStack(spacing: shortTurn == nil ? 12 : Self.shortTurnSpacing) {
            if let shortTurn {
                ETAPill(state: state, compact: true, spokenPrefix: "\(shortTurn.mainName) ", marksUnsure: true)
            } else {
                ETAPill(state: state, marksUnsure: true)
            }
            VStack(alignment: .leading, spacing: 2) {
                HStack(spacing: 4) {
                    Text(stop.name)
                        .font(.system(size: 16, weight: isFocused ? .semibold : .regular))
                        .lineLimit(tripSeconds == nil ? 2 : 1)
                        .minimumScaleFactor(0.8)
                    if isFavorite {
                        Image(systemName: "heart.fill").font(.system(size: 10)).foregroundStyle(Color.etaRed)
                    }
                    if hasReminder {
                        Image(systemName: "bell.fill").font(.system(size: 10)).foregroundStyle(.orange)
                    }
                }
                if let tripSeconds {
                    Text("此班車 \(BusTripForecast.text(seconds: tripSeconds))・\(Fmt.time(Date().addingTimeInterval(Double(tripSeconds)))) 到")
                        .font(.system(size: 12, weight: .semibold))
                        .monospacedDigit()
                        .foregroundStyle(theme.accent)
                        .lineLimit(1)
                        .minimumScaleFactor(0.8)
                        .accessibilityIdentifier("tripTime")
                }
            }
            Spacer(minLength: 4)
            VStack(alignment: .trailing, spacing: 2) {
                ForEach(vehicles.prefix(shortTurn == nil ? 3 : 2)) { v in PlateBadge(vehicle: v) }
            }
            if let shortTurn {
                shortTurnPill(shortTurn)
            }
            TimelineNode(isFirst: isFirst, isLast: isLast, hasBus: !vehicles.isEmpty, color: theme.accent)
                .frame(width: Self.timelineWidth)
        }
        .padding(.leading, Self.leadingInset)
        .padding(.trailing, Self.trailingInset)
        .frame(height: 64)
        .background(isFocused ? theme.accent.opacity(0.1) : Color.clear)
        .accessibilityElement(children: .combine)
    }
}

private extension StopRow {
    @ViewBuilder
    func shortTurnPill(_ column: ShortTurnColumn) -> some View {
        switch column.cell {
        case .arrival(let s):
            ETAPill(state: s, compact: true, spokenPrefix: "\(column.name) ", marksUnsure: true)
        case .notServed:
            // 區間車不停這一站
            Text("—")
                .font(.system(size: 14, weight: .semibold))
                .foregroundStyle(Color(uiColor: .systemGray3))
                .frame(width: Self.compactPillWidth, height: 30)
                .accessibilityLabel("\(column.name)不停靠")
        }
    }
}

struct TimelineNode: View {
    let isFirst: Bool
    let isLast: Bool
    let hasBus: Bool
    let color: Color

    var body: some View {
        VStack(spacing: 0) {
            Rectangle().fill(isFirst ? Color.clear : Color(uiColor: .systemGray4)).frame(width: 3)
            ZStack {
                Circle()
                    .fill(hasBus ? color : Color(uiColor: .systemBackground))
                    .frame(width: hasBus ? 18 : 13, height: hasBus ? 18 : 13)
                Circle()
                    .strokeBorder(hasBus ? color : Color(uiColor: .systemGray3), lineWidth: 2.5)
                    .frame(width: hasBus ? 18 : 13, height: hasBus ? 18 : 13)
                if hasBus {
                    Circle().fill(.white).frame(width: 7, height: 7)
                }
            }
            Rectangle().fill(isLast ? Color.clear : Color(uiColor: .systemGray4)).frame(width: 3)
        }
    }
}

// MARK: - Map markers
// 站點：白底圓點（地圖線條圖層，見 RouteMapView.updateStops）。不標站序；定位的站也維持一樣的樣子。

/// 地圖標註裡的公車圖示：地圖轉了幾度，指針就反向補回來，尖端才會指向實際的行駛方向。
struct BusPinAnnotation: View {
    let bearing: Double?
    let tracker: MapCameraTracker

    var body: some View {
        BusPinMarker(screenBearing: bearing.map { $0 - tracker.heading })
            .allowsHitTesting(false)
    }
}

/// 公車目前位置：外框的尖端指向行駛方向，中間的公車圖示不論怎麼轉都保持正向。
/// 位置對齊外框圓圈的中心。
struct BusPinMarker: View {
    /// 尖端在畫面上的角度（度；畫面正上方為 0、順時針）；nil 時只畫圓圈，不畫尖端
    let screenBearing: Double?
    var color: Color = BusPinMarker.defaultColor

    /// 圖示顏色 RGB(59, 125, 196)
    static let defaultColor = Color(red: 59 / 255, green: 125 / 255, blue: 196 / 255)

    /// 圖示尺寸（由 BusPinPointer／BusPinBus 圖檔拆出來時的比例決定，外框直徑 22pt）
    static let headDiameter: CGFloat = 22
    static let pointerSize: CGFloat = 60.16
    static let innerDiameter: CGFloat = 17.23
    static let busSize = CGSize(width: 10.15, height: 12.17)

    var body: some View {
        ZStack {
            Circle()
                .fill(.white)
                .frame(width: Self.innerDiameter + 2, height: Self.innerDiameter + 2)
            if let screenBearing {
                Image("BusPinPointer")
                    .renderingMode(.template)
                    .resizable()
                    .frame(width: Self.pointerSize, height: Self.pointerSize)
                    // 圖檔的尖端朝下（180°），以圓圈中心為軸轉到行駛方向
                    .rotationEffect(.degrees(screenBearing - 180))
            } else {
                Circle()
                    .strokeBorder(color, lineWidth: (Self.headDiameter - Self.innerDiameter) / 2)
                    .frame(width: Self.headDiameter, height: Self.headDiameter)
            }
            Image("BusPinBus")
                .renderingMode(.template)
                .resizable()
                .frame(width: Self.busSize.width, height: Self.busSize.height)
        }
        .foregroundStyle(color)
        .frame(width: Self.pointerSize, height: Self.pointerSize)
        // 白色外光：深色地圖或路線上也看得清楚
        .shadow(color: .white.opacity(0.9), radius: 1)
    }
}
