#!/usr/bin/env python3
"""產生底圖用的台灣縣市、鄉鎮市區名稱與位置（OpenStreetMap 資料，經 Overpass API）。

    python3 -I android/tools/fetch_place_names.py            # 下載並產生
    python3 -I android/tools/fetch_place_names.py raw.json   # 用已經下載好的回應產生

輸出 `android/app/src/main/assets/taiwan_places.geojson`。
OpenFreeMap 的向量圖磚要放大到第 13 級才有都會區的行政區名，縮小時看不到，所以另外內建一份。
伺服器是公共服務；行政區很少變動，不需要經常執行。
"""
import json
import math
import os
import sys
import urllib.parse
import urllib.request

API = "https://overpass-api.de/api/interpreter"
OUTPUT = os.path.join(os.path.dirname(os.path.abspath(__file__)), "../app/src/main/assets/taiwan_places.geojson")
QUERY = """[out:json][timeout:90];
area["ISO3166-1"="TW"]["admin_level"="2"]->.tw;
(
  relation(area.tw)["boundary"="administrative"]["admin_level"~"^[678]$"]["name"~"[區鄉鎮市]$"];
);
out tags center;
node(area.tw)["place"]["name"~"[區鄉鎮市]$"];
out body;"""
# 直轄市與省轄市：行政區代碼的前五碼
CITIES = {"63000": "臺北市", "65000": "新北市", "68000": "桃園市", "66000": "臺中市", "67000": "臺南市", "64000": "高雄市",
          "10017": "基隆市", "10018": "新竹市", "10020": "嘉義市"}


def download():
    req = urllib.request.Request(API, data=urllib.parse.urlencode({"data": QUERY}).encode(), headers={"User-Agent": "place-name-import/1.0"})
    with urllib.request.urlopen(req, timeout=120) as r:
        return json.load(r)


def distance(a, b):
    return math.hypot((a[0] - b[0]) * 111.2, (a[1] - b[1]) * 100.7)


def main():
    if len(sys.argv) > 1:
        with open(sys.argv[1]) as f:
            data = json.load(f)
    else:
        data = download()
    relations = [e for e in data["elements"] if e["type"] == "relation"]
    nodes = [e for e in data["elements"] if e["type"] == "node" and e["tags"]["place"] in ("town", "suburb", "city", "county") and "population" in e["tags"]]

    districts = []
    used = set()
    for rel in relations:
        name, center = rel["tags"]["name"], (rel["center"]["lat"], rel["center"]["lon"])
        # 地名點在市區，比行政區的幾何中心（常在山上）適合放名稱；同名的行政區取最近的
        same = [n for n in nodes if n["tags"]["name"] == name and n["tags"]["place"] != "city" and n["id"] not in used]
        node = min(same, key=lambda n: distance(center, (n["lat"], n["lon"])), default=None)
        if node:
            used.add(node["id"])
        point = (node["lat"], node["lon"]) if node else center
        districts.append((name, point, int(node["tags"]["population"]) if node else 0, rel["tags"].get("nat_ref", "")[:5]))
    for n in nodes:   # 沒有邊界資料的鄉鎮（蘭嶼）
        if n["id"] not in used and n["tags"]["place"] != "city":
            districts.append((n["tags"]["name"], (n["lat"], n["lon"]), int(n["tags"]["population"]), ""))

    places = []
    for code, name in CITIES.items():
        # 縣市名放在人口重心
        parts = [d for d in districts if d[3] == code]
        total = sum(d[2] for d in parts)
        places.append((name, tuple(sum(d[1][i] * d[2] for d in parts) / total for i in (0, 1)), total, "city"))
    places += [(name, point, population, "district") for name, point, population, _ in districts]
    places.sort(key=lambda p: (p[3] != "city", -p[2]))

    features = [{"type": "Feature", "properties": {"n": n, "k": k, "r": i}, "geometry": {"type": "Point", "coordinates": [round(p[1], 4), round(p[0], 4)]}}
                for i, (n, p, _, k) in enumerate(places)]
    with open(OUTPUT, "w", encoding="utf-8") as f:
        json.dump({"type": "FeatureCollection", "features": features}, f, ensure_ascii=False, separators=(",", ":"))
    print(f"{len(places)} 個地名，{os.path.getsize(OUTPUT) / 1000:.0f} KB")


main()
