# 中國鐵路資料報告（rail_CN）

- 使用模式：**模式 A**（下載原始檔，由程式產生線型）
- 產生日期：2026-12-17，OSM 資料日期：2026-12-15
- 範圍：營運中的高速鐵路（含 200 km/h 級的城際與快速鐵路）。一般鐵路主要幹線沒有定義範圍，沒有做。

重新產生的步驟見 `tools/world-rail/README.md`。線型與車站座標全部取自 OpenStreetMap（WGS84），沒有任何 GCJ-02／BD-09 轉換或偏移；12306 車站表只用來確認車站辦理客運，內容沒有寫進成果檔。

## 1. 摘要

| 項目 | 數值 |
|---|---|
| 路線數（主檔 `rail_CN.json`） | 155（高速 145、200 km/h 級 10） |
| 路線數（未驗證檔） | 4 |
| 車站數（主檔） | 1,457 |
| 線型總長（主檔） | 52,962 km |
| confidence | verified 0／partial 155／unverified 4 |

遺漏路線數（計入 expectedLineCount）：0

`expectedLineCount` = 159，是 OSM 中符合範圍的路線數，不是官方清單的總數。國鐵集團沒有可下載的官方路線清單，所以**無法證明沒有遺漏**。全部主檔路線都是 `partial`：車站有 12306 佐證，但沒有官方里程，也沒有第二份線型可比對。

線型總長不能直接和「全國高鐵營業里程 5 萬公里」（新華社 2025-12-26）相比：這裡也收了城際與 200 km/h 級路線，共線路段只算一次，而且排除了聯絡線。

里程抽查（Wikipedia，tier 5，只作參考）：

| 路線 | Wikipedia | 線型長度 | 差距 |
|---|---|---|---|
| 京滬高速鐵路 | 1,318 km | 1,309 km | -0.7% |
| 京廣高速鐵路 | 2,118 km（北京西–廣州南） | 2,094 km（北京豐台–廣州南） | -1.1% |

## 2. 路線比對表

「未收站」是 OSM 上有、但 12306 車站表沒有的車站節點，多半是越行站、線路所或還沒啟用的車站，名稱列在主檔的 `issues`。

| 路線 | 區間（多段以；分開） | 線型長度 km | 站數 | 未收站 | confidence | OSM 來源 |
|---|---|---|---|---|---|---|
| 京廣高速鐵路 | 北京豐台–廣州南 | 2,094 | 37 | 3 | partial | [relation/12265072](https://www.openstreetmap.org/relation/12265072) |
| 京滬高速鐵路 | 北京南–上海虹橋 | 1,309 | 23 | 2 | partial | [relation/356778](https://www.openstreetmap.org/relation/356778) |
| 京港高速鐵路 | 雄安–合肥北城；光明城–南昌東；廬山–合肥西 | 2,108 | 65 | 2 | partial | [relation/11589056](https://www.openstreetmap.org/relation/11589056) |
| 滬蓉線 | 南京南–成都東 | 1,647 | 34 | 28 | partial | [relation/10694395](https://www.openstreetmap.org/relation/10694395) |
| 京哈高速鐵路 | 北京朝陽–哈爾濱 | 1,217 | 31 | — | partial | [relation/3066901](https://www.openstreetmap.org/relation/3066901) |
| 滬昆高速鐵路 | 上海虹橋–昆明南 | 2,253 | 55 | 3 | partial | [relation/10627959](https://www.openstreetmap.org/relation/10627959) |
| 杭深線 | 杭州東–深圳北 | 1,463 | 55 | 8 | partial | [relation/2052885](https://www.openstreetmap.org/relation/2052885) |
| 京津城際鐵路 | 北京南–濱海 | 163 | 7 | 2 | partial | [relation/6148942](https://www.openstreetmap.org/relation/6148942) |
| 膠濟客運專線 | 青島–大明湖 | 358 | 11 | 6 | partial | [relation/356823](https://www.openstreetmap.org/relation/356823) |
| 石太客運專線 | 石家莊–太原南 | 207 | 5 | 2 | partial | [relation/5399232](https://www.openstreetmap.org/relation/5399232) |
| 徐蘭高速鐵路 | 徐州東–蘭州西 | 1,401 | 29 | 3 | partial | [relation/6651966](https://www.openstreetmap.org/relation/6651966) |
| 成灌線 | 成都–青城山 | 65 | 10 | 2 | partial | [relation/8392930](https://www.openstreetmap.org/relation/8392930) |
| 滬寧城際鐵路 | 上海–南京 | 301 | 21 | — | partial | [relation/1022200](https://www.openstreetmap.org/relation/1022200) |
| 昌九城際鐵路 | 南昌西–九江 | 138 | 6 | 1 | partial | [relation/3184780](https://www.openstreetmap.org/relation/3184780) |
| 海南東環高速鐵路 | 海口–三亞 | 309 | 15 | — | partial | [relation/2129275](https://www.openstreetmap.org/relation/2129275) |
| 沈大高速鐵路 | 瀋陽北–大連北 | 373 | 12 | — | partial | [relation/11631593](https://www.openstreetmap.org/relation/11631593) |
| 長琿城際鐵路 | 長春–琿春 | 473 | 13 | 1 | partial | [relation/11897482](https://www.openstreetmap.org/relation/11897482) |
| 廣深港高速鐵路 | 廣州南–香港西九龍 | 141 | 7 | — | partial | [relation/9405634](https://www.openstreetmap.org/relation/9405634) |
| 津霸客運專線 | 天津西–霸州西 | 73 | 3 | 1 | partial | [relation/13460161](https://www.openstreetmap.org/relation/13460161) |
| 津秦高速鐵路 | 秦皇島–天津西 | 287 | 9 | — | partial | [relation/13471015](https://www.openstreetmap.org/relation/13471015) |
| 合蚌高速鐵路 | 合肥–蚌埠南 | 130 | 5 | — | partial | [relation/5916367](https://www.openstreetmap.org/relation/5916367) |
| 盤營高速鐵路 | 盤錦北–盤錦 | 90 | 2 | — | partial | [relation/8399696](https://www.openstreetmap.org/relation/8399696) |
| 寧杭高速鐵路 | 南京南–杭州東 | 254 | 11 | 1 | partial | [relation/3246605](https://www.openstreetmap.org/relation/3246605) |
| 大西高速鐵路 | 懷仁東–西安北 | 832 | 28 | — | partial | [relation/7248327](https://www.openstreetmap.org/relation/7248327) |
| 柳南客運專線 | 柳州–南寧 | 223 | 5 | 2 | partial | [relation/3070103](https://www.openstreetmap.org/relation/3070103) |
| 南廣線 | 南寧–廣州南 | 573 | 15 | 3 | partial | [relation/3999083](https://www.openstreetmap.org/relation/3999083) |
| 邕北線 | 南寧東–北海 | 199 | 4 | 5 | partial | [relation/11543742](https://www.openstreetmap.org/relation/11543742) |
| 欽防鐵路 | 欽州–防城港北 | 51 | 2 | — | partial | [relation/2554149](https://www.openstreetmap.org/relation/2554149) |
| 蘭新客運專線 | 蘭州西–烏魯木齊 | 1,785 | 23 | 17 | partial | [relation/1043244](https://www.openstreetmap.org/relation/1043244) |
| 武九客運專線 | 廬山–花山南 | 210 | 14 | 1 | partial | [relation/4638419](https://www.openstreetmap.org/relation/4638419) |
| 武咸城際鐵路 | 南湖東–咸寧南 | 76 | 12 | — | partial | [relation/6931262](https://www.openstreetmap.org/relation/6931262) |
| 武孝城際鐵路 | 漢口–雲夢東 | 82 | 11 | — | partial | [relation/8400871](https://www.openstreetmap.org/relation/8400871) |
| 武岡城際鐵路 | 葛店南–黃岡東 | 46 | 5 | — | partial | [relation/8400851](https://www.openstreetmap.org/relation/8400851) |
| 郫彭線 | 郫縣西–彭州 | 21 | 4 | 3 | partial | [relation/12793930](https://www.openstreetmap.org/relation/12793930) |
| 青榮城際鐵路 | 青島北–桃村北；牟平–榮成 | 301 | 13 | — | partial | [relation/4520976](https://www.openstreetmap.org/relation/4520976) |
| 西成客運專線 | 西安北–成都東 | 658 | 22 | 3 | partial | [relation/1925853](https://www.openstreetmap.org/relation/1925853) |
| 成貴客運專線 | 成都東–貴陽東 | 648 | 24 | 1 | partial | [relation/7754722](https://www.openstreetmap.org/relation/7754722) |
| 峨眉山線 | 樂山–峨眉山 | 31 | 3 | — | partial | [relation/6663674](https://www.openstreetmap.org/relation/6663674) |
| 貴廣客運專線 | 貴陽東–廣州南 | 856 | 21 | — | partial | [relation/3999066](https://www.openstreetmap.org/relation/3999066) |
| 沈丹客運專線 | 瀋陽南–丹東 | 209 | 8 | — | partial | [relation/8400785](https://www.openstreetmap.org/relation/8400785) |
| 哈齊客運專線 | 哈爾濱–齊齊哈爾 | 286 | 9 | 1 | partial | [relation/8399169](https://www.openstreetmap.org/relation/8399169) |
| 合福高速鐵路 | 合肥西–福州 | 828 | 24 | — | partial | [relation/3200434](https://www.openstreetmap.org/relation/3200434) |
| 渝貴線 | 重慶西–貴陽 | 378 | 13 | 1 | partial | [relation/7945163](https://www.openstreetmap.org/relation/7945163) |
| 鄭太客運專線 | 南陽寨–太原南 | 433 | 16 | 1 | partial | [relation/12098424](https://www.openstreetmap.org/relation/12098424) |
| 成渝高速鐵路 | 成都東–沙坪壩 | 302 | 11 | — | partial | [relation/3419497](https://www.openstreetmap.org/relation/3419497) |
| 寧安客運專線 | 南京南–安慶 | 257 | 10 | — | partial | [relation/3710053](https://www.openstreetmap.org/relation/3710053) |
| 丹大線 | 丹東–大連北 | 295 | 15 | 4 | partial | [relation/8398152](https://www.openstreetmap.org/relation/8398152) |
| 贛瑞龍線 | 于都–龍岩 | 249 | 7 | 1 | partial | [relation/4552429](https://www.openstreetmap.org/relation/4552429) |
| 南昆客運專線 | 南寧–昆明南 | 728 | 15 | 8 | partial | [relation/7748178](https://www.openstreetmap.org/relation/7748178) |
| 金溫線 | 金華南–溫州南 | 190 | 7 | 1 | partial | [relation/9653142](https://www.openstreetmap.org/relation/9653142) |
| 海南西環高速鐵路 | 海口–三亞 | 346 | 16 | 3 | partial | [relation/8211195](https://www.openstreetmap.org/relation/8211195) |
| 鄭渝高速鐵路 | 鄭州東–重慶北 | 1,068 | 25 | 1 | partial | [relation/11847121](https://www.openstreetmap.org/relation/11847121) |
| 京包客運專線 | 北京北–包頭 | 634 | 22 | 4 | partial | [relation/11597839](https://www.openstreetmap.org/relation/11597839) |
| 石濟客運專線 | 石家莊–濟南東 | 309 | 11 | — | partial | [relation/8399952](https://www.openstreetmap.org/relation/8399952) |
| 吉玉線 | 銅仁–硃砂古鎮 | 47 | 2 | — | partial | [relation/8414542](https://www.openstreetmap.org/relation/8414542) |
| 深湛線 | 江門–湛江西 | 356 | 13 | 3 | partial | [relation/8381929](https://www.openstreetmap.org/relation/8381929) |
| 新通客運專線 | 新民北–通遼 | 198 | 6 | 1 | partial | [relation/8400828](https://www.openstreetmap.org/relation/8400828) |
| 哈牡客運專線 | 哈爾濱–牡丹江 | 301 | 11 | 1 | partial | [relation/7047176](https://www.openstreetmap.org/relation/7047176) |
| 南龍線 | 延平–龍岩 | 248 | 9 | — | partial | [relation/8399697](https://www.openstreetmap.org/relation/8399697) |
| 楚大線 | 廣通北–大理 | 175 | 6 | 2 | partial | [relation/13345565](https://www.openstreetmap.org/relation/13345565) |
| 成雅線 | 成都西–雅安 | 141 | 11 | — | partial | [relation/11350134](https://www.openstreetmap.org/relation/11350134) |
| 濟青高速鐵路 | 濟南東–紅島 | 305 | 11 | — | partial | [relation/7742408](https://www.openstreetmap.org/relation/7742408) |
| 懷衡線 | 懷化南–衡陽東 | 330 | 10 | 6 | partial | [relation/8397433](https://www.openstreetmap.org/relation/8397433) |
| 青鹽線 | 青島北–鹽城北 | 431 | 13 | 7 | partial | [relation/9218558](https://www.openstreetmap.org/relation/9218558) |
| 梅汕線 | 梅州西–汕頭 | 151 | 9 | 2 | partial | [relation/8768448](https://www.openstreetmap.org/relation/8768448) |
| 銀蘭高速鐵路 | 銀川–秦王川 | 430 | 12 | 1 | partial | [relation/8355929](https://www.openstreetmap.org/relation/8355929) |
| 武西高速鐵路 | 西安東–雲夢東 | 637 | 16 | 1 | partial | [relation/9610910](https://www.openstreetmap.org/relation/9610910) |
| 徐鹽客運專線 | 徐州東–鹽城 | 313 | 9 | 1 | partial | [relation/7047173](https://www.openstreetmap.org/relation/7047173) |
| 鄭阜高速鐵路 | 鄭州航空港–阜陽西 | 281 | 11 | — | partial | [relation/9251970](https://www.openstreetmap.org/relation/9251970) |
| 京雄城際鐵路 | 北京西–雄安 | 110 | 6 | 1 | partial | [relation/10066765](https://www.openstreetmap.org/relation/10066765) |
| 徐連高速鐵路 | 徐州東–連雲港 | 185 | 5 | 2 | partial | [relation/11679358](https://www.openstreetmap.org/relation/11679358) |
| 崇禮線 | 下花園北–崇禮 | 69 | 3 | 1 | partial | [relation/10068431](https://www.openstreetmap.org/relation/10068431) |
| 福平線 | 福州–平潭 | 88 | 6 | — | partial | [relation/11486525](https://www.openstreetmap.org/relation/11486525) |
| 連鎮客運專線 | 灌雲–丹徒 | 306 | 10 | 1 | partial | [relation/7047174](https://www.openstreetmap.org/relation/7047174) |
| 日蘭高速鐵路 | 日照西–蘭考南 | 475 | 15 | — | partial | [relation/9197919](https://www.openstreetmap.org/relation/9197919) |
| 渝廈高速鐵路 | 長沙西–重慶東 | 737 | 19 | 6 | partial | [relation/15326434](https://www.openstreetmap.org/relation/15326434) |
| 張大客運專線 | 懷安–懷仁東 | 158 | 5 | — | partial | [relation/11493559](https://www.openstreetmap.org/relation/11493559) |
| 安六客運專線 | 安順西–六盤水東 | 120 | 6 | — | partial | [relation/8358798](https://www.openstreetmap.org/relation/8358798) |
| 喀赤客運專線 | 喀左–赤峰 | 157 | 5 | — | partial | [relation/13337936](https://www.openstreetmap.org/relation/13337936) |
| 合杭高速鐵路 | 肥東–桐廬東 | 438 | 17 | — | partial | [relation/7047175](https://www.openstreetmap.org/relation/7047175) |
| 朝凌高速鐵路 | 遼寧朝陽–凌海南 | 107 | 4 | — | partial | [relation/11933714](https://www.openstreetmap.org/relation/11933714) |
| 滬蘇通鐵路 | 南通西–安亭西 | 144 | 6 | 4 | partial | [relation/8400678](https://www.openstreetmap.org/relation/8400678) |
| 銀西高速鐵路 | 吳忠–西安北 | 547 | 14 | 2 | partial | [relation/11549538](https://www.openstreetmap.org/relation/11549538) |
| 鹽通高速鐵路 | 鹽城–南通西 | 158 | 6 | — | partial | [relation/11806782](https://www.openstreetmap.org/relation/11806782) |
| 濰榮高速鐵路 | 濰坊北–榮成 | 318 | 10 | — | partial | [relation/11806714](https://www.openstreetmap.org/relation/11806714) |
| 綿瀘高速鐵路 | 內江北–瀘州 | 129 | 7 | — | partial | [relation/8291993](https://www.openstreetmap.org/relation/8291993) |
| 沈佳高速鐵路 | 瀋陽北–永慶；佳木斯–牡丹江 | 903 | 18 | 4 | partial | [relation/18295893](https://www.openstreetmap.org/relation/18295893) |
| 張吉懷高速鐵路 | 張家界西–懷化南 | 247 | 7 | — | partial | [relation/11827616](https://www.openstreetmap.org/relation/11827616) |
| 阜黃高速鐵路 | 浠水南–黃梅東 | 117 | 4 | — | partial | [relation/11773754](https://www.openstreetmap.org/relation/11773754) |
| 杭台高速鐵路 | 紹興北–玉環 | 262 | 10 | — | partial | [relation/11930610](https://www.openstreetmap.org/relation/11930610) |
| 濟鄭高速鐵路 | 濟南西–鄭州東 | 407 | 13 | — | partial | [relation/11846938](https://www.openstreetmap.org/relation/11846938) |
| 南憑高速鐵路 | 南寧–憑祥東 | 202 | 7 | 1 | partial | [relation/12437682](https://www.openstreetmap.org/relation/12437682) |
| 京唐城際鐵路 | 北京通州–唐山 | 149 | 8 | — | partial | [relation/11898032](https://www.openstreetmap.org/relation/11898032) |
| 京濱城際鐵路 | 寶坻–北辰 | 55 | 3 | — | partial | [relation/11898040](https://www.openstreetmap.org/relation/11898040) |
| 濟萊高速鐵路 | 濟南東–鋼城 | 117 | 6 | — | partial | [relation/11955397](https://www.openstreetmap.org/relation/11955397) |
| 貴南高速鐵路 | 龍里北–南寧東 | 481 | 12 | — | partial | [relation/11863395](https://www.openstreetmap.org/relation/11863395) |
| 甬廣高速鐵路 | 廣州新塘–汕頭；廈門北–福州南 | 633 | 20 | 1 | partial | [relation/18311601](https://www.openstreetmap.org/relation/18311601) |
| 津興城際鐵路 | 勝芳–大興機場 | 66 | 5 | — | partial | [relation/11955301](https://www.openstreetmap.org/relation/11955301) |
| 龍龍高速鐵路 | 梅州西–龍川西；武平–古田會址 | 164 | 7 | — | partial | [relation/14527043](https://www.openstreetmap.org/relation/14527043) |
| 滬寧沿江高速鐵路 | 太倉–南京南 | 279 | 8 | — | partial | [relation/15948791](https://www.openstreetmap.org/relation/15948791) |
| 川青鐵路 | 黃勝關–三星堆 | 279 | 10 | 3 | partial | [relation/10476277](https://www.openstreetmap.org/relation/10476277) |
| 防東鐵路 | 防城港北–東興市 | 47 | 2 | — | partial | [relation/9258253](https://www.openstreetmap.org/relation/9258253) |
| 成宜高速鐵路 | 成都東–宜賓東 | 247 | 10 | 2 | partial | [relation/11354733](https://www.openstreetmap.org/relation/11354733) |
| 渝昆高速鐵路 | 重慶西–宜賓 | 210 | 8 | 1 | partial | [relation/15484625](https://www.openstreetmap.org/relation/15484625) |
| 池黃高速鐵路 | 池州–黟縣東 | 126 | 4 | — | partial | [relation/15483162](https://www.openstreetmap.org/relation/15483162) |
| 巴南高速鐵路 | 巴中東–南充北 | 148 | 6 | — | partial | [relation/13910543](https://www.openstreetmap.org/relation/13910543) |
| 杭溫高速鐵路 | 桐廬東–溫州北 | 262 | 8 | — | partial | [relation/11956151](https://www.openstreetmap.org/relation/11956151) |
| 蘭張高速鐵路 | 武威東–永登北 | 194 | 4 | 2 | partial | [relation/11903714](https://www.openstreetmap.org/relation/11903714) |
| 荊荊高速鐵路 | 荊門西–荊州 | 78 | 3 | — | partial | [relation/17295120](https://www.openstreetmap.org/relation/17295120) |
| 宣績高速鐵路 | 宣城–績溪北 | 119 | 3 | — | partial | [relation/16386306](https://www.openstreetmap.org/relation/16386306) |
| 懷興城際鐵路 | 廊坊北–大興機場 | 30 | 4 | — | partial | [relation/15573017](https://www.openstreetmap.org/relation/15573017) |
| 包銀高速鐵路 | 包頭–銀川 | 519 | 15 | 1 | partial | [relation/12822748](https://www.openstreetmap.org/relation/12822748) |
| 滬蘇湖高速鐵路 | 上海虹橋–湖州 | 164 | 7 | 1 | partial | [relation/14566947](https://www.openstreetmap.org/relation/14566947) |
| 烏大高速鐵路 | 烏蘭察布–大同南 | 122 | 3 | — | partial | [relation/18077697](https://www.openstreetmap.org/relation/18077697) |
| 濰煙高速鐵路 | 昌邑–芝罘 | 239 | 9 | — | partial | [relation/17857656](https://www.openstreetmap.org/relation/17857656) |
| 南珠高速鐵路 | 玉林北–橫州 | 282 | 3 | 4 | partial | [relation/16662342](https://www.openstreetmap.org/relation/16662342) |
| 滬渝蓉高速鐵路 | 漢川北–宜昌北 | 277 | 7 | — | partial | [relation/17327779](https://www.openstreetmap.org/relation/17327779) |
| 襄荊高速鐵路 | 襄陽東–荊門西 | 119 | 3 | 1 | partial | [relation/17288452](https://www.openstreetmap.org/relation/17288452) |
| 宜興高速鐵路 | 宜昌北–興山 | 103 | 2 | 1 | partial | [relation/14615810](https://www.openstreetmap.org/relation/14615810) |
| 合新高速鐵路 | 合肥西–泗縣東 | 207 | 5 | 2 | partial | [relation/19142045](https://www.openstreetmap.org/relation/19142045) |
| 杭衢高速鐵路 | 建德–江山 | 131 | 5 | 1 | partial | [relation/18674047](https://www.openstreetmap.org/relation/18674047) |
| 廣湛高速鐵路 | 廣州–湛江北 | 401 | 10 | 2 | partial | [relation/17137172](https://www.openstreetmap.org/relation/17137172) |
| 包西高速鐵路 | 延安–西安東 | 305 | 11 | 2 | partial | [relation/19529971](https://www.openstreetmap.org/relation/19529971) |
| 盤興高速鐵路 | 盤州–興義南 | 99 | 3 | — | partial | [relation/15581106](https://www.openstreetmap.org/relation/15581106) |
| 哈伊高速鐵路 | 伊春西–呼蘭北 | 301 | 7 | — | partial | [relation/18982614](https://www.openstreetmap.org/relation/18982614) |
| 金建高速鐵路 | 蘭溪東–建德 | 44 | 3 | — | partial | [relation/19853536](https://www.openstreetmap.org/relation/19853536) |
| 西渝高速鐵路 | 西安東–安康西 | 173 | 5 | 1 | partial | [relation/15786510](https://www.openstreetmap.org/relation/15786510) |
| 淮蚌高速鐵路 | 淮北北–蚌埠南 | 164 | 6 | — | partial | [relation/17381605](https://www.openstreetmap.org/relation/17381605) |
| 淮阜高速鐵路 | 雙堆集–阜陽西 | 144 | 5 | — | partial | [relation/18047139](https://www.openstreetmap.org/relation/18047139) |
| 濟濱高速鐵路 | 濟南東–濱州 | 150 | 2 | 4 | partial | [relation/17860474](https://www.openstreetmap.org/relation/17860474) |
| 彌蒙高速鐵路 | 彌勒–紅河 | 108 | 5 | — | partial | [relation/11950929](https://www.openstreetmap.org/relation/11950929) |
| 杭昌高速鐵路昌景黃段 | 黃山北–南昌東 | 288 | 10 | — | partial | [relation/11959088](https://www.openstreetmap.org/relation/11959088) |
| 巢馬高速鐵路 | 巢湖東–馬鞍山南 | 62 | 4 | — | partial | [relation/12626186](https://www.openstreetmap.org/relation/12626186) |
| 廣昆線 | 廣通北–昆明 | 113 | 3 | 4 | partial | [relation/13345566](https://www.openstreetmap.org/relation/13345566) |
| 天蒲線 | 新津南–朝陽湖 | 82 | 4 | — | partial | [relation/20269328](https://www.openstreetmap.org/relation/20269328) |
| 龍漳線 | 龍岩–漳州 | 119 | 4 | 2 | partial | [relation/2052884](https://www.openstreetmap.org/relation/2052884) |
| 渝萬高速鐵路 | 重慶東–萬州北 | 254 | 3 | 2 | partial | [relation/21174940](https://www.openstreetmap.org/relation/21174940) |
| 昌福線 | 南昌西–福州 | 546 | 12 | 7 | partial | [relation/3189831](https://www.openstreetmap.org/relation/3189831) |
| 衡柳線 | 衡陽東–柳州 | 499 | 12 | 11 | partial | [relation/3477290](https://www.openstreetmap.org/relation/3477290) |
| 衢九線 | 衢州–九江 | 334 | 10 | 6 | partial | [relation/3924206](https://www.openstreetmap.org/relation/3924206) |
| 廣珠城際鐵路 | 廣州南–珠海 | 118 | 18 | — | partial | [relation/5456788](https://www.openstreetmap.org/relation/5456788) |
| 江門線 | 小欖–江門 | 31 | 7 | — | partial | [relation/5496304](https://www.openstreetmap.org/relation/5496304) |
| 杭昌高速鐵路杭黃段 | 杭州南–黃山北 | 273 | 9 | — | partial | [relation/8399095](https://www.openstreetmap.org/relation/8399095) |
| 永莆線 | 永泰–莆田 | 59 | 2 | 1 | partial | [relation/8400826](https://www.openstreetmap.org/relation/8400826) |
| 霸徐線 | 霸州西–徐水 | 66 | 4 | — | partial | [relation/8400844](https://www.openstreetmap.org/relation/8400844) |
| 鄭開城際鐵路 | 鄭州東–開封 | 57 | 6 | — | partial | [relation/8400819](https://www.openstreetmap.org/relation/8400819) |
| 廣惠城際鐵路 | 番禺–惠州北 | 146 | 25 | — | partial | [relation/17641020](https://www.openstreetmap.org/relation/17641020) |
| 鄭機城際鐵路 | 鄭州東–鄭州航空港 | 40 | 5 | 1 | partial | [relation/8400820](https://www.openstreetmap.org/relation/8400820) |
| 廣肇城際鐵路 | 番禺–肇慶 | 118 | 16 | — | partial | [relation/8398172](https://www.openstreetmap.org/relation/8398172) |
| 蘭渝線 | 蘭州東–武勝 | 789 | 14 | 12 | partial | [relation/7873545](https://www.openstreetmap.org/relation/7873545) |
| 長株城際鐵路 | 長沙–株洲南 | 58 | 13 | — | partial | [relation/6824013](https://www.openstreetmap.org/relation/6824013) |
| 湘潭城際鐵路 | 暮雲–湘潭 | 25 | 5 | — | partial | [relation/8397828](https://www.openstreetmap.org/relation/8397828) |
| 長沙西城際鐵路 | 長沙–長沙西 | 22 | 8 | — | partial | [relation/19442891](https://www.openstreetmap.org/relation/19442891) |
| 哈佳線 | 哈爾濱–佳木斯 | 344 | 13 | 6 | partial | [relation/16137482](https://www.openstreetmap.org/relation/16137482) |
| 貴陽環線 | 雙龍南–貴陽東 | 94 | 16 | 1 | partial | [relation/7944534](https://www.openstreetmap.org/relation/7944534) |

### 未驗證（不會出現在 App）

| 路線 | 區間 | 線型長度 km | 站數 | 未收站 | confidence | OSM 來源 |
|---|---|---|---|---|---|---|
| 仙桃城際鐵路 | 仙桃 | 16 | 1 | 1 | unverified | [relation/11935664](https://www.openstreetmap.org/relation/11935664) |
| 衡港高速鐵路 | 滄州西–衡水北 | 224 | 2 | 9 | unverified | [relation/16612680](https://www.openstreetmap.org/relation/16612680) |
| 雄忻高速鐵路 | 雄安–忻州西 | 345 | 3 | 10 | unverified | [relation/17086332](https://www.openstreetmap.org/relation/17086332) |
| 銀巴鐵路 | — | 111 | 0 | 2 | unverified | [relation/17882253](https://www.openstreetmap.org/relation/17882253) |

原因：多數或全部車站不在 12306 車站表，可能還沒正式通車；仙桃城際只認得出一個車站。

## 3. 沒有列為獨立路線的項目

**已包含在其他路線裡的區段**（避免同一段軌道畫兩次）：

- 郑万高速铁路：包含在 郑渝高速线
- 牡佳客专线：包含在 沈佳高速线
- 黔常线：包含在 渝厦高速线
- 福厦高速铁路：包含在 甬广高速铁路
- 渝黔城际：包含在 渝厦高速线
- 青连铁路：包含在 青盐线
- 广汕高速铁路：包含在 甬广高速铁路
- 汕汕高速铁路：包含在 甬广高速铁路
- 常益长高速铁路：包含在 渝厦高速线
- 渝万高铁：包含在 郑渝高速线
- 成渝中线：包含在 沪渝蓉高速线
- 吉珲客运专线：包含在 长珲城际线
- 甬台温铁路：包含在 杭深线
- 蓉昆高速铁路：包含在 成宜高速线、渝昆高速线
- 川南城际铁路：包含在 绵泸高速线、成宜高速线
- 集大原高速铁路：包含在 大西高速线、张大客专线、乌大高速线
- 沪杭高速线：包含在 沪昆高速线
- 福厦线：包含在 杭深线
- 温福线：包含在 杭深线
- 合安客运专线：包含在 京港高速线
- 湖杭铁路：包含在 合杭高速线
- 昌九高铁：包含在 京港高速线
- 沙河-二拨子：包含在 京包客专线

**多半是興建中路線先完成的一小段**：

- 济枣高速线：只有 5 km、1 個營運車站，多半是興建中路線先完成的一小段
- 通苏嘉甬高速铁路：只有 5 km、1 個營運車站，多半是興建中路線先完成的一小段
- 津潍高速线：只有 3 km、1 個營運車站，多半是興建中路線先完成的一小段
- 盐宜高速线：只有 7 km、1 個營運車站，多半是興建中路線先完成的一小段
- 宁宣城际铁路：只有 2 km、0 個營運車站，多半是興建中路線先完成的一小段
- 焦洛平高速铁路：只有 1 km、0 個營運車站，多半是興建中路線先完成的一小段
- 石雄城际线：只有 2 km、1 個營運車站，多半是興建中路線先完成的一小段

**不屬於高速鐵路範圍**：川藏線（拉林段，160 km/h）、永全线、宁淮城际铁路、兰州至中川机场城际铁路、离堆公园线、成万高速线、梨菜线。

**聯絡線、疏解線、動車段走行線、橋梁**：151 個關係，依規格不收。

**編號沒有對到路線**：OSM 的高鐵線路編號 3001–3151 之中，3006、3039、3061、3099、3110、3150 沒有對應的路線關係。這些編號是否存在、是否已通車，沒有查到官方資料。3043（杭昌高速鐵路）在 OSM 是母關係，以「杭黃段」「昌景黃段」兩條收錄。

## 4. 近期變動與部分通車

下列路線的 OSM 關係含有興建中的軌道，只收營運中的部分：

- 包西高速鐵路：78% 的軌道已營運
- 滬渝蓉高速鐵路：31% 的軌道已營運
- 南珠高速鐵路：61% 的軌道已營運
- 川青鐵路：39% 的軌道已營運
- 渝昆高速鐵路：54% 的軌道已營運
- 蘭張高速鐵路：92% 的軌道已營運
- 西渝高速鐵路：19% 的軌道已營運
- 滬蘇通鐵路：85% 的軌道已營運
- 淮阜高速鐵路：94% 的軌道已營運
- 京濱城際鐵路：74% 的軌道已營運
- 懷興城際鐵路：94% 的軌道已營運
- 金建高速鐵路：83% 的軌道已營運

## 5. 線型處理與取捨

- **雙線合成單線**：OSM 的上下行是兩股軌道。程式先走最長的一股，其餘只有離它 200 公尺以外、長度 3 公里以上的部分才另外保留。
- **共線路段**：同一段軌道只放在一條路線；例如滬杭高速鐵路併入滬昆，福廈、廣汕、汕汕併入甬廣。
- **端點**：路線常在進站前就改用別條線的軌道，程式沿 OSM 的實際軌道把端點接到共用車站，最長 5 公里，沒有拉直線補上。
- **中間有缺口的路線**：
  - 京港高速鐵路：3 段：雄安–合肥北城（939 km）、光明城–南昌东（841 km）、庐山–合肥西（333 km）
  - 沈佳高速鐵路：2 段：沈阳北–永庆（530 km）、佳木斯–牡丹江（373 km）
  - 甬廣高速鐵路：2 段：广州新塘–汕头（364 km）、厦门北–福州南（269 km）
  - 青榮城際鐵路：2 段：青岛北–桃村北（186 km）、牟平–荣成（115 km）
  - 龍龍高速鐵路：2 段：梅州西–龙川西（100 km）、武平–古田会址（64 km）
  - 京港的合肥、南昌段軌道在 OSM 不屬於這條路線的關係；沈佳、甬廣、龍龍的中段在 OSM 沒有標示營運中的軌道；青榮在煙台站附近，OSM 缺約 1.7 公里軌道。
- **車站離線型**：177 站次在 80 到 300 公尺之間，最遠 252 公尺。原因是 OSM 的車站節點放在站房，或同一車站有兩個站場。App 會把車站對齊到路線上。
- **相鄰點超過 5 公里**：高鐵的直線段很長，簡化後只剩兩端；程式只在 250 公尺以內直接相連，所以不是缺口。
- **名稱**：OSM 的「高速線、客專線、城際線」轉成台灣用語「高速鐵路、客運專線、城際鐵路」，其餘由 OpenCC 轉換後人工看過一遍。
- **速度**：`maxSpeedKmh` 是 OSM 的軌道速限標籤，不是官方營運速度。

## 6. 授權與出處

| 來源 | 用途 | 授權 |
|---|---|---|
| OpenStreetMap（Geofabrik 中國檔 2026-12-15） | 線型、車站（data） | ODbL 1.0，**需以相同方式分享** |
| 中國鐵路 12306 車站名稱表 | 確認車站辦理客運（verification） | 授權不明，沒有寫進成果檔 |

App 內必須顯示：`© OpenStreetMap contributors (ODbL)`（已加在設定頁的資料來源）。

## 7. validate_rail.py 輸出

主檔（第 5 項 1,800 多處只列前幾筆）：

```
validate_rail.py 檢查結果
[PASS]  1. JSON 可解析、必要欄位與型別
[PASS]  2. id 不重複、引用都存在、lineIds 與 stationSequences 一致
[PASS]  3. 座標範圍與國界（45574 點）
[PASS]  4. 每段至少 2 點、無連續重複點
[LIST]  5. 相鄰點超過 5 km：1861 處（需逐一確認）
         - CN-HSR-3001 [39.64806, 116.16308]→[39.56273, 116.10156] 10.9 km
         - CN-HSR-3001 [39.543, 116.08925]→[39.48622, 116.06355] 6.7 km
         - CN-HSR-3001 [39.47669, 116.0589]→[39.39358, 116.00759] 10.2 km
         - CN-HSR-3001 [39.35606, 115.98091]→[39.30607, 115.95469] 6.0 km
         - CN-HSR-3001 [39.29433, 115.94662]→[39.23932, 115.90258] 7.2 km
         - CN-HSR-3001 [39.1756, 115.84856]→[39.10727, 115.80831] 8.4 km
         - CN-HSR-3001 [39.08819, 115.79302]→[39.0058, 115.71924] 11.2 km
         - CN-HSR-3001 [38.97006, 115.68161]→[38.91165, 115.63202] 7.8 km
         - …（其餘略，可重跑程式取得）
[PASS]  6. 轉角超過 150°：0 處（需逐一確認）
[PASS]  7. geometryLengthKm 與重算長度（里程對官方實際長度的比對見 issues 與報告）
[WARN]  8. 車站到線型距離（80/300 m）與沿線順序
         - CN-HSR-3001 CN-OSM-8397056466 邯鄲東 距線型 87 m
         - CN-HSR-3001 CN-OSM-2477368510 新鄉東 距線型 92 m
         - CN-HSR-3001 CN-OSM-6654827885 鄭州東 距線型 90 m
         - CN-HSR-3001 CN-OSM-582375485 衡陽東 距線型 99 m
         - CN-HSR-3002 CN-OSM-2483530943 南京南 距線型 88 m
         - CN-HSR-3003 CN-OSM-11296772796 衡水南 距線型 83 m
         - CN-HSR-3003 CN-OSM-10650882519 聊城西 距線型 103 m
         - CN-HSR-3003 CN-OSM-1672448034 梁山 距線型 81 m
         - …（其餘略，可重跑程式取得）
[LIST]  9. 同一路線線段相連：不相連 6 處（需逐一說明）
         - CN-HSR-3003 第 1 段與前面不相連（最近 1094174 m）
         - CN-HSR-3003 第 2 段與前面不相連（最近 107477 m）
         - CN-HSR-3038 第 1 段與前面不相連（最近 1663 m）
         - CN-HSR-3105 第 1 段與前面不相連（最近 417615 m）
         - CN-HSR-3116 第 1 段與前面不相連（最近 159104 m）
         - CN-HSR-3118 第 1 段與前面不相連（最近 83803 m）
[PASS] 10. 支線起點與主線共點
[PASS] 11. 主檔 confidence 與來源數
[PASS] 12. usage=data 的來源授權完整且允許散布與修改
[PASS] 13. expectedLineCount 159 = 主檔 155 + 未驗證 4 + 遺漏 0 = 159

結果：全部通過（SKIP/LIST 項見上方說明）
```

## 8. 沒有完成或無法確認的事項

1. 沒有官方路線清單與官方里程，155 條都只能列 `partial`。
2. 12306 車站表含即將啟用的車站，個別車站可能還沒開始營運。
3. 一般鐵路主要幹線沒有定義範圍，沒有做。
4. 在中國大陸境內使用時，Apple 地圖的底圖可能改用 GCJ-02 座標，路線會和底圖錯開約數百公尺；在台灣的模擬器上看是對齊的。
