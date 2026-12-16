import SwiftUI

/// 路線搜尋（最下方「公車」分頁的根畫面；自訂數字鍵盤，含紅、藍、綠等路線前綴）。
struct RouteSearchView: View {
    @Environment(AppRouter.self) private var router
    @Environment(AppSettings.self) private var settings
    @Environment(\.theme) private var theme

    @State private var query = ""
    @State private var results: [BusRoute] = []
    @State private var isSearching = false
    @State private var error: String?
    @State private var useSystemKeyboard = false
    /// 查詢文字目前是全選狀態（從別的畫面返回時）：下一次輸入直接取代整串
    @State private var isAllSelected = false
    @FocusState private var fieldFocused: Bool
    @AppStorage("search.recentRoutes") private var recentData: Data = Data()

    private var recent: [BusRoute] {
        (try? JSONDecoder().decode([BusRoute].self, from: recentData)) ?? []
    }

    var body: some View {
        VStack(spacing: 0) {
            header
            resultsList
            if useSystemKeyboard {
                // 緊貼在文字鍵盤上方，切回數字（路線）鍵盤不必伸手到右上角
                numberPadSwitchBar
            } else {
                RouteKeypad(text: $query, isAllSelected: $isAllSelected, onNearby: { router.push(.nearbyMap) }) {
                    useSystemKeyboard = true
                    fieldFocused = true
                }
            }
        }
        .toolbar(.hidden, for: .navigationBar)
        // 從路線頁、其他分頁返回：全選原本的文字，直接輸入就會蓋掉
        .onAppear(perform: selectAll)
        .onReceive(NotificationCenter.default.publisher(for: UITextField.textDidBeginEditingNotification)) { note in
            guard useSystemKeyboard, isAllSelected, let field = note.object as? UITextField else { return }
            // 等系統放好游標之後再全選，不然會被游標位置蓋掉
            DispatchQueue.main.async {
                guard fieldFocused else { return }
                field.selectAll(nil)
                isAllSelected = false
            }
        }
        .task(id: query) {
            await search()
        }
        .task {
            // 先在背景下載勾選縣市的路線清單（已下載過就直接讀本機），打字搜尋時不必等網路
            if settings.tdxConfigured { await TDXRouteIndex.shared.prepare(settings.tdxCities) }
        }
    }

    private func selectAll() {
        isAllSelected = !query.isEmpty
        // 文字鍵盤：叫出鍵盤並全選（見上面的 textDidBeginEditing）
        if useSystemKeyboard, isAllSelected { fieldFocused = true }
    }

    private func clear() {
        query = ""
        isAllSelected = false
    }

    private var header: some View {
        HStack(spacing: 10) {
            HStack(spacing: 6) {
                Image(systemName: "magnifyingglass").opacity(0.8)
                if useSystemKeyboard {
                    TextField("", text: $query, prompt: Text("輸入路線名稱").foregroundStyle(.white.opacity(0.7)))
                        .focused($fieldFocused)
                        .submitLabel(.search)
                        .autocorrectionDisabled()
                        .textInputAutocapitalization(.characters)
                        .tint(.white) // 游標用白色，否則與標題列漸層同色看不到
                } else {
                    // 自訂路線鍵盤不會叫出系統游標，自己畫一個閃爍的游標
                    HStack(spacing: 1) {
                        if !query.isEmpty {
                            Text(query)
                                .background {
                                    if isAllSelected {
                                        RoundedRectangle(cornerRadius: 3).fill(.white.opacity(0.4)).padding(.horizontal, -2)
                                    }
                                }
                                .accessibilityIdentifier("search.query")
                                .accessibilityValue(isAllSelected ? "已全選" : "")
                        }
                        if !isAllSelected { BlinkingCaret(resetKey: query) }
                        if query.isEmpty {
                            Text("輸入路線名稱").opacity(0.7).accessibilityIdentifier("search.query")
                        }
                    }
                    .frame(maxWidth: .infinity, alignment: .leading)
                    .contentShape(Rectangle())
                    // 點一下取消全選，接著原本的文字繼續輸入
                    .onTapGesture { isAllSelected = false }
                }
                if !query.isEmpty {
                    Button { clear() } label: { Image(systemName: "xmark.circle.fill").opacity(0.8) }
                        .accessibilityLabel("清除")
                }
            }
            .font(.system(size: 17))
            .padding(.horizontal, 10)
            .frame(height: 40)
            .background(RoundedRectangle(cornerRadius: 10).fill(.white.opacity(0.22)))
        }
        .foregroundStyle(.white)
        .padding(.horizontal, 12)
        .padding(.vertical, 10)
        .background(theme.gradient.ignoresSafeArea(edges: .top))
    }

    /// 文字鍵盤上方的列：切回數字（路線）鍵盤。
    private var numberPadSwitchBar: some View {
        Button {
            useSystemKeyboard = false
            fieldFocused = false
        } label: {
            Label("數字鍵盤", systemImage: "number").font(.system(size: 14)).keyStyle(.function, theme: theme)
        }
        .buttonStyle(.plain)
        .accessibilityLabel("切換為路線鍵盤")
        .accessibilityIdentifier("key.numberPad")
        .padding(.horizontal, 8)
        .padding(.vertical, 6)
        .background(Color(uiColor: .secondarySystemBackground).ignoresSafeArea(edges: .bottom))
    }

    @ViewBuilder
    private var resultsList: some View {
        List {
            if query.trimmed.isEmpty {
                if !recent.isEmpty {
                    Section {
                        ForEach(recent) { route in routeButton(route) }
                    } header: {
                        HStack {
                            Text("最近查詢")
                            Spacer()
                            Button("清除") { recentData = Data() }.font(.caption)
                        }
                    }
                } else {
                    Section {
                        Text("用下方鍵盤輸入路線，例如「307」、「紅5」、「藍1」。\n資料來源：\(settings.busSourceDescription)")
                            .font(.footnote)
                            .foregroundStyle(.secondary)
                    }
                }
            } else if let error {
                ErrorStateView(message: error) { Task { await search() } }
                    .listRowSeparator(.hidden)
            } else if isSearching && results.isEmpty {
                LoadingStateView(text: "搜尋中…").listRowSeparator(.hidden)
            } else if results.isEmpty {
                EmptyStateView(systemImage: "bus", title: "找不到「\(query)」",
                               message: settings.tdxConfigured ? "試試其他關鍵字，或到設定調整查詢縣市。" : "免金鑰模式只涵蓋臺北市聯營公車；設定 TDX 金鑰可查詢全台路線。")
                    .listRowSeparator(.hidden)
            } else {
                ForEach(results) { route in routeButton(route) }
            }
        }
        .listStyle(.plain)
        .scrollDismissesKeyboard(.immediately)
    }

    private func routeButton(_ route: BusRoute) -> some View {
        Button {
            remember(route)
            router.push(.route(route, focusStopID: nil, direction: nil))
        } label: {
            HStack(spacing: 14) {
                Text(route.name)
                    .font(.system(size: 20, weight: .semibold))
                    .frame(minWidth: 72, alignment: .leading)
                    .lineLimit(1)
                    .minimumScaleFactor(0.6)
                VStack(alignment: .leading, spacing: 2) {
                    Text(route.endpointsText).font(.subheadline).lineLimit(1)
                    Text([route.cityName, route.operatorName].filter { !$0.isEmpty }.joined(separator: "・"))
                        .font(.caption)
                        .foregroundStyle(.secondary)
                        .lineLimit(1)
                }
                Spacer(minLength: 0)
            }
            .contentShape(Rectangle())
        }
        .buttonStyle(.plain)
        .accessibilityIdentifier("route.\(route.name)")
    }

    private func search() async {
        let q = query.trimmed
        guard !q.isEmpty else {
            results = []
            error = nil
            return
        }
        try? await Task.sleep(nanoseconds: 250_000_000)
        if Task.isCancelled { return }
        isSearching = true
        defer { isSearching = false }
        do {
            let found = try await BusProviders.default.searchRoutes(q)
            if Task.isCancelled { return }
            // 有主線時不另外列出區間車（紅7區併在紅7 裡，點進去兩者都看得到）
            results = ShortTurnRoutes.collapse(found)
            error = nil
        } catch where !error.isCancellation {
            self.error = error.userMessage
        } catch {}
    }

    private func remember(_ route: BusRoute) {
        var list = recent.filter { $0.id != route.id }
        list.insert(route, at: 0)
        recentData = (try? JSONEncoder().encode(Array(list.prefix(12)))) ?? Data()
    }
}

/// 路線鍵盤：左側路線前綴（兩頁），右側數字。
struct RouteKeypad: View {
    @Binding var text: String
    /// 文字全選中：輸入會取代整串，刪除鍵清空
    @Binding var isAllSelected: Bool
    /// 最下排中間的「附近站牌」：打開附近站牌地圖
    var onNearby: () -> Void
    var onSystemKeyboard: () -> Void
    @State private var page = 0
    @Environment(\.theme) private var theme

    private let prefixPages: [[String]] = [
        ["紅", "藍", "綠", "棕", "橘", "小", "幹線", "市民"],
        ["F", "R", "快", "內科", "南軟", "跳蛙", "通勤", "觀光"],
    ]
    private let digits = [["1", "2", "3"], ["4", "5", "6"], ["7", "8", "9"]]

    /// 顏色路線的按鍵用該顏色當底色
    private static let prefixColors: [String: Color] = [
        "紅": Color(red: 0.89, green: 0.22, blue: 0.21),
        "藍": Color(red: 0.12, green: 0.44, blue: 0.82),
        "綠": Color(red: 0.18, green: 0.60, blue: 0.31),
        "棕": Color(red: 0.55, green: 0.35, blue: 0.23),
        "橘": Color(red: 0.95, green: 0.52, blue: 0.08),
    ]

    var body: some View {
        let prefixes = prefixPages[page]
        VStack(spacing: 6) {
            ForEach(0..<4, id: \.self) { row in
                HStack(spacing: 6) {
                    key(prefixes[row * 2], style: .prefix) { insert(prefixes[row * 2]) }
                    key(prefixes[row * 2 + 1], style: .prefix) { insert(prefixes[row * 2 + 1]) }
                    if row < 3 {
                        ForEach(digits[row], id: \.self) { d in
                            key(d, style: .digit) { insert(d) }
                        }
                    } else {
                        key("C", style: .function) { text = ""; isAllSelected = false }
                        key("0", style: .digit) { insert("0") }
                        Button {
                            (text, isAllSelected) = (Self.deleting(from: text, isAllSelected: isAllSelected), false)
                        } label: {
                            Image(systemName: "delete.left").font(.system(size: 20)).keyStyle(.function, theme: theme)
                        }
                        .buttonStyle(.plain)
                        .accessibilityLabel("刪除")
                    }
                }
            }
            HStack(spacing: 6) {
                Button {
                    page = (page + 1) % prefixPages.count
                } label: {
                    Label("更多路線", systemImage: "arrow.left.arrow.right").font(.system(size: 14)).keyStyle(.function, theme: theme)
                }
                .buttonStyle(.plain)
                Button(action: onNearby) {
                    Label("附近站牌", systemImage: "mappin.and.ellipse").font(.system(size: 14)).keyStyle(.function, theme: theme)
                }
                .buttonStyle(.plain)
                .accessibilityIdentifier("key.nearby")
                Button(action: onSystemKeyboard) {
                    Label("文字鍵盤", systemImage: "keyboard").font(.system(size: 14)).keyStyle(.function, theme: theme)
                }
                .buttonStyle(.plain)
            }
        }
        .padding(8)
        // 背景延伸到最下方分頁列後面，避免分頁列下方露出一條白邊
        .background(Color(uiColor: .secondarySystemBackground).ignoresSafeArea(edges: .bottom))
    }

    private func insert(_ new: String) {
        (text, isAllSelected) = (Self.inserting(new, into: text, isAllSelected: isAllSelected), false)
    }

    static func inserting(_ new: String, into text: String, isAllSelected: Bool) -> String {
        isAllSelected ? new : text + new
    }

    static func deleting(from text: String, isAllSelected: Bool) -> String {
        isAllSelected ? "" : String(text.dropLast())
    }

    private func key(_ title: String, style: KeyStyle, action: @escaping () -> Void) -> some View {
        Button(action: action) {
            Text(title)
                .font(.system(size: style == .digit ? 22 : 17, weight: style == .digit ? .regular : .medium))
                .keyStyle(style, theme: theme, fill: style == .prefix ? Self.prefixColors[title] : nil)
        }
        .buttonStyle(.plain)
        .accessibilityIdentifier("key.\(title)")
    }
}

enum KeyStyle {
    case digit, prefix, function
}

private extension View {
    /// `fill`：指定底色（顏色路線按鍵），文字改用白色。
    func keyStyle(_ style: KeyStyle, theme: AppTheme, fill: Color? = nil) -> some View {
        self
            .frame(maxWidth: .infinity)
            .frame(height: 44)
            .foregroundStyle(fill != nil ? Color.white : style == .prefix ? theme.accent : Color.primary)
            .background(
                RoundedRectangle(cornerRadius: 8)
                    .fill(fill ?? (style == .function ? Color(uiColor: .systemGray5) : Color(uiColor: .systemBackground)))
                    .shadow(color: .black.opacity(0.12), radius: 0, y: 1)
            )
            .contentShape(Rectangle())
    }
}

/// 仿系統文字游標：每 0.5 秒亮暗切換；內容改變時重新從「亮」開始，打字時游標不會消失。
private struct BlinkingCaret: View {
    var resetKey: String
    @State private var start = Date()

    var body: some View {
        TimelineView(.periodic(from: start, by: 0.5)) { context in
            let phase = Int((context.date.timeIntervalSince(start) + 0.05) / 0.5)
            RoundedRectangle(cornerRadius: 1)
                .frame(width: 2, height: 22)
                .opacity(phase % 2 == 0 ? 1 : 0)
        }
        .onChange(of: resetKey) { start = Date() }
        .accessibilityHidden(true)
    }
}
