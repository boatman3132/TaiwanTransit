package com.louishsueh.taiwantransit.uitest

import android.os.SystemClock
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.uiautomator.By
import androidx.test.uiautomator.UiObject2
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Assume.assumeTrue
import org.junit.Test
import org.junit.runner.RunWith
import java.util.regex.Pattern

/** 端對端操作測試（使用真實開放資料，需要網路），內容和 iOS 版的 `TaiwanTransitUITests` 相同。 */
@RunWith(AndroidJUnit4::class)
class TaiwanTransitUITests {
    private val app = AppDriver()

    @After fun tearDown() {
        app.clearLocation()
        app.resetFontScale()
    }

    private fun sleep(seconds: Double) = SystemClock.sleep((seconds * 1000).toLong())

    private fun button(tag: String, message: String? = null, timeout: Double = 5.0): UiObject2 =
        app.wait(By.res(tag), timeout) ?: throw AssertionError(message ?: "畫面上沒有 $tag")

    private fun text(text: String, message: String? = null, timeout: Double = 5.0): UiObject2 =
        app.waitExactly(text, timeout) ?: throw AssertionError(message ?: "畫面上沒有「$text」")

    private fun assertContains(text: String, message: String? = null, timeout: Double = 5.0) =
        assertNotNull(message ?: "畫面上沒有「$text」", app.waitContaining(text, timeout))

    private fun row(tag: String, vararg texts: String, message: String? = null, timeout: Double = 5.0): UiObject2 =
        app.waitFor(timeout) { app.find(tag, *texts) } ?: throw AssertionError(message ?: "沒有包含 ${texts.joinToString()} 的 $tag")

    private fun has(tag: String) = app.find(By.res(tag)) != null

    /** 第一個看得到（可點）的班次列；結果清單會自動捲到下一班，前面幾列可能在畫面外 */
    private fun firstVisibleTrain(message: String): UiObject2 {
        val trains = By.res(Pattern.compile("train\\.[0-9]+.*"))
        assertNotNull(message, app.wait(trains, 10.0))
        sleep(1.0) // 等自動捲動結束
        return app.all(trains).firstOrNull { app.frame(it).let { f -> f.top > 120 && f.bottom < app.height - 100 } } ?: throw AssertionError(message)
    }

    // MARK: 搜尋 → 路線動態 → 加入最愛 → 首頁最愛

    @Test fun testSearchRouteAddFavoriteAndSeeItOnHome() {
        app.launch()
        // 搜尋公車路線在最下方的「公車」分頁
        button("tab.search", timeout = 10.0).click()

        button("key.3").click()
        for (key in listOf("0", "7")) button("key.$key").click()
        val result = button("route.307", "搜尋結果沒有 307", 30.0)
        app.screenshot("search-307")
        result.click()

        button("direction.0", "路線頁沒有方向分頁", 30.0)
        assertContains("往撫遠街")
        assertContains("往板橋")

        // 到站時間載入（任何一個狀態文字出現即可）
        val anyETA = Pattern.compile(".*(分|未發車|進站中|將到站|未營運|末班駛離).*", Pattern.DOTALL)
        assertNotNull("到站時間沒有載入", app.waitFor(30.0) { app.all(By.res("stopRow")).firstOrNull { anyETA.matcher(app.label(it)).matches() } })
        app.screenshot("route-307")

        // 切換方向
        button("direction.1").click()
        assertContains("撫遠街")
        button("direction.0").click()

        // 點一下列表中的站牌只會定位，不會跳出選單
        val stop = { app.waitFor(30.0) { app.scrollTo("stopRow", "新月橋") } ?: throw AssertionError("路線上沒有新月橋") }
        sleep(1.0)
        stop().click()
        assertNull("點一下站牌不應跳出選單", app.waitContaining("加入「最愛」", 2.0))
        // 長按才跳出站牌選單 → 加入最愛
        stop().longClick()
        // 選單上沒有站名（iOS 版也沒有）；加的是不是這一站，最後在首頁確認
        text("加入「最愛」", "沒有出現站牌動作選單").click()
        text("已加入「最愛」", timeout = 3.0)
        app.screenshot("stop-action")
        text("完成").click()

        // 回首頁
        text("關閉").click()
        button("key.1", "關閉路線頁後應回到公車分頁")
        // 返回查詢頁時原本的「307」是全選狀態：直接輸入就取代
        app.screenshot("search-selected")
        button("key.5").click()
        assertNotNull("返回後輸入應該取代原本的路線", app.wait(By.res("search.query").text("5"), 3.0))
        button("key.2").click()
        assertNotNull("取代之後接著輸入", app.wait(By.res("search.query").text("52"), 3.0))
        // 首頁預設就在「最愛」群組
        button("tab.home").click()
        assertContains("新月橋", "首頁最愛沒有剛加入的站牌", 10.0)
        app.screenshot("home-favorites")
    }

    // MARK: 路線地圖：整條路線都在時刻表上方

    @Test fun testRouteMapShowsWholeRouteAboveTimetable() {
        // 人在高雄，附近沒有 307 的站牌：一打開就顯示整條路線
        assumeTrue("這支手機不能模擬位置", app.setLocation(22.6396, 120.3021))
        app.launch("taiwantransit://route/307")
        // 最北邊與最南邊的站
        val south = text("中和高中(員山路)", "地圖上沒有路線的站牌", 30.0)
        val north = text("莊敬里")
        // 到站時間載入後，標題列多了「下一班」那一行，也不能擋到
        app.wait(By.res("nextDeparture"), 15.0)
        sleep(2.0)
        app.screenshot("route-307-overview")
        assertTrue("路線被上方的按鈕擋住", app.frame(north).top > app.frame(text("關閉")).bottom)
        // 時刻表上緣在收合鈕上方約 20 點
        assertTrue("路線被時刻表擋住", app.frame(south).bottom < app.frame(text("收合時刻表")).top - 20)
    }

    // MARK: YouBike：搜尋目的地 → App 內導航

    private val stationMarkers = By.desc(Pattern.compile(".*，可借 .*"))

    /** 點地圖上的站點打開卡片 */
    private fun openStationCard() {
        val marker = app.waitFor(10.0) {
            app.all(stationMarkers).firstOrNull { app.frame(it).let { f -> f.top > 200 && f.bottom < 500 && f.left > 20 && f.right < app.width - 70 } }
        }
        assertNotNull("地圖上沒有站點", marker)
        marker!!.click()
        button("bike.card.close", "沒有打開站點卡片")
    }

    @Test fun testBikeNavigation() {
        app.setLocation(25.0525, 121.5205)
        app.launch("taiwantransit://tab/bike")
        val search = button("place.search", timeout = 10.0)
        sleep(3.0)
        app.type(search, "臺北小巨蛋")
        button("place.result", "搜尋不到目的地", 20.0).click()

        // 三段行程規劃好才有「開始導航」
        val start = button("bike.trip.start", "沒有規劃出路線", 60.0)
        assertContains("借車：")
        assertContains("還車：")
        app.screenshot("bike-trip")
        start.click()

        button("bike.nav.remaining", "沒有開始導航", 10.0)
        assertFalse("導航中上方改成顯示指示", has("place.search"))
        assertContains("步行到")
        sleep(3.0)
        app.screenshot("bike-nav-walk")

        // 沒車換站：仍是步行去借車，並提示換到哪一站
        button("bike.nav.switch").click()
        assertContains("沒有車，已改到", "沒有換站", 30.0)
        app.screenshot("bike-nav-switched")

        // 轉動地圖：指北針要在藍色指示框下面，按得到、按了會轉回正北
        app.twoFingers(radians = 1.2)
        sleep(1.0)
        app.screenshot("bike-nav-rotated")
        val compass = button("map.compass", "轉動地圖後沒有指北針")
        assertTrue("指北針被指示框擋住", app.frame(compass).top >= app.frame(button("bike.nav.step")).bottom)
        compass.click()
        assertNotNull("按了指北針應轉回正北、指北針收起", app.waitFor(4.0) { !has("map.compass") })
        app.screenshot("bike-nav-north")

        // 導航中點站點只看數量，不能再開始另一段「步行前往」
        openStationCard()
        assertFalse("導航中不應有「步行前往」", has("bike.card.walk"))
        button("bike.card.close").click()
        button("bike.nav.remaining")

        // 看全程：只剩借車站與還車站，其他站點都隱藏
        button("bike.nav.overview").click()
        sleep(3.0)
        app.screenshot("bike-nav-overview")
        assertEquals("導航中應只顯示借車站與還車站", 2, app.all(stationMarkers).map { it.contentDescription }.toSet().size)
        // 捷運車站的編號牌（例如「松江南京 G15、O08」）
        assertNull("導航中不應顯示捷運路網", app.find(By.desc(Pattern.compile(".+ (BR|BL|R|G|O)[0-9]{2}.*"))))

        // 切到其他分頁再回來，導航還在
        button("tab.home").click()
        button("home.more", timeout = 10.0)
        button("tab.bike").click()
        button("bike.nav.remaining", "切換分頁後導航不見了")

        button("bike.nav.done").click()
        assertContains("還車")
        sleep(2.0)
        app.screenshot("bike-nav-ride")

        button("bike.nav.end").click()
        text("結束導航").click()
        button("place.search", "結束後應回到一般地圖")
        assertFalse(has("bike.nav.remaining"))

        // 站點卡片的「步行前往」也在 App 內導航
        sleep(2.0)
        openStationCard()
        button("bike.card.walk").click()
        val walk = button("bike.trip.start", "沒有規劃出步行路線", 30.0)
        assertNull("步行前往不必借車", app.containing("借車："))
        walk.click()
        button("bike.nav.remaining", "沒有開始步行導航", 10.0)
        assertTrue("不應跳到其他 App", app.isInForeground)
    }

    // MARK: 最下方分頁：首頁、公車、YouBike、臺鐵、捷運（附近站牌在公車分頁，設定從首頁進入）

    @Test fun testBottomTabsAndHomeEntryPoints() {
        app.launch()
        button("app.tabBar", timeout = 10.0)
        val tabs = app.all(By.res(Pattern.compile("tab\\..*")))
        assertEquals("最下方分頁應有 5 個", listOf("首頁", "公車", "YouBike", "臺鐵", "捷運"), tabs.map(app::label))
        assertFalse("首頁最上方不應再有搜尋列", has("home.search"))

        // 公車分頁：直接是路線鍵盤，沒有返回鍵
        button("tab.search").click()
        button("key.1", "公車分頁沒有路線鍵盤", 10.0)
        assertNull("分頁根畫面不應有返回鍵", app.exactly("返回"))
        app.screenshot("tab-search")

        // 公車分頁 → 附近站牌（鍵盤最下排，推入、可返回）
        button("key.nearby").click()
        text("搜尋地點、地標", "沒有打開附近站牌地圖", 10.0)
        app.screenshot("search-nearby")
        text("返回").click()
        button("key.1")

        // YouBike 分頁：全螢幕地圖（點站點顯示浮動卡片），沒有返回鍵
        button("tab.bike").click()
        button("bike.refresh", "YouBike 分頁沒有重新整理按鈕", 10.0)
        assertNull("分頁根畫面不應有返回鍵", app.exactly("返回"))
        app.screenshot("tab-youbike")

        // 臺鐵分頁：直接是地圖選站，沒有返回鍵
        button("tab.tra").click()
        button("tra.map.search", "臺鐵分頁沒有地圖選站", 10.0)
        button("rail.search", "臺鐵分頁沒有查詢按鈕", 10.0)
        assertNull("分頁根畫面不應有返回鍵", app.exactly("返回"))
        app.screenshot("tab-tra")

        button("tab.metro").click()
        assertNotNull("捷運分頁沒有被選取", app.wait(By.res("tab.metro").selected(true), 3.0))
        app.screenshot("tab-metro")

        // 首頁：只有收藏群組分頁，沒有「推薦」分頁（大眾運輸地圖、高鐵時刻在左側選單）
        button("tab.home").click()
        button("home.more", timeout = 10.0)
        assertNull("首頁不該再有推薦分頁", app.exactly("推薦"))
        assertFalse("推薦頁的功能磚不該再出現", has("tile.transitMap"))

        // 首頁「⋯」選單 → 設定
        button("home.more").click()
        text("設定").click()
        assertNotNull("首頁選單沒有打開設定", app.waitTitle("設定"))
        text("返回").click()

        // 左側選單 → 設定、收藏群組（臺鐵等已在下方分頁列，選單不重複列出）
        text("選單").click()
        button("menu.settings").click()
        assertNotNull("側邊選單沒有打開設定", app.waitTitle("設定"))
        text("返回").click()
        text("選單").click()
        val groups = button("menu.groups")
        assertFalse("側邊選單不該重複列出臺鐵", has("menu.tra"))
        groups.click()
        assertNotNull("側邊選單沒有打開收藏群組", app.waitTitle("收藏群組"))
    }

    // MARK: 臺鐵（示範資料）

    @Test fun testTRADemoTimetable() {
        app.launch("taiwantransit://rail/tra")
        val search = button("rail.search", timeout = 10.0)
        assertContains("臺北")
        search.click()
        assertContains("自強", "沒有列出班次", 10.0)
        assertContains("示範資料", "示範資料沒有標示")
        app.screenshot("tra-results")

        // 點班次 → 停靠站（上車站、下車站、各站時間）
        firstVisibleTrain("臺鐵查詢結果沒有可點的班次").click()
        assertNotNull("沒有打開班次詳細", app.waitTitle("車次"))
        val boarding = button("train.stop.1000", "停靠站沒有上車站臺北", 10.0)
        assertTrue("臺北沒有標示上車：${app.label(boarding)}", "上車" in app.label(boarding))
        assertContains("停靠站")
        app.screenshot("tra-train-detail")
    }

    // MARK: 高鐵車站時刻表：左右滑動換站、點班次看各站時間

    @Test fun testTHSRStationTimetableSwipeAndTrainDetail() {
        app.launch("taiwantransit://rail/thsr")
        val trains = By.res(Pattern.compile("thsr\\.train\\..*"))
        assertEquals("高鐵台北站", app.waitFor(10.0) { app.find(By.res("thsr.currentStation"))?.contentDescription?.takeIf { it == "高鐵台北站" } })
        assertNotNull("沒有列出班次", app.wait(trains, 10.0))
        app.screenshot("thsr-taipei")

        // 往左滑 → 下一站（板橋）
        app.swipeLeft()
        assertNotNull("左滑後沒有換到板橋站", app.wait(By.res("thsr.currentStation").desc("高鐵板橋站"), 5.0))
        // 點上方的前一站名稱 → 回到台北
        text("前一站 台北").click()
        assertNotNull(app.wait(By.res("thsr.currentStation").desc("高鐵台北站"), 5.0))

        // 點班次 → 每站時間
        sleep(1.0)
        val train = app.waitFor(5.0) { app.all(trains).firstOrNull { app.frame(it).let { f -> f.left < 10 && f.top > 150 && f.bottom < app.height - 100 } } }
        assertNotNull("沒有可點的班次", train)
        train!!.click()
        assertNotNull(app.waitTitle("車次"))
        assertContains("本站", "沒有標示本站")
        assertContains("到站")
        assertContains("發車")
        // 只顯示有停靠的站
        assertNull("不應顯示過站不停的車站", app.containing("通過不停靠"))
        app.screenshot("thsr-train-detail")
        // 顯示詳細時刻時右邊多一欄，按鈕仍是一行
        val height = app.frame(button("rail.detailedTimes")).height
        button("rail.detailedTimes").click()
        sleep(1.0)
        assertEquals("切換詳細時刻的按鈕折成兩行", height, app.frame(button("rail.detailedTimes")).height, 1f)

        // 返回後站名仍在正中間
        text("返回").click()
        sleep(1.0)
        assertEquals("返回後站名偏到旁邊", app.width / 2, app.frame(button("thsr.currentStation")).midX, 2f)

        // 起訖站查詢結果也可以點班次看停靠站
        text("起訖站查詢").click()
        button("rail.search").click()
        firstVisibleTrain("高鐵起訖站查詢沒有班次").click()
        assertContains("本站", "高鐵起訖站班次沒有打開停靠站", 10.0)
        app.screenshot("thsr-od-train-detail")
    }

    // MARK: 臺鐵地圖選站

    @Test fun testTRAMapStationPicker() {
        app.launch("taiwantransit://rail/tra")
        // 臺鐵分頁直接是地圖；出發站已有預設（臺北），點「抵達」只改抵達站
        val search = button("tra.map.search", "臺鐵分頁沒有地圖選站", 10.0)
        button("rail.search", "預設起訖站沒有載入", 10.0)
        button("tra.map.抵達").click()

        // 搜尋並選擇臺東，再換成花蓮（這時已經開著卡片），設為抵達站
        for (name in listOf("臺東", "花蓮")) {
            app.type(button("tra.map.search"), name)
            app.waitFor(5.0) { app.keyboardTop() }?.let { keyboard ->
                sleep(0.5)
                assertTrue("搜尋欄被鍵盤擋住", app.frame(button("tra.map.search")).bottom <= keyboard)
            }
            button("tra.map.result.$name").click()
            button("tra.map.setTo", "沒有出現車站卡片")
            sleep(2.0) // 等地圖移過去
            app.screenshot("tra-map-picker-$name")
            assertTrue("${name}站被卡片蓋住", app.frame(text("${name}站")).bottom < app.frame(button("tra.map.setTo")).top)
        }
        button("tra.map.setTo").click()

        // 選好就直接進時刻表（不用按完成）
        assertContains("花蓮", timeout = 10.0)
        assertContains("自強", "沒有列出班次", 10.0)
    }

    // MARK: 系統字級調到最大：臺鐵頁不超出畫面，看得到發車時間

    @Test fun testTRALargestTextStaysOnScreen() {
        assumeTrue("Android 12 以上才能模擬位置", app.setLocation(25.0478, 121.5170))
        app.setFontScale(2f)
        app.launch("taiwantransit://rail/tra")
        button("tra.map.setFrom", "沒有自動打開最近的車站", 15.0)
        button("rail.search", "預設起訖站沒有載入", 10.0)
        sleep(2.0) // 等班次載入
        app.screenshot("tra-largest-text")
        val tabs = app.frame(button("app.tabBar"))
        for (tag in listOf("tra.map.setFrom", "tra.map.setTo", "rail.search", "rail.departure")) {
            val frame = app.frame(button(tag))
            assertTrue("$tag 超出左右兩邊", frame.left >= 0 && frame.right <= app.width)
            assertTrue("$tag 被分頁列擋住", frame.bottom <= tabs.top + 1)
        }
        // 下一班的時間沒有被查詢區擠掉（接近午夜時可能已經沒有班次）
        val next = app.all(By.res(Pattern.compile("tra\\.map\\.departure\\..*"))).firstOrNull { "已發車" !in it.contentDescription.orEmpty() }
        if (next != null) assertTrue("看不到下一班", app.frame(next).top + 40 < app.frame(button("tra.map.出發")).top)

        button("rail.search").click()
        val trains = By.res(Pattern.compile("train\\.[0-9]+.*"))
        assertNotNull("沒有列出班次", app.wait(trains, 10.0))
        sleep(1.0)
        app.screenshot("tra-results-largest-text")
        // 清單載入後會更新，先前找到的元件可能已經換掉，所以量位置前重新找一次
        val train = app.wait(trains, 5.0)
        assertNotNull("班次不見了", train)
        assertTrue("班次超出畫面", app.frame(train!!).let { it.left >= 0 && it.right <= app.width })
    }

    // MARK: 附近站牌選起訖站 → 直達公車

    @Test fun testStopPairFindsDirectRoutes() {
        assumeTrue("這支手機不能模擬位置", app.setLocation(25.0478, 121.5170))
        app.launch()
        button("tab.search", timeout = 10.0).click()
        button("key.nearby").click()
        val start = button("nearby.stopPair", "沒有起訖站按鈕", 10.0)
        fun pin(name: String) = app.wait(By.desc(Pattern.compile("(起點，|終點，)?${Pattern.quote(name)}，.*個站牌，.*")), 40.0)
            ?: throw AssertionError("地圖上沒有「$name」")
        pin("行政院")
        sleep(3.0) // 等地圖移到目前位置、站名排好
        start.click()
        button("stopPair.pickFrom", "沒有出現選站面板")
        app.screenshot("stop-pair-empty")
        pin("臺北車站(忠孝)").click()
        assertNotNull("起點沒有選上", app.waitExactly("起點：臺北車站(忠孝)"))
        assertFalse("只選一站不能查詢", has("stopPair.search"))
        app.screenshot("stop-pair-origin")
        pin("行政院").click()

        // 選好第二站直接進入結果頁
        val swap = button("stopPair.swap", "沒有進入結果頁", 10.0)
        assertContains("條直達路線", "忠孝東路上應該有直達公車", 30.0)
        // 307 去程先到臺北車站、再到行政院；對調後要換成返程
        assertContains("往撫遠街", "沒有列出 307 去程", 10.0)
        assertNull("不該列出反方向的 307", app.containing("往板橋"))
        sleep(3.0)
        app.screenshot("stop-pair-result")
        swap.click()
        assertNotNull("起訖站沒有對調", app.waitExactly("起點：行政院"))
        assertContains("條直達路線", timeout = 30.0)
        sleep(3.0)
        app.screenshot("stop-pair-swapped")

        // 回到地圖：選好的站還在，可以再查或結束
        text("返回").click()
        button("stopPair.search", "返回後選好的站不見了")
        sleep(1.0)
        app.screenshot("stop-pair-both")
        button("stopPair.close").click()
        button("nearby.stopPair")
    }

    // MARK: YouBike 地點搜尋：輸入地名跳到那附近

    @Test fun testBikePlaceSearchJumpsToPlace() {
        app.launch()
        button("tab.bike", timeout = 10.0).click()
        app.type(button("place.search", "YouBike 頁沒有地點搜尋框", 10.0), "小巨蛋")
        val result = button("place.result", "搜尋「小巨蛋」沒有結果", 15.0)
        assertTrue("第一個結果不是小巨蛋：${app.label(result)}", "小巨蛋" in app.label(result))
        result.click()
        // 地圖跳到那裡並插上標記
        val pin = By.desc(Pattern.compile("[臺台]北小巨蛋"))
        assertNotNull("地圖上沒有搜尋到的地點標記", app.wait(pin, 10.0))
        sleep(3.0)
        app.screenshot("bike-place-search")
    }

    // MARK: 捷運轉乘

    @Test fun testMetroJourneyWithTransfer() {
        app.launch("taiwantransit://tab/metro", "metro.showList" to true)
        text("地圖模式", "沒有以列表模式開啟", 10.0)
        // 列表第一站：南港展覽館（文湖線＋板南線轉乘站）
        val station = { row("metro\\.row\\..*", "南港展覽館", timeout = 10.0) }
        station()
        sleep(1.0)
        // 第一次點：設為出發站；再點同一站才打開卡片
        station().click()
        assertContains("出發")
        station().click()
        button("metro.pickDestination", timeout = 8.0).click()
        // 用搜尋找目的地：淡水（需轉乘一次）
        app.type(button("metro.station.search"), "淡水")
        row("metro\\.station\\..*", "淡水", timeout = 10.0).let { if (it.resourceName == "metro.station.search") button("metro.station.R28") else it }.click()
        assertContains("目的地：淡水")
        assertContains("轉乘 1 次", "南港展覽館→淡水應轉乘 1 次")
        assertContains("分鐘")
        app.screenshot("metro-journey")

        // 切換成票價：不需要金鑰就有官方票價
        text("票價").click()
        text("全票", "沒有顯示官方票價")
        text("$65")
        text("$26", "沒有顯示優惠票")
        app.screenshot("metro-official-fare")
    }

    // MARK: 捷運：沒有列車的資料來源時，列車按鈕說明要設定什麼

    @Test fun testMetroTrainButtonExplainsWhatToSetUp() {
        app.launch("taiwantransit://tab/metro")
        button("metro.trains", timeout = 10.0).click()
        text("列車位置需要先設定")
        app.screenshot("metro-trains-setup")
        text("前往設定").click()
        val row = button("settings.trtc")
        assertEquals("未設定", row.text)
        app.screenshot("settings-sources")
        row.click()
        val username = button("trtc.username")
        val verify = By.clickable(true).hasChild(By.res("trtc.verify"))
        assertNull("還沒輸入就不能測試連線", app.find(verify))
        app.type(username, "member-for-test")
        app.type(button("trtc.password"), "password-for-test")
        // 不按下去：UI 測試不打北捷 API
        assertNotNull("輸入後應該可以測試連線", app.wait(verify))
        app.screenshot("trtc-settings")
    }

    // MARK: 捷運：點車站後顯示到各站的時間／票價（可切換）

    @Test fun testMetroOriginShowsTimeAndFareToAllStations() {
        app.launch("taiwantransit://tab/metro", "metro.showList" to true)
        val rows = "metro\\.row\\..*"
        val origin = { row(rows, "南港展覽館", timeout = 10.0) }
        origin()
        sleep(1.0)
        origin().click()

        // 預設顯示旅程時間：其他站的列出現「N分」
        row(rows, "東湖", "分", message = "沒有顯示到東湖的時間")
        row(rows, "南港展覽館", "出發")
        app.screenshot("metro-origin-time")

        // 再點同一站打開卡片，切換成票價：列出現「$」
        origin().click()
        text("票價").click()
        row(rows, "東湖", "$", message = "切換後沒有顯示票價")
        app.screenshot("metro-origin-fare")

        // 切回時間
        text("旅程時間").click()
        row(rows, "東湖", "分")
    }

    // MARK: 捷運：列車的開關，縮放地圖後仍然有效

    @Test fun testMetroTrainSwitchHoldsAtEveryZoom() {
        assumeTrue("App 裡沒有北捷 API 帳密，看不到列車", app.hasAsset("TRTCAPI.plist"))
        app.launch("taiwantransit://tab/metro", "metro.liveInTests" to true)
        val trains = By.desc(Pattern.compile(".*列車，往.*"))
        val toggle = button("metro.trains", timeout = 10.0)
        // 放大到看得到列車
        repeat(3) { app.twoFingers(scale = 2.4) }
        assertNotNull("放大後沒有列車", app.wait(trains, 20.0))
        app.screenshot("metro-trains-on")
        toggle.click()
        assertNotNull("關掉後列車還在", app.waitFor(5.0) { app.find(trains) == null })
        for (scale in listOf(1.8, 0.5, 0.5)) {
            app.twoFingers(scale = scale)
            sleep(1.5)
            assertNull("關掉列車後縮放地圖，列車又出現", app.find(trains))
        }
        repeat(2) { app.twoFingers(scale = 2.0) }
        button("metro.trains").click()
        assertNotNull("打開後列車沒有回來", app.wait(trains, 10.0))
    }

    // MARK: 大眾運輸地圖切換到日本：搜尋車站 → 車站卡片 → 移到下一站

    @Test fun testTransitMapSwitchesToJapanAndShowsStation() {
        val isInTaipei = app.setLocation(25.0478, 121.5170)
        app.launch("taiwantransit://transitmap")
        val country = button("transitMap.country", timeout = 10.0)
        button("map.userLocation", "台灣地圖沒有定位鈕")
        country.click()
        button("transitMap.country.jp").click()
        // 人在台灣時日本地圖移動不到目前位置，不顯示定位鈕
        if (isInTaipei) assertNotNull("日本地圖不該有定位鈕", app.waitFor(10.0) { !has("map.userLocation") })

        app.type(button("place.search"), "Nagoya")
        row("place\\.result", "東海道新幹線", message = "沒有找到內建的名古屋站", timeout = 10.0).click()

        text("中央本線", "車站卡片沒有列出路線")
        app.screenshot("transit-map-japan")
        text("往後一站 岐阜羽島").click()
        assertNotNull("點下一站沒有換到那一站", app.waitFor(5.0) { app.find("world\\.stationCard", "岐阜羽島", "往前一站 名古屋") })

        // 已經在地圖上時，用連結也能換到另一個國家
        app.open("taiwantransit://transitmap/cn")
        val china = row("transitMap\\.country", "中國", message = "連結沒有把地圖換到中國", timeout = 10.0)
        button("map.userLocation", "中國地圖的範圍包含台灣，應該有定位鈕", 10.0)
        china.click()

        // 選單裡有韓國，可以找車站、看所屬路線
        button("transitMap.country.kr").click()
        app.type(button("place.search"), "Osong")
        row("place\\.result", "湖南高速線", message = "沒有找到內建的五松站", timeout = 10.0).click()
        text("京釜高速線", "車站卡片沒有列出路線")
        text("往後一站 公州")
        app.screenshot("transit-map-korea")
    }

    // MARK: TDX 金鑰錯誤處理

    @Test fun testInvalidTDXCredentialsShowError() {
        app.launch("taiwantransit://settings/tdx")
        app.type(button("tdx.clientID", timeout = 10.0), "invalid-client-for-test")
        app.type(button("tdx.clientSecret"), "invalid-secret")
        text("儲存並測試連線").click()
        assertContains("連線失敗", "錯誤金鑰沒有顯示失敗訊息", 30.0)
        app.screenshot("tdx-invalid")
    }
}
