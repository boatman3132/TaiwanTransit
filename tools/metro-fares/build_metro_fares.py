#!/usr/bin/env python3
"""臺北捷運官方票價表 → TaiwanTransit/Resources/metro_fares.json（iOS、Android 共用，讀取見 `MetroFareTable`）。

用法：python3 -I tools/metro-fares/build_metro_fares.py [已下載的.csv]
（沒有給檔案時從網路下載，約 450 KB；可以重複執行，不需要額外套件）

資料來源：政府資料開放平臺「臺北捷運系統票價」（data.gov.tw 128418，臺北大眾捷運股份有限公司，
政府資料開放授權條款－第 1 版）。包含臺北捷運五條路線與環狀線的任兩站；
沒有機場捷運、淡海與安坑輕軌、三鶯線、貓空纜車。票價調整或有新車站通車時重新執行。

格式：兩站之間的票價來回相同，所以只存一半。`rows[i][j]`（j < i）是 `stations[i]` 與 `stations[j]` 之間的價位，
一個數字代表 `full`（全票）與 `concession`（優惠票）的第幾項。
"""
import csv
import io
import json
import re
import sys
import urllib.request
from pathlib import Path

RESOURCES = Path(__file__).resolve().parents[2] / "TaiwanTransit/Resources"
DATASET = 128418
LINES = {"BR", "R", "G", "O", "BL", "Y"}
FULL = "全票票價[金額]"
CONCESSION = "敬老卡愛心卡愛心陪伴卡及臺北市與新北市兒童優惠票價[金額]"


def fetch(url):
    request = urllib.request.Request(url, headers={"User-Agent": "generic-client/1.0"})
    with urllib.request.urlopen(request, timeout=60) as response:
        return response.read()


def latest():
    """最新一版票價表的生效日期與下載網址。說明寫成「臺北捷運系統票價資料(1150929)」，括號裡是民國年月日"""
    listing = json.loads(fetch(f"https://data.gov.tw/api/v2/rest/dataset/{DATASET}"))["result"]["distribution"]
    versions = []
    for item in listing:
        found = re.search(r"\((\d{3})(\d\d)(\d\d)\)", item["resourceDescription"])
        if item["resourceFormat"].upper() == "CSV" and found:
            year, month, day = map(int, found.groups())
            versions.append((f"{year + 1911}-{month:02}-{day:02}", item["resourceDownloadUrl"]))
    return max(versions)


def main():
    effective, url = latest()
    data = Path(sys.argv[1]).read_bytes() if len(sys.argv) > 1 else fetch(url)
    fares = {}
    stations = []
    for row in csv.DictReader(io.StringIO(data.decode("cp950"))):
        a, b, price = row["起站"].strip(), row["訖站"].strip(), (int(row[FULL]), int(row[CONCESSION]))
        if a not in stations:
            stations.append(a)
        # 轉乘站每條路線各有一列，票價必須相同；來回也必須相同
        if fares.setdefault(frozenset((a, b)), price) != price:
            sys.exit(f"{a}－{b} 有兩種票價：{fares[frozenset((a, b))]}、{price}")

    levels = sorted(set(fares.values()))
    if len(levels) > 10 or len({full for full, _ in levels}) != len(levels):
        sys.exit(f"價位的格式變了：{levels}")
    missing = [f"{a}－{b}" for i, a in enumerate(stations) for b in stations[:i] if frozenset((a, b)) not in fares]
    if missing:
        sys.exit(f"缺少 {len(missing)} 組票價：{missing[:5]}")

    network = json.loads((RESOURCES / "metro_network.json").read_text(encoding="utf-8"))
    system = next(s for s in network["systems"] if s["id"] == "TRTC")
    names = {s["id"]: s["name"] for s in system["stations"]}
    ours = {names[i] for line in system["lines"] if line["id"] in LINES for branch in line["branches"] for i in branch}
    if ours != set(stations):
        sys.exit(f"站名與內建路網不同：只在票價表 {set(stations) - ours}，只在路網 {ours - set(stations)}")

    result = {
        "source": "臺北大眾捷運股份有限公司「臺北捷運系統票價」（政府資料開放授權條款－第 1 版）",
        "effective": effective,
        "full": [full for full, _ in levels],
        "concession": [concession for _, concession in levels],
        "stations": stations,
        "rows": ["".join(str(levels.index(fares[frozenset((a, b))])) for b in stations[:i]) for i, a in enumerate(stations)],
    }
    path = RESOURCES / "metro_fares.json"
    path.write_text(json.dumps(result, ensure_ascii=False, separators=(",", ":")) + "\n", encoding="utf-8")
    print(f"{path.name}：{effective} 版，{len(stations)} 站、{len(fares) - len(stations)} 組，"
          f"全票 {levels[0][0]}–{levels[-1][0]} 元，{path.stat().st_size:,} bytes")


if __name__ == "__main__":
    main()
