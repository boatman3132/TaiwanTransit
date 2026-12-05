#!/usr/bin/env python3
"""全台捷運、臺鐵、高鐵站體與出口匯入程式：產生 App 的 `TaiwanTransit/Resources/station_exits.json`。

資料來源（依優先順序）：
1. 出口位置：交通部 TDX「軌道站點出口」（StationExit，官方，需要 TDX 金鑰）
2. 出口位置備援：OpenStreetMap 的捷運／車站出入口（railway=subway_entrance、railway=train_station_entrance）
   ——TDX 沒有資料的車站才用，也拿來跟 TDX 互相比對
3. 月台方向與長度：App 內建的路線線型（metro_network.json、tra_network.json、thsr_network.json），
   取車站附近路線的走向，長度依各系統的列車長度估計。App 依這個方向畫站體（見 `StationExitPlan`）
4. 人工修正：`overrides.json`（重新匯入不會被蓋掉）

TDX 金鑰：環境變數 `TDX_CLIENT_ID`、`TDX_CLIENT_SECRET`，或放在同資料夾的 `tdx.env`（已排除在 git 外）：
    TDX_CLIENT_ID=...
    TDX_CLIENT_SECRET=...
沒有金鑰時只用 OpenStreetMap（臺鐵、高鐵幾乎沒有出口資料）。

下載的原始資料存在 `cache/`，重跑時直接用；加 `--refresh` 重新下載。
執行完會寫出 `report.md`：各系統涵蓋率、沒有出口的車站、離車站太遠被丟掉的出口、TDX 與 OSM 位置差很多的出口。

只用 Python 標準函式庫。
    python3 tools/station-exits/build_station_exits.py [--refresh] [--no-tdx] [--no-osm]
"""

from __future__ import annotations

import argparse
import json
import math
import os
import re
import sys
import time
import urllib.error
import urllib.parse
import urllib.request
from dataclasses import dataclass, field
from pathlib import Path

HERE = Path(__file__).resolve().parent
ROOT = HERE.parents[1]
RESOURCES = ROOT / "TaiwanTransit" / "Resources"
OUTPUT = RESOURCES / "station_exits.json"
CACHE = HERE / "cache"
REPORT = HERE / "report.md"
OVERRIDES = HERE / "overrides.json"

USER_AGENT = "station-exits-importer/1.0"
TDX_TOKEN_URL = "https://tdx.transportdata.tw/auth/realms/TDXConnect/protocol/openid-connect/token"
TDX_API = "https://tdx.transportdata.tw/api/"
OVERPASS_URLS = ["https://overpass-api.de/api/interpreter", "https://overpass.private.coffee/api/interpreter"]

# 出口離車站點超過這個距離（公尺）視為資料有誤，不收
MAX_EXIT_DISTANCE = {"metro": 400.0, "TRA": 600.0, "THSR": 700.0}
# OSM 出入口離最近車站超過這個距離就不歸給任何車站
OSM_ASSIGN_DISTANCE = 300.0
# TDX 與 OSM 同一個出口差超過這個距離就列在報告上
COMPARE_WARN_DISTANCE = 40.0

# 月台長度（公尺）：依列車長度估計。App 畫站體時大廳至少涵蓋月台，再延伸到出口
PLATFORM_LENGTH = {
    ("TRTC", "BR"): 60,   # 文湖線 4 節（2 組）
    ("TRTC", "Y"): 70,    # 環狀線 4 節
    ("TRTC", "LB"): 50,   # 三鶯線 3 節
    ("TRTC", "V"): 35,    # 淡海輕軌
    ("TRTC", "K"): 35,    # 安坑輕軌
    ("TRTC", None): 141,  # 高運量 6 節
    ("TYMC", None): 90,
    ("TMRT", None): 45,
    ("KRTC", "C"): 35,    # 環狀輕軌
    ("KRTC", None): 66,   # 3 節
    ("TRA", "major"): 300,
    ("TRA", None): 200,
    ("THSR", None): 315,  # 12 節
}

# 捷運各路網在 TDX 的營運單位代碼
METRO_OPERATORS = ["TRTC", "NTMC", "KRTC", "KLRT", "TYMC", "TMRT"]


# MARK: - 幾何（以某點為原點的平面公尺座標，台灣範圍誤差可忽略）

M_PER_LAT = 110_540.0


def m_per_lon(lat: float) -> float:
    return 111_320.0 * math.cos(math.radians(lat))


def to_xy(p, origin):
    return ((p[1] - origin[1]) * m_per_lon(origin[0]), (p[0] - origin[0]) * M_PER_LAT)


def to_latlon(v, origin):
    return (origin[0] + v[1] / M_PER_LAT, origin[1] + v[0] / m_per_lon(origin[0]))


def distance(a, b) -> float:
    x, y = to_xy(b, a)
    return math.hypot(x, y)


def nearest_on_polyline(p, polyline):
    """回傳 (距離, 最近點, 走向單位向量)；走向取最近點前後各約 40 公尺的連線（路線轉彎時比單一線段穩定）"""
    best = None
    for i in range(len(polyline) - 1):
        a = to_xy(polyline[i], p)
        b = to_xy(polyline[i + 1], p)
        dx, dy = b[0] - a[0], b[1] - a[1]
        l2 = dx * dx + dy * dy
        t = 0.0 if l2 == 0 else max(0.0, min(1.0, -(a[0] * dx + a[1] * dy) / l2))
        q = (a[0] + t * dx, a[1] + t * dy)
        d = math.hypot(*q)
        if best is None or d < best[0]:
            best = (d, i, t, q)
    if best is None:
        return None
    d, i, t, q = best
    # 沿線往前後走約 40 公尺取走向
    def walk(direction: int, length: float):
        pos = q
        idx = i + (1 if direction > 0 else 0)
        remaining = length
        while 0 <= idx < len(polyline):
            nxt = to_xy(polyline[idx], p)
            seg = math.hypot(nxt[0] - pos[0], nxt[1] - pos[1])
            if seg >= remaining and seg > 0:
                r = remaining / seg
                return (pos[0] + (nxt[0] - pos[0]) * r, pos[1] + (nxt[1] - pos[1]) * r)
            remaining -= seg
            pos = nxt
            idx += direction
        return pos
    ahead, behind = walk(1, 40), walk(-1, 40)
    vx, vy = ahead[0] - behind[0], ahead[1] - behind[1]
    n = math.hypot(vx, vy)
    if n < 1:
        a = to_xy(polyline[i], p)
        b = to_xy(polyline[i + 1], p)
        vx, vy = b[0] - a[0], b[1] - a[1]
        n = math.hypot(vx, vy)
        if n == 0:
            return None
    return d, to_latlon(q, p), (vx / n, vy / n)


# MARK: - App 內建的車站與路線

@dataclass
class Station:
    key: str                  # "系統|站名"（同 App 的 StationExits.key）
    system: str               # 捷運路網 ID（TRTC…）、TRA、THSR
    kind: str                 # metro / TRA / THSR
    name: str
    point: tuple              # 車站點（lat, lon）
    tdx_ids: set = field(default_factory=set)   # {(營運單位, StationID)}
    lines: list = field(default_factory=list)   # [(polyline 們, 月台長度)]
    platforms: list = field(default_factory=list)
    exits: list = field(default_factory=list)
    exit_source: str = ""


def load_stations() -> dict[str, Station]:
    stations: dict[str, Station] = {}

    metro = json.loads((RESOURCES / "metro_network.json").read_text())
    for system in metro["systems"]:
        by_id = {s["id"]: s for s in system["stations"]}
        groups: dict[str, list] = {}
        for s in system["stations"]:
            groups.setdefault(s["name"], []).append(s)
        for name, members in groups.items():
            lat = sum(m["lat"] for m in members) / len(members)
            lon = sum(m["lon"] for m in members) / len(members)
            key = f"{system['id']}|{name}"
            st = Station(key, system["id"], "metro", name, (lat, lon))
            st.tdx_ids = {(m["tdxOperator"], m["code"]) for m in members}
            ids = {m["id"] for m in members}
            for line in system["lines"]:
                if not any(sid in ids for branch in line["branches"] for sid in branch):
                    continue
                length = PLATFORM_LENGTH.get((system["id"], line["id"]), PLATFORM_LENGTH[(system["id"], None)])
                # 月台以這條線上的那個車站為準
                member = next((by_id[sid] for branch in line["branches"] for sid in branch if sid in ids), members[0])
                st.lines.append((line["path"], length, (member["lat"], member["lon"])))
            stations[key] = st

    tra = json.loads((RESOURCES / "tra_network.json").read_text())
    tra_paths = [seg for line in tra["lines"] for seg in line["path"]]
    for s in tra["stations"]:
        key = f"TRA|{s['name']}"
        point = (s.get("dlat", s["lat"]), s.get("dlon", s["lon"]))
        st = Station(key, "TRA", "TRA", s["name"], point)
        st.tdx_ids = {("TRA", s["id"])}
        length = PLATFORM_LENGTH[("TRA", "major" if s.get("major") else None)]
        st.lines.append((tra_paths, length, (s["lat"], s["lon"])))
        stations[key] = st

    thsr = json.loads((RESOURCES / "thsr_network.json").read_text())
    thsr_paths = [[(p[0], p[1]) for p in seg] for seg in thsr["path"]]
    for s in thsr["stations"]:
        key = f"THSR|{s['name']}"
        st = Station(key, "THSR", "THSR", s["name"], (s["lat"], s["lon"]))
        st.tdx_ids = {("THSR", s["id"])}
        st.lines.append((thsr_paths, PLATFORM_LENGTH[("THSR", None)], (s["lat"], s["lon"])))
        stations[key] = st
    return stations


def build_platforms(st: Station):
    """每條經過車站的路線一個月台：車站投影到路線上的點，沿路線走向前後各半個月台長。
    同一個車站有兩條方向幾乎相同的路線（同月台轉乘、平行的月台）時只留一個。"""
    result = []
    directions = []
    for paths, length, near in st.lines:
        best = None
        for seg in paths:
            if len(seg) < 2:
                continue
            r = nearest_on_polyline(near, seg)
            if r and (best is None or r[0] < best[0]):
                best = r
        if best is None or best[0] > 120:
            continue
        _, center, (ux, uy) = best
        if any(abs(ux * dx + uy * dy) > math.cos(math.radians(20)) for dx, dy in directions):
            continue
        directions.append((ux, uy))
        half = length / 2
        a = to_latlon((-ux * half, -uy * half), center)
        b = to_latlon((ux * half, uy * half), center)
        result.append([[round(a[0], 6), round(a[1], 6)], [round(b[0], 6), round(b[1], 6)]])
    st.platforms = result


# MARK: - 出口編號

CODE = re.compile(r"^[A-Za-z]?\d{1,2}[A-Za-z]?$")
FULLWIDTH = str.maketrans("０１２３４５６７８９ＡＢＣＤＥＦＭ", "0123456789ABCDEFM")


def exit_ref(name: str | None, exit_id: str | None) -> str | None:
    """地圖上顯示的出口編號：「出口1」「1號出口」「M3出口」→「1」「M3」；
    不是編號的（臺鐵「前站」「後站出口」）照原名、去掉括號裡的說明"""
    for raw in (name, exit_id):
        if not raw:
            continue
        s = raw.translate(FULLWIDTH).strip()
        s = re.sub(r"[（(].*?[)）]", "", s).strip()
        core = re.sub(r"(第|號|号|出入口|出口|入口|Exit|exit|\s)", "", s)
        if CODE.match(core):
            return core.upper()
        # 「西門捷運站5號出口」這種前面帶站名的
        m = re.search(r"([A-Za-z]?\d{1,2}[A-Za-z]?)\s*(?:號|号)?\s*(?:出入口|出口)", s) \
            or re.search(r"(?:出入口|出口)\s*([A-Za-z]?\d{1,2}[A-Za-z]?)$", s)
        if m:
            return m.group(1).upper()
        if raw is name and s:
            return s
    return None


def metro_exit_ref_ok(ref: str) -> bool:
    """OSM 的捷運站出入口只收編號：沒編號的（「大門」「後門」「天橋」）多半是旁邊建築的門；
    前面帶英文字母的只收台北車站的 M，其他（Y、K、R、Z…）是地下街的出口"""
    return bool(CODE.match(ref)) and (not ref[0].isalpha() or ref[0] == "M")


# MARK: - 下載

def load_env_file():
    env = HERE / "tdx.env"
    if not env.exists():
        return
    for line in env.read_text().splitlines():
        if "=" in line and not line.strip().startswith("#"):
            k, v = line.split("=", 1)
            os.environ.setdefault(k.strip(), v.strip())


def http(url, data=None, headers=None, timeout=120):
    req = urllib.request.Request(url, data=data, headers={"User-Agent": USER_AGENT, **(headers or {})})
    with urllib.request.urlopen(req, timeout=timeout) as resp:
        return resp.read()


def cached(name: str, refresh: bool, fetch):
    CACHE.mkdir(exist_ok=True)
    path = CACHE / name
    if path.exists() and not refresh:
        return json.loads(path.read_text())
    data = fetch()
    if data is not None:
        path.write_text(json.dumps(data, ensure_ascii=False))
    return data


def tdx_token() -> str | None:
    cid, secret = os.environ.get("TDX_CLIENT_ID"), os.environ.get("TDX_CLIENT_SECRET")
    if not cid or not secret:
        return None
    body = urllib.parse.urlencode({"grant_type": "client_credentials", "client_id": cid, "client_secret": secret}).encode()
    raw = http(TDX_TOKEN_URL, data=body, headers={"Content-Type": "application/x-www-form-urlencoded"})
    return json.loads(raw)["access_token"]


def tdx_get(path: str, token: str):
    url = TDX_API + path + ("&" if "?" in path else "?") + "%24format=JSON"
    for attempt in range(5):
        try:
            raw = http(url, headers={"Authorization": f"Bearer {token}", "Accept-Encoding": "identity"})
            data = json.loads(raw)
            # v3 的回應包一層（例如 {"StationExits": [...]}）：取裡面的陣列
            if isinstance(data, dict):
                lists = [v for v in data.values() if isinstance(v, list)]
                data = lists[0] if lists else []
            return data
        except urllib.error.HTTPError as e:
            if e.code == 429:
                time.sleep(2 * (attempt + 1))
                continue
            if e.code == 404:
                print(f"  TDX 沒有這個資料：{path}（404）")
                return []
            raise
    raise RuntimeError(f"TDX 一直回 429：{path}")


def fetch_tdx_exits(refresh: bool) -> list[dict] | None:
    token = None
    def get_token():
        nonlocal token
        if token is None:
            token = tdx_token()
        return token
    sources = [(op, f"basic/v2/Rail/Metro/StationExit/{op}") for op in METRO_OPERATORS]
    sources += [("TRA", "basic/v3/Rail/TRA/StationExit"), ("THSR", "basic/v2/Rail/THSR/StationExit")]
    result = []
    any_data = False
    for op, path in sources:
        name = f"tdx_{op}.json"
        if not (CACHE / name).exists() or refresh:
            if get_token() is None:
                print("  沒有 TDX 金鑰（TDX_CLIENT_ID / TDX_CLIENT_SECRET），略過 TDX")
                return None
        rows = cached(name, refresh, lambda: (time.sleep(0.3), tdx_get(path, get_token()))[1])
        print(f"  TDX {op}: {len(rows or [])} 筆")
        any_data = any_data or bool(rows)
        for r in rows or []:
            r["_operator"] = op
            result.append(r)
    return result if any_data or result else []


OVERPASS_QUERY = """
[out:json][timeout:180];
area["ISO3166-1"="TW"]->.tw;
(
  node["railway"="subway_entrance"](area.tw);
  node["railway"="train_station_entrance"](area.tw);
);
out body;
"""


def fetch_osm_entrances(refresh: bool) -> list[dict]:
    def fetch():
        body = urllib.parse.urlencode({"data": OVERPASS_QUERY}).encode()
        wait = 15
        for attempt in range(6):
            for url in OVERPASS_URLS:
                try:
                    raw = http(url, data=body, timeout=200)
                    if raw[:1] == b"{":
                        return json.loads(raw)["elements"]
                except (urllib.error.URLError, TimeoutError, json.JSONDecodeError) as e:
                    print(f"  Overpass {url} 失敗：{e}")
            print(f"  Overpass 忙碌，{wait} 秒後重試")
            time.sleep(wait)
            wait *= 2
        raise RuntimeError("Overpass 一直忙碌，稍後再跑")
    rows = cached("osm_entrances.json", refresh, fetch)
    print(f"  OSM 出入口：{len(rows)} 個")
    return rows


# MARK: - 合併

def import_tra_snapshot(path: Path):
    """以臺鐵站碼匯入 StationExit v3 快照，只更新內建資料的臺鐵出口。"""
    snapshot = json.loads(path.read_text())
    bundled = json.loads(OUTPUT.read_text())
    station_rows = {(s["system"], s["name"]): s for s in bundled["stations"]}
    tra_stations = {sid: st for st in load_stations().values() if st.kind == "TRA" for _, sid in st.tdx_ids}
    imported_stations = set()
    imported_exits = 0
    for group in snapshot["StationExits"]:
        sid = group["StationID"]
        st = tra_stations.get(sid)
        if st is None:
            print(f"  內建路網無站碼 {sid}：{group['StationName']['Zh_tw']}（{len(group['Exits'])} 個出口）")
            continue
        if sid in imported_stations:
            raise ValueError(f"快照有重複的站碼：{sid}")
        used_refs = set()
        for record in group["Exits"]:
            pos = record["ExitPosition"]
            lat, lon = pos["PositionLat"], pos["PositionLon"]
            if not (21 <= lat <= 27 and 118 <= lon <= 123
                    and distance(st.point, (lat, lon)) <= MAX_EXIT_DISTANCE["TRA"]):
                raise ValueError(f"臺鐵 {sid} 出口座標超出合理範圍：{record['ExitID']}")
            ref = (record.get("ExitName") or {}).get("Zh_tw", "").strip() or "出口"
            label = ref
            suffix = 2
            while label in used_refs:
                label = f"{ref} {suffix}"
                suffix += 1
            used_refs.add(label)
            exit_data = {"ref": label, "lat": lat, "lon": lon}
            if record.get("LocationDescription"):
                exit_data["to"] = record["LocationDescription"]
            st.exits.append(exit_data)
        if not st.exits:
            continue
        key = ("TRA", st.name)
        if key not in station_rows:
            build_platforms(st)
            station_rows[key] = {"system": "TRA", "name": st.name, "platforms": st.platforms}
        station_rows[key]["exits"] = st.exits
        imported_stations.add(sid)
        imported_exits += len(st.exits)

    if not imported_stations:
        raise ValueError("快照沒有可匯入的臺鐵出口")
    source = "交通部 TDX 運輸資料流通服務（臺鐵 StationExit v3）"
    sources = bundled["source"].split("；")
    if source not in sources:
        sources.append(source)
    rows = sorted(station_rows.values(), key=lambda s: (
        1 if s["system"] == "TRA" else 2 if s["system"] == "THSR" else 0,
        s["system"], s["name"]))
    lines = [json.dumps(s, ensure_ascii=False, separators=(",", ":")) for s in rows]
    OUTPUT.write_text('{"source":' + json.dumps("；".join(sources), ensure_ascii=False) + ',"stations":[\n'
                      + ",\n".join(lines) + "\n]}\n")
    print(f"臺鐵：匯入 {len(imported_stations)} 站、{imported_exits} 個出口，來源更新 {snapshot.get('SrcUpdateTime')}")


TRTC_OFFICIAL_SOURCE = "臺北大眾捷運股份有限公司「臺北捷運車站出入口座標」（政府資料開放授權）"


def import_trtc_official(path: Path):
    """以北捷公布的「臺北捷運車站出入口座標」CSV 整站換掉內建資料的北捷出口。

    CSV 有的車站，出口以官方為準（多的、少的、位置都照官方）；官方只有一個出口的站編號是 0，
    App 顯示為「出口」。overrides.json 有整站出口的站（套圖過的）不動，exitPatches 照樣套上。"""
    raw = path.read_bytes()
    for enc in ("utf-8-sig", "big5hkscs"):
        try:
            text = raw.decode(enc)
            break
        except UnicodeDecodeError:
            continue
    else:
        raise ValueError(f"{path} 不是 UTF-8 也不是 Big5")
    import csv
    rows = list(csv.DictReader(text.splitlines()))

    stations = {st.name: st for st in load_stations().values() if st.system == "TRTC"}
    overrides = json.loads(OVERRIDES.read_text()) if OVERRIDES.exists() else {}
    bundled = json.loads(OUTPUT.read_text())
    station_rows = {(s["system"], s["name"]): s for s in bundled["stations"]}

    official: dict[str, list] = {}
    unknown = set()
    for r in rows:
        label = r["出入口名稱"].strip()
        m = re.match(r"(.+?)站?(?:出入口|出口)", label) or re.match(r"(台北車站)M\d+$", label)
        name = m.group(1) if m else label
        st = stations.get(name)
        if st is None:
            unknown.add(name)
            continue
        ref = r["出入口編號"].strip().upper()
        ref = "出口" if ref == "0" else ref
        lat, lon = float(r["緯度"]), float(r["經度"])
        if distance(st.point, (lat, lon)) > MAX_EXIT_DISTANCE["metro"]:
            raise ValueError(f"北捷 {name} 出口 {ref} 離車站 {distance(st.point, (lat, lon)):.0f} 公尺")
        exits = official.setdefault(name, [])
        if any(e["ref"] == ref for e in exits):
            raise ValueError(f"北捷 {name} 出口 {ref} 重複")
        exits.append({"ref": ref, "lat": round(lat, 6), "lon": round(lon, 6)})

    changed, added = [], []
    for name, exits in official.items():
        st = stations[name]
        o = overrides.get(st.key, {})
        if "exits" in o or o.get("skip"):
            continue
        if patches := o.get("exitPatches"):
            by_ref = {e["ref"]: e for e in exits}
            by_ref.update((p["ref"], p) for p in patches)
            exits = list(by_ref.values())
        exits.sort(key=lambda e: (not CODE.match(e["ref"]), int(re.sub(r"\D", "", e["ref"]) or 0), e["ref"]))
        key = ("TRTC", name)
        if key not in station_rows:
            st.exits = exits
            build_platforms(st)
            station_rows[key] = {"system": "TRTC", "name": name, "platforms": st.platforms}
            added.append(name)
        elif station_rows[key]["exits"] != exits:
            before = sorted(e["ref"] for e in station_rows[key]["exits"])
            after = sorted(e["ref"] for e in exits)
            changed.append(f"{name}（{'、'.join(before)} → {'、'.join(after)}）" if before != after else name)
        station_rows[key]["exits"] = exits

    sources = bundled["source"].split("；")
    if TRTC_OFFICIAL_SOURCE not in sources:
        sources.append(TRTC_OFFICIAL_SOURCE)
    rows_out = sorted(station_rows.values(), key=lambda s: (
        1 if s["system"] == "TRA" else 2 if s["system"] == "THSR" else 0,
        s["system"], s["name"]))
    lines = [json.dumps(s, ensure_ascii=False, separators=(",", ":")) for s in rows_out]
    OUTPUT.write_text('{"source":' + json.dumps("；".join(sources), ensure_ascii=False) + ',"stations":[\n'
                      + ",\n".join(lines) + "\n]}\n")
    print(f"北捷官方：{len(official)} 站、{sum(len(v) for v in official.values())} 個出口")
    print(f"  新增 {len(added)} 站：" + "、".join(added))
    print(f"  更新 {len(changed)} 站：" + "、".join(changed))
    if unknown:
        print("  App 路網沒有這些站：" + "、".join(sorted(unknown)))


def main():
    ap = argparse.ArgumentParser(description=__doc__, formatter_class=argparse.RawDescriptionHelpFormatter)
    ap.add_argument("--refresh", action="store_true", help="重新下載（不用 cache/）")
    ap.add_argument("--no-tdx", action="store_true", help="不用 TDX")
    ap.add_argument("--no-osm", action="store_true", help="不用 OpenStreetMap")
    ap.add_argument("--tra-snapshot", type=Path, help="匯入臺鐵 StationExit v3 原始 JSON，只更新臺鐵出口")
    ap.add_argument("--trtc-official", type=Path, help="匯入北捷「臺北捷運車站出入口座標」CSV，只更新北捷出口")
    args = ap.parse_args()
    if args.trtc_official:
        import_trtc_official(args.trtc_official)
        return
    if args.tra_snapshot:
        import_tra_snapshot(args.tra_snapshot)
        return
    load_env_file()

    stations = load_stations()
    print(f"App 內建車站：{len(stations)} 個")

    by_tdx_id = {}
    for st in stations.values():
        for tid in st.tdx_ids:
            by_tdx_id[tid] = st

    report = {"dropped": [], "compare": [], "unmatched_tdx": [], "dup": []}

    def add_exit(st: Station, exit: dict, source: str):
        limit = MAX_EXIT_DISTANCE["metro" if st.kind == "metro" else st.kind]
        d = distance(st.point, (exit["lat"], exit["lon"]))
        if d > limit:
            report["dropped"].append(f"{st.key} 出口 {exit['ref']}（{source}）離車站 {d:.0f} 公尺")
            return False
        same = next((e for e in st.exits if e["ref"] == exit["ref"]), None)
        if same:
            # 同一個編號有好幾個點（同一個出口的樓梯、電梯分開標）：留離車站近的
            if distance(st.point, (exit["lat"], exit["lon"])) < distance(st.point, (same["lat"], same["lon"])):
                same.update(exit)
            report["dup"].append(f"{st.key} 出口 {exit['ref']}（{source}）有多個位置，留離車站近的")
            return True
        st.exits.append(exit)
        return True

    # 1. TDX
    tdx_rows = None if args.no_tdx else fetch_tdx_exits(args.refresh)
    if tdx_rows:
        for r in tdx_rows:
            op = r["_operator"]
            sid = r.get("StationID")
            st = by_tdx_id.get((op, sid))
            if st is None and op in ("NTMC", "KLRT", "TRTC", "KRTC"):
                # 同一個路網、不同營運單位代碼（例如新北捷運的站放在台北捷運的路網裡）
                st = next((v for (o, i), v in by_tdx_id.items() if i == sid and v.kind == "metro"), None)
            pos = r.get("ExitPosition") or {}
            lat, lon = pos.get("PositionLat"), pos.get("PositionLon")
            name = (r.get("ExitName") or {}).get("Zh_tw") if isinstance(r.get("ExitName"), dict) else r.get("ExitName")
            ref = exit_ref(name, r.get("ExitID"))
            if st is None or lat is None or lon is None or not ref:
                sname = (r.get("StationName") or {}).get("Zh_tw", "")
                report["unmatched_tdx"].append(f"{op} {sid} {sname} 出口 {ref or r.get('ExitID')}")
                continue
            if add_exit(st, {"ref": ref, "lat": round(lat, 6), "lon": round(lon, 6)}, "TDX"):
                st.exit_source = "TDX"

    # 2. OSM：TDX 沒有出口的車站才用；有的話拿來比對
    if not args.no_osm:
        osm = fetch_osm_entrances(args.refresh)
        for node in osm:
            tags = node.get("tags", {})
            label = tags.get("name:zh") or tags.get("name") or ""
            # 緊急出口、不開放的、地下街／商場的出入口不是車站出口
            if tags.get("emergency") == "yes" or tags.get("access") == "no" or re.search(r"地下街|商場|商店街", label):
                continue
            ref = exit_ref(tags.get("ref") or label, None) if (tags.get("ref") or label) else None
            if not ref:
                continue
            p = (node["lat"], node["lon"])
            want = "metro" if tags.get("railway") == "subway_entrance" else None
            candidates = [s for s in stations.values() if want is None or s.kind == want]
            # 名稱裡有站名（「西門捷運站5號出口」）：歸給那一站（站名最長的優先，避免「大安」搶走「大安森林公園」）
            named = [s for s in candidates if s.name in label and distance(s.point, p) <= 2 * OSM_ASSIGN_DISTANCE]
            if named:
                longest = max(len(s.name) for s in named)
                st = min((s for s in named if len(s.name) == longest), key=lambda s: distance(s.point, p))
            else:
                st = min(candidates, key=lambda s: distance(s.point, p))
                if distance(st.point, p) > OSM_ASSIGN_DISTANCE:
                    continue
            if st.kind == "metro" and not metro_exit_ref_ok(ref):
                report["dropped"].append(f"{st.key} 出入口「{ref}」（OSM）不是捷運出口編號")
                continue
            exit = {"ref": ref, "lat": round(p[0], 6), "lon": round(p[1], 6)}
            if st.exit_source == "TDX":
                same = next((e for e in st.exits if e["ref"] == ref), None)
                if same and distance((same["lat"], same["lon"]), p) > COMPARE_WARN_DISTANCE:
                    report["compare"].append(
                        f"{st.key} 出口 {ref}：TDX 與 OSM 差 {distance((same['lat'], same['lon']), p):.0f} 公尺")
                continue
            if add_exit(st, exit, "OSM"):
                st.exit_source = "OSM"

    # 3. 月台
    for st in stations.values():
        if st.exits:
            build_platforms(st)

    # 4. 人工修正
    overrides = json.loads(OVERRIDES.read_text()) if OVERRIDES.exists() else {}
    for key, o in overrides.items():
        if key.startswith("_"):
            continue
        st = stations.get(key)
        if st is None:
            print(f"  overrides.json 的 {key} 不在 App 的車站裡，略過")
            continue
        if o.get("skip"):
            st.exits = []
            continue
        if "platforms" in o:
            st.platforms = o["platforms"]
        if "exits" in o:
            st.exits = o["exits"]
            st.exit_source = "北捷" if o.get("planSource") else "人工"

        if patches := o.get("exitPatches"):
            by_ref = {exit["ref"]: exit for exit in st.exits}
            by_ref.update((patch["ref"], patch) for patch in patches)
            st.exits = list(by_ref.values())

    # 5. 寫出
    out = [st for st in stations.values() if st.exits]
    out.sort(key=lambda s: (["metro", "TRA", "THSR"].index(s.kind), s.system, s.name))
    lines = []
    for st in out:
        # 編號的出口依數字排（1、2、M3、10），臺鐵「前站」這類名稱放後面
        exits = sorted(st.exits, key=lambda e: (not CODE.match(e["ref"]), int(re.sub(r"\D", "", e["ref"]) or 0), e["ref"]))
        item = {"system": st.system, "name": st.name, "platforms": st.platforms, "exits": exits}
        override = overrides.get(st.key, {})
        if override.get("footprints"):
            item["footprints"] = override["footprints"]
            item["planSource"] = override["planSource"]
        lines.append(json.dumps(item, ensure_ascii=False, separators=(",", ":")))
    # 路線線型（月台方向）來自 OpenStreetMap，所以一定標註
    sources = ["© OpenStreetMap contributors (ODbL)"]
    if any(overrides.get(s.key, {}).get("footprints") for s in out):
        sources.append("臺北捷運車站位置圖及出入口座標；內政部國土測繪中心臺灣通用電子地圖（套圖參考）")
    if any(s.exit_source == "TDX" for s in out):
        sources.insert(0, "交通部 TDX 運輸資料流通服務")
    for st in out:
        source = overrides.get(st.key, {}).get("exitSource")
        if source and source not in sources:
            sources.append(source)
    OUTPUT.write_text('{"source":' + json.dumps("；".join(sources), ensure_ascii=False) + ',"stations":[\n'
                      + ",\n".join(lines) + "\n]}\n")
    print(f"寫出 {OUTPUT.relative_to(ROOT)}：{len(out)} 個車站、{sum(len(s.exits) for s in out)} 個出口")

    # 6. 報告
    write_report(stations, report, tdx_used=bool(tdx_rows))


def write_report(stations: dict[str, Station], report: dict, tdx_used: bool):
    systems = {}
    for st in stations.values():
        systems.setdefault(st.system, []).append(st)
    md = ["# 車站站體與出口匯入報告", "", f"TDX：{'有用' if tdx_used else '沒有用（沒有金鑰或沒有資料）'}", "",
          "| 系統 | 車站 | 有出口 | 來自 TDX | 來自 OSM | 北捷官方 | 人工 | 沒有出口 |", "|---|---|---|---|---|---|---|---|"]
    for sys_id, sts in systems.items():
        have = [s for s in sts if s.exits]
        md.append(f"| {sys_id} | {len(sts)} | {len(have)} | {sum(s.exit_source == 'TDX' for s in have)} | "
                  f"{sum(s.exit_source == 'OSM' for s in have)} | {sum(s.exit_source == '北捷' for s in have)} | "
                  f"{sum(s.exit_source == '人工' for s in have)} | "
                  f"{len(sts) - len(have)} |")
    md += ["", "## 沒有出口資料的車站", ""]
    for sys_id, sts in systems.items():
        missing = [s.name for s in sts if not s.exits]
        if missing:
            md.append(f"- **{sys_id}**（{len(missing)}）：" + "、".join(missing))
    md += ["", "## 沒有月台方向（找不到附近路線，App 會用出口推方向）", ""]
    md += [f"- {s.key}" for s in stations.values() if s.exits and not s.platforms] or ["（無）"]
    for title, key in [("離車站太遠、沒收的出口", "dropped"), ("TDX 與 OSM 位置差很多的出口（請抽查）", "compare"),
                       ("重複的出口編號", "dup"), ("TDX 對不到 App 車站的出口", "unmatched_tdx")]:
        md += ["", f"## {title}", ""]
        md += [f"- {x}" for x in report[key]] or ["（無）"]
    REPORT.write_text("\n".join(md) + "\n")
    print(f"報告：{REPORT.relative_to(ROOT)}")


if __name__ == "__main__":
    main()
