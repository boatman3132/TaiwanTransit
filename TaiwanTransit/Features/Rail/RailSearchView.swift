import SwiftUI

/// 臺鐵／高鐵時刻查詢：起訖站、日期時間、常用路線。
/// 臺鐵有路網資料時直接以地圖選站，選好起訖站就進時刻表；高鐵（或沒有路網資料）用一般查詢表單。
struct RailSearchView: View {
    let system: RailSystem
    /// 作為最下方「臺鐵」分頁的根畫面（不顯示返回、保留分頁列）
    var isRoot = false

    @Environment(AppSettings.self) private var settings
    @Environment(AppRouter.self) private var router
    @Environment(LocationManager.self) private var location
    @Environment(\.theme) private var theme
    @Environment(\.dismiss) private var dismiss

    @State private var stations: [RailStation] = []
    @State private var from: RailStation?
    @State private var to: RailStation?
    @State private var date = Date()
    @State private var departNow = true
    @State private var picking: PickTarget?
    @State private var showDatePicker = false
    @State private var stationError: String?
    @State private var saved: [SavedRailRoute] = []
    /// 地圖模式的常用路線清單
    @State private var showSaved = false
    /// 在常用路線清單點了路線：等清單關閉後再查詢
    @State private var searchAfterSavedDismiss = false
    /// 查詢欄目前是自動帶入的起訖站（車站代碼）；使用者自己改過就是 nil，不再自動換掉
    @State private var autoRoute: (from: String, to: String)?
    /// 自動帶入時已經有定位了（沒有的話，第一次定位到時再依位置挑一次常用路線）
    @State private var autoRouteUsedLocation = false

    private var supportsMap: Bool { system == .tra && TRANetwork.shared != nil }

    enum PickTarget: String, Identifiable {
        case from, to
        var id: String { rawValue }
    }

    private var isDemo: Bool { !settings.tdxConfigured }
    var body: some View {
        Group {
            if supportsMap {
                TRAMapStationPicker(from: $from, to: $to, availableStations: stations,
                                    onBack: isRoot ? nil : { dismiss() },
                                    departureLabel: departureLabel,
                                    onPickDeparture: { showDatePicker = true },
                                    onShowSaved: { showSaved = true },
                                    onComplete: search,
                                    onOpenTrain: { trip, from, to in
                                        router.push(.railTrain(.tra, trip, from: from, to: to, date: Date()))
                                    })
            } else {
                VStack(spacing: 0) {
                    header
                    savedRoutesCard
                }
                .background(Color(uiColor: .systemBackground))
            }
        }
        .toolbar(.hidden, for: .navigationBar)
        .task { await loadStations() }
        .onChange(of: location.location) { _, new in
            // 打開時還沒定位到：第一次定位到後，若查詢欄仍是自動帶入的，依位置重新挑常用路線
            guard new != nil, !autoRouteUsedLocation, let auto = autoRoute,
                  from?.id == auto.from, to?.id == auto.to, !saved.isEmpty else { return }
            fillSuggestedRoute()
        }
        .task {
            // 預先在背景計算臺鐵地圖的車站位置，打開地圖選站時不用等
            guard supportsMap else { return }
            await Task.detached(priority: .utility) { _ = TRANetwork.sharedDisplayPoints.count }.value
        }
        .sheet(item: $picking) { target in
            RailStationPicker(system: system, stations: stations, title: target == .from ? "出發車站" : "抵達車站") { st in
                if target == .from { from = st } else { to = st }
            }
        }
        .sheet(isPresented: $showDatePicker) {
            dateSheet
        }
        .sheet(isPresented: $showSaved, onDismiss: {
            if searchAfterSavedDismiss {
                searchAfterSavedDismiss = false
                search()
            }
        }) {
            savedRoutesSheet
        }
    }

    /// 地圖模式出發時間按鈕的文字
    private var departureLabel: String {
        guard !departNow else { return "馬上出發" }
        let f = DateFormatter()
        f.locale = Locale(identifier: "zh_TW")
        f.timeZone = Fmt.taipeiTimeZone
        f.dateFormat = Calendar.current.isDateInToday(date) ? "'今天' HH:mm" : "M/d HH:mm"
        return f.string(from: date)
    }

    // MARK: Header

    private var header: some View {
        VStack(spacing: 14) {
            ZStack {
                Text(system.title).font(.headline)
                HStack {
                    if !isRoot {
                        Button { dismiss() } label: {
                            Image(systemName: "chevron.left").font(.system(size: 20, weight: .semibold)).frame(width: 36, height: 36)
                        }
                        .accessibilityLabel("返回")
                    } else {
                        Color.clear.frame(width: 36, height: 36)
                    }
                    Spacer()
                }
            }

            HStack(spacing: 10) {
                stationBox(title: "出發車站", station: from) { picking = .from }
                Button {
                    swap(&from, &to)
                } label: {
                    Image(systemName: "arrow.left.arrow.right").font(.system(size: 18, weight: .semibold)).frame(width: 34, height: 34)
                }
                .accessibilityLabel("交換起訖站")
                stationBox(title: "抵達車站", station: to) { picking = .to }
            }

            Button { showDatePicker = true } label: {
                HStack(spacing: 0) {
                    Text(Fmt.displayDate(date))
                        .frame(maxWidth: .infinity)
                    Rectangle().fill(.white.opacity(0.35)).frame(width: 1, height: 26)
                    Text(departNow ? "馬上出發" : "\(Fmt.time(date)) 出發")
                        .frame(maxWidth: .infinity)
                }
                .font(.subheadline)
                .frame(height: 46)
                .background(RoundedRectangle(cornerRadius: 10).fill(.white.opacity(0.18)))
            }
            .buttonStyle(.plain)

            Button {
                search()
            } label: {
                Label("查詢時刻", systemImage: "magnifyingglass")
                    .font(.headline)
                    .foregroundStyle(theme.accent)
                    .frame(maxWidth: .infinity)
                    .frame(height: 46)
                    .background(Capsule().fill(.white))
            }
            .buttonStyle(.plain)
            .disabled(from == nil || to == nil)
            .opacity(from == nil || to == nil ? 0.6 : 1)
            .accessibilityIdentifier("rail.search")

            Text(isDemo ? "未設定 TDX 金鑰：查詢結果為示範資料" : "查詢結果僅供參考，實際以\(system == .tra ? "臺鐵" : "高鐵")公告為準")
                .font(.caption2)
                .opacity(0.8)
        }
        .foregroundStyle(.white)
        .padding(.horizontal, 20)
        .padding(.bottom, 22)
        .background(theme.gradient.ignoresSafeArea(edges: .top))
    }

    private func stationBox(title: String, station: RailStation?, action: @escaping () -> Void) -> some View {
        Button(action: action) {
            VStack(spacing: 4) {
                Text(title).font(.caption).opacity(0.8)
                Text(station?.name ?? "選擇").font(.title3.weight(.semibold))
            }
            .frame(maxWidth: .infinity)
            .frame(height: 70)
            .background(RoundedRectangle(cornerRadius: 10).fill(.white.opacity(0.18)))
        }
        .buttonStyle(.plain)
    }

    // MARK: Saved routes

    private var savedRoutesCard: some View {
        List {
            if isDemo {
                DemoBanner().listRowSeparator(.hidden)
            }
            if let stationError {
                Text(stationError).font(.footnote).foregroundStyle(.secondary)
            }
            savedRoutesSection { r in
                use(r)
                search()
            }
        }
        .listStyle(.insetGrouped)
    }

    /// 地圖模式：常用路線清單（點路線直接查詢）
    private var savedRoutesSheet: some View {
        NavigationStack {
            List {
                savedRoutesSection(showsHeader: false) { r in
                    use(r)
                    searchAfterSavedDismiss = true
                    showSaved = false
                }
            }
            .listStyle(.insetGrouped)
            .navigationTitle("常用路線")
            .navigationBarTitleDisplayMode(.inline)
            .toolbar {
                ToolbarItem(placement: .confirmationAction) {
                    Button("關閉") { showSaved = false }
                }
            }
        }
        .tint(theme.accent)
        .presentationDetents([.medium, .large])
    }

    private func use(_ r: SavedRailRoute) {
        from = r.from
        to = r.to
        departNow = true
        date = Date()
    }

    private func savedRoutesSection(showsHeader: Bool = true, onSelect: @escaping (SavedRailRoute) -> Void) -> some View {
        Section {
            if saved.isEmpty {
                Text("按「加入常用」儲存目前的起訖站，下次一鍵查詢。").font(.footnote).foregroundStyle(.secondary)
            }
            ForEach(saved) { r in
                Button {
                    onSelect(r)
                } label: {
                    HStack {
                        VStack(alignment: .leading, spacing: 2) {
                            Text("\(r.from.name) → \(r.to.name)").font(.body.weight(.medium)).foregroundStyle(.primary)
                            Text("馬上出發").font(.caption).foregroundStyle(.secondary)
                        }
                        Spacer()
                        if r.isDefault {
                            Text("預設")
                                .font(.caption.weight(.semibold))
                                .foregroundStyle(.white)
                                .padding(.horizontal, 10)
                                .padding(.vertical, 4)
                                .background(Capsule().fill(theme.accent))
                        }
                    }
                    .contentShape(Rectangle())
                }
                .buttonStyle(.plain)
                .contextMenu {
                    Button { setDefault(r) } label: { Label("設為預設", systemImage: "star") }
                    Button(role: .destructive) { delete(r) } label: { Label("刪除", systemImage: "trash") }
                }
                .swipeActions {
                    Button(role: .destructive) { delete(r) } label: { Label("刪除", systemImage: "trash") }
                    Button { setDefault(r) } label: { Label("預設", systemImage: "star") }.tint(theme.accent)
                }
            }
            if let from, let to, !saved.contains(where: { $0.from == from && $0.to == to }) {
                Button {
                    addSaved(from: from, to: to)
                } label: {
                    Label("加入常用：\(from.name) → \(to.name)", systemImage: "plus.circle")
                }
                .tint(theme.accent)
            }
        } header: {
            if showsHeader {
                Label("常用路線", systemImage: "star.fill").font(.subheadline.weight(.semibold)).foregroundStyle(.primary).textCase(nil)
            }
        }
    }

    private var dateSheet: some View {
        NavigationStack {
            VStack {
                DatePicker("日期時間", selection: $date, in: Date().addingTimeInterval(-86400)...Date().addingTimeInterval(60 * 86400))
                    .datePickerStyle(.graphical)
                    .environment(\.locale, Locale(identifier: "zh_TW"))
                    .padding()
                Spacer()
            }
            .navigationTitle("出發時間")
            .navigationBarTitleDisplayMode(.inline)
            .toolbar {
                ToolbarItem(placement: .cancellationAction) {
                    Button("馬上出發") {
                        date = Date()
                        departNow = true
                        showDatePicker = false
                    }
                }
                ToolbarItem(placement: .confirmationAction) {
                    Button("完成") {
                        departNow = false
                        showDatePicker = false
                    }
                }
            }
        }
        .tint(theme.accent)
        .presentationDetents([.large])
    }

    // MARK: Actions

    private func search() {
        guard let from, let to else { return }
        router.push(.railResults(system, from: from, to: to, date: departNow ? Date() : date))
    }

    private func loadStations() async {
        saved = loadSaved()
        if stations.isEmpty {
            do {
                stations = try await RailProviders.provider(for: system, demo: isDemo).stations()
                stationError = nil
            } catch where !error.isCancellation {
                stations = RailProviders.builtinStations(for: system)
                stationError = "車站清單載入失敗，改用內建常用車站：\(error.userMessage)"
            } catch {}
        }
        if from == nil || to == nil {
            fillSuggestedRoute()
        }
    }

    /// 查詢欄的預設起訖站：有常用路線時，挑起點或終點離使用者最近的那條（見 `SavedRailRoutes.suggested`）
    private func fillSuggestedRoute() {
        if let r = SavedRailRoutes.suggested(saved, near: location.location, location: stationLocation) {
            from = r.from
            to = r.to
        } else {
            let names = system == .tra ? ("臺北", "高雄") : ("台北", "左營")
            from = stations.first { $0.name == names.0 }
            to = stations.first { $0.name == names.1 }
        }
        autoRoute = (from?.id ?? "", to?.id ?? "")
        autoRouteUsedLocation = location.location != nil
    }

    private func stationLocation(_ st: RailStation) -> GeoPoint? {
        switch system {
        case .tra: return TRANetwork.shared?.station(id: st.id)?.location
        case .thsr: return THSRLine.stations.first { $0.id == st.id || $0.name == st.name }?.location
        }
    }

    private func loadSaved() -> [SavedRailRoute] {
        SavedRailRoutes.load(system)
    }

    private func persist() {
        SavedRailRoutes.save(saved, for: system)
    }

    private func addSaved(from: RailStation, to: RailStation) {
        saved.append(SavedRailRoute(system: system, from: from, to: to, isDefault: saved.isEmpty))
        persist()
    }

    private func setDefault(_ r: SavedRailRoute) {
        saved = saved.map { var x = $0; x.isDefault = x.id == r.id; return x }
        persist()
    }

    private func delete(_ r: SavedRailRoute) {
        saved.removeAll { $0.id == r.id }
        persist()
    }
}

struct RailStationPicker: View {
    let system: RailSystem
    let stations: [RailStation]
    let title: String
    let onPick: (RailStation) -> Void
    @Environment(\.dismiss) private var dismiss
    @State private var query = ""

    private var filtered: [RailStation] {
        let q = query.trimmed
        guard !q.isEmpty else { return stations }
        let alt = q.replacingOccurrences(of: "台", with: "臺")
        return stations.filter { $0.name.contains(q) || $0.name.contains(alt) || $0.id.hasPrefix(q) }
    }

    private var grouped: [(String, [RailStation])] {
        let dict = Dictionary(grouping: filtered, by: { $0.city ?? "" })
        if dict.keys.count <= 1 { return [("", filtered)] }
        return dict.keys.sorted().map { ($0.isEmpty ? "其他" : $0, dict[$0] ?? []) }
    }

    var body: some View {
        NavigationStack {
            List {
                ForEach(grouped, id: \.0) { city, list in
                    Section(city) {
                        ForEach(list) { st in
                            Button {
                                onPick(st)
                                dismiss()
                            } label: {
                                Text(st.name).foregroundStyle(.primary)
                            }
                        }
                    }
                }
            }
            .searchable(text: $query, prompt: "搜尋車站")
            .navigationTitle(title)
            .navigationBarTitleDisplayMode(.inline)
            .toolbar {
                ToolbarItem(placement: .cancellationAction) { Button("取消") { dismiss() } }
            }
        }
    }
}
