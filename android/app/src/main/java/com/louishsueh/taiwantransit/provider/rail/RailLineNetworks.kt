package com.louishsueh.taiwantransit.provider.rail

import com.louishsueh.taiwantransit.model.GeoPoint
import com.louishsueh.taiwantransit.persistence.AppResources
import com.louishsueh.taiwantransit.provider.metro.MetroMapLayout
import kotlinx.serialization.Serializable

/**
 * 內建高鐵路線線型（`thsr_network.json`，資料來源 © OpenStreetMap contributors，ODbL）。
 * 車站沿用 `THSRLine.stations`，顯示位置對齊到路線中心線上。
 */
class THSRNetwork private constructor(
    val segments: List<List<GeoPoint>>,
    /** 每個點跟臺鐵共用路廊的程度（0：獨立路線，1：與臺鐵同一路廊，地圖上畫在臺鐵旁邊；資料建置時預先算好） */
    val shifts: List<List<Double>>,
    val stations: List<Station>,
) {
    data class Station(
        val id: String,
        val name: String,
        /** 對齊到路線中心線後的位置（地圖顯示用） */
        val location: GeoPoint,
    )

    @Serializable
    private class FileContent(val path: List<List<List<Double>>>)

    companion object {
        /** 高鐵橘 */
        const val color = "#E46D1F"

        val shared: THSRNetwork by lazy {
            val path = AppResources.json<FileContent>("thsr_network.json")?.path ?: emptyList()
            val segments = railSegments(path)
            val stations = THSRLine.stations.map { st ->
                Station(st.id, st.name, if (segments.isEmpty()) st.location else MetroMapLayout.snap(st.location, segments, 150.0))
            }
            THSRNetwork(segments, railShifts(path), stations)
        }
    }
}

/**
 * 內建阿里山林業鐵路路線線型與車站（`alishan_network.json`，資料來源 © OpenStreetMap contributors，ODbL）。
 * 本線 嘉義－阿里山，以及神木線、沼平線、祝山線；車站顯示位置對齊到路線中心線上。
 */
class AlishanNetwork private constructor(
    val segments: List<List<GeoPoint>>,
    /** 每個點跟臺鐵共用路廊的程度（0：獨立路線，1：與臺鐵同一路廊，畫在臺鐵旁邊；資料建置時預先算好） */
    val shifts: List<List<Double>>,
    val stations: List<Station>,
) {
    data class Station(
        val name: String,
        val location: GeoPoint,
        /** 主要車站（嘉義、竹崎、奮起湖、阿里山）：圓點較大 */
        val major: Boolean,
    )

    @Serializable
    private class FileContent(val path: List<List<List<Double>>>, val stations: List<FileStation>)

    @Serializable
    private class FileStation(val name: String, val lat: Double, val lon: Double, val major: Boolean? = null)

    companion object {
        /** 林鐵紅 */
        const val color = "#C8161D"

        /** 嘉義站與臺鐵共站：地圖上沿用臺鐵嘉義站，不另畫林鐵車站 */
        val sharedWithTRA = setOf("嘉義")

        val shared: AlishanNetwork by lazy {
            val file = AppResources.json<FileContent>("alishan_network.json")
                ?: return@lazy AlishanNetwork(emptyList(), emptyList(), emptyList())
            val segments = railSegments(file.path)
            AlishanNetwork(
                segments, railShifts(file.path),
                file.stations.map { Station(it.name, MetroMapLayout.snap(GeoPoint(it.lat, it.lon), segments, 150.0), it.major ?: false) },
            )
        }
    }
}

private fun railSegments(path: List<List<List<Double>>>): List<List<GeoPoint>> =
    path.map { seg -> seg.mapNotNull { if (it.size >= 2) GeoPoint(it[0], it[1]) else null } }

private fun railShifts(path: List<List<List<Double>>>): List<List<Double>> =
    path.map { seg -> seg.mapNotNull { if (it.size >= 3) it[2] else if (it.size == 2) 0.0 else null } }
