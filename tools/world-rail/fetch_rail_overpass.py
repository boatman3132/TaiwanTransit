#!/usr/bin/env python3
"""只下載一個國家的鐵路資料（OpenStreetMap，經 Overpass API），不必下載整個國家檔。適合面積小的國家。

    python3 -I tools/world-rail/fetch_rail_overpass.py 34.2,126.2,38.4,129.7 搭車通鐵路資料_JP_CN/rail_KR/raw/south-korea-YYMMDD.rail.osm.pbf

內容與 `extract_rail_osm.py` 抽出的小檔相同（軌道、車站、路線關係），只少了側線（service=*），產生程式本來就不用。範圍內鄰國的鐵路也會一起取回。
範圍是「南緯,西經,北緯,東經」。分成小區逐一查詢，失敗會重試；已經取回的區留在旁邊的 `.tiles/` 資料夾，重跑時不必重抓。
需要 `osmium` 套件。伺服器是公共服務，請不要頻繁執行。
"""
import gzip
import os
import shutil
import sys
import time
import urllib.error
import urllib.parse
import urllib.request

API = "https://overpass-api.de/api/interpreter"
STEP = 0.7   # 每一區幾度


def query(box):
    b = ",".join(f"{v:.4f}" for v in box)
    return f"""[out:xml][timeout:180];
(
  way["railway"="rail"][!"service"]({b});
  node["railway"~"^(station|halt)$"]({b});
  way["railway"~"^(station|halt)$"]({b});
);
(._;>;);
out body;"""


def relations(box):
    # 只要關係本身，不含成員的位置
    return f"""[out:xml][timeout:180];
relation["type"="route"]["route"~"^(railway|tracks)$"]({box});
out body;"""


def fetch(q, path):
    if os.path.exists(path):
        return
    for attempt in range(8):
        req = urllib.request.Request(API, data=urllib.parse.urlencode({"data": q}).encode(),
                                     headers={"User-Agent": "rail-data-import/1.0", "Accept-Encoding": "gzip"})
        try:
            with urllib.request.urlopen(req, timeout=240) as r:
                body = r.read()
                if r.headers.get("Content-Encoding") == "gzip":
                    body = gzip.decompress(body)
            # 查詢逾時等錯誤也會回 200，內容有 <remark>
            if body.rstrip().endswith(b"</osm>") and b"<remark>" not in body:
                with open(path, "wb") as f:
                    f.write(body)
                print(f"{os.path.basename(path)}: {len(body) / 1e6:.1f} MB", flush=True)
                return
            print("回應不完整，重試", flush=True)
        except (OSError, EOFError, urllib.error.URLError) as e:
            print(f"{os.path.basename(path)} 失敗（{e}），重試", flush=True)
        time.sleep(15 * (attempt + 1))
    raise SystemExit("重試多次仍失敗，請稍後再跑一次（已取回的區不會重抓）")


def main(box, dst):
    import osmium

    south, west, north, east = map(float, box.split(","))
    tiles = dst + ".tiles"
    os.makedirs(tiles, exist_ok=True)
    files = [os.path.join(tiles, "relations.osm")]
    fetch(relations(box), files[0])
    la = south
    while la < north:
        lo = west
        while lo < east:
            p = os.path.join(tiles, f"{la:.2f}_{lo:.2f}.osm")
            fetch(query((la, lo, min(la + STEP, north), min(lo + STEP, east))), p)
            files.append(p)
            time.sleep(2)
            lo += STEP
        la += STEP

    objects = {"n": {}, "w": {}, "r": {}}
    for p in files:
        for o in osmium.FileProcessor(p):
            kind = "n" if o.is_node() else "w" if o.is_way() else "r" if o.is_relation() else None
            if kind and o.id not in objects[kind]:
                if kind == "n":
                    objects[kind][o.id] = osmium.osm.mutable.Node(id=o.id, location=(o.location.lon, o.location.lat),
                                                                  tags=dict(o.tags))
                elif kind == "w":
                    objects[kind][o.id] = osmium.osm.mutable.Way(id=o.id, nodes=[n.ref for n in o.nodes], tags=dict(o.tags))
                else:
                    objects[kind][o.id] = osmium.osm.mutable.Relation(
                        id=o.id, members=[(m.type, m.ref, m.role) for m in o.members], tags=dict(o.tags))
    tmp = dst.replace(".osm.pbf", ".tmp.osm.pbf")
    if os.path.exists(tmp):
        os.remove(tmp)
    with osmium.SimpleWriter(tmp) as w:
        for _, o in sorted(objects["n"].items()):
            w.add_node(o)
        for _, o in sorted(objects["w"].items()):
            w.add_way(o)
        for _, o in sorted(objects["r"].items()):
            w.add_relation(o)
    os.replace(tmp, dst)
    shutil.rmtree(tiles)
    print(f"wrote {dst}: 節點 {len(objects['n'])}、軌道與車站面 {len(objects['w'])}、路線關係 {len(objects['r'])}、"
          f"{os.path.getsize(dst) / 1e6:.1f} MB")


if __name__ == "__main__":
    if len(sys.argv) != 3:
        raise SystemExit(__doc__)
    main(*sys.argv[1:])
