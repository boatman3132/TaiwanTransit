package com.louishsueh.taiwantransit

import androidx.compose.ui.geometry.Offset
import com.louishsueh.taiwantransit.model.GeoPoint
import com.louishsueh.taiwantransit.ui.map.MapRegion
import com.louishsueh.taiwantransit.ui.map.MapText
import kotlin.math.abs

/** 地圖排版測試共用：單元測試沒有 Android 的字型，字寬用估算的（中文一個字寬，英數 0.58 個字寬） */
object MapTestSupport {
    fun useEstimatedText() {
        MapText.measurer = { text, font -> text.sumOf { (if (it.code < 0x2E80) 0.58 else 1.0) * font.size }.toFloat() }
    }

    val region = MapRegion(GeoPoint(25.0, 121.5), 0.1, 0.1)

    /** 簡單的投影：經緯度直接換成畫面座標（每 0.001 度 10pt） */
    fun project(p: GeoPoint) = Offset(((p.lon - 121.5) * 10_000).toFloat(), ((25 - p.lat) * 10_000).toFloat())

    fun contains(region: MapRegion, p: GeoPoint) =
        abs(p.lat - region.center.lat) <= region.latitudeDelta / 2 && abs(p.lon - region.center.lon) <= region.longitudeDelta / 2
}
