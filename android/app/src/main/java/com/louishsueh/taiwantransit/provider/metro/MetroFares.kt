package com.louishsueh.taiwantransit.provider.metro

import com.louishsueh.taiwantransit.persistence.AppResources
import kotlinx.serialization.Serializable

/**
 * 臺北捷運公司的官方票價表：臺北捷運五條路線與環狀線任兩站的票價。
 *
 * 內建在 `metro_fares.json`，由 `tools/metro-fares/build_metro_fares.py` 從政府資料開放平臺產生。
 * 沒有機場捷運、淡海與安坑輕軌、三鶯線、貓空纜車。
 */
class MetroFareTable(file: FileContent) {
    /**
     * @property full 全票（單程票、電子票證）
     * @property concession 敬老卡、愛心卡、愛心陪伴卡、臺北市與新北市兒童
     */
    data class Fare(val full: Int, val concession: Int)

    @Serializable
    class FileContent(val effective: String, val full: List<Int>, val concession: List<Int>, val stations: List<String>, val rows: List<String>)

    /** 站名 → 第幾站 */
    private val index = file.stations.withIndex().associate { (i, name) -> name to i }

    /** `levels[i][j]`（j < i）：第 i 站與第 j 站之間是第幾個價位。來回同價，只存一半 */
    private val levels = file.rows
    private val prices = file.full.zip(file.concession, ::Fare)

    /** 這一版票價的生效日「2026/9/29」 */
    val effectiveText: String = file.effective.split("-").joinToString("/") { it.toInt().toString() }

    /** 兩站之間的票價；同一站或不在表裡時是 null */
    fun fare(from: String, to: String): Fare? {
        val a = index[from] ?: return null
        val b = index[to] ?: return null
        return if (a == b) null else prices[levels[maxOf(a, b)][minOf(a, b)].digitToInt()]
    }

    companion object {
        val shared: MetroFareTable? by lazy { AppResources.json<FileContent>("metro_fares.json")?.let(::MetroFareTable) }

        /**
         * 這趟車的官方票價；查不到時是 null。
         * 兩站都在機場捷運上時（例如機捷台北車站到三重）搭的是機捷，票價另計，不適用。
         */
        fun official(from: MetroStation, to: MetroStation, system: MetroSystem): Fare? {
            if (system.id != MetroLiveService.trtcSystemID) return null
            if (MetroLiveService.commonOperatorPair(from, to, system)?.first?.tdxOperator == "TYMC") return null
            return shared?.fare(from.name, to.name)
        }
    }
}
