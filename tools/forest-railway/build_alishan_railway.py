#!/usr/bin/env python3
"""建立阿里山林業鐵路路線線型 `TaiwanTransit/Resources/alishan_network.json`（大眾運輸地圖用）。

資料來源：OpenStreetMap（railway=narrow_gauge，762 mm 軌距）。
做法：把林鐵軌道（排除站場、側線、水山支線）建成圖，再依下面 `LEGS` 逐段找最短路徑：
  本線 嘉義→阿里山、神木線 阿里山→神木、沼平線 阿里山→沼平、祝山線 沼平→祝山。
（OSM 把多林附近一小段標成「已崩塌舊線」：新線還沒畫進 OSM，先用舊線接起來，差距只有幾十公尺。）

輸出格式同 `thsr_network.json`：path 是 [[lat, lon, offset]...] 的陣列，offset 1 表示跟臺鐵同路廊（嘉義站附近），
地圖上畫在臺鐵旁邊。

    python3 tools/forest-railway/build_alishan_railway.py            # 從 Overpass 下載
    python3 tools/forest-railway/build_alishan_railway.py --osm x.json  # 用已下載的 Overpass 結果（out tags geom）
"""
import argparse
import heapq
import json
import math
import pathlib
import sys
import time
import urllib.parse
import urllib.request

ROOT = pathlib.Path(__file__).resolve().parents[2]
OUT = ROOT / "TaiwanTransit/Resources/alishan_network.json"
TRA = ROOT / "TaiwanTransit/Resources/tra_network.json"

OVERPASS_URLS = [
    "https://overpass-api.de/api/interpreter",
    "https://maps.mail.ru/osm/tools/overpass/api/interpreter",
    "https://overpass.private.coffee/api/interpreter",
]
QUERY = """[out:json][timeout:120];
way["railway"="narrow_gauge"](23.40,120.40,23.60,120.85);
out tags geom;"""

# 旅客車站（OSM 車站位置；嘉義與臺鐵共站，地圖上沿用臺鐵嘉義站，不另畫）
STATIONS = [
    ("嘉義", 23.4800246, 120.4415659),
    ("北門", 23.4877917, 120.4544913),
    ("鹿麻產", 23.5043043, 120.5315061),
    ("竹崎", 23.5257115, 120.5535679),
    ("木屐寮", 23.5374020, 120.5769979),
    ("樟腦寮", 23.5327825, 120.6026693),
    ("獨立山", 23.5385039, 120.6074296),
    ("梨園寮", 23.5422616, 120.6200313),
    ("交力坪", 23.5314527, 120.6437449),
    ("水社寮", 23.5043425, 120.6594961),
    ("奮起湖", 23.5053161, 120.6949537),
    ("多林", 23.4986818, 120.7306467),
    ("十字路", 23.4927460, 120.7540026),
    ("屏遮那", 23.5111059, 120.7802403),
    ("二萬平", 23.5089912, 120.7901128),
    ("阿里山", 23.5099946, 120.8043883),
    ("神木", 23.5187262, 120.8079436),
    ("沼平", 23.5145026, 120.8139805),
    ("對高岳", 23.5171601, 120.8199251),
    ("祝山", 23.5101533, 120.8229494),
]
# 主要車站（圓點較大、站名優先）
MAJOR = {"嘉義", "竹崎", "奮起湖", "阿里山"}
# 各支線：依序經過的車站（相鄰兩站之間找最短路徑）
LEGS = [
    ["嘉義", "竹崎", "奮起湖", "多林", "十字路", "二萬平", "阿里山"],  # 本線
    ["阿里山", "神木"],  # 神木線
    ["阿里山", "沼平"],  # 沼平線
    ["沼平", "對高岳", "祝山"],  # 祝山線
]
SKIP_SERVICE = {"yard", "siding", "crossover", "spur"}
SKIP_NAME = ("水山",)
# 跟臺鐵距離在這以內算同路廊（公尺）；往外漸變的距離
CORRIDOR_M = 40
RAMP_M = 150


def meters(a, b):
    lat = math.radians((a[0] + b[0]) / 2)
    return math.hypot((a[0] - b[0]) * 111_195, (a[1] - b[1]) * 111_195 * math.cos(lat))


def fetch():
    body = urllib.parse.urlencode({"data": QUERY}).encode()
    wait = 10
    for _ in range(6):
        for url in OVERPASS_URLS:
            try:
                req = urllib.request.Request(url, data=body, headers={"User-Agent": "TaiwanTransit-tools/1.0"})
                raw = urllib.request.urlopen(req, timeout=200).read()
                if raw[:1] == b"{":
                    return json.loads(raw)
                print(f"  Overpass {url} 回應不是 JSON")
            except Exception as e:  # noqa: BLE001
                print(f"  Overpass {url} 失敗：{e}")
        print(f"  Overpass 忙碌，{wait} 秒後重試")
        time.sleep(wait)
        wait *= 2
    raise RuntimeError("Overpass 一直忙碌，稍後再跑")


def build_graph(osm):
    graph = {}
    for e in osm["elements"]:
        t = e.get("tags", {})
        if t.get("service") in SKIP_SERVICE or any(s in (t.get("name") or "") for s in SKIP_NAME):
            continue
        nodes = [(round(g["lat"], 7), round(g["lon"], 7)) for g in e["geometry"]]
        for a, b in zip(nodes, nodes[1:]):
            w = meters(a, b)
            graph.setdefault(a, {})[b] = w
            graph.setdefault(b, {})[a] = w
    return graph


def shortest(graph, a, b):
    dist, prev, pq = {a: 0.0}, {}, [(0.0, a)]
    while pq:
        d, u = heapq.heappop(pq)
        if u == b:
            break
        if d > dist[u]:
            continue
        for v, w in graph[u].items():
            if d + w < dist.get(v, math.inf):
                dist[v], prev[v] = d + w, u
                heapq.heappush(pq, (d + w, v))
    if b not in dist:
        raise RuntimeError(f"{a} 到 {b} 不連通")
    path = [b]
    while path[-1] != a:
        path.append(prev[path[-1]])
    return path[::-1], dist[b]


def simplify(points, tolerance_m=3.0):
    """Douglas–Peucker（公尺）"""
    if len(points) < 3:
        return points
    keep = [False] * len(points)
    keep[0] = keep[-1] = True
    stack = [(0, len(points) - 1)]
    while stack:
        i, j = stack.pop()
        a, b = points[i], points[j]
        ab = meters(a, b)
        best, idx = 0.0, None
        for k in range(i + 1, j):
            p = points[k]
            if ab == 0:
                d = meters(a, p)
            else:
                # 三角形面積法求點到線段距離（短距離平面近似）
                pa, pb = meters(p, a), meters(p, b)
                s = (ab + pa + pb) / 2
                d = 2 * math.sqrt(max(s * (s - ab) * (s - pa) * (s - pb), 0)) / ab
            if d > best:
                best, idx = d, k
        if idx is not None and best > tolerance_m:
            keep[idx] = True
            stack += [(i, idx), (idx, j)]
    return [p for p, k in zip(points, keep) if k]


def tra_points():
    """嘉義附近的臺鐵線段 [(a, b)]"""
    tra = json.loads(TRA.read_text())
    segs = []
    for line in tra["lines"]:
        for seg in line["path"]:
            for a, b in zip(seg, seg[1:]):
                if any(23.45 < q[0] < 23.52 and 120.42 < q[1] < 120.47 for q in (a, b)):
                    segs.append(((a[0], a[1]), (b[0], b[1])))
    return segs


def dist_to_polyline(p, segs):
    """點到線段的最短距離（公尺，短距離平面近似）"""
    k = math.cos(math.radians(p[0]))
    best = math.inf
    for a, b in segs:
        ax, ay = (a[1] - p[1]) * k * 111_195, (a[0] - p[0]) * 111_195
        bx, by = (b[1] - p[1]) * k * 111_195, (b[0] - p[0]) * 111_195
        dx, dy = bx - ax, by - ay
        L = dx * dx + dy * dy
        t = 0.0 if L == 0 else max(0.0, min(1.0, -(ax * dx + ay * dy) / L))
        best = min(best, math.hypot(ax + t * dx, ay + t * dy))
    return best


def corridor_shifts(points, tra):
    near = [dist_to_polyline(p, tra) <= CORRIDOR_M for p in points]
    # 沿線累積距離
    along = [0.0]
    for a, b in zip(points, points[1:]):
        along.append(along[-1] + meters(a, b))
    near_pos = [along[i] for i, n in enumerate(near) if n]
    shifts = []
    for i in range(len(points)):
        if near[i]:
            shifts.append(1.0)
        elif near_pos:
            d = min(abs(along[i] - x) for x in near_pos)
            shifts.append(round(max(0.0, 1 - d / RAMP_M), 2))
        else:
            shifts.append(0.0)
    return shifts


def main():
    ap = argparse.ArgumentParser()
    ap.add_argument("--osm", help="已下載的 Overpass JSON（out tags geom）")
    args = ap.parse_args()
    osm = json.loads(pathlib.Path(args.osm).read_text()) if args.osm else fetch()
    graph = build_graph(osm)
    station = {n: (lat, lon) for n, lat, lon in STATIONS}

    def nearest(p):
        return min(graph, key=lambda n: meters(n, p))

    tra = tra_points()
    paths = []
    for leg in LEGS:
        line, total = [], 0.0
        for a, b in zip(leg, leg[1:]):
            na, nb = nearest(station[a]), nearest(station[b])
            for name, n in ((a, na), (b, nb)):
                off = meters(n, station[name])
                if off > 80:
                    print(f"  注意：{name} 離軌道 {off:.0f} 公尺", file=sys.stderr)
            seg, d = shortest(graph, na, nb)
            total += d
            line += seg if not line else seg[1:]
        line = simplify(line)
        shifts = corridor_shifts(line, tra) if leg[0] == "嘉義" else [0.0] * len(line)
        paths.append([[round(p[0], 6), round(p[1], 6), s] for p, s in zip(line, shifts)])
        print(f"{'→'.join([leg[0], leg[-1]])}：{total / 1000:.1f} 公里，{len(line)} 點")

    out = {
        "source": "© OpenStreetMap contributors (ODbL)",
        "color": "#C8161D",
        "pathFormat": "lat, lon, offset(0=獨立路線, 1=與臺鐵同路廊，畫在旁邊)",
        "path": paths,
        "stations": [{"name": n, "lat": lat, "lon": lon, "major": n in MAJOR} for n, lat, lon in STATIONS],
    }
    OUT.write_text(json.dumps(out, ensure_ascii=False, separators=(",", ":")) + "\n")
    print(f"寫入 {OUT.relative_to(ROOT)}（{OUT.stat().st_size // 1024} KB）")


if __name__ == "__main__":
    main()
