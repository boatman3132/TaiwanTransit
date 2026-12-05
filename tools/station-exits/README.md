# 車站站體與出口匯入

產生 App 的 `TaiwanTransit/Resources/station_exits.json`：全台捷運、臺鐵、高鐵各站的出口位置與月台方向。
App 放大地圖到車站時，依這份資料顯示出口標籤及座標點位（見 `StationExitLayer`）。

## 執行

```bash
python3 tools/station-exits/build_station_exits.py
```

- `--refresh`：重新下載（平常用 `cache/` 裡上次下載的資料）
- `--no-tdx` / `--no-osm`：不用其中一個來源
- `--trtc-official <CSV 路徑>`：以北捷公布的[臺北捷運車站出入口座標](https://data.gov.tw/dataset/128428)整站換掉北捷出口（Big5 或 UTF-8 都可以），只動北捷、不動其他系統。目前的版本存在 `official/trtc_exits.csv`（2026-12-05 下載）。官方只有一個出口的站編號是 0，App 顯示「出口」。`overrides.json` 有整站 `exits` 的站不動。注意：完整重跑（不加這個參數）會改回 OSM 出口，重跑後要再匯入一次。
- `--tra-snapshot <JSON 路徑>`：以 [TDX 臺鐵 StationExit v3](https://tdx.transportdata.tw/api/basic/v3/Rail/TRA/StationExit) 的原始回應依站碼更新臺鐵出口。

執行完看 `report.md`：各系統有幾站有出口、哪些站沒有、哪些出口要抽查。

## 資料來源

| 用途 | 來源 | 說明 |
|---|---|---|
| 出口位置（主要） | 交通部 TDX「軌道站點出口」 | 捷運各營運單位、臺鐵、高鐵；需要 TDX 金鑰 |
| 出口位置（備援、比對） | OpenStreetMap 出入口 | TDX 沒有的車站才用；臺鐵、高鐵幾乎沒有 |
| 月台方向 | App 內建路線線型 | 車站附近路線的走向；長度依各系統列車長度估計 |
| 人工修正 | `overrides.json` | 重新匯入不會被蓋掉 |

## 地下街出口

`TaiwanTransit/Resources/underground_mall_exits.json` 內建已核對的地下街出入口。每筆保留現場編號 `ref`、WGS84 座標 `lat`、`lon` 與 OpenStreetMap 的 `osmNode`，可依 `https://www.openstreetmap.org/node/{osmNode}` 回查。捷運路線圖、YouBike 地圖和大眾運輸地圖共用這份資料。一般車站出口重新匯入時不會覆蓋地下街點位。

- 台北地下街、中山地下街、東區地下街及西門地下街的座標取自專案的 OpenStreetMap 出入口快照，依地下街名稱或出口代號挑選。本次排除被標記為禁止通行的西門地下街 5 號。
- 中山地下街只收地面一般出口 R1、R2、R4、R5、R7、R9、R10（R10 在爵士廣場兩側各有一個出入口），R3、R6、R8、R11 是限緊急使用的出口，不收；點位取自 OSM 的 `entrance` 節點（2026-12 查詢）。
- 東區地下街出口 1–8 跟忠孝敦化站出口 1–8 是同一批出入口（座標相差幾公尺），地圖上已用車站出口標示，這裡只收 9–17，避免同一個樓梯畫兩次。
- 台北地下街 Y1、Y3–Y6、Y8 取自 OSM 的 `entrance` 節點；Y2 在 OSM 只有地下層的節點，暫不收。
- 站前地下街 Z1 至 Z10 與 K 區地下街 K1 至 K12 分別取自 [OpenStreetMap 站前地下街異動紀錄](https://www.openstreetmap.org/changeset/154723981)及 [K 區出入口異動紀錄](https://www.openstreetmap.org/changeset/154698516)所列地面出入口，逐筆查回目前的節點座標。這些節點使用 `entrance` 標籤，找地下街出口時也要查這類節點。
- 編號對照可查[臺北市市場處的 Y、Z 區編號說明](https://www.gov.taipei/News_Content.aspx?n=EEC70A4186D4C828&s=9B60577413A312AE)、[北捷中山地下街資訊圖](https://web.metro.taipei/c/img/ZhongshanMetroMall.pdf)及[北捷東區地下街平面圖](https://web.metro.taipei/c/img/EastMetroMall.pdf)。[臺北市地下街開放資料](https://data.taipei/dataset/detail?id=0c52a903-769c-4ec8-9f85-d4db81e18990)提供商場座標，[臺北市地下道資訊](https://data.taipei/dataset/detail?id=03e017d7-674d-4665-b874-5a6a020668e4)提供工務局權管地下道的出入口座標。

## TDX 金鑰

到 [TDX](https://tdx.transportdata.tw/register) 申請後，在這個資料夾建立 `tdx.env`（已排除在 git 外）：

```
TDX_CLIENT_ID=你的 Client Id
TDX_CLIENT_SECRET=你的 Client Secret
```

或設定同名的環境變數。沒有金鑰時只用 OpenStreetMap。

## 人工修正（overrides.json）

鍵是「系統|站名」：捷運用路網 ID（`TRTC|西門`、`KRTC|美麗島`），臺鐵 `TRA|臺北`，高鐵 `THSR|台北`。

```json
{
  "TRTC|台北車站": {
    "platforms": [[[25.0461, 121.5162], [25.0465, 121.5185]]],
    "exits": [{"ref": "M1", "lat": 25.0472, "lon": 121.5170}]
  },
  "TRA|某站": {"skip": true}
}
```

- `platforms`：每個月台中心線的兩端 `[[lat, lon], [lat, lon]]`，站體沿這個方向畫
- `exits`：整站的出口換成這些（`ref` 是編號，或臺鐵「前站」這類名稱）
- `exitPatches`：依 `ref` 新增或更新個別出口，並以 `exitSource` 標註資料來源。
- `skip`：不畫這站

## 淡水站官方位置圖試匯

淡水站（R28）使用北捷位置圖的黃色多邊形。沿每段外緣分別畫紅實線（平面或高架）、紅虛線（地下），兩處原圖未畫紅框的通道端只填色。出口 1、2、3 取自北捷公布的出入口座標。其他站繼續使用原本的月台與出口推算方式。

`official/R28.json` 記錄圖檔指紋、人工選定的黃色區域種子、5 個套圖控制點及 2 個額外檢查點。原圖的北箭頭朝左上，以相似轉換在公尺座標中校正平移、方向及比例尺。圖上的出口文字沒有精確定位箭頭，控制點取對應的站體邊緣；App 的出口標記則直接用公布座標。原圖與街廓的局部比例有差異，各轉角均屬套圖估計。

重製淡水站資料（本步驟需要 NumPy 與 OpenCV，平常建置或執行 App 不需要）：

```bash
curl -fL 'https://web.metro.taipei/img/ALL/Route2200/071.jpg?t=1203011437' -o /tmp/R28.jpg
python3 tools/station-exits/import_official_plan.py tools/station-exits/official/R28.json /tmp/R28.jpg --write
python3 tools/station-exits/build_station_exits.py
```

省略 `--write` 可先查看校準誤差及線型。程式擷取種子所在的連通區、忽略內部文字、簡化外緣，再依沿線紅色的連續程度辨識線型。原始圖版本變更時會要求重新核對校準資料。淡水站試驗用的兩個獨立檢查點為中正東路 51 巷口（約 2 公尺）及鼻頭街穿越軌道處（約 8 公尺）；這兩個數值只描述各該位置。

擴充時可共用程式，但每張示意圖需要自己的校準資料。對於有多塊黃色區域、地下街、轉乘或多樓層重疊的圖面，要核對種子、遮蔽和線型，並留地面地標驗證位置。

資料來源：[北捷淡水站位置圖](https://web.metro.taipei/pages2026/WebStation/071/2)、[北捷出入口座標](https://data.taipei/dataset/detail?id=cfa4778c-62c1-497b-b704-756231de348b)、[國土測繪中心臺灣通用電子地圖](https://maps.nlsc.gov.tw/S09SOA/homePage.action)。
