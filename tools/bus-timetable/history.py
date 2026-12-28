#!/usr/bin/env python3
"""從 tools/bus-collector 收集的進出站紀錄，歸納雙北公車實際的發車規律和行車時間，存成 history.json.gz。

  python3 history.py --data /Volumes/homes/<帳號>/公車資料搜集/data

之後執行 build_bus_timetable.py build，就會把結果一起放進 App 內建檔。只讀取收集資料，不會改動。
加 --only rides 只更新各時段行車時間（rides、ratios）、--only starts 只更新常態發車時刻（starts、days），
其他沿用上次的結果；之後執行 build_bus_timetable.py update。

輸出（JSON）：
  days     常態發車時刻用了哪些日期 {w:[平日], h:[週末與假日]}，不含收集中斷的日子
  segments {"路線/站牌-站牌": 秒數}：平日相鄰兩站進站時間差的中位數
  pace     {w:[24 個值], h:[24 個值]}：各小時的行車時間是 segments 的幾倍（所有路線合計）
  rides    {"路線/站牌-站牌": 22 個字元}：這一段在平日 11 個時段（BANDS）、假日 11 個時段各要開幾秒，
           每個字元是一個秒數（encode）
  ratios   {"路線/方向": [22 個值]}：整條路線在各時段是平常的幾倍，補沒有紀錄的路段
  starts   {路線: {w:[去程, 返程], h:[去程, 返程]}}：實際常態發車時刻，從午夜起算的分鐘數
  middle   {路線: {w:[[方向, 第幾站, 站名, [時刻]]], h:…}}：固定從中途站發車的常態時刻（那一站的時間）
  fixes    {路線: {w:{班次群: {公告時刻: 處置}}, h:…}}：和實際對不上的公告班次（check_published）。
           班次群是 trip_key；處置：0 沒在開、"r" 其實是反方向的班次、[第幾站, 站名, 那一站的時刻] 從中途站發車
  odds     {路線: {w:{a:[去程, 返程], p:{班次群: …}, b:{班次群: …}}, h:…}}：每個時刻有幾成（%）的日子真的有車，
           寫成 {時刻: 幾成}，只列不到九成的（odds）。p 是修正過的公告班次、b 是從中途站發車的常態時刻

常態發車時刻：公告只寫「8–12 分一班」的路線，每天實際發車時間其實高度重複。把每天的發車時間疊在一起，
在 ±5 分鐘內夠多天都有車的時刻才算一班（平日要四成的日子，假日要三成、至少兩天）。
這些日子大多不從起站開的，另外記成中途站發車，前面的站才不會等一班不會來的車。

各時段行車時間（banded_rides）：每段取該時段的中位數，紀錄少的往整條路線的倍率靠；中位數加總會比實際短，再補一半回來。
"""

from __future__ import annotations

import argparse
import array
import bisect
import collections
import fcntl
import gzip
import heapq
import json
import math
import os
import statistics
import tempfile
from datetime import datetime
from multiprocessing import Pool
from pathlib import Path

from build_bus_timetable import BANDS, BLOB, CITIES, HERE, corrected, encode, fetch, holidays, load_gz, published, trip_key

COLLECTOR_CITY = {"TPE": "taipei", "NWT": "newtaipei"}
WINDOW = 5           # 分鐘
SHARE = {"w": 0.4, "h": 0.3}
# 這段時間（分鐘）整個城市都該有公車進出站；超過 MAX_GAP 分鐘沒有紀錄，就是那天的收集中斷了
SERVICE = (6 * 60, 22 * 60)
MAX_GAP = 30
RARE = 0.25          # 不到這個比例的日子有車，就當成沒有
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


def load_stops(static: Path | None) -> tuple[dict, dict, dict]:
    """(各路線各方向的站牌代碼, 各城市 (route_id, stop_id) 對到哪條路線的第幾站, 各路線各方向的站名)"""
    chains, positions, names = {}, {}, {}
    for prefix, folder in CITIES.items():
        def get(name):
            return load_gz((static / f"{folder}-{name}.gz").read_bytes() if static else fetch(f"{BLOB}{folder}/{name}.gz"))
        stops: dict = collections.defaultdict(lambda: collections.defaultdict(list))
        for s in get("GetStop"):
            stops[int(s["routeId"])][int(s["goBack"])].append((int(s["seqNo"]), int(s["Id"]), s["nameZh"].strip()))
        routes = get("GetRoute")
        ids = {int(r["Id"]) for r in routes}
        for r in routes:
            route = int(r["Id"])
            # 車輛資料的 RouteID 有時是 pathAttributeId
            alias = {route} | ({int(r["pathAttributeId"])} - ids)
            for d in (0, 1):
                rows = sorted(stops[route].get(d, []))
                chain = [i for _, i, _ in rows]
                if not chain:
                    continue
                chains[(f"{prefix}{route}", d)] = chain
                names[(f"{prefix}{route}", d)] = [n for _, _, n in rows]
                for i, stop in enumerate(chain):
                    for a in alias:
                        positions[(prefix, a, stop)] = (f"{prefix}{route}", d, i)
    return chains, positions, names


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


def longest_gap(day: str, rows: list) -> int:
    """這一天的服務時間內，最長連續幾分鐘沒有任何一台車的進出站紀錄"""
    midnight = datetime.strptime(day, "%Y-%m-%d").timestamp()
    minutes = {int((t - midnight) // 60) for _, _, stops in rows for _, t in stops}
    marks = [SERVICE[0], *sorted(m for m in minutes if SERVICE[0] <= m <= SERVICE[1]), SERVICE[1]]
    return max(b - a for a, b in zip(marks, marks[1:]))


def regular_times(days: list[list[float]], share: float) -> list[tuple[int, list[tuple[int, float]]]]:
    """各天的發車時間 → 常態發車時刻，和各天是哪一班（第幾天, 時間）。
    每次取附近（±WINDOW）最多天都有車的時刻，用掉那些紀錄，直到不夠多天。"""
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
        result.append((round(statistics.median(minutes[j] for j in members)), [(points[j][1], minutes[j]) for j in members]))
        for j in members:
            used[j] = True
        heapq.heappush(heap, (-nearby(center)[0], center))
    return sorted(result)


def first_stop(indices: list[int]) -> int:
    """各天從第幾站開始有紀錄 → 從第幾站發車：夠多天（RARE）都有車的第一站。
    起站的紀錄常常漏掉，只差一站的當成從起站開。"""
    ranked = sorted(indices)
    k = ranked[max(math.ceil(len(ranked) * RARE) - 1, 0)]
    return k if k >= 2 else 0


def trip_starts(stops: list[tuple[int, float]], usual: list[int], midnight: float) -> tuple[float, int, float, float, bool] | None:
    """一趟車 → (換算成起站的發車時間, 從第幾站開始有紀錄, 推算那一站的時間, 那一站的紀錄時間, 換算準不準)，從午夜起算的分鐘數。
    接下來七站都沒有紀錄時（多半是不停那幾站），不知道要開多久，換算不準。"""
    first = stops[0][0]
    if first > len(usual) * 2 / 3:
        return None  # 只剩最後一小段：多半是前面的紀錄漏了
    # 發車時間用最前面四站（起站除外）的進站時間倒推，比起站的離站紀錄可靠
    after = [(i, t - usual[i]) for i, t in stops if i >= 1]
    early = [t for i, t in after if i <= first + 7][:4] or [t for _, t in after][:4]
    minute = (statistics.median(early) - midnight) / 60
    if not 0 <= minute < 1440:
        return None
    return minute, first, minute + usual[first] / 60, (stops[0][1] - midnight) / 60, any(i <= first + 7 for i, _ in after)


def check_published(trips: list[dict], days: dict[int, list[str]], runs: dict) -> dict:
    """一條路線一種日子的公告班次，和實際車次對照 → 對不上的班次怎麼處置（fixes）。

    days  星期幾 → 有完整紀錄的日子
    runs  {(方向, 日期): [trip_starts 的結果]}
    紀錄太少（少於三天，或這個方向大多數日子完全沒有紀錄）就不判斷：分不出是沒開還是沒回報。"""
    result: dict = {}
    for item in trips:
        d, i = item["d"], item.get("i", 0)
        dates = [x for k in item.get("w", range(7)) for x in days.get(k, [])]
        if len(dates) < 3 or sum(bool(runs.get((d, x))) for x in dates) < RARE * len(dates):
            continue
        verdicts = {}
        for m in item["t"]:
            if not 240 <= m <= 1425:
                continue  # 跨午夜的班次記在隔天的紀錄裡
            ran = head = 0
            middle, shifted, opposite = [], [], 0
            for x in dates:
                own = runs.get((d, x), [])
                near = [r for r in own if min(abs(t - m) for t in (r[0], r[2], r[3])) <= 10]
                ran += bool(near)
                head += any(r[1] <= max(i, 1) for r in near)
                late = [r[1] for r in own if r[1] > max(i, 1) and min(abs(r[2] - m), abs(r[3] - m)) <= 6]
                if late:
                    middle.append(min(late))
                if late := [r for r in near if r[1] > max(i, 1)]:
                    shifted.append(min(late, key=lambda r: abs(r[0] - m))[1:3])
                opposite += any(r[1] <= 1 and min(abs(r[0] - m), abs(r[3] - m)) <= 6 for r in runs.get((1 - d, x), []))
            n = len(dates)
            if head >= RARE * n:
                continue
            if len(middle) >= n / 2:
                verdicts[m] = (first_stop(middle), m)
            elif len(shifted) >= n / 2:
                # 公告的是起站的時間，但車從中途站才開始跑：改成那一站平常的時間
                k = first_stop([a for a, _ in shifted])
                verdicts[m] = (k, round(statistics.median(t for a, t in shifted if a == k)))
            elif ran < RARE * n:
                verdicts[m] = "r" if opposite >= n / 2 and not i else 0
        if verdicts:
            result[trip_key(item)] = verdicts
    return result


def odds(d: int, i: int, minutes: list[int], dates: list[str], runs: dict, usual: list[int]) -> dict[str, int]:
    """方向 d 從第 i 站發車的這些時刻，各有幾成的日子前後 10 分鐘內真的有車開過那一站。只列不到九成的。

    看前後 10 分鐘而不是同一班：班次多的路線每天差幾分鐘，乘客還是等得到車，不算不穩定。
    和 check_published 一樣，紀錄太少就不判斷。"""
    if len(dates) < 3 or sum(bool(runs.get((d, x))) for x in dates) < RARE * len(dates):
        return {}
    passing = []  # 各天的車幾點到第 i 站：換算的，和從那一站開時的紀錄時間
    for x in dates:
        rows = [r for r in runs.get((d, x), []) if r[1] <= max(i, 1)]
        passing.append(sorted([r[0] + usual[i] / 60 for r in rows] + [r[3] for r in rows if r[1] == i]))
    result = {}
    for m in minutes:
        if not 240 <= m <= 1425:
            continue
        ran = sum(bisect.bisect_left(row, m - 10) < bisect.bisect_right(row, m + 10) for row in passing)
        if (share := round(ran / len(dates) * 100)) < 90:
            result[str(m)] = share
    return result


def banded_rides(trips: dict[str, list], kinds: dict[str, str], ride: dict, offsets: dict) -> tuple[dict, dict]:
    """(各段在 22 個時段的秒數, 各路線方向在 22 個時段是平常的幾倍)。時段先平日、再假日。"""
    count = max(BANDS) + 1
    samples: dict = collections.defaultdict(lambda: [None] * (count * 2))
    for day, rows in trips.items():
        midnight = datetime.strptime(day, "%Y-%m-%d").timestamp()
        shift = count if kinds[day] == "h" else 0
        for route, d, stops in rows:
            for (i, a), (j, b) in zip(stops, stops[1:]):
                if j == i + 1 and i > 0 and 5 <= b - a <= 1500:
                    slot = shift + BANDS[min(int((a - midnight) // 3600), 23)]
                    cell = samples[(route, d, i)]
                    if cell[slot] is None:
                        cell[slot] = array.array("H")
                    cell[slot].append(round(b - a))
    usual = {(r, d, i): o[i + 1] - o[i] for (r, d), o in offsets.items() for i in range(len(o) - 1)}
    lines = collections.defaultdict(list)
    for r, d, i in samples:
        lines[(r, d)].append(i)
    rides: dict = {k: [0.0] * (count * 2) for k in ride}
    ratios: dict = {k: [0.0] * (count * 2) for k in lines}
    for slot in range(count * 2):
        # 每段：實際秒數合計、照平常要幾秒、筆數
        sums = {k: (sum(c[slot]), usual[k] * len(c[slot]), len(c[slot])) for k, c in samples.items() if c[slot]}
        everywhere = sum(v[0] for v in sums.values()) / max(sum(v[1] for v in sums.values()), 1) or 1.0
        for line, indices in lines.items():
            cells = {i: sums.get((*line, i), (0, 0, 0)) for i in indices}
            actual = sum(c[0] for c in cells.values())
            # 紀錄少的路線往全部路線的倍率靠
            ratio = (actual + everywhere * 20000) / (sum(c[1] for c in cells.values()) + 20000)
            seconds = {}
            for i, (_, _, n) in cells.items():
                middle = statistics.median(samples[(*line, i)][slot]) if n else 0
                seconds[i] = (n * middle + 6 * usual[(*line, i)] * ratio) / (n + 6)
            total = sum(c[2] for c in cells.values())
            missing = (actual + 1) / (sum(seconds[i] * c[2] for i, c in cells.items()) + 1)
            fix = 1 + (min(max(missing, 0.8), 1.3) - 1) * total / (total + 200) / 2
            ratios[line][slot] = ratio
            for i, value in seconds.items():
                if (*line, i) in rides:
                    rides[(*line, i)][slot] = value * fix
    return rides, ratios


def main() -> None:
    ap = argparse.ArgumentParser(description=__doc__, formatter_class=argparse.RawDescriptionHelpFormatter)
    ap.add_argument("--data", type=Path, required=True, help="bus-collector 的 data 資料夾")
    ap.add_argument("--static", type=Path, help="已下載的 GetRoute／GetStop 資料夾（預設直接下載）")
    ap.add_argument("--until", default="9999", help="只用到這一天（YYYY-MM-DD），留後面的日子驗證用")
    ap.add_argument("--only", choices=("rides", "starts"), help="只更新各時段行車時間／常態發車時刻，其他沿用 --out 現有的內容")
    ap.add_argument("--out", type=Path, default=HERE / "history.json.gz")
    args = ap.parse_args()
    global POSITIONS
    chains, POSITIONS, names = load_stops(args.static)

    folders = sorted(p for p in (args.data / "events").iterdir() if p.is_dir() and p.name <= args.until)
    off = {h[1:] for h in holidays(int(folders[0].name[:4])) if h[0] == "+"}
    work = {h[1:] for h in holidays(int(folders[0].name[:4])) if h[0] == "-"}
    kinds = {}
    for p in folders:
        date = p.name.replace("-", "")
        weekend = datetime.strptime(date, "%Y%m%d").weekday() >= 5
        kinds[p.name] = "h" if date in off or (weekend and date not in work) else "w"

    trips: dict[str, list] = collections.defaultdict(list)
    broken: set[tuple[str, str]] = set()  # 收集中斷的 (日期, 城市)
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
            for (day, prefix, _), (_, found) in zip(jobs, pool.imap(extract, jobs)):
                trips[day] += found
                if (gap := longest_gap(day, found)) > MAX_GAP:
                    broken.add((day, prefix))
                    print(f"{day} {prefix} 有 {gap} 分鐘沒有紀錄，不用來歸納發車時刻")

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

    out: dict = {"days": {}, "segments": {}, "pace": {}, "rides": {}, "ratios": {}, "starts": {}, "middle": {}, "fixes": {}, "odds": {}}
    if args.only and args.out.exists():
        out |= json.loads(gzip.decompress(args.out.read_bytes()))

    def save() -> None:
        args.out.write_bytes(gzip.compress(json.dumps(out, separators=(",", ":")).encode(), mtime=0))
        print(f"寫入 {args.out}，{args.out.stat().st_size // 1024} KB")

    if args.only != "starts":
        rides, line_ratios = banded_rides(trips, kinds, ride, offsets)
        out["rides"] = {f"{r}/{chains[(r, d)][i]}-{chains[(r, d)][i + 1]}": "".join(map(encode, v))
                        for (r, d, i), v in sorted(rides.items())}
        out["ratios"] = {f"{r}/{d}": [round(x, 3) for x in v] for (r, d), v in sorted(line_ratios.items())}
        print(f"{len(trips)} 天、{len(rides)} 段各時段行車時間")
    if args.only == "rides":
        save()
        return

    ratios = {"w": collections.defaultdict(list), "h": collections.defaultdict(list)}
    starts: dict = collections.defaultdict(dict)
    for day, rows in trips.items():
        midnight = datetime.strptime(day, "%Y-%m-%d").timestamp()
        for route, d, stops in rows:
            o = offsets[(route, d)]
            middle = [s for s in stops if s[0] >= 1]
            if len(middle) >= 8 and (usual := o[middle[-1][0]] - o[middle[0][0]]) > 300:
                ratios[kinds[day]][int((middle[0][1] - midnight) // 3600)].append((middle[-1][1] - middle[0][1]) / usual)
            if found := trip_starts(stops, o, midnight):
                starts[(route, d)].setdefault(day, []).append(found)

    if not args.only:
        out["segments"] = {f"{route}/{chains[(route, d)][i]}-{chains[(route, d)][i + 1]}": seconds
                           for (route, d, i), seconds in sorted(ride.items())}
        for kind, hours in ratios.items():
            out["pace"][kind] = [round(statistics.median(hours[h]), 2) if len(hours[h]) >= 30 else 0.8 for h in range(24)]
    # 收集中斷的日子（含只收了半天的第一天和今天）：沒收到的時段不能當成「沒發車」，所以不列入
    full = {(prefix, kind): sorted(d for d in trips if kinds[d] == kind and (d, prefix) not in broken)
            for prefix in COLLECTOR_CITY for kind in SHARE}
    out["days"] = {kind: sorted({d for prefix in COLLECTOR_CITY for d in full[(prefix, kind)]}) for kind in SHARE}
    out["starts"], out["middle"], out["fixes"] = {}, {}, {}
    for (route, d), by_day in sorted(starts.items()):
        for kind, share in SHARE.items():
            days, detail, rough = [], [], []
            for day in full[(route[:3], kind)]:
                rough.append([r[0] for r in by_day.get(day, []) if not r[4] and r[1] <= 1])
                kept: list[tuple] = []
                for run in sorted(by_day.get(day, [])):
                    if kept and run[0] - kept[-1][0] < 1:
                        continue
                    if run[4]:
                        kept.append(run)
                # 同一趟車中間斷了紀錄，後半段會變成另一趟：旁邊有從前面開來的車就不算
                heads = [r[0] for r in kept if r[1] <= 5]
                kept = [r for r in kept if r[1] <= 5 or not any(abs(r[0] - m) <= 4 for m in heads)]
                days.append([r[0] for r in kept])
                detail.append({r[0]: r for r in kept})
            if len(days) < 2:
                continue
            times, middle = [], collections.defaultdict(list)
            for minute, members in regular_times(days, share):
                rows = [detail[k][m] for k, m in members]
                i = first_stop([r[1] for r in rows])
                if i == 0:
                    times.append(minute)
                elif sum(any(abs(m - minute) <= 10 for m in row) for row in rough) < RARE * len(days):
                    # 這時候常有從起站開、但換算不準的車，就不算中途站發車
                    usual = offsets[(route, d)][i] / 60
                    middle[i].append(round(statistics.median(r[0] + usual for r in rows if r[1] <= i)))
            if times:
                out["starts"].setdefault(route, {}).setdefault(kind, [[], []])[d] = times
            for i, minutes in sorted(middle.items()):
                out["middle"].setdefault(route, {}).setdefault(kind, []).append([d, i, names[(route, d)][i], sorted(minutes)])

    def weekdays(route: str, kind: str) -> dict[int, list[str]]:
        """星期幾 → 有完整紀錄的日子"""
        days = collections.defaultdict(list)
        for day in full[(route[:3], kind)]:
            weekday = datetime.strptime(day, "%Y-%m-%d").weekday()
            days[6 if kind == "h" and weekday < 5 else weekday].append(day)  # 平日放假當成星期日
        return days

    plans = published()
    for route, plan in plans.items():
        for kind, items in plan.items():
            days = weekdays(route, kind)
            runs = {(d, day): found for d in (0, 1) for day, found in starts.get((route, d), {}).items()}
            for key, verdicts in check_published(items, days, runs).items():
                d = int(key[0])
                out["fixes"].setdefault(route, {}).setdefault(kind, {})[key] = {
                    str(m): [v[0], names[(route, d)][v[0]], v[1]] if isinstance(v, tuple) else v for m, v in verdicts.items()}

    out["odds"] = {}
    for route in sorted({r for r, _ in starts}):
        runs = {(d, day): found for d in (0, 1) for day, found in starts.get((route, d), {}).items()}
        for kind in SHARE:
            days = weekdays(route, kind)
            every = [x for row in days.values() for x in row]
            usual = out["starts"].get(route, {}).get(kind, [[], []])
            trips_p = corrected(plans.get(route, {}).get(kind, []), out["fixes"].get(route, {}).get(kind, {}), usual[1])
            trips_b = [{"d": d, "i": i, "t": t} for d, i, _, t in out["middle"].get(route, {}).get(kind, [])]
            found = {"a": [odds(d, 0, usual[d], every, runs, offsets.get((route, d), [0])) for d in (0, 1)]}
            for field, items in (("p", trips_p), ("b", trips_b)):
                found[field] = {}
                for item in items:
                    dates = [x for k in item.get("w", range(7)) for x in days.get(k, [])]
                    if row := odds(item["d"], item.get("i", 0), item["t"], dates, runs, offsets.get((route, item["d"]), [0])):
                        found[field][trip_key(item)] = row
            if any(found["a"]) or found["p"] or found["b"]:
                out["odds"].setdefault(route, {})[kind] = found
    print(f"平日 {len(out['days']['w'])} 天、假日 {len(out['days']['h'])} 天；{len(out['starts'])} 條路線有常態發車時刻，"
          f"{len(out['middle'])} 條有從中途站發車的，{len(out['fixes'])} 條有對不上的公告班次")
    save()


if __name__ == "__main__":
    main()
