import SwiftUI

/// 高鐵車站時刻表：左右滑動切換車站，北上靠左、南下靠右，依時間交錯排列。
struct THSRTimetableView: View {
    @Environment(AppSettings.self) private var settings
    @Environment(LocationManager.self) private var location
    @Environment(AppRouter.self) private var router
    @Environment(\.theme) private var theme
    @Environment(\.dismiss) private var dismiss

    @AppStorage("thsr.stationID") private var savedStationID = "1000"
    @State private var stationIndex = 1
    @State private var date = Date()
    @State private var trains: [THSRTrain] = []
    @State private var isLoading = true
    @State private var error: String?
    @State private var isDemo = false
    @State private var showDatePicker = false
    /// 最近移動的那一頁在畫面上的位置（只記部分在畫面上的頁面）
    @State private var movedPage: (index: Int, minX: CGFloat)?
    /// 列表在畫面上的位置
    @State private var pagerFrame: CGRect = .zero

    private let stations = THSRLine.stations

    /// 列表（可左右滑動換站）有顯示時，站名跟著手指移動；載入中或錯誤時直接用目前車站
    private var showsPager: Bool {
        !(isLoading && trains.isEmpty) && !(error != nil && trains.isEmpty)
    }

    /// 列表目前捲到的位置（車站索引，滑到一半時是小數），上方站名跟著這個位置移動。
    /// 每次畫的時候才用頁面和列表的位置相減：點進班次再返回時整個畫面會平移，兩個位置先後更新，
    /// 先算好存起來會用到舊的列表位置，站名就停在偏掉的地方。
    private var carouselPosition: CGFloat {
        guard showsPager, let movedPage else { return CGFloat(stationIndex) }
        return Self.pageProgress(page: movedPage.index, pageMinX: movedPage.minX,
                                 pagerMinX: pagerFrame.minX, width: pagerFrame.width) ?? CGFloat(stationIndex)
    }

    /// 由某一頁目前的位置算出列表捲到哪裡（只用部分在畫面上的頁面）。
    nonisolated static func pageProgress(page: Int, pageMinX: CGFloat, pagerMinX: CGFloat, width: CGFloat) -> CGFloat? {
        guard width > 0 else { return nil }
        let offset = pageMinX - pagerMinX
        guard abs(offset) < width else { return nil }
        return CGFloat(page) - offset / width
    }

    var body: some View {
        VStack(spacing: 0) {
            header
            directionBar
            if isDemo {
                DemoBanner()
                    .padding(.horizontal, 12)
                    .padding(.vertical, 6)
            }
            content
        }
        .background(Color(uiColor: .systemBackground))
        .toolbar(.hidden, for: .navigationBar)
        .onAppear {
            if let i = THSRLine.index(of: savedStationID) { stationIndex = i }
        }
        .onChange(of: stationIndex) { _, i in savedStationID = stations[i].id }
        .task(id: Fmt.apiDate(date)) { await load() }
        .sheet(isPresented: $showDatePicker) { datePickerSheet }
    }

    // MARK: Header

    private var header: some View {
        VStack(spacing: 4) {
            HStack(spacing: 18) {
                Button { dismiss() } label: {
                    Image(systemName: "chevron.left").font(.system(size: 22, weight: .semibold)).frame(width: 36, height: 36)
                }
                .accessibilityLabel("返回")
                Spacer()
                if !Calendar.current.isDateInToday(date) {
                    Text(Fmt.displayDate(date)).font(.caption.weight(.semibold))
                        .padding(.horizontal, 8).padding(.vertical, 3)
                        .background(Capsule().fill(.white.opacity(0.25)))
                }
                Button { showDatePicker = true } label: {
                    Image(systemName: "calendar").font(.system(size: 22))
                }
                .accessibilityLabel("選擇日期")
                Button {
                    let nearest = THSRLine.nearest(to: location.effectiveLocation)
                    if let i = THSRLine.index(of: nearest.id) { withAnimation { stationIndex = i } }
                } label: {
                    Image(systemName: "mappin.and.ellipse").font(.system(size: 22))
                }
                .accessibilityLabel("最近的高鐵站")
                Button { router.push(.railOD(.thsr)) } label: {
                    Image(systemName: "arrow.left.arrow.right.square").font(.system(size: 22))
                }
                .accessibilityLabel("起訖站查詢")
            }
            .padding(.horizontal, 12)

            stationCarousel
        }
        .foregroundStyle(.white)
        .padding(.bottom, 6)
        .background(theme.horizontalGradient.ignoresSafeArea(edges: .top))
    }

    /// 目前車站置中，左右露出前後站。在列表上左右滑動時，站名跟著手指一起滑動；點旁邊的站名也可以切換。
    private var stationCarousel: some View {
        GeometryReader { geo in
            let gap = geo.size.width * 0.44
            let position = carouselPosition
            ZStack {
                ForEach(stations.indices, id: \.self) { i in
                    let offset = CGFloat(i) - position
                    if abs(offset) < 1.8 {
                        carouselLabel(i, distance: abs(offset))
                            .position(x: geo.size.width / 2 + offset * gap, y: geo.size.height / 2)
                    }
                }
            }
        }
        .frame(height: 52)
        .clipped()
        // 載入中（沒有列表可滑）時點站名：站名以動畫移動
        .animation(showsPager ? nil : .easeInOut(duration: 0.2), value: stationIndex)
    }

    /// distance：離中間幾站（0＝置中、1＝在旁邊），站名大小、透明度與「高鐵○○站／○○站」隨之漸變
    @ViewBuilder
    private func carouselLabel(_ i: Int, distance: CGFloat) -> some View {
        let t = min(1, distance)
        let name = stations[i].name
        // 「高鐵」前綴：置中時完整顯示，往旁邊移動時淡出、讓出位置（站名本身只有一份，不會重疊）。
        // 不裁切：字一直是完整的，只在離開中間一半之前淡掉，不會看到被切掉一半的「高」。
        let label = HStack(spacing: 0) {
            Text("高鐵")
                .lineLimit(1)
                .fixedSize()
                .opacity(max(0, 1 - 2 * t))
                .frame(width: 52 * (1 - t), alignment: .trailing)
                .accessibilityHidden(true)
            Text("\(name)站")
                .lineLimit(1)
                .fixedSize()
        }
        .font(.system(size: 26, weight: t < 0.5 ? .bold : .medium))
        .accessibilityElement(children: .ignore)
        .accessibilityLabel(i == stationIndex ? "高鐵\(name)站" : "\(name)站")
        .accessibilityIdentifier(i == stationIndex ? "thsr.currentStation" : "")
        .accessibilityAddTraits(.isStaticText)
        .fixedSize()
        .scaleEffect(1 - 0.15 * t)
        .opacity(1 - 0.3 * t)
        if i == stationIndex {
            label
        } else {
            Button { withAnimation { stationIndex = i } } label: { label }
                .buttonStyle(.plain)
                .accessibilityLabel(i < stationIndex ? "前一站 \(name)" : "下一站 \(name)")
        }
    }

    private var directionBar: some View {
        HStack(spacing: 0) {
            Label("北上", systemImage: "arrow.up").frame(maxWidth: .infinity)
            Label("南下", systemImage: "arrow.down").frame(maxWidth: .infinity)
        }
        .font(.subheadline.weight(.medium))
        .foregroundStyle(.white)
        .padding(.vertical, 8)
        .background(theme.accent.opacity(0.85))
    }

    // MARK: Content

    @ViewBuilder
    private var content: some View {
        if isLoading && trains.isEmpty {
            LoadingStateView(text: "載入高鐵時刻表…")
            Spacer()
        } else if let error, trains.isEmpty {
            ErrorStateView(message: error) { Task { await load() } }
            Spacer()
        } else {
            TabView(selection: $stationIndex) {
                ForEach(stations.indices, id: \.self) { i in
                    THSRStationBoard(station: stations[i], trains: trains, date: date)
                        .tag(i)
                        // 每一頁目前的位置 → 列表捲到哪裡，上方站名跟著移動
                        .onGeometryChange(for: CGFloat.self) { $0.frame(in: .global).minX } action: { minX in
                            if Self.pageProgress(page: i, pageMinX: minX, pagerMinX: pagerFrame.minX, width: pagerFrame.width) != nil {
                                movedPage = (i, minX)
                            }
                        }
                }
            }
            .tabViewStyle(.page(indexDisplayMode: .never))
            .onGeometryChange(for: CGRect.self) { $0.frame(in: .global) } action: { pagerFrame = $0 }
        }
    }

    private var datePickerSheet: some View {
        NavigationStack {
            DatePicker("日期", selection: $date, in: Date().addingTimeInterval(-86400)...Date().addingTimeInterval(45 * 86400),
                       displayedComponents: .date)
                .datePickerStyle(.graphical)
                .environment(\.locale, Locale(identifier: "zh_TW"))
                .padding()
                .navigationTitle("選擇日期")
                .navigationBarTitleDisplayMode(.inline)
                .toolbar {
                    ToolbarItem(placement: .cancellationAction) {
                        Button("今天") { date = Date(); showDatePicker = false }
                    }
                    ToolbarItem(placement: .confirmationAction) {
                        Button("完成") { showDatePicker = false }
                    }
                }
        }
        .tint(theme.accent)
        .presentationDetents([.medium, .large])
    }

    private func load() async {
        let provider = THSRTimetableProviders.provider(demo: !settings.tdxConfigured)
        isDemo = provider.isDemo
        isLoading = true
        defer { isLoading = false }
        do {
            trains = try await THSRTimetableCache.shared.trains(on: date, using: provider)
            error = nil
        } catch where !error.isCancellation {
            self.error = error.userMessage
        } catch {}
    }
}

/// 單一車站的時刻列表
struct THSRStationBoard: View {
    let station: THSRStation
    let trains: [THSRTrain]
    let date: Date
    @Environment(AppRouter.self) private var router

    private var entries: [THSRBoardEntry] { THSRBoard.entries(at: station.id, trains: trains) }
    private var isToday: Bool { Calendar.current.isDateInToday(date) }

    private func isPast(_ e: THSRBoardEntry) -> Bool {
        guard isToday, let t = Fmt.minutes(ofDay: e.time), let now = Fmt.minutes(ofDay: Fmt.time(Date())) else { return false }
        return t < now
    }

    var body: some View {
        let list = entries
        ScrollViewReader { proxy in
            List {
                if list.isEmpty {
                    EmptyStateView(systemImage: "train.side.rear.car", title: "本日無班次")
                        .listRowSeparator(.hidden)
                }
                ForEach(list) { entry in
                    Button {
                        router.push(.thsrTrain(entry.train, stationID: station.id, date: date))
                    } label: {
                        THSRBoardRow(entry: entry, stationID: station.id)
                            .opacity(isPast(entry) ? 0.4 : 1)
                    }
                    .buttonStyle(.plain)
                    .listRowInsets(EdgeInsets(top: 8, leading: 12, bottom: 8, trailing: 12))
                    .id(entry.id)
                    .accessibilityIdentifier("thsr.train.\(entry.train.trainNo)")
                }
            }
            .listStyle(.plain)
            .task(id: list.count) {
                // 今天的話捲到下一班
                guard isToday, let now = Fmt.minutes(ofDay: Fmt.time(Date())),
                      let next = list.first(where: { (Fmt.minutes(ofDay: $0.time) ?? 0) >= now }) else { return }
                try? await Task.sleep(nanoseconds: 150_000_000)
                proxy.scrollTo(next.id, anchor: .top)
            }
        }
    }
}

/// 一筆班次：北上靠左、南下靠右（圓章、車次、時間、起訖、停靠站）
struct THSRBoardRow: View {
    let entry: THSRBoardEntry
    let stationID: String

    private var train: THSRTrain { entry.train }

    var body: some View {
        HStack(alignment: .top, spacing: 10) {
            if train.isSouthbound {
                Spacer(minLength: 0)
                info(alignment: .trailing)
                badge
            } else {
                badge
                info(alignment: .leading)
                Spacer(minLength: 0)
            }
        }
        .contentShape(Rectangle())
        .accessibilityElement(children: .combine)
        .accessibilityLabel("\(train.isSouthbound ? "南下" : "北上") \(train.kind.title) \(train.trainNo) 車次，\(entry.time)\(entry.isTerminating ? "抵達" : "發車")，往\(train.destinationName)")
    }

    private var badge: some View {
        VStack(spacing: 4) {
            Text(train.kind.badge)
                .font(.system(size: 30, weight: .medium))
                .foregroundStyle(.white)
                .frame(width: 58, height: 58)
                .background(Circle().fill(Color(hex: train.kind.colorHex)))
            Text(train.trainNo)
                .font(.system(size: 18, weight: .regular, design: .rounded))
                .foregroundStyle(Color(hex: "#D81B60"))
        }
        .frame(width: 64)
    }

    private func info(alignment: HorizontalAlignment) -> some View {
        VStack(alignment: alignment, spacing: 6) {
            HStack(spacing: 6) {
                if alignment == .trailing, entry.isTerminating { terminatingTag }
                Text(entry.time)
                    .font(.system(size: 22, weight: .medium, design: .monospaced))
                    .foregroundStyle(.white)
                    .padding(.horizontal, 12)
                    .padding(.vertical, 4)
                    .background(RoundedRectangle(cornerRadius: 5).fill(Color(hex: "#5F7D8E")))
                if alignment == .leading, entry.isTerminating { terminatingTag }
            }
            Text("往\(train.destinationName)")
                .font(.system(size: 20, weight: .medium))
            // 只列本站之後還會停的站（已經開過的站不顯示）；本站是終點時沒有下一站
            let upcoming = train.stopNames(after: stationID)
            if !upcoming.isEmpty {
                Text(upcoming.joined(separator: ", "))
                    .font(.caption)
                    .foregroundStyle(.secondary)
                    .multilineTextAlignment(alignment == .leading ? .leading : .trailing)
                    .lineLimit(2)
            }
        }
    }

    private var terminatingTag: some View {
        Text("終點抵達")
            .font(.caption2.weight(.semibold))
            .foregroundStyle(.secondary)
            .padding(.horizontal, 5)
            .padding(.vertical, 2)
            .overlay(Capsule().strokeBorder(Color.secondary.opacity(0.5)))
    }
}
