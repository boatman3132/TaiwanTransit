"""韓國一般鐵路幹線的路線與車站（build_rail_KR.py 使用）

車站寫成「韓文=中文」，依行車順序。中文名取自 Wikidata（CC0）與 OpenStreetMap 的中文名，
用國家鐵道公團 RAFIS 的漢字站名核對後改成台灣正體字形；沒有漢字的站名（例如 센텀）用英文名。
「~韓文=中文」是走線用的通過點，沒有載客，不列入車站。
official：KORAIL 各線距離表（工作表名稱）與「역키로정」的線號（里程 = 數值 − 線號×10000，單位 0.1 km）。
alias：這條線在官方表上用的舊名或另一個名稱。
"""

OPERATOR = "韓國鐵道公社（KORAIL）營運；設施屬國家鐵道公團"

CONVENTIONAL = [
    dict(id="KR-RAIL-GYEONGBU", name="京釜線", nameLocal="경부선", nameEn="Gyeongbu Line", rels=[8842494],
         ways=["경부선"], openedYear=1905, kind="conventional", sheets=["4-경부(1)", "5-경부(2)"], km=1,
         alias={"의왕": "부곡", "평택지제": "지제"}, wiki="wp-ko-gyeongbu-line",
         notes="首爾–天安與首都圈電鐵 1 號線、龜尾–慶山與大慶線共用軌道，電鐵車站也列入。"
               "北三站（大慶線）在 KORAIL 2025-10-31 的站碼表上還沒有，暫不列入。",
         stations="""서울=首爾 남영=南營 용산=龍山 노량진=鷺梁津 대방=大方 신길=新吉 영등포=永登浦 신도림=新道林 구로=九老
         가산디지털단지=加山數碼團地 독산=禿山 금천구청=衿川區廳 석수=石水 관악=冠岳 안양=安養 명학=鳴鶴 금정=衿井 군포=軍浦
         당정=堂井 의왕=義王 성균관대=成均館大 화서=華西 수원=水原 세류=細柳 병점=餅店 세마=洗馬 오산대=烏山大 오산=烏山
         진위=振威 송탄=松炭 서정리=西井里 평택지제=平澤芝制 평택=平澤 성환=成歡 직산=稷山 두정=斗井 천안=天安 전의=全義
         조치원=鳥致院 부강=芙江 신탄진=新灘津 대전=大田 옥천=沃川 이원=伊院 지탄=池灘 심천=深川 각계=覺溪 영동=永同 황간=黃澗
         추풍령=秋風嶺 김천=金泉 구미=龜尾 사곡=沙谷 약목=若木 왜관=倭館 신동=新洞 서대구=西大邱 대구=大邱 동대구=東大邱
         경산=慶山 남성현=南省峴 청도=清道 상동=上東 밀양=密陽 삼랑진=三浪津 원동=院洞 물금=勿禁 화명=華明 구포=龜浦
         사상=沙上 부산=釜山"""),
    dict(id="KR-RAIL-HONAM", name="湖南線", nameLocal="호남선", nameEn="Honam Line", rels=[6094787], ways=["호남선"],
         openedYear=1911, kind="conventional", sheets=["10-호남"], km=3, alias={}, wiki="wp-ko-honam-line",
         notes="起點大田操車場沒有載客，線型從那裡（與京釜線的分岔處）畫起，第一個車站是西大田。",
         stations="""~대전조차장=大田操車場 서대전=西大田 계룡=雞龍 연산=連山 논산=論山 강경=江景 함열=咸悅 익산=益山 김제=金堤 신태인=新泰仁
         정읍=井邑 백양사=白羊寺 장성=長城 광주송정=光州松汀 나주=羅州 다시=多侍 함평=咸平 무안=務安 몽탄=夢灘 일로=一老
         임성리=任城里 목포=木浦"""),
    dict(id="KR-RAIL-JEOLLA", name="全羅線", nameLocal="전라선", nameEn="Jeolla Line", rels=[6096342], ways=["전라선"],
         openedYear=1914, maxSpeedKmh=200, kind="upgraded", sheets=["11-전라"], km=4, alias={}, wiki="wp-ko-jeolla-line",
         notes="KTX 在本線最高 200 km/h（韓文維基），所以 kind 填 upgraded。",
         stations="""익산=益山 삼례=參禮 전주=全州 임실=任實 오수=獒樹 남원=南原 곡성=谷城 구례구=求禮口 순천=順天 여천=麗川
         여수엑스포=麗水世博"""),
    dict(id="KR-RAIL-JANGHANG", name="長項線", nameLocal="장항선", nameEn="Janghang Line", rels=[8827255], ways=["장항선"], joins=[(559758531, 885484559)],
         openedYear=1922, kind="conventional", sheets=["8-장항, 경인"], km=None, alias={}, wiki="wp-ko-janghang-line",
         notes="天安–新昌與首都圈電鐵 1 號線共用軌道，電鐵車站也列入。",
         stations="""천안=天安 봉명=鳳鳴 쌍용=雙龍 아산=牙山 탕정=湯井 배방=排芳 온양온천=溫陽溫泉 신창=新昌 도고온천=道高溫泉
         신례원=新禮院 예산=禮山 삽교=插橋 홍성=洪城 광천=廣川 청소=青所 대천=大川 웅천=熊川 판교=板橋 서천=舒川 장항=長項
         군산=群山 대야=大野 익산=益山"""),
    dict(id="KR-RAIL-JUNGANG", name="中央線", nameLocal="중앙선", nameEn="Jungang Line", rels=[8821065, 8840839],
         ways=["중앙선", "건천연결선", "동해선", "경부고속선"], openedYear=1939, kind="conventional", sheets=["14-중앙"], km=2,
         alias={"양원": "양원역", "양정": "양정역", "일신": "구둔", "삼산": "판대", "원주": "남원주", "안동": "신안동"},
         sheetUntil="안동", wiki="wp-ko-jungang-line",
         notes="安東–永川已改走新線，官方里程用 2024-12-31 的「역키로정」。牟梁到慶州站與東海線、京釜高速線的連絡線共用。"
               "清涼里–砥平與首都圈電鐵京義中央線共用軌道，電鐵車站也列入。",
         stations="""청량리=清涼里 회기=回基 중랑=中浪 상봉=上鳳 망우=忘憂 양원=養源 구리=九里 도농=陶農 양정=養正 덕소=德沼
         도심=陶深 팔당=八堂 운길산=雲吉山 양수=兩水 신원=新院 국수=菊秀 아신=我新 오빈=梧濱 양평=楊平 원덕=元德 용문=龍門
         지평=砥平 석불=石佛 일신=日新 매곡=梅谷 양동=楊東 삼산=三山 서원주=西原州 원주=原州 봉양=鳳陽 제천=堤川 단양=丹陽
         풍기=豐基 영주=榮州 안동=安東 의성=義城 군위=軍威 영천=永川 아화=阿火 경주=慶州"""),
    dict(id="KR-RAIL-GYEONGJEON", name="慶全線", nameLocal="경전선", nameEn="Gyeongjeon Line", rels=[8839114], ways=["경전선"],
         openedYear=1905, kind="conventional", sheets=["12-경전"], km=88, alias={}, wiki="wp-ko-gyeongjeon-line", notes="",
         stations="""삼랑진=三浪津 한림정=翰林亭 진영=進永 진례=進禮 창원중앙=昌原中央 창원=昌原 마산=馬山 중리=中里 함안=咸安
         군북=郡北 반성=班城 진주=晉州 완사=浣紗 북천=北川 횡천=橫川 하동=河東 진상=津上 광양=光陽 순천=順天 벌교=筏橋
         조성=鳥城 예당=禮堂 득량=得糧 보성=寶城 명봉=鳴鳳 이양=梨陽 능주=綾州 화순=和順 효천=孝泉 서광주=西光州
         광주송정=光州松汀"""),
    dict(id="KR-RAIL-DONGHAE", name="東海線", nameLocal="동해선", nameEn="Donghae Line", rels=[8835676, 13509440, 2550509],
         ways=["동해선", "삼척선"], openedYear=1918, kind="conventional", sheets=[], km=75,
         alias={"태화강": "울산", "신해운대": "해운대", "서경주": "신나원", "안강": "신안강", "포항": "신포항"},
         wiki="wp-ko-donghae-line",
         notes="起點釜山鎮沒有載客，第一個車站是釜田。三陟–東海是三陟線，釜田–江陵的列車必經，依規格併入本線；東海以北屬嶺東線。"
               "釜田–太和江與東海線電鐵共用軌道，電鐵車站也列入。前身輕便鐵道 1917 年開業，openedYear 取 1918 年首段國鐵區間。",
         stations="""부전=釜田 거제해맞이=巨堤迎日 거제=巨堤 교대=教大 동래=東萊 안락=安樂 부산원동=釜山院洞 재송=栽松 센텀=Centum
         벡스코=BEXCO 신해운대=新海雲臺 송정=松亭 오시리아=OSIRIA 기장=機張 일광=日光 좌천=佐川 월내=月內 서생=西生 남창=南倉
         망양=望陽 덕하=德下 개운포=開雲浦 태화강=太和江 북울산=北蔚山 경주=慶州 서경주=西慶州 안강=安康 포항=浦項 월포=月浦
         장사=長沙 강구=江口 영덕=盈德 영해=寧海 고래불=鯨魚角 후포=厚浦 평해=平海 기성=箕城 매화=梅花 울진=蔚珍 죽변=竹邊
         흥부=興富 옥원=沃原 임원=臨院 근덕=近德 삼척=三陟 삼척해변=三陟海邊 추암=湫岩 동해=東海"""),
    dict(id="KR-RAIL-CHUNGBUK", name="忠北線", nameLocal="충북선", nameEn="Chungbuk Line", rels=[8827759], ways=["충북선"],
         openedYear=1921, kind="conventional", sheets=["9-충북, 경북"], km=5, alias={}, wiki="wp-ko-chungbuk-line",
         notes="終點鳳陽與中央線相接，列車繼續開往堤川。",
         stations="""조치원=鳥致院 오송=五松 청주=清州 오근장=梧根場 청주공항=清州空港 증평=曾坪 음성=陰城 주덕=周德 충주=忠州
         삼탄=三灘 봉양=鳳陽"""),
    dict(id="KR-RAIL-YEONGDONG", name="嶺東線", nameLocal="영동선", nameEn="Yeongdong Line", rels=[8831457], ways=["영동선", "경강선"],
         openedYear=1940, kind="conventional", sheets=["16-영동"], km=60, alias={}, wiki="wp-ko-yeongdong-line", notes="",
         stations="""영주=榮州 봉화=奉化 춘양=春陽 임기=林基 현동=縣洞 분천=汾川 양원=兩元 승부=承富 석포=石浦 철암=鐵岩
         동백산=東柏山 도계=道溪 신기=新基 동해=東海 묵호=墨湖 정동진=正東津 강릉=江陵"""),
    dict(id="KR-RAIL-TAEBAEK", name="太白線", nameLocal="태백선", nameEn="Taebaek Line", rels=[8831434, 8881246],
         ways=["태백선", "태백삼각선", "영동선"], openedYear=1955, kind="conventional", sheets=["15-태백"], km=65,
         alias={"민둥산": "증산"}, wiki="wp-ko-taebaek-line",
         notes="官方終點是柏山（沒有載客）；載客列車經太白三角線開往東柏山，線型依列車走法畫到東柏山。",
         stations="""제천=堤川 쌍룡=雙龍 영월=寧越 예미=禮美 민둥산=民東山 사북=舍北 고한=古汗 태백=太白 동백산=東柏山"""),
    dict(id="KR-RAIL-GANGNEUNG", name="京江線（西原州–江陵）", nameLocal="경강선", nameEn="Gyeonggang Line (Seowonju–Gangneung)",
         rels=[8825878], ways=["경강선"], openedYear=2017, kind="upgraded", sheets=["18-경강"], km=None,
         alias={"진부": "진부(오대산)"}, wiki="wp-ko-gyeonggang-line",
         notes="俗稱江陵線，行駛 KTX，設計速度 250 km/h（韓文維基）。韓國把它歸在高速化的一般鐵路，不是高速鐵路，所以 kind 填 upgraded。"
               "京江線的板橋–驪州段以通勤電鐵為主，不列入；驪州–西原州還在興建。",
         stations="""서원주=西原州 만종=萬鍾 횡성=橫城 둔내=屯內 평창=平昌 진부=珍富 강릉=江陵"""),
    dict(id="KR-RAIL-SEOHAE", name="西海線", nameLocal="서해선", nameEn="Seohae Line", rels=[13675371], ways=["서해선"],
         openedYear=2024, maxSpeedKmh=250, kind="upgraded", sheets=[], km=46, alias={}, wiki="wp-ko-seohae-line",
         notes="只收有城際列車的 洪城–西華城。大谷–元時段只有通勤電鐵，西華城–元時還在興建，都不列入，openedYear 是洪城–西華城的通車年。"
               "路線最高 250 km/h（韓文維基）；韓國把它歸在高速化的一般鐵路，所以 kind 填 upgraded。",
         stations="""서화성=西華城 화성시청=華城市廳 향남=鄉南 안중=安仲 인주=仁州 합덕=合德 홍성=洪城"""),
    dict(id="KR-RAIL-JUNGBUNAERYUK", name="中部內陸線", nameLocal="중부내륙선", nameEn="Jungbunaeryuk Line", rels=[12351758],
         ways=["중부내륙선"], openedYear=2021, kind="upgraded", sheets=["21-중부내륙"], km=None, alias={},
         wiki="wp-ko-jungbunaeryuk-line",
         notes="設計速度 230 km/h（韓文維基）。官方距離表是 2024-09-01 版，只到忠州；忠州–聞慶 2024-11-30 通車，沒有官方里程可比。",
         stations="""부발=夫鉢 가남=加南 감곡장호원=甘谷長湖院 앙성온천=仰城溫泉 충주=忠州 살미=沙味 수안보온천=水安堡溫泉
         연풍=延豐 문경=聞慶"""),
]

MAJOR = set("""서울 용산 수원 천안 대전 동대구 부산 서대전 익산 광주송정 목포 전주 순천 여수엑스포 군산 홍성 청량리 원주 제천
영주 안동 경주 마산 진주 부전 태화강 포항 울진 동해 강릉 청주 충주 태백 문경 서화성 정동진""".split())
