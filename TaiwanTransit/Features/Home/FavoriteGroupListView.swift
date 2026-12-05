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

    var body: some View {
        // 平常依到站時間排序（最快到站在上）；編輯（拖曳排序）時顯示自訂順序
        let manual = favorites.items(in: groupID)
        let items = isEditing ? manual : HomeViewModel.sortedByArrival(manual, arrivals: arrivals)
        // 同一群組幾乎都是同一站的不同路線：站名只在最上面顯示一次，列表重點放在路線
        let mainStopName = HomeGroupLocator.mainStop(of: manual)?.stopName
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
                if let mainStopName {
                    Label(mainStopName, systemImage: "mappin.and.ellipse")
                        .font(.subheadline.weight(.semibold))
                        .foregroundStyle(.secondary)
                        .listRowSeparator(.hidden)
                        .accessibilityAddTraits(.isHeader)
                }
                if let error {
                    Text(error).font(.footnote).foregroundStyle(.secondary)
                }
                ForEach(items) { item in
                    Button {
                        router.push(.route(item.route, focusStopID: item.stopID, direction: item.direction))
                    } label: {
                        FavoriteRow(item: item, state: arrivals[item.key],
                                    showsStopName: item.stopName != mainStopName)
                    }
                    .buttonStyle(.plain)
                    .listRowInsets(EdgeInsets(top: 8, leading: 16, bottom: 8, trailing: 16))
                    .swipeActions {
                        Button(role: .destructive) { favorites.remove(item) } label: { Label("移除", systemImage: "trash") }
                    }
                }
                .onDelete { offsets in offsets.map { items[$0] }.forEach(favorites.remove) }
                .onMove { favorites.move(in: groupID, from: $0, to: $1) }

                RefreshFooter(countdown: countdown, lastUpdated: lastUpdated)
                    .listRowSeparator(.hidden)
            }
            .listStyle(.plain)
            .animation(.default, value: items.map(\.id))
            .environment(\.editMode, .constant(isEditing ? .active : .inactive))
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
