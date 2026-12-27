package com.louishsueh.taiwantransit.ui.map

/** 底圖的種類（對應 MapKit 的一般地圖、淡色地圖、衛星加路名） */
enum class BaseMap { standard, muted, hybrid }

/**
 * 底圖的樣式（MapLibre 的樣式 JSON）。圖資是 OpenFreeMap 的向量圖磚（OpenStreetMap 資料），衛星影像是國土測繪中心的正射影像；
 * 配色照著 iOS 版的 Apple 地圖。地標、店家等一律不顯示。
 *
 * 自己的線與站點圓點放在 [ANCHOR_LINES] 下面（路名、地名仍看得到，同 MapKit 的 `.aboveRoads`），標示放在 [ANCHOR_TOP] 下面。
 * 站名、站牌佔的位置放在 [ANCHOR_SPACE] 下面：路名、公路盾牌碰到時讓開，縣市、行政區名照樣留在站名後面。
 */
object BaseMapStyle {
    const val ANCHOR_LINES = "anchor.lines"
    const val ANCHOR_SPACE = "anchor.space"
    const val ANCHOR_TOP = "anchor.top"
    const val SHIELD_NATIONAL = "shield.national"
    const val SHIELD_PROVINCIAL = "shield.provincial"
    const val SHIELD_COUNTY = "shield.county"
    const val ONEWAY = "oneway"
    const val PLACE_DOT = "place.dot"

    fun landColor(map: BaseMap, dark: Boolean): String = palette(map, dark).land

    fun json(map: BaseMap, dark: Boolean): String {
        val p = palette(map, dark)
        val layers = ArrayList<String>()
        layers += """{"id":"land","type":"background","paint":{"background-color":${zoom(11.0 to p.landFar, 14.0 to p.land)}}}"""
        if (map == BaseMap.hybrid) {
            layers += """{"id":"satellite","type":"raster","source":"satellite","paint":{"raster-fade-duration":150}}"""
        } else {
            // 縮小到看得見整個國家時：地表顏色與山的明暗（同 Apple 地圖）
            if (!dark) layers += """{"id":"relief","type":"raster","source":"relief","maxzoom":9,"paint":{"raster-fade-duration":0,"raster-saturation":0.5,"raster-contrast":-0.2,"raster-brightness-min":0.12,"raster-opacity":${numbers(5.5 to .34, 7.5 to .26, 9.0 to 0.0)}}}"""
            layers += areas(p)
        }
        layers += roads(p, map == BaseMap.hybrid)
        layers += anchor(ANCHOR_LINES)
        layers += labels(p)
        layers += anchor(ANCHOR_TOP)
        val raster = if (map != BaseMap.hybrid) """,
            "relief":{"type":"raster","tileSize":256,"maxzoom":6,"tiles":["https://tiles.openfreemap.org/natural_earth/ne2sr/{z}/{x}/{y}.png"]}""" else """,
            "satellite":{"type":"raster","tileSize":256,"maxzoom":19,"tiles":["https://wmts.nlsc.gov.tw/wmts/PHOTO2/default/GoogleMapsCompatible/{z}/{y}/{x}"]}"""
        return """{"version":8,"glyphs":"https://tiles.openfreemap.org/fonts/{fontstack}/{range}.pbf",
            "sources":{"osm":{"type":"vector","url":"https://tiles.openfreemap.org/planet"},
            "taiwan":{"type":"geojson","data":"asset://taiwan_places.geojson"}$raster},
            "layers":[${layers.joinToString(",\n")}]}"""
    }

    // MARK: 配色

    private class Palette(
        val land: String, val landFar: String,
        val building: String, val buildingEdge: String,
        val commercial: String, val pink: String,
        val park: String, val pitch: String, val forestFar: String, val sand: String,
        val water: String, val waterFar: String,
        val road: String, val roadFar: String, val major: String, val motorway: String, val casing: String,
        val rail: String, val airport: String, val runway: String, val boundary: String,
        val placeLabel: String, val roadLabel: String, val waterLabel: String, val halo: String,
        val shieldOpacity: Double,
    )

    private fun palette(map: BaseMap, dark: Boolean): Palette = when {
        map == BaseMap.hybrid -> Palette(
            land = "#1D2A25", landFar = "#1D2A25", building = "#000000", buildingEdge = "#000000", commercial = "#000000", pink = "#000000",
            park = "#000000", pitch = "#000000", forestFar = "#000000", sand = "#000000", water = "#0B2239", waterFar = "#0B2239",
            road = "rgba(255,255,255,0.30)", roadFar = "rgba(255,255,255,0.35)", major = "rgba(255,255,255,0.42)", motorway = "rgba(255,226,160,0.55)",
            casing = "rgba(0,0,0,0.18)", rail = "rgba(255,255,255,0.35)", airport = "#000000", runway = "#000000", boundary = "rgba(255,255,255,0.4)",
            placeLabel = "#FFFFFF", roadLabel = "#FFFFFF", waterLabel = "#D6ECFA", halo = "rgba(0,0,0,0.65)", shieldOpacity = 1.0,
        )
        map == BaseMap.standard && !dark -> Palette(
            land = "#F6F2E7", landFar = "#FAF8EF", building = "#F1E7D3", buildingEdge = "#E4D8BF", commercial = "#FDEFD3", pink = "#FBE8E3",
            park = "#C5E7A2", pitch = "#B4DE94", forestFar = "#CFE6BC", sand = "#F7EECB", water = "#8ADAF4", waterFar = "#A3E1F7",
            road = "#FFFFFF", roadFar = "#DCDDDD", major = "#E1E3E6", motorway = "#B9BBC0", casing = "#D8DADB",
            rail = "#C9CACC", airport = "#E6EAF2", runway = "#CDD5E2", boundary = "#C9B4C8",
            placeLabel = "#6E6C69", roadLabel = "#55534F", waterLabel = "#4F93B8", halo = "#FFFFFF", shieldOpacity = 1.0,
        )
        map == BaseMap.standard -> Palette(
            land = "#374960", landFar = "#2A394E", building = "#4C5A7C", buildingEdge = "#414E6C", commercial = "#424568", pink = "#434659",
            park = "#005856", pitch = "#0C6A62", forestFar = "#0F4C50", sand = "#4A5468", water = "#1F397A", waterFar = "#1B3372",
            road = "#64768D", roadFar = "#4A5B73", major = "#7687A4", motorway = "#7E92B2", casing = "#2A3B4F",
            rail = "#56667A", airport = "#33415F", runway = "#4A5A80", boundary = "#5A4F80",
            placeLabel = "#D9E0EA", roadLabel = "#C9D3E0", waterLabel = "#8FB4E6", halo = "#1E2835", shieldOpacity = 1.0,
        )
        !dark -> Palette(
            land = "#F7F7EF", landFar = "#FCFCF4", building = "#F6EEDD", buildingEdge = "#EDE4D0", commercial = "#FBF0DC", pink = "#FBF1EF",
            park = "#DEEED4", pitch = "#D3E8C9", forestFar = "#E2EFD8", sand = "#F9F4E0", water = "#BDE8F9", waterFar = "#BFEBFD",
            road = "#FFFFFF", roadFar = "#E3E3DC", major = "#FFFFFF", motorway = "#E9E9E6", casing = "#E3E3DE",
            rail = "#DDDDD8", airport = "#EDF1F8", runway = "#D5E1EA", boundary = "#D9C7D8",
            placeLabel = "#A09C98", roadLabel = "#8F8C88", waterLabel = "#7FA9BF", halo = "#FFFFFF", shieldOpacity = 0.45,
        )
        else -> Palette(
            land = "#202D40", landFar = "#222F43", building = "#303A57", buildingEdge = "#29334D", commercial = "#2B314E", pink = "#282C3C",
            park = "#094546", pitch = "#0F5450", forestFar = "#0D444A", sand = "#2B3648", water = "#16295A", waterFar = "#172C65",
            road = "#425168", roadFar = "#3B4B62", major = "#47576F", motorway = "#44546C", casing = "#1D2A3B",
            rail = "#36465B", airport = "#22305A", runway = "#33457A", boundary = "#3C3A6C",
            placeLabel = "#8392A3", roadLabel = "#8392A3", waterLabel = "#4F6FB0", halo = "#1A2434", shieldOpacity = 0.55,
        )
    }

    // MARK: 土地、水域、建築

    private fun areas(p: Palette): List<String> = listOf(
        fill("forest", "landcover", classes("wood"), zoom(8.0 to p.forestFar, 14.0 to p.park)),
        fill("grass", "landcover", classes("grass"), zoom(9.0 to p.forestFar, 13.0 to p.park), extra = "\"fill-opacity\":0.85"),
        fill("wetland", "landcover", classes("wetland"), quoted(p.forestFar)),
        fill("sand", "landcover", classes("sand"), quoted(p.sand)),
        fill("commercial", "landuse", classes("commercial", "retail"), quoted(p.commercial), minZoom = 12.0),
        fill("pink", "landuse", classes("school", "university", "college", "kindergarten", "hospital"), quoted(p.pink), minZoom = 12.0),
        fill("park", "landcover", """["match",["get","subclass"],["park","garden","village_green","recreation_ground","golf_course","meadow","scrub"],true,false]""", quoted(p.park), minZoom = 10.0),
        fill("parks", "park", """["==",["get","class"],"public_park"]""", quoted(p.park), minZoom = 10.0),
        fill("pitch", "landuse", classes("pitch", "track", "playground", "stadium", "cemetery"), quoted(p.pitch), minZoom = 13.0),
        fill("airport", "aeroway", """["match",["geometry-type"],["Polygon","MultiPolygon"],true,false]""", quoted(p.airport), minZoom = 10.0),
        line("runway", "aeroway", classes("runway"), quoted(p.runway), width(10.0 to 1.0, 12.0 to 3.0, 14.0 to 10.0, 16.0 to 40.0), minZoom = 10.0),
        line("taxiway", "aeroway", classes("taxiway"), quoted(p.runway), width(12.0 to .6, 14.0 to 3.0, 16.0 to 12.0), minZoom = 12.0),
        fill("water", "water", """["!=",["get","brunnel"],"tunnel"]""", zoom(9.0 to p.waterFar, 13.0 to p.water)),
        line(
            "river", "waterway", """["all",["==",["get","class"],"river"],["!=",["get","brunnel"],"tunnel"]]""", zoom(9.0 to p.waterFar, 13.0 to p.water),
            width(8.0 to .6, 11.0 to 1.4, 14.0 to 3.0, 18.0 to 10.0),
        ),
        line(
            "stream", "waterway", """["all",["match",["get","class"],["stream","canal","ditch","drain"],true,false],["!=",["get","brunnel"],"tunnel"]]""", quoted(p.water),
            width(12.0 to .5, 14.0 to 1.2, 18.0 to 6.0), minZoom = 12.0,
        ),
        """{"id":"building","type":"fill","source":"osm","source-layer":"building","minzoom":13.2,"paint":{"fill-color":"${p.building}","fill-outline-color":"${p.buildingEdge}",
            "fill-opacity":["interpolate",["linear"],["zoom"],13.2,0,14,0.9]}}""",
    )

    // MARK: 道路、鐵路、界線

    private val motorwayWidth = arrayOf(5.0 to .5, 8.0 to 1.1, 10.0 to 1.7, 12.0 to 3.2, 13.0 to 4.6, 14.0 to 7.0, 15.0 to 11.0, 16.0 to 17.0, 18.0 to 40.0, 20.0 to 90.0)
    private val primaryWidth = arrayOf(8.0 to .6, 10.0 to 1.1, 12.0 to 2.2, 13.0 to 3.4, 14.0 to 6.2, 15.0 to 10.0, 16.0 to 15.0, 18.0 to 36.0, 20.0 to 80.0)
    private val secondaryWidth = arrayOf(9.0 to .5, 11.0 to 1.0, 12.0 to 1.7, 13.0 to 2.7, 14.0 to 4.8, 15.0 to 8.0, 16.0 to 13.0, 18.0 to 30.0, 20.0 to 70.0)
    private val tertiaryWidth = arrayOf(10.0 to .4, 12.0 to 1.1, 13.0 to 1.9, 14.0 to 3.5, 15.0 to 6.0, 16.0 to 10.0, 18.0 to 24.0, 20.0 to 60.0)
    private val minorWidth = arrayOf(12.0 to .4, 13.0 to .9, 14.0 to 2.0, 15.0 to 4.0, 16.0 to 7.0, 18.0 to 18.0, 20.0 to 48.0)
    private val serviceWidth = arrayOf(14.0 to .8, 15.0 to 1.6, 16.0 to 3.2, 18.0 to 8.0, 20.0 to 20.0)
    private val pathWidth = arrayOf(14.0 to .5, 15.0 to .9, 16.0 to 1.6, 18.0 to 4.0, 20.0 to 9.0)

    private fun roads(p: Palette, isHybrid: Boolean): List<String> {
        val far = zoom(12.0 to p.roadFar, 13.6 to p.road)
        val majorColor = zoom(12.0 to p.roadFar, 13.6 to p.major)
        val motorwayColor = zoom(9.0 to p.roadFar, 13.6 to p.motorway)
        val surface = """["match",["get","brunnel"],["tunnel","bridge"],false,true]"""
        val bridge = """["==",["get","brunnel"],"bridge"]"""
        val tunnel = """["==",["get","brunnel"],"tunnel"]"""
        fun road(id: String, classes: List<String>, where: String, color: String, widths: Array<Pair<Double, Double>>, extraWidth: Double = 0.0, minZoom: Double = 0.0, more: String = "") = line(
            id, "transportation", """["all",${classes(*classes.toTypedArray())},$where,["!=",["get","indoor"],1]]""", color,
            // 匝道比主線細
            """["interpolate",["exponential",1.4],["zoom"],${widths.joinToString(",") { (z, w) -> "$z,[\"case\",[\"==\",[\"get\",\"ramp\"],1],${w * .5 + extraWidth},${w + extraWidth}]" }}]""",
            minZoom = minZoom, more = more,
        )

        val casing = quoted(p.casing)
        val motorways = listOf("motorway", "trunk")
        val minors = listOf("minor", "busway")
        val result = ArrayList<String>()
        // 地下道：畫淡一點
        result += road("tunnel.major", motorways + listOf("primary", "secondary", "tertiary"), tunnel, majorColor, tertiaryWidth, minZoom = 12.0, more = ",\"line-opacity\":0.45")
        if (!isHybrid) {
            result += road("path", listOf("path", "track"), surface, quoted(p.road), pathWidth, minZoom = 14.0)
            result += road("service.casing", listOf("service"), surface, casing, serviceWidth, 1.0, minZoom = 15.0)
            result += road("minor.casing", minors, surface, casing, minorWidth, 1.0, minZoom = 13.6)
            result += road("tertiary.casing", listOf("tertiary"), surface, casing, tertiaryWidth, 1.0, minZoom = 13.0)
            result += road("secondary.casing", listOf("secondary"), surface, casing, secondaryWidth, 1.2, minZoom = 13.0)
            result += road("primary.casing", listOf("primary"), surface, casing, primaryWidth, 1.2, minZoom = 13.0)
            result += road("motorway.casing", motorways, surface, casing, motorwayWidth, 1.2, minZoom = 13.0)
        }
        result += road("service", listOf("service"), surface, quoted(p.road), serviceWidth, minZoom = 14.0)
        result += road("minor", minors, surface, far, minorWidth, minZoom = 12.0)
        result += road("tertiary", listOf("tertiary"), surface, far, tertiaryWidth, minZoom = 10.0)
        result += road("secondary", listOf("secondary"), surface, far, secondaryWidth, minZoom = 9.0)
        result += line(
            "rail", "transportation", """["all",["match",["get","class"],["rail"],true,false],["!=",["get","brunnel"],"tunnel"]]""", quoted(p.rail),
            width(10.0 to .5, 13.0 to .9, 16.0 to 1.4, 18.0 to 2.4), minZoom = 10.0,
        )
        result += road("primary", listOf("primary"), surface, majorColor, primaryWidth, minZoom = 7.0)
        result += road("motorway", motorways, surface, motorwayColor, motorwayWidth, minZoom = 5.0)
        // 高架、橋：疊在平面道路上面
        for ((id, classes, widths) in listOf(
            Triple("minor", minors + "service", minorWidth), Triple("tertiary", listOf("tertiary", "secondary"), secondaryWidth),
            Triple("primary", listOf("primary"), primaryWidth), Triple("motorway", motorways, motorwayWidth),
        )) {
            val color = when (id) { "motorway" -> motorwayColor; "primary" -> majorColor; else -> far }
            if (!isHybrid) result += road("bridge.$id.casing", classes, bridge, casing, widths, 1.2, minZoom = 13.0, more = ",\"line-cap\":\"butt\"")
            result += road("bridge.$id", classes, bridge, color, widths, minZoom = if (id == "minor") 13.0 else 7.0)
        }
        result += """{"id":"boundary","type":"line","source":"osm","source-layer":"boundary","filter":["all",["<=",["get","admin_level"],6],["!=",["get","maritime"],1]],
            "layout":{"line-join":"round"},"paint":{"line-color":"${p.boundary}","line-width":${width(4.0 to .6, 8.0 to .9, 12.0 to 1.3)},"line-dasharray":[5,2,1.2,2]}}"""
        return result
    }

    // MARK: 文字

    private const val NAME = """["coalesce",["get","name:zh-Hant"],["get","name:zh"],["get","name"]]"""

    /**
     * 台灣以外。台灣的縣市、鄉鎮市區名稱用內建的（`tools/fetch_place_names.py` 產生），圖磚裡的不畫：
     * 圖磚要放大到第 13 級才有都會區的行政區名，同 Apple 地圖在路網圖上看得到的「大安區」「永和區」就會少掉。
     */
    private const val OUTSIDE_TAIWAN = """["!",["within",{"type":"MultiPolygon","coordinates":[
        [[[119.2,23.0],[120.0,21.6],[121.9,21.6],[122.3,24.6],[122.2,25.8],[121.0,25.6],[119.9,24.2],[119.2,24.0],[119.2,23.0]]],
        [[[118.2,24.37],[118.51,24.37],[118.51,24.54],[118.2,24.54],[118.2,24.37]]],
        [[[119.87,25.9],[120.55,25.9],[120.55,26.45],[119.87,26.45],[119.87,25.9]]]]}]]"""

    /** 公路編號；兩條公路共線（「1;3」）時只寫第一個 */
    private const val REF = """["case",["in",";",["to-string",["get","ref"]]],["slice",["to-string",["get","ref"]],0,["index-of",";",["to-string",["get","ref"]]]],["to-string",["get","ref"]]]"""

    private fun labels(p: Palette): List<String> {
        val line = """"symbol-placement":"line","text-rotation-alignment":"map","text-pitch-alignment":"viewport""""
        fun text(
            id: String, source: String, filter: String, layout: String, size: String, color: String, bold: Boolean,
            minZoom: Double = 0.0, maxZoom: Double = 24.0, spacing: Double = 0.0, halo: Double = 1.4, field: String = NAME, paint: String = "",
        ) = """{"id":"label.$id","type":"symbol","source":"osm","source-layer":"$source","filter":$filter,"minzoom":$minZoom,"maxzoom":$maxZoom,
            "layout":{"text-field":$field,"text-font":["Noto Sans ${if (bold) "Bold" else "Regular"}"],"text-size":$size,"text-letter-spacing":$spacing,$layout},
            "paint":{"text-color":"$color","text-halo-color":"${p.halo}","text-halo-width":$halo$paint}}"""

        fun taiwan(id: String, kind: String, filter: String, size: String, minZoom: Double, maxZoom: Double, more: String) =
            """{"id":"label.taiwan.$id","type":"symbol","source":"taiwan","filter":["all",["==",["get","k"],"$kind"],$filter],"minzoom":$minZoom,"maxzoom":$maxZoom,
            "layout":{"text-field":["get","n"],"text-font":["Noto Sans Bold"],"text-size":$size,"text-letter-spacing":0.02,"symbol-sort-key":["get","r"],$more},
            "paint":{"text-color":"${p.placeLabel}","text-halo-color":"${p.halo}","text-halo-width":1.4}}"""

        fun shield(id: String, filter: String, image: String, color: String, minZoom: Double) =
            """{"id":"label.$id","type":"symbol","source":"osm","source-layer":"transportation_name","filter":["all",["has","ref"],["<=",["length",$REF],3],["!=",["get","subclass"],"junction"],$filter],
            "minzoom":$minZoom,"layout":{"symbol-placement":"line","symbol-spacing":420,"icon-image":"$image","icon-rotation-alignment":"viewport","text-rotation-alignment":"viewport",
            "text-field":$REF,"text-font":["Noto Sans Bold"],"text-size":9.5,"text-offset":[0,-0.05],"symbol-avoid-edges":true,"text-padding":20,"icon-padding":20},
            "paint":{"text-color":"$color","text-opacity":${p.shieldOpacity},"icon-opacity":${p.shieldOpacity}}}"""

        val districtSizes = numbers(7.0 to 10.5, 9.0 to 12.0, 10.0 to 13.0, 11.3 to 17.0, 12.0 to 19.0, 14.0 to 19.0)
        val citySizes = numbers(4.0 to 10.5, 7.0 to 13.0, 9.0 to 17.0, 11.0 to 24.0, 12.0 to 26.0)
        val roadClasses = classes("motorway", "trunk", "primary", "secondary")
        return listOf(
            """{"id":"oneway","type":"symbol","source":"osm","source-layer":"transportation","minzoom":15.2,"filter":["all",["match",["get","oneway"],[1,-1],true,false],${classes("minor", "tertiary", "secondary", "primary", "service")}],
            "layout":{"symbol-placement":"line","symbol-spacing":180,"icon-image":"$ONEWAY","icon-rotate":["case",["==",["get","oneway"],-1],180,0],"icon-rotation-alignment":"map","icon-padding":12}}""",
            text(
                "waterway", "waterway", """["has","name"]""", "$line,\"symbol-spacing\":350", "10", p.waterLabel, false, minZoom = 11.0, spacing = .1, halo = 0.0,
            ),
            text(
                "water.line", "water_name", """["match",["geometry-type"],["LineString","MultiLineString"],true,false]""", "$line,\"symbol-spacing\":350", "10.5", p.waterLabel, false,
                minZoom = 9.0, spacing = .1, halo = 0.0,
            ),
            text(
                "water", "water_name", """["match",["geometry-type"],["Point","MultiPoint"],true,false]""", "\"text-max-width\":7", numbers(3.0 to 10.0, 8.0 to 12.0, 13.0 to 9.0), p.waterLabel, false,
                spacing = .15, halo = 0.0,
            ),
            text(
                "road.minor", "transportation_name", """["all",["match",["get","class"],["minor","service","track","path"],true,false],["has","name"]]""", "$line,\"symbol-spacing\":320,\"text-padding\":6",
                numbers(14.0 to 7.6, 17.0 to 9.0), p.roadLabel, false, minZoom = 13.9, spacing = .1, halo = 1.1,
            ),
            text(
                "road.tertiary", "transportation_name", """["all",${classes("tertiary")},["has","name"]]""", "$line,\"symbol-spacing\":320,\"text-padding\":6",
                numbers(13.0 to 7.6, 17.0 to 9.6), p.roadLabel, false, minZoom = 13.2, spacing = .1, halo = 1.1,
            ),
            text(
                "road.major", "transportation_name", """["all",$roadClasses,["has","name"],["!=",["get","subclass"],"junction"]]""", "$line,\"symbol-spacing\":360,\"text-padding\":8",
                numbers(12.0 to 8.2, 14.0 to 9.6, 17.0 to 11.0), p.roadLabel, true, minZoom = 11.4, spacing = .06, halo = 1.2,
            ),
            shield("shield.county", classes("secondary", "tertiary"), SHIELD_COUNTY, "#4A4A4A", 11.0),
            shield("shield.provincial", classes("trunk", "primary"), SHIELD_PROVINCIAL, "#FFFFFF", 9.0),
            shield("shield.national", classes("motorway"), SHIELD_NATIONAL, "#3F6B3F", 8.0),
            text(
                "neighbourhood", "place", """["all",${classes("village", "hamlet", "quarter", "neighbourhood", "isolated_dwelling")},["<=",["get","rank"],["step",["zoom"],18,14,40,15,70,16,200]]]""",
                "\"text-max-width\":8,\"symbol-sort-key\":[\"get\",\"rank\"],\"text-padding\":14", numbers(11.0 to 10.0, 13.0 to 11.0, 16.0 to 11.6), p.placeLabel, true, minZoom = 11.8, spacing = .04,
            ),
            anchor(ANCHOR_SPACE),
            text(
                "district", "place", """["all",${classes("suburb", "town")},$OUTSIDE_TAIWAN]""", "\"text-max-width\":8,\"symbol-sort-key\":[\"get\",\"rank\"],\"text-padding\":6",
                districtSizes, p.placeLabel, true, minZoom = 7.0, maxZoom = 14.5, spacing = .02,
            ),
            // 台灣的鄉鎮市區：放大到 11.3 級以前名稱寫在小圓點右邊
            taiwan(
                "district.dot", "district", """["<=",["get","r"],["step",["zoom"],24,8,70,9,160,10,400]]""", districtSizes, minZoom = 7.6, maxZoom = 11.3,
                more = "\"icon-image\":\"$PLACE_DOT\",\"text-anchor\":\"left\",\"text-offset\":[0.45,0],\"text-padding\":8",
            ),
            taiwan("district", "district", "true", districtSizes, minZoom = 11.3, maxZoom = 14.5, more = "\"text-padding\":6"),
            text(
                "state", "place", classes("state", "province"), "\"text-max-width\":8,\"symbol-sort-key\":[\"get\",\"rank\"]", numbers(4.0 to 10.0, 8.0 to 14.0), p.placeLabel, false,
                minZoom = 4.0, maxZoom = 8.5, spacing = .1,
            ),
            text(
                "city", "place", """["all",${classes("city")},$OUTSIDE_TAIWAN]""", "\"text-max-width\":8,\"symbol-sort-key\":[\"get\",\"rank\"],\"text-padding\":4",
                citySizes, p.placeLabel, true, minZoom = 3.0, maxZoom = 13.2, spacing = .02,
            ),
            taiwan("city", "city", "true", citySizes, minZoom = 5.5, maxZoom = 13.2, more = "\"text-padding\":4"),
            text(
                "country", "place", classes("country"), "\"text-max-width\":7,\"symbol-sort-key\":[\"get\",\"rank\"]", numbers(2.0 to 10.0, 5.0 to 16.0, 7.0 to 20.0), p.placeLabel, true,
                minZoom = 1.0, maxZoom = 7.5, spacing = .05,
            ),
        )
    }

    // MARK: 小工具

    private fun quoted(color: String) = "\"$color\""

    /** 看不見的圖層，只用來決定別的圖層放在哪裡 */
    private fun anchor(id: String) = """{"id":"$id","type":"background","layout":{"visibility":"none"}}"""

    /** 顏色隨縮放漸變 */
    private fun zoom(vararg stops: Pair<Double, String>): String =
        """["interpolate",["linear"],["zoom"],${stops.joinToString(",") { "${it.first},\"${it.second}\"" }}]"""

    private fun width(vararg stops: Pair<Double, Double>): String =
        """["interpolate",["exponential",1.4],["zoom"],${stops.joinToString(",") { "${it.first},${it.second}" }}]"""

    private fun numbers(vararg stops: Pair<Double, Double>): String =
        """["interpolate",["linear"],["zoom"],${stops.joinToString(",") { "${it.first},${it.second}" }}]"""

    private fun classes(vararg names: String): String =
        """["match",["get","class"],[${names.joinToString(",") { "\"$it\"" }}],true,false]"""

    private fun fill(id: String, source: String, filter: String, color: String, minZoom: Double = 0.0, extra: String = "") =
        """{"id":"$id","type":"fill","source":"osm","source-layer":"$source","filter":$filter,"minzoom":$minZoom,"paint":{"fill-color":$color${if (extra.isEmpty()) "" else ",$extra"}}}"""

    private fun line(id: String, source: String, filter: String, color: String, width: String, minZoom: Double = 0.0, more: String = ""): String {
        // `line-cap` 屬於 layout，其他都是 paint
        val butt = "\"line-cap\":\"butt\"" in more
        val paint = more.replace(",\"line-cap\":\"butt\"", "")
        return """{"id":"$id","type":"line","source":"osm","source-layer":"$source","filter":$filter,"minzoom":$minZoom,
            "layout":{"line-cap":"${if (butt) "butt" else "round"}","line-join":"round"},"paint":{"line-color":$color,"line-width":$width$paint}}"""
    }
}
