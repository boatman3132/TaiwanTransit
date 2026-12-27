#!/usr/bin/env python3
"""build_rail_JP.py — 產生搭車通用的日本鐵路資料檔 rail_JP.json

兩種模式：
  模式 B（不需要任何下載檔）：
      python3 -I build_rail_JP.py --mode B --out rail_JP.json
      只輸出路線清單、官方里程、車站順序；path 為 []，車站座標為 null。

  模式 A（需要原始檔）：
      python3 -I build_rail_JP.py --mode A --raw raw --out rail_JP.json
      raw/ 內需要：
        N02-25_GML.zip          國土數值情報 鉄道データ 2025 年度版（CC BY 4.0）
                                https://nlftp.mlit.go.jp/ksj/gml/datalist/KsjTmplt-N02-2025.html
        japan-latest.osm.pbf    Geofabrik 日本檔（ODbL），只用於交叉比對與車站 OSM 編號
                                https://download.geofabrik.de/asia/japan.html
      線型與車站座標全部取自 N02（JGD2011 → WGS84 用 pyproj 轉換）。
      模式 A 會同時產生新幹線 8 條與在來線主要幹線 21 條（CONV_LINES）。

需要的套件：pyproj shapely networkx osmium pyshp matplotlib opencc（模式 A）
"""
from __future__ import annotations

import argparse
import datetime as dt
import glob
import hashlib
import io
import json
import math
import os
import zipfile

TODAY = dt.date.today().isoformat()

# ---------------------------------------------------------------------------
# 來源清單（只列出 2026-12-16 實際打開過的網址）
# ---------------------------------------------------------------------------
CC_BY_SA = dict(
    license="CC BY-SA 4.0（2023-06 之前的編輯為 CC BY-SA 3.0）",
    licenseUrl="https://creativecommons.org/licenses/by-sa/4.0/",
    allowsRedistribution=True, allowsModification=True, allowsCommercialUse=True,
    shareAlike=True,
)
NO_LICENSE = dict(license=None, licenseUrl=None, allowsRedistribution=None,
                  allowsModification=None, allowsCommercialUse=None,
                  shareAlike=None, attribution=None)


def src(id, title, publisher, tier, usage, url, version=None, **lic):
    d = dict(id=id, title=title, publisher=publisher, tier=tier, usage=usage,
             url=url, downloadUrl=None, version=version, retrievedAt="2026-12-16",
             sha256=None)
    d.update(NO_LICENSE)
    d.update(lic)
    return d


def wiki(id, title, url):
    return src(id, title, "Wikipedia 貢獻者", 5, "data", url, None,
               attribution="Wikipedia 貢獻者，CC BY-SA 4.0", **CC_BY_SA)


SOURCES = [
    src("n02", "国土数値情報 鉄道データ（N02）2025年度版", "国土交通省", 1, "verification",
        "https://nlftp.mlit.go.jp/ksj/gml/datalist/KsjTmplt-N02-2025.html",
        "2025年度版（基準日 2025-12-31，JGD2011）",
        license="CC BY 4.0", licenseUrl="https://creativecommons.org/licenses/by/4.0/",
        allowsRedistribution=True, allowsModification=True, allowsCommercialUse=True,
        shareAlike=False, attribution="国土数値情報（鉄道データ）　国土交通省"),
    src("jrc-factsheet", "JR東海 FactSheets 2025（営業キロ）", "東海旅客鉄道", 2, "verification",
        "https://company.jr-central.co.jp/ir/factsheets/_pdf/factsheets2025-02-02.pdf", "2025"),
    src("jre-rosen", "JR東日本 路線別ご利用状況 2020～2024年度（区間・営業キロ）", "東日本旅客鉄道", 2,
        "verification", "https://www.jreast.co.jp/rosen_avr/pdf/rosen02.pdf", "2024年度末"),
    src("jre-stations", "JR東日本 新幹線駅別乗車人員 2019年度", "東日本旅客鉄道", 2, "verification",
        "https://www.jreast.co.jp/passenger/2019_shinkansen.html", "2019年度"),
    src("jrw-density", "JR西日本 2025年度区間別平均通過人員（輸送密度）", "西日本旅客鉄道", 2,
        "verification",
        "https://www.westjr.co.jp/press/article/2026/08/06/items/260806_00_press_yusoumitsudo.pdf",
        "2025年度"),
    src("jrw-tt-971", "JR西日本 おでかけネット時刻表 こだま971号（新大阪→岡山）", "西日本旅客鉄道", 2,
        "verification", "https://timetable.jr-odekake.net/train-timetable/315201?date=20261104",
        "2026-11-04"),
    src("jrw-tt-873", "JR西日本 おでかけネット時刻表 こだま873号（新山口→博多）", "西日本旅客鉄道", 2,
        "verification", "https://timetable.jr-odekake.net/train-timetable/315481?date=20261209",
        "2026-12-09"),
    src("jrk-linekm", "JR九州 営業キロ（線区）", "九州旅客鉄道", 2, "verification",
        "https://www.jrkyushu.co.jp/company/info/data/line_km.html", "2025-03-15"),
    src("jrh-company", "JR北海道 会社概要（路線）", "北海道旅客鉄道", 2, "verification",
        "https://www.jrhokkaido.co.jp/corporate/company/com_02.html", "2026-04-01"),
    src("jrh-shinkansen", "JR北海道 北海道新幹線", "北海道旅客鉄道", 2, "verification",
        "https://www.jrhokkaido.co.jp/corporate/shinkansen/"),
    src("mlit-hakusho-r07", "令和7年版 国土交通白書（新幹線の整備）", "国土交通省", 2, "verification",
        "https://www.mlit.go.jp/hakusyo/mlit/r06/hakusho/r07/html/n2512000.html", "令和7年版"),
    src("mlit-network", "全国の新幹線鉄道網の現状", "国土交通省", 2, "verification",
        "https://www.mlit.go.jp/tetudo/content/001732043.pdf"),
    src("uic-summary", "UIC High Speed Lines in the World 2023 (Summary)", "UIC", 3, "verification",
        "https://css1.uic.org/IMG/pdf/20250618_high-speed_lines_summary.pdf", "2024-12-01 更新"),
    wiki("wp-ja-tokaido", "Wikipedia（日）東海道新幹線", "https://ja.wikipedia.org/wiki/東海道新幹線"),
    wiki("wp-en-tokaido", "Wikipedia（英）Tōkaidō Shinkansen", "https://en.wikipedia.org/wiki/Tōkaidō_Shinkansen"),
    wiki("wp-ja-sanyo", "Wikipedia（日）山陽新幹線", "https://ja.wikipedia.org/wiki/山陽新幹線"),
    wiki("wp-ja-tohoku", "Wikipedia（日）東北新幹線", "https://ja.wikipedia.org/wiki/東北新幹線"),
    wiki("wp-ja-joetsu", "Wikipedia（日）上越新幹線", "https://ja.wikipedia.org/wiki/上越新幹線"),
    wiki("wp-en-joetsu", "Wikipedia（英）Jōetsu Shinkansen", "https://en.wikipedia.org/wiki/Jōetsu_Shinkansen"),
    wiki("wp-ja-hokuriku", "Wikipedia（日）北陸新幹線", "https://ja.wikipedia.org/wiki/北陸新幹線"),
    wiki("wp-en-hokuriku", "Wikipedia（英）Hokuriku Shinkansen", "https://en.wikipedia.org/wiki/Hokuriku_Shinkansen"),
    wiki("wp-ja-hokkaido", "Wikipedia（日）北海道新幹線", "https://ja.wikipedia.org/wiki/北海道新幹線"),
    wiki("wp-ja-kyushu", "Wikipedia（日）九州新幹線", "https://ja.wikipedia.org/wiki/九州新幹線"),
    wiki("wp-en-nishikyushu", "Wikipedia（英）Nishi Kyushu Shinkansen", "https://en.wikipedia.org/wiki/Nishi_Kyushu_Shinkansen"),
    dict(wiki("wp-ja-sobu", "Wikipedia（日）総武本線（各區間營業キロ，只用來核對里程）", "https://ja.wikipedia.org/wiki/総武本線"),
         usage="verification", retrievedAt="2026-12-17"),
    src("jr-kansen", "JRグループ 幹線と地方交通線（幹線一覧）", "JRグループ", 2, "verification",
        "https://jr-group.jp/kansen/", "2026-10-11 更新"),
]

OSM_SOURCE = src("osm", "OpenStreetMap（Geofabrik 日本檔）", "OpenStreetMap contributors", 4, "data",
                 "https://www.openstreetmap.org/copyright",
                 license="ODbL 1.0", licenseUrl="https://opendatacommons.org/licenses/odbl/1-0/",
                 allowsRedistribution=True, allowsModification=True, allowsCommercialUse=True,
                 shareAlike=True, attribution="© OpenStreetMap contributors")

# ---------------------------------------------------------------------------
# 路線清單（步驟 1）。每站：(當地名, 繁中名, 英文名或 None)
#   officialLengthKm：營運公司公布的營業キロ（計費里程）
#   realLengthKm：實際長度（實キロ），用來和線型長度比對；來源見 realLengthSource
# ---------------------------------------------------------------------------
LINES = [
    dict(id="JP-HSR-TOKAIDO", name="東海道新幹線", nameLocal="東海道新幹線", nameEn="Tokaido Shinkansen",
         operator="東海旅客鐵道（JR東海）", maxSpeedKmh=285, openedYear=1964,
         officialLengthKm=552.6, realLengthKm=515.4, realLengthSource="wp-ja-tokaido",
         n02Names=["東海道新幹線"],
         stationSources=["wp-en-tokaido"], verifySources=["jrc-factsheet"],
         notes="營業キロ 552.6 km（JR東海），實キロ 515.4 km（Wikipedia），線型長度與實キロ比對。新大阪與山陽新幹線直通。",
         stations=[("東京", "東京", "Tokyo"), ("品川", "品川", "Shinagawa"), ("新横浜", "新橫濱", "Shin-Yokohama"),
                   ("小田原", "小田原", "Odawara"), ("熱海", "熱海", "Atami"), ("三島", "三島", "Mishima"),
                   ("新富士", "新富士", "Shin-Fuji"), ("静岡", "靜岡", "Shizuoka"), ("掛川", "掛川", "Kakegawa"),
                   ("浜松", "濱松", "Hamamatsu"), ("豊橋", "豐橋", "Toyohashi"), ("三河安城", "三河安城", "Mikawa-Anjō"),
                   ("名古屋", "名古屋", "Nagoya"), ("岐阜羽島", "岐阜羽島", "Gifu-Hashima"), ("米原", "米原", "Maibara"),
                   ("京都", "京都", "Kyoto"), ("新大阪", "新大阪", "Shin-Ōsaka")]),
    dict(id="JP-HSR-SANYO", name="山陽新幹線", nameLocal="山陽新幹線", nameEn="Sanyo Shinkansen",
         operator="西日本旅客鐵道（JR西日本）", maxSpeedKmh=300, openedYear=1972,
         officialLengthKm=644.0, realLengthKm=553.7, realLengthSource="wp-ja-sanyo",
         n02Names=["山陽新幹線"],
         stationSources=["wp-ja-sanyo"], verifySources=["jrw-density", "jrw-tt-971", "jrw-tt-873"],
         notes="營業キロ 644.0 km（JR西日本），實キロ 553.7 km（Wikipedia）。博多與九州新幹線直通。",
         stations=[("新大阪", "新大阪", None), ("新神戸", "新神戶", None), ("西明石", "西明石", None),
                   ("姫路", "姬路", None), ("相生", "相生", None), ("岡山", "岡山", None),
                   ("新倉敷", "新倉敷", None), ("福山", "福山", None), ("新尾道", "新尾道", None),
                   ("三原", "三原", None), ("東広島", "東廣島", None), ("広島", "廣島", None),
                   ("新岩国", "新岩國", None), ("徳山", "德山", None), ("新山口", "新山口", None),
                   ("厚狭", "厚狹", None), ("新下関", "新下關", None), ("小倉", "小倉", None),
                   ("博多", "博多", None)]),
    dict(id="JP-HSR-TOHOKU", name="東北新幹線", nameLocal="東北新幹線", nameEn="Tohoku Shinkansen",
         operator="東日本旅客鐵道（JR東日本）", maxSpeedKmh=None, openedYear=1982,
         officialLengthKm=713.7, realLengthKm=674.9, realLengthSource="wp-ja-tohoku",
         n02Names=["東北新幹線"],
         stationSources=["wp-ja-tohoku"], verifySources=["jre-rosen", "jre-stations"],
         notes="營業キロ 713.7 km（JR東日本），實キロ 674.9 km（Wikipedia）。東京–大宮間軌道由上越、北陸新幹線列車共用，線型只放在本線。",
         stations=[("東京", "東京", None), ("上野", "上野", None), ("大宮", "大宮", None), ("小山", "小山", None),
                   ("宇都宮", "宇都宮", None), ("那須塩原", "那須鹽原", None), ("新白河", "新白河", None),
                   ("郡山", "郡山", None), ("福島", "福島", None), ("白石蔵王", "白石藏王", None),
                   ("仙台", "仙台", None), ("古川", "古川", None), ("くりこま高原", "くりこま高原", None),
                   ("一ノ関", "一ノ關", None), ("水沢江刺", "水澤江刺", None), ("北上", "北上", None),
                   ("新花巻", "新花卷", None), ("盛岡", "盛岡", None), ("いわて沼宮内", "いわて沼宮內", None),
                   ("二戸", "二戶", None), ("八戸", "八戶", None), ("七戸十和田", "七戶十和田", None),
                   ("新青森", "新青森", None)]),
    dict(id="JP-HSR-JOETSU", name="上越新幹線", nameLocal="上越新幹線", nameEn="Joetsu Shinkansen",
         operator="東日本旅客鐵道（JR東日本）", maxSpeedKmh=275, openedYear=1982,
         officialLengthKm=303.6, realLengthKm=269.5, realLengthSource="wp-ja-joetsu",
         n02Names=["上越新幹線"],
         stationSources=["wp-en-joetsu"], verifySources=["jre-rosen", "jre-stations"],
         notes="路線起點為大宮；列車經東北新幹線東京–大宮間直通東京（共用區間線型放在東北新幹線）。越後湯沢–ガーラ湯沢 1.8 km 為冬季限定、法規上屬在來線，不收錄。",
         stations=[("大宮", "大宮", "Ōmiya"), ("熊谷", "熊谷", "Kumagaya"), ("本庄早稲田", "本庄早稻田", "Honjō-Waseda"),
                   ("高崎", "高崎", "Takasaki"), ("上毛高原", "上毛高原", "Jōmō-Kōgen"),
                   ("越後湯沢", "越後湯澤", "Echigo-Yuzawa"), ("浦佐", "浦佐", "Urasa"), ("長岡", "長岡", "Nagaoka"),
                   ("燕三条", "燕三條", "Tsubame-Sanjō"), ("新潟", "新潟", "Niigata")]),
    dict(id="JP-HSR-HOKURIKU", name="北陸新幹線", nameLocal="北陸新幹線", nameEn="Hokuriku Shinkansen",
         operator="東日本旅客鐵道（JR東日本）、西日本旅客鐵道（JR西日本）", maxSpeedKmh=260, openedYear=1997,
         officialLengthKm=470.6, realLengthKm=470.6, realLengthSource="wp-en-hokuriku",
         n02Names=["北陸新幹線"],
         stationSources=["wp-en-hokuriku"], verifySources=["jre-rosen", "jre-stations", "jrw-density"],
         notes="營業キロ 470.6 km＝JR東日本 高崎–上越妙高 176.9 km＋JR西日本 上越妙高–敦賀 293.7 km。路線起點為高崎，列車經上越、東北新幹線直通東京。實キロ沒有找到官方數值，暫用 Wikipedia 的路線長 470.6 km。",
         stations=[("高崎", "高崎", "Takasaki"), ("安中榛名", "安中榛名", "Annaka-Haruna"),
                   ("軽井沢", "輕井澤", "Karuizawa"), ("佐久平", "佐久平", "Sakudaira"), ("上田", "上田", "Ueda"),
                   ("長野", "長野", "Nagano"), ("飯山", "飯山", "Iiyama"), ("上越妙高", "上越妙高", "Jōetsumyōkō"),
                   ("糸魚川", "絲魚川", "Itoigawa"), ("黒部宇奈月温泉", "黑部宇奈月溫泉", "Kurobe-Unazukionsen"),
                   ("富山", "富山", "Toyama"), ("新高岡", "新高岡", "Shin-Takaoka"), ("金沢", "金澤", "Kanazawa"),
                   ("小松", "小松", "Komatsu"), ("加賀温泉", "加賀溫泉", "Kagaonsen"),
                   ("芦原温泉", "蘆原溫泉", "Awaraonsen"), ("福井", "福井", "Fukui"),
                   ("越前たけふ", "越前たけふ", "Echizen-Takefu"), ("敦賀", "敦賀", "Tsuruga")]),
    dict(id="JP-HSR-HOKKAIDO", name="北海道新幹線", nameLocal="北海道新幹線", nameEn="Hokkaido Shinkansen",
         operator="北海道旅客鐵道（JR北海道）", maxSpeedKmh=260, openedYear=2016,
         officialLengthKm=148.8, realLengthKm=148.8, realLengthSource="wp-ja-hokkaido",
         n02Names=["北海道新幹線"],
         stationSources=["wp-ja-hokkaido"], verifySources=["jrh-company", "jrh-shinkansen"],
         notes="新中小国信号場–木古内約 82 km 為與在來線（海峽線）共用的三線軌區間。新中小国、湯の里知内為信號場，不收。260 km/h 為青函隧道部分期間的速度，平時 160 km/h（Wikipedia）。",
         stations=[("新青森", "新青森", None), ("奥津軽いまべつ", "奧津輕いまべつ", None),
                   ("木古内", "木古內", None), ("新函館北斗", "新函館北斗", None)]),
    dict(id="JP-HSR-KYUSHU", name="九州新幹線", nameLocal="九州新幹線", nameEn="Kyushu Shinkansen",
         operator="九州旅客鐵道（JR九州）", maxSpeedKmh=None, openedYear=2004,
         officialLengthKm=288.9, realLengthKm=256.8, realLengthSource="wp-ja-kyushu",
         n02Names=["九州新幹線"],
         stationSources=["wp-ja-kyushu"], verifySources=["jrk-linekm"],
         notes="鹿兒島路線。營業キロ 288.9 km（JR九州），實キロ 256.8 km（Wikipedia）。博多新幹線站由 JR西日本管理。",
         stations=[("博多", "博多", None), ("新鳥栖", "新鳥栖", None), ("久留米", "久留米", None),
                   ("筑後船小屋", "筑後船小屋", None), ("新大牟田", "新大牟田", None), ("新玉名", "新玉名", None),
                   ("熊本", "熊本", None), ("新八代", "新八代", None), ("新水俣", "新水俣", None),
                   ("出水", "出水", None), ("川内", "川內", None), ("鹿児島中央", "鹿兒島中央", None)]),
    dict(id="JP-HSR-NISHIKYUSHU", name="西九州新幹線", nameLocal="西九州新幹線", nameEn="Nishi Kyushu Shinkansen",
         operator="九州旅客鐵道（JR九州）", maxSpeedKmh=260, openedYear=2022,
         officialLengthKm=69.6, realLengthKm=66.0, realLengthSource="wp-en-nishikyushu",
         n02Names=["西九州新幹線"],
         stationSources=["wp-en-nishikyushu"], verifySources=["jrk-linekm"],
         notes="營業キロ 69.6 km（JR九州）；Wikipedia 寫 66.0 km 並說實際建造長度約多 1 km。新鳥栖–武雄溫泉尚未決定整備方式，與博多間以在來線特急接駁。",
         stations=[("武雄温泉", "武雄溫泉", "Takeo-Onsen"), ("嬉野温泉", "嬉野溫泉", "Ureshino-Onsen"),
                   ("新大村", "新大村", "Shin-Ōmura"), ("諫早", "諫早", "Isahaya"), ("長崎", "長崎", "Nagasaki")]),
]

# 縮小地圖仍要顯示的車站（當地名），約占新幹線車站 27%
MAJOR = {"東京", "品川", "新横浜", "静岡", "名古屋", "京都", "新大阪", "新神戸", "岡山", "広島", "小倉", "博多",
         "熊本", "鹿児島中央", "長崎", "武雄温泉", "大宮", "仙台", "盛岡", "新青森", "新函館北斗", "新潟",
         "高崎", "長野", "富山", "金沢", "福井", "敦賀"}

HSR_COLOR = "#E46D1F"


# ---------------------------------------------------------------------------
# 在來線主要幹線（只在模式 A 產生線型；需要 N02）
#   收錄範圍：JRグループ「幹線と地方交通線」頁列為幹線、且線名為「○○本線」的 18 條，
#   加上四國的 3 條幹線（四國沒有以本線命名的路線）。
#   chains：沿線依序的「途經站」（N02 站名），程式在相鄰途經站之間找最短路徑；
#           第一條為本線，其餘為支線或分離區間。支線第一站必須是本線上的站。
#   officialLengthKm：營運公司公布的營業キロ（多家公司時相加），範圍見 kmScope。
#   checkLength：官方數字涵蓋的區間和 chains 相同時才做里程比對。
# ---------------------------------------------------------------------------
CONV_COLOR = "#0B5FA5"


def conv(id_, name, local, operator, n02, chains, km, kmSrc, kmScope, checkLength, notes="", compareKm=None):
    """compareKm：官方里程含貨運支線時，只算收錄區間的里程，用來和線型長度比對"""
    return dict(compareKm=compareKm, id=id_, name=name, nameLocal=local, nameEn=None, operator=operator,
                n02Names=n02, chains=chains, officialLengthKm=km, kmSources=kmSrc,
                kmScope=kmScope, checkLength=checkLength, notes=notes)


CONV_LINES = [
    conv("JP-RAIL-TOKAIDO", "東海道本線", "東海道本線", "JR東日本、JR東海、JR西日本", ["東海道線", "東海道本線"],
         [["東京", "品川", "川崎", "横浜", "大船", "小田原", "熱海", "沼津", "静岡", "浜松", "豊橋", "名古屋",
           "岐阜", "大垣", "米原", "草津", "京都", "新大阪", "大阪", "神戸"]],
         684.6, ["jre-rosen", "jrc-factsheet", "jrw-density"],
         "JR東日本 168.7（東京～熱海，含品川～鶴見新川崎經由等）＋JR東海 360.1＋JR西日本 155.8（米原～神戸など）", False,
         "官方合計含品鶴線等並行與支線區間，線型只收本線一條，不做里程比對。"),
    conv("JP-RAIL-SANYO", "山陽本線", "山陽本線", "JR西日本、JR九州", ["山陽線", "山陽本線"],
         [["神戸", "兵庫", "姫路", "相生", "岡山", "倉敷", "福山", "三原", "広島", "岩国", "徳山", "新山口", "下関", "門司"],
          ["兵庫", "和田岬"]],
         530.8, ["jrw-density"], "JR西日本 神戸～下関＋兵庫～和田岬（総計）；下関～門司（JR九州）沒有取得官方數字", False,
         "下関～門司段沒有官方營業キロ，不做里程比對。"),
    conv("JP-RAIL-TOHOKU", "東北本線", "東北本線", "JR東日本", ["東北線", "東北本線"],
         [["東京", "上野", "日暮里", "王子", "赤羽", "浦和", "大宮", "小山", "宇都宮", "黒磯", "郡山", "福島",
           "仙台", "岩切", "松島", "小牛田", "一ノ関", "北上", "盛岡"],
          ["日暮里", "尾久", "赤羽"], ["赤羽", "武蔵浦和", "大宮"], ["岩切", "利府"]],
         572.0, ["jre-rosen"], "JR東日本 東京～盛岡（王子・尾久經由）／赤羽～大宮（武蔵浦和經由）など", True,
         "盛岡以北已移交第三部門（IGRいわて銀河鉄道、青い森鉄道），不收。"),
    conv("JP-RAIL-CHUO", "中央本線", "中央本線", "JR東日本、JR東海", ["中央線", "中央本線"],
         [["新宿", "立川", "八王子", "高尾", "大月", "甲府", "小淵沢", "岡谷", "みどり湖", "塩尻", "木曽福島",
           "中津川", "多治見", "名古屋"],
          ["神田", "御茶ノ水", "代々木"], ["岡谷", "辰野", "塩尻"]],
         422.6, ["jre-rosen", "jrc-factsheet"], "JR東日本 247.8（神田～代々木／新宿～塩尻，みどり湖・辰野經由）＋JR東海 174.8", True,
         "代々木～新宿在法規上屬山手線，線型在此中斷。"),
    conv("JP-RAIL-SOBU", "總武本線", "総武本線", "JR東日本", ["総武線", "総武本線"],
         [["東京", "錦糸町", "船橋", "千葉", "佐倉", "成東", "旭", "銚子"], ["錦糸町", "両国", "秋葉原", "御茶ノ水"]],
         145.4, ["jre-rosen", "wp-ja-sobu"], "JR東日本 東京～銚子（旭經由）／錦糸町～御茶ノ水など", True,
         "官方 145.4 km 含貨運支線 小岩～金町 8.9 km、小岩～越中島貨物 11.7 km（Wikipedia）；客運區間 120.5＋4.3＝124.8 km，以此與線型比對。",
         compareKm=124.8),
    conv("JP-RAIL-OU", "奧羽本線", "奥羽本線", "JR東日本", ["奥羽線", "奥羽本線"],
         [["福島", "米沢", "山形", "新庄", "湯沢", "大曲", "秋田", "追分", "東能代", "大館", "弘前", "青森"]],
         484.5, ["jre-rosen"], "JR東日本 福島～青森（秋田經由）など", True,
         "福島～新庄有山形新幹線、大曲～秋田有秋田新幹線列車直通（迷你新幹線，屬在來線）；大曲～秋田部分區間為標準軌與窄軌並列，線型只取一條。"),
    conv("JP-RAIL-UETSU", "羽越本線", "羽越本線", "JR東日本", ["羽越線", "羽越本線"],
         [["新津", "新発田", "村上", "鶴岡", "酒田", "羽後本荘", "秋田"]],
         271.7, ["jre-rosen"], "JR東日本 新津～秋田", True),
    conv("JP-RAIL-SHINETSU", "信越本線", "信越本線", "JR東日本", ["信越線", "信越本線"],
         [["直江津", "犀潟", "柏崎", "長岡", "新津", "新潟"], ["高崎", "安中", "横川"], ["篠ノ井", "長野"]],
         175.3, ["jre-rosen"], "JR東日本 高崎～横川／篠ノ井～長野、直江津～新潟など", True,
         "三段互不相連；其間已移交第三部門或廢止，不收。"),
    conv("JP-RAIL-HOKURIKU", "北陸本線", "北陸本線", "JR西日本", ["北陸線", "北陸本線"],
         [["米原", "長浜", "近江塩津", "敦賀"]],
         45.9, ["jrw-density"], "JR西日本 米原～敦賀", True,
         "敦賀以東已移交第三部門（ハピラインふくい等），不收。"),
    conv("JP-RAIL-KANSAI", "關西本線", "関西本線", "JR東海、JR西日本", ["関西線", "関西本線"],
         [["名古屋", "桑名", "四日市", "亀山", "加茂", "木津", "奈良", "王寺", "天王寺", "ＪＲ難波"]],
         174.9, ["jrc-factsheet", "jrw-density"], "JR東海 59.9＋JR西日本 115.0（亀山～ＪＲ難波）", True),
    conv("JP-RAIL-KISEI", "紀勢本線", "紀勢本線", "JR東海、JR西日本", ["紀勢線", "紀勢本線"],
         [["亀山", "津", "松阪", "多気", "尾鷲", "熊野市", "新宮", "串本", "白浜", "紀伊田辺", "御坊", "和歌山", "和歌山市"]],
         384.2, ["jrc-factsheet", "jrw-density"], "JR東海 180.2＋JR西日本 204.0（新宮～和歌山市）", True),
    conv("JP-RAIL-SANIN", "山陰本線", "山陰本線", "JR西日本", ["山陰線", "山陰本線"],
         [["京都", "園部", "福知山", "豊岡", "城崎温泉", "浜坂", "鳥取", "倉吉", "米子", "松江", "出雲市", "浜田",
           "益田", "長門市", "小串", "幡生"], ["長門市", "仙崎"]],
         676.0, ["jrw-density"], "JR西日本 京都～幡生＋長門市～仙崎（総計）", True),
    conv("JP-RAIL-KAGOSHIMA", "鹿兒島本線", "鹿児島本線", "JR九州", ["鹿児島線", "鹿児島本線"],
         [["門司港", "門司", "小倉", "折尾", "博多", "鳥栖", "久留米", "大牟田", "熊本", "八代"],
          ["川内", "鹿児島中央", "鹿児島"]],
         281.6, ["jrk-linekm"], "JR九州 門司港～八代／川内～鹿児島", True,
         "八代～川内已移交肥薩おれんじ鉄道，不收。"),
    conv("JP-RAIL-NAGASAKI", "長崎本線", "長崎本線", "JR九州", ["長崎線", "長崎本線"],
         [["鳥栖", "佐賀", "江北", "肥前鹿島", "諫早", "喜々津", "市布", "浦上", "長崎"], ["喜々津", "長与", "浦上"]],
         148.8, ["jrk-linekm"], "JR九州 鳥栖～長崎", True,
         "官方列的區間是鳥栖～長崎；長与經由的舊線是否計入沒有寫明，若里程比對差異約等於該段長度即為此原因。"),
    conv("JP-RAIL-NIPPO", "日豐本線", "日豊本線", "JR九州", ["日豊線", "日豊本線"],
         [["小倉", "行橋", "中津", "別府", "大分", "佐伯", "延岡", "宮崎", "都城", "国分", "鹿児島"]],
         462.6, ["jrk-linekm"], "JR九州 小倉～鹿児島", True),
    conv("JP-RAIL-HAKODATE", "函館本線", "函館本線", "JR北海道", ["函館線", "函館本線"],
         [["函館", "五稜郭", "七飯", "大沼", "大沼公園", "森", "八雲", "長万部", "倶知安", "小樽", "札幌",
           "岩見沢", "滝川", "深川", "旭川"], ["大沼", "渡島砂原", "森"]],
         458.4, ["jrh-company"], "JR北海道 函館～旭川、大沼～森（2026-04-01 現在）", True,
         "七飯～大沼另有下行專用的藤城線，線型只取一條。長万部～小樽預定在北海道新幹線延伸時移交，目前仍營運。"),
    conv("JP-RAIL-MURORAN", "室蘭本線", "室蘭本線", "JR北海道", ["室蘭線", "室蘭本線"],
         [["長万部", "洞爺", "伊達紋別", "東室蘭", "登別", "苫小牧", "追分", "岩見沢"], ["東室蘭", "室蘭"]],
         218.0, ["jrh-company"], "JR北海道 長万部～岩見沢、室蘭～東室蘭（2026-04-01 現在）", True),
    conv("JP-RAIL-NEMURO", "根室本線", "根室本線", "JR北海道", ["根室線", "根室本線"],
         [["新得", "帯広", "池田", "釧路", "根室"], ["滝川", "富良野"]],
         362.1, ["jrh-company"], "JR北海道 滝川～富良野、新得～根室（2026-04-01 現在）", True,
         "富良野～新得已廢止，路線分成兩段。"),
    conv("JP-RAIL-YOSAN", "予讚線", "予讃線", "JR四國", ["予讃線"],
         [["高松", "坂出", "多度津", "観音寺", "伊予三島", "今治", "松山", "伊予市", "向井原", "伊予長浜",
           "伊予大洲", "八幡浜", "宇和島"]],
         None, [], "沒有取得官方分線營業キロ", False,
         "線型只取向井原～伊予長浜～伊予大洲（海線）；向井原～内子的新線不收。"),
    conv("JP-RAIL-DOSAN", "土讚線", "土讃線", "JR四國", ["土讃線"],
         [["多度津", "琴平", "阿波池田", "大歩危", "高知", "須崎", "窪川"]],
         None, [], "沒有取得官方分線營業キロ", False),
    conv("JP-RAIL-KOTOKU", "高德線", "高徳線", "JR四國", ["高徳線"],
         [["高松", "屋島", "志度", "三本松", "引田", "板野", "池谷", "徳島"]],
         None, [], "沒有取得官方分線營業キロ", False),
]

# OpenCC 轉出來、但台灣不這樣寫的字（伊豫→伊予、武竝→武並、真鶴、八郎潟、本鄉、森岳、弁天島）
ZH_FIX = str.maketrans({"澁": "澀", "戸": "戶", "臺": "台", "豫": "予", "竝": "並", "眞": "真", "郞": "郎",
                        "鄕": "鄉", "嶽": "岳", "辨": "弁"})


def make_zh():
    try:
        import opencc
        a, b = opencc.OpenCC("jp2t"), opencc.OpenCC("t2tw")
        return lambda s: b.convert(a.convert(s)).translate(ZH_FIX), True
    except Exception:
        return lambda s: s, False


def norm(s):
    import unicodedata
    return unicodedata.normalize("NFKC", s or "").replace(" ", "")


def name_key(s):
    """比對站名用：只有寫法不同的算同一站（市ヶ谷／市ケ谷、の／ノ、舊字體、開頭的 JR）"""
    s = norm(s).removesuffix("駅").replace("ヶ", "ケ").replace("ヵ", "カ").replace("ッ", "ツ").replace("の", "ノ")
    return s.removeprefix("JR")


def build_conventional(sections, n02_stations, to_wgs, P, osm, hsr_by_group, issues):
    """回傳 (lines, stations)。lines 內含 confidence；stations 只含新出現的車站（其餘以群組併入新幹線站）。"""
    import networkx as nx
    from pyproj import Geod, Transformer
    from shapely.geometry import LineString, Point
    from shapely.strtree import STRtree

    geod = Geod(ellps="WGS84")
    zh, has_cc = make_zh()
    if not has_cc:
        issues.append(dict(severity="warning", target="*",
                           message="沒有安裝 opencc，在來線車站的繁中名稱暫用日文原字；請 pip install opencc 後重跑"))
    else:
        issues.append(dict(severity="info", target="*",
                           message="在來線車站繁中名稱以 OpenCC（jp2t＋t2tw）自動轉換，再把 澁/戸/臺 改為台灣常用的 澀/戶/台；假名站名維持原樣，需人工抽查"))

    jr_sec = [f for f in sections if P(f, "N02_002") == "2"]
    jr_sta = [f for f in n02_stations if P(f, "N02_002") == "2"]
    avail = sorted({P(f, "N02_003") for f in jr_sec})
    print(f"N02 JR在来線路線名（{len(avail)}）：", "、".join(avail))

    osm_by_key = {}
    for nm, lst in (osm["stations"] if osm else {}).items():
        osm_by_key.setdefault(name_key(nm), []).extend(lst)
    stations = {}      # group -> dict(names, pts, lines, en, osm)
    lines_out = []

    for line in CONV_LINES:
        lid = line["id"]
        res = dict(fail=[], warn=[], skip=[])
        names = set(line["n02Names"])
        feats = [f for f in jr_sec if P(f, "N02_003") in names]
        if not feats:
            res["fail"].append(f"N02 找不到路線名 {line['n02Names']}")
            lines_out.append((line, None, res, []))
            continue
        feats = [dict(f, coords=to_wgs(f["coords"])) for f in feats]
        lons = [c[0] for f in feats for c in f["coords"]]
        lats = [c[1] for f in feats for c in f["coords"]]
        lon0, lat0 = (min(lons) + max(lons)) / 2, (min(lats) + max(lats)) / 2
        fwd = Transformer.from_crs("EPSG:4326", f"+proj=tmerc +lat_0={lat0} +lon_0={lon0} +k=1 +x_0=0 +y_0=0 +ellps=WGS84 +units=m", always_xy=True)
        inv = Transformer.from_crs(fwd.target_crs, "EPSG:4326", always_xy=True)

        def proj(coords):
            xs, ys = zip(*coords)
            X, Y = fwd.transform(xs, ys)
            return list(zip(X, Y))

        G = nx.Graph()
        key, pts_xy, endpoints = {}, {}, []

        def node_for(xy):
            k = (round(xy[0], 1), round(xy[1], 1))
            if k not in key:
                key[k] = len(key)
                pts_xy[key[k]] = xy
            return key[k]

        for f in feats:
            ids_ = [node_for(p) for p in proj(f["coords"])]
            for a, b in zip(ids_[:-1], ids_[1:]):
                if a != b:
                    G.add_edge(a, b, w=math.dist(pts_xy[a], pts_xy[b]))
            endpoints += [ids_[0], ids_[-1]]
        endpoints = sorted(set(endpoints))
        tree = STRtree([Point(pts_xy[e]) for e in endpoints])
        for e in endpoints:
            for j in tree.query(Point(pts_xy[e]).buffer(50)):
                o = endpoints[int(j)]
                if o != e and not G.has_edge(e, o):
                    G.add_edge(e, o, w=math.dist(pts_xy[e], pts_xy[o]))
        edge_list = list(G.edges())
        edge_tree = STRtree([LineString([pts_xy[a], pts_xy[b]]) for a, b in edge_list])
        attached = {}

        def attach(xy):
            """把一點接到最近的線段上：必要時把該線段切開、加一個新節點，回傳節點編號。"""
            k = (round(xy[0], 1), round(xy[1], 1))
            if k in attached:
                return attached[k]
            pt = Point(xy)
            a, b = edge_list[int(edge_tree.nearest(pt))]
            if not G.has_edge(a, b):      # 已被切開過：改找目前圖上最近的邊
                best = min(G.edges(), key=lambda e: LineString([pts_xy[e[0]], pts_xy[e[1]]]).distance(pt))
                a, b = best
            seg = LineString([pts_xy[a], pts_xy[b]])
            q = seg.interpolate(seg.project(pt))
            qxy = (q.x, q.y)
            if math.dist(qxy, pts_xy[a]) < 1.0:
                n = a
            elif math.dist(qxy, pts_xy[b]) < 1.0:
                n = b
            else:
                n = len(pts_xy) + 10_000_000
                pts_xy[n] = qxy
                G.remove_edge(a, b)
                G.add_edge(a, n, w=math.dist(pts_xy[a], qxy))
                G.add_edge(n, b, w=math.dist(qxy, pts_xy[b]))
            attached[k] = n
            return n

        # 這條路線在 N02 的車站
        rsta = {}
        for f in jr_sta:
            if P(f, "N02_003") not in names:
                continue
            lsx = LineString(proj(to_wgs(f["coords"])))
            mid = lsx.interpolate(0.5, normalized=True)
            nm = norm(P(f, "N02_005"))
            grp = P(f, "N02_005g") or P(f, "N02_005c")
            rsta.setdefault(nm, []).append(dict(xy=(mid.x, mid.y), grp=grp, local=P(f, "N02_005")))

        def snap(nm):
            v = rsta.get(norm(nm))
            if not v:
                return None
            return attach(v[0]["xy"])

        def sp(a, b):
            return nx.shortest_path(G, a, b, weight="w")

        chain_paths = []   # 每條 chain：[(node list of sub-path), ...]
        chosen = {}        # 站名 → 本線選用的月台節點
        for ci, chain in enumerate(line["chains"]):
            miss = [s for s in chain if snap(s) is None]
            if miss:
                res["fail"].append(f"途經站在 N02 這條路線找不到：{miss}")
            wps = [snap(s) for s in chain if snap(s) is not None]
            if len(wps) < 2:
                continue
            # 同一站有好幾組月台時（例：大宮的埼京線地下月台、折尾的短絡線月台），選讓前後路程最短的那一組，
            # 否則線型會繞進另一組月台再折返。支線的起點維持本線用的月台，讓兩段接在同一點
            names_in = [s for s in chain if snap(s) is not None]
            for i in range(1 if ci else 0, len(wps)):
                best = None
                for v in rsta.get(norm(names_in[i]), []):
                    n = attach(v["xy"])
                    try:
                        w = sum(nx.shortest_path_length(G, wps[j], n, weight="w")
                                for j in (i - 1, i + 1) if 0 <= j < len(wps))
                    except nx.NetworkXNoPath:
                        continue
                    if best is None or w < best[0] - 1:
                        best = (w, n)
                if best:
                    wps[i] = best[1]
            if ci and names_in[0] in chosen:
                wps[0] = chosen[names_in[0]]
            for s, w in zip(names_in, wps):
                chosen.setdefault(s, w)
            # 把離線型 150 m～3 km、夾在相鄰途經站之間的本線車站補成途經點（排除折返的支線）
            for _ in range(2):
                full = []
                for a, b in zip(wps[:-1], wps[1:]):
                    try:
                        p = sp(a, b)
                    except nx.NetworkXNoPath:
                        p = None
                    full.append(p)
                if any(p is None for p in full):
                    break
                allp = [pts_xy[n] for p in full for n in p]
                if len(allp) < 2:
                    break
                pl = LineString(allp)
                cum = [0.0]
                for p in full:
                    cum.append(cum[-1] + LineString([pts_xy[n] for n in p]).length if len(p) > 1 else cum[-1])
                inserts = []
                for nm, v in rsta.items():
                    pt = Point(v[0]["xy"])
                    d = pl.distance(pt)
                    if 150 < d < 3000:
                        pos = pl.project(pt)
                        k = next((i for i in range(len(full)) if cum[i] <= pos <= cum[i + 1]), None)
                        if k is None:
                            continue
                        s = attach(v[0]["xy"])
                        try:
                            p1, p2 = sp(wps[k], s), sp(s, wps[k + 1])
                        except nx.NetworkXNoPath:
                            continue
                        e1 = {frozenset(e) for e in zip(p1[:-1], p1[1:])}
                        e2 = {frozenset(e) for e in zip(p2[:-1], p2[1:])}
                        others = {frozenset(e) for i, q in enumerate(full) if i != k for e in zip(q[:-1], q[1:])}
                        if e1 & e2 or (e1 | e2) & others:
                            continue   # 會走回頭路：是支線或並行線上的站
                        inserts.append((k, pos, s))
                if not inserts:
                    break
                inserts.sort(key=lambda t: t[1])
                new = []
                for i, w in enumerate(wps):
                    new.append(w)
                    new += [s for k, _, s in inserts if k == i]
                wps = new
            subs = []
            for a, b in zip(wps[:-1], wps[1:]):
                try:
                    subs.append(sp(a, b))
                except nx.NetworkXNoPath:
                    res["fail"].append(f"第 {ci + 1} 段途經點之間線型不相連（缺口大於 50 公尺）")
                    subs.append(None)
            chain_paths.append(subs)

        # 逐段簡化（保留途經點，使支線起點與本線上的點完全相同）
        path_ll, seg_xy, length_km = [], [], 0.0
        for subs in chain_paths:
            pieces = []
            cur = []
            for p in subs:
                if p is None:
                    if len(cur) >= 2:
                        pieces.append(cur)
                    cur = []
                    continue
                xy = [pts_xy[n] for n in p]
                if len(xy) >= 2:
                    s = list(LineString(xy).simplify(10.0, preserve_topology=False).coords)
                else:
                    s = xy
                cur = cur + (s[1:] if cur and cur[-1] == s[0] else s)
            if len(cur) >= 2:
                pieces.append(cur)
            for xy in pieces:
                xs, ys = zip(*xy)
                lon, lat = inv.transform(xs, ys)
                pts = []
                for a, b in zip(lat, lon):
                    q = [round(a, 5), round(b, 5)]
                    if not pts or pts[-1] != q:
                        pts.append(q)
                if len(pts) >= 2:
                    path_ll.append(pts)
                    seg_xy.append(proj([(q[1], q[0]) for q in pts]))
                    length_km += geod.line_length([q[1] for q in pts], [q[0] for q in pts]) / 1000
        length_km = round(length_km, 2)

        # 車站：離線型 80 m 內的本路線 N02 車站，依各段沿線位置排序。
        # 80～150 m 的是並行支線上的站（例：東海道線的荒尾在美濃赤坂支線），不收；
        # 支線與本線並行處，本線已有的站只在支線起訖點才收（例：尾久支線不含西日暮里）
        seqs, on_line = [], set()
        for xy in seg_xy:
            pl = LineString(xy)
            got = []
            for nm, v in rsta.items():
                pt = min((Point(x["xy"]) for x in v), key=pl.distance)   # 幾組月台中最近的
                d = pl.distance(pt)
                if d <= 80:
                    got.append((pl.project(pt), nm, d))
            got.sort()
            got = [g for g in got if g[1] not in on_line or g[0] < 200 or g[0] > pl.length - 200]
            seqs.append([g[1] for g in got])
            for _, nm, d in got:
                on_line.add(nm)
        off = sorted(v_local(rsta, nm) for nm in rsta if nm not in on_line)
        if off:
            issues.append(dict(severity="info", target=lid,
                               message=f"N02 這條路線另有 {len(off)} 站不在選用的線型上（支線或並行區間）：" + "、".join(off)))

        # 里程比對
        if line["checkLength"] and line["officialLengthKm"] and length_km:
            real = line["compareKm"] or line["officialLengthKm"]
            diff = abs(length_km - real)
            pct = diff / real * 100
            if diff <= max(real * 0.02, 1.0):
                pass
            elif pct <= 5:
                res["warn"].append(f"線型 {length_km} km 與營業キロ {real} km 相差 {pct:.1f}%")
            else:
                res["fail"].append(f"線型 {length_km} km 與營業キロ {real} km 相差 {pct:.1f}%")
        else:
            res["skip"].append("官方里程與收錄區間不一致或沒有官方里程，未做里程比對")

        # 與 OSM 線型比對、車站清單比對
        if osm and osm["rail"] and seg_xy:
            allxy = [p for xy in seg_xy for p in xy]
            minx = min(p[0] for p in allxy) - 3000
            maxx = max(p[0] for p in allxy) + 3000
            miny = min(p[1] for p in allxy) - 3000
            maxy = max(p[1] for p in allxy) + 3000
            bbox_ll = (lon0 - 12, lat0 - 8, lon0 + 12, lat0 + 8)
            cand = []
            for w in osm["rail"]:
                if not (bbox_ll[0] <= w[0][0] <= bbox_ll[2] and bbox_ll[1] <= w[0][1] <= bbox_ll[3]):
                    continue
                if len(w) < 2:
                    continue
                ls = LineString(proj(w))
                b = ls.bounds
                if b[2] < minx or b[0] > maxx or b[3] < miny or b[1] > maxy:
                    continue
                cand.append(ls)
            if cand:
                ot = STRtree(cand)
                ds = []
                for xy in seg_xy:
                    pl = LineString(xy)
                    k = 0.0
                    while k <= pl.length:
                        pt = pl.interpolate(k)
                        ds.append(cand[int(ot.nearest(pt))].distance(pt))
                        k += 1000
                ds.sort()
                p95 = ds[int(0.95 * (len(ds) - 1))]
                if p95 > 200:
                    res["fail"].append(f"與 OSM 線型 95% 點距離 {p95:.0f} m")
                elif p95 > 50:
                    res["warn"].append(f"與 OSM 線型 95% 點距離 {p95:.0f} m")
            else:
                res["skip"].append("OSM 沒有對應線型")
            # 車站清單比對。N02 → OSM：500 m 內有同名車站（OSM 多數車站沒標營運者，不能只看 JR）；
            # OSM → N02：線上 150 m 內標為 JR 的車站，N02 要有
            n02set = {nm for s in seqs for nm in s}
            n02keys = {name_key(nm) for nm in n02set}
            osm_near, found = set(), set()
            for nm in n02set:
                for oid, olon, olat, op, en in osm_by_key.get(name_key(nm), []):
                    if any(geod.inv(*inv.transform(*x["xy"]), olon, olat)[2] <= 500 for x in rsta[nm]):
                        found.add(nm)
                        break
            for nm, lst in osm["stations"].items():
                for oid, olon, olat, op, en in lst:
                    if "旅客鉄道" not in op and "JR" not in op.upper():
                        continue
                    if not (bbox_ll[0] <= olon <= bbox_ll[2] and bbox_ll[1] <= olat <= bbox_ll[3]):
                        continue
                    pt = Point(proj([(olon, olat)])[0])
                    if any(LineString(xy).distance(pt) <= 150 for xy in seg_xy):
                        osm_near.add(norm(nm).removesuffix("駅"))
            only_osm = sorted(nm for nm in osm_near if name_key(nm) not in n02keys)
            only_n02 = sorted(n02set - found)
            if only_osm or only_n02:
                msg = []
                if only_n02:
                    msg.append("只在 N02：" + "、".join(only_n02[:40]) + (f"（另有 {len(only_n02) - 40} 站未列出）" if len(only_n02) > 40 else ""))
                if only_osm:
                    msg.append("只在 OSM：" + "、".join(only_osm[:40]) + (f"（另有 {len(only_osm) - 40} 站未列出）" if len(only_osm) > 40 else ""))
                (res["fail"] if len(only_n02) + len(only_osm) > max(2, 0.05 * len(n02set)) else res["warn"]).append(
                    "車站清單與 OSM 不一致（" + "；".join(msg) + "）")
        else:
            res["skip"].append("沒有 OSM，線型位置與車站清單無法交叉比對")

        # 收集車站
        seq_groups = []
        for s in seqs:
            q = []
            for nm in s:
                v = rsta[nm][0]
                g = v["grp"]
                st = stations.setdefault(g, dict(local=v["local"], pts=[], lines=[], grp=g))
                st["pts"] += [inv.transform(*x["xy"]) for x in rsta[nm]]
                if lid not in st["lines"]:
                    st["lines"].append(lid)
                if not q or q[-1] != g:
                    q.append(g)
            seq_groups.append(q)
        lines_out.append((line, dict(path=path_ll, length=length_km), res, seq_groups))

    # 車站 id、座標、OSM 比對
    st_out, gid = [], {}
    for g, st in stations.items():
        lon = sum(p[0] for p in st["pts"]) / len(st["pts"])
        lat = sum(p[1] for p in st["pts"]) / len(st["pts"])
        if g in hsr_by_group:
            gid[g] = hsr_by_group[g]["id"]
            continue
        codes = {"n02_group": g}
        best = None
        for oid, olon, olat, op, en in osm_by_key.get(name_key(st["local"]), []):
            d = geod.inv(lon, lat, olon, olat)[2]
            if best is None or d < best[1]:
                best = (oid, d, en)
        en = None
        if best and best[1] <= 500:
            ident = f"JP-OSM-{best[0]}"
            codes["osm"] = f"way/{best[0][1:]}" if str(best[0]).startswith("W") else f"node/{best[0]}"
            en = best[2] or None
            if best[1] > 200:
                issues.append(dict(severity="warning", target=ident, message=f"N02 與 OSM 車站座標相差 {best[1]:.0f} m"))
        else:
            ident = f"JP-N02-{g}"
            if best:
                issues.append(dict(severity="error", target=ident,
                                   message=f"N02 與 OSM 車站座標相差 {best[1]:.0f} m（超過 500 m）"))
                st["bad"] = True
            elif osm:
                issues.append(dict(severity="warning", target=ident, message="OSM 找不到同名車站，無法比對座標"))
        gid[g] = ident
        st_out.append(dict(id=ident, name=zh(st["local"]), nameLocal=st["local"], nameEn=en,
                           lat=round(lat, 6), lon=round(lon, 6), major=False, codes=codes, lineIds=[],
                           sourceIds=["n02"] + (["osm"] if "osm" in codes else []), _lines=st["lines"]))
    # major：在來線 2 條以上交會、路線端點，或新幹線站（新幹線站另行處理）
    ends = set()
    for line, geo, res, sg in lines_out:
        for q in sg:
            if q:
                ends.update({q[0], q[-1]})
    for s in st_out:
        g = s["codes"]["n02_group"]
        s["major"] = len(s.pop("_lines")) >= 2 or g in ends
        if stations[g].get("bad"):
            s["_bad"] = True

    result = []
    for line, geo, res, sg in lines_out:
        bad = any(stations[g].get("bad") for q in sg for g in q)
        if bad:
            res["fail"].append("有車站座標比對不通過")
        result.append((line, geo, res, [[gid[g] for g in q] for q in sg if q]))
    return result, st_out


def v_local(rsta, nm):
    return rsta[nm][0]["local"]


def conv_line_record(line, geo, res, seqs, osm_used, issues):
    lid = line["id"]
    l = dict(id=lid, name=line["name"], nameLocal=line["nameLocal"], nameEn=None, operator=line["operator"],
             color=CONV_COLOR, colorIsOfficial=False, main=True, kind="conventional", status="operating",
             maxSpeedKmh=None, openedYear=None, officialLengthKm=line["officialLengthKm"],
             geometryLengthKm=geo["length"] if geo else None, stationSequences=seqs,
             geometrySourceId="n02", sourceFeatureIds=[f"N02_002=2;N02_003={n}" for n in line["n02Names"]],
             sourceIds=sorted(set(["n02", "jr-kansen"] + line["kmSources"] + (["osm"] if osm_used else []))),
             confidence="partial",
             notes=f"營業キロ範圍：{line['kmScope']}。" + line["notes"],
             path=geo["path"] if geo else [])
    for m in res["fail"]:
        issues.append(dict(severity="error", target=lid, message=m))
    for m in res["warn"]:
        issues.append(dict(severity="warning", target=lid, message=m))
    for m in res["skip"]:
        issues.append(dict(severity="info", target=lid, message="無法比對：" + m))
    issues.append(dict(severity="info", target=lid,
                       message="這次打開的來源沒有寫出英文名、開業年與最高速度，nameEn／openedYear／maxSpeedKmh 填 null；顏色用規格的一般鐵路預設色"))
    if line["officialLengthKm"] is None:
        issues.append(dict(severity="warning", target=lid, message="沒有取得官方分線營業キロ，officialLengthKm 填 null"))
    l["confidence"] = "unverified" if res["fail"] or not geo or not geo["path"] else ("partial" if res["skip"] else "verified")
    return l


# ---------------------------------------------------------------------------
# 共用工具
# ---------------------------------------------------------------------------
def station_registry():
    """依當地站名建立唯一車站（新幹線各站名在日本不重複，同名即同站）。"""
    reg = {}
    order = []
    for line in LINES:
        for local, zh, en in line["stations"]:
            if local not in reg:
                reg[local] = dict(nameLocal=local, name=zh, nameEn=en, lineIds=[], sourceIds=[])
                order.append(local)
            st = reg[local]
            if st["nameEn"] is None and en is not None:
                st["nameEn"] = en
            if line["id"] not in st["lineIds"]:
                st["lineIds"].append(line["id"])
            for s in line["stationSources"]:
                if s not in st["sourceIds"]:
                    st["sourceIds"].append(s)
    return reg, order


def base_line(line):
    return dict(
        id=line["id"], name=line["name"], nameLocal=line["nameLocal"], nameEn=line["nameEn"],
        operator=line["operator"], color=HSR_COLOR, colorIsOfficial=False, main=True,
        kind="highspeed", status="operating", maxSpeedKmh=line["maxSpeedKmh"],
        openedYear=line["openedYear"], officialLengthKm=line["officialLengthKm"],
        geometryLengthKm=None, stationSequences=[], geometrySourceId="n02", sourceFeatureIds=[],
        sourceIds=[], confidence="partial", notes=line["notes"], path=[])


def common_issues():
    iss = []
    for line in LINES:
        if line["maxSpeedKmh"] is None:
            iss.append(dict(severity="info", target=line["id"],
                            message="這次打開的來源沒有寫出營運最高速度，maxSpeedKmh 填 null"))
        iss.append(dict(severity="info", target=line["id"],
                        message="沒有找到官方路線色，color 用規格的高鐵預設色 #E46D1F"))
    iss += [
        dict(severity="warning", target="JP-HSR-NISHIKYUSHU",
             message="里程矛盾：JR九州官網營業キロ 69.6 km；英文 Wikipedia 寫 66.0 km（並稱實際建造約多 1 km）。officialLengthKm 採 JR九州 69.6，實際長度比對暫用 66.0。"),
        dict(severity="info", target="JP-HSR-HOKURIKU",
             message="實キロ沒有官方數值，比對用英文 Wikipedia 的路線長 470.6 km，與營業キロ相同。"),
        dict(severity="warning", target="JP-HSR-SANYO",
             message="車站順序的官方佐證只涵蓋新大阪–岡山（こだま971號）與新山口–博多（こだま873號），岡山–新山口之間 9 站只有 Wikipedia 一個來源。"),
        dict(severity="info", target="JP-HSR-TOKAIDO",
             message="官方佐證只有站數：JR東海 FactSheets 寫新幹線車站共 17 站，與 Wikipedia 的 17 站一致；沒有逐站官方清單。"),
        dict(severity="info", target="JP-HSR-KYUSHU",
             message="JR九州營業キロ頁的駅數寫「4（11）」，與 Wikipedia 12 站（含 JR西日本管理的博多）一致；沒有逐站官方清單。"),
        dict(severity="info", target="JP-HSR-JOETSU",
             message="JR東日本 2019 年度駅別乗車人員列出上越新幹線 9 站（不含大宮），與 Wikipedia 一致；官方資料年份較舊。"),
        dict(severity="info", target="JP-HSR-HOKURIKU",
             message="JR東日本 2019 年度資料只列 JR東日本段 7 站；上越妙高以西 11 站的官方逐站佐證沒有找到，只有 JR西日本各區間營業キロ。"),
    ]
    return iss


def finish(doc, out):
    with open(out, "w", encoding="utf-8") as f:
        json.dump(doc, f, ensure_ascii=False, indent=1)
        f.write("\n")
    print(f"wrote {out}: {len(doc['lines'])} lines, {len(doc['stations'])} stations, "
          f"{os.path.getsize(out)/1024:.1f} KiB")


# ---------------------------------------------------------------------------
# 模式 B
# ---------------------------------------------------------------------------
def build_mode_b(out):
    reg, order = station_registry()
    ids = {local: f"JP-TMP-{i:03d}" for i, local in enumerate(order, 1)}
    lines = []
    for line in LINES:
        l = base_line(line)
        l["stationSequences"] = [[ids[s[0]] for s in line["stations"]]]
        l["sourceIds"] = sorted(set(line["stationSources"] + line["verifySources"] + ["n02"]))
        l["notes"] += " 模式 B：path 留空，建議線型來源為 N02 RailroadSection，篩選 N02_002='1'（JRの新幹線）且 N02_003=" + "／".join(line["n02Names"]) + "。"
        lines.append(l)
    stations = []
    for local in order:
        st = reg[local]
        stations.append(dict(id=ids[local], name=st["name"], nameLocal=local, nameEn=st["nameEn"],
                             lat=None, lon=None, major=local in MAJOR, codes={},
                             lineIds=st["lineIds"], sourceIds=st["sourceIds"]))
    issues = common_issues() + [
        dict(severity="warning", target="*",
             message="模式 B：這次的執行環境連不到 nlftp.mlit.go.jp 與 download.geofabrik.de，所有 path 為 []、車站座標為 null；車站 id 是暫時的 JP-TMP-流水號，模式 A 重跑後會換成 JP-OSM-節點編號。"),
        dict(severity="info", target="*",
             message="車站名稱清單取自 Wikipedia（CC BY-SA，tier 5），以營運公司資料核對；Wikipedia 沒有規定固定的出處文字，attribution 依 CC BY-SA 4.0 條款自行撰寫。模式 A 改用 N02（CC BY 4.0）站名後即可移除 Wikipedia 與相同方式分享的要求。"),
    ]
    used = set()
    for l in lines:
        used.update(l["sourceIds"])
    for s in stations:
        used.update(s["sourceIds"])
    used.update({"uic-summary", "mlit-hakusho-r07", "mlit-network"})
    sources = [s for s in SOURCES if s["id"] in used]
    attrib = [s["attribution"] for s in sources if s["usage"] == "data" and s["attribution"]]
    doc = dict(schemaVersion=1, country="JP", countryName="日本", dataAsOf="2026-12-16",
               generatedAt=TODAY, source="；".join(dict.fromkeys(attrib)),
               expectedLineCount=len(LINES), sources=sources, lines=lines, stations=stations,
               issues=issues)
    finish(doc, out)


# ---------------------------------------------------------------------------
# 模式 A
# ---------------------------------------------------------------------------
def sha256(path):
    h = hashlib.sha256()
    with open(path, "rb") as f:
        for chunk in iter(lambda: f.read(1 << 20), b""):
            h.update(chunk)
    return h.hexdigest()


def load_n02(zip_path):
    """讀取 N02 zip 內的 RailroadSection 與 Station（優先 GeoJSON，否則 Shapefile）。
    回傳 (sections, stations)，每筆為 dict(props=..., coords=[(lon, lat), ...])"""
    zf = zipfile.ZipFile(zip_path)
    names = zf.namelist()

    def pick(kind, ext):
        c = [n for n in names if kind in n and n.lower().endswith(ext)]
        c.sort(key=lambda n: ("UTF-8" not in n and "utf8" not in n.lower(), len(n)))
        return c[0] if c else None

    out = {}
    for kind in ("RailroadSection", "Station"):
        gj = pick(kind, ".geojson")
        feats = []
        if gj:
            data = json.loads(zf.read(gj).decode("utf-8"))
            for f in data["features"]:
                g = f["geometry"]
                parts = [g["coordinates"]] if g["type"] == "LineString" else g["coordinates"]
                for p in parts:
                    feats.append(dict(props=f["properties"], coords=[(c[0], c[1]) for c in p]))
        else:
            import shapefile  # pyshp
            shp = pick(kind, ".shp")
            if not shp:
                raise SystemExit(f"N02 zip 裡找不到 {kind}（GeoJSON 或 Shapefile）")
            base = shp[:-4]
            files = {e: io.BytesIO(zf.read(base + e)) for e in (".shp", ".dbf", ".shx")}
            r = None
            for enc in ("utf-8", "cp932"):
                try:
                    r = shapefile.Reader(shp=files[".shp"], dbf=files[".dbf"], shx=files[".shx"], encoding=enc)
                    fields = [fd[0] for fd in r.fields[1:]]
                    recs = list(r.iterShapeRecords())
                    break
                except UnicodeDecodeError:
                    for b in files.values():
                        b.seek(0)
            for sr in recs:
                props = dict(zip(fields, sr.record))
                pts = sr.shape.points
                idx = list(sr.shape.parts) + [len(pts)]
                for a, b in zip(idx[:-1], idx[1:]):
                    feats.append(dict(props=props, coords=[tuple(p) for p in pts[a:b]]))
        out[kind] = feats
        print(f"N02 {kind}: {len(feats)} parts from {gj or 'shapefile'}")
    return out["RailroadSection"], out["Station"]


def build_mode_a(raw, out, plot):
    import networkx as nx
    from pyproj import Geod, Transformer
    from shapely.geometry import LineString, Point
    from shapely.strtree import STRtree

    geod = Geod(ellps="WGS84")
    jgd_to_wgs = Transformer.from_crs("EPSG:6668", "EPSG:4326", always_xy=True)

    zips = sorted(glob.glob(os.path.join(raw, "N02-25*.zip")))
    if not zips:
        raise SystemExit("raw/ 裡沒有 N02-25*.zip")
    n02_zip = zips[0]
    sections, n02_stations = load_n02(n02_zip)

    def to_wgs(coords):
        xs, ys = zip(*coords)
        lon, lat = jgd_to_wgs.transform(xs, ys)
        return list(zip(lon, lat))

    def P(f, k):
        v = f["props"].get(k)
        return None if v is None else str(v).strip()

    shin_sec = [f for f in sections if P(f, "N02_002") == "1"]
    shin_sta = [f for f in n02_stations if P(f, "N02_002") == "1"]
    avail = sorted({P(f, "N02_003") for f in shin_sec})
    print("N02 新幹線路線名：", avail)

    # ---------- OSM（比對用） ----------
    osm_lines, osm_rail, osm_stations, osm_meta = [], [], {}, {}
    # 優先讀 tools/world-rail/extract_rail_osm.py 抽出的鐵路小檔（內容與原檔相同，只留軌道、車站）
    pbfs = sorted(glob.glob(os.path.join(raw, "*.rail.osm.pbf"))) or (
        sorted(glob.glob(os.path.join(raw, "*.osm.pbf"))) + sorted(glob.glob(os.path.join(raw, "*.osm"))))
    if pbfs:
        import osmium

        def add_station(oid, lon, lat, t):
            rec = (oid, lon, lat, t.get("operator", ""), t.get("name:en"))
            for nm in {t.get("name"), t.get("name:ja")} - {None, ""}:
                osm_stations.setdefault(nm, []).append(rec)

        class H(osmium.SimpleHandler):
            def way(self, w):
                t = w.tags
                area = t.get("railway") in ("station", "halt")
                if not area and (t.get("railway") != "rail" or "service" in t):
                    return
                try:
                    pts = [(n.lon, n.lat) for n in w.nodes]
                except osmium.InvalidLocationError:
                    return
                if area:   # 畫成面的車站：取各頂點的中央
                    add_station(f"W{w.id}", sum(p[0] for p in pts) / len(pts), sum(p[1] for p in pts) / len(pts), t)
                    return
                osm_rail.append(pts)
                if t.get("highspeed") == "yes" or "新幹線" in (t.get("name", "") + t.get("name:ja", "")):
                    osm_lines.append(pts)

            def node(self, n):
                t = n.tags
                if t.get("railway") in ("station", "halt") or (
                        t.get("public_transport") == "station" and t.get("train") == "yes"):
                    add_station(n.id, n.location.lon, n.location.lat, t)

        H().apply_file(pbfs[0], locations=True, idx="flex_mem")
        origin = pbfs[0].replace(".rail.osm.pbf", ".osm.pbf")
        osm_meta = dict(path=pbfs[0], sha=sha256(origin if os.path.exists(origin) else pbfs[0]))
        print(f"OSM: {len(osm_rail)} rail ways（新幹線 {len(osm_lines)}）, {len(osm_stations)} station names")
    else:
        print("警告：raw/ 沒有 OSM 檔，線型位置與車站座標無法交叉比對，confidence 最高 partial")

    issues = common_issues()
    reg, order = station_registry()
    lines_out, unverified_out = [], []
    station_pos = {}      # local name -> list of (lon, lat, grp)
    line_results = {}

    for line in LINES:
        lid = line["id"]
        res = dict(fail=[], warn=[], skip=[])
        feats = [f for f in shin_sec if P(f, "N02_003") in line["n02Names"]]
        if not feats:
            res["fail"].append(f"N02 找不到路線名 {line['n02Names']}")
            line_results[lid] = (None, res)
            continue
        feats = [dict(f, coords=to_wgs(f["coords"])) for f in feats]
        # 局部橫麥卡托投影（公尺）
        lons = [c[0] for f in feats for c in f["coords"]]
        lats = [c[1] for f in feats for c in f["coords"]]
        lon0, lat0 = (min(lons) + max(lons)) / 2, (min(lats) + max(lats)) / 2
        fwd = Transformer.from_crs("EPSG:4326", f"+proj=tmerc +lat_0={lat0} +lon_0={lon0} +k=1 +x_0=0 +y_0=0 +ellps=WGS84 +units=m", always_xy=True)
        inv = Transformer.from_crs(fwd.target_crs, "EPSG:4326", always_xy=True)

        def proj(coords):
            xs, ys = zip(*coords)
            X, Y = fwd.transform(xs, ys)
            return list(zip(X, Y))

        # 建圖：頂點為節點，端點 50 公尺內合併
        G = nx.Graph()
        key = {}
        pts_xy = {}

        def node_for(xy):
            k = (round(xy[0], 1), round(xy[1], 1))
            if k not in key:
                key[k] = len(key)
                pts_xy[key[k]] = xy
            return key[k]

        endpoints = []
        for f in feats:
            xy = proj(f["coords"])
            ids_ = [node_for(p) for p in xy]
            for a, b in zip(ids_[:-1], ids_[1:]):
                if a != b:
                    G.add_edge(a, b, w=math.dist(pts_xy[a], pts_xy[b]))
            endpoints += [ids_[0], ids_[-1]]
        endpoints = sorted(set(endpoints))
        merged = 0
        if endpoints:
            tree = STRtree([Point(pts_xy[e]) for e in endpoints])
            for i, e in enumerate(endpoints):
                for j in tree.query(Point(pts_xy[e]).buffer(50)):
                    o = endpoints[int(j)]
                    if o != e and not G.has_edge(e, o):
                        d = math.dist(pts_xy[e], pts_xy[o])
                        if 1.0 <= d <= 50.0 or d < 1.0:
                            G.add_edge(e, o, w=d)
                            merged += 1
        node_ids = list(pts_xy.keys())
        node_tree = STRtree([Point(pts_xy[n]) for n in node_ids])

        # N02 車站：取車站線段沿線中點
        n02_sta = {}
        for f in shin_sta:
            if P(f, "N02_003") not in line["n02Names"]:
                continue
            ls = LineString(to_wgs(f["coords"]))
            lsx = LineString(proj(list(ls.coords)))
            mid = lsx.interpolate(0.5, normalized=True)
            lon, lat = inv.transform(mid.x, mid.y)
            n02_sta.setdefault(P(f, "N02_005"), []).append((lon, lat, P(f, "N02_005g"), (mid.x, mid.y),
                                                            (lsx.coords[0], lsx.coords[-1])))

        seq_names = [s[0] for s in line["stations"]]
        missing = [s for s in seq_names if s not in n02_sta]
        if missing:
            res["fail"].append(f"N02 缺站：{missing}")
        extra = [s for s in n02_sta if s not in seq_names]
        if extra:
            res["fail"].append(f"N02 有清單外的站：{extra}")

        # 沿車站順序找最短路徑
        segs, cur = [], []
        snapped = {}
        for s in seq_names:
            if s in n02_sta:
                x, y = n02_sta[s][0][3]
                snapped[s] = node_ids[int(node_tree.nearest(Point(x, y)))]
        # 起訖站延伸到月台外側那一端，和直通的下一條新幹線接起來（博多、新大阪、高崎…，停在月台中點會有數百公尺缺口）
        for s, nb in ((seq_names[0], seq_names[1]), (seq_names[-1], seq_names[-2])):
            if s in snapped and nb in snapped:
                far = [node_ids[int(node_tree.nearest(Point(e)))] for e in n02_sta[s][0][4]]
                dist = nx.single_source_dijkstra_path_length(G, snapped[nb], weight="w")
                snapped[s] = max((n for n in far + [snapped[s]] if n in dist), key=dist.get, default=snapped[s])
        prev = None
        for s in seq_names:
            if s not in snapped:
                prev = None
                continue
            if prev is not None:
                try:
                    p = nx.shortest_path(G, snapped[prev], snapped[s], weight="w")
                    pxy = [pts_xy[n] for n in p]
                    cur = cur + (pxy[1:] if cur and cur[-1] == pxy[0] else pxy)
                except nx.NetworkXNoPath:
                    res["fail"].append(f"{prev}–{s} 之間線型不相連（缺口大於 50 公尺）")
                    if len(cur) >= 2:
                        segs.append(cur)
                    cur = []
            prev = s
        if len(cur) >= 2:
            segs.append(cur)

        path_ll, length_km = [], 0.0
        for seg in segs:
            simp = LineString(seg).simplify(10.0, preserve_topology=False)
            xs, ys = zip(*simp.coords)
            lon, lat = inv.transform(xs, ys)
            pts = []
            for a, b in zip(lat, lon):
                q = [round(a, 5), round(b, 5)]
                if not pts or pts[-1] != q:
                    pts.append(q)
            if len(pts) >= 2:
                path_ll.append(pts)
                length_km += geod.line_length([p[1] for p in pts], [p[0] for p in pts]) / 1000
        length_km = round(length_km, 2)

        # 里程比對（用實際長度）
        real = line["realLengthKm"]
        if real and length_km:
            diff = abs(length_km - real)
            pct = diff / real * 100
            tol = max(real * 0.02, 1.0)
            res["lengthPct"] = round(pct, 2)
            if diff <= tol:
                pass
            elif pct <= 5:
                res["warn"].append(f"線型 {length_km} km 與實キロ {real} km 相差 {pct:.1f}%")
            else:
                res["fail"].append(f"線型 {length_km} km 與實キロ {real} km 相差 {pct:.1f}%")

        # 車站到線型距離、沿線順序
        if path_ll:
            allxy = [p for seg in path_ll for p in proj([(q[1], q[0]) for q in seg])]
            pline = LineString(allxy)
            along = []
            for s in seq_names:
                if s not in n02_sta:
                    continue
                x, y = n02_sta[s][0][3]
                d = pline.distance(Point(x, y))
                along.append(pline.project(Point(x, y)))
                if d > 300:
                    res["fail"].append(f"{s} 距線型 {d:.0f} m")
                elif d > 80:
                    res["warn"].append(f"{s} 距線型 {d:.0f} m")
            if any(b < a for a, b in zip(along[:-1], along[1:])):
                res["fail"].append("車站沿線位置順序與 stationSequences 不一致")

        # 與 OSM 線型比對：每 1 公里取點
        if osm_lines and path_ll:
            minx, miny, maxx, maxy = pline.bounds
            cand = []
            for ow in osm_lines:
                if len(ow) < 2:
                    continue
                oxy = proj(ow)
                ls = LineString(oxy)
                if ls.bounds[2] < minx - 5000 or ls.bounds[0] > maxx + 5000 or ls.bounds[3] < miny - 5000 or ls.bounds[1] > maxy + 5000:
                    continue
                cand.append(ls)
            if cand:
                otree = STRtree(cand)
                ds = []
                k = 0.0
                while k <= pline.length:
                    pt = pline.interpolate(k)
                    near = cand[int(otree.nearest(pt))]
                    ds.append(near.distance(pt))
                    k += 1000
                ds.sort()
                p95 = ds[int(0.95 * (len(ds) - 1))]
                res["osmP95m"] = round(p95, 1)
                if p95 > 200:
                    res["fail"].append(f"與 OSM 線型 95% 點距離 {p95:.0f} m")
                elif p95 > 50:
                    res["warn"].append(f"與 OSM 線型 95% 點距離 {p95:.0f} m")
            else:
                res["skip"].append("OSM 沒有對應線型")
        else:
            res["skip"].append("沒有第二份線型可比對")

        for s in seq_names:
            for v in n02_sta.get(s, []):
                station_pos.setdefault(s, []).append(v[:3])
        line_results[lid] = (dict(path=path_ll, length=length_km, merged=merged), res)

    # ---------- 車站 ----------
    stations, sid = [], {}
    st_fail = set()
    for local in order:
        st = reg[local]
        pos = station_pos.get(local)
        if not pos:
            continue
        lon = sum(p[0] for p in pos) / len(pos)
        lat = sum(p[1] for p in pos) / len(pos)
        grp = pos[0][2]
        codes = {"n02_group": grp} if grp else {}
        best = None
        if osm_stations:
            for nm in (local, local + "駅"):
                for oid, olon, olat, *_ in osm_stations.get(nm, []):
                    d = geod.inv(lon, lat, olon, olat)[2]
                    if best is None or d < best[1]:
                        best = (oid, d)
        if best and best[1] <= 500:
            ident = f"JP-OSM-{best[0]}"
            codes["osm"] = f"way/{best[0][1:]}" if str(best[0]).startswith("W") else f"node/{best[0]}"
            if best[1] > 200:
                issues.append(dict(severity="warning", target=ident,
                                   message=f"N02 與 OSM 車站座標相差 {best[1]:.0f} m"))
        else:
            ident = f"JP-N02-{grp}"
            if best:
                st_fail.add(local)
                issues.append(dict(severity="error", target=ident,
                                   message=f"N02 與 OSM 車站座標相差 {best[1]:.0f} m（超過 500 m）"))
            elif osm_stations:
                issues.append(dict(severity="warning", target=ident, message="OSM 找不到同名車站，無法比對座標"))
        sid[local] = ident
        src_ids = ["n02"] + (["osm"] if "osm" in codes else [])
        stations.append(dict(id=ident, name=st["name"], nameLocal=local, nameEn=st["nameEn"],
                             lat=round(lat, 6), lon=round(lon, 6), major=local in MAJOR, codes=codes,
                             lineIds=[], sourceIds=src_ids))

    n02_src = next(s for s in SOURCES if s["id"] == "n02")
    n02_src.update(usage="data", downloadUrl=None, sha256=sha256(n02_zip))
    for line in LINES:
        lid = line["id"]
        geo, res = line_results[lid]
        l = base_line(line)
        seq = [sid[s[0]] for s in line["stations"] if s[0] in sid]
        l["stationSequences"] = [seq] if seq else []
        l["sourceIds"] = sorted(set(["n02"] + line["verifySources"] + (["osm"] if osm_lines else [])))
        l["sourceFeatureIds"] = [f"N02_003={n}" for n in line["n02Names"]]
        if any(s[0] in st_fail for s in line["stations"]):
            res["fail"].append("有車站座標比對不通過")
        if geo:
            l["path"] = geo["path"]
            l["geometryLengthKm"] = geo["length"]
        for m in res["fail"]:
            issues.append(dict(severity="error", target=lid, message=m))
        for m in res["warn"]:
            issues.append(dict(severity="warning", target=lid, message=m))
        for m in res["skip"]:
            issues.append(dict(severity="info", target=lid, message="無法比對：" + m))
        l["confidence"] = "unverified" if res["fail"] or not geo else ("partial" if res["skip"] else "verified")
        l["notes"] += f" 線型長度 {l['geometryLengthKm']} km 對實キロ {line['realLengthKm']} km。"
        (unverified_out if l["confidence"] == "unverified" else lines_out).append(l)

    # ---------- 在來線主要幹線 ----------
    hsr_by_group = {s["codes"]["n02_group"]: s for s in stations if s["codes"].get("n02_group")}
    osm = dict(rail=osm_rail, stations=osm_stations) if (osm_rail or osm_stations) else None
    conv_res, conv_st = build_conventional(sections, n02_stations, to_wgs, P, osm, hsr_by_group, issues)
    for line, geo, res, seqs in conv_res:
        l = conv_line_record(line, geo, res, seqs, bool(osm_rail), issues)
        (unverified_out if l["confidence"] == "unverified" else lines_out).append(l)
    for s in conv_st:
        s.pop("_bad", None)
    stations += conv_st
    n_major = sum(1 for s in stations if s["major"])
    print(f"major 車站 {n_major}/{len(stations)}（{n_major / max(1, len(stations)) * 100:.1f}%）")

    main_ids = {l["id"] for l in lines_out}
    for s in stations:
        s["lineIds"] = [l["id"] for l in lines_out if any(s["id"] in q for q in l["stationSequences"])]
    main_st = [s for s in stations if s["lineIds"]]

    sources = [dict(s) for s in SOURCES if s["id"] == "n02" or s["usage"] == "verification"]
    if osm_lines or osm_stations:
        o = dict(OSM_SOURCE, sha256=osm_meta.get("sha"))
        sources.append(o)
    sources = [s for s in sources if not s["id"].startswith("wp-") or s["usage"] == "verification"]
    attrib = [s["attribution"] for s in sources if s["usage"] == "data" and s["attribution"]]
    common = dict(schemaVersion=1, country="JP", countryName="日本", dataAsOf="2025-12-31",
                  generatedAt=TODAY, source="；".join(dict.fromkeys(attrib)),
                  expectedLineCount=len(LINES) + len(CONV_LINES), sources=sources)
    finish(dict(common, lines=lines_out, stations=main_st,
                issues=[i for i in issues if i["target"] in main_ids or i["target"] in {s["id"] for s in main_st} or i["target"] == "*"]),
           out)
    if unverified_out:
        uout = out.replace(".json", ".unverified.json")
        ust = []
        for s in stations:
            ids = [l["id"] for l in unverified_out if any(s["id"] in q for q in l["stationSequences"])]
            if ids:
                ust.append(dict(s, lineIds=ids))
        uids = {l["id"] for l in unverified_out}
        finish(dict(common, lines=unverified_out, stations=ust,
                    issues=[i for i in issues if i["target"] in uids or i["target"] in {s["id"] for s in ust}]),
               uout)

    if plot:
        import matplotlib
        matplotlib.use("Agg")
        import matplotlib.pyplot as plt
        fig, ax = plt.subplots(figsize=(10, 12))
        for l in lines_out + unverified_out:
            for seg in l["path"]:
                ax.plot([p[1] for p in seg], [p[0] for p in seg], lw=1.2,
                        color="red" if l["confidence"] == "unverified" else l["color"])
        ax.scatter([s["lon"] for s in stations], [s["lat"] for s in stations], s=6, c="k", zorder=3)
        ax.set_aspect(1 / math.cos(math.radians(36)))
        ax.set_title("rail_JP check map")
        fig.savefig(plot, dpi=150, bbox_inches="tight")
        print(f"wrote {plot}")


def main():
    ap = argparse.ArgumentParser()
    ap.add_argument("--mode", choices=["A", "B"], required=True)
    ap.add_argument("--raw", default="raw")
    ap.add_argument("--out", default="rail_JP.json")
    ap.add_argument("--plot", default=None, help="模式 A：輸出檢查地圖 PNG 路徑")
    a = ap.parse_args()
    if a.mode == "B":
        build_mode_b(a.out)
    else:
        build_mode_a(a.raw, a.out, a.plot)


if __name__ == "__main__":
    main()
