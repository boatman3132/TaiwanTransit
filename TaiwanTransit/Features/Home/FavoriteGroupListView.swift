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
        let items = favorites.items(in: groupID)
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
                ForEach(items) { item in
                    Button {
                        router.push(.route(item.route, focusStopID: item.stopID, direction: item.direction))
                    } label: {
                        FavoriteRow(item: item, state: arrivals[item.key])
                    }
                    .buttonStyle(.plain)
                    .listRowInsets(EdgeInsets(top: 8, leading: 16, bottom: 8, trailing: 16))
                    .swipeActions {
                        Button(role: .destructive) { favorites.remove(item) } label: { Label("移除", systemImage: "trash") }
                    }
                }
                .onDelete { favorites.remove(at: $0, in: groupID) }
                .onMove { favorites.move(in: groupID, from: $0, to: $1) }

                RefreshFooter(countdown: countdown, lastUpdated: lastUpdated)
                    .listRowSeparator(.hidden)
            }
            .listStyle(.plain)
            .environment(\.editMode, .constant(isEditing ? .active : .inactive))
        }
    }
}

struct FavoriteRow: View {
    let item: FavoriteItem
    let state: ArrivalState?

    var body: some View {
        HStack(spacing: 14) {
            ETAPill(state: state)
            VStack(alignment: .leading, spacing: 3) {
                HStack(spacing: 4) {
                    Text(item.route.name).font(.subheadline.weight(.semibold)).foregroundStyle(.secondary)
                    Text(item.headsign).font(.subheadline).foregroundStyle(.secondary).lineLimit(1)
                }
                Text(item.stopName).font(.headline).lineLimit(1)
            }
            Spacer(minLength: 0)
        }
        .contentShape(Rectangle())
        .accessibilityElement(children: .combine)
    }
}
