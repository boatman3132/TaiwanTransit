#!/usr/bin/env python3
"""雙北公車進出站與官方預估到站的長期收集程式。

資料來源是臺北市資料大平臺的公車動態公開檔（https://tcgbusfs.blob.core.windows.net/），
不需要金鑰，也不經過 TDX。只用 Python 標準函式庫，不需要安裝套件。

收集內容（都寫在 DATA_DIR 底下，依台灣日期分資料夾，檔案是 gzip 壓縮的 CSV）：

  events/YYYY-MM-DD/<city>.csv.gz     每台車的進站、離站紀錄（只記狀態有變化的那一筆）
  eta/YYYY-MM-DD/<city>.csv.gz        官方預估到站時間（只記和倒數推算不一致的那一筆，見 README）
  positions/YYYY-MM-DD/<city>.csv.gz  （選用）每台車的位置與車速
  static/<city>-<file>/YYYY-MM-DD.gz  路線、站牌的原始檔；每天檢查，內容有變才存新版本
  meta/fetches/YYYY-MM-DD.csv.gz      每次下載的結果，用來找出資料缺口
  meta/heartbeat.json                 健康檢查用

用法：
  python collector.py           開始收集
  python collector.py health    健康檢查（Docker HEALTHCHECK 用）
  python collector.py stats     列出每天收了多少筆
"""

from __future__ import annotations

import csv
import gzip
import hashlib
import io
import json
import os
import signal
import sys
import threading
import time
import urllib.error
import urllib.request
from dataclasses import dataclass, field
from datetime import datetime, timedelta, timezone
from pathlib import Path

# conditions.py 和這支程式放在同一個資料夾
sys.path.insert(0, str(Path(__file__).resolve().parent))
from conditions import Conditions  # noqa: E402

# 台灣沒有日光節約時間，直接用固定的 UTC+8，不需要 tzdata
TAIPEI = timezone(timedelta(hours=8))
BASE_URL = "https://tcgbusfs.blob.core.windows.net"


def env_float(name: str, default: float) -> float:
    value = os.environ.get(name, "").strip()
    return float(value) if value else default


DATA_DIR = Path(os.environ.get("DATA_DIR", "./data"))
# 城市代碼 → 公開檔的資料夾
CITY_FOLDERS = {"taipei": "blobbus", "newtaipei": "ntpcbus"}
CITIES = [c.strip() for c in os.environ.get("CITIES", "taipei,newtaipei").split(",") if c.strip() in CITY_FOLDERS]
# 進出站多久抓一次（秒）。公開檔每 5 秒更新；每台車的狀態約 1 成在 10 秒內又變，抓太慢會漏
EVENT_INTERVAL = env_float("EVENT_INTERVAL", 5)
# 官方預估多久抓一次（秒）
ETA_INTERVAL = env_float("ETA_INTERVAL", 60)
# 官方預估和「上一筆照時間倒數」相差超過幾秒才記下來
ETA_TOLERANCE = env_float("ETA_TOLERANCE", 30)
# 每隔多久（秒）把每個站的官方預估完整記一次，避免倒數推算的誤差累積
ETA_KEYFRAME = env_float("ETA_KEYFRAME", 3600)
# 公車位置多久抓一次（秒）；0 表示不收（資料量大很多）
POSITION_INTERVAL = env_float("POSITION_INTERVAL", 0)
# 多久把記憶體裡的資料寫進磁碟一次（秒）：寫得少，硬碟比較能休息
FLUSH_INTERVAL = env_float("FLUSH_INTERVAL", 300)
# 外部條件多久抓一次（秒）；0 表示不收
# 天氣（Open-Meteo，不用金鑰）：資料每 15 分鐘更新
WEATHER_INTERVAL = env_float("WEATHER_INTERVAL", 900)
# 臺北市道路車速（車輛偵測器）：約每分鐘更新
TRAFFIC_INTERVAL = env_float("TRAFFIC_INTERVAL", 60)
# 停班停課
CLOSURE_INTERVAL = env_float("CLOSURE_INTERVAL", 1800)
# 行政機關辦公日曆（國定假日、補班）
CALENDAR_INTERVAL = env_float("CALENDAR_INTERVAL", 86400)
# 中央氣象署實測資料：要先到 https://opendata.cwa.gov.tw 免費註冊取得授權碼，填在 CWA_API_KEY 才會收
CWA_API_KEY = os.environ.get("CWA_API_KEY", "").strip()
CWA_INTERVAL = env_float("CWA_INTERVAL", 600)
# 每天存一份的靜態檔
STATIC_FILES = ["GetRoute", "GetStop", "GetStopLocation", "GetBusShape"]
USER_AGENT = "bus-collector/1.0 (personal research)"

EVENT_COLUMNS = ["data_time", "fetched_at", "bus_id", "route_id", "go_back", "stop_id", "on_stop",
                 "duty_status", "bus_status", "car_type", "provider_id"]
ETA_COLUMNS = ["fetched_at", "update_time", "route_id", "go_back", "stop_id", "estimate", "keyframe"]
POSITION_COLUMNS = ["data_time", "fetched_at", "bus_id", "route_id", "go_back", "lat", "lon", "speed", "azimuth",
                    "duty_status", "bus_status"]
FETCH_COLUMNS = ["fetched_at", "city", "file", "ok", "rows", "written", "update_time", "seconds", "error"]


def now_taipei() -> datetime:
    return datetime.now(TAIPEI)


def stamp(t: datetime) -> str:
    return t.strftime("%Y-%m-%dT%H:%M:%S")


def log(message: str) -> None:
    print(f"{stamp(now_taipei())} {message}", flush=True)


class Fetcher:
    """下載公開檔；記住 Last-Modified，沒更新就不重新下載。"""

    def __init__(self) -> None:
        self.last_modified: dict[str, str] = {}

    def get(self, folder: str, name: str, conditional: bool = True) -> bytes | None:
        """回傳解壓前的 gzip 內容；檔案沒變時回傳 None。"""
        url = f"{BASE_URL}/{folder}/{name}.gz"
        request = urllib.request.Request(url, headers={"User-Agent": USER_AGENT})
        if conditional and url in self.last_modified:
            request.add_header("If-Modified-Since", self.last_modified[url])
        try:
            with urllib.request.urlopen(request, timeout=30) as response:
                body = response.read()
                if modified := response.headers.get("Last-Modified"):
                    self.last_modified[url] = modified
                return body
        except urllib.error.HTTPError as error:
            if error.code == 304:
                return None
            raise


def decode(body: bytes) -> dict:
    return json.loads(gzip.decompress(body).decode("utf-8-sig"))


@dataclass
class Buffer:
    """某個種類、某天、某個城市還沒寫進磁碟的資料。"""
    path: Path
    # None 表示一行一筆的 JSON（.jsonl.gz）
    columns: list[str] | None
    rows: list = field(default_factory=list)


class Writer:
    """把資料暫存在記憶體，定時以「追加一段 gzip」的方式寫進當天的檔案。

    gzip 允許多段接在一起，`zcat`、Python 的 gzip、pandas 都能直接讀成一個檔。
    """

    def __init__(self, root: Path) -> None:
        self.root = root
        self.buffers: dict[Path, Buffer] = {}
        self.written: dict[str, int] = {}
        # 公車資料和外部條件在不同執行緒收集，共用這個寫入器
        self.lock = threading.Lock()

    def add(self, kind: str, day: str, name: str, columns: list[str], rows: list[list]) -> None:
        self._add(self.root / kind / day / f"{name}.csv.gz", kind, columns, rows)

    def add_lines(self, kind: str, day: str, lines: list[str]) -> None:
        """一行一筆 JSON，存成 <kind>/<day>.jsonl.gz。"""
        self._add(self.root / kind / f"{day}.jsonl.gz", kind, None, lines)

    def _add(self, path: Path, kind: str, columns: list[str] | None, rows: list) -> None:
        if not rows:
            return
        with self.lock:
            buffer = self.buffers.setdefault(path, Buffer(path, columns))
            buffer.rows.extend(rows)
            self.written[kind] = self.written.get(kind, 0) + len(rows)

    def flush(self) -> None:
        with self.lock:
            self._flush()

    def _flush(self) -> None:
        for path, buffer in list(self.buffers.items()):
            if not buffer.rows:
                continue
            text = io.StringIO()
            if buffer.columns is None:
                text.write("".join(line + "\n" for line in buffer.rows))
            else:
                out = csv.writer(text, lineterminator="\n")
                if not path.exists():
                    out.writerow(buffer.columns)
                out.writerows(buffer.rows)
            path.parent.mkdir(parents=True, exist_ok=True)
            # 一次寫完整段 gzip，再 fsync：就算之後被強制關機，已經寫進去的部分也是完整的
            with open(path, "ab") as f:
                f.write(gzip.compress(text.getvalue().encode("utf-8")))
                f.flush()
                os.fsync(f.fileno())
            buffer.rows.clear()
        # 已經換日的檔案不會再寫了
        today = now_taipei().strftime("%Y-%m-%d")
        for path in [p for p, b in self.buffers.items() if not b.rows and today not in str(p)]:
            del self.buffers[path]

    def take_counts(self) -> dict[str, int]:
        with self.lock:
            counts, self.written = self.written, {}
        return counts


class Collector:
    def __init__(self) -> None:
        self.fetcher = Fetcher()
        self.writer = Writer(DATA_DIR)
        self.conditions = Conditions(self.writer, DATA_DIR, CWA_API_KEY)
        # (city, BusID) → 最後記下的進出站狀態
        self.bus_state: dict[tuple[str, str], tuple] = {}
        # (city, BusID) → 最後記下的位置資料時間
        self.position_time: dict[tuple[str, str], str] = {}
        # (city, RouteID, GoBack, StopID) → (最後記下的預估秒數, 記下的時間)
        # (city, RouteID, StopID) → (最後記下的預估秒數, 記下的時間, GoBack)
        self.eta_state: dict[tuple, tuple[int, float, str]] = {}
        self.eta_keyframe_at = 0.0
        self.static_day = ""
        self.last_ok: dict[str, float] = {}
        self.failures = 0
        self.failing: set[str] = set()
        self.running = True

    # MARK: 各種資料

    def collect_events(self, city: str, fetched: datetime) -> tuple[int, int, str]:
        body = self.fetcher.get(CITY_FOLDERS[city], "GetBusEvent")
        if body is None:
            return 0, 0, ""
        data = decode(body)
        rows = []
        for bus in data.get("BusInfo", []):
            key = (city, str(bus.get("BusID", "")))
            state = (bus.get("RouteID"), bus.get("GoBack"), bus.get("StopID"), bus.get("CarOnStop"))
            if self.bus_state.get(key) == state:
                continue
            self.bus_state[key] = state
            rows.append([bus.get("DataTime"), stamp(fetched), key[1], bus.get("RouteID"), bus.get("GoBack"),
                         bus.get("StopID"), bus.get("CarOnStop"), bus.get("DutyStatus"), bus.get("BusStatus"),
                         bus.get("CarType"), bus.get("ProviderID")])
        self.writer.add("events", fetched.strftime("%Y-%m-%d"), city, EVENT_COLUMNS, rows)
        return len(data.get("BusInfo", [])), len(rows), update_time(data)

    def collect_positions(self, city: str, fetched: datetime) -> tuple[int, int, str]:
        body = self.fetcher.get(CITY_FOLDERS[city], "GetBusData")
        if body is None:
            return 0, 0, ""
        data = decode(body)
        rows = []
        for bus in data.get("BusInfo", []):
            key = (city, str(bus.get("BusID", "")))
            if self.position_time.get(key) == bus.get("DataTime"):
                continue
            self.position_time[key] = bus.get("DataTime")
            rows.append([bus.get("DataTime"), stamp(fetched), key[1], bus.get("RouteID"), bus.get("GoBack"),
                         bus.get("Latitude"), bus.get("Longitude"), bus.get("Speed"), bus.get("Azimuth"),
                         bus.get("DutyStatus"), bus.get("BusStatus")])
        self.writer.add("positions", fetched.strftime("%Y-%m-%d"), city, POSITION_COLUMNS, rows)
        return len(data.get("BusInfo", [])), len(rows), update_time(data)

    def collect_eta(self, city: str, fetched: datetime, keyframe: bool) -> tuple[int, int, str]:
        # 預估每次都要看（倒數會變），不用條件式下載
        body = self.fetcher.get(CITY_FOLDERS[city], "GetEstimateTime", conditional=False)
        data = decode(body)
        updated = update_time(data)
        now = fetched.timestamp()
        rows = []
        for stop in data.get("BusInfo", []):
            try:
                estimate = int(stop.get("EstimateTime"))
            except (TypeError, ValueError):
                continue
            # 每個路線、站牌只有一筆；GoBack 是「預估的那台車目前在哪個方向」，會隨車子改變，不能當成索引的一部分
            key = (city, stop.get("RouteID"), stop.get("StopID"))
            go_back = stop.get("GoBack")
            previous = self.eta_state.get(key)
            if not keyframe and previous is not None:
                old, at, old_go_back = previous
                if go_back != old_go_back:
                    pass  # 換成另一個方向的車：一定要記
                elif estimate < 0 or old < 0:
                    # 負數是狀態代碼（尚未發車、末班已過等）：代碼一樣就不記
                    if estimate == old:
                        continue
                elif abs(estimate - (old - (now - at))) <= ETA_TOLERANCE:
                    continue
            self.eta_state[key] = (estimate, now, go_back)
            rows.append([stamp(fetched), updated, key[1], go_back, key[2], estimate, 1 if keyframe else 0])
        self.writer.add("eta", fetched.strftime("%Y-%m-%d"), city, ETA_COLUMNS, rows)
        return len(data.get("BusInfo", [])), len(rows), updated

    def collect_static(self, fetched: datetime) -> None:
        day = fetched.strftime("%Y-%m-%d")
        if day == self.static_day:
            return
        ok = True
        for city in CITIES:
            for name in STATIC_FILES:
                # 每個檔一個資料夾，檔名是「從哪天開始是這個版本」；內容和上一版一樣就不存
                folder = DATA_DIR / "static" / f"{city}-{name}"
                path = folder / f"{day}.gz"
                if path.exists():
                    continue
                started = time.monotonic()
                try:
                    body = self.fetcher.get(CITY_FOLDERS[city], name, conditional=False)
                    versions = sorted(folder.glob("*.gz")) if folder.exists() else []
                    changed = not versions or content_hash(body) != content_hash(versions[-1].read_bytes())
                    if changed:
                        folder.mkdir(parents=True, exist_ok=True)
                        temporary = path.with_suffix(".tmp")
                        temporary.write_bytes(body)
                        temporary.replace(path)
                    self.record_fetch(fetched, city, name, True, 0, int(changed), "", started, "")
                except Exception as error:  # noqa: BLE001 — 下次再試
                    ok = False
                    self.record_fetch(fetched, city, name, False, 0, 0, "", started, describe(error))
        if ok:
            self.static_day = day

    # MARK: 主迴圈

    def record_fetch(self, fetched: datetime, city: str, name: str, ok: bool, rows: int, written: int,
                     updated: str, started: float, error: str) -> None:
        seconds = round(time.monotonic() - started, 2)
        self.writer.add("meta/fetches", "", fetched.strftime("%Y-%m-%d"), FETCH_COLUMNS,
                        [[stamp(fetched), city, name, int(ok), rows, written, updated, seconds, error]])
        key = f"{city}/{name}"
        if ok:
            self.last_ok[key] = time.time()
            if key in self.failing:
                self.failing.discard(key)
                log(f"恢復正常 {city} {name}")
        else:
            self.failures += 1
            # 連續失敗只在第一次記一行，網路斷線時才不會洗版
            if key not in self.failing:
                self.failing.add(key)
                log(f"下載失敗 {city} {name}：{error}")

    def run_task(self, name: str, task) -> None:
        for city in CITIES:
            fetched = now_taipei()
            started = time.monotonic()
            try:
                rows, written, updated = task(city, fetched)
                self.record_fetch(fetched, city, name, True, rows, written, updated, started, "")
            except Exception as error:  # noqa: BLE001 — 網路或資料暫時出問題：記下來，下一輪再試
                self.record_fetch(fetched, city, name, False, 0, 0, "", started, describe(error))

    def write_heartbeat(self) -> None:
        path = DATA_DIR / "meta" / "heartbeat.json"
        path.parent.mkdir(parents=True, exist_ok=True)
        temporary = path.with_suffix(".tmp")
        temporary.write_text(json.dumps({
            "time": time.time(),
            "last_ok": dict(self.last_ok),
            "event_interval": EVENT_INTERVAL,
        }, ensure_ascii=False))
        temporary.replace(path)

    def stop(self, *_) -> None:
        self.running = False

    def run_single(self, name: str, task) -> None:
        fetched = now_taipei()
        started = time.monotonic()
        try:
            result = task(fetched)
            # 中央氣象署一次抓好幾個資料集，各記一筆
            for dataset, rows, written, updated in (result if isinstance(result, list) else [(name, *result)]):
                self.record_fetch(fetched, "area", dataset, True, rows, written, updated, started, "")
        except Exception as error:  # noqa: BLE001 — 下一輪再試
            self.record_fetch(fetched, "area", name, False, 0, 0, "", started, describe(error))

    def run_conditions(self) -> None:
        """外部條件放在另一個執行緒：網站慢的時候，不會拖到每 5 秒一次的進出站資料。"""
        tasks = [
            ("open-meteo", WEATHER_INTERVAL, self.conditions.weather),
            ("taipei-vd", TRAFFIC_INTERVAL, self.conditions.traffic),
            ("closures", CLOSURE_INTERVAL, self.conditions.closures),
            ("calendar", CALENDAR_INTERVAL, self.conditions.calendar),
        ]
        if CWA_API_KEY:
            tasks.append(("cwa", CWA_INTERVAL, self.conditions.cwa))
        tasks = [t for t in tasks if t[1] > 0]
        due = {name: 0.0 for name, _, _ in tasks}
        while self.running and tasks:
            for name, interval, task in tasks:
                if time.monotonic() >= due[name]:
                    due[name] = time.monotonic() + interval
                    self.run_single(name, task)
            wait = min(due.values()) - time.monotonic()
            while self.running and wait > 0:
                time.sleep(min(wait, 1))
                wait -= 1

    def run(self) -> None:
        signal.signal(signal.SIGTERM, self.stop)
        signal.signal(signal.SIGINT, self.stop)
        DATA_DIR.mkdir(parents=True, exist_ok=True)
        log(f"開始收集：城市 {', '.join(CITIES)}；進出站每 {EVENT_INTERVAL:g} 秒、官方預估每 {ETA_INTERVAL:g} 秒、"
            f"位置{'每 %g 秒' % POSITION_INTERVAL if POSITION_INTERVAL > 0 else '不收'}；資料夾 {DATA_DIR.resolve()}")
        log("外部條件：天氣" + (f"每 {WEATHER_INTERVAL:g} 秒" if WEATHER_INTERVAL > 0 else "不收")
            + "、臺北市道路車速" + (f"每 {TRAFFIC_INTERVAL:g} 秒" if TRAFFIC_INTERVAL > 0 else "不收")
            + "、停班停課" + (f"每 {CLOSURE_INTERVAL:g} 秒" if CLOSURE_INTERVAL > 0 else "不收")
            + "、中央氣象署" + (f"每 {CWA_INTERVAL:g} 秒" if CWA_API_KEY and CWA_INTERVAL > 0 else "不收（沒有設定 CWA_API_KEY）"))
        conditions = threading.Thread(target=self.run_conditions, name="conditions", daemon=True)
        conditions.start()
        next_event = next_eta = next_position = 0.0
        next_flush = time.monotonic() + FLUSH_INTERVAL
        next_report = time.monotonic() + 3600
        while self.running:
            now = time.monotonic()
            if now >= next_event:
                next_event = now + EVENT_INTERVAL
                self.run_task("GetBusEvent", self.collect_events)
            if now >= next_eta:
                next_eta = now + ETA_INTERVAL
                keyframe = time.time() - self.eta_keyframe_at >= ETA_KEYFRAME
                self.run_task("GetEstimateTime", lambda city, t: self.collect_eta(city, t, keyframe))
                if keyframe:
                    self.eta_keyframe_at = time.time()
                self.collect_static(now_taipei())
            if POSITION_INTERVAL > 0 and now >= next_position:
                next_position = now + POSITION_INTERVAL
                self.run_task("GetBusData", self.collect_positions)
            if now >= next_flush:
                next_flush = now + FLUSH_INTERVAL
                self.flush()
            if now >= next_report:
                next_report = now + 3600
                counts = self.writer.take_counts()
                summary = "、".join(f"{k} {v:,} 筆" for k, v in sorted(counts.items()) if k != "meta/fetches")
                log(f"過去一小時：{summary or '沒有新資料'}；下載失敗 {self.failures} 次")
                self.failures = 0
            self.write_heartbeat()
            upcoming = [next_event, next_eta, next_flush] + ([next_position] if POSITION_INTERVAL > 0 else [])
            wait = min(upcoming) - time.monotonic()
            # 分段等待，收到停止訊號時能快一點結束
            while self.running and wait > 0:
                time.sleep(min(wait, 1))
                wait -= 1
        conditions.join(timeout=20)
        self.flush()
        log("已停止，資料都寫進磁碟了")

    def flush(self) -> None:
        try:
            self.writer.flush()
        except OSError as error:
            log(f"寫入磁碟失敗：{error}")


def update_time(data: dict) -> str:
    return str(data.get("EssentialInfo", {}).get("UpdateTime", ""))


def content_hash(body: bytes) -> str:
    """只比資料本身，不比檔頭的更新時間。"""
    data = decode(body)
    if isinstance(data, dict):
        data = data.get("BusInfo", data)
    return hashlib.sha256(json.dumps(data, sort_keys=True, ensure_ascii=False).encode()).hexdigest()


def describe(error: Exception) -> str:
    return f"{type(error).__name__}: {error}"[:200]


# MARK: 指令


def health() -> int:
    """心跳兩分鐘內更新過、而且進出站資料最近有下載成功，才算健康。"""
    try:
        beat = json.loads((DATA_DIR / "meta" / "heartbeat.json").read_text())
    except (OSError, ValueError):
        print("找不到心跳檔")
        return 1
    now = time.time()
    if now - beat.get("time", 0) > 120:
        print("收集程式沒有回應")
        return 1
    limit = max(beat.get("event_interval", EVENT_INTERVAL) * 6, 120)
    stale = [k for k, t in beat.get("last_ok", {}).items() if k.endswith("GetBusEvent") and now - t > limit]
    if stale or not any(k.endswith("GetBusEvent") for k in beat.get("last_ok", {})):
        print("進出站資料下載失敗：" + ("、".join(stale) or "還沒成功過"))
        return 1
    print("正常")
    return 0


def stats() -> int:
    """列出每天每種資料各有幾筆、多大。"""
    groups: dict[tuple[str, str], list[str]] = {}
    for file in sorted(DATA_DIR.rglob("*.gz")):
        parts = file.relative_to(DATA_DIR).parts
        if parts[0] in ("static", "meta"):
            continue
        name = file.name.removesuffix(".gz").removesuffix(".csv").removesuffix(".jsonl")
        # <種類>/<日期>/<城市>.csv.gz，或 <種類>/<日期>.csv.gz、.jsonl.gz
        if len(parts) >= 3 and parts[-2][:4].isdigit():
            kind, day, label = "/".join(parts[:-2]), parts[-2], name
        else:
            kind, day, label = "/".join(parts[:-1]), name, ""
        with gzip.open(file, "rt", encoding="utf-8") as f:
            count = sum(1 for _ in f) - (1 if file.name.endswith(".csv.gz") else 0)
        size = file.stat().st_size / 1e6
        groups.setdefault((kind, day), []).append(f"{label + ' ' if label else ''}{count:,} 筆 {size:.1f} MB")
    current = ""
    for (kind, day), items in sorted(groups.items()):
        if kind != current:
            print(f"[{kind}]")
            current = kind
        print(f"  {day}：" + "、".join(items))
    return 0


if __name__ == "__main__":
    command = sys.argv[1] if len(sys.argv) > 1 else "run"
    if command == "health":
        sys.exit(health())
    if command == "stats":
        sys.exit(stats())
    Collector().run()
