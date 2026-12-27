#!/usr/bin/env python3
"""把 rail_XX.json（規格見 collect-rail-data-prompt.md）轉成 App 內建的精簡檔 world_rail_XX.json。

    python3 -I tools/world-rail/build_app_resources.py 搭車通鐵路資料_JP_CN/rail_JP/rail_JP.json TaiwanTransit/Resources

只收主檔（verified、partial）的路線。線型用 Google 編碼折線（小數 5 位）存成字串，App 開啟時讀得比較快；
車站對齊到所屬路線上（高鐵優先），序列改用車站在陣列中的位置。不需要額外套件。
"""
import json
import math
import os
import sys


def encode(points):
    """Google encoded polyline（1e-5 度）"""
    out, pa, pb = [], 0, 0
    for la, lo in points:
        a, b = round(la * 1e5), round(lo * 1e5)
        for d in (a - pa, b - pb):
            v = ~(d << 1) if d < 0 else d << 1
            while v >= 0x20:
                out.append(chr((0x20 | (v & 0x1F)) + 63))
                v >>= 5
            out.append(chr(v + 63))
        pa, pb = a, b
    return "".join(out)


def snap(lat, lon, segments):
    """對齊到最近的線段，回傳 (公尺, 緯度, 經度)"""
    ky, kx = 110_540.0, 111_320.0 * math.cos(math.radians(lat))
    best = (math.inf, lat, lon)
    for seg in segments:
        for (a1, o1), (a2, o2) in zip(seg, seg[1:]):
            ax, ay = (o1 - lon) * kx, (a1 - lat) * ky
            dx, dy = (o2 - o1) * kx, (a2 - a1) * ky
            n = dx * dx + dy * dy
            t = 0 if n == 0 else max(0, min(1, -(ax * dx + ay * dy) / n))
            x, y = ax + t * dx, ay + t * dy
            d = math.hypot(x, y)
            if d < best[0]:
                best = (d, lat + y / ky, lon + x / kx)
    return best


def main(src, out_dir):
    doc = json.load(open(src, encoding="utf-8"))
    rank = {"highspeed": 0, "upgraded": 1, "conventional": 2}
    lines = sorted((l for l in doc["lines"] if l["confidence"] in ("verified", "partial") and l["path"]),
                   key=lambda l: rank[l["kind"]])
    used = {s for l in lines for q in l["stationSequences"] for s in q}
    stations = [s for s in doc["stations"] if s["id"] in used and s["lat"] is not None]
    index = {s["id"]: i for i, s in enumerate(stations)}
    out_stations, far = [], []
    for s in stations:
        mine = [l for l in lines if any(s["id"] in q for q in l["stationSequences"])]
        d, la, lo = snap(s["lat"], s["lon"], mine[0]["path"])
        if d > 300:
            far.append(f"{s['name']} {d:.0f} m")
            la, lo = s["lat"], s["lon"]
        rec = dict(id=s["id"], name=s["name"], lat=round(la, 5), lon=round(lo, 5))
        if s["nameLocal"] != s["name"]:
            rec["local"] = s["nameLocal"]
        if s["nameEn"]:
            rec["en"] = s["nameEn"]
        if s["major"]:
            rec["major"] = True
        out_stations.append(rec)
    out_lines = []
    for l in lines:
        rec = dict(id=l["id"], name=l["name"], kind=l["kind"], color=l["color"],
                   km=l["geometryLengthKm"], path=[encode(s) for s in l["path"]],
                   stations=[[index[x] for x in q if x in index] for q in l["stationSequences"]])
        for k, v in (("local", l["nameLocal"]), ("en", l["nameEn"]), ("operator", l["operator"]),
                     ("opened", l["openedYear"]), ("maxSpeed", l["maxSpeedKmh"])):
            if v and not (k == "local" and v == l["name"]):
                rec[k] = v
        out_lines.append(rec)
    res = dict(country=doc["country"], name=doc["countryName"], source=doc["source"], dataAsOf=doc["dataAsOf"],
               lines=out_lines, stations=out_stations)
    dst = os.path.join(out_dir, f"world_rail_{doc['country'].lower()}.json")
    with open(dst, "w", encoding="utf-8") as f:
        json.dump(res, f, ensure_ascii=False, separators=(",", ":"))
    print(f"wrote {dst}: {len(out_lines)} 條路線、{len(out_stations)} 站、{os.path.getsize(dst) / 1024:.0f} KiB")
    if far:
        print("離線型超過 300 m、保留原座標：" + "、".join(far))


if __name__ == "__main__":
    main(sys.argv[1], sys.argv[2])
