#!/usr/bin/env python3
"""從 NAS 的收集資料中挑一些出來看：一台公車的進出站、官方預估誤差、道路車速、天氣、停班停課、假日。

用法：python3 peek_samples.py <data 資料夾> [日期 YYYY-MM-DD，預設今天]
只看臺北市的公車資料。透過 SMB 讀取時不經過 Mac 的檔案快取（見 check_collector.py 的 read_fresh）。
"""
import csv, gzip, json, sys
from collections import Counter, defaultdict
from datetime import datetime, timedelta

D = sys.argv[1]
DAY = sys.argv[2] if len(sys.argv) > 2 else datetime.now().strftime("%Y-%m-%d")


import os, fcntl, io


def fresh(path):
    fd = os.open(f"{D}/{path}", os.O_RDONLY); fcntl.fcntl(fd, fcntl.F_NOCACHE, 1)
    chunks = []
    while c := os.read(fd, 1 << 20):
        chunks.append(c)
    os.close(fd)
    return b"".join(chunks)


def text(path):
    return gzip.decompress(fresh(path)).decode("utf-8-sig")


def jload(path):
    return json.loads(text(path))


def rows(path):
    return list(csv.DictReader(io.StringIO(text(path))))


def t(s):
    return datetime.fromisoformat(s.replace("/", "-").replace(" ", "T"))


def latest_static(name):
    """當天或之前最新的靜態檔版本。"""
    versions = sorted(p for p in os.listdir(f"{D}/static/{name}") if p[:10] <= DAY)
    return f"static/{name}/{versions[-1]}"


routes = jload(latest_static("taipei-GetRoute"))["BusInfo"]
route_by_id = {str(r["Id"]): r for r in routes}
stops = {str(s["Id"]): s for s in jload(latest_static("taipei-GetStop"))["BusInfo"]}

print("=" * 70)
print(f"一、資料總覽（臺北市，{DAY}）")
for name, path in [("進出站", f"events/{DAY}/taipei.csv.gz"), ("官方預估", f"eta/{DAY}/taipei.csv.gz"),
                   ("道路車速", f"traffic/{DAY}/taipei-vd.csv.gz"), ("天氣(Open-Meteo)", f"weather/open-meteo/{DAY}.csv.gz")]:
    r = rows(path)
    print(f"  {name:12s} {len(r):>8,} 筆")
ev = rows(f"events/{DAY}/taipei.csv.gz")
print(f"  進出站涵蓋 {len({r['bus_id'] for r in ev}):,} 台車、{len({r['stop_id'] for r in ev}):,} 個站牌")

# 二、一台車的行程
print("=" * 70)
print("二、一台公車的進出站紀錄")
by_bus = defaultdict(list)
for r in ev:
    if r["stop_id"] in stops and r["on_stop"] == "1":
        by_bus[r["bus_id"]].append(r)
# 挑同一條路線、同方向、連續到站最多的車
def run_length(rs):
    rs = sorted(rs, key=lambda r: r["data_time"])
    key = lambda r: (stops[r["stop_id"]]["routeId"], stops[r["stop_id"]]["goBack"])
    return Counter(key(r) for r in rs).most_common(1)[0][1]
bus = max(by_bus, key=lambda b: run_length(by_bus[b]))
recs = sorted((r for r in ev if r["bus_id"] == bus and r["stop_id"] in stops), key=lambda r: (r["data_time"], r["on_stop"] == "0"))
seen = set()
recs = [r for r in recs if not ((k := (r["stop_id"], r["on_stop"], r["data_time"])) in seen or seen.add(k))]
route = route_by_id.get(str(stops[recs[-1]["stop_id"]]["routeId"]), {})
direction = route.get("destinationZh") if stops[recs[-1]["stop_id"]]["goBack"] == "0" else route.get("departureZh")
print(f"  車牌 {bus}，路線 {route.get('nameZh')}（{route.get('departureZh')}－{route.get('destinationZh')}），往{direction}")
print(f"  {'時間':8s}  {'站序':>4s}  {'站名':14s} 狀態  與前一站到站間隔")
last_arrival = None
for r in recs[:24]:
    s = stops[r["stop_id"]]
    gap = ""
    if r["on_stop"] == "1":
        if last_arrival:
            gap = f"{(t(r['data_time']) - last_arrival).total_seconds():.0f} 秒"
        last_arrival = t(r["data_time"])
    print(f"  {r['data_time'][11:]}  {s['seqNo']:>4}  {s['nameZh'][:12]:14s} {'進站' if r['on_stop'] == '1' else '離站'}  {gap}")

# 三、官方預估 vs 實際到站
print("=" * 70)
print("三、官方預估 vs 實際到站（同一台車）")
eta = rows(f"eta/{DAY}/taipei.csv.gz")
first_eta = min(t(r["fetched_at"]) for r in eta)
eta_by_key = defaultdict(list)
for r in eta:
    eta_by_key[(r["route_id"], r["go_back"], r["stop_id"])].append(r)
for v in eta_by_key.values():
    v.sort(key=lambda r: r["fetched_at"])


def predicted_at(key, when):
    """when 那時官方預估幾秒後到站（照倒數還原）。"""
    best = None
    for r in eta_by_key.get(key, []):
        if t(r["fetched_at"]) <= when:
            best = r
        else:
            break
    if not best or int(best["estimate"]) < 0:
        return None
    return int(best["estimate"]) - (when - t(best["fetched_at"])).total_seconds()


arrivals = [r for r in recs if r["on_stop"] == "1"]
print(f"  {'站名':14s} 實際到站   5 分鐘前官方說   10 分鐘前官方說")
for r in arrivals[-8:]:
    s = stops[r["stop_id"]]
    key = (str(s["routeId"]), str(s["goBack"]), r["stop_id"])
    actual = t(r["data_time"])
    cells = []
    for h in (5, 10):
        p = predicted_at(key, actual - timedelta(minutes=h)) if actual - timedelta(minutes=h) >= first_eta else None
        cells.append(f"{p / 60:5.1f} 分（誤差 {(p - h * 60) / 60:+.1f}）" if p is not None else "     （沒資料）     ")
    print(f"  {s['nameZh'][:12]:14s} {r['data_time'][11:]}   {cells[0]}   {cells[1]}")

# 全部到站的整體誤差（同一筆到站可能因程式重啟記了兩次，先去重）
errors = defaultdict(list)
first_eta = min(t(r["fetched_at"]) for r in eta)
seen_arrivals = set()
for r in ev:
    if (k := (r["bus_id"], r["stop_id"], r["data_time"])) in seen_arrivals:
        continue
    seen_arrivals.add(k)
    if r["on_stop"] != "1" or r["stop_id"] not in stops:
        continue
    s = stops[r["stop_id"]]
    key = (str(s["routeId"]), str(s["goBack"]), r["stop_id"])
    actual = t(r["data_time"])
    for h in (3, 5, 10):
        # 那時候要已經有預估紀錄（剛開始收集時沒有）
        if actual - timedelta(minutes=h) < first_eta:
            continue
        p = predicted_at(key, actual - timedelta(minutes=h))
        if p is not None and p >= 0:
            errors[h].append((p - h * 60) / 60)
print("  所有到站事件的整體誤差（官方預估 − 實際，分鐘；正數表示官方說得比較晚）：")
for h, es in sorted(errors.items()):
    es.sort()
    mae = sum(abs(e) for e in es) / len(es)
    print(f"    到站前 {h:>2} 分鐘：{len(es):,} 次，平均絕對誤差 {mae:.1f} 分，中位數 {es[len(es) // 2]:+.1f} 分，"
          f"誤差在 ±1 分內 {sum(abs(e) <= 1 for e in es) / len(es):.0%}")

# 四、道路車速
print("=" * 70)
print("四、臺北市道路車速（最新一筆）")
vd = rows(f"traffic/{DAY}/taipei-vd.csv.gz")
latest = max(r["exchange_time"] for r in vd)
now = [r for r in vd if r["exchange_time"] == latest and float(r["avg_speed"] or -1) > 0]
names = {r["section_id"]: r["section_name"] for r in rows(latest_static("taipei-vd-sections"))}
print(f"  資料時間 {latest[11:]}，{len(now)} 個路段有車速，平均 {sum(float(r['avg_speed']) for r in now) / len(now):.0f} km/h")
print("  最慢的 8 個路段：")
for r in sorted(now, key=lambda r: float(r["avg_speed"]))[:8]:
    print(f"    {names.get(r['section_id'], r['section_id'])[:22]:24s} {float(r['avg_speed']):5.1f} km/h  佔有率 {float(r['avg_occupancy']):4.1f}%")

# 五、天氣
print("=" * 70)
print("五、天氣")
om = rows(f"weather/open-meteo/{DAY}.csv.gz")
latest = max(r["time"] for r in om)
print(f"  Open-Meteo（{latest[11:]}）：")
for r in [r for r in om if r["time"] == latest][:6]:
    print(f"    {r['point']:6s} {r['temperature_2m']}°C 濕度 {r['relative_humidity_2m']}% 雨量 {r['rain']}mm "
          f"風速 {r['wind_speed_10m']} 陣風 {r['wind_gusts_10m']} km/h")


def last_json(path):
    lines = text(path).splitlines()
    return json.loads(lines[-1]), len(lines)


rain, n = last_json(f"weather/cwa-O-A0002-001/{DAY}.jsonl.gz")
st = rain["records"]["Station"]
def val(s, k):
    try:
        return float(s["RainfallElement"][k]["Precipitation"])
    except (KeyError, TypeError, ValueError):
        return -1
wet = sorted(st, key=lambda s: -val(s, "Past1hr"))
print(f"  中央氣象署雨量站（{st[0]['ObsTime']['DateTime'][11:16]}，{len(st)} 站，今天已記 {n} 次）：")
print(f"    過去 1 小時有下雨的站：{sum(val(s, 'Past1hr') > 0 for s in st)} 站；"
      f"過去 24 小時最多：{max(st, key=lambda s: val(s, 'Past24hr'))['StationName']} {max(val(s, 'Past24hr') for s in st)} mm")
wx, n = last_json(f"weather/cwa-O-A0001-001/{DAY}.jsonl.gz")
st = [s for s in wx["records"]["Station"] if s["GeoInfo"]["CountyName"] in ("臺北市", "新北市")]
# -99 表示該站沒有這項觀測
temps = [float(s["WeatherElement"]["AirTemperature"]) for s in st if float(s["WeatherElement"]["AirTemperature"]) > -50]
winds = [(float(s["WeatherElement"]["WindSpeed"]), s["StationName"]) for s in st if float(s["WeatherElement"]["WindSpeed"]) >= 0]
print(f"  中央氣象署氣象站（雙北 {len(st)} 站）：氣溫 {min(temps)}～{max(temps)}°C，最大風速 {max(winds)[1]} {max(winds)[0]} m/s")
for s in [s for s in st if float(s["WeatherElement"]["AirTemperature"]) > -50][:4]:
    w = s["WeatherElement"]
    print(f"    {s['GeoInfo']['TownName']}{s['StationName']}：{w.get('Weather')} {w['AirTemperature']}°C 濕度 {w['RelativeHumidity']}% 風速 {w['WindSpeed']} m/s")
warn, _ = last_json(f"weather/cwa-W-C0033-001/{DAY}.jsonl.gz")
print("  天氣特報：" + "、".join(f"{l['locationName']} {('、'.join(h['info']['phenomena'] for h in l['hazardConditions']['hazards']) or '無')}"
                              for l in warn["records"]["location"]))

# 六、停班停課、日曆
print("=" * 70)
c, _ = last_json(f"closures/{DAY}.jsonl.gz")
print(f"六、停班停課（公告更新 {c['updated']}）：" + " ".join(c["lines"]))
import glob
cal = []
for f in sorted(glob.glob(f"{D}/static/calendar/*.csv")):
    cal += list(csv.DictReader(open(f, encoding="utf-8-sig")))
cal = list({r["西元日期"]: r for r in cal}.values())
cal.sort(key=lambda r: r["西元日期"])
upcoming = [r for r in cal if r["西元日期"] >= DAY.replace("-", "") and r["備註"].strip()][:6]
print("  接下來的國定假日、補班：" + "；".join(f"{r['西元日期'][4:6]}/{r['西元日期'][6:]}（{r['星期']}）{r['備註']}{'放假' if r['是否放假'] == '2' else '上班'}" for r in upcoming))
