import SwiftUI

/// 首頁收藏群組（最愛、回家…）。
struct FavoriteGroupListView: View {
    let groupID: UUID
    let arrivals: [ArrivalKey: ArrivalState]
    @Binding var isEditing: Bool
    let countdown: Int
    let lastUpdated: Date?
    let error: String?

    @Environment(FavoritesStore.self) private var favorites
    @Environment(AppRouter.self) private var router
    /// 已按「顯示全部」展開的站（站名）
    @State private var expandedStops: Set<String> = []

    var body: some View {
        // 平常依到站時間排序（最快到站在上）；編輯（拖曳排序）時顯示自訂順序
        let manual = favorites.items(in: groupID)
        let items = isEditing ? manual : HomeViewModel.sortedByArrival(manual, arrivals: arrivals)
        // 同一群組幾乎都是同一站的不同路線：站名只在最上面顯示一次，列表重點放在路線
        let mainStopName = HomeGroupLocator.mainStop(of: manual)?.stopName
        // 收了好幾個站：每站分開列，各站只先顯示最快到站的幾班（編輯時照自訂順序）
        let sections = HomeViewModel.stopSections(manual, arrivals: isEditing ? [:] : arrivals)
        if items.isEmpty {
            ScrollView {
                EmptyStateView(systemImage: "heart.text.square", title: "還沒有收藏站牌",
                               message: "在路線頁點選站牌，或在附近站牌按 ♡，就能把常搭的公車加到這裡，打開 App 就能看到到站時間。")
                    .padding(.top, 40)
                Button {
                    router.openSearch()
                } label: {
                    Label("搜尋公車路線", systemImage: "magnifyingglass")
                }
                .buttonStyle(.borderedProminent)
            }
        } else {
            List {
                if let error {
                    Text(error).font(.footnote).foregroundStyle(.secondary)
                }
                if sections.count > 1 && isEditing {
                    stopOrderEditor(sections)
                } else if sections.count > 1 {
                    ForEach(sections) { section in
                        stopSection(section)
                    }
                } else {
                    if let mainStopName {
                        stopHeader(mainStopName)
                    }
                    ForEach(items) { item in
                        row(item, showsStopName: item.stopName != mainStopName)
                    }
                    // 只在編輯模式提供刪除（給 nil 時列表不會出現左滑刪除）
                    .onDelete(perform: isEditing ? { offsets in offsets.map { items[$0] }.forEach(favorites.remove) } : nil)
                    .onMove { favorites.move(in: groupID, from: $0, to: $1) }
                }

                RefreshFooter(countdown: countdown, lastUpdated: lastUpdated)
                    .listRowSeparator(.hidden)
            }
            .listStyle(.plain)
            // 讓「顯示全部／收合」、多站的站名這種矮列可以比預設的 44pt 矮
            .environment(\.defaultMinListRowHeight, 20)
            .animation(.default, value: items.map(\.id))
            .animation(.default, value: expandedStops)
            .environment(\.editMode, .constant(isEditing ? .active : .inactive))
        }
    }

    /// 多站群組的編輯畫面：上方拖曳調整站的上下順序，下方各站的路線可以刪除
    @ViewBuilder
    private func stopOrderEditor(_ sections: [HomeViewModel.StopSection]) -> some View {
        Text("拖曳右側 ≡ 調整站牌的上下順序")
            .font(.footnote)
            .foregroundStyle(.secondary)
            .listRowSeparator(.hidden)
        ForEach(sections) { section in
            HStack(spacing: 10) {
                Image(systemName: "mappin.and.ellipse")
                    .foregroundStyle(.secondary)
                VStack(alignment: .leading, spacing: 2) {
                    Text(section.stopName)
                        .font(.body.weight(.semibold))
                    Text(section.items.map(\.route.name).joined(separator: "、"))
                        .font(.caption)
                        .foregroundStyle(.secondary)
                        .lineLimit(1)
                }
            }
            .padding(.vertical, 4)
            .accessibilityElement(children: .combine)
            .accessibilityHint("可拖曳調整順序")
        }
        .onMove { favorites.moveStops(in: groupID, from: $0, to: $1) }

        Text("移除路線")
            .font(.footnote)
            .foregroundStyle(.secondary)
            .padding(.top, 12)
            .listRowSeparator(.hidden)
        // 每站包成一個 Section：ForEach 裡再包 ForEach 時，List 不會顯示刪除鈕
        ForEach(sections) { section in
            Section {
                stopHeader(section.stopName)
                    .padding(.vertical, 3)
                    .listRowInsets(EdgeInsets(top: 7, leading: 16, bottom: 0, trailing: 16))
                ForEach(section.items) { item in
                    row(item, showsStopName: false)
                }
                .onDelete { offsets in offsets.map { section.items[$0] }.forEach(favorites.remove) }
            }
        }
    }

    /// 一個站：站名、最快到站的幾班，超過的收進按鈕
    @ViewBuilder
    private func stopSection(_ section: HomeViewModel.StopSection) -> some View {
        let limit = HomeViewModel.collapsedCount
        let expanded = expandedStops.contains(section.stopName)
        let hidden = section.items.count - limit
        // 站與站之間不留多餘空白：站名列上方只留一點距離、下方緊接班次
        // 站名列上下各留 3pt 給圖釘圖示（圖示比文字高，列太矮時下緣會被切掉），外側邊距相對減少，總空白幾乎不變
        stopHeader(section.stopName)
            .padding(.vertical, 3)
            .listRowInsets(EdgeInsets(top: 7, leading: 16, bottom: 0, trailing: 16))
        ForEach(expanded ? section.items : Array(section.items.prefix(limit))) { item in
            row(item, showsStopName: false)
        }
        if hidden > 0 {
            Button {
                if expanded { expandedStops.remove(section.stopName) } else { expandedStops.insert(section.stopName) }
            } label: {
                Label(expanded ? "收合" : "顯示全部（還有 \(hidden) 班）",
                      systemImage: expanded ? "chevron.up" : "chevron.down")
                    .font(.caption.weight(.medium))
                    .imageScale(.small)
                    .frame(maxWidth: .infinity, minHeight: 24)
                    .contentShape(Rectangle())
            }
            .buttonStyle(.borderless)
            // 不要太佔高度：緊貼上方最後一班，比一般列矮，字也小一點
            .listRowInsets(EdgeInsets(top: 0, leading: 16, bottom: 0, trailing: 16))
            .listRowSeparator(.hidden)
            .accessibilityHint("\(section.stopName)")
        }
    }

    private func stopHeader(_ name: String) -> some View {
        Label(name, systemImage: "mappin.and.ellipse")
            .font(.subheadline.weight(.semibold))
            .foregroundStyle(.secondary)
            .listRowSeparator(.hidden)
            .accessibilityAddTraits(.isHeader)
    }

    private func row(_ item: FavoriteItem, showsStopName: Bool) -> some View {
        Button {
            router.push(.route(item.route, focusStopID: item.stopID, direction: item.direction))
        } label: {
            FavoriteRow(item: item, state: arrivals[item.key], showsStopName: showsStopName)
        }
        .buttonStyle(.plain)
        .listRowInsets(EdgeInsets(top: 8, leading: 16, bottom: 8, trailing: 16))
        // 首頁左右滑動是切換分頁，所以單列不做滑動刪除：改用長按選單，或「編輯」模式的刪除鈕
        .contextMenu {
            Button(role: .destructive) { favorites.remove(item) } label: { Label("移除", systemImage: "trash") }
        }
    }
}

struct FavoriteRow: View {
    let item: FavoriteItem
    let state: ArrivalState?
    /// 這筆的站和群組代表站不同時才顯示站名
    var showsStopName = true

    var body: some View {
        HStack(spacing: 14) {
            ETAPill(state: state)
            VStack(alignment: .leading, spacing: 2) {
                Text(item.route.name)
                    .font(.title3.weight(.bold))
                    .lineLimit(1)
                    .minimumScaleFactor(0.8)
                HStack(spacing: 4) {
                    Text(item.headsign).lineLimit(1)
                    if showsStopName {
                        Text("・\(item.stopName)").lineLimit(1)
                    }
                    if let departure = state?.departureText() {
                        Text("・\(departure)").lineLimit(1).layoutPriority(1)
                    }
                }
                .font(.subheadline)
                .foregroundStyle(.secondary)
            }
            Spacer(minLength: 0)
        }
        .contentShape(Rectangle())
        .accessibilityElement(children: .combine)
    }
}
