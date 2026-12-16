# 國外鐵路資料（日本、中國）

把各國鐵路的路線與車站整理成 App 內建檔，顯示在「大眾運輸地圖」右上角的國家選單裡。

| 檔案 | 用途 |
|---|---|
| `collect-rail-data-prompt.md` | 蒐集一個國家資料的規格（來源、比對標準、輸出格式） |
| `extract_rail_osm.py` | 從 Geofabrik 國家檔（1～3 GB）抽出軌道、車站、路線關係，存成幾十 MB 的 `*.rail.osm.pbf` |
| `build_app_resources.py` | 把 `rail_XX.json` 轉成 App 內建的 `TaiwanTransit/Resources/world_rail_xx.json` |

各國的成果檔、產生程式與報告在 `搭車通鐵路資料_JP_CN/rail_JP/`、`rail_CN/`。`raw/` 是原始下載檔，共約 4.3 GB，不進版本控制。

## 重新產生

需要的套件：`pip install pyproj shapely networkx osmium pyshp matplotlib opencc numpy`（每支程式約 1 分鐘跑完）

1. 下載原始檔，放進各國的 `raw/`：

   | 檔案 | 網址 | 授權 |
   |---|---|---|
   | `rail_JP/raw/N02-25_GML.zip`（15 MB） | <https://nlftp.mlit.go.jp/ksj/gml/data/N02/N02-25/N02-25_GML.zip> | CC BY 4.0 |
   | `rail_JP/raw/japan-YYMMDD.osm.pbf`（2.6 GB，只用來比對） | <https://download.geofabrik.de/asia/japan.html> | ODbL |
   | `rail_CN/raw/china-YYMMDD.osm.pbf`（1.7 GB） | <https://download.geofabrik.de/asia/china.html> | ODbL |
   | `rail_CN/raw/station_name.js`（12306 站名表，只用來核對站名） | <https://kyfw.12306.cn/otn/resources/js/framework/station_name.js> | 未標示，不寫進成果檔 |

2. 抽出鐵路資料，再產生、檢查、轉成 App 檔（以日本為例，中國把 `JP` 換成 `CN`）：

   ```bash
   python3 -I tools/world-rail/extract_rail_osm.py 搭車通鐵路資料_JP_CN/rail_JP/raw/japan-261215.osm.pbf
   cd 搭車通鐵路資料_JP_CN/rail_JP
   python3 -I build_rail_JP.py --mode A --raw raw --out rail_JP.json --plot map_JP.png
   python3 -I validate_rail.py rail_JP.json --report report_JP.md
   cd ../..
   python3 -I tools/world-rail/build_app_resources.py 搭車通鐵路資料_JP_CN/rail_JP/rail_JP.json TaiwanTransit/Resources
   ```

App 只收主檔（`verified`、`partial`）的路線；`rail_XX.unverified.json` 是比對不通過的，不會進 App。
