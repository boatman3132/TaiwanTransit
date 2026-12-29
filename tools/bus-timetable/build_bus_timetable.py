#!/usr/bin/env python3
"""把 ebus 爬下來的雙北公車時刻表轉成 App 內建的 Shared/Resources/bus_timetable.txt。

用法（只用 Python 標準函式庫）：

  # 1. 錄一段官方預估到站時間，用來算每一段的行車時間（建議涵蓋尖峰一小時以上）
  python3 build_bus_timetable.py sample --minutes 60 --out samples/

  # 2. 歸納實際發車規律和行車時間（資料來自 tools/bus-collector，說明見 history.py）
  python3 history.py --data <收集程式的 data 資料夾>

  # 3. 產生 App 內建檔（ebus_timetable.json 是爬蟲的輸出）
  python3 build_bus_timetable.py build --timetable ~/Desktop/公車時刻表/ebus_timetable.json --samples samples/

  # 只換歷史紀錄算出來的部分（a、b、r，以及修正公告班次），不用爬蟲的檔案。先執行 history.py
  python3 build_bus_timetable.py update

公告班次原本的樣子另外存在 published.json.gz，修正都從那裡重新套用，不會越改越少。
沒有 --samples 時沿用 segment_times.json.gz（上次算好的各段行車時間）。有 history.json.gz 時，行車時間優先用它。

輸出格式：每行一條路線，「路線代碼<TAB>JSON」。代碼是 TDX 的寫法（TPE＝臺北市、NWT＝新北市）。JSON 欄位：

  s  各方向的站牌代碼，第一個是去程、第二個是返程
  t  各方向相鄰兩站的行車秒數（比站牌少一個）
  r  各方向各段在各時段的行車秒數，每個字元一個秒數（encode）：先是第一個時段的每一段，再來第二個時段…，
     平日的時段排完接假日的。空字串＝沒有紀錄，用 t 乘上 #pace
  g  去程終點到返程起點的秒數（同一台車接著開返程）；沒有返程時不存在
  o  各方向起站的站名
  w  平日班次、h  假日班次：
       p  固定班次，每筆 {d:方向, i:從第幾站發車, n:那一站的站名, half:1＝只開單程, w:星期限制, t:[從午夜起算的分鐘數]}
       k  班距，每筆 [時段, 最短, 最長]；時段 p＝尖峰、o＝離峰、a＝全天、數字＝這個時間（分鐘）以後
       f  首班、l  末班（分鐘），只有班距路線才有
       a  歷史紀錄歸納出的常態發車時刻 [去程, 返程]，從午夜起算的分鐘數（從起站開的）
       b  同上，但固定從中途站發車的，格式和 p 一樣
       u  a 裡面平常不一定會開的時刻 [去程, 返程]；p、b 的每一筆也各有自己的 u（unsure）

p 不完全照公告：和實際紀錄對不上的班次已經修正（corrected）。

開頭的 # 行：#date 擷取日期、#holidays 特殊日期、#pace 各小時行車時間是 t 的幾倍（平日 24 個值;假日 24 個值）、
#bands 一天 24 小時各屬於 r 的第幾個時段

為什麼不直接用 fixed_departures.csv：爬蟲把下一段標題開頭的路線號碼也當成時間
（「225班表:2100 2130 225狗狗公車班表:1000」會多出一班 02:25），所以這裡從路線資訊原文重新解析。
"""

from __future__ import annotations

import argparse
import collections
import csv
import gzip
import io
import json
import math
import re
import statistics
import sys
import time
import urllib.request
from datetime import datetime
from pathlib import Path

HERE = Path(__file__).resolve().parent
RESOURCES = HERE.parent.parent / "Shared" / "Resources"
BLOB = "https://tcgbusfs.blob.core.windows.net/"
CITIES = {"TPE": "blobbus", "NWT": "ntpcbus"}
CALENDAR_DATASET = "https://data.gov.tw/api/v2/rest/dataset/14718"

# 行車時間的時段：清晨深夜和離峰的車速差不多，合在一起；尖峰每小時分開
BANDS = [0] * 6 + [1, 2, 3, 4, 4, 4, 4, 5, 5, 5, 6, 7, 8, 9, 9, 10, 10, 10]


PUBLISHED = HERE / "published.json.gz"
UNSURE = 75  # 不到這個比例（%）的日子有車，App 就標示「不一定開」


def published() -> dict:
    """公告的固定班次，還沒依實際紀錄修正：{路線: {w: p 欄位, h: p 欄位}}"""
    return json.loads(gzip.decompress(PUBLISHED.read_bytes())) if PUBLISHED.exists() else {}


def save_published(plans: dict) -> None:
    text = json.dumps(plans, ensure_ascii=False, separators=(",", ":"))
    PUBLISHED.write_bytes(gzip.compress(text.encode(), mtime=0))


def trip_key(item: dict) -> str:
    """一群固定班次（同方向、同一站發車、同樣的星期限制）的代號，fixes 用"""
    return f"{item['d']}.{item.get('i', 0)}.{''.join(map(str, item.get('w', [])))}{'.half' if item.get('half') else ''}"


def corrected(items: list[dict], fixes: dict[str, dict], usual_return: list[int]) -> list[dict]:
    """公告班次套用 history.py 找出的處置（fixes）。`usual_return`：返程的常態發車時刻。

    某個方向的班次全部拿掉時，留一筆沒有時刻的：不然 App 會以為返程沒有班表，改成等去程的車開過來。"""
    def fix(item, m):
        return fixes.get(trip_key(item), {}).get(str(m), "")

    # 反方向的班次搬過去之後，返程就只看這份班表：涵蓋不了平常的返程班次時，只拿掉、不搬
    has_return = any(item["d"] == 1 for item in items)
    moved = [m for item in items if item["d"] == 0 for m in item["t"] if fix(item, m) == "r"]
    covered = sum(any(abs(m - u) <= 10 for m in moved) for u in usual_return)
    move_back = has_return or covered >= 0.8 * len(usual_return)

    groups: dict[str, dict] = {}

    def add(item, m):
        group = groups.setdefault(json.dumps(item, ensure_ascii=False), {**item, "t": []})
        if m is not None and m not in group["t"]:
            group["t"].append(m)

    for item in items:
        base = {k: v for k, v in item.items() if k != "t"}
        opposite = 1 - item["d"]
        for m in item["t"]:
            action = fix(item, m)
            if action == "":
                add(base, m)
            elif isinstance(action, list):
                add({**base, "i": action[0], "n": action[1]}, action[2])
            elif action == "r" and (opposite == 0 or move_back):
                # 反方向本來就公告了這班：不重複
                if not any(x["d"] == opposite and any(abs(m - t) <= 3 for t in x["t"]) for x in items):
                    add({**{k: v for k, v in base.items() if k != "half"}, "d": opposite}, m)
    result = [{**g, "t": sorted(g["t"])} for g in groups.values()]
    result += [{"d": d, "t": []} for d in {item["d"] for item in items} - {g["d"] for g in result}]
    return sorted(result, key=lambda g: (g["d"], g.get("i", 0), g.get("half", 0), g.get("w", [])))


def unsure(times: list[int], odds: dict[str, int]) -> list[int]:
    return [m for m in times if odds.get(str(m), 100) < UNSURE]


def apply_history(entry: dict, key: str, history: dict, plan: dict) -> None:
    """把歷史紀錄算出來的 a、b 和修正過的 p 放進一條路線"""
    for day in "wh":
        if day not in entry:
            continue
        item = entry[day]
        for field in "pabu":
            item.pop(field, None)
        usual = history["starts"].get(key, {}).get(day)
        if plan.get(day):
            fixes = history.get("fixes", {}).get(key, {}).get(day, {})
            item["p"] = corrected(plan[day], fixes, usual[1] if usual else [])
        if usual:
            item["a"] = usual
        if middle := history.get("middle", {}).get(key, {}).get(day):
            item["b"] = [{"d": d, "i": i, "n": name, "t": times} for d, i, name, times in middle]
        odds = history.get("odds", {}).get(key, {}).get(day, {})
        rows = [unsure(times, share) for times, share in zip(usual or [], odds.get("a", []))]
        if any(rows):
            item["u"] = rows
        for field in "pb":
            for trips in item.get(field, []):
                if found := unsure(trips["t"], odds.get(field, {}).get(trip_key(trips), {})):
                    trips["u"] = found


def encode(seconds: float) -> str:
    """5～1500 秒 → 一個字元（等比例分成 90 級，誤差 3% 以內）。App 的 BusTimetable.rideSeconds 是反過來算。"""
    level = round(math.log(min(max(seconds, 5), 1500) / 5) / math.log(300) * 89)
    return chr(35 + level + (level >= 57))  # 從 # 開始，跳過反斜線


# ---------------------------------------------------------------- 下載


def fetch(url: str) -> bytes:
    request = urllib.request.Request(url, headers={"User-Agent": "bus-timetable/1.0 (personal research)"})
    with urllib.request.urlopen(request, timeout=60) as r:  # noqa: S310
        return r.read()


def load_gz(data: bytes) -> list[dict]:
    return json.loads(gzip.decompress(data).decode("utf-8-sig"))["BusInfo"]


def sample(minutes: int, out: Path) -> None:
    out.mkdir(parents=True, exist_ok=True)
    end = time.time() + minutes * 60
    while time.time() < end:
        stamp = datetime.now().strftime("%H%M%S")
        for folder in CITIES.values():
            try:
                (out / f"{folder}-eta-{stamp}.gz").write_bytes(fetch(f"{BLOB}{folder}/GetEstimateTime.gz"))
            except OSError as e:
                print("略過一次：", e, file=sys.stderr)
        time.sleep(60)


# ---------------------------------------------------------------- 班表原文

# 標題可能含空白以外的任何字；時間必須是 4 碼、後面是空白或結尾（「1830~2130」「225狗狗公車」都不是班次）
SCHEDULE = re.compile(r"(\S*?)班表\s*[:：]\s*((?:(?:[01]\d|2[0-4])[0-5]\d(?=[\s；;(（]|$)(?:[(（][^)）]*[)）])?[\s；;]*)+)")
TIME = re.compile(r"(\d{4})(?:[(（]([^)）]*)[)）])?")
WEEKDAYS = {"一": 0, "二": 1, "三": 2, "四": 3, "五": 4, "六": 5, "日": 6}
DAY_LIMIT = re.compile(r"[(（]?(週|星期)([一二三四五六日])(?:(至|~|及|、)(?:週|星期)?([一二三四五六日]))?(?:(至|~)(?:週|星期)?([一二三四五六日]))?[)）]?")


def minutes(text: str) -> int:
    return int(text[:2]) * 60 + int(text[2:])


def day_limit(label: str) -> tuple[str, list[int] | None]:
    """「返程半週一至週四」→（「返程半」, [0,1,2,3]）"""
    days: set[int] = set()

    def take(m: re.Match) -> str:
        a = WEEKDAYS[m.group(2)]
        days.add(a)
        if m.group(4):
            b = WEEKDAYS[m.group(4)]
            if m.group(3) in ("至", "~"):
                days.update(range(a, b + 1))
            else:
                days.add(b)
                if m.group(6):
                    days.update(range(b, WEEKDAYS[m.group(6)] + 1))
        return ""

    rest = DAY_LIMIT.sub(take, label)
    return rest, sorted(days) or None


def split_days(headway_text: str) -> dict[str, str]:
    pieces = re.split(r"(平日|假日)\s*[：:]", headway_text)
    blocks: dict[str, str] = {}
    for k in range(1, len(pieces) - 1, 2):
        key = "w" if pieces[k] == "平日" else "h"
        blocks.setdefault(key, pieces[k + 1].strip())
    return blocks


# ---------------------------------------------------------------- 標題 → 方向與起站


def clean(name: str) -> str:
    return re.sub(r"[()（）\s]", "", name).replace("台", "臺")


def base(name: str) -> str:
    return re.sub(r"[(（].*?[)）]", "", name).replace("台", "臺").strip()


class Route:
    def __init__(self, raw: dict, stops: dict[int, list[tuple[int, int, str, float, float]]]):
        self.name = raw["nameZh"].strip()
        self.departure = (raw.get("departureZh") or "").strip()
        self.destination = (raw.get("destinationZh") or "").strip()
        self.stops = {d: sorted(v) for d, v in stops.items() if d in (0, 1)}

    def locate(self, text: str) -> list[tuple[float, int, int]]:
        """站名出現在哪些位置：(在該方向的相對位置 0～1, 方向, 第幾站)"""
        want = clean(text)
        want_base = base(text)
        found = []
        for d, stops in self.stops.items():
            for i, (_, _, name, _, _) in enumerate(stops):
                have, have_base = clean(name), base(name)
                hit = (have == want or (len(want) >= 2 and want in have) or (len(have) >= 3 and have in want)
                       or (len(want_base) >= 3 and want_base in have_base))
                if hit:
                    found.append((i / max(len(stops) - 1, 1), d, i))
        return sorted(found)

    def heading_to(self, text: str) -> int | None:
        """「往 X」是哪個方向"""
        text = base(text).replace("內科", "內湖科技園區") or text
        if text and self.destination and (text in self.destination or self.destination in text):
            return 0
        if text and self.departure and (text in self.departure or self.departure in text):
            return 1
        ends = [f for f in self.locate(text) if f[0] >= 0.5]
        return ends[-1][1] if ends else None

    def start_at(self, text: str) -> tuple[int, int] | None:
        """從 X 發車：方向與第幾站（只認路線前段的站，後段的是終點）"""
        starts = [f for f in self.locate(text) if f[0] <= 0.35]
        return (starts[0][1], starts[0][2]) if starts else None


# 行駛內容不同的班次，不是全部的班次
VARIANT = re.compile(r"繞|經|延|未進|狗狗|寵物|台北港")

# 標題只寫業者時不是站名（「306(三重)班表」）
OPERATORS = re.compile(r"[(（]((大都會|三重|光華|中興|首都|北客|基客|大南|欣欣|東南|大有|指南|新北)[、]?)+[)）]")


def interpret(label: str, route: Route, opposite: bool = False) -> tuple[int, int, bool] | None:
    """班表標題 →（方向, 從第幾站發車, 是否只開單程）。看不出方向就當成從去程起站發車；回 None 表示不採用。
    `opposite`：同一天另有標題已確定是去程起站，這個標題又是對不上站名的地名時，當成從對面發車。"""
    text = label.strip("；;、")
    for prefix in (route.name, re.sub(r"(區|副|直|夜)$", "", route.name), re.sub(r"[(（].*", "", route.name)):
        if prefix and text.startswith(prefix):
            text = text[len(prefix):]
            break
    text = re.sub(r"^路(?!口)", "", text)
    half = "半" in text
    both = len(route.stops) == 2
    if "返程" in text or text.startswith("反向") or re.match(r"返(?!回)", text) or text.endswith("返") or "(返)" in text:
        return (1, 0, half) if both else None
    if "去程" in text or text.startswith("去") or text.endswith("去") or "(去)" in text:
        return (0, 0, half)
    if re.match(r"往\d", text):  # 「往08:10、09:50…至金山醫院」＝去程
        return (0, 0, False)
    if OPERATORS.fullmatch(text):
        return (0, 0, False)
    m = re.search(r"往([^、0-9\s]+)", text)
    if m:
        d = route.heading_to(m.group(1))
        if d is not None and d in route.stops:
            return (d, 0, both)
        return (0, 0, False)
    inner = (re.search(r"[(（]([^()（）]+?)[-－]([^()（）]+)[)）]", text)
             or re.match(r"([^()（）]+?)[-－至]([^()（）]+)", text))
    if inner:
        a, b = inner.group(1), inner.group(2)
        d = route.heading_to(b) if "內科" not in a else (1 if both else 0)
        start = route.start_at(a)
        if start and (d is None or start[0] == d):
            return (*start, False)
        if d is not None and d in route.stops:
            return (d, 0, False)
        return (0, 0, False)
    if "下午" in text and both and text.startswith(("內快", "內科", "南軟")):
        return (1, 0, True)
    # 「區」開頭而且另有區間車路線：那是區間車的班次，不是這條路線的
    name = re.sub(r"(發車|發半趟|站發.*|發)$", "", text)
    if name and not re.match(r"^(不|經|繞|延|行經|直|副|第|輔助|狗狗|寵物|加班|通勤|平日|假日)", name):
        start = route.start_at(name)
        if start:
            return (*start, half)
        if opposite and both and re.match(r"[^()（）\d]{3,}", name):
            return (1, 0, half)
    return (0, 0, half)


def parse_day(body: str, route: Route, day: str, names: set[str], log, partial: bool) -> list[dict]:
    """`partial`：這天另有公告班距，標題寫「繞駛…」「狗狗公車」的只是其中幾班，不能當成完整班表。"""
    merged: dict[tuple, set[int]] = collections.defaultdict(set)
    found = list(SCHEDULE.finditer(body))
    starts = {m.group(1) for m in found if route.start_at(day_limit(m.group(1))[0][len(route.name):]) == (0, 0)}
    for m in found:
        label, limit = day_limit(m.group(1))
        full = m.group(1)
        # 同一段原文裡附帶了別條路線的班次（941 的原文裡有「941區班表」）
        if full != route.name and full in names:
            continue
        if partial and VARIANT.search(label[len(route.name):] if label.startswith(route.name) else label):
            log(route, day, full, None)
            continue
        parsed = interpret(label, route, opposite=bool(starts - {full}))
        log(route, day, full, parsed)
        if parsed is None:
            continue
        d, i, half = parsed
        if d not in route.stops:
            d, i = 0, 0
        for t in TIME.finditer(m.group(2)):
            _, note = day_limit(t.group(2) or "")
            value = minutes(t.group(1))
            merged[(d, i, half, tuple(note or limit or ()))].add(value)
    result = []
    for (d, i, half, limit), times in sorted(merged.items()):
        # 跨午夜的末幾班（0005）算前一個營運日
        if any(t >= 240 for t in times):
            times = {t + 1440 if t < 180 else t for t in times}
        item: dict = {"d": d, "t": sorted(times)}
        if i:
            item["i"] = i
            item["n"] = route.stops[d][i][2]
        if half:
            item["half"] = 1
        if limit:
            item["w"] = list(limit)
        result.append(item)
    return result


def headways(record: dict, day: str) -> list[list]:
    """班距規則（只用路線資訊文字，不用路線圖 OCR）"""
    codes = {"peak": "p", "offpeak": "o", "all_day": "a"}
    out: list[list] = []
    for h in record["headways"]:
        if h["source"] != "route_info" or h["day_type"] != {"w": "weekday", "h": "holiday"}[day]:
            continue
        period = h["period"]
        if period.startswith("after_"):
            hh, mm = period[6:].split(":")
            code: object = int(hh) * 60 + int(mm)
        elif period in codes:
            code = codes[period]
        else:
            continue
        if any(x[0] == code for x in out):
            continue  # 同時段有多筆時，第一筆是主要的，後面是備註
        out.append([code, h["min_headway_min"], h["max_headway_min"]])
    return out


# ---------------------------------------------------------------- 各段行車時間


def meters(a: tuple[float, float], b: tuple[float, float]) -> float:
    kx = 111_320 * math.cos(math.radians(a[0]))
    return math.hypot((a[1] - b[1]) * kx, (a[0] - b[0]) * 110_540)


def segment_samples(folder: Path, chains: dict[str, list[int]]) -> dict[str, list[list[int]]]:
    """每份預估檔裡，同一台車在相鄰兩站的預估相減＝這一段的行車時間。
    後一站比前一站早表示中間有另一台車，這一段不採用。"""
    result = {key: [[] for _ in range(max(len(c) - 1, 0))] for key, c in chains.items()}
    for path in sorted(folder.glob("*-eta-*.gz")):
        prefix = next(k for k, v in CITIES.items() if path.name.startswith(v))
        try:
            rows = load_gz(path.read_bytes())
        except (OSError, ValueError, EOFError):
            continue
        eta: dict[tuple[str, int], int] = {}
        for e in rows:
            value = int(e["EstimateTime"])
            key = (prefix + str(e["RouteID"]), int(e["StopID"]))
            if value >= 0 and (key not in eta or value < eta[key]):
                eta[key] = value
        for key, chain in chains.items():
            if not key.startswith(prefix):
                continue
            for i in range(len(chain) - 1):
                a, b = eta.get((key, chain[i])), eta.get((key, chain[i + 1]))
                if a is not None and b is not None and 5 <= b - a <= 1500 and a > 0:
                    result[key][i].append(b - a)
    return result


# ---------------------------------------------------------------- 國定假日


def holidays(year: int) -> list[str]:
    """今年與明年「平日放假」「週末補班」的日期：+20261225 放假、-20270206 補班"""
    out = []
    meta = json.loads(fetch(CALENDAR_DATASET))
    for item in meta.get("result", {}).get("distribution", []):
        title = item.get("resourceDescription", "")
        m = re.match(r"(\d+)年", title)
        if not m or int(m.group(1)) + 1911 < year or "Google" in title:
            continue
        body = fetch(item["resourceDownloadUrl"])
        try:
            text = body.decode("utf-8-sig")
        except UnicodeDecodeError:
            text = body.decode("big5", "replace")
        for row in csv.reader(io.StringIO(text)):
            if len(row) < 3 or not re.fullmatch(r"\d{8}", row[0]):
                continue
            weekend = datetime.strptime(row[0], "%Y%m%d").weekday() >= 5
            off = row[2] == "2"
            if off and not weekend:
                out.append("+" + row[0])
            elif not off and weekend:
                out.append("-" + row[0])
    return sorted(set(out), key=lambda x: x[1:])


# ---------------------------------------------------------------- 主程式


def banded(key: str, stops: list[list[int]], times: list[list[int]], history: dict) -> list[str]:
    """一條路線的 r 欄位"""
    result = []
    for d, chain in enumerate(stops):
        ratios = history.get("ratios", {}).get(f"{key}/{d}")
        if not ratios:
            result.append("")
            continue
        columns = [history["rides"].get(f"{key}/{a}-{b}") or "".join(encode(t * r) for r in ratios)
                   for a, b, t in zip(chain, chain[1:], times[d])]
        result.append("".join(c[slot] for slot in range(len(ratios)) for c in columns))
    return result


def update(args) -> None:
    """只把內建檔裡歷史紀錄算出來的部分換成 history.json.gz 裡的，並重新修正公告班次。
    沒有班表的日子（多半是公告停駛）不會因為有歷史紀錄就補上。"""
    history = json.loads(gzip.decompress(Path(args.history).read_bytes()))
    path = Path(args.file)
    plans = published()
    lines, filled = [], 0
    for line in path.read_text(encoding="utf-8").splitlines():
        key, value = line.split("\t", 1)
        if key == "#bands":
            continue
        if key.startswith("#"):
            lines.append(line)
            if key == "#pace":
                lines.append("#bands\t" + ",".join(map(str, BANDS)))
            continue
        entry = json.loads(value)
        rows = banded(key, entry["s"], entry["t"], history)
        filled += any(rows)
        entry = {k: v for k, v in entry.items() if k != "r"}
        apply_history(entry, key, history, plans.get(key, {}))
        if any(rows):
            entry["r"] = rows
        lines.append(f"{key}\t{json.dumps(entry, ensure_ascii=False, separators=(',', ':'))}")
    path.write_text("\n".join(lines) + "\n", encoding="utf-8")
    print(f"{filled} 條路線有各時段行車時間；{path.stat().st_size // 1024} KB")


def build(args) -> None:
    records = {r["route_id"]: r for r in json.loads(Path(args.timetable).expanduser().read_text(encoding="utf-8"))}
    names = {r["route_name"] for r in records.values()}
    routes: dict[str, tuple[Route, dict]] = {}
    static = Path(args.static) if args.static else None
    for prefix, folder in CITIES.items():
        def get(name):
            if static:
                return load_gz((static / f"{folder}-{name}.gz").read_bytes())
            return load_gz(fetch(f"{BLOB}{folder}/{name}.gz"))
        stops: dict[int, dict[int, list]] = collections.defaultdict(lambda: collections.defaultdict(list))
        for s in get("GetStop"):
            stops[s["routeId"]][int(s["goBack"])].append(
                (int(s["seqNo"]), int(s["Id"]), s["nameZh"].strip(), float(s["latitude"]), float(s["longitude"])))
        for r in get("GetRoute"):
            key = f"{prefix}{r['Id']}"
            if key in routes or r["NId"] not in records:
                continue
            route = Route(r, stops[r["Id"]])
            if 0 in route.stops or 1 in route.stops:
                routes[key] = (route, records[r["NId"]])

    # 行車時間：去程、返程串成一條（同一台車繼續開）
    chains = {k: [s[1] for d in sorted(r.stops) for s in r.stops[d]] for k, (r, _) in routes.items()}
    cache = HERE / "segment_times.json.gz"
    if args.samples:
        raw = segment_samples(Path(args.samples), chains)
        known = {}
        for key, segments in raw.items():
            for i, values in enumerate(segments):
                if values:
                    known[f"{key}/{chains[key][i]}-{chains[key][i + 1]}"] = round(statistics.median(values))
        # mtime=0：內容沒變時檔案也不變
        cache.write_bytes(gzip.compress(json.dumps(known, separators=(",", ":")).encode(), mtime=0))
    known = json.loads(gzip.decompress(cache.read_bytes())) if cache.exists() else {}
    source = Path(args.history)
    history = json.loads(gzip.decompress(source.read_bytes())) if source.exists() else {"segments": {}, "starts": {}, "pace": {}}
    known.update(history["segments"])

    labels: list[str] = []

    def log(route, day, full, parsed):
        if full not in (route.name, ""):
            what = "略過" if parsed is None else f"方向{parsed[0]} 第{parsed[1]}站{' 單程' if parsed[2] else ''}"
            ends = {d: f"{v[0][2]}→{v[-1][2]}" for d, v in route.stops.items()}
            labels.append(f"{route.name}\t{day}\t{full}\t{what}\t{ends}")

    lines, stats, plans = [], collections.Counter(), {}
    for key in sorted(routes):
        route, record = routes[key]
        info = record["route_info"]
        dirs = sorted(route.stops)
        speeds = []  # 這條路線實際的「每公尺秒數」，用來補沒有取樣到的路段
        segments: dict[int, list] = {}
        for d in dirs:
            stops = route.stops[d]
            row = []
            for a, b in zip(stops, stops[1:]):
                distance = meters(a[3:], b[3:]) * 1.25  # 直線距離換成路程
                value = known.get(f"{key}/{a[1]}-{b[1]}")
                if value and distance > 50:
                    speeds.append(value / distance)
                row.append((value, distance))
            segments[d] = row
        pace = min(max(statistics.median(speeds), 0.06), 0.40) if len(speeds) >= 3 else 0.2  # 預設 18 公里／小時
        times = []
        for d in dirs:
            row = []
            for value, distance in segments[d]:
                stats["有取樣" if value else "用距離估"] += 1
                row.append(value or max(15, min(round(distance * pace), 1800)))
            times.append(row)
        entry: dict = {"s": [[s[1] for s in route.stops[d]] for d in dirs], "t": times,
                       "o": [route.stops[d][0][2] for d in dirs]}
        if dirs == [1]:
            stats["只有返程，略過"] += 1
            continue
        rows = banded(key, entry["s"], times, history)
        if any(rows):
            entry["r"] = rows
        if len(dirs) == 2:
            entry["g"] = known.get(f"{key}/{route.stops[0][-1][1]}-{route.stops[1][0][1]}", 60)
        blocks = split_days(info.get("info_headway_text", ""))
        has = False
        for day, word in (("w", "weekday"), ("h", "holiday")):
            if info.get(f"info_{word}_suspended"):
                stats[f"{day} 停駛"] += 1
                continue
            item: dict = {}
            gaps = headways(record, day)
            fixed = parse_day(blocks.get(day, ""), route, day, names, log, partial=bool(gaps))
            if fixed:
                item["p"] = fixed
            if gaps:
                item["k"] = gaps
            for field, source in (("f", "first"), ("l", "last")):
                text = info.get(f"info_{word}_{source}", "")
                if re.fullmatch(r"\d\d:\d\d", text) and gaps:
                    value = int(text[:2]) * 60 + int(text[3:])
                    # 00:30 的末班算在前一天的班表裡
                    item[field] = value + 1440 if field == "l" and value < 180 else value
            usual = history["starts"].get(key, {}).get(day)
            if item or usual:
                entry[day] = item
                has = True
                stats[f"{day} {'固定' if fixed else ''}{'班距' if gaps else ''}{'＋歷史' if usual else ''}"] += 1
            else:
                stats[f"{day} 沒有資料"] += 1
        if has:
            plans[key] = {day: entry[day]["p"] for day in "wh" if "p" in entry.get(day, {})}
            apply_history(entry, key, history, plans[key])
            lines.append(f"{key}\t{json.dumps(entry, ensure_ascii=False, separators=(',', ':'))}")

    save_published({k: v for k, v in plans.items() if v})
    days = holidays(datetime.now().year)
    RESOURCES.mkdir(parents=True, exist_ok=True)
    crawled = datetime.fromtimestamp(Path(args.timetable).expanduser().stat().st_mtime).strftime("%Y-%m-%d")
    header = [f"#date\t{crawled}", "#holidays\t" + " ".join(days)]
    if history["pace"]:
        header.append("#pace\t" + ";".join(",".join(map(str, history["pace"][k])) for k in "wh"))
        header.append("#bands\t" + ",".join(map(str, BANDS)))
    (RESOURCES / "bus_timetable.txt").write_text("\n".join(header + lines) + "\n", encoding="utf-8")
    if args.labels:
        Path(args.labels).write_text("\n".join(labels), encoding="utf-8")
    print(f"{len(lines)} 條路線、{len(days)} 個特殊日期")
    for k, v in stats.most_common():
        print(f"  {k}: {v}")


def main() -> None:
    ap = argparse.ArgumentParser(description=__doc__, formatter_class=argparse.RawDescriptionHelpFormatter)
    sub = ap.add_subparsers(dest="command", required=True)
    s = sub.add_parser("sample")
    s.add_argument("--minutes", type=int, default=60)
    s.add_argument("--out", type=Path, default=HERE / "samples")
    b = sub.add_parser("build")
    b.add_argument("--timetable", required=True)
    b.add_argument("--samples")
    b.add_argument("--history", default=str(HERE / "history.json.gz"), help="history.py 的輸出")
    b.add_argument("--static", help="已下載的 GetRoute／GetStop 資料夾（預設直接下載）")
    b.add_argument("--labels", help="把每個班表標題判斷出的方向寫到這個檔案，方便人工檢查")
    r = sub.add_parser("update")
    r.add_argument("--history", default=str(HERE / "history.json.gz"), help="history.py 的輸出")
    r.add_argument("--file", default=str(RESOURCES / "bus_timetable.txt"), help="要更新的內建檔")
    args = ap.parse_args()
    if args.command == "sample":
        sample(args.minutes, args.out)
    elif args.command == "update":
        update(args)
    else:
        build(args)


if __name__ == "__main__":
    main()
