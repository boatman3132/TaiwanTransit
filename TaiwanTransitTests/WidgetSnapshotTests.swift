import XCTest
import SwiftUI
import WidgetKit
@testable import TaiwanTransit

/// 把小工具各尺寸渲染成圖片（附加在測試結果中），確認版面正常、沒有截斷。
@MainActor
final class WidgetSnapshotTests: XCTestCase {
    private func render(_ family: WidgetFamily, size: CGSize, entry: FavoritesEntry) throws -> UIImage {
        let theme = AppTheme.with(id: entry.themeID)
        let content = FavoritesWidgetView(entry: entry, family: family)
            .padding(16)
            .frame(width: size.width, height: size.height)
            .background(theme.gradient)
            .clipShape(RoundedRectangle(cornerRadius: 22))
        let renderer = ImageRenderer(content: content)
        renderer.scale = 3
        return try XCTUnwrap(renderer.uiImage, "\(family) 渲染失敗")
    }

    private func attach(_ image: UIImage, name: String) {
        let a = XCTAttachment(image: image)
        a.name = name
        a.lifetime = .keepAlways
        add(a)
    }

    func testRenderAllFamiliesWithData() throws {
        let entry = FavoritesEntry(date: Date(), groupName: "最愛", rows: FavoritesProvider.sampleRows, themeID: "lake")
        let sizes: [(WidgetFamily, CGSize, String)] = [
            (.systemSmall, CGSize(width: 170, height: 170), "small"),
            (.systemMedium, CGSize(width: 364, height: 170), "medium"),
            (.systemLarge, CGSize(width: 364, height: 382), "large"),
        ]
        for (family, size, name) in sizes {
            let image = try render(family, size: size, entry: entry)
            XCTAssertEqual(image.size.width, size.width, accuracy: 1)
            attach(image, name: "widget-\(name)")
        }
    }

    /// 還沒發車、依時刻表推算的時間（下面有「預估」小字）
    func testRenderScheduled() throws {
        let scheduled = ArrivalState.scheduled(ScheduledArrival(departure: Date() + 600, arrival: Date() + 900, origin: "內湖"))
        let entry = FavoritesEntry(date: Date(), groupName: "最愛",
                                   rows: FavoritesProvider.sampleRows.map { FavoriteArrival(item: $0.item, state: scheduled) }, themeID: "lake")
        attach(try render(.systemMedium, size: CGSize(width: 364, height: 170), entry: entry), name: "widget-medium-scheduled")
        attach(try render(.systemLarge, size: CGSize(width: 364, height: 382), entry: entry), name: "widget-large-scheduled")
    }

    func testRenderEmptyAndOtherTheme() throws {
        let empty = FavoritesEntry(date: Date(), groupName: "回家🏠", rows: [], themeID: "sunset")
        attach(try render(.systemMedium, size: CGSize(width: 364, height: 170), entry: empty), name: "widget-medium-empty")
        let errorEntry = FavoritesEntry(date: Date(), groupName: "最愛",
                                        rows: FavoritesProvider.sampleRows.map { FavoriteArrival(item: $0.item, state: nil) },
                                        themeID: "night", error: "無法更新")
        attach(try render(.systemMedium, size: CGSize(width: 364, height: 170), entry: errorEntry), name: "widget-medium-error")
    }

    func testEntryUsesFavoritesFromSharedStore() async throws {
        // 小工具讀取的收藏資料格式與 App 相同
        let defaults = try XCTUnwrap(UserDefaults(suiteName: "test.widget.\(UUID().uuidString)"))
        var data = FavoritesData.initial
        let item = FavoritesProvider.sampleRows[0].item
        data.items.append(item)
        FavoritesPersistence.save(data, to: defaults)
        let loaded = FavoritesPersistence.load(from: defaults)
        XCTAssertEqual(loaded.items(in: FavoritesData.favoritesGroupID).first?.stopName, item.stopName)
    }
}
