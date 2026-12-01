import SwiftUI

/// 首頁左側選單。
struct SideMenu: View {
    @Environment(AppRouter.self) private var router
    @Environment(\.theme) private var theme

    private struct Item: Identifiable {
        let id: String
        let title: String
        let icon: TransitIcon
        let action: (AppRouter) -> Void
    }

    private let items: [Item] = [
        Item(id: "search", title: "搜尋公車路線", icon: .symbol("magnifyingglass")) { $0.openSearch() },
        Item(id: "nearby", title: "附近站牌", icon: .symbol("mappin.and.ellipse")) { $0.openFromHome(.nearbyMap) },
        Item(id: "bike", title: "公共自行車", icon: .symbol("bicycle")) { $0.select(.bike) },
        Item(id: "metro", title: "捷運路線圖", icon: .image("LogoMetro")) { $0.select(.metro) },
        Item(id: "tra", title: "臺鐵時刻", icon: .image("LogoTRA")) { $0.select(.tra) },
        Item(id: "thsr", title: "高鐵時刻", icon: .image("LogoTHSR")) { $0.openFromHome(.rail(.thsr)) },
        Item(id: "groups", title: "管理收藏群組", icon: .symbol("folder")) { $0.openFromHome(.favoriteGroups) },
        Item(id: "theme", title: "主題顏色", icon: .symbol("paintpalette")) { $0.openFromHome(.themePicker) },
        Item(id: "settings", title: "設定", icon: .symbol("gearshape")) { $0.openFromHome(.settings) },
        Item(id: "about", title: "關於與資料來源", icon: .symbol("info.circle")) { $0.openFromHome(.about) },
    ]

    var body: some View {
        ZStack(alignment: .leading) {
            Color.black.opacity(0.35)
                .ignoresSafeArea()
                .onTapGesture { close() }
                .transition(.opacity)

            VStack(alignment: .leading, spacing: 0) {
                VStack(alignment: .leading, spacing: 6) {
                    Image(systemName: "bus.fill")
                        .font(.system(size: 30))
                        .padding(.bottom, 4)
                    Text("搭車通").font(.title2.bold())
                    Text("公車・捷運・臺鐵・高鐵・YouBike").font(.caption).opacity(0.85)
                }
                .foregroundStyle(.white)
                .padding(.horizontal, 22)
                .padding(.top, 70)
                .padding(.bottom, 22)
                .frame(maxWidth: .infinity, alignment: .leading)
                .background(theme.gradient)

                ScrollView {
                    VStack(alignment: .leading, spacing: 0) {
                        ForEach(items) { item in
                            Button {
                                withAnimation(.easeOut(duration: 0.2)) { item.action(router) }
                            } label: {
                                HStack(spacing: 16) {
                                    TransitIconView(icon: item.icon, color: theme.accent, size: 22, symbolSize: 17)
                                        .frame(width: 30)
                                    Text(item.title).foregroundStyle(.primary)
                                    Spacer()
                                }
                                .font(.body)
                                .padding(.horizontal, 22)
                                .frame(height: 50)
                                .contentShape(Rectangle())
                            }
                            .buttonStyle(.plain)
                            .accessibilityIdentifier("menu.\(item.id)")
                        }
                    }
                    .padding(.vertical, 8)
                }
            }
            .frame(width: 290)
            .frame(maxHeight: .infinity)
            .background(Color(uiColor: .systemBackground))
            .ignoresSafeArea(edges: .vertical)
            .transition(.move(edge: .leading))
            .gesture(DragGesture().onEnded { v in if v.translation.width < -60 { close() } })
        }
    }

    private func close() {
        withAnimation(.easeOut(duration: 0.22)) { router.showSideMenu = false }
    }
}
