#!/usr/bin/env python3
"""從 tools/bus-collector 收集的進出站紀錄，歸納雙北公車實際的發車規律和行車時間，存成 history.json.gz。

  python3 history.py --data /Volumes/homes/<帳號>/公車資料搜集/data

之後執行 build_bus_timetable.py build，就會把結果一起放進 App 內建檔。只讀取收集資料，不會改動。

輸出（JSON）：
  days     用了哪些日期 {w:[平日], h:[週末與假日]}
  segments {"路線/站牌-站牌": 秒數}：平日相鄰兩站進站時間差的中位數
  pace     {w:[24 個值], h:[24 個值]}：各小時的行車時間是 segments 的幾倍（所有路線合計）
  starts   {路線: {w:[去程, 返程], h:[去程, 返程]}}：實際常態發車時刻，從午夜起算的分鐘數

常態發車時刻：公告只寫「8–12 分一班」的路線，每天實際發車時間其實高度重複。把每天的發車時間疊在一起，
在 ±5 分鐘內夠多天都有車的時刻才算一班（平日要四成的日子，假日要三成、至少兩天）。
"""

from __future__ import annotations

import argparse
import bisect
import collections
import fcntl
import gzip
import heapq
import json
import os
import statistics
import tempfile
from datetime import datetime
from multiprocessing import Pool
from pathlib import Path

from build_bus_timetable import BLOB, CITIES, HERE, fetch, holidays, load_gz

COLLECTOR_CITY = {"TPE": "taipei", "NWT": "newtaipei"}
WINDOW = 5           # 分鐘
SHARE = {"w": 0.4, "h": 0.3}
POSITIONS: dict = {}  # (收集檔的 route_id, stop_id) → (路線, 方向, 第幾站)


def read_fresh(path: Path) -> bytes:
    """不經過 Mac 的檔案快取：透過 SMB 讀 NAS 上正在追加的檔案，沿用快取會讀到壞掉的內容。"""
    fd = os.open(path, os.O_RDONLY)
    try:
        if hasattr(fcntl, "F_NOCACHE"):
            fcntl.fcntl(fd, fcntl.F_NOCACHE, 1)
        chunks = []
        while chunk := os.read(fd, 1 << 20):
            chunks.append(chunk)
        return b"".join(chunks)
    finally:
        os.close(fd)


def load_stops(static: Path | None) -> tuple[dict, dict]:
    """(各路線各方向的站牌代碼, 各城市 (route_id, stop_id) 對到哪條路線的第幾站)"""
    chains, positions = {}, {}
    for prefix, folder in CITIES.items():
        def get(name):
            return load_gz((static / f"{folder}-{name}.gz").read_bytes() if static else fetch(f"{BLOB}{folder}/{name}.gz"))
        stops: dict = collections.defaultdict(lambda: collections.defaultdict(list))
        for s in get("GetStop"):
            stops[int(s["routeId"])][int(s["goBack"])].append((int(s["seqNo"]), int(s["Id"])))
        routes = get("GetRoute")
        ids = {int(r["Id"]) for r in routes}
        for r in routes:
            route = int(r["Id"])
            # 車輛資料的 RouteID 有時是 pathAttributeId
            alias = {route} | ({int(r["pathAttributeId"])} - ids)
            for d in (0, 1):
                chain = [i for _, i in sorted(stops[route].get(d, []))]
                if not chain:
                    continue
                chains[(f"{prefix}{route}", d)] = chain
                for i, stop in enumerate(chain):
                    for a in alias:
                        positions[(prefix, a, stop)] = (f"{prefix}{route}", d, i)
    return chains, positions


def share_positions(positions: dict) -> None:
    """macOS 的子程序不會繼承變數，開始時傳一份過去"""
    POSITIONS.update(positions)


def extract(job: tuple[str, str, str]) -> tuple[str, list]:
    """一天的進出站紀錄 → 每一趟車 (路線, 方向, [(第幾站, 進站時間)])"""
    day, prefix, path = job
    events = collections.defaultdict(set)
    clock: dict[str, float] = {}
    for line in gzip.decompress(Path(path).read_bytes()).decode("utf-8").splitlines()[1:]:
        c = line.split(",", 7)
        try:
            place = POSITIONS.get((prefix, int(c[3]), int(c[5])))
            if place is None:
                continue
            minute = c[0][:16]
            if minute not in clock:
                clock[minute] = datetime.strptime(minute.replace("/", "-"), "%Y-%m-%d %H:%M").timestamp()
            events[c[2]].add((clock[minute] + int(c[0][17:19]), *place, c[6] == "1"))
        except (ValueError, IndexError):
            continue
    trips = []
    for rows in events.values():
        route = direction = None
        last, at, stops = -1, 0.0, {}
        for t, r, d, i, on_stop in sorted(rows):
            same = r == route and d == direction and t - at < 2400
            if same and i < last and last - i <= 2 and t - at < 180:
                continue  # 定位飄移：短暫跳回前一站
            if not same or i < last:
                route, direction, stops = r, d, {}
                trips.append((r, d, stops))
            # 起站記離站時間（車會先停著等發車），其他站記進站時間
            if i not in stops or (i == 0 and not on_stop):
                stops[i] = t
            last, at = i, t
    return day, [(r, d, sorted(s.items())) for r, d, s in trips if len(s) >= 4]


def regular_times(days: list[list[float]], share: float) -> list[int]:
    """各天的發車時間 → 常態發車時刻。每次取附近（±WINDOW）最多天都有車的時刻，用掉那些紀錄，直到不夠多天。"""
    points = sorted((m, k) for k, day in enumerate(days) for m in day)
    minutes = [p[0] for p in points]
    used = [False] * len(points)
    need = max(2, share * len(days))

    def nearby(center: float) -> tuple[float, list[int]]:
        best: dict[int, int] = {}
        for j in range(bisect.bisect_left(minutes, center - WINDOW), bisect.bisect_right(minutes, center + WINDOW)):
            k = points[j][1]
            if not used[j] and (k not in best or abs(minutes[j] - center) < abs(minutes[best[k]] - center)):
                best[k] = j
        return sum(1 - abs(minutes[j] - center) / (WINDOW * 2) for j in best.values()), list(best.values())

    heap = [(-nearby(c)[0], c) for c in sorted({round(m) for m in minutes})]
    heapq.heapify(heap)
    result = []
    while heap:
        score, center = heapq.heappop(heap)
        now, members = nearby(center)
        if len(members) < need:
            continue
        if now < -score - 1e-9:  # 附近的紀錄已經被別的時刻用掉：用新的分數重排
            heapq.heappush(heap, (-now, center))
            continue
        result.append(round(statistics.median(minutes[j] for j in members)))
        for j in members:
            used[j] = True
        heapq.heappush(heap, (-nearby(center)[0], center))
    return sorted(result)


def main() -> None:
    ap = argparse.ArgumentParser(description=__doc__, formatter_class=argparse.RawDescriptionHelpFormatter)
    ap.add_argument("--data", type=Path, required=True, help="bus-collector 的 data 資料夾")
    ap.add_argument("--static", type=Path, help="已下載的 GetRoute／GetStop 資料夾（預設直接下載）")
    ap.add_argument("--until", default="9999", help="只用到這一天（YYYY-MM-DD），留後面的日子驗證用")
    ap.add_argument("--out", type=Path, default=HERE / "history.json.gz")
    args = ap.parse_args()
    global POSITIONS
    chains, POSITIONS = load_stops(args.static)

    today = datetime.now().strftime("%Y-%m-%d")
    folders = sorted(p for p in (args.data / "events").iterdir() if p.is_dir() and p.name <= args.until)
    off = {h[1:] for h in holidays(int(folders[0].name[:4])) if h[0] == "+"}
    work = {h[1:] for h in holidays(int(folders[0].name[:4])) if h[0] == "-"}
    kinds = {}
    for p in folders:
        date = p.name.replace("-", "")
        weekend = datetime.strptime(date, "%Y%m%d").weekday() >= 5
        kinds[p.name] = "h" if date in off or (weekend and date not in work) else "w"

    trips: dict[str, list] = collections.defaultdict(list)
    with tempfile.TemporaryDirectory() as tmp:
        jobs = []
        for p in folders:
            for prefix, city in COLLECTOR_CITY.items():
                source = p / f"{city}.csv.gz"
                if source.exists():
                    copy = Path(tmp) / f"{p.name}-{city}.gz"
                    copy.write_bytes(read_fresh(source))
                    jobs.append((p.name, prefix, str(copy)))
        with Pool(initializer=share_positions, initargs=(POSITIONS,)) as pool:
            for day, found in pool.imap_unordered(extract, jobs):
                trips[day] += found

    samples = collections.defaultdict(list)
    for day, rows in trips.items():
        if kinds[day] != "w":
            continue
        for route, d, stops in rows:
            for (i, a), (j, b) in zip(stops, stops[1:]):
                if j == i + 1 and i > 0 and 5 <= b - a <= 1500:
                    samples[(route, d, i)].append(b - a)
    # 起站到第二站不算：車在起站等發車，離站時間不準
    ride = {k: round(statistics.median(v)) for k, v in samples.items() if len(v) >= 8}
    offsets = {}
    for key, chain in chains.items():
        total, row = 0, [0]
        typical = statistics.median([ride[(*key, i)] for i in range(len(chain)) if (*key, i) in ride] or [90])
        for i in range(len(chain) - 1):
            total += ride.get((*key, i), typical)
            row.append(total)
        offsets[key] = row

    ratios = {"w": collections.defaultdict(list), "h": collections.defaultdict(list)}
    starts: dict = collections.defaultdict(dict)
    for day, rows in trips.items():
        midnight = datetime.strptime(day, "%Y-%m-%d").timestamp()
        for route, d, stops in rows:
            o = offsets[(route, d)]
            middle = [s for s in stops if s[0] >= 1]
            if len(middle) >= 8 and (usual := o[middle[-1][0]] - o[middle[0][0]]) > 300:
                ratios[kinds[day]][int((middle[0][1] - midnight) // 3600)].append((middle[-1][1] - middle[0][1]) / usual)
            # 發車時間用前幾站的進站時間倒推，比起站的離站紀錄可靠
            early = [t - o[i] for i, t in stops if 1 <= i <= 7][:4]
            if stops[0][0] <= 5 and early:
                minute = (statistics.median(early) - midnight) / 60
                if 0 <= minute < 1440:
                    starts[(route, d)].setdefault(day, []).append(minute)

    out: dict = {"days": {k: sorted(d for d in trips if kinds[d] == k) for k in "wh"}, "segments": {}, "pace": {}, "starts": {}}
    for (route, d, i), seconds in sorted(ride.items()):
        chain = chains[(route, d)]
        out["segments"][f"{route}/{chain[i]}-{chain[i + 1]}"] = seconds
    for kind, hours in ratios.items():
        out["pace"][kind] = [round(statistics.median(hours[h]), 2) if len(hours[h]) >= 30 else 0.8 for h in range(24)]
    # 第一天、最後一天通常只收了半天：那天沒收到的時段不能當成「沒發車」，所以不列入
    full = {k: [d for d in v if d not in (folders[0].name, today)] for k, v in out["days"].items()}
    for (route, d), by_day in sorted(starts.items()):
        for kind, share in SHARE.items():
            days = []
            for day in full[kind]:
                kept: list[float] = []
                for m in sorted(by_day.get(day, [])):
                    if not kept or m - kept[-1] >= 1:
                        kept.append(m)
                days.append(kept)
            if len(days) >= 2 and (times := regular_times(days, share)):
                out["starts"].setdefault(route, {}).setdefault(kind, [[], []])[d] = times
    args.out.write_bytes(gzip.compress(json.dumps(out, separators=(",", ":")).encode(), mtime=0))
    print(f"平日 {len(out['days']['w'])} 天、假日 {len(out['days']['h'])} 天；{len(out['starts'])} 條路線有常態發車時刻、"
          f"{len(out['segments'])} 段行車時間；{args.out.stat().st_size // 1024} KB")


if __name__ == "__main__":
    main()
