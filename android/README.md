# 搭車通 Android 版

iOS 版的對應版本：同樣的功能、操作流程、畫面與主題，用 Kotlin＋Jetpack Compose 重寫。支援 Android 8.0 以上的手機（直向、繁體中文）。功能清單見專案根目錄的 [README](../README.md)，這裡只寫 Android 特有的部分。

---

## 裝到手機

需求：JDK 17、Android SDK 34。`JAVA_HOME`、`ANDROID_HOME` 要指到安裝位置（或在 `android/local.properties` 寫 `sdk.dir=…`）。也可以直接用 Android Studio 開啟 `android/` 資料夾。

1. 手機開啟「設定 › 關於手機」，連點「版本號碼」7 次，再到「開發人員選項」開啟「USB 偵錯」，用傳輸線接上電腦。
2. 建置並安裝：

```bash
cd "台灣大眾運輸交通查詢/android"
./gradlew :app:assembleRelease
adb install -r app/build/outputs/apk/release/app-release.apk
```

不接線的話，把 `app-release.apk` 傳到手機上點開也可以安裝（要允許「安裝未知的應用程式」）。Android 沒有 7 天期限，裝一次就能一直用；之後用 `adb install -r` 覆蓋安裝，收藏、設定與金鑰都會保留。

第一次使用要自己在「設定 › TDX 金鑰」填入金鑰，它不會從 iPhone 帶過來。臺北捷運的進站倒數、列車位置與車廂擁擠度需要北捷 API 帳密，填在「設定 › 臺北捷運金鑰」。收藏也一樣，兩個版本各存各的。

> **自己建置的 APK 不要傳給別人或放上網路。** 如果 `TaiwanTransit/Resources/TRTCAPI.plist` 存在，臺北捷運 API 的帳號密碼會包進 APK，拿到檔案的人可以解出來。要公開的安裝檔只能用下面的發版腳本建置。
>
> 內建的帳密會在手機裡留一份，所以之後用「檢查更新」換成公開版，臺北捷運的資料仍然看得到。

### 正式簽章

沒有設定時，正式版用這臺電腦的 debug 金鑰簽章。更新只能覆蓋同一把金鑰簽的版本，換電腦或遺失金鑰後，使用者必須先移除 App（收藏會一起刪掉）。公開發佈前先建立自己的金鑰（只做一次，在專案根目錄執行，密碼在終端機輸入）：

```bash
tools/android-release/create-keystore.sh
```

它會產生 `android/release.jks` 與 `android/keystore.properties`，兩個檔案都已列在 `.gitignore`，請連同密碼備份到別的地方。第一次從 debug 金鑰換成自己的金鑰時，手機上舊的 App 要先移除。

### 發佈新版本

1. 調高 `app/build.gradle.kts` 的 `versionCode` 與 `versionName`。
2. 執行 `tools/android-release/build.sh`：用正式金鑰簽章、不放臺北捷運帳密，檢查通過後產生 `android/build/dist/TaiwanTransit-android-版本.apk`。
3. 在 GitHub 建立 Release，標籤用 `android-v版本`，附上這個 APK。App 的「設定 › 檢查更新」只認這種標籤，不看草稿與預先發行版。

要上架 Google Play 還得調高 `compileSdk`、`targetSdk`（目前是 34），並拿掉 `TRTCAPI.plist`，改由自己的伺服器代查。

---

## 和 iOS 版共用的資料

路網、車站、時刻表等內建資料只有一份，放在 iOS 專案裡，建置時由 `syncSharedAssets` 複製進 App。更新 iOS 那一份，重新建置，兩個版本就都更新了。所以 `android/` 不能單獨搬走。

- `../TaiwanTransit/Resources/*.json`、`TRTCAPI.plist`（有才會包進去）
- `../Shared/Resources/bus_timetable.txt`
- `../TaiwanTransitTests/Fixtures/`（單元測試的樣本）

Android 自己的資料只有 `app/src/main/assets/taiwan_places.geojson`：底圖上的縣市與行政區名稱（OpenStreetMap）。更新方式：

```bash
python3 -I android/tools/fetch_place_names.py
```

## 程式碼對照

類別與函式名稱盡量和 Swift 版相同，改了 iOS 的 `RouteLanes.swift`，對應的就是 `RouteLanes.kt`。

| iOS | Android（`app/src/main/java/com/louishsueh/taiwantransit/`） |
|---|---|
| `Shared/Models`、`Shared/Providers`、`Shared/Networking`、`Shared/Persistence`、`Shared/Util` | `model/`、`provider/`、`net/`、`persistence/`、`util/` |
| `Shared/UI`、`TaiwanTransit/Components` | `ui/`、`ui/components/`、`ui/map/` |
| `TaiwanTransit/Core`、`TaiwanTransit/App` | `core/`、`RootView.kt`、`MainActivity.kt` |
| `TaiwanTransit/Features/*` | `feature/*` |
| `TaiwanTransitWidget` | `widget/` |
| `TaiwanTransitTests` | `app/src/test`、`app/src/androidTest` |
| `TaiwanTransitUITests` | `uitest/` |

---

## 和 iOS 版不同的地方

| 項目 | iOS | Android |
|---|---|---|
| 底圖 | Apple 地圖 | MapLibre＋OpenFreeMap 向量圖磚，配色照 Apple 地圖調整；衛星影像用國土測繪中心正射影像。沒有店家圖示、里名與建築陰影 |
| 地圖傾斜 | 公車路線、附近站牌、臺鐵地圖可以用兩指上下拖曳傾斜 | 固定從正上方看 |
| 地點搜尋 | Apple 地圖 | Photon（OpenStreetMap），加上內建的捷運、臺鐵、高鐵車站 |
| YouBike 導航路線 | Apple 地圖 | OSRM，連不上時改用 Valhalla（都是 OpenStreetMap 資料），轉彎指示文字由 App 產生 |
| 用其他地圖開啟 | Apple 地圖、Google 地圖 | Google 地圖、手機上其他地圖 App |
| 圖示、字型 | SF Symbols、蘋方 | 自己畫的圖示、手機的系統字型；字寬與行高調成和 iOS 一樣 |
| 分頁列、卡片的毛玻璃 | 有模糊效果 | 顏色接近的不透明底色 |
| 小工具 | 小、中、大＋鎖定畫面 | 小、中、大，可以直接拉成別的大小；拉成一列高就是鎖定畫面那種版面。約每 5 分鐘更新，長按小工具可改收藏群組 |
| 到站提醒 | 本機通知 | 精準鬧鐘。第一次設提醒時會請你允許「鬧鐘和提醒」，不允許的話通知可能晚幾分鐘 |
| YouBike 背景更新 | 由 iOS 決定時間 | WorkManager，約每 30 分鐘；省電模式會延後 |
| 導航語音 | iOS 語音 | 手機的文字轉語音，優先用台灣中文；沒有任何中文語音時不會唸 |
| 背景導航 | 藍色定位指示 | 通知列顯示「YouBike 導航中」，點一下回到導航 |

天氣（Open-Meteo）在 iOS 版已經沒有畫面使用，沒有移植。

### 多出來的外部服務

都免金鑰，App 也不會送出姓名、信箱、套件名稱等資料；查詢時會送出座標或搜尋文字。這些是別人免費提供的公共服務，自己和朋友使用沒有問題，使用人數多了要改成自己架設或付費方案。

| 服務 | 用途 | 規定 |
|---|---|---|
| [OpenFreeMap](https://openfreemap.org/) | 地圖圖磚、字型 | 必須標示來源（地圖左下角的文字不能拿掉）；條款要求使用這項服務的開發者年滿 18 歲 |
| [國土測繪中心圖磚](https://maps.nlsc.gov.tw/) | 衛星影像 | 標示來源 |
| [Photon](https://photon.komoot.io/) | 地點搜尋 | 不可大量查詢 |
| [GitHub](https://docs.github.com/rest/releases) | 「檢查更新」查詢與下載安裝檔（使用者按下時才連線） | 沒有登入時每個網路位址每小時 60 次 |
| [FOSSGIS OSRM](https://routing.openstreetmap.de/)、Valhalla | 步行、單車路線 | 每秒最多 1 次（App 會自動排隊） |

---

## 測試

單元測試（在電腦上跑，不用手機）：

```bash
./gradlew :app:testDebugUnitTest
```

地圖標記、小工具畫面、地圖連線設定，以及臺鐵班次在各種寬度與字級的排版（要接手機或開模擬器）：

```bash
./gradlew :app:connectedDebugAndroidTest
```

端對端操作測試，和 iOS 的 UI 測試相同（要接手機或開模擬器，需要網路）：

```bash
./gradlew :uitest:connectedDebugAndroidTest
```

- UI 測試以 `uiTesting=true` 啟動：收藏、設定與金鑰存在獨立的測試儲存區，不會動到你自己的資料。這個參數只在除錯版有效。
- 測試跑完 App 會留在手機上（`gradle.properties` 裡設定），不會因為移除而刪掉收藏。留下的是除錯版，要換回正式版再安裝一次就好。用了自己的簽章金鑰時，除錯版和手機上的正式版簽章不同、不能互相覆蓋，請改用模擬器跑測試。
- 有一個 UI 測試會暫時把系統的「字型大小」調到最大，結束時還原。
- UI 測試預設不連臺北捷運 API；要看真實列車的測試才用 `metro.liveInTests` 開啟。

## 深層連結

和 iOS 版相同，清單見根目錄的 README。用電腦測試：

```bash
adb shell am start -a android.intent.action.VIEW -d taiwantransit://route/307
```
