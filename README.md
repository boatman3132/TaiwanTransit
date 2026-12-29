# 搭車通（TaiwanTransit）

一款以 **Bus+** 為藍本、功能與操作流程對齊的台灣大眾運輸查詢 iOS App（SwiftUI）。
畫面結構、資訊架構、互動方式都照 Bus+ 的設計；名稱、圖示、配色細節與所有美術素材為原創，避免侵犯 Bus+ 的商標與著作權。這份專案是讓你繼續修改的基礎版本。

> 本 App 與 Bus+（Shuttle Network Limited）無任何關係。

---

## 功能對照（Bus+ → 本專案）

| Bus+ 功能 | 本專案 | 位置 |
|---|---|---|
| 首頁：推薦／最愛／回家分頁 | ✅ 不顯示天氣；收藏群組可自訂新增、改名、排序；搜尋公車路線改到最下方的「公車」分頁 | `Features/Home/` |
| 推薦：快速功能磚（公共自行車、臺鐵、高鐵、捷運、附近站牌一次全部顯示） | ✅ | `RecommendView.swift` |
| 收藏站牌，打開即看到站時間 | ✅ 到站膠囊：進站中（紅）、將到站（綠）、N 分、未發車、末班駛離、未營運 | `FavoriteGroupListView.swift`、`Components/ETAPill.swift` |
| 搜尋公車路線（含紅、藍、綠…前綴鍵盤） | ✅ 最下方「公車」分頁；自訂路線鍵盤（兩頁前綴）＋可切換文字鍵盤、最近查詢；從路線頁或其他分頁返回時原本的文字會全選，直接輸入就取代 | `Features/Search/` |
| （本專案新增）未發車時的預估時間 | ✅ 雙北公車還沒從起站發車時，依公告時刻表推算下一班幾點發車、倒數幾分鐘到這一站（膠囊寫「尚未發車／預估 N 分」兩行）。到站時間用過去同時段（平日、假日各 11 個時段）每一段的行車時間加總。只公告班距的路線和沒有班表的返程，用過去幾天實際發車的規律推算，一樣標「預估」，誤差較大。公告班次會先和實際紀錄核對：從中途站才發車的，前面的站不顯示；往返寫在一起的分回各自方向；平常根本沒開的拿掉；有時開有時不開的（過去不到四分之三的日子有車），路線頁與站牌頁的膠囊改寫「不一定開」並畫成虛線框，收藏與小工具仍寫「尚未發車」。路線頁標題列寫出下一班的發車時間與起站，首頁收藏、站牌頁、小工具同樣適用 | `Shared/Providers/Timetable/`、`tools/bus-timetable/` |
| 路線動態：地圖＋可拖曳列表、雙向分頁、車牌標籤（♿ 低地板） | ✅ 接下來的班次都不會停的站（官方標「不停靠」、暫時裁撤、或前面還有車要來卻標「末班駛離」的繞駛路段）時刻表與地圖都略過，恢復停靠後自動放回；路線線型、站牌圓點、公車位置、站牌時間軸。到站時間與公車位置固定每 20 秒更新，離開 App 再回來立刻更新；地圖上的公車沿路線推算移動，最多比車機最後回報的位置往前 150 公尺（`BusMotion.swift`）。時刻表兩段高度：只露出定位（或最近）的站／露出 5 站（預設，定位的站在第 3 列），地圖把定位的站放在露出區域中間；點地圖上的站不跳選單，時刻表直接捲到該站，換方向時維持定位（換成對向同一站） | `Features/RouteDetail/` |
| 長按站牌：加入收藏、到站提醒 | ✅ 路線頁點一下站牌只定位，長按時刻表上的站牌才跳出選單（地圖上的站點只能點一下定位）；可選群組；到站前 1/3/5/10 分鐘本機通知 | `StopActionSheet.swift`、`Core/ReminderManager.swift` |
| 路線資訊（業者、首末班、班距、票價） | ✅ | `RouteInfoSheet` |
| 站牌地圖：附近站牌、地點搜尋、規劃路線到目的地 | ✅ Apple 地圖搜尋；導航可開 Apple 地圖或 Google 地圖（大眾運輸） | `Features/Nearby/` |
| （本專案新增）起訖站查直達公車 | ✅ 附近站牌地圖按「起訖站」，依序點起點、終點兩站，就列出所有不必轉乘的公車與各自還有多久到起點站（依到站時間排序，照設定的間隔自動更新）。只列從起點開往終點的方向，可一鍵對調；同名的站牌（馬路兩側、路口四邊）算同一站，不同站名不合併。起點或終點目前不停靠的路線另外列在最下面。選好起點後可以移動地圖或搜尋地點再選終點；免金鑰模式同附近站牌，只涵蓋臺北市聯營公車 | `Features/Nearby/DirectBusRoutes.swift`、`StopPairView.swift` |
| 站牌詳細（此站所有路線） | ✅ 依到站時間或路線排序 | `Features/Station/` |
| （本專案新增）路線頁的混合預估 | ✅ 雙北公車的路線頁把官方預估和「最近一台還沒到的車，照歷史行車時間還要多久」加權平均，不多抓資料。用 2026-12-22～27 的進出站紀錄驗證，平日誤差 1 分鐘內的比例：1–5 分 61% → 72%、5–15 分 42% → 47%，15 分以上幾乎沒差。前面沒有同方向的車、兩邊差太多、或不是雙北的路線照官方的。只有路線頁使用；首頁收藏、站牌頁、小工具、到站提醒仍是官方時間，可能差一兩分 | `Shared/Providers/Timetable/BusArrivalBlend.swift` |
| 點公車站看同一班車到後面各站的時間 | ✅ 點地圖或時刻表上的站：標題列寫下一班的車牌與幾分後到，後面每一站寫「此班車 N 分・幾點到」，地圖站點也改成時間方框；再點一次收起。中間有前一班車時，把官方時間接回同一班車 | `BusTripForecast.swift` |
| 公車線與捷運線平行 | ✅ 走同一條路時捷運線固定，公車線移到旁邊（行駛方向右側，去回程分在兩邊），縮放後重新計算間距 | `RouteLanes.swift` |
| 捷運路線圖（台北、桃園機捷、台中、高雄） | ✅ 以真實地理位置繪製路網（OSM 資料），另有列表模式（上方可切換城市）。臺北・機捷、臺中、高雄都畫在同一張地圖上，點哪個城市的車站就用那個路網計算時間與票價。臺北捷運與桃園機場捷運合併在同一張圖（「台北捷運・機捷」），可跨系統計算轉乘（台北車站、三重、新北產業園區）。所有地圖的捷運車站都用帶圓角的編號牌（R10、BL12；轉乘站外包黑框），捷運頁與大眾運輸地圖縮小到整個路網的編號放不下時，全部改成圓點，再縮小就依下一列的車站分級逐級收起；兩站幾乎同一個地方時會把其中一個編號挪開（例如十四張）；其他地圖太擠時縮成小長方形；目前位置的藍點一律在站點下面，不會擋住點擊 | `Features/Metro/`、`MetroNetwork.displayGroups` |
| （本專案新增）縮小地圖時依車站分級收起站名 | ✅ 捷運頁、臺鐵地圖選站、大眾運輸地圖共用同一套規則：全部車站 → 重要站 → 主要站 → 只剩路線，站名與圓點一起收。臺鐵：一等站＋特等站 → 特等站；高鐵：跳站車停的站 → 直達車停的站；捷運：各路網進出站人數前 1/3 → 前 10%（轉乘站各線加總）。只看比例尺、不看畫面位置，移動地圖不會改變留下哪些等級；同一級還是擠不下時留等級高、人多的站。已選的起訖站一律保留。高鐵只畫在大眾運輸地圖。門檻在 `StationTierLimits`。YouBike 地圖與日本、中國路網維持原本規則 | `Features/TransitMap/StationTier.swift`、`Components/StationNameLabel.swift` |
| （本專案新增）捷運地圖上行駛中的列車 | ✅ 捷運頁地圖右上角的列車按鈕開關：開著時不管縮放多少都畫出路上每一班車（縮小時圖示跟著變小），關掉就都不畫，會記住上次的選擇。列車沿軌道照實際行車時間加速、等速、減速、停站；靠行駛方向右側，對向交會時並排。臺北捷運、環狀線用北捷 API 的各站到站倒數推算（需臺北捷運金鑰，每 15 秒更新，官方沒有提供列車座標），站間秒數用 TDX 官方資料；沒有臺北捷運金鑰、只有 TDX 金鑰時，淡水信義、松山新店、中和新蘆、板南線改照時刻表推算；機場捷運、高雄捷運與輕軌、淡海／安坑輕軌、三鶯線一律照 TDX 逐站時刻表（需金鑰，不反映誤點）。兩種金鑰都沒有時按鈕是關的，按下會說明要設定什麼。台中捷運、貓空纜車沒有公開的即時資料與逐站時刻表，不顯示。只在開著且停在捷運頁時查資料 | `Features/Metro/Trains/` |
| （本專案新增）地圖列車的車廂擁擠度 | ✅ 需臺北捷運金鑰。淡水信義、松山新店、中和新蘆、板南、文湖線的列車車身上，每節車廂一個圓點：綠（舒適）、黃（正常）、橘（略擠）、紅（擁擠），從車頭排到車尾；北捷 API 約 20 秒更新一次。文湖線沒有車次號，靠到站時刻對應，對不出來的車不顯示圓點；其他路線沒有公開資料 |
| 捷運旅程時間、票價、進站動態 | ✅ 旅程時間免金鑰（內建路網計算轉乘）。臺北捷運與環狀線的票價用內建的官方票價表（全票、優惠票），免金鑰；進站倒數用北捷 API（需臺北捷運金鑰），沒有時改用 TDX。其他路線的票價與進站動態走 TDX | `MetroStationSheet.swift`、`MetroFares.swift` |
| 點車站後在圖上顯示到各站的時間／票價 | ✅ 可切換「旅程時間／票價」，地圖與列表模式都會標示，地圖上直接寫在車站編號牌的框裡，轉乘站和一般車站的框一樣大；地圖縮小時依車站分級收起小站，放大顯示更多站。臺北捷運與環狀線用內建的官方票價；淡海／安坑輕軌、三鶯線沒有 TDX 金鑰時依路網距離估算（標示「估算」），有 TDX 金鑰改用官方票價與旅行時間 | `MetroOriginModel.swift`、`MetroView.swift` |
| 臺鐵時刻查詢（起訖站、日期時間、常用路線、誤點、票價） | ✅ 點班次看停靠站：整班車所有停靠站的到站／發車時間（同高鐵版面），標示上車／下車站、上車後幾分鐘抵達、列車即時位置與誤點預估時間（TDX）；無金鑰時依內建路網推算示範停靠站。臺鐵分頁直接是「地圖選站」：在臺鐵路線圖（15 條幹支線、241 站）上依序點選出發站、抵達站，選好就直接進時刻表；可搜尋站名、縮小時依車站等級收起小站，出發時間與常用路線也在地圖上 | `RailSearchView.swift`、`TRAMapStationPicker.swift` |
| 高鐵車站時刻表 | ✅ 左右滑動切換車站；上行（北上）靠左、下行（南下）靠右；直／跳／站車種圓章（依停靠站自動判斷）、車次、時間、起訖站、停靠站；點班次看停靠站的到站／發車時間（不列過站不停的站，並顯示相對本站時間）；可選日期、跳到最近高鐵站，右上角仍可用起訖站查詢 | `THSRTimetableView.swift`、`THSRTrainDetailView.swift`、`Shared/Providers/Rail/THSRTimetable.swift` |
| 公共自行車 | ✅ 地圖上每個站點上方標示可借車輛、下方標示可還空位，縮小地圖（畫面半徑超過約 2.5 公里，或畫面裡超過 150 站）時改用依可借數量著色的小圓點、不標數字：整個畫面切成約 8 × 16 格、每格只留一點（稀疏、分布到畫面邊緣），小圓點畫在地圖線條圖層，捷運、臺鐵站名永遠在小圓點上方、不會因為重疊被藏起來（點小圓點附近即可打開該站）；小圓點模式不查 TDX 即時數量（顏色用上一次查到的數量），放大回來停下後才查（免費開放資料的站點小圓點也查，顏色跟著即時數量）；點站點以浮動卡片顯示詳情。地圖預設「大眾運輸」模式（淡色底圖＋內建臺鐵、捷運路線與車站圓點、站名（樣式同臺鐵、捷運地圖，站名擋到時自動隱藏）；MapKit 沒有開放 Apple 地圖的大眾運輸圖層），可切換標準、衛星。上方搜尋框可輸入地名、捷運站、店家、景點（Apple 地圖地點搜尋，不經過 TDX），選了就跳到那附近並立刻查即時數量。全部站點位置存在手機（TDX 每縣市一份、7 天更新一次；雙北用臺北市資料大平台＋新北市資料開放平台），移動、縮放地圖時直接在本機找站點、不查網路；畫面上全是雙北開放資料的站點（或沒有 TDX 金鑰）時，地圖一停下就馬上查整個畫面的即時數量（整市一個檔案、30 秒內重用，不佔 TDX 流量）；有外縣市站點時才照 TDX 規則：地圖停下 5 秒後查地圖中心方圓 1 公里（1 個請求）；停在這頁時每分鐘更新一次；還沒查到的站先顯示上一次的數量 | `Features/Bike/`、`Shared/Providers/Bike/BikeStationIndex.swift` |
| YouBike 導航（App 內） | ✅ YouBike 地圖搜尋目的地後自動規劃「步行到最近有車的站 → 騎到離目的地最近有空位的站 → 步行到目的地」，先用 3 分鐘內的可借／可還數量馬上規劃，再於背景用最新的確認（沒車／沒空位會自動重新規劃）。按「開始導航」後全程在 App 內：地圖跟著移動、上方顯示轉彎指示並用語音唸出（手機有下載高音質的台灣中文語音時優先使用），到站自動換下一段。導航中地圖只留導航路線、借車站與還車站，其他站點與捷運、臺鐵路網都隱藏。偏離路線自動重算；每分鐘查一次要去的站，沒車／沒空位時自動改到下一站，也可自己按「沒車換站」「沒位換站」。鎖定螢幕、切到其他 App 時繼續（導航中才在背景使用定位）。走路比較快時會提示。點站點卡片的「步行前往」也是 App 內導航，不會跳到 Apple 地圖。路線由 Apple 地圖計算（免金鑰），目的地直線 30 公里內 | `Features/Bike/Navigation/` |
| 日本、韓國、中國鐵路地圖 | ✅ 大眾運輸地圖右上角可切換台灣／日本／韓國／中國。日本：新幹線 8 條與在來線主要幹線 21 條（1,760 站）；韓國：高速線 3 條與一般鐵路幹線 13 條（295 站）；中國：高鐵與 200 km/h 級路線 155 條（1,457 站）。點車站看所屬路線與前後站，可用繁中、當地文字或英文搜尋車站。只有路線與車站，沒有時刻與票價 | `Features/TransitMap/WorldRailNetwork.swift`、`WorldStationCard.swift` |
| 小工具「即時查」（不需解鎖看到站時間） | ✅ 小、中、大尺寸＋鎖定畫面；可選收藏群組；跟隨 App 主題色 | `TaiwanTransitWidget/` |
| YouBike 背景更新 | ✅ App 在背景時約每 30 分鐘更新附近 1 公里的可借／可還數量（實際時間由 iOS 決定，滑掉 App、低耗電模式時不會執行）；預設只用 Wi-Fi（雙北一次約 1.7 MB），不開 GPS。允許「永遠」定位後才會跟著使用者移動（大幅位置變動）。設定 › YouBike 可開關並看上次更新時間 | `Core/BikeBackgroundRefresh.swift` |
| 地圖的定位鈕 | ✅ 所有地圖的「回到目前位置」都在右下角，下方有卡片時移到卡片上方；指北針留在右上角。大眾運輸地圖切到別的國家、地圖移動不到目前位置時不顯示 | `Components/MapControls.swift` |
| 最下方分頁列 | ✅ 首頁／公車／YouBike／臺鐵／捷運，所有畫面（路線動態、站牌、設定、班次詳細…）都會一直顯示；附近站牌與設定改由首頁（快速功能、「⋯」選單、側邊選單）進入 | `App/RootView.swift`、`Core/AppRouter.swift` |
| 側邊選單 | ✅ | `SideMenu.swift` |
| 付費主題（VIP） | ✅ 7 種主題免費切換（無內購、無廣告） | `Shared/UI/Theme.swift` |

**刻意不同的地方**
- 不放廣告、不做訂閱內購。
- App 名稱、圖示、主題配色為原創，不使用 Bus+ 的任何素材或商標。
- 捷運圖沒有使用各捷運公司的官方路線圖圖檔（有著作權），改用地圖上的真實路網。

---

## 資料來源

| 資料 | 來源 | 需要金鑰？ |
|---|---|---|
| 臺北市公車（路線、站牌、到站時間、車輛位置） | 臺北市資料大平台公車動態 `tcgbusfs.blob.core.windows.net/blobbus` | ❌ 免金鑰 |
| 新北市公車（同上，格式相同；兩市都含路線軌跡 `GetBusShape.gz`） | 臺北市資料大平台公車動態 `tcgbusfs.blob.core.windows.net/ntpcbus`（有 TDX 金鑰時用來分流） | ❌ 免金鑰 |
| 雙北公車時刻表（1,037 條路線）、國定假日 | 大臺北公車網站（2026-12-14 擷取）、政府行政機關辦公日曆表，加上 `tools/bus-collector` 收集的實際發車紀錄，內建在 `Shared/Resources/bus_timetable.txt`，更新方式見 `tools/bus-timetable/README.md` | ❌ 內建 |
| 臺北市 YouBike 2.0 | 臺北市資料大平台 `youbike_immediate.json` | ❌ 免金鑰 |
| 新北市 YouBike 2.0 | 新北市資料開放平台 `data.ntpc.gov.tw/api/datasets/010e5b15-…/json`（分頁，每頁 1000 站） | ❌ 免金鑰 |
| 捷運路網、車站 | OpenStreetMap（© OpenStreetMap contributors, ODbL），已內建在 `TaiwanTransit/Resources/metro_network.json` | ❌ 內建 |
| 北捷、環狀線站間行駛與停站秒數（推算列車位置） | 交通部 TDX `S2STravelTime`，內建在 `TaiwanTransit/Resources/metro_run_times.json`（象山－廣慈/奉天宮官方沒有，是估計值） | ❌ 內建 |
| 臺北捷運、環狀線任兩站的票價 | 政府資料開放平臺「臺北捷運系統票價」（臺北大眾捷運股份有限公司，政府資料開放授權條款），2026/9/29 起適用，內建在 `TaiwanTransit/Resources/metro_fares.json`，以 `tools/metro-fares/build_metro_fares.py` 更新 | ❌ 內建 |
| 臺北捷運、環狀線進站倒數、列車位置、車廂擁擠度、旅程時間 | [臺北捷運公司 API](https://www.metro.taipei/cp.aspx?n=BDEB860F2BE3E249) | ✅ 需向臺北捷運公司申請 |
| 臺鐵路網、車站（地圖選站） | OpenStreetMap，內建在 `TaiwanTransit/Resources/tra_network.json`；車站 id 即 TDX 車站代碼 | ❌ 內建 |
| 臺鐵車站等級、捷運各站進出人數（縮小地圖時的車站分級） | 維基百科「臺灣鐵路車站等級」「臺北捷運車站列表」、政府資料開放平臺（桃園、臺中、高雄捷運各站運量）、新北捷運環狀線 2020 年運量報告；高雄輕軌、淡海／安坑輕軌、三鶯線、貓空纜車沒有逐站資料，是估計值。內建在 `tra_network.json` 的 `grade` 與 `TaiwanTransit/Resources/metro_ridership.json`，以 `tools/station-tiers/build_station_tiers.py` 更新 | ❌ 內建 |
| 日本鐵路路線、車站 | 国土数値情報（鉄道データ）国土交通省（CC BY 4.0），以 OpenStreetMap（ODbL）比對，內建在 `TaiwanTransit/Resources/world_rail_jp.json` | ❌ 內建 |
| 韓國鐵路路線、車站 | OpenStreetMap（ODbL），高速線站名取自 Wikipedia（CC BY-SA 4.0）、一般鐵路中文站名取自 Wikidata（CC0），以 KORAIL、SR、國家鐵道公團公開資料核對車站、停靠與里程，內建在 `TaiwanTransit/Resources/world_rail_kr.json` | ❌ 內建 |
| 中國高鐵路線、車站 | OpenStreetMap（ODbL），站名以 12306 車站表核對，內建在 `TaiwanTransit/Resources/world_rail_cn.json`；更新方式見 `tools/world-rail/README.md` | ❌ 內建 |
| 天氣 | Open-Meteo | ❌ 免金鑰 |
| 全台公車、臺鐵、高鐵、捷運進站動態、臺北捷運與環狀線以外的捷運票價、全台公共自行車 | 交通部 TDX | ✅ 需免費註冊 |

**雙北分流（減少 TDX 流量）**：有 TDX 金鑰時，雙北（TDX 代碼開頭 `TPE`、`NWT`）的公車路線清單、站序、到站時間、車輛位置、附近站牌，以及雙北 YouBike 的站點與即時數量，一律先查上面的開放資料，不佔 TDX 流量；TDX 代碼＝業管機關簡碼＋原系統代碼（例：307 是 `TPE16111` ↔ 開放資料路線 16111），所以收藏的 TDX 路線可直接沿用。開放資料查不到（新路線、代碼對不上、平台故障）才退回 TDX。路線線型也用開放資料的路線軌跡（`GetBusShape.gz`，臺北 98%、新北 100% 路線都有，只取主路線，存手機一天），只有開放資料缺軌跡的路線才向 TDX 補線型，所以雙北公車基本上完全不查 TDX。實作在 `Shared/Providers/TaipeiOpenData/TwinCityOpenData.swift`。
**沒有 TDX 金鑰時**：公車使用臺北市開放資料，YouBike 使用雙北開放資料，雙北可以完整使用；臺鐵、高鐵會顯示標示清楚的「示範資料」，方便你調整介面。
**設定 TDX 金鑰**：到 <https://tdx.transportdata.tw/register> 免費註冊，在會員中心取得 Client ID／Secret，填到 App 的「設定 › TDX 金鑰」，按「儲存並測試連線」。成功後全部改用 TDX 即時資料（公車可在「公車查詢縣市」勾選要搜尋的縣市）。
**設定臺北捷運金鑰**：向臺北捷運公司申請 API 會員，把核發的帳號密碼填到「設定 › 臺北捷運金鑰」，按「儲存並測試連線」，通過才會儲存。自己建置時也可以內建：照 `tools/trtc-api/TRTCAPI.example.plist` 建立 `TaiwanTransit/Resources/TRTCAPI.plist`（不進版本控制）。兩種都有時用設定頁填的那組；這組帳密只用在臺北捷運與環狀線，臺中、高雄捷運走 TDX。

---

## 建置與執行

需求：Xcode 26 以上、[XcodeGen](https://github.com/yonaskolb/XcodeGen)（`brew install xcodegen`）。

```bash
cd "台灣大眾運輸交通查詢"
xcodegen generate
open TaiwanTransit.xcodeproj
```

- **模擬器**：直接選 iPhone 模擬器按 Run。命令列建置可用：
  `xcodebuild -scheme TaiwanTransit -destination 'platform=iOS Simulator,name=iPhone 17 Pro' CODE_SIGN_STYLE=Manual CODE_SIGN_IDENTITY=- build`
  （本機簽章，App 與小工具才會帶 App Group 權限而共用收藏資料）
- **裝到自己的 iPhone**：在 Xcode 中選 `TaiwanTransit` 與 `TaiwanTransitWidget` 兩個 target → Signing & Capabilities → 選你的 Team（這台 Mac 上已有你的 Personal Team）。也可以在 `project.yml` 的 `DEVELOPMENT_TEAM` 填入 Team ID 後重新 `xcodegen generate`。
  - App 與小工具共用 App Group `group.com.louishsueh.TaiwanTransit`；若改 bundle ID 前綴要一起改。
  - 免費的 Personal Team 安裝的 App 7 天後需重新安裝；若簽章時提示不支援 App Groups，可先在 `project.yml` 移除兩個 target 的 `com.apple.security.application-groups`（App 仍可正常使用，只是小工具讀不到收藏）。

> `project.yml` 是專案的唯一來源；新增檔案後重新執行 `xcodegen generate` 即可，不需要手動改 `.xcodeproj`。

### 自動重新安裝（延長免費簽名的 7 天期限）

`tools/auto-reinstall/auto-reinstall.sh` 由 launchd 每小時叫一次，每臺 iPhone 每天重新簽名、覆蓋安裝一次，收藏與 TDX 金鑰不受影響。手機要和 Mac 在同一個 Wi-Fi（或接線）；不在線上就等下一小時再試。安裝的是工作區目前的程式碼，包含還沒 commit 的修改；編譯失敗時手機上的舊版不會被動到。

- 設定手機：把 `tools/auto-reinstall/devices.example` 複製成 `devices.env`（不進版本控制），填入 Team ID 與 UDID。
- 立刻重裝：`tools/auto-reinstall/auto-reinstall.sh --force`
- 紀錄：`~/Library/Logs/TaiwanTransitReinstall.log`
- 排程：`~/Library/LaunchAgents/com.louishsueh.TaiwanTransit.reinstall.plist`，經由 `~/Library/Application Support/TaiwanTransitReinstall/TransitReinstall.app` 包一層，才能取得「文件」資料夾權限。
- 停用：`launchctl bootout gui/$(id -u) ~/Library/LaunchAgents/com.louishsueh.TaiwanTransit.reinstall.plist`
- 免費帳號在 Apple 端的 App Group 登記會失效，命令列補不了。腳本會在背景用 Xcode 打開專案，讓它自動補登記；若仍跳出「App Group 登記失效」通知，請在 Xcode 的 `TaiwanTransit` 與 `TaiwanTransitWidget` → Signing & Capabilities 確認 Team 已選、App Groups 有 `group.com.louishsueh.TaiwanTransit`，下一小時就會自動恢復。

### 測試

```bash
xcodebuild test -project TaiwanTransit.xcodeproj -scheme TaiwanTransit \
  -destination 'platform=iOS Simulator,name=iPhone 17 Pro' \
  CODE_SIGN_STYLE=Manual CODE_SIGN_IDENTITY=-
```

- `TaiwanTransitTests`：415 個單元測試，用真實臺北開放資料切出的樣本（`TaiwanTransitTests/Fixtures/`）驗證解析、TDX 轉換、捷運轉乘計算、收藏儲存、TDX 流量控管（假網路層，`TDXClientTests`）、公車路線本機索引（`TDXRouteIndexTests`）、公車線與捷運線平行（`RouteLanesTests`）、同一班車到後面各站的時間（`BusTripForecastTests`）、YouBike 導航（`BikeNavigatorTests`）、捷運地圖上的列車（`MetroTrainTests`）、日本、韓國與中國路網（`WorldRailNetworkTests`）、預先下載（`PrefetchTests`）等；另把小工具各尺寸渲染成圖片附在測試結果中（`WidgetSnapshotTests`）。
- `TaiwanTransitUITests`：15 個端對端操作測試（需要網路），涵蓋 YouBike 導航、起訖站查直達公車、大眾運輸地圖切換到日本與韓國、最下方分頁與首頁入口、「公車」分頁搜尋 307 → 路線動態 → 加入最愛 → 首頁看到、路線地圖顯示全線、臺鐵查詢與班次停靠站、地圖選站、系統字級調到最大時的臺鐵頁、高鐵車站時刻表與起訖站班次、捷運轉乘與到各站時間／票價、沒有金鑰時按列車按鈕到「臺北捷運金鑰」設定頁、TDX 錯誤金鑰。
- UI 測試以 `-uiTesting YES -resetState YES` 啟動：收藏、設定與 TDX 金鑰改存在獨立的測試儲存區，跑測試不會清掉你在模擬器上自己的收藏與金鑰。

### 深層連結（也用於自動化測試）

| 連結 | 開啟 |
|---|---|
| `taiwantransit://route/307` | 路線 307 動態 |
| `taiwantransit://search`、`tab/search` | 「公車」分頁 |
| `taiwantransit://tab/bike`、`tab/tra`、`tab/metro` | 切換最下方分頁（YouBike／臺鐵／捷運） |
| `taiwantransit://tab/map`、`tab/settings` | 從首頁打開附近站牌地圖／設定 |
| `taiwantransit://bike` | YouBike 分頁 |
| `taiwantransit://transitmap/jp`、`/kr`、`/cn`、`/tw` | 大眾運輸地圖（日本／韓國／中國／台灣） |
| `taiwantransit://rail/tra`、`rail/thsr` | 臺鐵分頁／高鐵車站時刻表（從首頁進入） |
| `taiwantransit://settings/tdx`、`settings/trtc`、`settings/theme` | 設定頁面 |
| `taiwantransit://favorite/<id>` | 小工具點擊收藏站牌 |

啟動參數 `-deeplink <連結>` 可在啟動時直接開啟畫面；`-uiTesting YES` 改用獨立的測試儲存區，搭配 `-resetState YES` 從空白狀態開始（UI 測試使用）。

---

## 專案結構

```
project.yml                     XcodeGen 設定（targets、Info.plist、App Group）
Shared/                         App 與小工具共用（不含 UIKit 依賴）
  Models/                       BusRoute、BusStop、ArrivalState…
  Providers/
    BusProvider.swift           公車資料介面、依來源選擇 provider
    TaipeiOpenData/             臺北市開放資料（免金鑰）
    TDX/                        TDX 用戶端（OAuth）、資料格式、公車 provider
    Timetable/                  雙北公車時刻表：推算未發車班次的到站時間
    Rail/                       臺鐵、高鐵（TDX＋示範資料）
    Metro/                      內建路網、轉乘計算、官方票價表、北捷 API 與 TDX 的進站動態
    Bike/                       YouBike（臺北免金鑰／TDX 全台）
    Weather/                    Open-Meteo
  Persistence/                  App Group、收藏、TDX 金鑰
  UI/Theme.swift                主題色
TaiwanTransit/                  App
  App/                          進入點、RootView、導覽目的地
  Core/                         AppRouter、AppSettings、定位、收藏、到站提醒
  Components/                   到站膠囊、可拖曳抽屜、狀態畫面
  Features/                     Home、Search、RouteDetail、Station、Nearby、Bike、Metro、Rail、Settings
  Resources/                    Assets、metro_network.json、metro_fares.json、world_rail_jp.json、world_rail_kr.json、world_rail_cn.json
TaiwanTransitWidget/            小工具（即時查）：FavoritesWidgetViews.swift（畫面＋資料）、TaiwanTransitWidgetBundle.swift（進入點）
TaiwanTransitTests/             單元測試＋真實資料樣本
TaiwanTransitUITests/           UI 測試
```

### 常見修改入口

- **換 App 名稱**：`project.yml` 的 `CFBundleDisplayName`，以及 `SideMenu.swift`、`SettingsView.swift` 中的「搭車通」。
- **換配色／新增主題**：`Shared/UI/Theme.swift` 的 `AppTheme.all`。
- **到站時間門檻**（進站中 60 秒、將到站 180 秒）：`Shared/Models/ArrivalDisplay.swift`。
- **混合預估**（官方與推算的比重、停站秒數、差多少就不混合）：`Shared/Providers/Timetable/BusArrivalBlend.swift`，Android 的 `BusArrivalBlend.kt` 要一起改。
- **未發車的預估時間**（誤點寬限、和常態發車時刻差幾分鐘算同一班、尖峰時段）：`Shared/Providers/Timetable/BusTimetable.swift`。
- **YouBike 查詢時機**（停下幾秒後查、查多大範圍、地圖上最多幾站）：`TaiwanTransit/Features/Bike/BikeView.swift` 的 `BikeModel.settleDelay`、`fetchRadius`、`maxVisible`；有公共自行車的縣市：`TDXBikeProvider.bikeCities`。
- **YouBike 導航**（到站距離、偏離多遠重算、多久檢查一次站點、語音提示距離）：`Features/Bike/Navigation/BikeNavigator.swift`；挑站規則（找多遠、比較幾站）：同資料夾的 `BikeTripPlanner`。
- **捷運旅程時間估算**（一般每站 2 分、機場捷運每站 4 分、轉乘 5 分；北捷台北車站與機捷台北車站之間 10 分）：`Shared/Providers/Metro/MetroNetwork.swift` 的 `MetroTiming`。
- **合併到同一張圖的路網**：同檔案的 `MetroNetwork.displayGroups`（目前把 TRTC 與 TYMC 合併；內建資料檔本身沒有改）。
- **地圖站點位置**：`Shared/Providers/Metro/MetroMapLayout.swift`。每站對齊到所屬路線中心線；轉乘站各線月台相距 35 公尺內合成一點（`mergeDistance`），更遠則各畫一點並以轉乘連接線相連。
- **高鐵車種判斷**（起訖間每站停＝站、停 6 站以內＝直、其餘＝跳）：`Shared/Providers/Rail/THSRTimetable.swift` 的 `THSRLine.classify`。
- **更新臺北捷運票價**（票價調整或有新車站通車時）：執行 `python3 -I tools/metro-fares/build_metro_fares.py`，重新產生 `metro_fares.json`，iOS 與 Android 共用。
- **捷運票價估算公式**（只剩官方票價表沒有的淡海／安坑輕軌、三鶯線使用：5 公里內 20 元，之後每 3 公里 +5 元，最高 65 元；經過機場捷運的旅程不估算，需 TDX）：`MetroNetwork.swift` 的 `MetroFareEstimator`。
- **路線鍵盤的前綴按鍵**：`RouteSearchView.swift` 的 `prefixPages`。
- **新增資料來源**：實作 `BusProvider`／`RailProvider`／`BikeProvider` 協定，在 `BusProviders` 等工廠中選用。
- **更新捷運路網**：`metro_network.json` 由 OpenStreetMap 產生，新路線通車後可重新抓取。
- **更新日本、韓國、中國路網，或新增國家**：`tools/world-rail/README.md`；選單裡的國家在 `WorldRailNetwork.swift` 的 `TransitMapCountry`。

---

## 已知限制

- 免金鑰模式的公車只涵蓋「臺北市公車動態資訊」資料集（臺北市聯營公車，含大部分雙北共營路線）；其他縣市要用 TDX。
- 免金鑰模式的路線圖用開放資料的路線軌跡（`GetBusShape.gz`）；少數沒有軌跡的路線以站牌連線繪製。
- 未發車的預估時間是內建時刻表推算的：時刻表改點、颱風停駛、臨時加班車都不會反映，需重跑 `tools/bus-timetable/` 更新；只有雙北公車有。平日傍晚實測，用過去班次推算的時間去程約 82%、返程約 70% 在 ±5 分鐘內。
- YouBike 導航的單車路線由 Apple 地圖決定，會走一般道路，不一定有自行車道，請以現場標誌為準；App 被滑掉後導航就結束，不會恢復。
- 中國高鐵資料沒有官方路線清單可核對，可能有遺漏；東側、西側站場分開的大站，路線可能只畫到其中一側。在中國大陸境內使用時，Apple 地圖底圖可能採用不同座標系，路線會和底圖錯開。
- 到站提醒是依當下的預估時間排程本機通知，App 在前景時會持續校正；App 長時間在背景時以最後一次預估為準。
- 小工具由系統排程更新（約每 5 分鐘），無法像 App 內每 20 秒更新。
- TDX 相關功能依 TDX 文件格式實作，並用樣本資料做過單元測試。臺鐵時刻、票價、班次停靠站（`DailyTrainTimetable/Today/TrainNo`）與列車即時位置已用真實金鑰驗證；其他日期的班次停靠站（`DailyTrainTimetable/TrainDate` 加車次篩選）、全台公車、高鐵與捷運的 TDX 路徑尚未用真實金鑰逐一驗證。
- TDX 免費會員有流量限制，所有 TDX 請求統一由 `TDXClient` 控管：Token 只取一次並存到 App Group（App 重開、小工具共用）；請求排隊平均送出（預設每秒最多 4 次，`TDXClient.Configuration.minInterval`）；同網址同時的請求合併；回應依類型快取（即時到站 8 秒、捷運／臺鐵即時 20 秒、自行車 30 秒、每日時刻表 30 分鐘、路線／站牌／票價 6 小時，`TDXCachePolicy`）；遇到 429 全部一起暫停後自動重試，仍失敗時先顯示不太舊的資料。公車路線搜尋改用本機索引（`TDXRouteIndex`）：每個縣市的路線清單只下載一次存在手機（App Group Caches，每 7 天背景更新），打字搜尋不再呼叫 TDX；設定 › 公車查詢縣市可看下載狀態並手動重新下載。很少變動的回應（路線站序／線型、車站、票價存 7 天；指定日期的時刻表存 3 小時）也會存到手機（App Group Caches/TDXResponses，上限 60 MB），App 重開不必重查；高鐵車站用內建清單、起訖站班次從整天時刻表找（一天 1 次 API）。App 啟動 4 秒後 `TDXPrefetcher` 在背景以低優先權（使用者的請求先走、每次間隔 1 秒）預先下載收藏路線的站序與線型、臺鐵車站、常用臺鐵／高鐵路線今天的時刻表與票價；設定 › 本機資料可看大小並清除。若仍常看到「查詢太頻繁」，可在設定把首頁與站牌頁的自動更新間隔調長（公車路線頁固定 20 秒）、少勾幾個公車查詢縣市。
