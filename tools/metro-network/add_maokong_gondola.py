#!/usr/bin/env python3
"""把貓空纜車加進 metro_network.json 的台北捷運（路線 MK）。

線型與車站位置來自 OpenStreetMap（way 71266575「貓空纜車」與 aerialway=station 節點，© OpenStreetMap contributors，ODbL）。
轉角一、轉角二不載客，不列為車站。纜車站沒有公開站碼，這裡用 MK01–MK04。
動物園站跟文湖線 BR01 同名，App 會當成轉乘站（地圖上兩個點以轉乘連接線相連）。

用法：python3 tools/metro-network/add_maokong_gondola.py
已經有 MK 路線時會整條換掉，可以重複執行。重新從 OSM 產生 metro_network.json 之後要再跑一次。
"""
import json
from pathlib import Path

NETWORK = Path(__file__).resolve().parents[2] / "TaiwanTransit/Resources/metro_network.json"

STATIONS = [
    ("TRTC-MK01", "MK01", "動物園", 24.995957, 121.576288),
    ("TRTC-MK02", "MK02", "動物園南", 24.990157, 121.587495),
    ("TRTC-MK03", "MK03", "指南宮", 24.978931, 121.589683),
    ("TRTC-MK04", "MK04", "貓空", 24.969139, 121.588171),
]

PATH = [[24.995957, 121.576288], [24.995831, 121.576499], [24.994847, 121.578142], [24.993522, 121.580353], [24.992421, 121.582191], [24.99214, 121.58266], [24.991938, 121.582997], [24.991803, 121.583345], [24.991182, 121.584914], [24.990771, 121.585961], [24.990331, 121.58705], [24.990211, 121.587354], [24.990157, 121.587495], [24.990091, 121.587665], [24.989851, 121.588266], [24.989321, 121.589615], [24.988552, 121.591566], [24.98833, 121.59212], [24.988295, 121.592161], [24.988244, 121.592161], [24.987917, 121.592075], [24.986963, 121.591818], [24.984174, 121.591067], [24.980352, 121.590047], [24.980105, 121.589979], [24.97931, 121.589764], [24.978931, 121.589683], [24.978605, 121.589613], [24.978384, 121.589579], [24.976368, 121.589269], [24.973736, 121.58887], [24.971633, 121.588548], [24.969544, 121.588235], [24.969139, 121.588171]]

LINE = {
    "id": "MK",
    "name": "貓空纜車",
    "color": "#77BB44",
    "tdxOperator": "TRTC",
    "branches": [[s[0] for s in STATIONS]],
    "path": [PATH],
}


def main():
    data = json.loads(NETWORK.read_text(encoding="utf-8"))
    system = next(s for s in data["systems"] if s["id"] == "TRTC")
    ids = {s[0] for s in STATIONS}
    system["lines"] = [l for l in system["lines"] if l["id"] != "MK"] + [LINE]
    system["stations"] = [s for s in system["stations"] if s["id"] not in ids] + [
        {"id": i, "code": c, "name": n, "lat": lat, "lon": lon, "tdxOperator": "TRTC"}
        for i, c, n, lat, lon in STATIONS
    ]
    NETWORK.write_text(json.dumps(data, ensure_ascii=False, separators=(",", ":")), encoding="utf-8")
    print("已加入貓空纜車：", "、".join(s[2] for s in STATIONS))


if __name__ == "__main__":
    main()
