import WidgetKit
import SwiftUI

struct FavoritesWidget: Widget {
    let kind = "FavoritesWidget"

    var body: some WidgetConfiguration {
        AppIntentConfiguration(kind: kind, intent: SelectGroupIntent.self, provider: FavoritesProvider()) { entry in
            FamilyAwareWidgetView(entry: entry)
        }
        .configurationDisplayName("即時查")
        .description("不用打開 App，直接看收藏站牌的公車多久會來。")
        .supportedFamilies([.systemSmall, .systemMedium, .systemLarge, .accessoryRectangular, .accessoryInline])
    }
}

@main
struct TaiwanTransitWidgetBundle: WidgetBundle {
    var body: some Widget {
        FavoritesWidget()
    }
}

#Preview(as: .systemMedium) {
    FavoritesWidget()
} timeline: {
    FavoritesEntry(date: Date(), groupName: "最愛", rows: FavoritesProvider.sampleRows, themeID: "lake")
}
