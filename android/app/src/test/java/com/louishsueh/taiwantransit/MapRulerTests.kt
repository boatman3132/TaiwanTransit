package com.louishsueh.taiwantransit

import com.louishsueh.taiwantransit.ui.map.MapRuler
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class MapRulerTests {
    @Test
    fun testPicksRoundDistances() {
        assertEquals(MapRuler(2_500.0, 3), MapRuler.fitting(61.3))
        assertEquals(MapRuler(50.0, 2), MapRuler.fitting(1.0))
        assertEquals(MapRuler(100_000.0, 3), MapRuler.fitting(2_400.0))
    }

    @Test
    fun testLabels() {
        assertEquals(listOf("0", "2.5", "5", "7.5"), MapRuler(2_500.0, 3).labels)
        assertEquals("公里", MapRuler(2_500.0, 3).unitName)
        assertEquals(listOf("0", "50", "100"), MapRuler(50.0, 2).labels)
        assertEquals("公尺", MapRuler(50.0, 2).unitName)
        assertEquals(listOf("0", "0.5", "1"), MapRuler(500.0, 2).labels)
        assertEquals("公里", MapRuler(500.0, 2).unitName)
        assertEquals(listOf("0", "100", "200", "300"), MapRuler(100_000.0, 3).labels)
    }

    /** 任何縮放程度都有刻度，而且夠寬、數字不會擠在一起 */
    @Test
    fun testAlwaysFits() {
        var scale = 0.05
        while (scale < 20_000) {
            val ruler = MapRuler.fitting(scale)
            val width = ruler.total / scale
            assertTrue("$scale：$width", width in 75.0..130.0)
            assertTrue("$scale", width / ruler.count >= 25)
            scale *= 1.07
        }
    }
}
