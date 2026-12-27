package com.louishsueh.taiwantransit

import com.louishsueh.taiwantransit.ui.AutoSpacing
import com.louishsueh.taiwantransit.ui.TextFit
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/** 把文字的大小、字距調成和 iOS 一樣（見 `TextFit`） */
class TextFitTests {
    /** 插進去的空白只是用來調整間距，拿掉後要和原文相同 */
    private fun shown(text: String) = TextFit.fit(text, 15f, 400).text?.text?.replace(" ", "")?.replace("\u00A0", "") ?: text

    @Test fun testKeepsText() {
        for (text in listOf("臺北車站(忠孝)", "307", "往板橋", "未設定TDX金鑰時：雙北公車使用臺北市開放資料，", "「會員中心」", "（免金鑰）", "回家🏠", ""))
            assertEquals(text, shown(text))
    }

    /** 整段都是同一種字時不必拆開 */
    @Test fun testWholeTextOfOneKind() {
        assertNull(TextFit.fit("臺北車站", 17f, 400).text)
        assertNull(TextFit.fit("YouBike", 17f, 400).text)
        assertNotNull(TextFit.fit("臺北101", 17f, 400).text)
    }

    /** iOS 在 20 點以上換成比較窄的標題字 */
    @Test fun testIdeographSize() {
        assertTrue(TextFit.ideographs(20f).scale < TextFit.ideographs(17f).scale)
    }

    /** 數字等寬時每個數字的字距都一樣，倒數才不會左右跳動 */
    @Test fun testTabularDigits() {
        assertNull(TextFit.fit("10987654321", 15f, 400, isTabular = true).text)
        assertNotNull(TextFit.fit("10987654321", 15f, 400).text)
    }

    @Test fun testGapBetweenScripts() {
        assertEquals(listOf(1), AutoSpacing.positions("7分鐘後"))
        assertEquals(listOf(4), AutoSpacing.positions("臺北車站(忠孝)"))
        assertEquals(emptyList<Int>(), AutoSpacing.positions("臺北 101"))
        // 日期的數字和「月」「日」靠得比較近
        assertTrue(AutoSpacing.width('2', '月') < AutoSpacing.width('2', '年'))
    }
}
