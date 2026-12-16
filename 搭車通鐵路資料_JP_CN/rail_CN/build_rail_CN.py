#!/usr/bin/env python3
"""build_rail_CN.py — 產生搭車通用的中國鐵路資料檔 rail_CN.json

模式 B（不需要下載檔）：
    python3 -I build_rail_CN.py --mode B --out rail_CN.json
    只輸出第一批 3 條高速鐵路的名稱與車站順序；path 為 []、車站座標為 null。
    車站清單只有 Wikipedia（tier 5）一個來源，依規格不能單獨成立，所以全部寫進 rail_CN.unverified.json。

模式 A（需要原始檔，產生全部營運中的高速鐵路）：
    python3 -I build_rail_CN.py --mode A --raw raw --out rail_CN.json --plot map_CN.png
    raw/ 內需要：
      china-latest.osm.pbf   Geofabrik 中國檔（ODbL）  https://download.geofabrik.de/asia/china.html
      station_name.js        （可選）12306 車站名稱表，只用來核對站名，不寫進成果檔
                              https://kyfw.12306.cn/otn/resources/js/framework/station_name.js
    路線清單：OSM 中 type=route、route=railway 的路線關係，有高鐵線路編號（ref 30xx、31xx）或多數成員軌道為高速者；
    去掉聯絡線、疏解線、橋梁，以及整段都包含在另一條路線裡的區段。上下行與站場股道合成單線。
    車站只收 12306 車站表裡有的站（線路所、越行站、未通車車站因此排除）。線型與車站座標全部取自 OSM，
    座標為 WGS84（OSM 原生座標系），不做任何 GCJ-02／BD-09 轉換或偏移。
    先用 tools/world-rail/extract_rail_osm.py 抽成 raw/*.rail.osm.pbf 可以省記憶體與時間（約 75 秒跑完）。

需要的套件（模式 A）：osmium pyproj shapely networkx numpy matplotlib opencc
"""
from __future__ import annotations

import argparse
import datetime as dt
import glob
import hashlib
import json
import math
import os
import re

TODAY = dt.date.today().isoformat()
HSR_COLOR = "#E46D1F"

CC_BY_SA = dict(license="CC BY-SA 4.0", licenseUrl="https://creativecommons.org/licenses/by-sa/4.0/",
                allowsRedistribution=True, allowsModification=True, allowsCommercialUse=True, shareAlike=True,
                attribution="Wikipedia 貢獻者，CC BY-SA 4.0")
NO_LICENSE = dict(license=None, licenseUrl=None, allowsRedistribution=None, allowsModification=None,
                  allowsCommercialUse=None, shareAlike=None, attribution=None)


def src(id, title, publisher, tier, usage, url, version=None, **lic):
    d = dict(id=id, title=title, publisher=publisher, tier=tier, usage=usage, url=url, downloadUrl=None,
             version=version, retrievedAt="2026-12-16", sha256=None)
    d.update(NO_LICENSE)
    d.update(lic)
    return d


SOURCES = [
    src("wp-en-list", "Wikipedia（英）List of high-speed railway lines in China", "Wikipedia 貢獻者", 5, "data",
        "https://en.wikipedia.org/wiki/List_of_high-speed_railway_lines_in_China", "存檔 2026-12-07", **CC_BY_SA),
    src("wp-en-jinghu", "Wikipedia（英）Beijing–Shanghai high-speed railway", "Wikipedia 貢獻者", 5, "data",
        "https://en.wikipedia.org/wiki/Beijing–Shanghai_high-speed_railway", "存檔 2026-12-07", **CC_BY_SA),
    src("wp-en-jingguang", "Wikipedia（英）Beijing–Guangzhou high-speed railway", "Wikipedia 貢獻者", 5, "data",
        "https://en.wikipedia.org/wiki/Beijing–Guangzhou_high-speed_railway", "存檔 2026-11-09", **CC_BY_SA),
    src("wp-en-huhang", "Wikipedia（英）Shanghai–Hangzhou high-speed railway", "Wikipedia 貢獻者", 5, "data",
        "https://en.wikipedia.org/wiki/Shanghai–Hangzhou_high-speed_railway", "存檔 2026-12-07", **CC_BY_SA),
    src("xinhua-20251226", "新華網：5萬公里，中國高鐵跨越神州（2025-12-26）", "新華社", 5, "verification",
        "https://www.news.cn/politics/20251226/6af833e288cb4b5db57577d4efecee89/c.html"),
    src("xinhua-20260929", "新華網：四條線開通「八縱八橫」高鐵網主通道建成86%（2026-09-29）", "新華社", 5, "verification",
        "https://www.news.cn/politics/20260929/449376c463594592be70523cf9215a3c/c.html"),
]
OSM_SOURCE = src("osm", "OpenStreetMap（Geofabrik 中國檔）", "OpenStreetMap contributors", 4, "data",
                 "https://www.openstreetmap.org/copyright",
                 license="ODbL 1.0", licenseUrl="https://opendatacommons.org/licenses/odbl/1-0/",
                 allowsRedistribution=True, allowsModification=True, allowsCommercialUse=True, shareAlike=True,
                 attribution="© OpenStreetMap contributors")
SRC_12306 = src("12306-stations", "中國鐵路12306 車站名稱表（station_name.js）", "中國國家鐵路集團", 2, "verification",
                "https://kyfw.12306.cn/otn/resources/js/framework/station_name.js")

# ---------------------------------------------------------------------------
# 模式 B 第一批：(簡體名, 繁中名, 英文名)
# ---------------------------------------------------------------------------
LINES_B = [
    dict(id="CN-HSR-JINGHU", name="京滬高速鐵路", nameLocal="京沪高速铁路", nameEn="Beijing–Shanghai high-speed railway",
         operator="京滬高速鐵路股份有限公司（國鐵北京、濟南、上海局集團運營）", maxSpeedKmh=350, openedYear=2011,
         lengthKm=1318, lengthNote="全線 1,318 km、正線 1,302 km（Wikipedia）", stationSources=["wp-en-jinghu"],
         notes="天津西站在連絡線上、不在正線，接軌位置這次沒有查到可靠來源，暫不列入車站順序。",
         stations=[("北京南", "北京南", "Beijing South"), ("廊坊", "廊坊", "Langfang"), ("天津南", "天津南", "Tianjin South"),
                   ("沧州西", "滄州西", "Cangzhou West"), ("德州东", "德州東", "Dezhou East"), ("济南西", "濟南西", "Jinan West"),
                   ("泰安", "泰安", "Tai'an"), ("曲阜东", "曲阜東", "Qufu East"), ("滕州东", "滕州東", "Tengzhou East"),
                   ("枣庄", "棗莊", "Zaozhuang"), ("徐州东", "徐州東", "Xuzhou East"), ("宿州东", "宿州東", "Suzhou East"),
                   ("蚌埠南", "蚌埠南", "Bengbu South"), ("定远", "定遠", "Dingyuan"), ("滁州", "滁州", "Chuzhou"),
                   ("南京南", "南京南", "Nanjing South"), ("镇江南", "鎮江南", "Zhenjiang South"),
                   ("丹阳北", "丹陽北", "Danyang North"), ("常州北", "常州北", "Changzhou North"),
                   ("无锡东", "無錫東", "Wuxi East"), ("苏州北", "蘇州北", "Suzhou North"),
                   ("昆山南", "崑山南", "Kunshan South"), ("上海虹桥", "上海虹橋", "Shanghai Hongqiao")]),
    dict(id="CN-HSR-JINGGUANG", name="京廣高速鐵路", nameLocal="京广高速铁路", nameEn="Beijing–Guangzhou high-speed railway",
         operator="中國國家鐵路集團", maxSpeedKmh=350, openedYear=2009,
         lengthKm=2118, lengthNote="北京西–廣州南 2,118 km（Wikipedia 資訊框；站表的廣州南里程為 2,105 km）",
         stationSources=["wp-en-jingguang"],
         notes="由京石、石武、武廣三段客運專線組成，2009–2012 年分段開通，以北京西–廣州南為一條路線。橫店東、樂昌東兩站在 Wikipedia 沒有里程與時刻資料，是否辦理客運需再確認。",
         stations=[("北京西", "北京西", "Beijing West"), ("涿州东", "涿州東", "Zhuozhou East"),
                   ("高碑店东", "高碑店東", "Gaobeidian East"), ("保定东", "保定東", "Baoding East"),
                   ("定州东", "定州東", "Dingzhou East"), ("正定机场", "正定機場", "Zhengding Airport"),
                   ("石家庄", "石家莊", "Shijiazhuang"), ("高邑西", "高邑西", "Gaoyi West"), ("邢台东", "邢台東", "Xingtai East"),
                   ("邯郸东", "邯鄲東", "Handan East"), ("安阳东", "安陽東", "Anyang East"), ("鹤壁东", "鶴壁東", "Hebi East"),
                   ("新乡东", "新鄉東", "Xinxiang East"), ("郑州东", "鄭州東", "Zhengzhou East"),
                   ("许昌东", "許昌東", "Xuchang East"), ("漯河西", "漯河西", "Luohe West"),
                   ("驻马店西", "駐馬店西", "Zhumadian West"), ("明港东", "明港東", "Minggang East"),
                   ("信阳东", "信陽東", "Xinyang East"), ("孝感北", "孝感北", "Xiaogan North"),
                   ("横店东", "橫店東", "Hengdian East"), ("武汉", "武漢", "Wuhan"), ("咸宁北", "咸寧北", "Xianning North"),
                   ("赤壁北", "赤壁北", "Chibi North"), ("岳阳东", "岳陽東", "Yueyang East"), ("汨罗东", "汨羅東", "Miluo East"),
                   ("长沙南", "長沙南", "Changsha South"), ("株洲西", "株洲西", "Zhuzhou West"),
                   ("衡山西", "衡山西", "Hengshan West"), ("衡阳东", "衡陽東", "Hengyang East"),
                   ("耒阳西", "耒陽西", "Leiyang West"), ("郴州西", "郴州西", "Chenzhou West"),
                   ("乐昌东", "樂昌東", "Lechang East"), ("韶关", "韶關", "Shaoguan"), ("英德西", "英德西", "Yingde West"),
                   ("清远", "清遠", "Qingyuan"), ("广州北", "廣州北", "Guangzhou North"),
                   ("广州南", "廣州南", "Guangzhou South")]),
    dict(id="CN-HSR-HUHANG", name="滬杭高速鐵路", nameLocal="沪杭高速铁路", nameEn="Shanghai–Hangzhou high-speed railway",
         operator="中國國家鐵路集團", maxSpeedKmh=350, openedYear=2010,
         lengthKm=None, lengthNote="Wikipedia 資訊框寫 169 km、內文寫 202 km，互相矛盾，officialLengthKm 填 null",
         stationSources=["wp-en-huhang"], notes="",
         stations=[("上海虹桥", "上海虹橋", "Shanghai Hongqiao"), ("上海松江", "上海松江", "Shanghai Songjiang"),
                   ("金山北", "金山北", "Jinshan North"), ("嘉善南", "嘉善南", "Jiashan South"),
                   ("嘉兴南", "嘉興南", "Jiaxing South"), ("桐乡", "桐鄉", "Tongxiang"), ("海宁西", "海寧西", "Haining West"),
                   ("临平南", "臨平南", "Linping South"), ("杭州东", "杭州東", "Hangzhou East")]),
]
MAJOR_B = {"北京南", "北京西", "济南西", "南京南", "上海虹桥", "郑州东", "武汉", "长沙南", "广州南", "杭州东", "石家庄", "徐州东"}


def finish(doc, out):
    # 線型每條路線寫成一行，其餘縮排：內容相同，檔案小很多
    paths = {l["id"]: l["path"] for l in doc["lines"]}
    txt = json.dumps(dict(doc, lines=[dict(l, path=f"@path:{l['id']}@") for l in doc["lines"]]), ensure_ascii=False, indent=1)
    for i, q in paths.items():
        txt = txt.replace(f'"@path:{i}@"', json.dumps(q, separators=(",", ":")))
    with open(out, "w", encoding="utf-8") as f:
        f.write(txt + "\n")
    print(f"wrote {out}: {len(doc['lines'])} lines, {len(doc['stations'])} stations, {os.path.getsize(out) / 1024:.1f} KiB")


def build_mode_b(out):
    reg, order = {}, []
    for line in LINES_B:
        for local, zh, en in line["stations"]:
            if local not in reg:
                reg[local] = dict(name=zh, nameEn=en, lineIds=[], sourceIds=[])
                order.append(local)
            reg[local]["lineIds"].append(line["id"])
            for s in line["stationSources"]:
                if s not in reg[local]["sourceIds"]:
                    reg[local]["sourceIds"].append(s)
    ids = {local: f"CN-TMP-{i:03d}" for i, local in enumerate(order, 1)}
    lines, issues = [], []
    for line in LINES_B:
        lines.append(dict(
            id=line["id"], name=line["name"], nameLocal=line["nameLocal"], nameEn=line["nameEn"],
            operator=line["operator"], color=HSR_COLOR, colorIsOfficial=False, main=True, kind="highspeed",
            status="operating", maxSpeedKmh=line["maxSpeedKmh"], openedYear=line["openedYear"],
            officialLengthKm=line["lengthKm"], geometryLengthKm=None,
            stationSequences=[[ids[s[0]] for s in line["stations"]]], geometrySourceId="osm",
            sourceFeatureIds=[], sourceIds=sorted(set(line["stationSources"] + ["wp-en-list"])),
            confidence="unverified",
            notes=(line["lengthNote"] + "。" + line["notes"] + " 模式 B：path 留空，建議線型來源為 OSM 的 route=railway 路線關係。").strip(),
            path=[]))
        issues.append(dict(severity="warning", target=line["id"],
                           message="車站清單、里程與開通年只有 Wikipedia（tier 5）一個來源；12306 與國鐵集團網站在這次的執行環境連不到，沒有官方佐證，依規格列為 unverified"))
        issues.append(dict(severity="info", target=line["id"],
                           message="officialLengthKm 取自 Wikipedia，不是官方公布值；沒有找到官方路線色，color 用規格的高鐵預設色"))
    issues += [
        dict(severity="warning", target="*",
             message="模式 B：這次的執行環境連不到 download.geofabrik.de 與 kyfw.12306.cn，所有 path 為 []、車站座標為 null，車站 id 為暫時的 CN-TMP-流水號"),
        dict(severity="info", target="*",
             message="繁中名稱依台灣用字由簡體人工轉寫（如「崑山」「台」），需抽查"),
    ]
    stations = [dict(id=ids[l], name=reg[l]["name"], nameLocal=l, nameEn=reg[l]["nameEn"], lat=None, lon=None,
                     major=l in MAJOR_B, codes={}, lineIds=reg[l]["lineIds"], sourceIds=reg[l]["sourceIds"])
                for l in order]
    used = {s for l in lines for s in l["sourceIds"]} | {"osm"} | {s for st in stations for s in st["sourceIds"]} | {"xinhua-20251226", "xinhua-20260929"}
    sources = [s for s in SOURCES if s["id"] in used] + [dict(OSM_SOURCE, usage="verification")]
    common = dict(schemaVersion=1, country="CN", countryName="中國", dataAsOf="2026-12-16", generatedAt=TODAY,
                  source="Wikipedia 貢獻者，CC BY-SA 4.0", expectedLineCount=len(LINES_B), sources=sources)
    finish(dict(common, lines=[], stations=[], issues=[i for i in issues if i["target"] == "*"]), out)
    finish(dict(common, lines=lines, stations=stations, issues=issues), out.replace(".json", ".unverified.json"))


# ---------------------------------------------------------------------------
# 模式 A（OSM）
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


def load_12306(raw):
    p = os.path.join(raw, "station_name.js")
    if not os.path.exists(p):
        return None, None
    txt = open(p, encoding="utf-8", errors="replace").read()
    names = set()
    for rec in txt.split("@")[1:]:
        f = rec.split("|")
        if len(f) > 2:
            names.add(f[1].strip())
    print(f"12306 車站名稱表：{len(names)} 站")
    return names, sha256(p)


# 關係名稱含這些字的是聯絡線、疏解線、動車段走行線或橋梁，不是路線
NOT_A_LINE = re.compile(r"联络|疏解|直通线|走行|发车|立折|折返|绕行|特大桥|三四线|动车段")
# 範圍是高速鐵路；川藏線（拉林段 160 km/h）雖然編號 3004，仍屬一般鐵路
NOT_IN_SCOPE = {"3004"}
PARALLEL_M = 200      # 離已收的線 200 m 內視為同一條路線的另一股軌道
MIN_BRANCH_M = 3000   # 短於 3 km 的剩餘路段視為站場內的另一股，不收
# 遠看地圖時仍要顯示站名的車站：直轄市、省會與大城市的主要高鐵站，加上各地區的主要城市、觀光與邊境城市
MAJOR_A = set("武汉 长沙南 贵阳北 合肥南 石家庄 济南西 昆明南 天津 南昌西 哈尔滨西 长春 沈阳 呼和浩特东 银川 西宁 兰州西 乌鲁木齐 太原南 "
              "福州南 海口东 南宁东 广州南 深圳北 上海虹桥 苏州 无锡 宁波 厦门北 青岛北 大连北 香港西九龙 成都东 重庆西 重庆北 西安北 郑州东 "
              "南京南 杭州东 北京南 北京西 徐州东 洛阳龙门 温州南 桂林北 襄阳东 衡阳东 怀化南 威海 连云港 扬州东 九江 黄山北 泉州 汕头 湛江北 "
              "齐齐哈尔南 佳木斯 牡丹江 延吉西 丹东 大同南 包头 张掖西 嘉峪关南 吐鲁番北 哈密 宝鸡南 延安 大理 三亚 北海 遵义 宜宾 乐山 宜昌东 "
              "万州北 赣州西 蚌埠南 日照西 秦皇岛 赤峰 通辽 唐山 潍坊 烟台西 盐城 南通西 安庆 三门峡南 阜阳西 商丘 邯郸东 百色 六盘水东".split())
# 台灣用字（OpenCC s2tw 之後再修正）
ZH_FIX = [("昆山", "崑山"), ("臺", "台"), ("高速線", "高速鐵路"), ("高鐵", "高速鐵路"), ("客專線", "客運專線"),
          ("客運專線線", "客運專線"), ("城際線", "城際鐵路"), ("武鹹", "武咸"), ("彌矇", "彌蒙"), ("龍巖", "龍岩"),
          ("蘭谿", "蘭溪")]


def han(name):
    """取出站名開頭的中文部分：OSM 在少數民族地區把兩種文字寫在同一個 name 裡"""
    m = re.match(r"[㐀-鿿]+", name.strip())
    n = m.group(0).removesuffix("站") if m else name.strip()
    return {"香港西九龍": "香港西九龙"}.get(n, n)


def build_mode_a(raw, out, plot):
    import networkx as nx
    import numpy as np
    import osmium
    import shapely
    from pyproj import Geod, Transformer
    from shapely.geometry import LineString, Point
    from shapely.ops import substring
    from shapely.strtree import STRtree

    geod = Geod(ellps="WGS84")
    try:
        import opencc
        cc = opencc.OpenCC("s2tw")
        has_cc = True
    except Exception:
        cc, has_cc = None, False

    def to_zh(s):
        s = cc.convert(s) if cc and s else s
        for a, b in ZH_FIX:
            s = s.replace(a, b)
        return s

    # 優先讀 tools/world-rail/extract_rail_osm.py 抽出的鐵路小檔（內容與原檔相同，只留軌道、車站、路線關係）
    pbfs = sorted(glob.glob(os.path.join(raw, "*.rail.osm.pbf"))) or sorted(glob.glob(os.path.join(raw, "*.osm.pbf"))) + sorted(glob.glob(os.path.join(raw, "*.osm")))
    if not pbfs:
        raise SystemExit("raw/ 裡沒有 OSM 檔（china-latest.osm.pbf）")
    pbf = pbfs[-1]

    # 第一輪：路線關係
    rels = {}

    class R(osmium.SimpleHandler):
        def relation(self, r):
            t = r.tags
            if t.get("type") == "route" and t.get("route") == "railway":
                rels[r.id] = dict(tags=dict(t), ways=[m.ref for m in r.members if m.type == "w" and m.role in ("", "main", "forward", "backward")],
                                  nodes={m.ref for m in r.members if m.type == "n"})

    R().apply_file(pbf)
    print(f"OSM route=railway 關係：{len(rels)}")

    # 第二輪：軌道與車站
    ways, stations_osm = {}, {}

    class H(osmium.SimpleHandler):
        def way(self, w):
            t = w.tags
            if t.get("railway") != "rail":
                return
            try:
                pts = [(n.lon, n.lat) for n in w.nodes]
            except osmium.InvalidLocationError:
                return
            if len(pts) >= 2:
                ways[w.id] = dict(pts=pts, hs=t.get("highspeed") == "yes" or (speed(t.get("maxspeed")) or 0) >= 250,
                                  maxspeed=speed(t.get("maxspeed")), service="service" in t,
                                  m=geod.line_length(*zip(*pts)))

        def node(self, n):
            t = n.tags
            if t.get("railway") in ("station", "halt") or (t.get("public_transport") == "station" and t.get("train") == "yes"):
                nm = t.get("name")
                if nm and t.get("station") not in ("subway", "light_rail", "monorail", "tram"):
                    stations_osm[n.id] = dict(name=nm, han=han(nm), en=t.get("name:en"), lon=n.location.lon, lat=n.location.lat)

    H().apply_file(pbf, locations=True, idx="flex_mem")
    print(f"OSM 軌道 {len(ways)}、車站 {len(stations_osm)}")
    names12306, sha12306 = load_12306(raw)
    passenger = lambda sid: names12306 is None or stations_osm[sid]["han"] in names12306 or stations_osm[sid]["name"].removesuffix("站") in names12306

    # 篩出高速鐵路關係：有高鐵線路編號（ref 30xx、31xx），或過半路段標示為高速
    cand, dropped = [], []
    for rid, r in rels.items():
        t = r["tags"]
        ws = list(dict.fromkeys(w for w in r["ways"] if w in ways))
        ref = t.get("ref", "")
        coded = re.fullmatch(r"3[01]\d\d", ref) is not None
        km = sum(ways[w]["m"] for w in ws) / 1000
        if not ws or ref in NOT_IN_SCOPE:
            continue
        hs = sum(ways[w]["m"] for w in ws if ways[w]["hs"]) / 1000 / km
        fast = sum(ways[w]["m"] for w in ws if (ways[w]["maxspeed"] or 0) >= 200) / 1000 / km
        if not (coded or t.get("highspeed") == "yes" or hs >= 0.5):
            continue
        name = t.get("name") or ""
        if not name or NOT_A_LINE.search(name):
            dropped.append((name or f"relation/{rid}", "聯絡線、疏解線、橋梁等，不是路線"))
        elif not coded and fast < 0.5:
            dropped.append((name, "沒有高鐵線路編號，且多數路段速限低於 200 km/h"))
        else:
            cand.append(dict(rid=rid, t=t, ways=ws, km=km, coded=coded, hs=hs, frac=len(ws) / len(set(r["ways"])), nodes=r["nodes"], also=[]))
    # 同一段軌道會同時屬於「整條通道」與「其中一段」兩個關係：由長到短挑，已被收走七成以上的不再列為獨立路線
    cand.sort(key=lambda c: (not c["coded"], -c["km"]))
    taken, chosen = {}, []
    for c in cand:
        shared = {}
        for w in c["ways"]:
            if w in taken:
                shared[taken[w]] = shared.get(taken[w], 0) + ways[w]["m"] / 1000
        if sum(shared.values()) >= 0.7 * c["km"]:
            for o, v in shared.items():
                if v >= 0.2 * c["km"]:
                    next(x for x in chosen if x["rid"] == o)["also"].append(c["t"]["name"])
            dropped.append((c["t"]["name"], "軌道已包含在 " + "、".join(next(x for x in chosen if x["rid"] == o)["t"]["name"] for o in shared)))
            continue
        c["shared"] = {o: v for o, v in shared.items() if v >= 1}
        c["ways"] = [w for w in c["ways"] if w not in taken]
        taken.update({w: c["rid"] for w in c["ways"]})
        chosen.append(c)
    print(f"高速鐵路關係：{len(cand)}，去掉重複區段後 {len(chosen)}")

    issues = [dict(severity="info", target="*", message="線型與車站座標取自 OSM（WGS84），沒有使用任何 GCJ-02／BD-09 來源，也沒有做偏移")]
    if not has_cc:
        issues.append(dict(severity="warning", target="*", message="沒有安裝 opencc，繁中名稱暫用簡體原字"))
    if names12306 is None:
        issues.append(dict(severity="warning", target="*", message="raw/ 沒有 12306 station_name.js，站名沒有官方核對；每條線只剩 OSM 一個來源，全部列入 rail_CN.unverified.json"))

    all_ids = list(ways)
    all_tree = STRtree([LineString(ways[w]["pts"]) for w in all_ids])
    st_ids = list(stations_osm)
    st_tree = STRtree([Point(stations_osm[s]["lon"], stations_osm[s]["lat"]) for s in st_ids])

    def graph(lists):
        """軌道 → 圖（節點座標為公尺）"""
        G, key, xy = nx.Graph(), {}, []
        for pts in lists:
            q = []
            for p in pts:
                k = (round(p[0], 1), round(p[1], 1))
                if k not in key:
                    key[k] = len(xy)
                    xy.append(p)
                q.append(key[k])
            for a, b in zip(q, q[1:]):
                if a != b:
                    G.add_edge(a, b, w=math.dist(xy[a], xy[b]))
        return G, xy

    def dense(wids, proj):
        """軌道圖，相鄰兩股每 100 m 加一條連接（多算 100 m，平常不會跳股）。
        沒有這些連接時，上下行若只在一端相連，最長路徑會去回各走一趟"""
        G, xy = graph([shapely.segmentize(LineString(proj(ways[w]["pts"])), 100.0).coords for w in wids])
        ids = [n for n in G if G.degree(n)]
        pt = shapely.points([xy[n] for n in ids])
        for i, j in zip(*STRtree(pt).query(pt, predicate="dwithin", distance=60.0)):
            a, b = ids[int(i)], ids[int(j)]
            if a < b and not G.has_edge(a, b):
                G.add_edge(a, b, w=math.dist(xy[a], xy[b]) + 100)
        return G, xy

    def longest(G, comp):
        a = next(iter(comp))
        for _ in range(2):
            d = nx.single_source_dijkstra_path_length(G, a, weight="w")
            last, a = a, max(d, key=d.get)
        return nx.dijkstra_path(G, last, a, weight="w")

    def single_track(wids, proj, unserved):
        """把上下行與站場股道合成單線：最長的一股先收，其餘只收離它 200 m 以外、3 km 以上的部分"""
        G, xy = dense(wids, proj)
        runs = []
        while G.number_of_edges():
            for comp in [c for c in nx.connected_components(G)]:
                sub = G.subgraph(comp)
                if sub.size(weight="w") < 500:
                    G.remove_nodes_from(list(comp))
                    continue
                p = longest(sub, comp)
                runs.append([xy[n] for n in p])
                # 走過的地方連同 30 m 內的另一股一起拿掉，加快後面的搜尋（離得遠的仍會留下來檢查）
                t_ = STRtree([LineString(runs[-1])])
                cs = list(comp)
                hit, _ = t_.query(shapely.points([xy[n] for n in cs]), predicate="dwithin", distance=30.0)
                G.remove_nodes_from([cs[int(k)] for k in hit])
        runs.sort(key=lambda r: -LineString(r).length)
        segs = []   # shapely LineString
        for r in runs:
            if not segs:
                segs.append(LineString(r))
                continue
            line = LineString(shapely.segmentize(LineString(r), 100.0).coords)
            if line.length < 500:
                continue
            tree = STRtree(segs)
            pts = shapely.points(np.array(line.coords))
            near = tree.query_nearest(pts, return_distance=True, all_matches=False)
            d = np.empty(len(pts)); who = np.empty(len(pts), int)
            d[near[0][0]] = near[1]; who[near[0][0]] = near[0][1]
            far = d > PARALLEL_M
            i = 0
            added = []
            while i < len(d):
                if not far[i]:
                    i += 1
                    continue
                j = i
                while j + 1 < len(d) and far[j + 1]:
                    j += 1
                lo, hi = i, j
                # 沿自己的軌道往回走到最靠近主線的地方，才不會從 200 m 外橫切過去
                while lo > 0 and d[lo - 1] < d[lo] and d[lo] > 5:
                    lo -= 1
                while hi + 1 < len(d) and d[hi + 1] < d[hi] and d[hi] > 5:
                    hi += 1
                piece = LineString(line.coords[lo:hi + 1]) if hi > lo else None
                a, b = i > 0, j < len(d) - 1
                if piece is not None and piece.length >= (MIN_BRANCH_M if a or b else 1000):
                    if not (a and b and who[lo] == who[hi] and not unserved(piece, segs)
                            and piece.length < 1.6 * abs(segs[who[lo]].project(pts[lo]) - segs[who[hi]].project(pts[hi])) + 2000):
                        added.append((piece, (lo, int(who[lo])) if a else None, (hi, int(who[hi])) if b else None, pts))
                i = j + 1
            for piece, a, b, pts in added:
                c = list(piece.coords)
                ends = []
                for e, at0 in ((a, True), (b, False)):
                    if e is None:
                        continue
                    seg = segs[e[1]]
                    m = seg.project(pts[e[0]])
                    ends.append((at0, e[1], m))
                # 只有一端相接，而且接在另一段的頭或尾：接成同一條
                if len(ends) == 1:
                    at0, k, m = ends[0]
                    L = segs[k].length
                    tail = L - m < 1500
                    head = m < 1500
                    if tail or head:
                        base = substring(segs[k], 0, m) if tail else substring(segs[k], m, L)
                        bc = list(base.coords) if base.geom_type == "LineString" else []
                        if not tail:
                            bc.reverse()
                        cc_ = c if at0 else c[::-1]
                        if bc:
                            segs[k] = LineString(bc + cc_)
                            continue
                for at0, k, m in ends:
                    q = segs[k].interpolate(m)
                    c = [(q.x, q.y)] + c if at0 else c + [(q.x, q.y)]
                if ends and not ends[0][0]:
                    c.reverse()
                segs.append(LineString(c))
        return segs

    def join_gaps(segs, inv, proj):
        """同一條路線前後兩段的缺口（兩端各在不同股道、或中間是他線的軌道）：5 km 內用 OSM 的實際軌道接起來"""
        gaps = []
        while len(segs) > 1:
            best = None
            for i in range(len(segs)):
                for j in range(i + 1, len(segs)):
                    for ei in (0, -1):
                        for ej in (0, -1):
                            g = math.dist(segs[i].coords[ei], segs[j].coords[ej])
                            if g <= 5000 and (best is None or g < best[0]) and (i, j, ei, ej) not in gaps:
                                best = (g, i, j, ei, ej)
            if best is None:
                break
            g, i, j, ei, ej = best
            a, b = segs[i].coords[ei], segs[j].coords[ej]
            mid = []
            if g > 50:
                lon, lat = inv.transform([a[0], b[0]], [a[1], b[1]])
                box = shapely.box(min(lon) - 0.02, min(lat) - 0.02, max(lon) + 0.02, max(lat) + 0.02)
                G, xy = dense([all_ids[int(k)] for k in all_tree.query(box)], proj)
                P = np.array(xy)
                na, nb = (int(np.argmin(np.hypot(P[:, 0] - q[0], P[:, 1] - q[1]))) for q in (a, b))
                if not nx.has_path(G, na, nb) or nx.dijkstra_path_length(G, na, nb, weight="w") > 1.2 * g + 500:
                    gaps.append((i, j, ei, ej))
                    if g > 250:
                        continue
                else:
                    mid = [xy[n] for n in nx.dijkstra_path(G, na, nb, weight="w")]
            ca = list(segs[i].coords) if ei == -1 else list(segs[i].coords)[::-1]
            cb = list(segs[j].coords) if ej == 0 else list(segs[j].coords)[::-1]
            merged = LineString(ca + mid + cb)
            segs = [s for k, s in enumerate(segs) if k not in (i, j)]
            segs.insert(0, merged)
            gaps = []
        return segs

    def reach_station(segs, targets, inv, proj):
        """路線兩端常在進站前就換成別的線的軌道：沿 OSM 軌道把端點接到關係列出的共用車站（5 km 內）"""
        for p in targets:
            if any(x.distance(p) < 120 for x in segs):
                continue
            best = min(((math.dist(x.coords[e], (p.x, p.y)), k, e) for k, x in enumerate(segs) for e in (0, -1)))
            g, k, e = best
            if g > 5000:
                continue
            a = segs[k].coords[e]
            lon, lat = inv.transform([a[0], p.x], [a[1], p.y])
            box = shapely.box(min(lon) - 0.02, min(lat) - 0.02, max(lon) + 0.02, max(lat) + 0.02)
            G, xy = dense([all_ids[int(i)] for i in all_tree.query(box)], proj)
            P = np.array(xy)
            na = int(np.argmin(np.hypot(P[:, 0] - a[0], P[:, 1] - a[1])))
            d, pth = nx.single_source_dijkstra(G, na, weight="w", cutoff=1.5 * g + 800)
            near = [n for n in d if math.dist(xy[n], (p.x, p.y)) < 250]
            if not near:
                continue
            # 走到離車站最近的月台軌道，不往回折
            n = min(near, key=lambda n: math.dist(xy[n], (p.x, p.y)) + 0.2 * d[n])
            ext = [xy[i] for i in pth[n]]
            c = list(segs[k].coords) if e == -1 else list(segs[k].coords)[::-1]
            if len(ext) < 2 or len(c) < 2:
                continue
            # 方向取 300 m 的平均，避免道岔附近的短線段誤判
            back, fwd_ = LineString(c[::-1]).interpolate(300), LineString(ext).interpolate(300)
            v1, v2 = np.subtract(c[-1], back.coords[0]), np.subtract(fwd_.coords[0], ext[0])
            if float(np.dot(v1, v2)) < 0:
                continue
            segs[k] = LineString(c + ext)
        return segs

    lines_out, unverified, station_lines = [], [], {}
    for c in chosen:
        rid, t, wids = c["rid"], c["t"], c["ways"]
        lid = f"CN-HSR-{t['ref']}" if c["coded"] and not any(x["t"].get("ref") == t["ref"] for x in chosen if x is not c) else f"CN-HSR-R{rid}"
        res = dict(fail=[], warn=[], info=["沒有官方里程或第二份線型可比對"])
        pts_all = [p for w in wids for p in ways[w]["pts"]]
        lon0 = sum(p[0] for p in pts_all) / len(pts_all)
        lat0 = sum(p[1] for p in pts_all) / len(pts_all)
        # 等距方位投影：東西向長達 1,700 km 的路線也不會變形太多（長度另用橢球計算）
        fwd = Transformer.from_crs("EPSG:4326", f"+proj=lcc +lat_1={lat0 - 3} +lat_2={lat0 + 3} +lat_0={lat0} +lon_0={lon0} +ellps=WGS84 +units=m", always_xy=True)
        inv = Transformer.from_crs(fwd.target_crs, "EPSG:4326", always_xy=True)
        proj = lambda q: list(zip(*fwd.transform(*zip(*q))))

        # 候選車站：關係列為成員的，加上最近的軌道就是本線的
        line_set = set(wids)
        lons, lats = zip(*pts_all)
        near_st = {}
        for k in st_tree.query(shapely.box(min(lons) - .05, min(lats) - .05, max(lons) + .05, max(lats) + .05)):
            sid = st_ids[int(k)]
            s = stations_osm[sid]
            member = sid in c["nodes"]
            if not member:
                w = all_ids[int(all_tree.nearest(Point(s["lon"], s["lat"])))]
                if w not in line_set:
                    continue
            near_st[sid] = (Point(proj([(s["lon"], s["lat"])])[0]), member)

        def unserved(piece, segs):
            return any(passenger(sid) and piece.distance(p) < 150 and all(x.distance(p) > 400 for x in segs)
                       for sid, (p, _) in near_st.items())

        segs = join_gaps(single_track(wids, proj, unserved), inv, proj)
        if not segs:
            dropped.append((t["name"], "營運中的軌道不到 0.5 km，多半是興建中路線"))
            continue
        segs = reach_station(segs, [p for sid, (p, member) in near_st.items() if member and passenger(sid)], inv, proj)
        segs.sort(key=lambda x: -x.length)

        # 車站歸到最近的線段
        seqs, extra = [[] for _ in segs], []
        for sid, (p, member) in near_st.items():
            ds = [x.distance(p) for x in segs]
            k = min(range(len(ds)), key=ds.__getitem__)
            if ds[k] > (300 if member else 120):
                continue
            if not passenger(sid):
                extra.append(stations_osm[sid]["han"])
                continue
            seqs[k].append((segs[k].project(p), sid, ds[k]))
        for k, q in enumerate(seqs):   # 同一站在 OSM 有兩個節點（高鐵場、普速場）時留近的一個
            q.sort()
            best = {}
            for m, sid, d in q:
                h = stations_osm[sid]["han"]
                if h not in best or d < best[h][2]:
                    best[h] = (m, sid, d)
            seqs[k] = sorted(best.values())
        # 不到兩站、又短的零星路段（多半是興建中路線先接軌的一小段）不收
        keep = [k for k in range(len(segs)) if k == 0 or len(seqs[k]) > 1 or segs[k].length > 20000]
        cut = [round(segs[k].length / 1000, 1) for k in range(len(segs)) if k not in keep]
        segs, seqs = [segs[k] for k in keep], [seqs[k] for k in keep]
        # 方向：照關係的 from → to
        order = [stations_osm[sid]["han"] for _, sid, _ in seqs[0]]
        fr, to = han(t.get("from") or "-"), han(t.get("to") or "-")
        if (to in order and order.index(to) < len(order) / 2) or (fr in order and order.index(fr) >= len(order) / 2):
            segs[0] = LineString(list(segs[0].coords)[::-1])
            seqs[0] = [(segs[0].length - m, sid, d) for m, sid, d in seqs[0]][::-1]
        for k, q in enumerate(seqs):
            for _, sid, d in q:
                if d > 80:
                    res["warn"].append(f"{stations_osm[sid]['han']} 距線型 {d:.0f} m（車站節點在站房或另一側站場）")

        # 簡化；支線起點要留在主線上
        path, length = [], 0.0
        starts = [[x.coords[0] for j, x in enumerate(segs) if j != k] for k in range(len(segs))]
        for k, seg in enumerate(segs):
            cuts = sorted({seg.project(Point(p)) for p in starts[k] if seg.distance(Point(p)) < 0.5})
            parts, last = [], 0.0
            for m in cuts + [seg.length]:
                if m - last > 1:
                    parts.append(substring(seg, last, m))
                    last = m
            pts = []
            for part in parts:
                q = list(part.simplify(10.0, preserve_topology=False).coords)
                pts += q if not pts else q[1:]
            # 端點在站場內換到另一股又折回幾十公尺的尾巴去掉
            for e in (0, -1):
                while len(pts) > 3:
                    p0, p1, p2 = (pts[0], pts[1], pts[2]) if e == 0 else (pts[-1], pts[-2], pts[-3])
                    if math.dist(p0, p1) < 200 and np.dot(np.subtract(p1, p0), np.subtract(p2, p1)) < -0.5 * math.dist(p0, p1) * math.dist(p1, p2):
                        pts.pop(e)
                    else:
                        break
            lon, lat = inv.transform(*zip(*pts))
            q = []
            for la, lo in zip(lat, lon):
                v = [round(la, 5), round(lo, 5)]
                if not q or q[-1] != v:
                    q.append(v)
            path.append(q)
            length += geod.line_length([v[1] for v in q], [v[0] for v in q]) / 1000
        length = round(length, 2)

        sequences = [[f"CN-OSM-{sid}" for _, sid, _ in q] for q in seqs]
        # 支線的車站序列從主線上最近的車站開始
        for k in range(1, len(segs)):
            p0 = Point(segs[k].coords[0])
            for j in range(len(segs)):
                if j != k and sequences[k] and segs[j].distance(p0) < 1 and seqs[j]:
                    m = segs[j].project(p0)
                    near = min(seqs[j], key=lambda x: abs(x[0] - m))
                    nid = f"CN-OSM-{near[1]}"
                    if abs(near[0] - m) < 15000 and nid not in sequences[k]:
                        sequences[k].insert(0, nid)
                    break
        sequences = [q for q in sequences if len(q) > 1] or [q for q in sequences if q][:1]
        n_st = len({x for q in sequences for x in q})
        if len(path) > 1:
            res["warn"].append(f"線型分成 {len(path)} 段：" + "、".join(
                f"{stations_osm[q[0][1]]['han']}–{stations_osm[q[-1][1]]['han']}（{segs[k].length / 1000:.0f} km）" if q else f"沒有車站（{segs[k].length / 1000:.0f} km）"
                for k, q in enumerate(seqs)))
        if cut:
            res["info"].append(f"略過不到兩站的零星路段 {len(cut)} 段，共 {sum(cut):.1f} km")
        if n_st < 2:
            res["fail"].append(f"可辨認的營運車站少於 2 站（{n_st} 站）")
        if extra:
            m = "不在 12306 車站表、未收錄的車站節點：" + "、".join(sorted(set(extra)))
            if len(set(extra)) > 2 * n_st:
                res["fail"].append(m + "（多於收錄的站數，可能大部分還沒通車）")
            else:
                res["info"].append(m)
        if c["frac"] < 0.95:
            res["warn"].append(f"關係成員中只有 {c['frac'] * 100:.0f}% 是營運中軌道（其餘興建中或已拆除），只收營運部分")
        for o, v in c["shared"].items():
            res["info"].append(f"約 {v / 2:.0f} km 與 {rels[o]['tags']['name']} 共用，線型只放在該線")
        if names12306 is None:
            res["fail"].append("只有 OSM 一個來源（沒有 12306 站名表可核對）")
        speeds = {}
        for w in wids:
            if ways[w]["maxspeed"]:
                speeds[ways[w]["maxspeed"]] = speeds.get(ways[w]["maxspeed"], 0) + ways[w]["m"]
        # 最高速度取「至少占 5% 長度」的最大值，避免一小段標錯
        ms = max((v for v, m in speeds.items() if m >= 0.05 * sum(speeds.values())), default=None)
        y = re.match(r"(\d{4})", t.get("start_date", "") or t.get("opening_date", ""))
        nm = t.get("name:zh") or t["name"]
        nm = re.match(r"[㐀-鿿（）()]+", nm).group(0)
        en = t.get("name:en")
        notes = ["maxSpeedKmh 為 OSM 軌道 maxspeed 標籤（設計速度或速限），不是營運速度。"]
        if c["also"]:
            notes.append("包含區段：" + "、".join(to_zh(x) for x in dict.fromkeys(c["also"])) + "。")
        if c["coded"]:
            notes.append(f"OSM 線路編號 {t['ref']}。")
        l = dict(id=lid, name=to_zh(nm), nameLocal=nm, nameEn=en, operator=to_zh(t.get("operator") or "中国铁路"),
                 color=HSR_COLOR if c["hs"] >= 0.5 else "#0B5FA5", colorIsOfficial=False, main=True,
                 kind="highspeed" if c["hs"] >= 0.5 else "upgraded", status="operating",
                 maxSpeedKmh=ms, openedYear=int(y.group(1)) if y else None,
                 officialLengthKm=None, geometryLengthKm=length, stationSequences=sequences, geometrySourceId="osm",
                 sourceFeatureIds=[f"relation/{rid}"], sourceIds=["osm"] + (["12306-stations"] if names12306 is not None else []),
                 confidence="unverified" if res["fail"] else "partial", notes="".join(notes), path=path)
        if not t.get("operator"):
            res["info"].append("OSM 沒有標營運者，依所屬路網填「中國鐵路」")
        for k, sev in (("fail", "error"), ("warn", "warning"), ("info", "info")):
            issues += [dict(severity=sev, target=lid, message=m) for m in res[k]]
        if n_st < 2 and length < 20 and not c["coded"]:
            dropped.append((nm, f"只有 {length:.0f} km、{n_st} 個營運車站，多半是興建中路線先完成的一小段"))
            issues = [i for i in issues if i["target"] != lid]
            continue
        (unverified if res["fail"] else lines_out).append(l)

    order = {"highspeed": 0, "upgraded": 1}
    lines_out.sort(key=lambda l: (order[l["kind"]], l["id"]))
    unverified.sort(key=lambda l: l["id"])
    for l in lines_out + unverified:
        for s in {x for q in l["stationSequences"] for x in q}:
            station_lines.setdefault(s, []).append(l["id"])
    stations, by_name = [], {}
    for s, lids in station_lines.items():
        o = stations_osm[int(s.split("-")[-1])]
        n = len(set(lids))
        en = o["en"]
        stations.append(dict(id=s, name=to_zh(o["han"]), nameLocal=o["han"], nameEn=en,
                             lat=round(o["lat"], 6), lon=round(o["lon"], 6),
                             major=o["han"] in MAJOR_A or n >= 4,
                             codes={"osm": f"node/{s.split('-')[-1]}"}, lineIds=[], sourceIds=["osm"]))
        by_name.setdefault(o["han"], []).append(s)
    for nm, ids in by_name.items():
        if len(ids) > 1:
            issues.append(dict(severity="info", target=ids[0], message=f"{nm} 在 OSM 有 {len(ids)} 個車站節點，分屬不同路線：" + "、".join(ids)))
    origin = pbf.replace(".rail.osm.pbf", ".osm.pbf")
    osm_src = dict(OSM_SOURCE, title=f"OpenStreetMap（Geofabrik {os.path.basename(origin)}）", sha256=sha256(origin if os.path.exists(origin) else pbf))
    snap = re.search(r"-(\d\d)(\d\d)(\d\d)\.", os.path.basename(origin))
    as_of = f"20{snap[1]}-{snap[2]}-{snap[3]}" if snap else TODAY
    osm_src.update(version=as_of, downloadUrl="https://download.geofabrik.de/asia/china.html", retrievedAt=TODAY)
    sources = [osm_src] + ([dict(SRC_12306, sha256=sha12306, retrievedAt=TODAY)] if names12306 is not None else [])
    common = dict(schemaVersion=1, country="CN", countryName="中國", dataAsOf=as_of, generatedAt=TODAY,
                  source="© OpenStreetMap contributors (ODbL)", expectedLineCount=len(lines_out) + len(unverified), sources=sources)

    def pack(ls):
        ids = {l["id"] for l in ls}
        st = []
        for s in stations:
            li = [l["id"] for l in ls if any(s["id"] in q for q in l["stationSequences"])]
            if li:
                st.append(dict(s, lineIds=li))
        sids = {s["id"] for s in st}
        return dict(common, lines=ls, stations=st,
                    issues=[i for i in issues if i["target"] in ids or i["target"] in sids or i["target"] == "*"])

    finish(pack(lines_out), out)
    uv = out.replace(".json", ".unverified.json")
    if unverified:
        finish(pack(unverified), uv)
    print(f"major 車站 {sum(s['major'] for s in stations)}/{len(stations)}；路線清單：")
    for l in lines_out + unverified:
        print(f"  {l['id']}\t{l['name']}\t{l['kind']}\t{l['geometryLengthKm']} km\t{len(l['path'])} 段\t{sum(len(q) for q in l['stationSequences'])} 站\t{l['confidence']}")
    print("沒有列為獨立路線的關係：")
    for n, why in dropped:
        print(f"  {n}\t{why}")
    if plot:
        import matplotlib
        matplotlib.use("Agg")
        import matplotlib.pyplot as plt
        fig, ax = plt.subplots(figsize=(16, 13))
        for l in lines_out + unverified:
            for seg in l["path"]:
                ax.plot([p[1] for p in seg], [p[0] for p in seg], lw=0.9,
                        color="red" if l["confidence"] == "unverified" else HSR_COLOR if l["kind"] == "highspeed" else "#0B5FA5")
        ax.scatter([s["lon"] for s in stations], [s["lat"] for s in stations], s=[9 if s["major"] else 2 for s in stations], c="k", zorder=3)
        ax.set_aspect(1 / math.cos(math.radians(33)))
        fig.savefig(plot, dpi=130, bbox_inches="tight")
        print(f"wrote {plot}")


def main():
    ap = argparse.ArgumentParser()
    ap.add_argument("--mode", choices=["A", "B"], required=True)
    ap.add_argument("--raw", default="raw")
    ap.add_argument("--out", default="rail_CN.json")
    ap.add_argument("--plot", default=None)
    a = ap.parse_args()
    if a.mode == "B":
        build_mode_b(a.out)
    else:
        build_mode_a(a.raw, a.out, a.plot)


if __name__ == "__main__":
    main()
