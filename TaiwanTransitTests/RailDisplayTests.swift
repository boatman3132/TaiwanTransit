import XCTest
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
}
