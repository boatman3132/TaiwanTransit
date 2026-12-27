package com.louishsueh.taiwantransit

import android.content.Context
import android.graphics.Bitmap
import android.graphics.Color as Argb
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.toArgb
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import com.louishsueh.taiwantransit.feature.metro.trains.MetroTrainCrowding
import com.louishsueh.taiwantransit.feature.metro.trains.MetroTrainImage
import com.louishsueh.taiwantransit.feature.route.BusPinMarker
import com.louishsueh.taiwantransit.ui.map.MapImage
import com.louishsueh.taiwantransit.ui.map.UserLocationMarker
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import kotlin.math.abs

/** 地圖標示實際畫出來的樣子（要有 Android 的繪圖功能，所以在手機／模擬器上跑） */
@RunWith(AndroidJUnit4::class)
class MapImageTests {
    private val context: Context = InstrumentationRegistry.getInstrumentation().targetContext
    private val scale = 4f

    private fun bitmap(image: MapImage): Bitmap = image.bitmap(scale, 640)

    /** 不透明的部分的正中央離圖中央多遠（dp） */
    private fun drawnOffset(image: MapImage): Offset {
        val bitmap = bitmap(image)
        var left = bitmap.width
        var right = -1
        var top = bitmap.height
        var bottom = -1
        for (y in 0 until bitmap.height) for (x in 0 until bitmap.width) {
            if (Argb.alpha(bitmap.getPixel(x, y)) <= 128) continue
            left = minOf(left, x)
            right = maxOf(right, x)
            top = minOf(top, y)
            bottom = maxOf(bottom, y)
        }
        assertTrue("圖示沒有畫出來", right >= 0)
        return Offset((left + right + 1 - bitmap.width) / 2f / scale, (top + bottom + 1 - bitmap.height) / 2f / scale)
    }

    private fun assertCentered(image: MapImage) {
        val offset = drawnOffset(image)
        assertEquals(0f, offset.x, 0.5f)
        assertEquals(0f, offset.y, 0.5f)
    }

    /** 圖示要畫在正中央，公車、目前位置才不會偏離路線 */
    @Test fun testMarkersAreDrawnAtTheirCenter() {
        val marker = BusPinMarker(context)
        // 沒有行駛方向時只有圓圈，上下左右對稱，量得出中心
        assertCentered(marker.ring)
        assertCentered(marker.bus)
        assertCentered(UserLocationMarker.dot)
        // 尖端朝下的外框：左右對稱
        assertEquals(0f, drawnOffset(marker.pointer).x, 0.5f)
    }

    /** 每節車廂一個擁擠度圓點，從車頭起排 */
    @Test fun testTrainShowsOneDotPerCar() {
        val cars = listOf(1, 2, 3, 4, 1, 2)
        val image = MetroTrainImage.image(Color(0xFF0070BD), cars)
        val bitmap = bitmap(image)
        val (x, ys) = MetroTrainImage.dots(cars.size).let { dots -> dots.first().x to dots.map { it.y } }
        assertEquals(cars.size, ys.size)
        for ((level, y) in cars.zip(ys)) {
            assertSameColor(MetroTrainCrowding.color(level), bitmap.getPixel((x * scale).toInt(), (y * scale).toInt()))
        }
        // 車頭朝上、車身在行駛方向的右邊
        assertTrue(ys.zipWithNext().all { (a, b) -> a < b })
        assertTrue(x > image.size.width / 2)
    }

    /** 沒有擁擠度資料：只有車身的顏色 */
    @Test fun testTrainWithoutCrowdingHasNoDots() {
        val color = Color(0xFF0070BD)
        val image = MetroTrainImage.image(color, emptyList())
        val bitmap = bitmap(image)
        val x = (MetroTrainImage.dots(1).first().x * scale).toInt()
        for (y in listOf(0.45f, 0.6f, 0.75f)) assertSameColor(color, bitmap.getPixel(x, (image.size.height * y * scale).toInt()))
    }

    private fun assertSameColor(expected: Color, actual: Int) {
        val e = expected.toArgb()
        val distance = listOf(Argb.red(e) - Argb.red(actual), Argb.green(e) - Argb.green(actual), Argb.blue(e) - Argb.blue(actual)).maxOf { abs(it) }
        assertTrue("顏色應是 ${Integer.toHexString(e)}，畫出來是 ${Integer.toHexString(actual)}", distance <= 6 && Argb.alpha(actual) > 250)
    }
}
