import XCTest
import SwiftUI
@testable import TaiwanTransit

/// 臺鐵車種名稱、高鐵車站時刻表上方站名跟著滑動的位置計算。
final class RailDisplayTests: XCTestCase {
    func testTrainTypeKeepsModelNumber() {
        // TDX 實際資料
        XCTAssertEqual(TDXRailMapper.cleanTypeName("自強(3000)(EMU3000 型電車)"), "自強3000")
        XCTAssertEqual(TDXRailMapper.cleanTypeName("自強(推拉式自強號且無自行車車廂)"), "自強")
        XCTAssertEqual(TDXRailMapper.cleanTypeName("自強(商務專開列車)"), "自強")
        XCTAssertEqual(TDXRailMapper.cleanTypeName("普悠瑪(普悠瑪)"), "普悠瑪", "括號裡重複的名稱不要接上去")
        XCTAssertEqual(TDXRailMapper.cleanTypeName("區間快"), "區間快")
        XCTAssertEqual(TDXRailMapper.cleanTypeName("自強（3000）"), "自強3000", "全形括號也一樣")
    }

    func testPageProgressFollowsTheFinger() {
        // 寬 400 的列表，第 3 頁往左滑了 100（四分之一頁）→ 位置在 3.25
        XCTAssertEqual(THSRTimetableView.pageProgress(page: 3, pageMinX: -100, pagerMinX: 0, width: 400)!, 3.25, accuracy: 0.001)
        // 下一頁同時在右邊 300 → 一樣是 3.25
        XCTAssertEqual(THSRTimetableView.pageProgress(page: 4, pageMinX: 300, pagerMinX: 0, width: 400)!, 3.25, accuracy: 0.001)
        // 停好時剛好是整數
        XCTAssertEqual(THSRTimetableView.pageProgress(page: 5, pageMinX: 20, pagerMinX: 20, width: 400)!, 5, accuracy: 0.001)
        // 完全不在畫面上的頁面不採用
        XCTAssertNil(THSRTimetableView.pageProgress(page: 7, pageMinX: 800, pagerMinX: 0, width: 400))
        XCTAssertNil(THSRTimetableView.pageProgress(page: 1, pageMinX: 0, pagerMinX: 0, width: 0))
    }

    func testTRAMapMarginsKeepTheStationAboveTheCard() {
        // iPhone 17 Pro、一般字體：上方 120、下方是卡片與查詢列
        let normal = TRAMapStationPicker.mapMargins(height: 874, topInset: 62, panel: 596)
        XCTAssertEqual(normal.top, 120)
        XCTAssertEqual(normal.bottom, 596)
        // 螢幕較矮（iPhone SE）或字體較大：中間至少留 100，中心在標題列以下、卡片以上
        for (height, topInset, panel) in [(667, 20, 596), (874, 62, 795), (667, 20, 1_300)] as [(CGFloat, CGFloat, CGFloat)] {
            let m = TRAMapStationPicker.mapMargins(height: height, topInset: topInset, panel: panel)
            XCTAssertGreaterThanOrEqual(height - m.top - m.bottom, 100)
            let center = (m.top + height - m.bottom) / 2
            XCTAssertGreaterThan(center, topInset + 46)
            XCTAssertLessThan(center, topInset + 110)
        }
    }

    func testDelayedTimes() {
        var trip = TrainTrip(trainNo: "123", typeName: "自強", departureTime: "11:59", arrivalTime: "23:50", endingStation: "屏東")
        XCTAssertNil(trip.delayedDepartureTime, "沒有誤點資料")
        trip.delayMinutes = 0
        XCTAssertNil(trip.delayedDepartureTime, "準點不改時間")
        trip.delayMinutes = 15
        XCTAssertEqual(trip.delayedDepartureTime, "12:14")
        XCTAssertEqual(trip.delayedArrivalTime, "00:05", "跨過午夜")
    }

    func testPlatformName() {
        XCTAssertEqual(TDXRailMapper.platformName("02"), "2")
        XCTAssertEqual(TDXRailMapper.platformName("3A"), "3A")
        XCTAssertEqual(TDXRailMapper.platformName("03A"), "3A")
        XCTAssertEqual(TDXRailMapper.platformName("10"), "10")
        XCTAssertNil(TDXRailMapper.platformName("00"), "00 代表還沒確定月台")
        XCTAssertNil(TDXRailMapper.platformName(" "))
        XCTAssertNil(TDXRailMapper.platformName(nil))
        let boards = [TDXRailRaw.TRAStationLiveBoard(TrainNo: "133", Platform: "2A"),
                      TDXRailRaw.TRAStationLiveBoard(TrainNo: "1203", Platform: "00")]
        XCTAssertEqual(TDXRailMapper.platformMap(boards), ["133": "2A"], "月台還沒確定的車次不列")
    }

    func testDelayColorLevels() {
        XCTAssertEqual(DelayedTimeText.DelayLevel(minutes: 1), .minor)
        XCTAssertEqual(DelayedTimeText.DelayLevel(minutes: 2), .minor, "2 分內用原色")
        XCTAssertEqual(DelayedTimeText.DelayLevel(minutes: 3), .yellow)
        XCTAssertEqual(DelayedTimeText.DelayLevel(minutes: 5), .yellow)
        XCTAssertEqual(DelayedTimeText.DelayLevel(minutes: 6), .orange)
        XCTAssertEqual(DelayedTimeText.DelayLevel(minutes: 9), .orange)
        XCTAssertEqual(DelayedTimeText.DelayLevel(minutes: 10), .red, "10 分以上紅色")
        XCTAssertEqual(DelayedTimeText.minutes(from: "11:59", to: "12:14"), 15)
        XCTAssertEqual(DelayedTimeText.minutes(from: "23:58", to: "00:03"), 5, "跨過午夜")
    }

    // MARK: 窄手機、大字級：發車時間不能被截成「21:…」

    /// 系統的字級：一般大小到輔助使用的最大一級
    private static let textSizes: [UIContentSizeCategory] = [
        .large, .extraLarge, .extraExtraLarge, .extraExtraExtraLarge, .accessibilityMedium, .accessibilityLarge,
        .accessibilityExtraLarge, .accessibilityExtraExtraLarge, .accessibilityExtraExtraExtraLarge,
    ]
    /// iPhone 的畫面寬度：SE 放大顯示、SE 與 mini、17、17 Pro、Plus、Pro Max
    private static let screenWidths: [CGFloat] = [320, 375, 390, 402, 430, 440]

    private func font(_ style: UIFont.TextStyle, _ weight: UIFont.Weight, _ size: UIContentSizeCategory) -> UIFont {
        let traits = UITraitCollection(preferredContentSizeCategory: size)
        return .monospacedDigitSystemFont(ofSize: UIFont.preferredFont(forTextStyle: style, compatibleWith: traits).pointSize, weight: weight)
    }

    private func width(_ text: String, _ style: UIFont.TextStyle, _ weight: UIFont.Weight, _ size: UIContentSizeCategory) -> CGFloat {
        (text as NSString).size(withAttributes: [.font: font(style, weight, size)]).width
    }

    private func scaled(_ length: CGFloat, _ style: UIFont.TextStyle, _ size: UIContentSizeCategory) -> CGFloat {
        UIFontMetrics(forTextStyle: style).scaledValue(for: length, compatibleWith: UITraitCollection(preferredContentSizeCategory: size))
    }

    /// 車站卡片的一欄：時間、月台，以及縮到最小的倒數，都要放得下
    func testStationCardRowsFitTheDepartureTime() {
        for size in Self.textSizes where size <= .extraExtraExtraLarge { // 卡片的字級上限
            let time = width("20:48", .body, .semibold, size)
            let platform = width("3A", .caption1, .bold, size) + 1 + 18 + 8
            let countdown = width("107分鐘後", .caption1, .semibold, size) * 0.5
            for screen in Self.screenWidths {
                // 卡片左右各留 12 + 16，兩欄之間 17
                let column = (screen - 56 - 17) / 2
                let isInline = column >= scaled(TRAMapStationPicker.inlineRowWidth, .title3, size)
                let needed = isInline ? time + 4 + platform + 8 + countdown : time + 8 + max(platform, countdown)
                XCTAssertLessThanOrEqual(needed, column + 0.5, "寬 \(screen)、\(size.rawValue)")
            }
        }
        // 一般大小：SE 以上都維持排成一行
        XCTAssertLessThanOrEqual(TRAMapStationPicker.inlineRowWidth, (375 - 56 - 17) / 2)
    }

    /// 查詢結果的一列：排成一列時全部放得下，不然時間自己一行要放得下
    func testResultRowsFitBothTimes() {
        for size in Self.textSizes {
            let arrow = UIImage(systemName: "arrow.right", withConfiguration: UIImage.SymbolConfiguration(font: font(.caption1, .regular, size)))
            let times = width("20:48", .title3, .semibold, size) * 2 + 12 + (arrow?.size.width ?? 0)
            let left = scaled(64, .subheadline, size)
            let fare = width("$1,350", .headline, .semibold, size)
            for screen in Self.screenWidths {
                // 清單與每一列左右各留 16
                let available = screen - 64
                if available >= scaled(TrainTripRow.oneLineWidth, .title3, size) {
                    XCTAssertLessThanOrEqual(left + 12 + times + 12 + 8 + 12 + fare, available, "寬 \(screen)、\(size.rawValue)")
                } else {
                    XCTAssertLessThanOrEqual(times * 0.6, available, "寬 \(screen)、\(size.rawValue)")
                }
            }
        }
        // 一般大小：SE 以上都維持排成一列
        XCTAssertLessThanOrEqual(TrainTripRow.oneLineWidth, 375 - 64)
    }

    func testShrinkingRowScalesEverythingTogether() {
        XCTAssertEqual(ShrinkingRow.scale(widths: [40, 30, 50], gaps: 8, available: 200), 1)
        XCTAssertEqual(ShrinkingRow.scale(widths: [40, 30, 50], gaps: 8, available: 128), 1, "剛好放得下")
        XCTAssertEqual(ShrinkingRow.scale(widths: [40, 30, 50], gaps: 8, available: 68), 0.5, "間距不縮小")
        XCTAssertEqual(ShrinkingRow.scale(widths: [40, 30, 50], gaps: 8, available: 5), 0)
        XCTAssertEqual(ShrinkingRow.scale(widths: [], gaps: 0, available: 0), 1)

        // 縮小後高度不變，左右兩欄的列高才會一致
        let host = UIHostingController(rootView: ShrinkingRow(spacing: 4, pinsLast: true) {
            Text("自強3000")
            Text("3254")
            Text("往新左營")
        }.lineLimit(1).minimumScaleFactor(0.4))
        let wide = host.sizeThatFits(in: CGSize(width: 400, height: 100))
        let narrow = host.sizeThatFits(in: CGSize(width: 110, height: 100))
        XCTAssertEqual(narrow.height, wide.height, accuracy: 0.5)
        XCTAssertEqual(narrow.width, 110, accuracy: 0.5)
    }
}
