package com.louishsueh.taiwantransit

import android.app.Activity
import android.content.Context
import android.content.Intent
import android.content.res.Configuration
import android.graphics.Bitmap
import android.graphics.Canvas
import android.os.SystemClock
import android.widget.ScrollView
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.width
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.node.RootForTest
import androidx.compose.ui.platform.ComposeView
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.semantics.SemanticsActions
import androidx.compose.ui.semantics.SemanticsNode
import androidx.compose.ui.semantics.getOrNull
import androidx.compose.ui.text.TextLayoutResult
import androidx.compose.ui.unit.Density
import androidx.compose.ui.unit.dp
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import com.louishsueh.taiwantransit.feature.rail.DepartureContent
import com.louishsueh.taiwantransit.feature.rail.TRAStationCard
import com.louishsueh.taiwantransit.feature.rail.TrainTripRow
import com.louishsueh.taiwantransit.provider.rail.StationDeparture
import com.louishsueh.taiwantransit.provider.rail.TrainTrip
import com.louishsueh.taiwantransit.ui.components.MaxFontScale
import com.louishsueh.taiwantransit.util.Fmt
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import java.io.File
import java.time.Instant

/**
 * 臺鐵班次在窄手機、大字級下也要完整：發車時間不能變成「21:…」，其他文字也不能被截斷。
 * 圖片存在手機的 `Android/data/com.louishsueh.taiwantransit/files/rail/`。
 */
@RunWith(AndroidJUnit4::class)
class RailRowTests {
    private val instrumentation = InstrumentationRegistry.getInstrumentation()
    private val context: Context = instrumentation.targetContext

    /** 手機畫面寬度（dp）與系統的「字型大小」 */
    private val screens = listOf(320, 360, 393, 412)
    private val fontScales = listOf(1f, 1.15f, 1.3f, 1.5f, 1.8f, 2f)

    /** 畫面上的一段文字；`scale` 是整行縮小的倍數 */
    private class Shown(val layout: TextLayoutResult, val scale: Float) {
        val text get() = layout.layoutInput.text.text.filterNot(Char::isWhitespace)
    }

    /** 把每種螢幕寬度、每種字級各畫一次 */
    private fun render(name: String, content: @Composable (screen: Int) -> Unit): List<Shown> {
        val activity = instrumentation.startActivitySync(
            Intent(context, MainActivity::class.java).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_CLEAR_TASK).putExtra("uiTesting", true),
        )
        try {
            lateinit var view: ComposeView
            instrumentation.runOnMainSync {
                view = ComposeView(activity)
                view.setContent {
                    Column(Modifier.background(Color.White).padding(8.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                        for (screen in screens) for (scale in fontScales) CompositionLocalProvider(LocalDensity provides density(activity, scale)) { content(screen) }
                    }
                }
                activity.setContentView(ScrollView(activity).apply { addView(view) })
            }
            instrumentation.waitForIdleSync()
            SystemClock.sleep(1_500) // 等文字縮到放得下
            lateinit var shown: List<Shown>
            instrumentation.runOnMainSync {
                shown = texts((view.getChildAt(0) as RootForTest).semanticsOwner.unmergedRootSemanticsNode)
                val bitmap = Bitmap.createBitmap(view.width, view.height, Bitmap.Config.ARGB_8888)
                view.draw(Canvas(bitmap))
                val folder = File(context.getExternalFilesDir(null), "rail").apply { mkdirs() }
                File(folder, "$name.png").outputStream().use { bitmap.compress(Bitmap.CompressFormat.PNG, 100, it) }
            }
            return shown
        } finally {
            instrumentation.runOnMainSync(activity::finish)
        }
    }

    private fun density(activity: Activity, fontScale: Float) =
        Density(activity.createConfigurationContext(Configuration(activity.resources.configuration).apply { this.fontScale = fontScale }))

    private fun texts(node: SemanticsNode): List<Shown> = buildList {
        val layouts = mutableListOf<TextLayoutResult>()
        node.config.getOrNull(SemanticsActions.GetTextLayoutResult)?.action?.invoke(layouts)
        for (layout in layouts) add(Shown(layout, node.boundsInRoot.width / layout.size.width))
        for (child in node.children) addAll(texts(child))
    }

    private fun assertComplete(shown: List<Shown>) {
        for (item in shown) {
            assertFalse("「${item.text}」被截斷", item.layout.hasVisualOverflow)
            val points = item.layout.run { layoutInput.density.run { layoutInput.style.fontSize.toDp() } } * item.scale
            assertTrue("「${item.text}」縮得太小：$points", points >= 7.dp)
        }
    }

    /** 查詢結果的一列：最長的車種、車次與票價 */
    @Test fun testResultRowsShowFullTimes() {
        val trip = TrainTrip(
            "3112", "自強3000", departureTime = "20:48", arrivalTime = "23:05", endingStation = "新左營", delayMinutes = 0, fare = 1490,
            wheelchair = true, bike = true, dining = true, tripLine = "山線",
        )
        val shown = render("results") { screen ->
            Column {
                TrainTripRow(trip, screen, isNext = true)
                TrainTripRow(trip.copy(delayMinutes = 128), screen, isNext = false)
            }
        }
        assertComplete(shown)
        // 誤點的那一列也會列出原定時間
        val rows = screens.size * fontScales.size
        for (time in listOf("20:48", "23:05")) assertEquals(time, rows * 2, shown.count { it.text == time })
        for (time in listOf("22:56", "01:13")) assertEquals("誤點後 $time", rows, shown.count { it.text == time })
    }

    @Composable
    private fun TrainTripRow(trip: TrainTrip, screen: Int, isNext: Boolean) = Box(Modifier.width((screen - 32).dp)) { TrainTripRow(trip, isPast = false, isNext = isNext) }

    /** 車站卡片左右兩欄的一班車：時間、月台、最長的倒數 */
    @Test fun testStationCardRowsShowFullTimes() {
        val now = Instant.now()
        val departure = StationDeparture(
            "3254", "自強3000", departureTime = Fmt.time(now.plusSeconds(107 * 60)), destinationName = "新左營", delayMinutes = 0, tripLine = "山線", platform = "3A",
        )
        val shown = render("departures") { screen ->
            val clock = remember { mutableStateOf(now) }
            MaxFontScale(TRAStationCard.MAX_FONT_SCALE) {
                // 卡片左右各留 12 + 16，兩欄之間 17
                val width = (screen - 56).dp
                val stacksPlatform = TRAStationCard.stacksPlatform(width, columns = 2)
                Column(Modifier.width((width - 17.dp) / 2), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                    DepartureContent(departure, isDeparted = false, stacksPlatform, showsCountdown = true, clock)
                    DepartureContent(departure.copy(typeName = "區間快", delayMinutes = 12), isDeparted = false, stacksPlatform, showsCountdown = true, clock)
                    DepartureContent(departure, isDeparted = true, stacksPlatform, showsCountdown = false, clock)
                }
            }
        }
        assertComplete(shown)
        val rows = screens.size * fontScales.size
        assertEquals("原定時間", rows * 3, shown.count { it.text == departure.departureTime })
        assertEquals("誤點後的時間", rows, shown.count { it.text == departure.copy(delayMinutes = 12).delayedDepartureTime })
    }
}
