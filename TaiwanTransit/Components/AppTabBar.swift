import SwiftUI

/// 最下方分頁列：滿版、半透明霧面背景（不用 iOS 26 系統分頁列的玻璃效果），所有畫面都會顯示。
///
/// 系統分頁列由 `hidesSystemTabBar()` 隱藏；這條分頁列疊在所有分頁上方（`RootView`），
/// 每一頁再用 `reservesAppTabBarSpace()` 在底部留出分頁列的高度：內容停在分頁列上方，
/// 地圖與列表則可以延伸到分頁列後面，透出霧面效果。
struct AppTabBar: View {
    @Environment(AppRouter.self) private var router
    @Environment(\.theme) private var theme

    /// 分頁列高度（不含 Home 指示條）
    static let barHeight: CGFloat = 50

    private enum Icon {
        case symbol(String)
        case asset(String)
    }

    private struct Item: Identifiable {
        let tab: AppTab
        let title: String
        let icon: Icon
        var id: AppTab { tab }
    }

    private let items: [Item] = [
        Item(tab: .home, title: "首頁", icon: .symbol("house.fill")),
        Item(tab: .search, title: "公車", icon: .asset("TabBus")),
        Item(tab: .bike, title: "YouBike", icon: .symbol("bicycle")),
        Item(tab: .tra, title: "臺鐵", icon: .asset("TabTRA")),
        Item(tab: .metro, title: "捷運", icon: .asset("TabMetro")),
    ]

    var body: some View {
        HStack(spacing: 0) {
            ForEach(items) { item in
                button(item)
            }
        }
        .frame(height: Self.barHeight)
        // 霧面材質會延伸到 Home 指示條後方
        .background(.thinMaterial)
        .overlay(alignment: .top) {
            Rectangle()
                .fill(Color.primary.opacity(0.15))
                .frame(height: 1 / 3)
        }
        .accessibilityElement(children: .contain)
        .accessibilityIdentifier("app.tabBar")
    }

    private func button(_ item: Item) -> some View {
        let isSelected = router.tab == item.tab
        return Button {
            router.tapTab(item.tab)
        } label: {
            VStack(spacing: 2) {
                icon(item.icon)
                    .frame(height: 27)
                Text(item.title)
                    .font(.system(size: 10, weight: .medium))
                    .lineLimit(1)
            }
            .foregroundStyle(isSelected ? theme.accent : Color(uiColor: .systemGray))
            .frame(maxWidth: .infinity, maxHeight: .infinity)
            .contentShape(Rectangle())
        }
        .buttonStyle(.plain)
        .accessibilityLabel(item.title)
        .accessibilityAddTraits(isSelected ? [.isButton, .isSelected] : .isButton)
    }

    @ViewBuilder
    private func icon(_ icon: Icon) -> some View {
        switch icon {
        case .symbol(let name):
            Image(systemName: name)
                .font(.system(size: 20, weight: .regular))
        case .asset(let name):
            Image(name)
                .renderingMode(.template)
        }
    }
}

extension EnvironmentValues {
    /// 最下方分頁列目前是否顯示（鍵盤打開時會被蓋住，不必再留空間）
    @Entry var appTabBarVisible = true
}

/// 在頁面底部留出 `AppTabBar` 的高度（加在安全區上，Home 指示條另外算）。
private struct AppTabBarSpace: ViewModifier {
    @Environment(\.appTabBarVisible) private var visible

    func body(content: Content) -> some View {
        content.safeAreaInset(edge: .bottom, spacing: 0) {
            Color.clear
                .frame(height: visible ? AppTabBar.barHeight : 0)
                .allowsHitTesting(false)
        }
    }
}

extension View {
    /// 隱藏系統分頁列（iOS 26 為玻璃效果），改用 `AppTabBar`。
    func hidesSystemTabBar() -> some View {
        toolbar(.hidden, for: .tabBar)
    }

    /// 頁面底部留出最下方分頁列的空間（每個分頁的根畫面與推入的頁面都要加）。
    func reservesAppTabBarSpace() -> some View {
        modifier(AppTabBarSpace())
    }
}
