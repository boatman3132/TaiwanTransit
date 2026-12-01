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
    @FocusState private var fieldFocused: Bool
    @AppStorage("search.recentRoutes") private var recentData: Data = Data()

    private var recent: [BusRoute] {
        (try? JSONDecoder().decode([BusRoute].self, from: recentData)) ?? []
    }

    var body: some View {
        VStack(spacing: 0) {
            header
            resultsList
            if !useSystemKeyboard {
                RouteKeypad(text: $query) {
                    useSystemKeyboard = true
                    fieldFocused = true
                }
            }
        }
        .toolbar(.hidden, for: .navigationBar)
        .task(id: query) {
            await search()
        }
        .task {
            // 先在背景下載勾選縣市的路線清單（已下載過就直接讀本機），打字搜尋時不必等網路
            if settings.tdxConfigured { await TDXRouteIndex.shared.prepare(settings.tdxCities) }
        }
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
                } else {
                    Text(query.isEmpty ? "輸入路線名稱" : query)
                        .opacity(query.isEmpty ? 0.7 : 1)
                        .frame(maxWidth: .infinity, alignment: .leading)
                        .contentShape(Rectangle())
                        .accessibilityIdentifier("search.query")
                }
                if !query.isEmpty {
                    Button { query = "" } label: { Image(systemName: "xmark.circle.fill").opacity(0.8) }
                        .accessibilityLabel("清除")
                }
            }
            .font(.system(size: 17))
            .padding(.horizontal, 10)
            .frame(height: 40)
            .background(RoundedRectangle(cornerRadius: 10).fill(.white.opacity(0.22)))
            if useSystemKeyboard {
                Button {
                    useSystemKeyboard = false
                    fieldFocused = false
                } label: {
                    Image(systemName: "number.square").font(.system(size: 22))
                }
                .accessibilityLabel("切換為路線鍵盤")
            }
        }
        .foregroundStyle(.white)
        .padding(.horizontal, 12)
        .padding(.vertical, 10)
        .background(theme.gradient.ignoresSafeArea(edges: .top))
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
            results = found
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
    var onSystemKeyboard: () -> Void
    @State private var page = 0
    @Environment(\.theme) private var theme

    private let prefixPages: [[String]] = [
        ["紅", "藍", "綠", "棕", "橘", "小", "幹線", "市民"],
        ["F", "R", "快", "內科", "南軟", "跳蛙", "通勤", "觀光"],
    ]
    private let digits = [["1", "2", "3"], ["4", "5", "6"], ["7", "8", "9"]]

    var body: some View {
        let prefixes = prefixPages[page]
        VStack(spacing: 6) {
            ForEach(0..<4, id: \.self) { row in
                HStack(spacing: 6) {
                    key(prefixes[row * 2], style: .prefix) { text += prefixes[row * 2] }
                    key(prefixes[row * 2 + 1], style: .prefix) { text += prefixes[row * 2 + 1] }
                    if row < 3 {
                        ForEach(digits[row], id: \.self) { d in
                            key(d, style: .digit) { text += d }
                        }
                    } else {
                        key("C", style: .function) { text = "" }
                        key("0", style: .digit) { text += "0" }
                        Button {
                            if !text.isEmpty { text.removeLast() }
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

    private func key(_ title: String, style: KeyStyle, action: @escaping () -> Void) -> some View {
        Button(action: action) {
            Text(title)
                .font(.system(size: style == .digit ? 22 : 17, weight: style == .digit ? .regular : .medium))
                .keyStyle(style, theme: theme)
        }
        .buttonStyle(.plain)
        .accessibilityIdentifier("key.\(title)")
    }
}

enum KeyStyle {
    case digit, prefix, function
}

private extension View {
    func keyStyle(_ style: KeyStyle, theme: AppTheme) -> some View {
        self
            .frame(maxWidth: .infinity)
            .frame(height: 44)
            .foregroundStyle(style == .prefix ? theme.accent : Color.primary)
            .background(
                RoundedRectangle(cornerRadius: 8)
                    .fill(style == .function ? Color(uiColor: .systemGray5) : Color(uiColor: .systemBackground))
                    .shadow(color: .black.opacity(0.12), radius: 0, y: 1)
            )
            .contentShape(Rectangle())
    }
}
