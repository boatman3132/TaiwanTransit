package com.louishsueh.taiwantransit.feature.settings

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.runtime.Composable
import androidx.compose.ui.platform.LocalUriHandler
import androidx.compose.ui.unit.dp
import com.louishsueh.taiwantransit.provider.metro.TRTCClient
import com.louishsueh.taiwantransit.ui.components.Form
import com.louishsueh.taiwantransit.ui.components.FormSection
import com.louishsueh.taiwantransit.ui.components.NavigationPage
import com.louishsueh.taiwantransit.ui.components.Text
import com.louishsueh.taiwantransit.ui.components.TextStyles
import com.louishsueh.taiwantransit.ui.components.paragraph
import com.louishsueh.taiwantransit.ui.components.paragraphRowPadding
import com.louishsueh.taiwantransit.ui.secondaryText
import com.louishsueh.taiwantransit.ui.theme

private class SourceItem(val name: String, val detail: String, val url: String)

private val sources = listOf(
    SourceItem("交通部 TDX 運輸資料流通服務", "全台公車、臺鐵、高鐵、捷運、公共自行車（需金鑰）", "https://tdx.transportdata.tw"),
    SourceItem("臺北市公車動態資訊", "雙北公車路線、站牌、到站時間、車輛位置（臺北市政府資料開放授權）", "https://data.taipei"),
    SourceItem("臺北市 YouBike 2.0 即時資料", "臺北市公共自行車站點與車輛數", "https://data.taipei"),
    SourceItem("新北市 YouBike 2.0 即時資料", "新北市公共自行車站點與車輛數（新北市資料開放平台）", "https://data.ntpc.gov.tw"),
    SourceItem("桃園市公共自行車即時服務資料", "桃園市 YouBike 2.0 站點與車輛數（桃園市政府資料開放平台）", "https://opendata.tycg.gov.tw"),
    SourceItem("臺中市 YouBike 2.0 租借站及即時車位", "臺中市公共自行車站點與車輛數（臺中市政府資料開放平台）", "https://opendata.taichung.gov.tw"),
    SourceItem("高雄 YouBike 2.0 租賃站即時資訊", "高雄市公共自行車站點與車輛數（高雄市政府資料開放平台）", "https://data.kcg.gov.tw"),
    SourceItem("臺北捷運公司 API", "臺北捷運與環狀線的進站倒數、列車位置、車廂擁擠度、旅程時間（需 API 會員帳號）", TRTCClient.registerURL),
    SourceItem("臺北捷運系統票價", "臺北捷運與環狀線任兩站的票價（臺北大眾捷運股份有限公司，政府資料開放授權條款）", "https://data.gov.tw/dataset/128418"),
    SourceItem(
        "OpenStreetMap",
        "地圖底圖、捷運路線圖、車站位置、地下街出口，以及韓國鐵路、中國高速鐵路的路線與車站（© OpenStreetMap contributors，ODbL）",
        "https://www.openstreetmap.org/copyright",
    ),
    SourceItem(
        "日本國土交通省 國土數值情報",
        "日本新幹線與 JR 主要幹線的路線、車站：「国土数値情報（鉄道データ）」（国土交通省）を加工して作成（CC BY 4.0）",
        "https://nlftp.mlit.go.jp/ksj/gml/datalist/KsjTmplt-N02-2025.html",
    ),
    SourceItem("Wikipedia", "韓國高速鐵路的車站名稱與順序（Wikipedia 貢獻者，CC BY-SA 4.0）", "https://en.wikipedia.org/wiki/Gyeongbu_high-speed_railway"),
    SourceItem("Wikidata", "韓國一般鐵路車站的中文名（CC0 1.0）", "https://www.wikidata.org/"),
    SourceItem("OpenFreeMap、OpenMapTiles", "地圖圖磚（© OpenMapTiles，資料來自 OpenStreetMap）", "https://openfreemap.org/"),
    SourceItem("內政部國土測繪中心", "衛星影像：臺灣通用正射影像（政府資料開放授權）", "https://maps.nlsc.gov.tw/"),
    SourceItem("FOSSGIS 路線規劃服務", "YouBike 導航的步行、騎乘路線（OSRM、Valhalla，資料來自 OpenStreetMap）", "https://routing.openstreetmap.de/about.html"),
    SourceItem("Photon", "地點搜尋（Komoot，資料來自 OpenStreetMap）", "https://photon.komoot.io/"),
    SourceItem("回報地圖錯誤", "地圖或導航路線有錯時，可以到 OpenStreetMap 回報、修正", "https://www.openstreetmap.org/fixthemap"),
)

@Composable
fun AboutView() = NavigationPage("關於與資料來源") { insets ->
    val uri = LocalUriHandler.current
    Form(insets) {
        FormSection(isFirst = true) {
            row(padding = paragraphRowPadding) {
                Text(
                    "搭車通是一款整合公車動態、捷運、臺鐵、高鐵與公共自行車的大眾運輸查詢 App。本 App 為獨立開發，與其他同類 App 及其開發商無關。",
                    style = TextStyles.subheadline.paragraph,
                )
            }
        }
        FormSection("資料來源與授權") {
            for (s in sources) row(onClick = { uri.openUri(s.url) }, padding = paragraphRowPadding) {
                // 連結是主題色
                Column(verticalArrangement = Arrangement.spacedBy(3.dp)) {
                    Text(s.name, color = theme.accent)
                    Text(s.detail, color = theme.accent.copy(alpha = 0.5f), style = TextStyles.caption.paragraph)
                }
            }
        }
        FormSection("免責聲明") {
            row(padding = paragraphRowPadding) {
                Text(
                    "本 App 所提供之資料均取自上述公開資料來源，僅供參考。對於資料之正確性、即時性與完整性不作任何保證；因使用本 App 資料所生之任何損失，開發者不負賠償責任。實際班次與到站時間請以各營運單位公告為準。",
                    color = secondaryText, style = TextStyles.footnote.paragraph,
                )
            }
        }
    }
}
