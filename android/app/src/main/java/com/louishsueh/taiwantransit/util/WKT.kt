package com.louishsueh.taiwantransit.util

import com.louishsueh.taiwantransit.model.GeoPoint

/** 解析路線線型（WKT 格式，例如 "LINESTRING(121.5 25.0, 121.6 25.1)"）。 */
object WKT {
    fun parsePoints(wkt: String): List<GeoPoint> {
        var i = wkt.indexOf('(')
        if (i < 0) return emptyList()
        val n = wkt.length
        val result = ArrayList<GeoPoint>()
        // 每一組座標讀到逗號為止，只取前兩個數字（經度、緯度）
        while (i < n) {
            var lon = Double.NaN
            var lat = Double.NaN
            var count = 0
            while (i < n && wkt[i] != ',') {
                val c = wkt[i]
                if (c == ' ' || c == '\t' || c == '\n' || c == '\r' || c == '(' || c == ')') { i++; continue }
                val start = i
                while (i < n) {
                    val d = wkt[i]
                    if (d == ',' || d == ' ' || d == '\t' || d == '\n' || d == '\r' || d == '(' || d == ')') break
                    i++
                }
                val value = wkt.substring(start, i).toDoubleOrNull() ?: continue
                if (count == 0) lon = value else if (count == 1) lat = value
                count++
            }
            if (count >= 2) {
                val p = GeoPoint(lat = lat, lon = lon)
                if (p.isValid) result.add(p)
            }
            i++
        }
        return result
    }
}
