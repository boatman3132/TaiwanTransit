package com.louishsueh.taiwantransit

import android.content.Context
import android.content.res.Configuration
import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.Path
import android.view.View
import android.view.View.MeasureSpec
import android.widget.FrameLayout
import android.widget.TextView
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import com.louishsueh.taiwantransit.model.ArrivalState
import com.louishsueh.taiwantransit.model.ScheduledArrival
import com.louishsueh.taiwantransit.widget.FavoriteArrival
import com.louishsueh.taiwantransit.widget.FavoritesEntry
import com.louishsueh.taiwantransit.widget.FavoritesProvider
import com.louishsueh.taiwantransit.widget.WidgetFamily
import com.louishsueh.taiwantransit.widget.WidgetSize
import com.louishsueh.taiwantransit.widget.WidgetViews
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import java.io.File
import java.time.Instant
import java.time.LocalDate
import java.time.ZoneId

/**
 * 把小工具各尺寸渲染成圖片，確認版面正常、沒有截斷。
 * 圖片存在手機的 `Android/data/com.louishsueh.taiwantransit/files/widgets/`（小工具選單裡的預覽圖也是這樣產生的）。
 */
@RunWith(AndroidJUnit4::class)
class WidgetSnapshotTests {
    private val context: Context = InstrumentationRegistry.getInstrumentation().targetContext

    private fun themed(isDark: Boolean): Context = context.createConfigurationContext(
        Configuration(context.resources.configuration).apply {
            uiMode = (uiMode and Configuration.UI_MODE_NIGHT_MASK.inv()) or if (isDark) Configuration.UI_MODE_NIGHT_YES else Configuration.UI_MODE_NIGHT_NO
        },
    )

    private fun render(size: WidgetSize, entry: FavoritesEntry, name: String, isDark: Boolean = false): View {
        val context = themed(isDark)
        val density = context.resources.displayMetrics.density
        val width = (size.width * density).toInt()
        val height = (size.height * density).toInt()
        lateinit var view: View
        InstrumentationRegistry.getInstrumentation().runOnMainSync {
            view = WidgetViews(context, size).make(entry).apply(context, FrameLayout(context))
            view.measure(MeasureSpec.makeMeasureSpec(width, MeasureSpec.EXACTLY), MeasureSpec.makeMeasureSpec(height, MeasureSpec.EXACTLY))
            view.layout(0, 0, width, height)
            val bitmap = Bitmap.createBitmap(width, height, Bitmap.Config.ARGB_8888)
            Canvas(bitmap).apply {
                val radius = 22 * density
                clipPath(Path().apply { addRoundRect(0f, 0f, width.toFloat(), height.toFloat(), radius, radius, Path.Direction.CW) })
                view.draw(this)
            }
            val folder = File(context.getExternalFilesDir(null), "widgets").apply { mkdirs() }
            File(folder, "$name.png").outputStream().use { bitmap.compress(Bitmap.CompressFormat.PNG, 100, it) }
        }
        return view
    }

    /** 畫面上看得到的文字 */
    private fun texts(view: View): List<TextView> = buildList {
        fun visit(v: View) {
            if (v.visibility != View.VISIBLE) return
            if (v is TextView) add(v)
            if (v is android.view.ViewGroup) for (i in 0 until v.childCount) visit(v.getChildAt(i))
        }
        visit(view)
    }

    private fun assertNotTruncated(view: View) {
        for (t in texts(view)) {
            val layout = t.layout ?: continue
            assertEquals("「${t.text}」被截斷", 0, layout.getEllipsisCount(0))
            assertTrue("「${t.text}」上下被切掉", layout.height <= t.height)
        }
    }

    private val small = WidgetSize(170, 170)
    private val medium = WidgetSize(364, 170)
    private val large = WidgetSize(364, 382)
    private val row = WidgetSize(364, 80)

    @Test
    fun testRenderAllFamiliesWithData() {
        val date = LocalDate.of(2026, 1, 1).atTime(9, 41).atZone(ZoneId.systemDefault()).toInstant()
        val entry = FavoritesEntry(date, "最愛", FavoritesProvider.sampleRows, "lake")
        for ((name, size) in listOf("small" to small, "medium" to medium, "large" to large, "row" to row)) {
            assertEquals(name, size.family.name)
            val view = render(size, entry, "widget-$name")
            assertNotTruncated(view)
            assertTrue(texts(view).any { it.text.toString() == "新東里" })
            assertNotTruncated(render(size, entry, "widget-$name-dark", isDark = true))
        }
    }

    /** 還沒發車、依時刻表推算的時間（上面有「尚未發車」小字） */
    @Test
    fun testRenderScheduled() {
        val now = Instant.now()
        val scheduled = ArrivalState.Scheduled(ScheduledArrival(departure = now.plusSeconds(600), arrival = now.plusSeconds(900), origin = "內湖"))
        val entry = FavoritesEntry(now, "最愛", FavoritesProvider.sampleRows.map { FavoriteArrival(it.item, scheduled) }, "lake")
        for ((name, size) in listOf("small" to small, "medium" to medium, "large" to large)) {
            val view = render(size, entry, "widget-$name-scheduled")
            assertNotTruncated(view)
            assertTrue(texts(view).any { it.text.toString() == "尚未發車" })
        }
    }

    @Test
    fun testRenderEmptyAndOtherTheme() {
        val empty = FavoritesEntry(Instant.now(), "回家🏠", emptyList(), "sunset")
        for ((name, size) in listOf("small" to small, "medium" to medium, "large" to large, "row" to row)) {
            val view = render(size, empty, "widget-$name-empty")
            assertNotTruncated(view)
            assertNotNull(texts(view).firstOrNull { "收藏" in it.text })
        }
        val failed = FavoritesEntry(Instant.now(), "最愛", FavoritesProvider.sampleRows.map { FavoriteArrival(it.item, null) }, "night", "無法更新")
        val view = render(medium, failed, "widget-medium-error")
        assertTrue(texts(view).any { it.text.toString() == "無法更新" })
        assertEquals(3, texts(view).count { it.text.toString() == "--" })
        assertNull(texts(view).firstOrNull { "分" in it.text })
        assertTrue(texts(render(medium, FavoritesEntry(Instant.now(), "最愛", FavoritesProvider.sampleRows, "night"), "widget-medium-night")).any { it.text.toString() == "3 分" })
    }

    @Test
    fun testLayoutFollowsActualSize() {
        assertEquals(WidgetFamily.row, WidgetSize(300, 70).family)
        assertEquals(WidgetFamily.row, WidgetSize(359, 104).family)
        assertEquals(WidgetFamily.small, WidgetSize(160, 180).family)
        assertEquals(WidgetFamily.medium, WidgetSize(340, 190).family)
        assertEquals(WidgetFamily.large, WidgetSize(340, 380).family)
    }
}
