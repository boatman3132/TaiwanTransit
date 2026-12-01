# 公車進出站資料收集程式

這支程式在 Synology NAS（或任何能跑 Docker 的機器）上長期收集雙北公車的資料，之後拿來分析：

- **每台公車的進站、離站時間**：算出每段路的實際行駛時間和停站時間。
- **官方預估到站時間**：和實際到站時間比較，量測官方預估差多少。
- **可能影響車速的外部條件**：
  - 天氣：溫度、降雨、風速、陣風、能見度
  - 臺北市各路段的車速、車流量
  - 停班停課
  - 國定假日、補班日

資料來源：

| 資料 | 來源 | 需要金鑰 |
|---|---|---|
| 公車進出站、官方預估、路線站牌 | 臺北市資料大平臺的公車動態公開檔 | 不用 |
| 臺北市道路各路段車速 | 臺北市交控中心的車輛偵測器（VD）公開檔 | 不用 |
| 天氣（雙北 18 個點） | Open-Meteo | 不用 |
| 停班停課 | 行政院人事行政總處 | 不用 |
| 國定假日、補班日 | 政府資料開放平臺「政府行政機關辦公日曆表」 | 不用 |
| 氣象站、雨量站實測、天氣特報（選用） | 中央氣象署開放資料 | 要，免費註冊 |

- 都不經過 TDX，不會用到 TDX 的流量。
- 程式只往外連，不需要開任何連接埠。
- 只用到 Python 標準函式庫，不需要安裝套件。

## 在 Synology NAS 上安裝（DSM 7.2 以上）

1. **安裝 Container Manager**：到「套件中心」安裝。
   - 找不到這個套件，表示這台 NAS 的型號不支援。
2. **上傳檔案**：打開 File Station，在 `docker` 共用資料夾裡建一個 `bus-collector` 資料夾，上傳這五個檔案：
   - `Dockerfile`
   - `docker-compose.yml`
   - `collector.py`
   - `conditions.py`
   - `.dockerignore`：檔名開頭是點，在 Mac 上預設看不到，按 Cmd+Shift+. 就會顯示。
     - 它的作用是讓之後重新建置時，不會把收集到的幾 GB 資料一起送進建置流程。
3. **建立專案**：打開 Container Manager →「專案」→「新增」：
   - 專案名稱：`bus-collector`
   - 路徑：選剛剛建的 `docker/bus-collector`
   - 來源：「使用現有的 docker-compose.yml」
   - 一路按「下一步」，最後勾選「完成後啟動專案」。第一次會先下載 Python 映像檔，再建置，需要幾分鐘。
4. **確認有在跑**：
   - 「容器」頁裡 `bus-collector` 的狀態應該是「執行中」，約兩分鐘後會顯示健康狀態。
   - 點進去看「日誌」，應該有一行「開始收集…」。
   - 之後每小時會印一行收了多少筆。

資料會出現在 `docker/bus-collector/data/`。

### 查看收了多少

在 Container Manager 的「容器」頁，選 `bus-collector` →「動作」→「開啟終端機」，輸入：

```
python collector.py stats
```

如果有開 SSH，也可以直接執行：

```bash
sudo docker exec bus-collector python collector.py stats
```

### 修改設定或更新程式

- **設定**：編輯 `docker-compose.yml` 裡的 `environment`（說明見下表）。
- **程式**：用新的 `collector.py`、`conditions.py` 覆蓋舊檔。

改完後到「專案」→ `bus-collector` →「動作」，先「停止」，再「建置」，然後「啟動」。

| 設定 | 預設 | 說明 |
|---|---|---|
| `CITIES` | `taipei,newtaipei` | 要收哪些城市 |
| `EVENT_INTERVAL` | `5` | 進出站多久抓一次（秒）。公開檔每 5 秒更新；實測約 1 成的狀態變化相隔不到 10 秒，抓太慢會漏掉 |
| `ETA_INTERVAL` | `60` | 官方預估多久抓一次（秒） |
| `ETA_TOLERANCE` | `30` | 官方預估和倒數推算相差超過幾秒才記下來（見下方說明） |
| `ETA_KEYFRAME` | `3600` | 多久把每一站的官方預估完整記一次（秒） |
| `POSITION_INTERVAL` | `0` | 公車位置多久抓一次（秒），0 表示不收。開了資料量會大很多 |
| `FLUSH_INTERVAL` | `300` | 多久寫一次硬碟（秒）。寫得越少，硬碟越能休息；斷電時最多遺失這段時間的資料 |
| `WEATHER_INTERVAL` | `900` | 天氣多久抓一次（秒）。Open-Meteo 每 15 分鐘更新 |
| `TRAFFIC_INTERVAL` | `60` | 臺北市道路車速多久抓一次（秒）。約每分鐘更新 |
| `CLOSURE_INTERVAL` | `1800` | 停班停課多久查一次（秒） |
| `CALENDAR_INTERVAL` | `86400` | 辦公日曆多久查一次（秒） |
| `CWA_API_KEY` | 空白 | 中央氣象署的 API 授權碼，寫在 `.env` 檔裡（見下方）；空白表示不收 |
| `CWA_INTERVAL` | `600` | 中央氣象署資料多久抓一次（秒）。觀測資料每 10 分鐘更新 |

外部條件的設定填 `0` 就不收。

### 開啟中央氣象署實測資料（建議）

Open-Meteo 是天氣模式算出來的格點資料，解析度約 10 公里：

- 雙北 18 個點實際只落在 11 個格子裡。
- 局部的午後雷陣雨可能抓不到。

中央氣象署的雨量站是真的量到的雨量，雙北有上百個站，每 10 分鐘更新。開啟方式：

1. 到[中央氣象署開放資料平臺](https://opendata.cwa.gov.tw)免費註冊會員，登入後取得「API 授權碼」。
2. 在 `docker-compose.yml` 同一個資料夾建一個 `.env` 檔，內容只有一行：`CWA_API_KEY=你的授權碼`。
   - 授權碼放在 `.env`，不寫進 `docker-compose.yml`：之後更新 `docker-compose.yml` 時不會被蓋掉，也不會被提交到 git。
3. 照上面的方式重新建置、啟動。

開啟後會收三種資料，都只留臺北市、新北市、基隆市、桃園市：
- 氣象站：溫度、風速、濕度、天氣現象
- 雨量站：10 分鐘、1 小時雨量
- 各縣市天氣特報：豪雨、颱風等

## 資料格式

全部是 gzip 壓縮的 CSV 或 JSON Lines（一行一筆 JSON），依台灣日期分檔。

- **讀取方式**：`zcat`、Python 的 `gzip` 和 pandas 的 `read_csv` 都能直接讀。
- **檔案結構**：程式每次寫硬碟都會在檔尾接上一段新的 gzip，這是 gzip 標準允許的寫法。

```
data/
  events/2026-12-01/taipei.csv.gz       進站、離站紀錄
  eta/2026-12-01/taipei.csv.gz          官方預估到站
  positions/2026-12-01/taipei.csv.gz    公車位置（有開 POSITION_INTERVAL 才有）
  traffic/2026-12-01/taipei-vd.csv.gz  臺北市各路段車速
  weather/open-meteo/2026-12-01.csv.gz  天氣
  weather/cwa-O-A0002-001/2026-12-01.jsonl.gz  中央氣象署雨量站（有設定 CWA_API_KEY 才有；另有 O-A0001-001 氣象站、W-C0033-001 天氣特報）
  closures/2026-12-01.jsonl.gz          停班停課（內容有變才記）
  static/taipei-GetStop/2026-12-01.gz   路線、站牌、路線軌跡的原始檔：每天檢查，內容有變才存新版本，檔名是生效日期
  static/taipei-vd-sections/2026-12-01.csv.gz  車速路段的名稱和起訖座標（有變才存）
  static/calendar/115年…辦公日曆表_2026-12-01.csv  今年和明年的辦公日曆（有變才存）
  meta/fetches/2026-12-01.csv.gz        每次下載的結果
  meta/heartbeat.json                   健康檢查用
```

### events：進站、離站

每台車只在「路線、去返程、站牌、是否在站上」任一項改變時記一筆。

| 欄位 | 說明 |
|---|---|
| `data_time` | 車機回報這個狀態的時間（台灣時間） |
| `fetched_at` | 程式抓到這筆資料的時間 |
| `bus_id` | 車牌 |
| `route_id`、`go_back` | 路線代碼與去返程（0 去程、1 返程） |
| `stop_id` | 站牌代碼 |
| `on_stop` | 1：在站上（進站）；0：已離站 |
| `duty_status`、`bus_status`、`car_type`、`provider_id` | 原始欄位，照抄 |

分析時要注意：

- **算行駛時間**：同一台車相鄰兩站的進站時間相減，就是那一段路的行駛時間。
  - 站序可以從 `static/` 裡的 `GetStop` 查到：用當天或之前最新的那一版。
- **重複紀錄**：程式重新啟動後，第一次會把每台車的目前狀態再記一次。
  - 用 `bus_id` 加 `stop_id`、`on_stop`、`data_time` 去除重複即可。
- **可能漏站**：公開檔只有每台車的「最新一筆」狀態。如果一台車在兩次抓取之間連過兩站，前一站就看不到。
  - 遇到這種情況，把漏掉的站之間的時間依距離分攤。

### eta：官方預估到站

官方預估每分鐘有幾萬筆，而且大部分只是照時間倒數。為了省空間，只在以下情況記一筆：

- 每小時一次的完整紀錄（`keyframe` 是 1）
- 預估和「上一筆照時間倒數」相差超過 `ETA_TOLERANCE` 秒
- 狀態代碼改變（負數，例如尚未發車、末班已過）

| 欄位 | 說明 |
|---|---|
| `fetched_at` | 程式抓到的時間 |
| `update_time` | 公開檔的更新時間 |
| `route_id`、`go_back`、`stop_id` | 路線、去返程、站牌 |
| `estimate` | 預估幾秒後到站；負數是狀態代碼 |
| `keyframe` | 1 表示這是每小時一次的完整紀錄 |

**還原任一時間的官方預估：** 找同一個路線、去返程、站牌在那之前最後一筆紀錄。

- 正數：用 `estimate` 減掉經過的秒數，誤差在 `ETA_TOLERANCE` 以內。
- 負數：那段時間一直維持同一個狀態代碼。
- 還原前先查 `meta/fetches` 確認那段時間有沒有缺資料。

### traffic：臺北市道路車速

臺北市交控中心車輛偵測器的路段資料，約 600 個路段，每分鐘更新。

| 欄位 | 說明 |
|---|---|
| `exchange_time` | 資料時間 |
| `section_id` | 路段代碼；名稱和起訖座標在 `static/taipei-vd-sections/` |
| `avg_speed` | 平均車速（km/h） |
| `avg_occupancy` | 平均佔有率（%）：越高越塞 |
| `total_volume` | 車流量 |
| `moe_level` | 壅塞等級 |

分析時把公車路線經過的路段對上去，就能知道當時那條路塞不塞。新北市目前沒有找到不用金鑰的路況來源。

### weather/open-meteo：天氣

雙北 18 個點，每 15 分鐘一筆。

| 欄位 | 說明 |
|---|---|
| `time` | 資料時間 |
| `point`、`lat`、`lon` | 地點 |
| `temperature_2m`、`apparent_temperature` | 氣溫、體感溫度（°C） |
| `relative_humidity_2m` | 相對濕度（%） |
| `precipitation`、`rain`、`showers` | 過去 15 分鐘的降水、降雨、陣雨（mm） |
| `weather_code` | WMO 天氣代碼（例如 61～65 雨、80～82 陣雨、95 雷雨） |
| `cloud_cover` | 雲量（%） |
| `wind_speed_10m`、`wind_gusts_10m`、`wind_direction_10m` | 風速、陣風（km/h）、風向（度） |
| `visibility` | 能見度（m） |

### closures：停班停課

只在公告內容改變時記一筆：抓到的時間、公告的更新時間、各縣市停班停課的文字。

### static/calendar：辦公日曆

人事行政總處的「政府行政機關辦公日曆表」：每天一列，記錄是否放假（`2` 是放假、`0` 是上班）和備註（例如國定假日名稱、補班日）。

### meta/fetches：下載紀錄

每次下載記一筆：時間、城市、檔名、是否成功、總筆數、實際記下的筆數、資料的更新時間、花了幾秒、錯誤訊息。

- 外部條件的城市欄是 `area`。
- 可以拿來找出 NAS 斷網或停電的時段。

## 分析時的注意事項

- **在 Mac 上直接讀 NAS 的檔案**：透過 SMB 讀「今天還在追加」的檔案時，Mac 可能沿用舊快取。
  - 新寫入的第一段會讀成全是 0，看起來像 gzip 壞掉，但 NAS 上的檔案其實是好的。
  - 讀檔時要關掉快取（`fcntl.F_NOCACHE`），或先把檔案複製到本機。`check_collector.py` 的 `read_fresh` 就是這樣讀的。
- **路線代碼不一樣**：
  - `events` 的 `route_id` 是路線的「路線版本代碼」（GetRoute 的 `pathAttributeId`）。
  - `eta` 的 `route_id` 是路線代碼（GetRoute 的 `Id`）。
  - 要對在一起，用 `stop_id` 查 GetStop：可以得到路線代碼（`routeId`）、去返程、站序和站名。
- **中央氣象署的缺值**：某個觀測項目是 `-99` 時，表示那個站沒有這項資料，不是真的 -99。
- **看一下資料**：`python3 peek_samples.py <data 資料夾> [日期]` 會挑一台公車的進出站紀錄、官方預估誤差、道路車速、天氣、停班停課和假日出來看。

## 資料量

2026-12-01 中午在電腦上實測幾分鐘後換算，只是粗估：尖峰時段會多一些，深夜少很多。

| 資料 | 每天大約 | 兩個月大約 |
|---|---|---|
| 進出站（events） | 300 萬筆，30～40 MB | 2 GB |
| 官方預估（eta） | 2,000 萬筆，約 120 MB | 7 GB |
| 靜態檔（static） | 第一天約 10 MB，之後有變才存 | 不到 1 GB |
| 道路車速（traffic） | 約 90 萬筆，10 MB 左右 | 不到 1 GB |
| 天氣、停班停課、日曆 | 不到 1 MB | 很少 |
| 中央氣象署（有設定才收） | 數 MB | 不到 1 GB |
| 公車位置（positions，預設不收） | 約 150 MB | 9 GB |

- **官方預估佔最多空間**：嫌太大，可以把 `ETA_TOLERANCE` 調成 60，或把 `ETA_INTERVAL` 調成 120。
- **下載流量**：預設設定每天約 1.2 GB（每 5 秒抓兩個城市的進出站檔約 0.7 GB、每分鐘抓官方預估約 0.5 GB），一個月約 36 GB；道路車速每天再多約 45 MB。

## 在電腦上先試跑

```bash
DATA_DIR=./data python3 collector.py
```

按 Ctrl+C 停止，程式會先把資料寫進磁碟再結束。
