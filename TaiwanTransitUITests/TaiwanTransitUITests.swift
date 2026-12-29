import XCTest
import CoreLocation

/// 端對端操作測試（使用真實開放資料，需要網路）。
final class TaiwanTransitUITests: XCTestCase {
    var app: XCUIApplication!

    override func setUp() {
        continueAfterFailure = false
        app = XCUIApplication()
        // -uiTesting：使用獨立的測試儲存區，清空資料時不會動到使用者自己的收藏與 TDX 金鑰
        app.launchArguments = ["-uiTesting", "YES", "-resetState", "YES"]
        addUIInterruptionMonitor(withDescription: "系統權限") { alert in
            for title in ["使用App時允許", "允許", "Allow While Using App", "Allow", "打開", "Open"] where alert.buttons[title].exists {
                alert.buttons[title].tap()
                return true
            }
            return false
        }
    }

    /// 最下方分頁列（自己畫的半透明霧面分頁列，不是系統 UITabBar）
    private var tabBar: XCUIElement {
        app.descendants(matching: .any)["app.tabBar"]
    }

    private func element(containing text: String) -> XCUIElement {
        app.descendants(matching: .any).matching(NSPredicate(format: "label CONTAINS %@", text)).firstMatch
    }

    /// 第一個看得到（可點）的班次列；結果清單會自動捲到下一班，前面幾列可能在畫面外
    private func firstVisibleTrain(timeout: TimeInterval = 10) -> XCUIElement? {
        let trains = app.buttons.matching(NSPredicate(format: "identifier BEGINSWITH 'train.'"))
        guard trains.firstMatch.waitForExistence(timeout: timeout) else { return nil }
        sleep(1) // 等自動捲動結束
        for i in 0..<min(trains.count, 30) {
            let t = trains.element(boundBy: i)
            if t.exists && t.isHittable && t.frame.minY > 120 { return t }
        }
        return nil
    }

    /// 臺北車站
    private static let taipei = CLLocation(latitude: 25.0478, longitude: 121.5170)

    private func attachScreenshot(_ name: String) {
        let attachment = XCTAttachment(screenshot: app.screenshot())
        attachment.name = name
        attachment.lifetime = .keepAlways
        add(attachment)
    }

    // MARK: 搜尋 → 路線動態 → 加入最愛 → 首頁最愛

    func testSearchRouteAddFavoriteAndSeeItOnHome() {
        app.launch()
        // 搜尋公車路線在最下方的「公車」分頁
        let search = tabBar.buttons["公車"]
        XCTAssertTrue(search.waitForExistence(timeout: 10))
        search.tap()

        for key in ["3", "0", "7"] { app.buttons["key.\(key)"].tap() }
        let result = app.buttons["route.307"]
        XCTAssertTrue(result.waitForExistence(timeout: 30), "搜尋結果沒有 307")
        attachScreenshot("search-307")
        result.tap()

        XCTAssertTrue(app.buttons["direction.0"].waitForExistence(timeout: 30), "路線頁沒有方向分頁")
        XCTAssertTrue(element(containing: "往撫遠街").exists)
        XCTAssertTrue(element(containing: "往板橋").exists)

        // 到站時間載入（任何一個狀態文字出現即可）
        let anyETA = app.descendants(matching: .any).matching(NSPredicate(format: "label CONTAINS '分' OR label CONTAINS '未發車' OR label CONTAINS '進站中' OR label CONTAINS '將到站' OR label CONTAINS '未營運' OR label CONTAINS '末班駛離'")).firstMatch
        XCTAssertTrue(anyETA.waitForExistence(timeout: 30), "到站時間沒有載入")
        attachScreenshot("route-307")

        // 切換方向
        app.buttons["direction.1"].tap()
        XCTAssertTrue(element(containing: "撫遠街").waitForExistence(timeout: 5))
        app.buttons["direction.0"].tap()

        // 點一下列表中的站牌只會定位，不會跳出選單
        let stop = app.descendants(matching: .any)
            .matching(NSPredicate(format: "identifier == 'stopRow' AND label CONTAINS %@", "新月橋")).firstMatch
        XCTAssertTrue(stop.waitForExistence(timeout: 10))
        stop.tap()
        XCTAssertFalse(app.buttons["加入「最愛」"].waitForExistence(timeout: 2), "點一下站牌不應跳出選單")
        // 長按才跳出站牌選單 → 加入最愛
        stop.press(forDuration: 1.0)
        let add = app.buttons["加入「最愛」"]
        XCTAssertTrue(add.waitForExistence(timeout: 5), "沒有出現站牌動作選單")
        XCTAssertTrue(app.staticTexts["新月橋"].exists, "選單不是剛點的站牌")
        add.tap()
        XCTAssertTrue(app.buttons["已加入「最愛」"].waitForExistence(timeout: 3))
        attachScreenshot("stop-action")
        app.buttons["完成"].tap()

        // 回首頁
        app.buttons["關閉"].tap()
        XCTAssertTrue(app.buttons["key.1"].waitForExistence(timeout: 5), "關閉路線頁後應回到公車分頁")
        // 返回查詢頁時原本的「307」是全選狀態：直接輸入就取代
        attachScreenshot("search-selected")
        app.buttons["key.5"].tap()
        XCTAssertEqual(app.staticTexts["search.query"].label, "5", "返回後輸入應該取代原本的路線")
        app.buttons["key.2"].tap()
        XCTAssertEqual(app.staticTexts["search.query"].label, "52", "取代之後接著輸入")
        // 首頁預設就在「最愛」群組
        tabBar.buttons["首頁"].tap()
        XCTAssertTrue(element(containing: "新月橋").waitForExistence(timeout: 10), "首頁最愛沒有剛加入的站牌")
        attachScreenshot("home-favorites")
    }

    // MARK: 路線地圖：整條路線都在時刻表上方

    func testRouteMapShowsWholeRouteAboveTimetable() {
        // 人在高雄，附近沒有 307 的站牌：一打開就顯示整條路線
        XCUIDevice.shared.location = XCUILocation(location: CLLocation(latitude: 22.6396, longitude: 120.3021))
        defer { XCUIDevice.shared.location = XCUILocation(location: Self.taipei) }
        app.launchArguments += ["-deeplink", "taiwantransit://route/307"]
        app.launch()
        // 最北邊與最南邊的站
        let north = app.descendants(matching: .any)["莊敬里"].firstMatch
        let south = app.descendants(matching: .any)["中和高中(員山路)"].firstMatch
        XCTAssertTrue(south.waitForExistence(timeout: 30), "地圖上沒有路線的站牌")
        // 到站時間載入後，標題列多了「下一班」那一行，也不能擋到
        _ = app.descendants(matching: .any)["nextDeparture"].firstMatch.waitForExistence(timeout: 15)
        sleep(2)
        attachScreenshot("route-307-overview")
        XCTAssertGreaterThan(north.frame.minY, app.buttons["關閉"].frame.maxY, "路線被上方的按鈕擋住")
        // 時刻表上緣在收合鈕上方約 20 點
        XCTAssertLessThan(south.frame.maxY, app.buttons["收合時刻表"].frame.minY - 20, "路線被時刻表擋住")
    }

    // MARK: YouBike：搜尋目的地 → App 內導航

    func testBikeNavigation() {
        XCUIDevice.shared.location = XCUILocation(location: CLLocation(latitude: 25.0525, longitude: 121.5205))
        app.launchArguments += ["-deeplink", "taiwantransit://tab/bike"]
        app.launch()
        let search = app.textFields["place.search"].firstMatch
        XCTAssertTrue(search.waitForExistence(timeout: 10))
        app.tap() // 觸發系統權限視窗的處理
        sleep(3)
        search.tap()
        search.typeText("臺北小巨蛋")
        let result = app.buttons["place.result"].firstMatch
        XCTAssertTrue(result.waitForExistence(timeout: 20), "搜尋不到目的地")
        result.tap()

        // 三段行程規劃好才有「開始導航」
        let start = app.buttons["bike.trip.start"]
        XCTAssertTrue(start.waitForExistence(timeout: 60), "沒有規劃出路線")
        XCTAssertTrue(element(containing: "借車：").exists)
        XCTAssertTrue(element(containing: "還車：").exists)
        attachScreenshot("bike-trip")
        start.tap()

        let remaining = app.staticTexts["bike.nav.remaining"]
        XCTAssertTrue(remaining.waitForExistence(timeout: 10), "沒有開始導航")
        XCTAssertFalse(search.exists, "導航中上方改成顯示指示")
        XCTAssertTrue(element(containing: "步行到").exists)
        sleep(3)
        attachScreenshot("bike-nav-walk")

        // 沒車換站：仍是步行去借車，並提示換到哪一站
        app.buttons["bike.nav.switch"].tap()
        XCTAssertTrue(element(containing: "沒有車，已改到").waitForExistence(timeout: 30), "沒有換站")
        attachScreenshot("bike-nav-switched")

        // 轉動地圖：指北針要在藍色指示框下面，按得到、按了會轉回正北
        let map = app.maps.firstMatch
        let compass = app.descendants(matching: .any)["map.compass"].firstMatch
        map.rotate(1.2, withVelocity: 1)
        sleep(2)
        attachScreenshot("bike-nav-rotated")
        XCTAssertTrue(compass.isHittable, "指北針按不到")
        XCTAssertGreaterThanOrEqual(compass.frame.minY, app.descendants(matching: .any)["bike.nav.step"].firstMatch.frame.maxY, "指北針被指示框擋住")
        compass.tap()
        sleep(2)
        attachScreenshot("bike-nav-north")
        XCTAssertFalse(compass.exists && compass.isHittable, "按了指北針應轉回正北、指北針收起")

        func stationMarkers() -> [XCUIElement] {
            app.descendants(matching: .any).matching(NSPredicate(format: "label CONTAINS '，可借 '")).allElementsBoundByIndex
        }
        // 導航中點站點只看數量，不能再開始另一段「步行前往」
        func openStationCard() {
            let markers = stationMarkers()
            guard let marker = markers.first(where: { $0.isHittable && $0.frame.minY > 200 && $0.frame.maxY < 500 }) else {
                return XCTFail("地圖上沒有站點")
            }
            marker.tap()
            XCTAssertTrue(app.buttons["bike.card.close"].waitForExistence(timeout: 5), "沒有打開站點卡片")
        }
        openStationCard()
        XCTAssertFalse(app.buttons["bike.card.walk"].exists, "導航中不應有「步行前往」")
        app.buttons["bike.card.close"].tap()
        XCTAssertTrue(remaining.waitForExistence(timeout: 5))

        // 看全程：只剩借車站與還車站，其他站點都隱藏
        app.buttons["bike.nav.overview"].tap()
        sleep(3)
        attachScreenshot("bike-nav-overview")
        XCTAssertEqual(Set(stationMarkers().map(\.label)).count, 2, "導航中應只顯示借車站與還車站")
        // 捷運車站的編號牌（例如「松江南京 G15 O08」）
        let metroBadges = app.descendants(matching: .any).matching(NSPredicate(format: "label MATCHES '.+ (BR|BL|R|G|O)[0-9]{2}.*'"))
        XCTAssertEqual(metroBadges.count, 0, "導航中不應顯示捷運路網")

        // 切到其他分頁再回來，導航還在
        tabBar.buttons["首頁"].tap()
        tabBar.buttons["YouBike"].tap()
        XCTAssertTrue(remaining.waitForExistence(timeout: 5), "切換分頁後導航不見了")

        app.buttons["bike.nav.done"].tap()
        XCTAssertTrue(element(containing: "還車").waitForExistence(timeout: 5))
        sleep(2)
        attachScreenshot("bike-nav-ride")

        app.buttons["bike.nav.end"].tap()
        app.buttons["結束導航"].firstMatch.tap()
        XCTAssertTrue(search.waitForExistence(timeout: 5), "結束後應回到一般地圖")
        XCTAssertFalse(remaining.exists)

        // 站點卡片的「步行前往」也在 App 內導航
        sleep(2)
        openStationCard()
        app.buttons["bike.card.walk"].tap()
        XCTAssertTrue(start.waitForExistence(timeout: 30), "沒有規劃出步行路線")
        XCTAssertFalse(element(containing: "借車：").exists, "步行前往不必借車")
        start.tap()
        XCTAssertTrue(remaining.waitForExistence(timeout: 10), "沒有開始步行導航")
        XCTAssertEqual(app.state, .runningForeground, "不應跳到其他 App")
    }

    // MARK: 最下方分頁：首頁、公車、YouBike、臺鐵、捷運（附近站牌在公車分頁，設定從首頁進入）

    func testBottomTabsAndHomeEntryPoints() {
        app.launch()
        XCTAssertTrue(tabBar.waitForExistence(timeout: 10))
        XCTAssertEqual(tabBar.buttons.count, 5, "最下方分頁應有 5 個")
        for title in ["首頁", "公車", "YouBike", "臺鐵", "捷運"] {
            XCTAssertTrue(tabBar.buttons[title].exists, "最下方缺少「\(title)」")
        }
        for title in ["設定", "站牌地圖", "附近站牌"] {
            XCTAssertFalse(tabBar.buttons[title].exists, "最下方不應有「\(title)」")
        }
        XCTAssertFalse(app.buttons["home.search"].exists, "首頁最上方不應再有搜尋列")

        // 公車分頁：直接是路線鍵盤，沒有返回鍵
        tabBar.buttons["公車"].tap()
        XCTAssertTrue(app.buttons["key.1"].waitForExistence(timeout: 10), "公車分頁沒有路線鍵盤")
        XCTAssertFalse(app.buttons["返回"].exists, "分頁根畫面不應有返回鍵")
        attachScreenshot("tab-search")

        // 公車分頁 → 附近站牌（鍵盤最下排，推入、可返回）
        app.buttons["key.nearby"].tap()
        XCTAssertTrue(app.textFields["搜尋地點、地標"].waitForExistence(timeout: 10), "沒有打開附近站牌地圖")
        attachScreenshot("search-nearby")
        app.buttons["返回"].tap()
        XCTAssertTrue(app.buttons["key.1"].waitForExistence(timeout: 5))

        // YouBike 分頁：全螢幕地圖（點站點顯示浮動卡片），沒有返回鍵
        tabBar.buttons["YouBike"].tap()
        XCTAssertTrue(app.buttons["bike.refresh"].waitForExistence(timeout: 10), "YouBike 分頁沒有重新整理按鈕")
        XCTAssertFalse(app.buttons["返回"].exists, "分頁根畫面不應有返回鍵")
        attachScreenshot("tab-youbike")

        // 臺鐵分頁：直接是地圖選站，沒有返回鍵
        tabBar.buttons["臺鐵"].tap()
        XCTAssertTrue(app.textFields["tra.map.search"].waitForExistence(timeout: 10), "臺鐵分頁沒有地圖選站")
        XCTAssertTrue(app.buttons["rail.search"].waitForExistence(timeout: 10), "臺鐵分頁沒有查詢按鈕")
        XCTAssertFalse(app.buttons["返回"].exists, "分頁根畫面不應有返回鍵")
        attachScreenshot("tab-tra")

        // 捷運分頁（不查詢整張路線圖的無障礙樹，避免逾時）
        tabBar.buttons["捷運"].tap()
        XCTAssertTrue(tabBar.buttons["捷運"].isSelected, "捷運分頁沒有被選取")

        // 首頁：只有收藏群組分頁，沒有「推薦」分頁（大眾運輸地圖、高鐵時刻在左側選單）
        tabBar.buttons["首頁"].tap()
        XCTAssertTrue(app.buttons["home.more"].waitForExistence(timeout: 10))
        XCTAssertFalse(app.buttons["推薦"].exists, "首頁不該再有推薦分頁")
        XCTAssertFalse(app.buttons["tile.transitMap"].exists, "推薦頁的功能磚不該再出現")

        // 首頁「⋯」選單 → 設定
        app.buttons["home.more"].tap()
        let settingsItem = app.buttons["設定"]
        XCTAssertTrue(settingsItem.waitForExistence(timeout: 5))
        settingsItem.tap()
        XCTAssertTrue(app.navigationBars["設定"].waitForExistence(timeout: 5), "首頁選單沒有打開設定")
        app.navigationBars["設定"].buttons.firstMatch.tap()

        // 左側選單 → 設定、收藏群組（臺鐵等已在下方分頁列，選單不重複列出）
        XCTAssertTrue(app.buttons["選單"].waitForExistence(timeout: 5))
        app.buttons["選單"].tap()
        let menuSettings = app.buttons["menu.settings"]
        XCTAssertTrue(menuSettings.waitForExistence(timeout: 5))
        menuSettings.tap()
        XCTAssertTrue(app.navigationBars["設定"].waitForExistence(timeout: 5), "側邊選單沒有打開設定")
        app.navigationBars["設定"].buttons.firstMatch.tap()
        app.buttons["選單"].tap()
        let menuGroups = app.buttons["menu.groups"]
        XCTAssertTrue(menuGroups.waitForExistence(timeout: 5))
        XCTAssertFalse(app.buttons["menu.tra"].exists, "側邊選單不該重複列出臺鐵")
        menuGroups.tap()
        XCTAssertTrue(app.navigationBars["收藏群組"].waitForExistence(timeout: 5), "側邊選單沒有打開收藏群組")
    }

    // MARK: 臺鐵（示範資料）

    func testTRADemoTimetable() {
        app.launchArguments += ["-deeplink", "taiwantransit://rail/tra"]
        app.launch()
        let searchButton = app.buttons["rail.search"]
        XCTAssertTrue(searchButton.waitForExistence(timeout: 10))
        XCTAssertTrue(element(containing: "臺北").exists)
        searchButton.tap()
        XCTAssertTrue(element(containing: "自強").waitForExistence(timeout: 10), "沒有列出班次")
        XCTAssertTrue(element(containing: "示範資料").exists, "示範資料沒有標示")
        attachScreenshot("tra-results")

        // 點班次 → 停靠站（上車站、下車站、各站時間）
        let train = try? XCTUnwrap(firstVisibleTrain(), "臺鐵查詢結果沒有可點的班次")
        train?.tap()
        XCTAssertTrue(app.navigationBars.matching(NSPredicate(format: "identifier CONTAINS '車次'")).firstMatch.waitForExistence(timeout: 5),
                      "沒有打開班次詳細")
        let boarding = app.descendants(matching: .any)["train.stop.1000"]
        XCTAssertTrue(boarding.waitForExistence(timeout: 10), "停靠站沒有上車站臺北")
        XCTAssertTrue(boarding.label.contains("上車"), "臺北沒有標示上車：\(boarding.label)")
        XCTAssertTrue(element(containing: "停靠站").exists)
        attachScreenshot("tra-train-detail")
    }

    // MARK: 高鐵車站時刻表：左右滑動換站、點班次看各站時間

    func testTHSRStationTimetableSwipeAndTrainDetail() {
        app.launchArguments += ["-deeplink", "taiwantransit://rail/thsr"]
        app.launch()
        let station = app.staticTexts["thsr.currentStation"]
        XCTAssertTrue(station.waitForExistence(timeout: 10))
        XCTAssertEqual(station.label, "高鐵台北站")
        let firstTrain = app.buttons.matching(NSPredicate(format: "identifier BEGINSWITH 'thsr.train.'")).firstMatch
        XCTAssertTrue(firstTrain.waitForExistence(timeout: 10), "沒有列出班次")
        attachScreenshot("thsr-taipei")

        // 往左滑 → 下一站（板橋）
        app.swipeLeft()
        XCTAssertTrue(app.staticTexts["高鐵板橋站"].waitForExistence(timeout: 5), "左滑後沒有換到板橋站")
        // 點上方的前一站名稱 → 回到台北
        app.buttons["前一站 台北"].tap()
        XCTAssertTrue(app.staticTexts["高鐵台北站"].waitForExistence(timeout: 5))

        // 點班次 → 每站時間
        let train = app.buttons.matching(NSPredicate(format: "identifier BEGINSWITH 'thsr.train.'")).firstMatch
        XCTAssertTrue(train.waitForExistence(timeout: 5))
        expectation(for: NSPredicate(format: "isHittable == true"), evaluatedWith: train)
        waitForExpectations(timeout: 5)
        train.tap()
        XCTAssertTrue(app.navigationBars.staticTexts.matching(NSPredicate(format: "label CONTAINS '車次'")).firstMatch.waitForExistence(timeout: 5))
        XCTAssertTrue(element(containing: "本站").exists, "沒有標示本站")
        XCTAssertTrue(element(containing: "到站").exists)
        XCTAssertTrue(element(containing: "發車").exists)
        // 只顯示有停靠的站
        XCTAssertFalse(element(containing: "通過不停靠").exists, "不應顯示過站不停的車站")
        attachScreenshot("thsr-train-detail")
        // 顯示詳細時刻時右邊多一欄，按鈕仍是一行
        let times = app.buttons["rail.detailedTimes"]
        let height = times.frame.height
        times.tap()
        XCTAssertEqual(times.frame.height, height, accuracy: 1, "切換詳細時刻的按鈕折成兩行")

        // 返回後站名仍在正中間
        app.navigationBars.buttons.firstMatch.tap()
        XCTAssertTrue(station.waitForExistence(timeout: 5))
        sleep(1)
        XCTAssertEqual(station.frame.midX, app.frame.midX, accuracy: 2, "返回後站名偏到旁邊")

        // 起訖站查詢結果也可以點班次看停靠站
        let od = app.buttons["起訖站查詢"]
        XCTAssertTrue(od.waitForExistence(timeout: 5))
        od.tap()
        let search = app.buttons["rail.search"]
        XCTAssertTrue(search.waitForExistence(timeout: 5))
        search.tap()
        let odTrain = try? XCTUnwrap(firstVisibleTrain(), "高鐵起訖站查詢沒有班次")
        odTrain?.tap()
        XCTAssertTrue(element(containing: "本站").waitForExistence(timeout: 10), "高鐵起訖站班次沒有打開停靠站")
        attachScreenshot("thsr-od-train-detail")
    }

    // MARK: 臺鐵地圖選站

    func testTRAMapStationPicker() {
        app.launchArguments += ["-deeplink", "taiwantransit://rail/tra"]
        app.launch()
        // 臺鐵分頁直接是地圖；出發站已有預設（臺北），點「抵達」只改抵達站
        let search = app.textFields["tra.map.search"]
        XCTAssertTrue(search.waitForExistence(timeout: 10), "臺鐵分頁沒有地圖選站")
        XCTAssertTrue(app.buttons["rail.search"].waitForExistence(timeout: 10), "預設起訖站沒有載入")
        app.buttons["tra.map.抵達"].tap()

        // 搜尋並選擇臺東，再換成花蓮（這時已經開著卡片），設為抵達站
        let setTo = app.buttons["tra.map.setTo"]
        for name in ["臺東", "花蓮"] {
            search.tap()
            let keyboard = app.keyboards.firstMatch
            if keyboard.waitForExistence(timeout: 5) {
                XCTAssertLessThanOrEqual(search.frame.maxY, keyboard.frame.minY, "搜尋欄被鍵盤擋住")
            }
            search.typeText(name)
            let result = app.buttons["tra.map.result.\(name)"]
            XCTAssertTrue(result.waitForExistence(timeout: 5))
            result.tap()
            XCTAssertTrue(setTo.waitForExistence(timeout: 5), "沒有出現車站卡片")
            sleep(2) // 等地圖移過去
            attachScreenshot("tra-map-picker-\(name)")
            XCTAssertLessThan(app.buttons["\(name)站"].frame.maxY, setTo.frame.minY, "\(name)站被卡片蓋住")
        }
        setTo.tap()

        // 選好就直接進時刻表（不用按完成）
        XCTAssertTrue(element(containing: "花蓮").waitForExistence(timeout: 10))
        XCTAssertTrue(element(containing: "自強").waitForExistence(timeout: 10), "沒有列出班次")
    }

    // MARK: 系統字級調到最大：臺鐵頁不超出畫面，看得到發車時間

    func testTRALargestTextStaysOnScreen() {
        XCUIDevice.shared.location = XCUILocation(location: Self.taipei)
        app.launchArguments += ["-deeplink", "taiwantransit://rail/tra", "-UIPreferredContentSizeCategoryName", "UICTContentSizeCategoryAccessibilityXXXL"]
        app.launch()
        let search = app.buttons["rail.search"]
        XCTAssertTrue(app.buttons["tra.map.setFrom"].waitForExistence(timeout: 15), "沒有自動打開最近的車站")
        XCTAssertTrue(search.waitForExistence(timeout: 10), "預設起訖站沒有載入")
        sleep(2) // 等班次載入
        attachScreenshot("tra-largest-text")
        let screen = app.windows.firstMatch.frame
        for id in ["tra.map.setFrom", "tra.map.setTo", "關閉", "rail.search", "rail.departure"] {
            let frame = app.buttons[id].frame
            XCTAssertGreaterThanOrEqual(frame.minX, screen.minX, "\(id) 超出左邊")
            XCTAssertLessThanOrEqual(frame.maxX, screen.maxX, "\(id) 超出右邊")
            XCTAssertLessThanOrEqual(frame.maxY, tabBar.frame.minY + 1, "\(id) 被分頁列擋住")
        }
        // 下一班的時間沒有被查詢區擠掉（接近午夜時可能已經沒有班次）
        let next = app.buttons.matching(NSPredicate(format: "identifier BEGINSWITH 'tra.map.departure.' AND NOT label CONTAINS '已發車'")).firstMatch
        if next.exists {
            XCTAssertLessThan(next.frame.minY + 40, app.buttons["tra.map.出發"].frame.minY, "看不到下一班")
        }

        search.tap()
        // 矮的手機，提示與起訖站就佔滿畫面，要往上捲才看得到班次（提示固定在上面，從清單的位置開始滑）
        let train = app.buttons.matching(NSPredicate(format: "identifier BEGINSWITH 'train.'")).firstMatch
        if !train.waitForExistence(timeout: 5) {
            app.coordinate(withNormalizedOffset: CGVector(dx: 0.5, dy: 0.85))
                .press(forDuration: 0.05, thenDragTo: app.coordinate(withNormalizedOffset: CGVector(dx: 0.5, dy: 0.2)))
        }
        XCTAssertTrue(train.waitForExistence(timeout: 5), "沒有列出班次")
        sleep(1)
        attachScreenshot("tra-results-largest-text")
        XCTAssertGreaterThanOrEqual(train.frame.minX, screen.minX)
        XCTAssertLessThanOrEqual(train.frame.maxX, screen.maxX, "班次超出畫面")
    }

    // MARK: 附近站牌選起訖站 → 直達公車

    func testStopPairFindsDirectRoutes() {
        XCUIDevice.shared.location = XCUILocation(location: Self.taipei)
        app.launch()
        XCTAssertTrue(tabBar.waitForExistence(timeout: 10))
        tabBar.buttons["公車"].tap()
        app.buttons["key.nearby"].tap()
        let start = app.buttons["nearby.stopPair"]
        XCTAssertTrue(start.waitForExistence(timeout: 10), "沒有起訖站按鈕")
        let stops = app.buttons.matching(NSPredicate(format: "label CONTAINS '個站牌，'"))
        XCTAssertTrue(stops.firstMatch.waitForExistence(timeout: 40), "附近沒有站牌")
        sleep(3) // 等地圖移到目前位置、站名排好
        start.tap()
        XCTAssertTrue(app.buttons["stopPair.pickFrom"].waitForExistence(timeout: 5), "沒有出現選站面板")
        attachScreenshot("stop-pair-empty")

        func pin(_ name: String) -> XCUIElement {
            app.buttons.matching(NSPredicate(format: "label CONTAINS %@", "\(name)，")).firstMatch
        }
        pin("臺北車站(忠孝)").tap()
        XCTAssertTrue(app.buttons["stopPair.pickFrom"].label.contains("臺北車站(忠孝)"), "起點沒有選上")
        XCTAssertFalse(app.buttons["stopPair.search"].exists, "只選一站不能查詢")
        attachScreenshot("stop-pair-origin")
        pin("行政院").tap()

        // 選好第二站直接進入結果頁
        let swap = app.buttons["stopPair.swap"]
        XCTAssertTrue(swap.waitForExistence(timeout: 10), "沒有進入結果頁")
        let outcome = app.staticTexts.matching(NSPredicate(format: "label CONTAINS '條直達路線'")).firstMatch
        XCTAssertTrue(outcome.waitForExistence(timeout: 30), "忠孝東路上應該有直達公車")
        // 307 去程先到臺北車站、再到行政院；對調後要換成返程
        XCTAssertTrue(element(containing: "往撫遠街").waitForExistence(timeout: 10), "沒有列出 307 去程")
        XCTAssertFalse(element(containing: "往板橋").exists, "不該列出反方向的 307")
        sleep(3)
        attachScreenshot("stop-pair-result")
        let from = app.descendants(matching: .any)["stopPair.from"].label
        swap.tap()
        XCTAssertTrue(outcome.waitForExistence(timeout: 30))
        XCTAssertNotEqual(app.descendants(matching: .any)["stopPair.from"].label, from, "起訖站沒有對調")
        sleep(3)
        attachScreenshot("stop-pair-swapped")

        // 回到地圖：選好的站還在，可以再查或結束
        app.navigationBars.buttons.firstMatch.tap()
        XCTAssertTrue(app.buttons["stopPair.search"].waitForExistence(timeout: 5), "返回後選好的站不見了")
        sleep(1)
        attachScreenshot("stop-pair-both")
        app.buttons["stopPair.close"].tap()
        XCTAssertTrue(start.waitForExistence(timeout: 5))
    }

    // MARK: YouBike 地點搜尋：輸入地名跳到那附近

    func testBikePlaceSearchJumpsToPlace() {
        app.launch()
        tabBar.buttons["YouBike"].tap()
        let field = app.textFields["place.search"]
        XCTAssertTrue(field.waitForExistence(timeout: 10), "YouBike 頁沒有地點搜尋框")
        field.tap()
        field.typeText("小巨蛋")
        let result = app.buttons.matching(identifier: "place.result").firstMatch
        XCTAssertTrue(result.waitForExistence(timeout: 15), "搜尋「小巨蛋」沒有結果")
        XCTAssertTrue(result.label.contains("小巨蛋"), "第一個結果不是小巨蛋：\(result.label)")
        result.tap()
        // 地圖跳到那裡並插上標記
        XCTAssertTrue(element(containing: "臺北小巨蛋").waitForExistence(timeout: 10), "地圖上沒有搜尋到的地點標記")
        sleep(3)
        attachScreenshot("bike-place-search")
    }

    // MARK: 捷運轉乘

    func testMetroJourneyWithTransfer() {
        // 直接以列表模式開啟（地圖模式有上百個車站標記，UI 測試讀取畫面結構會非常慢）
        app.launchArguments += ["-deeplink", "taiwantransit://tab/metro", "-metro.showList", "YES"]
        app.launch()
        XCTAssertTrue(app.buttons["地圖模式"].waitForExistence(timeout: 10), "沒有以列表模式開啟")
        // 列表第一站：南港展覽館（文湖線＋板南線轉乘站）
        let station = app.buttons.matching(NSPredicate(format: "label CONTAINS %@", "南港展覽館")).firstMatch
        XCTAssertTrue(station.waitForExistence(timeout: 10))
        // 等分頁切換動畫結束、列可點擊後再點
        expectation(for: NSPredicate(format: "isHittable == true"), evaluatedWith: station)
        waitForExpectations(timeout: 5)
        sleep(1)
        // 第一次點：設為出發站；再點同一站才打開卡片
        station.tap()
        XCTAssertTrue(element(containing: "出發").waitForExistence(timeout: 5))
        station.tap()
        let pick = app.buttons["metro.pickDestination"]
        XCTAssertTrue(pick.waitForExistence(timeout: 8))
        pick.tap()
        // 用搜尋找目的地：淡水（需轉乘一次）
        let searchField = app.searchFields.firstMatch
        XCTAssertTrue(searchField.waitForExistence(timeout: 5))
        searchField.tap()
        searchField.typeText("淡水")
        let dest = app.buttons.matching(NSPredicate(format: "label CONTAINS %@", "淡水")).firstMatch
        XCTAssertTrue(dest.waitForExistence(timeout: 10))
        dest.tap()
        XCTAssertTrue(element(containing: "目的地：淡水").waitForExistence(timeout: 5))
        XCTAssertTrue(element(containing: "轉乘 1 次").waitForExistence(timeout: 5), "南港展覽館→淡水應轉乘 1 次")
        XCTAssertTrue(element(containing: "分鐘").exists)
        attachScreenshot("metro-journey")

        // 切換成票價：不需要金鑰就有官方票價
        app.buttons["票價"].tap()
        XCTAssertTrue(app.staticTexts["全票"].waitForExistence(timeout: 5), "沒有顯示官方票價")
        XCTAssertTrue(app.staticTexts["$65"].exists)
        XCTAssertTrue(app.staticTexts["$26"].exists, "沒有顯示優惠票")
        attachScreenshot("metro-official-fare")
    }

    // MARK: 捷運：沒有列車的資料來源時，列車按鈕說明要設定什麼

    func testMetroTrainButtonExplainsWhatToSetUp() {
        app.launchArguments += ["-deeplink", "taiwantransit://tab/metro"]
        app.launch()
        let trains = app.buttons["metro.trains"]
        XCTAssertTrue(trains.waitForExistence(timeout: 10))
        XCTAssertEqual(trains.value as? String, "關閉")
        trains.tap()
        XCTAssertTrue(app.alerts["列車位置需要先設定"].waitForExistence(timeout: 5))
        attachScreenshot("metro-trains-setup")
        app.alerts.buttons["前往設定"].tap()
        let row = app.descendants(matching: .any)["settings.trtc"].firstMatch
        XCTAssertTrue(row.waitForExistence(timeout: 5))
        XCTAssertTrue(row.label.contains("未設定"), row.label)
        attachScreenshot("settings-sources")
        row.tap()
        let username = app.textFields["trtc.username"]
        XCTAssertTrue(username.waitForExistence(timeout: 5))
        let verify = app.buttons["trtc.verify"]
        XCTAssertFalse(verify.isEnabled, "還沒輸入就不能測試連線")
        username.tap()
        username.typeText("member-for-test")
        app.secureTextFields["trtc.password"].tap()
        app.secureTextFields["trtc.password"].typeText("password-for-test")
        // 不按下去：UI 測試不打北捷 API
        XCTAssertTrue(verify.isEnabled)
        attachScreenshot("trtc-settings")
    }

    // MARK: 捷運：點車站後顯示到各站的時間／票價（可切換）

    func testMetroOriginShowsTimeAndFareToAllStations() {
        app.launchArguments += ["-deeplink", "taiwantransit://tab/metro", "-metro.showList", "YES"]
        app.launch()
        let origin = app.buttons.matching(NSPredicate(format: "label CONTAINS %@", "南港展覽館")).firstMatch
        XCTAssertTrue(origin.waitForExistence(timeout: 10))
        expectation(for: NSPredicate(format: "isHittable == true"), evaluatedWith: origin)
        waitForExpectations(timeout: 5)
        sleep(1)
        origin.tap()

        // 預設顯示旅程時間：其他站的列出現「N分」
        let eastLake = app.buttons.matching(NSPredicate(format: "label CONTAINS %@", "東湖")).firstMatch
        XCTAssertTrue(eastLake.waitForExistence(timeout: 5))
        let timeLabel = NSPredicate(format: "label CONTAINS %@ AND label CONTAINS %@", "東湖", "分")
        XCTAssertTrue(app.buttons.matching(timeLabel).firstMatch.waitForExistence(timeout: 5), "沒有顯示到東湖的時間：\(eastLake.label)")
        XCTAssertTrue(app.buttons.matching(NSPredicate(format: "label CONTAINS %@ AND label CONTAINS %@", "南港展覽館", "出發")).firstMatch.exists)
        attachScreenshot("metro-origin-time")

        // 再點同一站打開卡片，切換成票價：列出現「$」
        origin.tap()
        let fareSegment = app.buttons["票價"]
        XCTAssertTrue(fareSegment.waitForExistence(timeout: 5))
        fareSegment.tap()
        let fareLabel = NSPredicate(format: "label CONTAINS %@ AND label CONTAINS %@", "東湖", "$")
        XCTAssertTrue(app.buttons.matching(fareLabel).firstMatch.waitForExistence(timeout: 5), "切換後沒有顯示票價")
        attachScreenshot("metro-origin-fare")

        // 切回時間
        app.buttons["旅程時間"].tap()
        XCTAssertTrue(app.buttons.matching(timeLabel).firstMatch.waitForExistence(timeout: 5))
    }

    // MARK: 大眾運輸地圖切換到日本：搜尋車站 → 車站卡片 → 移到下一站

    func testTransitMapSwitchesToJapanAndShowsStation() {
        XCUIDevice.shared.location = XCUILocation(location: Self.taipei)
        app.launchArguments += ["-deeplink", "taiwantransit://transitmap"]
        app.launch()
        let menu = app.buttons["transitMap.country"]
        XCTAssertTrue(menu.waitForExistence(timeout: 10))
        let locate = app.descendants(matching: .any)["map.userLocation"].firstMatch
        XCTAssertTrue(locate.waitForExistence(timeout: 5), "台灣地圖沒有定位鈕")
        menu.tap()
        app.buttons["日本"].tap()

        let search = app.textFields["place.search"]
        XCTAssertTrue(search.waitForExistence(timeout: 5))
        // 人在台灣時日本地圖移動不到目前位置，不顯示定位鈕
        XCTAssertTrue(locate.waitForNonExistence(timeout: 10), "日本地圖不該有定位鈕")
        search.tap()
        search.typeText("Nagoya")
        let result = app.buttons.matching(NSPredicate(format: "label CONTAINS %@", "東海道新幹線")).firstMatch
        XCTAssertTrue(result.waitForExistence(timeout: 10), "沒有找到內建的名古屋站")
        result.tap()

        XCTAssertTrue(app.staticTexts["中央本線"].waitForExistence(timeout: 5), "車站卡片沒有列出路線")
        attachScreenshot("transit-map-japan")
        app.buttons["往後一站 岐阜羽島"].tap()
        XCTAssertTrue(app.staticTexts["岐阜羽島"].waitForExistence(timeout: 5), "點下一站沒有換到那一站")
        XCTAssertTrue(app.buttons["往前一站 名古屋"].exists)

        // 已經在地圖上時，用連結也能換到另一個國家
        XCUIDevice.shared.system.open(URL(string: "taiwantransit://transitmap/cn")!)
        let china = app.buttons.matching(NSPredicate(format: "identifier == %@ AND label CONTAINS %@", "transitMap.country", "中國")).firstMatch
        XCTAssertTrue(china.waitForExistence(timeout: 10), "連結沒有把地圖換到中國")
        XCTAssertTrue(locate.waitForExistence(timeout: 10), "中國地圖的範圍包含台灣，應該有定位鈕")

        // 選單裡有韓國，可以找車站、看所屬路線
        china.tap()
        app.buttons["韓國"].tap()
        XCTAssertTrue(search.waitForExistence(timeout: 5))
        search.tap()
        search.typeText("Osong")
        let osong = app.buttons.matching(NSPredicate(format: "label CONTAINS %@", "湖南高速線")).firstMatch
        XCTAssertTrue(osong.waitForExistence(timeout: 10), "沒有找到內建的五松站")
        osong.tap()
        XCTAssertTrue(app.staticTexts["京釜高速線"].waitForExistence(timeout: 5), "車站卡片沒有列出路線")
        XCTAssertTrue(app.buttons["往後一站 公州"].exists)
        attachScreenshot("transit-map-korea")
    }

    // MARK: TDX 金鑰錯誤處理

    func testInvalidTDXCredentialsShowError() {
        app.launchArguments += ["-deeplink", "taiwantransit://settings/tdx"]
        app.launch()
        let id = app.textFields["tdx.clientID"]
        XCTAssertTrue(id.waitForExistence(timeout: 10))
        id.tap()
        id.typeText("invalid-client-for-test")
        let secret = app.secureTextFields["tdx.clientSecret"]
        secret.tap()
        secret.typeText("invalid-secret")
        app.buttons["儲存並測試連線"].tap()
        XCTAssertTrue(element(containing: "連線失敗").waitForExistence(timeout: 30), "錯誤金鑰沒有顯示失敗訊息")
        attachScreenshot("tdx-invalid")
    }
}
