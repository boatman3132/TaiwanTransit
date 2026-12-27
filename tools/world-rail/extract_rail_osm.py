#!/usr/bin/env python3
"""從 Geofabrik 國家檔抽出鐵路相關資料（軌道、車站、路線關係與其節點），存成小檔。

    python3 -I extract_rail_osm.py raw/japan-261215.osm.pbf     → raw/japan-261215.rail.osm.pbf

國家檔有 1～3 GB，直接讀要把全國節點座標放進記憶體；抽過之後只剩幾十 MB，
build_rail_JP.py、build_rail_CN.py 會優先讀 *.rail.osm.pbf。需要套件：osmium（pyosmium 4）
"""
import sys

import osmium


def wanted(o):
    t = o.tags
    if o.is_way():
        # 有些車站畫成站房或站區的面，不是一個點
        return t.get("railway") in ("rail", "narrow_gauge", "station", "halt")
    if o.is_relation():
        return t.get("type") in ("route", "route_master") and t.get("route") in ("railway", "tracks")
    return t.get("railway") in ("station", "halt") or (t.get("public_transport") == "station" and t.get("train") == "yes")


def main(src):
    dst = src.replace(".osm.pbf", ".rail.osm.pbf")
    assert dst != src
    n = {"n": 0, "w": 0, "r": 0}
    # 路線關係的成員不另外帶入（成員軌道已經由 railway=rail 收進來）
    with osmium.BackReferenceWriter(dst, ref_src=src, overwrite=True, relation_depth=0) as writer:
        for o in osmium.FileProcessor(src).with_filter(osmium.filter.KeyFilter("railway", "route", "public_transport")):
            if wanted(o):
                writer.add(o)
                n[o.type_str()] += 1
    print(f"wrote {dst}: 車站節點 {n['n']}、軌道（含畫成面的車站）{n['w']}、路線關係 {n['r']}")


if __name__ == "__main__":
    main(sys.argv[1])
