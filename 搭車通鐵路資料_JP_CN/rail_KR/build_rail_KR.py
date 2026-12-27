#!/usr/bin/env python3
"""build_rail_KR.py — 產生搭車通用的南韓鐵路資料檔 rail_KR.json

模式 B（不需要下載檔）：
    python3 -I build_rail_KR.py --mode B --out rail_KR.json
    輸出第一批 3 條高速鐵路（京釜、湖南、水西平澤高速線）的名稱與車站順序；path 為 []、車站座標為 null。
    車站清單只有 Wikipedia（tier 5）一個來源，依規格不能單獨成立，所以全部寫進 rail_KR.unverified.json。

模式 A（需要原始檔）：
    python3 -I build_rail_KR.py --mode A --raw raw --out rail_KR.json --plot map_KR.png
    raw/ 內需要：
      south-korea-YYMMDD.rail.osm.pbf  OSM 的韓國鐵路部分（ODbL，必要），用 tools/world-rail/fetch_rail_overpass.py 取得；
                                  也可以下載 Geofabrik 南韓檔，直接用或先以 extract_rail_osm.py 抽出：
                                  https://download.geofabrik.de/asia/south-korea/south-korea-latest.osm.pbf
      任意檔名的 .csv（可選，強烈建議，從公共資料入口 data.go.kr 下載）：
        한국철도공사_역 위치 정보        https://www.data.go.kr/data/15127532/fileData.do
            → 程式從表頭認出「역명／위도／경도」欄，用來核對車站是否存在與座標距離
        한국철도공사_KTX 노선별 역정보   https://www.data.go.kr/data/15127571/fileData.do
            → 程式從表頭認出「노선／역명」欄，用來核對車站清單
        (주)에스알_경부선／호남선 영업거리 https://www.data.go.kr/data/15040194/fileData.do、15071271/fileData.do
            → 表頭含「수서」「동탄」的站間距離表：核對 SR 營運的車站與每一段的里程
      以下供一般鐵路幹線使用（路線與車站清單在 conventional_KR.py），檔名固定開頭：
        korail_distance_tables_*.xlsx    한국철도공사_철도운행거리_전체（15137040）：各線站間距離表
        korail_station_km_*.csv          한국철도공사_철도운영정보_역키로정내역（15153841）：每站在該線上的里程
        korail_station_codes_*.csv       한국철도공사_역별 코드 및 지역본부 목록（15154148）
        korail_stop_counts_*.csv         한국철도공사_빅데이터플랫폼 일자별 정차역 시간대별 승하차 정보（15170582）
            → 近期每天的停靠站與乘降人數，判斷車站現在有沒有城際列車停靠
        korail_commuter_stations_*.csv   한국철도공사_광역철도 역별 승하차실적（15100373）：通勤電鐵車站
        krna_rafis_stations_*.csv        국가철도공단_RAFIS_역 정보（15132601）：漢字站名
      這些 CSV 只用來核對（usage: verification），不把內容寫進成果檔，因為頁面只寫
      「이용허락범위 제한 없음」，沒有授權條文網址。
    做法：每條路線依車站順序，在 OSM 鐵路圖上逐段找最短路徑（高速軌道優先，非高速軌道權重 ×4），
    只取一股正線，10 m Douglas–Peucker 簡化（局部橫麥卡托，公尺），座標 WGS84、小數 5 位、[緯度, 經度]。
    車站座標取 OSM 車站節點。有官方 CSV 且全部車站對得上 → partial，放主檔；
    沒有 CSV 或有不通過的項目 → unverified，放 rail_KR.unverified.json。

需要的套件（模式 A）：osmium pyproj shapely networkx matplotlib openpyxl
"""
from __future__ import annotations

import argparse
import csv
import datetime as dt
import glob
import hashlib
import io
import json
import math
import os
import re
import sys

sys.path.insert(0, os.path.dirname(os.path.abspath(__file__)))   # python -I 不會自動加入程式所在資料夾
from conventional_KR import CONVENTIONAL, MAJOR as MAJOR_RAIL, OPERATOR  # noqa: E402

TODAY = dt.date.today().isoformat()
HSR_COLOR = "#E46D1F"
RAIL_COLOR = "#0B5FA5"
COUNTRY = "KR"

CC_BY_SA = dict(license="CC BY-SA 4.0", licenseUrl="https://creativecommons.org/licenses/by-sa/4.0/",
                allowsRedistribution=True, allowsModification=True, allowsCommercialUse=True, shareAlike=True,
                attribution="Wikipedia 貢獻者，CC BY-SA 4.0")
NO_LICENSE = dict(license=None, licenseUrl=None, allowsRedistribution=None, allowsModification=None,
                  allowsCommercialUse=None, shareAlike=None, attribution=None)
# data.go.kr 頁面只寫「이용허락범위 제한 없음」（使用範圍無限制、免費），沒有授權條文網址 → 依規格視為授權不明
DATAGO = dict(license="공공데이터포털 표시：이용허락범위 제한 없음", licenseUrl=None, allowsRedistribution=None,
              allowsModification=None, allowsCommercialUse=None, shareAlike=None, attribution=None)


def src(id, title, publisher, tier, usage, url, version=None, downloadUrl=None, **lic):
    d = dict(id=id, title=title, publisher=publisher, tier=tier, usage=usage, url=url, downloadUrl=downloadUrl,
             version=version, retrievedAt="2026-12-16", sha256=None)
    d.update(NO_LICENSE)
    d.update(lic)
    return d


SOURCES = {s["id"]: s for s in [
    src("wp-en-gyeongbu", "Wikipedia（英）Gyeongbu high-speed railway", "Wikipedia 貢獻者", 5, "data",
        "https://en.wikipedia.org/wiki/Gyeongbu_high-speed_railway", "存檔 2026-11-09", **CC_BY_SA),
    src("wp-en-honam", "Wikipedia（英）Honam high-speed railway", "Wikipedia 貢獻者", 5, "data",
        "https://en.wikipedia.org/wiki/Honam_high-speed_railway", "存檔 2026-11-30", **CC_BY_SA),
    src("wp-en-suseo", "Wikipedia（英）Suseo high-speed railway", "Wikipedia 貢獻者", 5, "data",
        "https://en.wikipedia.org/wiki/Suseo_high-speed_railway", "存檔 2026-12-14", **CC_BY_SA),
    src("wp-ko-gyeongbu", "Wikipedia（韓）경부고속선", "Wikipedia 貢獻者", 5, "verification",
        "https://ko.wikipedia.org/wiki/경부고속선", "存檔 2025-04-09", **CC_BY_SA),
    src("wp-ko-honam", "Wikipedia（韓）호남고속선", "Wikipedia 貢獻者", 5, "verification",
        "https://ko.wikipedia.org/wiki/호남고속선", "存檔 2025-04-09", **CC_BY_SA),
    src("molit-plan2", "국토교통부：제2차 국가철도망 구축계획(2011~2020) 政策資訊頁", "국토교통부（國土交通部）", 1,
        "verification", "https://www.molit.go.kr/USR/policyData/m_34681/dtl.jsp?id=3902"),
    src("fnnews-20251230", "파이낸셜뉴스：전남도 내년 국비 7786억원 확보（2025-12-30）", "파이낸셜뉴스", 5, "verification",
        "https://www.fnnews.com/news/202512300949338301"),
]}
OSM_SOURCE = src("osm", "OpenStreetMap（Geofabrik 南韓檔）", "OpenStreetMap contributors", 4, "data",
                 "https://www.openstreetmap.org/copyright",
                 downloadUrl="https://download.geofabrik.de/asia/south-korea/south-korea-latest.osm.pbf",
                 license="ODbL 1.0", licenseUrl="https://opendatacommons.org/licenses/odbl/1-0/",
                 allowsRedistribution=True, allowsModification=True, allowsCommercialUse=True, shareAlike=True,
                 attribution="© OpenStreetMap contributors")
SRC_LOC = src("korail-station-location", "한국철도공사_역 위치 정보（公共資料入口 15127532）", "한국철도공사（KORAIL）", 2,
              "verification", "https://www.data.go.kr/data/15127532/fileData.do", "20240401", **DATAGO)
SRC_SR = {
    "sr_gyeongbu": src("sr-gyeongbu-distance", "(주)에스알_경부선 영업거리（公共資料入口 15040194）", "(주)에스알（SR）", 2,
                       "verification", "https://www.data.go.kr/data/15040194/fileData.do", "20210121", **DATAGO),
    "sr_honam": src("sr-honam-distance", "(주)에스알_호남선 영업거리（公共資料入口 15071271）", "(주)에스알（SR）", 2,
                    "verification", "https://www.data.go.kr/data/15071271/fileData.do", None, **DATAGO),
}
SRC_ROUTE = src("korail-ktx-route-stations", "한국철도공사_KTX 노선별 역정보（公共資料入口 15127571）", "한국철도공사（KORAIL）", 2,
                "verification", "https://www.data.go.kr/data/15127571/fileData.do", "20251121", **DATAGO)

SRC_WD = src("wikidata", "Wikidata：韓國鐵道車站的中文名與座標", "Wikidata 貢獻者", 5, "data", "https://www.wikidata.org/",
             "20261217", license="CC0 1.0", licenseUrl="https://creativecommons.org/publicdomain/zero/1.0/",
             allowsRedistribution=True, allowsModification=True, allowsCommercialUse=True, shareAlike=False, attribution="Wikidata（CC0 1.0）")
_dg = lambda id, t, n, v, pub="한국철도공사（KORAIL）", tier=2: src(
    id, f"{t}（公共資料入口 {n}）", pub, tier, "verification", f"https://www.data.go.kr/data/{n}/fileData.do", v, **DATAGO)
SRC_RAIL = {   # 檔名開頭 → 來源
    "korail_distance_tables": _dg("korail-distance-tables", "한국철도공사_철도운행거리_전체", 15137040, "20240901"),
    "korail_station_km": _dg("korail-station-km", "한국철도공사_철도운영정보_역키로정내역", 15153841, "20241231"),
    "korail_station_codes": _dg("korail-station-codes", "한국철도공사_역별 코드 및 지역본부 목록", 15154148, "20251031"),
    "korail_stop_counts": _dg("korail-stop-counts", "한국철도공사_빅데이터플랫폼 일자별 정차역 시간대별 승하차 정보", 15170582, "20261006"),
    "korail_commuter_stations": _dg("korail-commuter-stations", "한국철도공사_광역철도 역별 승하차실적", 15100373, "20211231"),
    "krna_rafis_stations": _dg("krna-rafis-stations", "국가철도공단_RAFIS_역 정보", 15132601, "20240816",
                               "국가철도공단（國家鐵道公團）", 1),
}
for _l in CONVENTIONAL:
    SOURCES[_l["wiki"]] = src(_l["wiki"], f"Wikipedia（韓）{_l['nameLocal']}", "Wikipedia 貢獻者", 5, "verification",
                              f"https://ko.wikipedia.org/wiki/{_l['nameLocal']}", "2026-12-17", **CC_BY_SA)

# ---------------------------------------------------------------------------
# 第一批路線：車站為 (韓文, 台灣正體漢字, 英文)
# 只收各高速線「實體路段上」的車站；高速列車直通的一般鐵路車站（首爾、幸信、西大邱、羅州、木浦等）不收。
# ---------------------------------------------------------------------------
HSR_LINES = [
    dict(id="KR-HSR-GYEONGBU", name="京釜高速線", nameLocal="경부고속선", nameEn="Gyeongbu high-speed railway",
         osmNames=["경부고속선", "경부고속철도", "Gyeongbu High"],
         operator="韓國鐵道公社（KTX）、SR（SRT）營運；設施屬國家鐵道公團", maxSpeedKmh=305, openedYear=2004,
         lengthKm=None, stationSources=["wp-en-gyeongbu"],
         notes=("Wikipedia（英）資訊框寫 346.4 km（2010，不含連絡線）與 387.3 km（2014 起），站表的釜山為距首爾 417.4 km"
                "（含首爾–始興的京釜線區間），沒有官方數值，officialLengthKm 填 null。"
                "實體起點是首爾衿川區始興洞附近的始興連絡線（韓文維基），首爾站到起點屬京釜線（一般鐵路），"
                "所以首爾、幸信不列入；西大邱站在京釜線上、經大邱北連絡線進出，也不列入。"
                "大田、東大邱為 2015 年 8 月開通的都心區間。"),
         stations=[("광명", "光明", "Gwangmyeong"), ("천안아산", "天安牙山", "Cheonan-Asan"), ("오송", "五松", "Osong"),
                   ("대전", "大田", "Daejeon"), ("김천(구미)", "金泉（龜尾）", "Gimcheon (Gumi)"),
                   ("동대구", "東大邱", "Dongdaegu"), ("경주", "慶州", "Gyeongju"), ("울산", "蔚山", "Ulsan"),
                   ("부산", "釜山", "Busan")]),
    dict(id="KR-HSR-HONAM", name="湖南高速線", nameLocal="호남고속선", nameEn="Honam high-speed railway",
         osmNames=["호남고속선", "호남고속철도", "Honam High"],
         operator="韓國鐵道公社（KTX）、SR（SRT）營運；設施屬國家鐵道公團", maxSpeedKmh=305, openedYear=2015,
         lengthKm=None, stationSources=["wp-en-honam"],
         notes=("只收營運中的第一階段 五松–光州松汀。Wikipedia（英）資訊框寫 230.99 km，站表的光州松汀為 182.4 km，"
                "國土交通部 2011 年計畫頁寫「오송~광주 182km」（計畫值）；沒有營運後的官方數值，officialLengthKm 填 null。"
                "羅州、木浦在湖南線（一般鐵路）上，不列入。開通日英文維基寫 2015-04-01、韓文維基寫 2015-04-02。"),
         stations=[("오송", "五松", "Osong"), ("공주", "公州", "Gongju"), ("익산", "益山", "Iksan"),
                   ("정읍", "井邑", "Jeongeup"), ("광주송정", "光州松汀", "Gwangju Songjeong")]),
    dict(id="KR-HSR-SUSEO", name="水西平澤高速線", nameLocal="수서평택고속선", nameEn="Suseo high-speed railway",
         osmNames=["수서평택고속선", "수서고속철도", "수도권고속철도", "Suseo"],
         operator="SR（SRT）營運；設施屬國家鐵道公團", maxSpeedKmh=305, openedYear=2016,
         lengthKm=None, stationSources=["wp-en-suseo"],
         notes=("Wikipedia（英）寫 61.1 km，站表的平澤芝制為 53.6 km；國土交通部 2011 年計畫頁寫「수서~평택 61km」（計畫值）。"
                "officialLengthKm 填 null。在平澤附近與京釜高速線接軌，接軌點這次沒有查到。"
                "GTX-A 是否共用本線軌道、沿線 GTX-A 車站是否應列入，這次開過的來源沒有寫，暫不列入。"),
         stations=[("수서", "水西", "Suseo"), ("동탄", "東灘", "Dongtan"), ("평택지제", "平澤芝制", "Pyeongtaek-Jije")]),
]
MAJOR = {"부산", "동대구", "대전", "광주송정", "수서"} | MAJOR_RAIL
for _l in HSR_LINES:
    _l.update(kind="highspeed", color=HSR_COLOR)
for _l in CONVENTIONAL:
    _l.update(color=RAIL_COLOR, operator=OPERATOR, lengthKm=None, stationSources=["wikidata"], maxSpeedKmh=_l.get("maxSpeedKmh"),
              via={w[1:].split("=")[0] for w in _l["stations"].split() if w[0] == "~"},
              stations=[(w.lstrip("~").split("=")[0], w.split("=")[-1], None) for w in _l["stations"].split()])
LINES = HSR_LINES + CONVENTIONAL


def finish(doc, out):
    # 線型每條路線寫成一行，其餘縮排：內容相同，檔案小很多
    paths = {l["id"]: l["path"] for l in doc["lines"]}
    txt = json.dumps(dict(doc, lines=[dict(l, path=f"@path:{l['id']}@") for l in doc["lines"]]), ensure_ascii=False, indent=1)
    for i, q in paths.items():
        txt = txt.replace(f'"@path:{i}@"', json.dumps(q, separators=(",", ":")))
    with open(out, "w", encoding="utf-8") as f:
        f.write(txt + "\n")
    print(f"wrote {out}: {len(doc['lines'])} lines, {len(doc['stations'])} stations, {os.path.getsize(out) / 1024:.1f} KiB")


def line_base(line, seqs, confidence, length, path, src_ids, feature_ids, extra_notes):
    return dict(
        id=line["id"], name=line["name"], nameLocal=line["nameLocal"], nameEn=line["nameEn"],
        operator=line["operator"], color=line["color"], colorIsOfficial=False, main=True, kind=line["kind"],
        status="operating", maxSpeedKmh=line["maxSpeedKmh"], openedYear=line["openedYear"],
        officialLengthKm=line["lengthKm"], geometryLengthKm=length, stationSequences=seqs,
        geometrySourceId="osm", sourceFeatureIds=feature_ids, sourceIds=src_ids, confidence=confidence,
        notes=(line["notes"] + extra_notes).strip(), path=path)


def common_issues():
    return [
        dict(severity="info", target="*",
             message="color 為規格的預設色（高鐵 #E46D1F、一般鐵路 #0B5FA5）；這次沒有找到官方路線色"),
        dict(severity="info", target="*",
             message="maxSpeedKmh 與 openedYear 取自 Wikipedia 資訊框，未與官方核對；查不到全線營運速度的一般鐵路填 null"),
        dict(severity="info", target="*",
             message="高速線的 nameEn 取自 Wikipedia（英），一般鐵路車站取自 OSM；繁中名稱為韓文車站名的漢字，改用台灣正體字形"),
    ]


def build_mode_b(out):
    reg, order = {}, []
    for line in HSR_LINES:
        for ko, zh, en in line["stations"]:
            if ko not in reg:
                reg[ko] = dict(name=zh, nameEn=en, lineIds=[], sourceIds=[])
                order.append(ko)
            reg[ko]["lineIds"].append(line["id"])
            for s in line["stationSources"]:
                if s not in reg[ko]["sourceIds"]:
                    reg[ko]["sourceIds"].append(s)
    ids = {ko: f"KR-TMP-{i:03d}" for i, ko in enumerate(order, 1)}
    lines, issues = [], []
    for line in HSR_LINES:
        extra = {"KR-HSR-GYEONGBU": ["wp-ko-gyeongbu"], "KR-HSR-HONAM": ["wp-ko-honam", "molit-plan2"],
                 "KR-HSR-SUSEO": ["molit-plan2"]}[line["id"]]
        lines.append(line_base(line, [[ids[s[0]] for s in line["stations"]]], "unverified", None, [],
                               sorted(set(line["stationSources"] + extra)), [],
                               " 模式 B：path 留空，建議線型來源為 OSM（Geofabrik 南韓檔），依車站順序逐段找最短路徑。"))
        issues.append(dict(severity="warning", target=line["id"],
                           message="車站清單只有 Wikipedia（tier 5）一個來源；KORAIL 的公共資料 CSV 在這次的執行環境下載不到，"
                                   "沒有官方佐證，依規格列為 unverified。國土交通部 2011 年計畫頁只能證明路線存在於國家計畫，不能證明營運與車站"))
    issues += [
        dict(severity="warning", target="KR-HSR-GYEONGBU",
             message="울산站的正式站名是否含「（통도사）」這次沒有核對；慶州站原名新慶州，韓文維基寫 2023-02-05 確定改名"),
        dict(severity="info", target="KR-HSR-HONAM",
             message="開通日：Wikipedia（英）2015-04-01、Wikipedia（韓）2015-04-02；openedYear 兩者都是 2015"),
        dict(severity="info", target="KR-HSR-HONAM",
             message="光州松汀–木浦（第二階段）未收：Wikipedia（英）標示需要更新，파이낸셜뉴스 2025-12-30 報導全南道說 2026 年竣工「可望實現」、路基工程進行中，開通日未定"),
    ]
    issues += common_issues()
    issues.append(dict(severity="warning", target="*",
                       message="模式 B：這次的執行環境連不到 download.geofabrik.de 與 data.go.kr 的下載檔，所有 path 為 []、車站座標為 null，車站 id 為暫時的 KR-TMP-流水號"))
    stations = [dict(id=ids[k], name=reg[k]["name"], nameLocal=k, nameEn=reg[k]["nameEn"], lat=None, lon=None,
                     major=k in MAJOR, codes={}, lineIds=reg[k]["lineIds"], sourceIds=reg[k]["sourceIds"])
                for k in order]
    used = {s for l in lines for s in l["sourceIds"]} | {s for st in stations for s in st["sourceIds"]} | {"fnnews-20251230"}
    sources = [s for k, s in SOURCES.items() if k in used] + [dict(OSM_SOURCE, usage="verification")]
    common = dict(schemaVersion=1, country=COUNTRY, countryName="南韓", dataAsOf="2026-12-16", generatedAt=TODAY,
                  source="Wikipedia 貢獻者，CC BY-SA 4.0", expectedLineCount=len(HSR_LINES), sources=sources)
    finish(dict(common, lines=[], stations=[], issues=[i for i in issues if i["target"] == "*"]), out)
    finish(dict(common, lines=lines, stations=stations, issues=issues), out.replace(".json", ".unverified.json"))


# ---------------------------------------------------------------------------
# 模式 A（OSM ＋ KORAIL CSV 核對）
# ---------------------------------------------------------------------------
def sha256(path):
    h = hashlib.sha256()
    with open(path, "rb") as f:
        for chunk in iter(lambda: f.read(1 << 20), b""):
            h.update(chunk)
    return h.hexdigest()


def speed(v):
    m = re.match(r"\s*(\d+)", v or "")
    return int(m.group(1)) if m else None


def norm(name):
    """站名正規化：去空白、括號、句尾「역」、英文小寫。"""
    s = re.sub(r"[\s()（）·・\-]", "", name or "").lower()
    return s[:-1] if s.endswith("역") and len(s) > 1 else s


# 官方資料用的舊名、簡稱或帶副名的寫法 → 本程式用的站名
ALIASES = {"신경주": "경주", "울산통도사": "울산", "지제": "평택지제"}


def okey(name):
    """官方資料的站名 → 比對用的鍵"""
    k = norm(name)
    return ALIASES.get(k, k)


def load_sr(raw):
    """SR 的站間營業距離表（第一列、第一欄都是站名）→ {(站, 站): 公里}，以及來源檔"""
    dist, used = {}, {}
    for p in sorted(glob.glob(os.path.join(raw, "sr_*distance*.csv"))):
        header, rows = read_csv_any(p)
        if not header:
            continue
        for r in rows:
            for h, v in zip(header[1:], r[1:]):
                try:
                    km = float(v)
                except ValueError:
                    continue
                if km > 0:
                    dist[(okey(r[0]), okey(h))] = km
        for k in SRC_SR:
            if os.path.basename(p).startswith(k):
                used[k] = sha256(p)
        print(f"SR 營業距離 {os.path.basename(p)}：{len(header) - 1} 站")
    return dist, used


def read_csv_any(path):
    raw = open(path, "rb").read()
    for enc in ("utf-8-sig", "cp949", "euc-kr"):
        try:
            txt = raw.decode(enc)
            break
        except UnicodeDecodeError:
            continue
    else:
        return None, None
    rows = list(csv.reader(io.StringIO(txt)))
    return (rows[0], rows[1:]) if rows else (None, None)


def col(header, *keys):
    for i, h in enumerate(header):
        hh = h.replace(" ", "")
        if any(k in hh for k in keys):
            return i
    return None


def load_korail(raw):
    """認 CSV 表頭：有 위도/경도 → 車站位置表；有 노선 與 역명 → KTX 路線車站表。"""
    loc, route, shas = {}, set(), {}
    for p in sorted(glob.glob(os.path.join(raw, "*.csv"))):
        if os.path.basename(p).startswith((*SRC_RAIL, "wikidata")):
            continue
        header, rows = read_csv_any(p)
        if not header:
            continue
        ist = col(header, "역명", "역이름", "STIN_NM", "station")
        if os.path.basename(p).startswith("sr_"):
            continue
        ilat, ilon = col(header, "위도", "lat", "LAT"), col(header, "경도", "lon", "LOT", "LON")
        iln = col(header, "노선", "선명", "LN_NM", "route")
        if ist is None:
            continue
        if ilat is not None and ilon is not None:
            for r in rows:
                try:
                    la, lo = float(r[ilat]), float(r[ilon])
                except (ValueError, IndexError):
                    continue
                loc.setdefault(okey(r[ist]), []).append((la, lo))
            shas["loc"] = (p, sha256(p))
            print(f"KORAIL 位置表 {os.path.basename(p)}：{len(loc)} 站名")
        elif iln is not None:
            for r in rows:
                if len(r) > ist:
                    route.add(okey(r[ist]))
            shas["route"] = (p, sha256(p))
            print(f"KORAIL KTX 路線車站表 {os.path.basename(p)}：{len(route)} 站名")
    return loc, route, shas


def distance_chains(ws):
    """距離表是三角矩陣：站名在對角線上，右邊或下面一格是到下一站的公里數 → [[(站名, 累計公里), ...], ...]"""
    cells = {(c.row, c.column): c.value for row in ws.iter_rows() for c in row if c.value is not None}
    is_name = lambda v: isinstance(v, str) and v.strip() not in ("", "-")

    def step(r, c):
        if is_name(cells.get((r + 1, c + 1))):
            for q in ((r, c + 1), (r + 1, c)):
                if isinstance(cells.get(q), (int, float)):
                    return cells[q]
        return None

    used, res = set(), []
    for r, c in sorted(cells):
        if (r, c) in used or not is_name(cells[(r, c)]) or step(r, c) is None:
            continue
        chain, at = [(re.sub(r"\s", "", cells[(r, c)]), 0.0)], 0.0
        while (d := step(r, c)) is not None:
            r, c, at = r + 1, c + 1, at + d
            used.add((r, c))
            chain.append((re.sub(r"\s", "", cells[(r, c)]), at))
        res.append(chain)
    return res


def load_rail(raw):
    """一般鐵路用的官方資料：各線里程、現在有載客的車站、漢字站名，以及 Wikidata 座標"""
    path = {k: (sorted(glob.glob(os.path.join(raw, k + "*"))) or [None])[-1] for k in SRC_RAIL}
    lost = [k for k, p in path.items() if p is None]
    if lost:
        raise SystemExit("raw/ 缺少：" + "、".join(lost))
    import openpyxl
    book = openpyxl.load_workbook(path["korail_distance_tables"], data_only=True)
    _, km_rows = read_csv_any(path["korail_station_km"])
    official = {}
    for line in CONVENTIONAL:
        names = [x[0] for x in line["stations"]]
        pos, alias = {}, line["alias"]
        for sheet in line["sheets"]:
            for chain in distance_chains(book[sheet]):
                for ch in (chain, [(n, chain[-1][1] - at) for n, at in reversed(chain)]):
                    if norm(ch[0][0]) in (norm(names[0]), "대존조차장" if names[0] == "대전조차장" else ""):
                        tab = {norm(n): at for n, at in ch}
                        for n in names:
                            k = next((norm(x) for x in (n, alias.get(n, n)) if norm(x) in tab), None)
                            if k and n not in pos:
                                pos[n] = tab[k]
                            if n == line.get("sheetUntil"):
                                break
        if line["km"]:
            tab = {r[0].strip(): int(r[1]) for r in km_rows if int(r[1]) // 10000 == line["km"]}
            for n in names:
                k = alias.get(n, n)
                if k in tab:
                    pos[n] = tab[k] % 10000 / 10
        official[line["id"]] = pos
    _, code_rows = read_csv_any(path["korail_station_codes"])
    code = {r[0]: r[1] for r in code_rows}
    days = {}
    for r in read_csv_any(path["korail_stop_counts"])[1]:
        days.setdefault(code.get(r[1][:7], r[1][:7]), set()).add(r[0])
    commuter = {r[0] for r in read_csv_any(path["korail_commuter_stations"])[1]}
    strip = lambda n: re.sub(r"\(.*?\)", "", n)
    served = {strip(n) for n, d in days.items() if len(d) >= 8} | {strip(n) for n in commuter}
    hanja = {r[0]: r[3] for r in read_csv_any(path["krna_rafis_stations"])[1]}
    wd = {}
    for p in glob.glob(os.path.join(raw, "wikidata_stations*.csv")):
        for r in read_csv_any(p)[1]:
            lon, lat = map(float, r[1][6:-1].split())
            wd.setdefault(strip(norm(r[2])), []).append((lon, lat))
        path["wikidata"] = p
    return official, served, hanja, wd, {k: sha256(p) for k, p in path.items()}


def build_mode_a(raw, out, plot):
    import networkx as nx
    import osmium
    from pyproj import Geod, Transformer
    from shapely.geometry import LineString, Point

    geod = Geod(ellps="WGS84")
    files = sorted(glob.glob(os.path.join(raw, "*.rail.osm.pbf"))) or sorted(glob.glob(os.path.join(raw, "*.osm.pbf"))) + sorted(glob.glob(os.path.join(raw, "*.osm")))
    if not files:
        raise SystemExit("raw/ 裡沒有 OSM 檔（south-korea-latest.osm.pbf）")
    pbf = files[0]

    pats = {l["id"]: [norm(n) for n in l["osmNames"]] for l in HSR_LINES}
    rel_ways = {l["id"]: set() for l in LINES}
    rel_ids = {l["id"]: [] for l in LINES}

    class R(osmium.SimpleHandler):
        def relation(self, r):
            t = r.tags
            if t.get("type") == "route" and t.get("route") in ("railway", "tracks"):
                nm = norm(t.get("name", "")) + "|" + norm(t.get("name:ko", "")) + "|" + norm(t.get("name:en", ""))
                for lid, ps in pats.items():
                    if any(p and p in nm for p in ps):
                        rel_ids[lid].append(r.id)
                        rel_ways[lid].update(m.ref for m in r.members if m.type == "w")
                for l in CONVENTIONAL:
                    if r.id in l["rels"]:
                        rel_ids[l["id"]].append(r.id)
                        rel_ways[l["id"]].update(m.ref for m in r.members if m.type == "w")

    R().apply_file(pbf)
    print("OSM 路線關係：" + "、".join(f"{k}={v}" for k, v in rel_ids.items()))

    ways, stations_osm = {}, {}

    def add_station(oid, lon, lat, t):
        korail = "한국철도공사" in t.get("operator", "")
        metro = t.get("station") in ("subway", "light_rail", "monorail", "tram")
        if metro and not korail:
            return
        names = {okey(t.get(k)) for k in ("name", "name:ko") if t.get(k)}
        if names:
            stations_osm[oid] = dict(names=names, name=t.get("name:ko") or t.get("name"), en=t.get("name:en"), lon=lon, lat=lat, korail=korail, metro=metro)

    class H(osmium.SimpleHandler):
        def way(self, w):
            t = w.tags
            area = t.get("railway") in ("station", "halt")   # 有些車站畫成站房或站區的面
            if not area and (t.get("railway") != "rail" or "service" in t):
                return
            try:
                pts = [(n.lon, n.lat) for n in w.nodes]
            except osmium.InvalidLocationError:
                return
            if len(pts) < 2:
                return
            if area:
                add_station(f"W{w.id}", sum(p[0] for p in pts) / len(pts), sum(p[1] for p in pts) / len(pts), t)
                return
            ms = speed(t.get("maxspeed"))
            ways[w.id] = dict(pts=pts, hs=t.get("highspeed") == "yes" or (ms or 0) >= 250, maxspeed=ms,
                              name=norm(t.get("name", "")))

        def node(self, n):
            t = n.tags
            if t.get("railway") in ("station", "halt") or (t.get("public_transport") == "station" and t.get("train") == "yes"):
                add_station(n.id, n.location.lon, n.location.lat, t)

    H().apply_file(pbf, locations=True, idx="flex_mem")
    print(f"OSM 軌道 {len(ways)}、車站 {len(stations_osm)}")
    loc, route, shas = load_korail(raw)
    sr, sr_used = load_sr(raw)
    sr_names = {x for pair in sr for x in pair}
    has_official = bool(loc or route or sr)
    rail_km, served, hanja, wd, rail_sha = load_rail(raw)

    lat0, lon0 = 36.0, 127.8
    fwd = Transformer.from_crs("EPSG:4326", f"+proj=tmerc +lat_0={lat0} +lon_0={lon0} +k=1 +ellps=WGS84 +units=m", always_xy=True)
    inv = Transformer.from_crs(fwd.target_crs, "EPSG:4326", always_xy=True)
    proj = lambda c: list(zip(*fwd.transform(*zip(*c))))

    # 全國鐵路圖（節點以 0.1 m 格網合併）
    G, key, xy = nx.Graph(), {}, {}

    def nd(p):
        k = (round(p[0], 1), round(p[1], 1))
        if k not in key:
            key[k] = len(key)
            xy[key[k]] = p
        return key[k]

    def dense(pts, step=50.0):
        """長直線每 50 m 補一點：車站旁的直線軌道中間常常沒有節點，不補會找不到這股軌道"""
        out = [pts[0]]
        for a, b in zip(pts, pts[1:]):
            n = math.ceil(math.dist(a, b) / step)
            out += [(a[0] + (b[0] - a[0]) * k / n, a[1] + (b[1] - a[1]) * k / n) for k in range(1, n)] + [b]
        return out

    for wid, w in ways.items():
        q = [nd(p) for p in dense(proj(w["pts"]))]
        for a, b in zip(q[:-1], q[1:]):
            if a != b:
                G.add_edge(a, b, d=math.dist(xy[a], xy[b]), wid=wid)
    # 50 m 內的端點缺口：只接沒有其他路徑相連的端點
    deg1 = [n for n in G.nodes if G.degree(n) == 1]
    cell = {}
    for n in deg1:
        cell.setdefault((int(xy[n][0] // 50), int(xy[n][1] // 50)), []).append(n)
    for n in deg1:
        cx, cy = int(xy[n][0] // 50), int(xy[n][1] // 50)
        for dx in (-1, 0, 1):
            for dy in (-1, 0, 1):
                for o in cell.get((cx + dx, cy + dy), []):
                    dd = math.dist(xy[n], xy[o])
                    if o != n and 1 <= dd <= 50 and not G.has_edge(n, o):
                        G.add_edge(n, o, d=dd, wid=None)
    # 還是孤立的端點：12 m 內有別條軌道就接上（道岔沒有共用節點，例如榮州站北側的嶺東線起點）
    near_cell = {}
    for n in G.nodes:
        near_cell.setdefault((int(xy[n][0] // 12), int(xy[n][1] // 12)), []).append(n)
    for n in deg1:
        if G.degree(n) != 1:
            continue
        own = next(iter(G[n].values()))["wid"]
        cx, cy = int(xy[n][0] // 12), int(xy[n][1] // 12)
        c = [(math.dist(xy[n], xy[o]), o) for dx in (-1, 0, 1) for dy in (-1, 0, 1) for o in near_cell.get((cx + dx, cy + dy), [])
             if o != n and all(q["wid"] != own for q in G[o].values())]
        if c and min(c)[0] <= 12:
            G.add_edge(n, min(c)[1], d=min(c)[0], wid=None)
    # 查過原因、超過 50 m 的缺口：指定兩條 way，接它們最近的一對端點
    for line in CONVENTIONAL:
        for wa, wb in line.get("joins", []):
            ends = [[nd(p) for p in proj([ways[w]["pts"][0], ways[w]["pts"][-1]])] for w in (wa, wb)]
            d_, u, v = min((math.dist(xy[u], xy[v]), u, v) for u in ends[0] for v in ends[1])
            G.add_edge(u, v, d=d_, wid=None, join=f"way/{wa}–way/{wb} 之間 {d_:.0f} m")
    nodes = list(G.nodes)
    node_xy = [xy[n] for n in nodes]

    def nearest_node(p, cand=None):
        best, bd = None, 1e18
        for n, q in (cand or zip(nodes, node_xy)):
            d = (q[0] - p[0]) ** 2 + (q[1] - p[1]) ** 2
            if d < bd:
                best, bd = n, d
        return best, math.sqrt(bd)

    issues = [dict(severity="info", target="*", message="線型與車站座標取自 OSM（WGS84）"), *common_issues()]
    if not has_official:
        issues.append(dict(severity="warning", target="*",
                           message="raw/ 沒有 KORAIL 的 CSV，車站沒有官方核對；每條線只剩 OSM 與 Wikipedia，全部列入 rail_KR.unverified.json"))

    lines_out, unverified, station_rec, report, proven = [], [], {}, {}, set()
    for line in LINES:
        lid = line["id"]
        hsr, via = line["kind"] == "highspeed", line.get("via", set())
        fail, warn, skip = [], [], []
        pref = rel_ways[lid]
        good_ways = {i for i, w in ways.items() if i in pref or
                     (w["hs"] or any(p in w["name"] for p in pats[lid] if p) if hsr else w["name"] in line["ways"])}

        def weight(a, b, d):
            wid = d.get("wid")
            if wid is None:   # 端點接合：有別的走法就不用
                return d["d"] + (0 if d.get("virtual") else 500)
            return d["d"] * (1 if wid in good_ways else 4)

        good_nodes = []
        for u, v, d in G.edges(data=True):
            if d.get("wid") in good_ways:
                good_nodes += [(u, xy[u]), (v, xy[v])]
        good_nodes = list(dict(good_nodes).items())

        def near(p):
            """先找本線（高速、同名或路線關係內）軌道上的最近節點；1 km 內沒有才退回全部軌道。"""
            n, d = nearest_node(p, good_nodes) if good_nodes else (None, 1e18)
            return (n, d) if d <= 1000 else nearest_node(p)

        def anchors(p):
            """車站附近 300 m 內本線軌道的所有節點（雙線時兩股都算），讓最短路徑自己挑股道。"""
            a = [n for n, q in good_nodes if (q[0] - p[0]) ** 2 + (q[1] - p[1]) ** 2 <= 300 ** 2]
            if not a and not hsr:   # 終點站在別條線的軌道上（例如太白線列車停嶺東線的東柏山）
                a = [n for n, q in zip(nodes, node_xy) if (q[0] - p[0]) ** 2 + (q[1] - p[1]) ** 2 <= 300 ** 2]
            return a or [near(p)[0]]

        # 1) 找車站節點：名稱相符的 OSM 車站中，離本線軌道最近的一個
        picked = []
        for ko, zh, en in line["stations"]:
            if ko in via:   # 通過點：沒有載客，座標取 Wikidata，只用來決定走線
                lon_, lat_ = wd[norm(ko)][0]
                picked.append((None, dict(name=ko, ko=ko, lon=lon_, lat=lat_)))
                continue
            cands = [(sid, s) for sid, s in stations_osm.items() if norm(ko) in {re.sub("나사렛대|순천향대|오대산$", "", x) for x in s["names"]}
                     and not (hsr and s["metro"])]
            if not cands:
                fail.append(f"OSM 找不到車站 {ko}")
                picked.append(None)
                continue
            # 一般鐵路只量到本線軌道的距離：同名車站很多（例如忠南與京畿道各有一個板橋站）
            far = {c[0]: (near(p_) if hsr else nearest_node(p_, good_nodes))[1] for c in cands
                   for p_ in proj([(c[1]["lon"], c[1]["lat"])])}
            if hsr:
                best = min(cands, key=lambda c: far[c[0]])
            else:   # 同一車站在 OSM 可能有好幾個節點：先用已經收錄的，再用 KORAIL 的、非地鐵的
                best = min(cands, key=lambda c: (far[c[0]] > 500, f"KR-OSM-{c[0]}" not in station_rec, not c[1]["korail"],
                                                 c[1]["metro"], far[c[0]]))
            picked.append((best[0], dict(best[1], ko=ko)))
        if any(p is None for p in picked):
            for m in fail:
                issues.append(dict(severity="error", target=lid, message=m))
            print(f"{lid}：缺站，跳過（{'、'.join(fail)}）")
            continue
        # 2) 整條線一起找最短路徑：每一站保留附近每個節點的最佳走法，到終點再往回取。
        #    逐站各自取最近的點會卡在其中一股軌道上，下一段就得繞到別處才能換股。
        #    離車站越遠代價越高，線才會畫到月台旁邊，不會停在 300 m 外。
        chain, ok = [], True
        VS = ("virtual", "S")
        st_xy = [proj([(s["lon"], s["lat"])])[0] for _, s in picked]
        penalty = lambda n, i: 3 * math.dist(xy[n], st_xy[i])
        cost = {n: penalty(n, 0) for n in anchors(st_xy[0])}
        back = []
        for i in range(1, len(picked)):
            for n, c in cost.items():
                G.add_edge(VS, n, d=c, wid=None, virtual=True)
            reach = min(cost.values()) + 6 * math.dist(st_xy[i - 1], st_xy[i]) + 30000
            dist_to, trail = nx.single_source_dijkstra(G, VS, weight=weight, cutoff=reach)
            G.remove_node(VS)
            cost = {n: dist_to[n] + penalty(n, i) for n in anchors(st_xy[i]) if n in dist_to}
            if not cost:
                fail.append(f"{picked[i - 1][1]['name']}–{picked[i][1]['name']} 之間沒有相連的軌道")
                ok = False
                break
            back.append({n: trail[n][1:] for n in cost})
        legs = []
        if ok:
            end = min(cost, key=cost.get)
            for b_ in reversed(back):
                legs.insert(0, b_[end])
                end = b_[end][0]
        for (sa, a), (sb, b), p in zip(picked[:-1], picked[1:], legs):
            gap = [G[u][v] for u, v in zip(p[:-1], p[1:]) if G[u][v].get("wid") is None]
            joins = [x["join"] for x in gap if "join" in x]
            if joins:
                warn.append(f"{a['name']}–{b['name']} 接上 OSM 的缺口：{'、'.join(joins)}（同名軌道在道岔處少畫一小段，官方里程相符）")
            if len(gap) > len(joins):
                warn.append(f"{a['name']}–{b['name']} 用了 {len(gap) - len(joins)} 處 50 m 內的端點接合")
            seg_len = sum(math.dist(xy[u], xy[v]) for u, v in zip(p[:-1], p[1:]))
            direct = geod.inv(a["lon"], a["lat"], b["lon"], b["lat"])[2]
            km_a, km_b = (rail_km.get(lid, {}).get(q) for q in (a["ko"], b["ko"]))
            leg_km = abs(km_b - km_a) if km_a is not None and km_b is not None else None
            if leg_km and abs(seg_len / 1000 - leg_km) <= max(leg_km * 0.05, 1):
                pass   # 繞得遠但官方里程也這麼長，例如嶺東線的率安螺旋隧道
            elif seg_len > 1.5 * direct + 5000:
                fail.append(f"{a['name']}–{b['name']} 路徑 {seg_len / 1000:.1f} km，直線 {direct / 1000:.1f} km，疑似繞行或股道沒有相連")
            chain += p if not chain else p[1:]
        if not ok:
            print(f"{lid}：{'、'.join(fail)}")
            for m in fail:
                issues.append(dict(severity="error", target=lid, message=m))
            continue
        used_ways = {G[u][v]["wid"] for u, v in zip(chain[:-1], chain[1:]) if G[u][v].get("wid")}
        line_xy = [xy[n] for n in chain]
        simp = list(LineString(line_xy).simplify(10.0, preserve_topology=False).coords)
        simp[0], simp[-1] = line_xy[0], line_xy[-1]
        lon, lat = inv.transform(*zip(*simp))
        path = []
        for la, lo in zip(lat, lon):
            v = [round(la, 5), round(lo, 5)]
            if not path or path[-1] != v:
                path.append(v)
        length = round(geod.line_length([v[1] for v in path], [v[0] for v in path]) / 1000, 2)
        seg_xy = LineString(proj([(v[1], v[0]) for v in path]))
        # 3) 車站檢查
        seq, prev, disputed = [], -1, {}
        for (ko, zh, en), (sid, s) in zip(line["stations"], picked):
            sp = Point(proj([(s["lon"], s["lat"])])[0])
            d = seg_xy.distance(sp)
            if ko in via:
                prev = seg_xy.project(sp)
                continue
            if d > 300:
                fail.append(f"{ko} 距線型 {d:.0f} m（> 300 m）")
            elif d > 80:
                warn.append(f"{ko} 距線型 {d:.0f} m（80–300 m）")
            pos = seg_xy.project(sp)
            if pos < prev:
                fail.append(f"{ko} 的沿線位置與車站順序不一致")
            prev = pos
            if not hsr:
                if re.sub(r"\(.*?\)", "", ko) not in served:
                    skip.append(f"{ko} 在 KORAIL 的停靠站與通勤電鐵乘降表都沒有載客紀錄")
                if norm(ko) in loc:
                    dk = min(geod.inv(s["lon"], s["lat"], lo2, la2)[2] for la2, lo2 in loc[norm(ko)])
                    if dk > 500:
                        disputed[ko] = (dk, s)
                    elif dk > 200:
                        warn.append(f"{ko} OSM 與 KORAIL 座標相差 {dk:.0f} m（200–500 m）")
            elif has_official:
                k = norm(ko)
                # 水西、東灘、平澤芝制由 SR 營運，KORAIL 的表沒有，用 SR 的站間距離表核對
                if k not in route and k not in sr_names:
                    fail.append(f"KORAIL、SR 的官方資料都找不到 {ko}")
                if loc:
                    if k not in loc:
                        warn.append(f"KORAIL 位置表沒有 {ko}，車站座標只有 OSM 一個來源")
                    else:
                        dk = min(geod.inv(s["lon"], s["lat"], lo2, la2)[2] for la2, lo2 in loc[k])
                        if dk > 500:
                            fail.append(f"{ko} OSM 與 KORAIL 座標相差 {dk:.0f} m（> 500 m）")
                        elif dk > 200:
                            warn.append(f"{ko} OSM 與 KORAIL 座標相差 {dk:.0f} m（200–500 m）")
            stid = f"KR-OSM-{sid}"
            seq.append(stid)
            rec_ = station_rec.setdefault(stid, dict(id=stid, name=zh, nameLocal=ko, nameEn=re.sub(r" [Ss]tation$", "", s["en"] or en or "") or None,
                                                     lat=round(s["lat"], 6), lon=round(s["lon"], 6),
                                                     major=ko in MAJOR, codes={"osm": f"way/{sid[1:]}" if str(sid).startswith("W") else f"node/{sid}"},
                                                     lineIds=[], sourceIds=["osm"]))
            k = norm(ko)
            if not hsr and "wikidata" not in rec_["sourceIds"]:
                rec_["sourceIds"].append("wikidata")
            for x in (["korail-station-location"] if k in loc else []) + (["korail-ktx-route-stations"] if k in route else []) + \
                     ([SRC_SR[f]["id"] for f in sr_used] if k in sr_names else []):
                if x not in rec_["sourceIds"]:
                    rec_["sourceIds"].append(x)
        # 里程：SR 的站間營業距離。先比整條，表上沒有起站時比涵蓋得到的最長一段，再逐站比
        along = [seg_xy.project(Point(proj([(s["lon"], s["lat"])])[0])) / 1000 for _, s in picked]
        keys = [norm(x[0]) for x in line["stations"]]
        owner = "SR 營業距離" if hsr else "KORAIL 里程"
        if not hsr:
            pos_km, order = rail_km[lid], [x[0] for x in line["stations"]]
            # 相鄰的有里程車站兩兩比，再加上頭尾（整條）
            ks = [i for i, n in enumerate(order) if n in pos_km]
            pairs = [(i, j, round(pos_km[order[j]] - pos_km[order[i]], 1)) for i, j in [*zip(ks, ks[1:]), (ks[0], ks[-1])]]
        else:
            pairs = [(i, j, sr[(keys[i], keys[j])]) for i in range(len(keys)) for j in range(i + 1, len(keys)) if (keys[i], keys[j]) in sr]
        compared = None
        if pairs:
            i, j, km = max(pairs, key=lambda x: x[1] - x[0])
            mine = along[j] - along[i]
            diff = abs(mine - km)
            compared = dict(a=line["stations"][i][1], b=line["stations"][j][1], official=km, mine=mine)
            text = f"{compared['a']}–{compared['b']} 線型 {mine:.1f} km，{owner} {km} km，相差 {(mine / km - 1) * 100:+.1f}%"
            if diff > max(km * 0.05, 1):
                fail.append(text)
            elif diff > max(km * 0.02, 1):
                warn.append(text)
            else:
                issues.append(dict(severity="info", target=lid, message=text))
            if i == 0 and j == len(keys) - 1:
                line["lengthKm"] = km
            else:
                skip.append("官方里程沒有涵蓋整條線，officialLengthKm 填 null，只比對有官方數值的區間")
            # KORAIL 位置表有不少站寫錯（例如羅州差 49 km）。相差超過 500 m 時，看兩個獨立的佐證：
            # Wikidata 座標在 500 m 內，而且 OSM 位置推得的站間距離與官方里程相符。兩者都支持 OSM 才降為警告
            # （車站位置若是錯的，前後兩段里程都會對不上，所以有一段相符就夠）
            for i, j, km in [] if hsr else [x for x in pairs if x[1] - x[0] < len(keys) - 1]:
                if abs(along[j] - along[i] - km) <= max(km * 0.05, 1):
                    proven.update((order[i], order[j]))
            for ko, (dk, s) in disputed.items():
                dw = min((geod.inv(s["lon"], s["lat"], lo2, la2)[2] for lo2, la2 in wd.get(norm(ko), [])), default=1e9)
                text = f"{ko} OSM 與 KORAIL 座標相差 {dk:.0f} m（> 500 m）"
                if dw <= 500 and ko in proven:
                    warn.append(f"{text}；Wikidata 座標只差 {dw:.0f} m，站間距離也與 KORAIL 里程相符，判定是 KORAIL 座標表有誤，採用 OSM")
                else:
                    fail.append(f"{text}，Wikidata 相差 {dw:.0f} m，站間里程{'相符' if ko in proven else '沒有可比的官方數值'}")
            for i, j, km in pairs:
                if (j == i + 1 or not hsr and j - i < len(keys) - 1) and abs(along[j] - along[i] - km) > max(km * 0.05, 1):
                    warn.append(f"{line['stations'][i][1]}–{line['stations'][j][1]} 線型 {along[j] - along[i]:.1f} km，"
                                f"{owner} {km} km")
        else:
            skip.append("沒有官方里程（officialLengthKm 為 null），里程比對略過")
        report[lid] = compared
        skip.append("只有 OSM 一份線型，線型位置比對略過，confidence 最高 partial")
        if not has_official:
            fail.append("只有 OSM（tier 4）與 Wikipedia（tier 5），沒有 tier 1／2 來源")
        src_ids = ["osm"] + line["stationSources"] + sorted({x for q in seq for x in station_rec[q]["sourceIds"]} - {"osm"})
        if not hsr:
            src_ids += [SRC_RAIL[k]["id"] for k in ("korail_distance_tables", "korail_station_km", "korail_stop_counts", "korail_commuter_stations")
                        if not (k == "korail_distance_tables" and not line["sheets"] or k == "korail_station_km" and not line["km"])] + [line["wiki"]]
        src_ids = list(dict.fromkeys(src_ids))
        feat = [f"relation/{r}" for r in rel_ids[lid]] or [f"way/{w}" for w in sorted(used_ways)][:200]
        l = line_base(line, [seq], "unverified" if fail else "partial", length, [path], src_ids, feat,
                      f" 線型：OSM 依車站順序逐段最短路徑（共用 {len(used_ways)} 條 way），只取一股。")
        for m in fail:
            issues.append(dict(severity="error", target=lid, message=m))
        for m in warn:
            issues.append(dict(severity="warning", target=lid, message=m))
        for m in skip:
            issues.append(dict(severity="info", target=lid, message="無法比對：" + m))
        (unverified if fail else lines_out).append(l)

    sources_all = {"osm": dict(OSM_SOURCE, sha256=sha256(pbf), version=os.path.basename(pbf).replace(".rail.osm.pbf", "").replace(".osm.pbf", "") + "（只含鐵路，經 Overpass API）"
                               if ".rail." in pbf else os.path.basename(pbf))}
    sources_all.update({k: v for k, v in SOURCES.items() if k.startswith("wp-en-")})
    sources_all["wikidata"] = dict(SRC_WD, sha256=rail_sha["wikidata"], retrievedAt=TODAY)
    for k, s_ in SRC_RAIL.items():
        sources_all[s_["id"]] = dict(s_, sha256=rail_sha[k], retrievedAt=TODAY)
    sources_all.update({l["wiki"]: SOURCES[l["wiki"]] for l in CONVENTIONAL})
    if loc:
        sources_all["korail-station-location"] = dict(SRC_LOC, sha256=shas["loc"][1], retrievedAt=TODAY)
    for f, h in sr_used.items():
        sources_all[SRC_SR[f]["id"]] = dict(SRC_SR[f], sha256=h, retrievedAt=TODAY)
    if route:
        sources_all["korail-ktx-route-stations"] = dict(SRC_ROUTE, sha256=shas["route"][1], retrievedAt=TODAY)
    common = dict(schemaVersion=1, country=COUNTRY, countryName="南韓", dataAsOf=TODAY, generatedAt=TODAY,
                  source="© OpenStreetMap contributors", expectedLineCount=len(LINES), sources=list(sources_all.values()))

    def pack(ls):
        ids = {l["id"] for l in ls}
        st = []
        for s in station_rec.values():
            li = [l["id"] for l in ls if any(s["id"] in q for q in l["stationSequences"])]
            if li:
                st.append(dict(s, lineIds=li))
        sids = {s["id"] for s in st}
        return dict(common, lines=ls, stations=st,
                    issues=[i for i in issues if i["target"] in ids or i["target"] in sids or i["target"] == "*"])

    finish(pack(lines_out), out)
    if unverified:
        finish(pack(unverified), out.replace(".json", ".unverified.json"))
    missing = len(LINES) - len(lines_out) - len(unverified)
    print(f"遺漏路線數（計入 expectedLineCount）：{missing}")
    for l in lines_out + unverified:
        print(f"  {l['id']}\t{l['nameLocal']}\t{l['geometryLengthKm']} km\t{sum(len(q) for q in l['stationSequences'])} 站\t{l['confidence']}")
    if plot:
        import matplotlib
        matplotlib.use("Agg")
        import matplotlib.pyplot as plt
        import warnings
        warnings.filterwarnings("ignore", message="Glyph")
        plt.rcParams["font.family"] = ["AppleGothic", "Apple SD Gothic Neo", "DejaVu Sans"]
        fig, ax = plt.subplots(figsize=(8, 10))
        for l in lines_out + unverified:
            for seg in l["path"]:
                ax.plot([p[1] for p in seg], [p[0] for p in seg], lw=1.2,
                        color="red" if l["confidence"] == "unverified" else l["color"])
        st = list(station_rec.values())
        ax.scatter([s["lon"] for s in st], [s["lat"] for s in st], s=8, c="k", zorder=3)
        for s in (x for x in st if x["major"]):
            ax.annotate(s["nameLocal"], (s["lon"], s["lat"]), fontsize=6)
        ax.set_aspect(1 / math.cos(math.radians(36)))
        fig.savefig(plot, dpi=150, bbox_inches="tight")
        print(f"wrote {plot}")


def main():
    ap = argparse.ArgumentParser()
    ap.add_argument("--mode", choices=["A", "B"], required=True)
    ap.add_argument("--raw", default="raw")
    ap.add_argument("--out", default="rail_KR.json")
    ap.add_argument("--plot", default=None)
    a = ap.parse_args()
    if a.mode == "B":
        build_mode_b(a.out)
    else:
        build_mode_a(a.raw, a.out, a.plot)


if __name__ == "__main__":
    main()
