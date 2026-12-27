package com.louishsueh.taiwantransit

import com.louishsueh.taiwantransit.model.GeoPoint
import com.louishsueh.taiwantransit.ui.components.PlaceResult
import com.louishsueh.taiwantransit.ui.components.PlaceSearch
import com.louishsueh.taiwantransit.ui.map.MapRegion
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

/** 地點搜尋（iOS 用系統的地圖搜尋，Android 用 OpenStreetMap 的 Photon） */
class PlaceSearchTests {
    private fun feature(properties: String, coordinates: String = "121.5, 25.05") =
        """{"type":"FeatureCollection","features":[{"type":"Feature","geometry":{"type":"Point","coordinates":[$coordinates]},"properties":{$properties}}]}""".toByteArray()

    @Test fun testParsesPlaceWithTaiwaneseAddress() {
        val data = feature(""""name":"臺北小巨蛋","street":"南京東路四段","housenumber":"2","district":"松山區","city":"臺北市","country":"臺灣","countrycode":"TW"""", "121.5503, 25.0512")
        val place = PlaceSearch.parse(data).single()
        assertEquals("臺北小巨蛋", place.name)
        assertEquals("臺北市松山區南京東路四段2號", place.address)
        assertEquals(25.0512, place.location.lat, 1e-6)
        assertEquals(121.5503, place.location.lon, 1e-6)
    }

    @Test fun testSkipsPlacesWithoutName() {
        assertEquals(emptyList<PlaceResult>(), PlaceSearch.parse(feature(""""street":"中山路","countrycode":"TW"""")))
    }

    /** 長按地圖：沒有名稱的地方用路名和門牌 */
    @Test fun testReverseFallsBackToRoad() {
        val point = GeoPoint(25.05, 121.5)
        val place = PlaceSearch.parseReverse(feature(""""street":"承德路一段","housenumber":"10","city":"臺北市","countrycode":"TW""""), point)
        assertEquals("承德路一段10號", place?.name)
        assertEquals(point, place?.location)
    }

    /** 同一座車站在開放地圖上常有好幾個點，「臺」「台」也算同名 */
    @Test fun testMergesSamePlace() {
        val a = PlaceResult("台北車站", "", GeoPoint(25.0478, 121.5170))
        val b = PlaceResult("臺北車站", "臺北市中正區", GeoPoint(25.0480, 121.5172))
        val far = PlaceResult("臺北車站", "", GeoPoint(25.10, 121.5172))
        assertEquals(listOf(a, far), PlaceSearch.merged(listOf(a, b, far)))
    }

    /** 站名完全相同的車站，離得遠也找得到；只有一部分相同的只找附近 */
    @Test fun testFindsStationsByName() = runBlocking {
        val taipei = GeoPoint(25.0478, 121.5170)
        val nearby = MapRegion.meters(taipei, 60_000.0)
        suspend fun names(query: String) = PlaceSearch.stations(query, taipei, nearby, PlaceSearch.taiwanRegion).map { it.name }
        assertEquals(setOf("新竹車站", "高鐵新竹站"), names("新竹").toSet())
        assertEquals("台北車站", names("臺北車站").first().replace("臺", "台"))
        assertEquals(emptyList<String>(), names("美麗"))
    }

    @Test fun testOtherSpelling() {
        assertEquals("臺北101", PlaceSearch.otherSpelling("台北101"))
        assertEquals("台大醫院", PlaceSearch.otherSpelling("臺大醫院"))
        assertNull(PlaceSearch.otherSpelling("小巨蛋"))
    }
}
