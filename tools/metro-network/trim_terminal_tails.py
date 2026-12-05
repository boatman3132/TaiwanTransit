#!/usr/bin/env python3
"""把捷運路線圖在終點站以外的線型（尾軌、往機廠的線）剪掉。

OSM 的線型常常延伸到終點站之後（例如蘆洲、大坪林），路線圖上看起來像路線還沒結束。
做法：每條線的線型（主線＋支線）當成一張圖，終點站（車站相鄰關係裡只接一站的站）
投影到線上切一刀，切點外側那一塊如果沒有這條線的其他車站，就整塊刪掉。

用法：
    python3 tools/metro-network/trim_terminal_tails.py            # 只列出會剪掉多少
    python3 tools/metro-network/trim_terminal_tails.py --write    # 寫回 metro_network.json

重新從 OSM 產生 metro_network.json 之後要再跑一次。
"""
import json
import math
import sys
from collections import defaultdict
from pathlib import Path

ROOT = Path(__file__).resolve().parents[2]
NETWORK = ROOT / "TaiwanTransit/Resources/metro_network.json"
# 車站離線型超過這個距離（公尺）就不處理，表示資料對不上
MAX_SNAP = 150.0
# 外側那一塊離其他車站這麼近（公尺）就不刪：表示它其實是營運路線
STATION_GUARD = 60.0


def meters(a, b):
    lat = math.radians((a[0] + b[0]) / 2)
    dy = (a[0] - b[0]) * 110_540
    dx = (a[1] - b[1]) * 111_320 * math.cos(lat)
    return math.hypot(dx, dy)


def project(p, a, b):
    """p 投影到線段 ab：回傳 (t, 投影點)"""
    lat = math.radians(p[0])
    k = math.cos(lat)
    ax, ay = a[1] * k, a[0]
    bx, by = b[1] * k, b[0]
    px, py = p[1] * k, p[0]
    dx, dy = bx - ax, by - ay
    l2 = dx * dx + dy * dy
    t = 0.0 if l2 == 0 else max(0.0, min(1.0, ((px - ax) * dx + (py - ay) * dy) / l2))
    return t, [a[0] + (b[0] - a[0]) * t, a[1] + (b[1] - a[1]) * t]


def key(p):
    return (round(p[0], 6), round(p[1], 6))


class Paths:
    """一條線的全部線型：pieces[i] = (owner, 點列)，owner 為 None（主線）或支線索引"""

    def __init__(self, line):
        self.pieces = [(None, [list(p) for p in seg]) for seg in line["path"]]
        for bi, b in enumerate(line.get("branchLines") or []):
            self.pieces += [(bi, [list(p) for p in seg]) for seg in b["path"]]
        # 拆成單一線段，方便切和刪
        # 同一段軌道可能重複出現（例如中和新蘆線兩個分支各存一份共用段），只留一份，
        # 不然切掉其中一份，另一份還會把尾軌接回去
        edges, seen = [], set()
        for owner, seg in self.pieces:
            for a, b in zip(seg, seg[1:]):
                k = (owner, frozenset((key(a), key(b))))
                if key(a) != key(b) and k not in seen:
                    seen.add(k)
                    edges.append([owner, a, b])
        self.edges = edges

    def nearest(self, p):
        best = None
        for i, (_, a, b) in enumerate(self.edges):
            t, q = project(p, a, b)
            d = meters(p, q)
            if best is None or d < best[0]:
                best = (d, i, t, q)
        return best

    def split_at(self, i, q):
        """在第 i 段的 q 點切開，回傳切點的 key"""
        owner, a, b = self.edges[i]
        if meters(a, q) < 0.5:
            return key(a)
        if meters(b, q) < 0.5:
            return key(b)
        self.edges[i] = [owner, a, q]
        self.edges.append([owner, q, b])
        return key(q)

    def adjacency(self):
        adj = defaultdict(list)
        for i, (_, a, b) in enumerate(self.edges):
            adj[key(a)].append((i, key(b)))
            adj[key(b)].append((i, key(a)))
        return adj

    def rebuild(self, line):
        """把剩下的線段接回連續的點列，依 owner 寫回 path / branchLines.path"""
        by_owner = defaultdict(list)
        for owner, a, b in self.edges:
            by_owner[owner].append((a, b))
        line["path"] = chain(by_owner.get(None, []))
        for bi, b in enumerate(line.get("branchLines") or []):
            b["path"] = chain(by_owner.get(bi, []))


def chain(edges):
    """線段接成點列：只在度數為 2 的點接起來，其餘的點是線段端點（跟原本的切法一致）"""
    adj = defaultdict(list)
    pts = {}
    for i, (a, b) in enumerate(edges):
        ka, kb = key(a), key(b)
        pts[ka], pts[kb] = a, b
        adj[ka].append((i, kb))
        adj[kb].append((i, ka))
    used = set()
    out = []

    def walk(start, first):
        seq = [pts[start]]
        cur, (ei, nxt) = start, first
        while True:
            used.add(ei)
            seq.append(pts[nxt])
            cur = nxt
            if len(adj[cur]) != 2:
                break
            ei, nxt = next((e, n) for e, n in adj[cur] if e != ei)
            if ei in used:
                break
        return seq

    for k in pts:
        if len(adj[k]) != 2:
            for e in adj[k]:
                if e[0] not in used:
                    out.append(walk(k, e))
    for k in pts:  # 環狀的部分
        for e in adj[k]:
            if e[0] not in used:
                out.append(walk(k, e))
    return [[[round(p[0], 6), round(p[1], 6)] for p in seg] for seg in out]


def terminals(line):
    nbr = defaultdict(set)
    for br in line["branches"]:
        for a, b in zip(br, br[1:]):
            nbr[a].add(b)
            nbr[b].add(a)
    return {s: next(iter(n)) for s, n in nbr.items() if len(n) == 1}


def trim_line(line, stations, report):
    paths = Paths(line)
    line_stations = {s for br in line["branches"] for s in br}
    for term, neighbor in terminals(line).items():
        st = stations[term]
        p = [st["lat"], st["lon"]]
        d, i, _, q = paths.nearest(p)
        if d > MAX_SNAP:
            report.append(f"  略過 {st['name']}：離線型 {d:.0f} m")
            continue
        cut = paths.split_at(i, q)
        nb = stations[neighbor]
        others = [[stations[s]["lat"], stations[s]["lon"]] for s in line_stations if s != term]
        removed_total = 0.0
        while True:
            adj = paths.adjacency()
            _, ni, _, _ = paths.nearest([nb["lat"], nb["lon"]])
            victim = None
            for first_edge, first_node in adj[cut]:
                # 從切點往這個方向走，不再經過切點
                seen_edges, seen_nodes, stack = {first_edge}, {cut, first_node}, [first_node]
                while stack:
                    n = stack.pop()
                    for e, m in adj[n]:
                        if e not in seen_edges:
                            seen_edges.add(e)
                            if m not in seen_nodes:
                                seen_nodes.add(m)
                                stack.append(m)
                if ni in seen_edges:
                    continue  # 往相鄰車站的方向：保留
                near_station = any(
                    min(meters(o, project(o, paths.edges[e][1], paths.edges[e][2])[1]) for e in seen_edges)
                    <= STATION_GUARD
                    for o in others
                )
                if near_station:
                    report.append(f"  保留 {st['name']} 外側：經過其他車站")
                    continue
                victim = seen_edges
                break
            if victim is None:
                break
            removed_total += sum(meters(paths.edges[e][1], paths.edges[e][2]) for e in victim)
            paths.edges = [ed for j, ed in enumerate(paths.edges) if j not in victim]
        if removed_total:
            report.append(f"  {st['name']}：剪掉 {removed_total:.0f} m")
    paths.rebuild(line)


def main():
    write = "--write" in sys.argv
    data = json.loads(NETWORK.read_text(encoding="utf-8"))
    for system in data["systems"]:
        stations = {s["id"]: s for s in system["stations"]}
        for line in system["lines"]:
            report = []
            trim_line(line, stations, report)
            if report:
                print(f"{system['id']} {line['name']}")
                print("\n".join(report))
    if write:
        NETWORK.write_text(json.dumps(data, ensure_ascii=False, separators=(",", ":")), encoding="utf-8")
        print("已寫回", NETWORK.relative_to(ROOT))


if __name__ == "__main__":
    main()
