#!/usr/bin/env python3
"""validate_rail.py — 依規格第 8 節檢查 rail_XX.json

用法：python3 -I validate_rail.py rail_JP.json [--report report_JP.md]
  --report：從報告讀「遺漏路線數（計入 expectedLineCount）：N」來做第 13 項。
  同目錄若有 rail_XX.unverified.json 會一併計入第 13 項。
全部 path 為空時視為模式 B，線型相關項目標為 SKIP。
結束碼：有 FAIL 為 1，否則 0。
"""
import argparse
import json
import math
import os
import re
import sys

# 國家範圍（緯度最小, 緯度最大, 經度最小, 經度最大），粗略外框，用來抓經緯度對調
BBOX = {
    "JP": (20.0, 46.0, 122.0, 154.0),
    "CN": (18.0, 54.0, 73.0, 135.5),
    "KR": (33.0, 38.7, 124.5, 132.0),
    "TW": (21.5, 26.5, 118.0, 122.5),
}
R = 6371008.8
results = []


def rec(no, status, msg, details=()):
    results.append((no, status, msg, list(details)))


def hav(a, b):
    la1, lo1, la2, lo2 = map(math.radians, (a[0], a[1], b[0], b[1]))
    h = math.sin((la2 - la1) / 2) ** 2 + math.cos(la1) * math.cos(la2) * math.sin((lo2 - lo1) / 2) ** 2
    return 2 * R * math.asin(math.sqrt(h))


def seg_len_km(seg):
    return sum(hav(a, b) for a, b in zip(seg[:-1], seg[1:])) / 1000


def local_xy(p, ref):
    k = math.cos(math.radians(ref[0]))
    return (math.radians(p[1] - ref[1]) * R * k, math.radians(p[0] - ref[0]) * R)


def point_to_path(pt, segs):
    """回傳 (最短距離 m, 沿線距離 m)"""
    best = (float("inf"), 0.0)
    acc = 0.0
    for seg in segs:
        for a, b in zip(seg[:-1], seg[1:]):
            ax, ay = local_xy(a, pt)
            bx, by = local_xy(b, pt)
            dx, dy = bx - ax, by - ay
            L2 = dx * dx + dy * dy
            t = 0.0 if L2 == 0 else max(0.0, min(1.0, -(ax * dx + ay * dy) / L2))
            cx, cy = ax + t * dx, ay + t * dy
            d = math.hypot(cx, cy)
            if d < best[0]:
                best = (d, acc + t * math.sqrt(L2))
            acc += math.sqrt(L2)
    return best


LINE_REQ = {"id": str, "name": str, "nameLocal": str, "operator": str, "color": str, "colorIsOfficial": bool,
            "main": bool, "kind": str, "status": str, "stationSequences": list, "geometrySourceId": str,
            "sourceFeatureIds": list, "sourceIds": list, "confidence": str, "notes": str, "path": list}
LINE_NULLABLE = {"nameEn": str, "maxSpeedKmh": (int, float), "openedYear": int,
                 "officialLengthKm": (int, float), "geometryLengthKm": (int, float)}
ST_REQ = {"id": str, "name": str, "nameLocal": str, "major": bool, "codes": dict, "lineIds": list, "sourceIds": list}
ST_NULLABLE = {"nameEn": str, "lat": (int, float), "lon": (int, float)}
SRC_REQ = ["id", "title", "publisher", "tier", "usage", "url", "downloadUrl", "version", "retrievedAt", "sha256",
           "license", "licenseUrl", "allowsRedistribution", "allowsModification", "allowsCommercialUse",
           "shareAlike", "attribution"]
TOP_REQ = {"schemaVersion": int, "country": str, "countryName": str, "dataAsOf": str, "generatedAt": str,
           "source": str, "expectedLineCount": int, "sources": list, "lines": list, "stations": list, "issues": list}


def typecheck(obj, req, nullable, where, errs):
    for k, t in req.items():
        if k not in obj:
            errs.append(f"{where} 缺欄位 {k}")
        elif not isinstance(obj[k], t) or (t is int and isinstance(obj[k], bool)):
            errs.append(f"{where}.{k} 型別錯誤")
    for k, t in nullable.items():
        if k not in obj:
            errs.append(f"{where} 缺欄位 {k}")
        elif obj[k] is not None and (not isinstance(obj[k], t) or isinstance(obj[k], bool)):
            errs.append(f"{where}.{k} 型別錯誤")


def main():
    ap = argparse.ArgumentParser()
    ap.add_argument("file")
    ap.add_argument("--report")
    a = ap.parse_args()

    # 1
    try:
        with open(a.file, encoding="utf-8") as f:
            doc = json.load(f)
    except Exception as e:
        rec(1, "FAIL", f"JSON 無法解析：{e}")
        return finish()
    errs = []
    typecheck(doc, TOP_REQ, {}, "root", errs)
    if doc.get("schemaVersion") != 1:
        errs.append("schemaVersion 不是 1")
    for d in ("dataAsOf", "generatedAt"):
        if not re.fullmatch(r"\d{4}-\d{2}-\d{2}", str(doc.get(d, ""))):
            errs.append(f"{d} 格式不是 YYYY-MM-DD")
    for s in doc.get("sources", []):
        for k in SRC_REQ:
            if k not in s:
                errs.append(f"source {s.get('id')} 缺欄位 {k}")
        if s.get("usage") not in ("data", "verification"):
            errs.append(f"source {s.get('id')} usage 不合法")
    for l in doc.get("lines", []):
        typecheck(l, LINE_REQ, LINE_NULLABLE, f"line {l.get('id')}", errs)
        if l.get("kind") not in ("highspeed", "upgraded", "conventional"):
            errs.append(f"line {l.get('id')} kind 不合法")
        if l.get("status") != "operating":
            errs.append(f"line {l.get('id')} status 不是 operating")
        if not re.fullmatch(r"#[0-9A-Fa-f]{6}", str(l.get("color", ""))):
            errs.append(f"line {l.get('id')} color 格式錯誤")
        if not re.fullmatch(r"[A-Z]{2}-(HSR|RAIL)-[A-Z0-9-]+", str(l.get("id", ""))):
            errs.append(f"line id 格式錯誤：{l.get('id')}")
    for s in doc.get("stations", []):
        typecheck(s, ST_REQ, ST_NULLABLE, f"station {s.get('id')}", errs)
        if (s.get("lat") is None) != (s.get("lon") is None):
            errs.append(f"station {s.get('id')} lat/lon 只有一個是 null")
    for i in doc.get("issues", []):
        if i.get("severity") not in ("info", "warning", "error") or not i.get("target") or not i.get("message"):
            errs.append(f"issue 格式錯誤：{i}")
    rec(1, "FAIL" if errs else "PASS", "JSON 可解析、必要欄位與型別", errs)

    lines, stations, sources = doc.get("lines", []), doc.get("stations", []), doc.get("sources", [])
    lids = [l["id"] for l in lines]
    sids = [s["id"] for s in stations]
    srcids = {s["id"] for s in sources}
    stmap = {s["id"]: s for s in stations}
    mode_b = all(not l.get("path") for l in lines)

    # 2
    errs = []
    for name, ids in (("路線", lids), ("車站", sids), ("來源", [s["id"] for s in sources])):
        dup = {x for x in ids if ids.count(x) > 1}
        if dup:
            errs.append(f"{name} id 重複：{sorted(dup)}")
    for l in lines:
        for q in l["stationSequences"]:
            for x in q:
                if x not in stmap:
                    errs.append(f"{l['id']} 引用不存在的車站 {x}")
        for x in l["sourceIds"] + [l["geometrySourceId"]]:
            if x not in srcids:
                errs.append(f"{l['id']} 引用不存在的來源 {x}")
    for s in stations:
        for x in s["lineIds"]:
            if x not in lids:
                errs.append(f"{s['id']} 引用不存在的路線 {x}")
        for x in s["sourceIds"]:
            if x not in srcids:
                errs.append(f"{s['id']} 引用不存在的來源 {x}")
        expect = sorted(l["id"] for l in lines if any(s["id"] in q for q in l["stationSequences"]))
        if sorted(s["lineIds"]) != expect:
            errs.append(f"{s['id']} lineIds {s['lineIds']} 與 stationSequences {expect} 不一致")
    rec(2, "FAIL" if errs else "PASS", "id 不重複、引用都存在、lineIds 與 stationSequences 一致", errs)

    # 3
    bb = BBOX.get(doc.get("country"))
    errs, outside = [], []
    pts = [(f"{l['id']}", p) for l in lines for seg in l["path"] for p in seg]
    pts += [(s["id"], (s["lat"], s["lon"])) for s in stations if s["lat"] is not None]
    for who, p in pts:
        if not (isinstance(p, (list, tuple)) and len(p) == 2):
            errs.append(f"{who} 點格式錯誤 {p}")
            continue
        if not (-90 <= p[0] <= 90 and -180 <= p[1] <= 180):
            errs.append(f"{who} 超出經緯度範圍 {p}")
        elif bb and not (bb[0] <= p[0] <= bb[1] and bb[2] <= p[1] <= bb[3]):
            outside.append(f"{who} {p}")
    if not bb:
        errs.append(f"沒有 {doc.get('country')} 的國家範圍設定")
    if not pts:
        rec(3, "SKIP", "沒有任何座標（模式 B）")
    else:
        rec(3, "FAIL" if errs or outside else "PASS", f"座標範圍與國界（{len(pts)} 點）", errs + outside[:20])

    if mode_b:
        for no, t in ((4, "每段至少 2 點、無連續重複點"), (5, "相鄰點超過 5 km"), (6, "原地折返"),
                      (7, "geometryLengthKm 與里程比對"), (8, "車站到線型距離與順序"),
                      (9, "線段相連"), (10, "支線起點在主線上")):
            rec(no, "SKIP", t + "：模式 B 沒有線型")
        errs = [f"{l['id']} 模式 B 卻有 geometryLengthKm" for l in lines if l["geometryLengthKm"] is not None]
        errs += [f"{l['id']} 模式 B confidence 不可為 verified" for l in lines if l["confidence"] == "verified"]
        if errs:
            rec(7, "FAIL", "模式 B 欄位", errs)
    else:
        # 4
        errs = []
        for l in lines:
            for i, seg in enumerate(l["path"]):
                if len(seg) < 2:
                    errs.append(f"{l['id']} 第 {i} 段少於 2 點")
                for a_, b_ in zip(seg[:-1], seg[1:]):
                    if a_ == b_:
                        errs.append(f"{l['id']} 第 {i} 段有連續重複點 {a_}")
        rec(4, "FAIL" if errs else "PASS", "每段至少 2 點、無連續重複點", errs)
        # 5
        longs = []
        for l in lines:
            for seg in l["path"]:
                for a_, b_ in zip(seg[:-1], seg[1:]):
                    d = hav(a_, b_)
                    if d > 5000:
                        longs.append(f"{l['id']} {a_}→{b_} {d/1000:.1f} km")
        rec(5, "LIST" if longs else "PASS", f"相鄰點超過 5 km：{len(longs)} 處（需逐一確認）", longs)
        # 6
        turns = []
        for l in lines:
            for seg in l["path"]:
                for p0, p1, p2 in zip(seg[:-2], seg[1:-1], seg[2:]):
                    v1 = local_xy(p0, p1)
                    v2 = local_xy(p2, p1)
                    n1, n2 = math.hypot(*v1), math.hypot(*v2)
                    if n1 == 0 or n2 == 0:
                        continue
                    ang = math.degrees(math.acos(max(-1, min(1, (v1[0]*v2[0]+v1[1]*v2[1]) / (n1*n2)))))
                    if 180 - ang > 150:
                        turns.append(f"{l['id']} 在 {p1} 轉角 {180-ang:.0f}°")
        rec(6, "LIST" if turns else "PASS", f"轉角超過 150°：{len(turns)} 處（需逐一確認）", turns)
        # 7
        errs = []
        for l in lines:
            if not l["path"]:
                continue
            L = sum(seg_len_km(s) for s in l["path"])
            g = l["geometryLengthKm"]
            if g is None or abs(g - L) / L > 0.005:
                errs.append(f"{l['id']} geometryLengthKm {g} 與重算 {L:.2f} 相差超過 0.5%")
        rec(7, "FAIL" if errs else "PASS", "geometryLengthKm 與重算長度（里程對官方實際長度的比對見 issues 與報告）", errs)
        # 8
        errs, warns = [], []
        for l in lines:
            if not l["path"]:
                continue
            for qi, q in enumerate(l["stationSequences"]):
                # 車站序列和線段一一對應時，沿線順序用自己那一段算（支線接點附近的站才不會投影到本線上）
                own = [l["path"][qi]] if len(l["path"]) == len(l["stationSequences"]) else l["path"]
                along = []
                for x in q:
                    s = stmap[x]
                    if s["lat"] is None:
                        continue
                    d, _ = point_to_path((s["lat"], s["lon"]), l["path"])
                    along.append(point_to_path((s["lat"], s["lon"]), own)[1])
                    if d > 300:
                        errs.append(f"{l['id']} {x} {s['name']} 距線型 {d:.0f} m")
                    elif d > 80:
                        warns.append(f"{l['id']} {x} {s['name']} 距線型 {d:.0f} m")
                inc = all(b >= a for a, b in zip(along[:-1], along[1:]))
                dec = all(b <= a for a, b in zip(along[:-1], along[1:]))
                if not inc and not (dec and len(q) and q[0] == q[-1]):
                    if not inc:
                        errs.append(f"{l['id']} 車站沿線順序與 stationSequences 不一致")
        rec(8, "FAIL" if errs else ("WARN" if warns else "PASS"), "車站到線型距離（80/300 m）與沿線順序", errs + warns)
        # 9
        gaps = []
        for l in lines:
            segs = l["path"]
            for i in range(1, len(segs)):
                ends = [p for s in segs[:i] for p in (s[0], s[-1])] + [p for s in segs[:i] for p in s]
                if segs[i][0] not in ends:
                    d = min(hav(segs[i][0], e) for e in ends)
                    gaps.append(f"{l['id']} 第 {i} 段與前面不相連（最近 {d:.0f} m）")
        rec(9, "LIST" if gaps else "PASS", f"同一路線線段相連：不相連 {len(gaps)} 處（需逐一說明）", gaps)
        # 10
        errs = []
        for l in lines:
            segs = l["path"]
            for i in range(1, len(segs)):
                prev_pts = {tuple(p) for s in segs[:i] for p in s}
                # 離前面線段 2 km 以上的是另一段路線（中間已移交或廢止），不是支線，由第 9 項列出
                near, at = min((hav(segs[i][0], p), p) for p in prev_pts)
                # 最近點是前面線段的頭尾、相距超過 50 m：是同一條線中間的缺口，也由第 9 項列出
                if near > 50 and at in {tuple(s[k]) for s in segs[:i] for k in (0, -1)}:
                    continue
                if 0 < near < 2000 and len(l["stationSequences"]) > 1:
                    errs.append(f"{l['id']} 支線第 {i} 段起點不在主線上")
        rec(10, "FAIL" if errs else "PASS", "支線起點與主線共點", errs)

    # 11
    errs = []
    unv_file = a.file.endswith(".unverified.json")
    for l in lines:
        if unv_file:
            if l["confidence"] != "unverified":
                errs.append(f"{l['id']} 在未驗證檔但 confidence={l['confidence']}")
        elif l["confidence"] not in ("verified", "partial"):
            errs.append(f"{l['id']} confidence={l['confidence']}")
        if len(set(l["sourceIds"])) < 2:
            errs.append(f"{l['id']} sourceIds 少於 2 個")
    rec(11, "FAIL" if errs else "PASS", ("未驗證檔" if unv_file else "主檔") + " confidence 與來源數", errs)

    # 12
    errs = []
    for s in sources:
        if s["usage"] != "data":
            continue
        for k in ("license", "licenseUrl", "allowsRedistribution", "allowsModification",
                  "allowsCommercialUse", "shareAlike", "attribution"):
            if s.get(k) is None:
                errs.append(f"{s['id']} 缺 {k}")
        if s.get("allowsRedistribution") is False or s.get("allowsModification") is False:
            errs.append(f"{s['id']} 不允許重新散布或修改")
    rec(12, "FAIL" if errs else "PASS", "usage=data 的來源授權完整且允許散布與修改", errs)

    # 13
    if a.file.endswith(".unverified.json"):
        n_unv = len(lines)
        mf = a.file[: -len(".unverified.json")] + ".json"
        n_main = 0
        if os.path.exists(mf):
            with open(mf, encoding="utf-8") as f:
                n_main = len(json.load(f)["lines"])
    else:
        n_main = len(lines)
        uf = a.file[: -len(".json")] + ".unverified.json"
        n_unv = 0
        if os.path.exists(uf):
            with open(uf, encoding="utf-8") as f:
                n_unv = len(json.load(f)["lines"])
    n_omit = None
    if a.report and os.path.exists(a.report):
        m = re.search(r"遺漏路線數（計入 expectedLineCount）：\s*(\d+)", open(a.report, encoding="utf-8").read())
        if m:
            n_omit = int(m.group(1))
    if n_omit is None:
        rec(13, "FAIL", "報告中找不到「遺漏路線數（計入 expectedLineCount）：N」")
    else:
        tot = n_main + n_unv + n_omit
        ok = tot == doc["expectedLineCount"]
        rec(13, "PASS" if ok else "FAIL",
            f"expectedLineCount {doc['expectedLineCount']} = 主檔 {n_main} + 未驗證 {n_unv} + 遺漏 {n_omit} = {tot}")
    return finish()


def finish():
    print("validate_rail.py 檢查結果")
    fails = 0
    for no, st, msg, det in sorted(results, key=lambda r: r[0]):
        print(f"[{st:4}] {no:2}. {msg}")
        for d in det[:50]:
            print(f"         - {d}")
        if len(det) > 50:
            print(f"         另有 {len(det)-50} 筆未列出")
        fails += st == "FAIL"
    print(f"\n結果：{'有 ' + str(fails) + ' 項失敗' if fails else '全部通過（SKIP/LIST 項見上方說明）'}")
    sys.exit(1 if fails else 0)


if __name__ == "__main__":
    main()
