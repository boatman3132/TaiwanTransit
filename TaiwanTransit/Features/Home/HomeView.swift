import SwiftUI

/// 首頁分頁：每個收藏群組一頁（一定至少有一個群組）
enum HomeTab: Hashable {
    case group(UUID)
}

struct HomeView: View {
    @Environment(AppRouter.self) private var router
    @Environment(AppSettings.self) private var settings
    @Environment(FavoritesStore.self) private var favorites
    @Environment(ReminderManager.self) private var reminders
    @Environment(LocationManager.self) private var location
    @Environment(\.scenePhase) private var scenePhase
    /// 離開 App 再回來的次數：每次回來都立刻重新查詢到站時間
    @State private var foregroundCount = 0
    @Environment(\.theme) private var theme

    @State private var model = HomeViewModel()
    /// 目前的分頁；還沒選（剛打開）時顯示第一個群組
    @State private var selectedTab: HomeTab?
    @State private var editingGroup: FavoriteGroup?
    @State private var creatingGroup = false
    @State private var isEditingList = false
    @State private var appliedInitialTab = false
    /// 依位置自動選群組的期限：打開 App 後這段時間內，定位更新了就重新判斷；使用者自己切換分頁就停止
    @State private var autoSelectUntil: Date?
    /// 最後一次自動選的分頁（用來分辨分頁是程式切的還是使用者點的）
    @State private var autoSelectedTab: HomeTab?
    @State private var backgroundedAt: Date?
    /// 代表站位置的快取（key：路線 ID#站牌 ID）
    @State private var mainStopLocations: [String: GeoPoint] = [:]

    /// 打開 App 後多久內允許依定位自動切換分頁
    private static let autoSelectWindow: TimeInterval = 15
    /// 回到背景超過這麼久再回來，視為重新打開 App
    private static let reopenAfter: TimeInterval = 3 * 60

    var body: some View {
        VStack(spacing: 0) {
            header
            content
        }
        .background(Color(uiColor: .systemBackground))
        .toolbar(.hidden, for: .navigationBar)
        .onReturnToForeground { foregroundCount += 1 }
        .task(id: [settings.refreshInterval, foregroundCount]) {
            await model.runRefreshLoop(interval: settings.refreshInterval, favorites: { itemsToRefresh }, reminders: reminders)
        }
        .onAppear {
            // 打開 App 時，有收藏就直接顯示第一個有站牌的群組（一開即看到站時間）；只在啟動時做一次
            guard !appliedInitialTab else { return }
            appliedInitialTab = true
            if let group = favorites.groups.first(where: { !favorites.items(in: $0.id).isEmpty }) ?? favorites.groups.first {
                select(.group(group.id))
            }
            // 再依目前位置，切到使用者可能正在等車的那個群組
            startAutoSelect()
        }
        .onChange(of: scenePhase) { _, phase in
            switch phase {
            case .background:
                backgroundedAt = Date()
            case .active:
                if let at = backgroundedAt, Date().timeIntervalSince(at) >= Self.reopenAfter { startAutoSelect() }
                backgroundedAt = nil
            default:
                break
            }
        }
        .onChange(of: location.location) { _, _ in
            Task { await autoSelectByLocation() }
        }
        .onChange(of: selectedTab) { _, tab in
            // 使用者自己切換分頁後就不再自動切換
            if tab != autoSelectedTab { autoSelectUntil = nil }
        }
        .sheet(item: $editingGroup) { group in
            GroupEditorSheet(group: group)
        }
        .sheet(isPresented: $creatingGroup) {
            GroupEditorSheet(group: nil) { newGroup in selectedTab = .group(newGroup.id) }
        }
    }

    /// 程式切換分頁（不算使用者操作）。
    private func select(_ tab: HomeTab) {
        autoSelectedTab = tab
        selectedTab = tab
    }

    private func startAutoSelect() {
        autoSelectUntil = Date().addingTimeInterval(Self.autoSelectWindow)
        autoSelectedTab = selectedTab
        Task { await autoSelectByLocation() }
    }

    /// 取每個群組的代表站（收藏最多路線的那站），切到離目前位置最近的群組。
    private func autoSelectByLocation() async {
        guard let until = autoSelectUntil, Date() < until, let here = location.location else { return }
        var stops: [(groupID: UUID, location: GeoPoint)] = []
        for group in favorites.groups {
            let items = favorites.items(in: group.id)
            guard let main = HomeGroupLocator.mainStop(of: items) else { continue }
            let cacheKey = "\(main.route.id)#\(main.stopID)"
            var point = mainStopLocations[cacheKey]
            if point == nil, let found = await HomeGroupLocator.location(ofMainStop: main, in: items) {
                point = found
                mainStopLocations[cacheKey] = found
                favorites.setLocation(found, for: main)
            }
            if let point { stops.append((group.id, point)) }
        }
        // 查站牌位置期間使用者可能已經自己切換分頁
        guard let until = autoSelectUntil, Date() < until,
              let id = HomeGroupLocator.nearestGroup(stops, to: here) else { return }
        if selectedTab != .group(id) {
            withAnimation(.easeOut(duration: 0.2)) { select(.group(id)) }
        }
    }

    /// 首頁每一頁都是收藏群組，所有收藏的到站時間都要更新
    private var itemsToRefresh: [FavoriteItem] { favorites.allItems }

    /// 目前顯示的分頁：沒選過或選的群組不見了，就用第一個群組
    private var currentTab: HomeTab? {
        if case .group(let id) = selectedTab, favorites.group(id) != nil { return selectedTab }
        return favorites.groups.first.map { .group($0.id) }
    }

    // MARK: Header

    private var header: some View {
        VStack(spacing: 0) {
            HStack(spacing: 12) {
                Button {
                    withAnimation(.easeOut(duration: 0.25)) { router.showSideMenu = true }
                } label: {
                    Image(systemName: "line.3.horizontal")
                        .font(.system(size: 22, weight: .medium))
                        .frame(width: 36, height: 36)
                }
                .accessibilityLabel("選單")

                // 搜尋公車路線改到最下方的「公車」分頁
                Text("搭車通")
                    .font(.system(size: 18, weight: .semibold))
                    .frame(maxWidth: .infinity)
                    .frame(height: 38)
                    .accessibilityAddTraits(.isHeader)

                Menu {
                    Button { creatingGroup = true } label: { Label("新增收藏群組", systemImage: "folder.badge.plus") }
                    if case .group(let id) = currentTab, let g = favorites.group(id) {
                        Button { isEditingList.toggle() } label: {
                            Label(isEditingList ? "完成編輯" : "編輯「\(g.name)」", systemImage: "arrow.up.arrow.down")
                        }
                    }
                    Button {
                        Task { await model.refreshArrivals(favorites: itemsToRefresh, reminders: reminders) }
                    } label: { Label("重新整理", systemImage: "arrow.clockwise") }
                    Button { router.push(.settings) } label: { Label("設定", systemImage: "gearshape") }
                } label: {
                    Image(systemName: "ellipsis")
                        .font(.system(size: 20, weight: .bold))
                        .frame(width: 36, height: 36)
                }
                .accessibilityLabel("更多")
                .accessibilityIdentifier("home.more")
            }
            .padding(.horizontal, 12)
            .padding(.top, 4)

            HomeTabBar(selected: tabBinding, onEdit: { editingGroup = $0 }, onAdd: { creatingGroup = true })
                .padding(.top, 12)
        }
        .foregroundStyle(.white)
        .background(theme.gradient.ignoresSafeArea(edges: .top))
        .onChange(of: selectedTab) { _, _ in
            isEditingList = false
        }
    }

    // MARK: Content

    /// 分頁列與內容共用的選取狀態（一定有值：沒選過時是第一個群組）
    private var tabBinding: Binding<HomeTab?> {
        Binding(get: { currentTab }, set: { selectedTab = $0 })
    }

    /// 各收藏群組排成一頁一頁，整體左右滑動就能切換分頁（和上方分頁列同步）
    private var content: some View {
        TabView(selection: tabBinding) {
            ForEach(favorites.groups) { group in
                let tab = HomeTab.group(group.id)
                // 只有目前這頁跟著「編輯」狀態，旁邊預先載入的頁面維持一般模式
                FavoriteGroupListView(groupID: group.id, arrivals: model.arrivals,
                                      isEditing: currentTab == tab ? $isEditingList : .constant(false),
                                      countdown: model.countdown, lastUpdated: model.lastUpdated, error: model.arrivalsError)
                    .tag(Optional(tab))
            }
        }
        .tabViewStyle(.page(indexDisplayMode: .never))
    }
}

// MARK: - Tabs

struct HomeTabBar: View {
    @Binding var selected: HomeTab?
    var onEdit: (FavoriteGroup) -> Void
    var onAdd: () -> Void
    @Environment(FavoritesStore.self) private var favorites
    @Environment(\.theme) private var theme

    var body: some View {
        ScrollViewReader { proxy in
            ScrollView(.horizontal, showsIndicators: false) {
                HStack(spacing: 22) {
                    ForEach(favorites.groups) { group in
                        let isSelected = selected == .group(group.id)
                        if isSelected {
                            Menu {
                                Button { onEdit(group) } label: { Label("重新命名", systemImage: "pencil") }
                                Button { onAdd() } label: { Label("新增群組", systemImage: "plus") }
                                if favorites.groups.count > 1 {
                                    Button(role: .destructive) {
                                        // 刪掉目前的群組後，改顯示旁邊的群組
                                        let groups = favorites.groups
                                        if let i = groups.firstIndex(where: { $0.id == group.id }) {
                                            let next = i + 1 < groups.count ? groups[i + 1] : groups[i - 1]
                                            selected = .group(next.id)
                                        }
                                        favorites.deleteGroup(group.id)
                                    } label: { Label("刪除群組", systemImage: "trash") }
                                }
                            } label: {
                                tabLabel(title: group.title + " ▾", isSelected: true)
                            }
                            .id(HomeTab.group(group.id))
                        } else {
                            tab(title: group.title, isSelected: false) { choose(.group(group.id)) }
                                .id(HomeTab.group(group.id))
                        }
                    }
                    Button(action: onAdd) {
                        Image(systemName: "plus").font(.system(size: 14, weight: .semibold)).opacity(0.7)
                            .padding(.bottom, 8)
                    }
                    .accessibilityLabel("新增群組")
                }
                .padding(.horizontal, 20)
            }
            .onChange(of: selected) { _, tab in
                // 左右滑動換頁時，分頁列跟著捲到目前的分頁
                guard let tab else { return }
                withAnimation(.easeOut(duration: 0.2)) { proxy.scrollTo(tab, anchor: .center) }
            }
        }
        .frame(height: 40)
    }

    /// 點分頁：內容區以滑動動畫換頁
    private func choose(_ tab: HomeTab) {
        withAnimation(.easeOut(duration: 0.25)) { selected = tab }
    }

    private func tab(title: String, isSelected: Bool, action: @escaping () -> Void) -> some View {
        Button(action: action) { tabLabel(title: title, isSelected: isSelected) }
            .buttonStyle(.plain)
    }

    private func tabLabel(title: String, isSelected: Bool) -> some View {
        VStack(spacing: 5) {
            Text(title)
                .font(.system(size: 16, weight: isSelected ? .semibold : .regular))
                .foregroundStyle(isSelected ? theme.highlight : .white.opacity(0.72))
            Capsule()
                .fill(isSelected ? theme.highlight : .clear)
                .frame(width: 26, height: 3)
        }
    }
}

// MARK: - Group editor

struct GroupEditorSheet: View {
    let group: FavoriteGroup?
    var onCreate: ((FavoriteGroup) -> Void)?
    @Environment(FavoritesStore.self) private var favorites
    @Environment(\.dismiss) private var dismiss
    @State private var name = ""
    @State private var emoji = ""

    private let emojiOptions = ["", "🏠", "🏢", "🏫", "❤️", "⭐️", "🌙", "🛒", "🏥", "🚉"]

    var body: some View {
        NavigationStack {
            Form {
                Section("群組名稱") {
                    TextField("例如：上班", text: $name)
                }
                Section("圖示") {
                    ScrollView(.horizontal, showsIndicators: false) {
                        HStack {
                            ForEach(emojiOptions, id: \.self) { e in
                                Button {
                                    emoji = e
                                } label: {
                                    Text(e.isEmpty ? "無" : e)
                                        .font(e.isEmpty ? .footnote : .title2)
                                        .frame(width: 44, height: 44)
                                        .background(RoundedRectangle(cornerRadius: 10).fill(emoji == e ? Color.accentColor.opacity(0.2) : Color(uiColor: .secondarySystemBackground)))
                                }
                                .buttonStyle(.plain)
                            }
                        }
                    }
                }
            }
            .navigationTitle(group == nil ? "新增群組" : "編輯群組")
            .navigationBarTitleDisplayMode(.inline)
            .toolbar {
                ToolbarItem(placement: .cancellationAction) { Button("取消") { dismiss() } }
                ToolbarItem(placement: .confirmationAction) {
                    Button("完成") {
                        if let group {
                            favorites.rename(group: group.id, to: name, emoji: emoji)
                        } else {
                            let g = favorites.addGroup(name: name, emoji: emoji)
                            onCreate?(g)
                        }
                        dismiss()
                    }
                }
            }
            .onAppear {
                name = group?.name ?? ""
                emoji = group?.emoji ?? ""
            }
        }
        .presentationDetents([.medium])
    }
}
