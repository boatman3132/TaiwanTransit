import SwiftUI

enum HomeTab: Hashable {
    case recommend
    case group(UUID)
}

struct HomeView: View {
    @Environment(AppRouter.self) private var router
    @Environment(AppSettings.self) private var settings
    @Environment(FavoritesStore.self) private var favorites
    @Environment(ReminderManager.self) private var reminders
    @Environment(\.theme) private var theme

    @State private var model = HomeViewModel()
    @State private var selectedTab: HomeTab = .recommend
    @State private var editingGroup: FavoriteGroup?
    @State private var creatingGroup = false
    @State private var isEditingList = false
    @State private var appliedInitialTab = false

    var body: some View {
        VStack(spacing: 0) {
            header
            content
        }
        .background(Color(uiColor: .systemBackground))
        .toolbar(.hidden, for: .navigationBar)
        .task(id: RefreshKey(interval: settings.refreshInterval, onRecommend: selectedTab == .recommend)) {
            // 切換推薦頁／收藏群組時重新開始：切到收藏群組會立刻更新一次
            await model.runRefreshLoop(interval: settings.refreshInterval, favorites: { itemsToRefresh }, reminders: reminders)
        }
        .onAppear {
            // 打開 App 時，有收藏就直接顯示第一個有站牌的群組（一開即看到站時間）；只在啟動時做一次
            guard !appliedInitialTab else { return }
            appliedInitialTab = true
            if let group = favorites.groups.first(where: { !favorites.items(in: $0.id).isEmpty }) {
                selectedTab = .group(group.id)
            }
        }
        .sheet(item: $editingGroup) { group in
            GroupEditorSheet(group: group)
        }
        .sheet(isPresented: $creatingGroup) {
            GroupEditorSheet(group: nil) { newGroup in selectedTab = .group(newGroup.id) }
        }
    }

    private struct RefreshKey: Hashable {
        var interval: Int
        var onRecommend: Bool
    }

    /// 推薦頁只更新有到站提醒的收藏站牌；收藏群組分頁全部更新
    private var itemsToRefresh: [FavoriteItem] {
        HomeViewModel.itemsToRefresh(favorites.allItems, onRecommend: selectedTab == .recommend) {
            reminders.isActive(route: $0.route, stopID: $0.stopID)
        }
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
                    if case .group(let id) = selectedTab, let g = favorites.group(id) {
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

            HomeTabBar(selected: $selectedTab, onEdit: { editingGroup = $0 }, onAdd: { creatingGroup = true })
                .padding(.top, 12)
        }
        .foregroundStyle(.white)
        .background(theme.gradient.ignoresSafeArea(edges: .top))
        .onChange(of: selectedTab) { _, _ in
            isEditingList = false
        }
    }

    // MARK: Content

    @ViewBuilder
    private var content: some View {
        switch selectedTab {
        case .recommend:
            RecommendView()
        case .group(let id):
            if favorites.group(id) != nil {
                FavoriteGroupListView(groupID: id, arrivals: model.arrivals, isEditing: $isEditingList,
                                      countdown: model.countdown, lastUpdated: model.lastUpdated, error: model.arrivalsError)
            } else {
                RecommendView().onAppear { selectedTab = .recommend }
            }
        }
    }
}

// MARK: - Tabs

struct HomeTabBar: View {
    @Binding var selected: HomeTab
    var onEdit: (FavoriteGroup) -> Void
    var onAdd: () -> Void
    @Environment(FavoritesStore.self) private var favorites
    @Environment(\.theme) private var theme

    var body: some View {
        ScrollView(.horizontal, showsIndicators: false) {
            HStack(spacing: 22) {
                tab(title: "推薦", isSelected: selected == .recommend) { selected = .recommend }
                ForEach(favorites.groups) { group in
                    let isSelected = selected == .group(group.id)
                    if isSelected {
                        Menu {
                            Button { onEdit(group) } label: { Label("重新命名", systemImage: "pencil") }
                            Button { onAdd() } label: { Label("新增群組", systemImage: "plus") }
                            if favorites.groups.count > 1 {
                                Button(role: .destructive) {
                                    selected = .recommend
                                    favorites.deleteGroup(group.id)
                                } label: { Label("刪除群組", systemImage: "trash") }
                            }
                        } label: {
                            tabLabel(title: group.title + " ▾", isSelected: true)
                        }
                    } else {
                        tab(title: group.title, isSelected: false) { selected = .group(group.id) }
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
        .frame(height: 40)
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
