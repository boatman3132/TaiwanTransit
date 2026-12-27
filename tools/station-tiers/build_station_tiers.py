#!/usr/bin/env python3
"""地圖縮小時「留下哪些車站」用的資料（規則見 `StationTier`）。

1. 臺鐵車站等級 → 寫進 tra_network.json 每一站的 `grade`（0 特等、1 一等、2 二等、3 三等、4 簡易、5 招呼）
2. 捷運各站進出站人數 → metro_ridership.json（站 ID → 每日進出站人次；轉乘站是各路線的總和）

用法：python3 -I tools/station-tiers/build_station_tiers.py（需要網路，可以重複執行；不需要額外套件）

資料來源：
- 臺鐵等級：維基百科「臺灣鐵路車站等級」（依臺鐵組織通則與 TDX StationClass 整理）
- 臺北捷運（文湖、淡水信義、松山新店、中和新蘆、板南線）：114 年臺北市交通統計年報，經維基百科「臺北捷運車站列表」
- 桃園機捷、臺中捷運、高雄捷運紅橘線：桃園、臺中、高雄市政府開放資料（data.gov.tw 164957、175718、159640、159641）
- 環狀線、高雄輕軌、淡海／安坑輕軌、三鶯線、貓空纜車：沒有每月公布各站數字，見下面 ESTIMATED 的說明
"""
import csv
import io
import json
import re
import urllib.parse
import urllib.request
from pathlib import Path

RESOURCES = Path(__file__).resolve().parents[2] / "TaiwanTransit/Resources"

# 環狀線：新北市捷運工程局「新北環狀線運量及轉乘運量分析」表二、表三（2020 年 2–5 月平均，出站＋進站）。
# 大坪林、景安、頭前庄跟新店線、新蘆線同一個付費區，已經算在臺北捷運的數字裡。
YELLOW_LINE = {
    "Y08": 755 + 758, "Y09": 2157 + 2034, "Y10": 2995 + 2691, "Y12": 4015 + 3880, "Y13": 1424 + 1402,
    "Y14": 1967 + 1978, "Y15": 2120 + 2068, "Y16": 7116 + 7086, "Y17": 2608 + 2492, "Y19": 3160 + 2783, "Y20": 3063 + 3074,
}
# 高雄輕軌：高捷只公布全線運量與前五名、最後一名。愛河之心每日搭乘 3,067 人次（2024）、經貿園區 187 人次（2025）是公布的數字；
# 第二到五名依名次內插，其他站用剩下的平均。只影響同一路網裡的排序。
LIGHT_RAIL_TOP = {"C24": 6134, "C5": 5700, "C3": 5300, "C14": 4900, "C12": 4500, "C6": 374}
LIGHT_RAIL_OTHER = 1400
# 整條路線只有總運量的：2025 年總運量 × 2（進＋出）÷ 365 ÷ 站數（淡海 603 萬、安坑 203 萬）。三鶯線 2026 年 7 月才通車、貓空纜車沒有資料，給低估值
LINE_AVERAGE = {"V": 3000, "K": 1240, "LB": 1200, "MK": 500}


def fetch(url, encoding="utf-8"):
    request = urllib.request.Request(url, headers={"User-Agent": "generic-client/1.0"})
    with urllib.request.urlopen(request, timeout=60) as response:
        return response.read().decode(encoding, errors="replace")


def wikitext(page):
    query = urllib.parse.urlencode({"action": "parse", "page": page, "prop": "wikitext", "redirects": 1, "format": "json"})
    return json.loads(fetch("https://zh.wikipedia.org/w/api.php?" + query))["parse"]["wikitext"]["*"]


def resources(dataset):
    result = json.loads(fetch(f"https://data.gov.tw/api/v2/rest/dataset/{dataset}"))["result"]
    return result["distribution"]


def normalize(name):
    name = re.sub(r"（.*?）|\(.*?\)", "", name).replace("-{", "").replace("}-", "").strip()
    return name.replace("台", "臺")


def tra_grades():
    text = wikitext("臺灣鐵路車站等級")
    text = text[text.index("現行站級列表"):]
    grades = {}
    for grade, title in enumerate(["特等站", "一等站", "二等站", "三等站", "簡易站", "招呼站"]):
        section = re.search(rf"===\s*{title}\s*===(.*?)\n===[^=]", text, re.S).group(1)
        for line in section.splitlines():
            if not line.startswith("*") or "：" not in line:
                continue
            for label in re.findall(r"\[\[(?:[^\]|]*\|)?([^\]]*)\]\]", line.split("：", 1)[1]):
                grades.setdefault(normalize(label), grade)
    return grades


def taipei_metro():
    """站碼 → 2025 年每日進出站人次。轉乘站各路線分開統計時有好幾列；共用一列的站碼算同一個數字，只留第一個站碼，其他是 0"""
    text = wikitext("臺北捷運車站列表")
    result = {}
    for row in text.split("\n|-"):
        codes = re.findall(r"車站編號\|(?:big=yes\|)?([A-Z]+\d+A?)", row)
        numbers = re.findall(r"\|\s*([\d,]{6,})\s*(?=\n|$|<)", row)
        if codes and len(numbers) >= 2:
            for code in codes:
                result[code] = 0
            result[codes[0]] = round(sum(int(n.replace(",", "")) for n in numbers[:2]) / 365)
    return result


def taoyuan_metro():
    latest = max(resources(164957), key=lambda r: r["resourceDescription"])
    rows = csv.reader(io.StringIO(fetch(latest["resourceDownloadUrl"], "big5")))
    return {row[2].split()[0]: int(row[3]) for row in rows if len(row) >= 4 and row[3].strip().isdigit()}


def taichung_metro():
    """站名 → 每日進出站人次（最新一個月；少了進站或出站其中一個時用另一個的兩倍）"""
    latest = max(resources(175718), key=lambda r: r["resourceDescription"])
    values = {}
    for item in json.loads(fetch(latest["resourceDownloadUrl"])):
        kind = re.search(r"([入出])站人數", item["項目"])
        if kind and item["數值"].isdigit():
            values.setdefault(normalize(item["欄位名稱"]).removesuffix("站"), {})[kind.group(1)] = int(item["數值"])
    return {name: round(sum(v.values()) / len(v) * 2 / 30) for name, v in values.items()}


def kaohsiung_metro():
    """站碼 → 最近一年每日進出站人次"""
    result = {}
    for dataset in (159640, 159641):
        url = next(r["resourceDownloadUrl"] for r in resources(dataset) if r["resourceFormat"] == "JSON")
        rows = [r for r in json.loads(fetch(url))["data"] if re.match(r"\d{4}年$", r["年份"])]
        latest = max(rows, key=lambda r: r["年份"])
        print("高雄", dataset, latest["年份"])
        for key, value in latest.items():
            for code in re.findall(r"(?:^|\s)(R\d+A?|O\d+|RK1|OT1)", key):
                if str(value).isdigit():
                    result[code] = result.get(code, 0) + round(int(value) / 365)
    return result


def main():
    path = RESOURCES / "tra_network.json"
    network = json.loads(path.read_text())
    grades = tra_grades()
    for station in network["stations"]:
        station["grade"] = grades[normalize(station["name"])]
    path.write_text(json.dumps(network, ensure_ascii=False, separators=(",", ":")))
    for g, label in enumerate(["特等", "一等", "二等"]):
        print(label, [s["name"] for s in network["stations"] if s["grade"] == g])

    taipei, taoyuan, taichung, kaohsiung = taipei_metro(), taoyuan_metro(), taichung_metro(), kaohsiung_metro()
    daily = {}
    for system in json.loads((RESOURCES / "metro_network.json").read_text())["systems"]:
        totals = {}
        for station in system["stations"]:
            code, prefix = station["code"], re.match(r"[A-Z]*", station["code"]).group()
            if system["id"] == "TRTC":
                value = taipei.get(code, YELLOW_LINE.get(code, LINE_AVERAGE.get(prefix)))
            elif system["id"] == "TYMC":
                value = taoyuan.get(code)
            elif system["id"] == "TMRT":
                value = taichung.get(normalize(station["name"]).removesuffix("站"))
            else:
                value = kaohsiung.get(code) or (LIGHT_RAIL_TOP.get(code, LIGHT_RAIL_OTHER) if prefix == "C" else None)
            totals[station["name"]] = totals.get(station["name"], 0) + (value or 0)
        print(system["id"], "沒有人數的車站：", [name for name, value in totals.items() if not value])
        # 同名車站（轉乘站）各路線的人數加總，每個站 ID 都記總數
        for station in system["stations"]:
            daily[station["id"]] = totals[station["name"]]
    (RESOURCES / "metro_ridership.json").write_text(json.dumps({
        "source": "臺北市交通統計年報（2025）、桃園市／臺中市／高雄市政府開放資料、新北市政府捷運工程局；輕軌為估計值",
        "daily": daily,
    }, ensure_ascii=False, separators=(",", ":")))


if __name__ == "__main__":
    main()
