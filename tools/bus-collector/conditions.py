"""公車以外、可能影響行車速度的外部條件：天氣、道路車速、停班停課、行政機關辦公日曆。

每個收集函式回傳 (總筆數, 實際記下的筆數, 資料本身的更新時間)，和 collector.py 的公車資料一樣記進下載紀錄。

| 資料 | 來源 | 需要金鑰 |
|---|---|---|
| 天氣（溫度、降雨、風速、陣風、能見度等） | Open-Meteo，雙北 18 個點 | 不用 |
| 氣象站、雨量站實測、天氣特報 | 中央氣象署開放資料 | 要（免費註冊，設定 CWA_API_KEY 才收） |
| 臺北市道路各路段車速、流量、佔有率 | 臺北市交控中心車輛偵測器（VD） | 不用 |
| 停班停課 | 行政院人事行政總處 | 不用 |
| 國定假日、補班日 | 政府資料開放平臺「政府行政機關辦公日曆表」 | 不用 |
"""

from __future__ import annotations

import gzip
import hashlib
import html
import json
import re
import urllib.parse
import urllib.request
import xml.etree.ElementTree as ET
from datetime import datetime
from pathlib import Path

USER_AGENT = "bus-collector/1.0 (personal research)"

# 雙北公車主要行經的地區：每個點一個天氣網格
WEATHER_POINTS = [
    ("北投", 25.132, 121.501), ("士林", 25.093, 121.526), ("內湖", 25.083, 121.589),
    ("南港", 25.055, 121.607), ("中山", 25.064, 121.533), ("信義", 25.033, 121.567),
    ("大安", 25.026, 121.543), ("萬華中正", 25.035, 121.500), ("文山", 24.989, 121.570),
    ("汐止", 25.068, 121.658), ("淡水", 25.169, 121.441), ("三重蘆洲", 25.072, 121.488),
    ("新莊", 25.036, 121.433), ("林口", 25.077, 121.391), ("板橋", 25.011, 121.462),
    ("中永和", 25.002, 121.508), ("新店", 24.968, 121.541), ("土城樹林", 24.972, 121.430),
]
OPEN_METEO_FIELDS = ["temperature_2m", "relative_humidity_2m", "apparent_temperature", "precipitation", "rain",
                     "showers", "weather_code", "cloud_cover", "wind_speed_10m", "wind_direction_10m",
                     "wind_gusts_10m", "visibility"]
WEATHER_COLUMNS = ["time", "fetched_at", "point", "lat", "lon"] + OPEN_METEO_FIELDS

VD_URL = "https://tcgbusfs.blob.core.windows.net/blobtisv/GetVD.xml.gz"
VD_COLUMNS = ["exchange_time", "fetched_at", "section_id", "avg_speed", "avg_occupancy", "total_volume", "moe_level"]
VD_SECTION_COLUMNS = ["section_id", "section_name", "start_lon", "start_lat", "end_lon", "end_lat"]

CLOSURE_URL = "https://www.dgpa.gov.tw/typh/daily/nds.html"
CALENDAR_DATASET = "https://data.gov.tw/api/v2/rest/dataset/14718"

CWA_URL = "https://opendata.cwa.gov.tw/api/v1/rest/datastore/{dataset}"
# 氣象站（溫度、風、濕度、天氣現象）、雨量站（10 分鐘、1 小時雨量）、各縣市天氣特報（豪雨、颱風等）
CWA_DATASETS = ["O-A0001-001", "O-A0002-001", "W-C0033-001"]
CWA_COUNTIES = {"臺北市", "新北市", "基隆市", "桃園市"}


def fetch(url: str, timeout: float = 30) -> bytes:
    request = urllib.request.Request(url, headers={"User-Agent": USER_AGENT, "Accept-Encoding": "identity"})
    with urllib.request.urlopen(request, timeout=timeout) as response:
        return response.read()


def stamp(t: datetime) -> str:
    return t.strftime("%Y-%m-%dT%H:%M:%S")


def digest(data) -> str:
    text = data if isinstance(data, str) else json.dumps(data, sort_keys=True, ensure_ascii=False)
    return hashlib.sha256(text.encode()).hexdigest()


class Conditions:
    def __init__(self, writer, root: Path, cwa_key: str = "") -> None:
        self.writer = writer
        self.root = root
        self.cwa_key = cwa_key
        self.weather_time: dict[str, str] = {}
        self.vd_time = ""
        self.vd_sections_hash = ""
        self.closure_hash = ""
        self.cwa_hash: dict[str, str] = {}

    # MARK: Open-Meteo

    def weather(self, fetched: datetime) -> tuple[int, int, str]:
        query = urllib.parse.urlencode({
            "latitude": ",".join(f"{lat}" for _, lat, _ in WEATHER_POINTS),
            "longitude": ",".join(f"{lon}" for _, _, lon in WEATHER_POINTS),
            "current": ",".join(OPEN_METEO_FIELDS),
            "timezone": "Asia/Taipei",
        })
        data = json.loads(fetch(f"https://api.open-meteo.com/v1/forecast?{query}"))
        results = data if isinstance(data, list) else [data]
        rows, latest = [], ""
        for (name, lat, lon), result in zip(WEATHER_POINTS, results):
            current = result.get("current", {})
            time = current.get("time", "")
            latest = max(latest, time)
            # Open-Meteo 每 15 分鐘更新一次：同一個時間的就不重複記
            if not time or self.weather_time.get(name) == time:
                continue
            self.weather_time[name] = time
            rows.append([time, stamp(fetched), name, lat, lon] + [current.get(f) for f in OPEN_METEO_FIELDS])
        self.writer.add("weather/open-meteo", "", fetched.strftime("%Y-%m-%d"), WEATHER_COLUMNS, rows)
        return len(results), len(rows), latest

    # MARK: 中央氣象署（選用）

    def cwa(self, fetched: datetime) -> list[tuple[str, int, int, str]]:
        """每個資料集各回傳一筆 (資料集, 總筆數, 記下的筆數, 更新時間)。只留雙北與鄰近縣市，內容沒變就不記。"""
        results = []
        for dataset in CWA_DATASETS:
            url = CWA_URL.format(dataset=dataset) + "?" + urllib.parse.urlencode(
                {"Authorization": self.cwa_key, "format": "JSON"})
            data = json.loads(fetch(url, timeout=60))
            records = data.get("records", data)
            kept = filter_counties(records)
            count = sum(len(v) for v in kept.values() if isinstance(v, list)) if isinstance(kept, dict) else 0
            h = digest(kept)
            written = 0
            if self.cwa_hash.get(dataset) != h:
                self.cwa_hash[dataset] = h
                line = json.dumps({"fetched_at": stamp(fetched), "records": kept}, ensure_ascii=False)
                self.writer.add_lines(f"weather/cwa-{dataset}", fetched.strftime("%Y-%m-%d"), [line])
                written = 1
            results.append((dataset, count, written, ""))
        return results

    # MARK: 臺北市道路車速（VD）

    def traffic(self, fetched: datetime) -> tuple[int, int, str]:
        root = ET.fromstring(gzip.decompress(fetch(VD_URL)))
        ns = {"vd": "http://www.iii.org.tw/dax/vd"}
        exchange = (root.findtext("vd:ExchangeTime", "", ns) or "").replace("/", "-")
        sections = root.findall(".//vd:SectionData", ns)
        if not exchange or exchange == self.vd_time:
            return len(sections), 0, exchange
        self.vd_time = exchange
        rows, static = [], []
        for s in sections:
            value = lambda tag: (s.findtext(f"vd:{tag}", "", ns) or "").strip()
            rows.append([exchange, stamp(fetched), value("SectionId"), value("AvgSpd"), value("AvgOcc"),
                         value("TotalVol"), value("MOELevel")])
            static.append([value("SectionId"), value("SectionName"), value("StartWgsX"), value("StartWgsY"),
                           value("EndWgsX"), value("EndWgsY")])
        self.writer.add("traffic", fetched.strftime("%Y-%m-%d"), "taipei-vd", VD_COLUMNS, rows)
        # 路段名稱、位置：有變才另外存一份
        static.sort()
        h = digest(static)
        if h != self.vd_sections_hash:
            self.vd_sections_hash = h
            path = self.root / "static" / "taipei-vd-sections" / f"{fetched.strftime('%Y-%m-%d')}.csv.gz"
            if not path.exists() or digest(read_csv_rows(path)) != h:
                write_csv(path, VD_SECTION_COLUMNS, static)
        return len(sections), len(rows), exchange

    # MARK: 停班停課

    def closures(self, fetched: datetime) -> tuple[int, int, str]:
        page = fetch(CLOSURE_URL).decode("utf-8", errors="replace")
        text = re.sub(r"(?is)<script.*?</script>|<style.*?</style>", "", page)
        lines = [l.strip() for l in html.unescape(re.sub(r"<[^>]+>", "\n", text)).splitlines() if l.strip()]
        updated = next((l.split("：", 1)[-1] for l in lines if l.startswith("更新時間")), "")
        # 只留各縣市停班停課的內容（表頭到附註之間），不含每次都會變的更新時間
        start = next((i + 1 for i, l in enumerate(lines) if "是否停止上班上課情形" in l), 0)
        end = next((i for i, l in enumerate(lines) if i >= start and l.startswith("1.")), len(lines))
        body = lines[start:end]
        h = digest("\n".join(body))
        if h == self.closure_hash:
            return len(body), 0, updated
        self.closure_hash = h
        line = json.dumps({"fetched_at": stamp(fetched), "updated": updated, "lines": body}, ensure_ascii=False)
        self.writer.add_lines("closures", fetched.strftime("%Y-%m-%d"), [line])
        return len(body), 1, updated

    # MARK: 行政機關辦公日曆（國定假日、補班）

    def calendar(self, fetched: datetime) -> tuple[int, int, str]:
        """下載今年和明年的辦公日曆，內容有變才存。"""
        meta = json.loads(fetch(CALENDAR_DATASET))
        roc_year = fetched.year - 1911
        saved = total = 0
        for item in meta.get("result", {}).get("distribution", []):
            title = item.get("resourceDescription", "")
            match = re.match(r"(\d+)年", title)
            if not match or int(match.group(1)) < roc_year or "Google" in title:
                continue
            total += 1
            body = fetch(item["resourceDownloadUrl"])
            name = re.sub(r"[^\w()（）.-]", "_", title)
            folder = self.root / "static" / "calendar"
            versions = sorted(folder.glob(f"{name}_*.csv")) if folder.exists() else []
            if versions and versions[-1].read_bytes() == body:
                continue
            folder.mkdir(parents=True, exist_ok=True)
            (folder / f"{name}_{fetched.strftime('%Y-%m-%d')}.csv").write_bytes(body)
            saved += 1
        return total, saved, ""


def filter_counties(records):
    """中央氣象署的資料只留雙北與鄰近縣市；格式和預期不同時整份保留。"""
    if not isinstance(records, dict):
        return records
    kept = {}
    for key, value in records.items():
        if isinstance(value, list) and value and isinstance(value[0], dict):
            def county(item: dict) -> str:
                geo = item.get("GeoInfo") or {}
                return geo.get("CountyName") or item.get("CountyName") or item.get("locationName") or ""
            filtered = [v for v in value if county(v) in CWA_COUNTIES]
            kept[key] = filtered if filtered else value
        else:
            kept[key] = value
    return kept


def read_csv_rows(path: Path) -> list[list[str]]:
    import csv
    with gzip.open(path, "rt", encoding="utf-8") as f:
        return [row for i, row in enumerate(csv.reader(f)) if i > 0]


def write_csv(path: Path, columns: list[str], rows: list[list]) -> None:
    import csv
    import io
    text = io.StringIO()
    out = csv.writer(text, lineterminator="\n")
    out.writerow(columns)
    out.writerows([[str(c) for c in r] for r in rows])
    path.parent.mkdir(parents=True, exist_ok=True)
    temporary = path.with_suffix(".tmp")
    temporary.write_bytes(gzip.compress(text.getvalue().encode("utf-8")))
    temporary.replace(path)
