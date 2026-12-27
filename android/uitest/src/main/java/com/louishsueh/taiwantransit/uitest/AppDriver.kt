package com.louishsueh.taiwantransit.uitest

import android.app.Instrumentation
import android.graphics.Point
import android.graphics.Rect
import android.os.Build
import android.os.SystemClock
import android.view.accessibility.AccessibilityWindowInfo
import androidx.test.platform.app.InstrumentationRegistry
import androidx.test.uiautomator.By
import androidx.test.uiautomator.BySelector
import androidx.test.uiautomator.StaleObjectException
import androidx.test.uiautomator.UiDevice
import androidx.test.uiautomator.UiObject2
import androidx.test.uiautomator.UiSelector
import java.io.File
import java.util.regex.Pattern
import kotlin.math.PI
import kotlin.math.cos
import kotlin.math.roundToInt
import kotlin.math.sin

/** 操作 App 的工具，相當於 iOS 測試的 `XCUIApplication`。元件的識別碼和 iOS 版相同（Compose 的 `testTag`）。 */
class AppDriver {
    private val instrumentation: Instrumentation = InstrumentationRegistry.getInstrumentation()
    val device: UiDevice = UiDevice.getInstance(instrumentation)
    private val density = instrumentation.context.resources.displayMetrics.density

    val width: Float get() = device.displayWidth / density
    val height: Float get() = device.displayHeight / density

    // MARK: 啟動

    /**
     * 重新啟動 App。`uiTesting`：使用獨立的測試儲存區，清空資料時不會動到使用者自己的收藏與 TDX 金鑰。
     * 權限先給好，不會跳出系統視窗。
     */
    fun launch(deeplink: String? = null, vararg options: Pair<String, Boolean>) {
        device.wakeUp()
        shell("wm dismiss-keyguard")
        shell("am force-stop $PACKAGE")
        val permissions = listOf("ACCESS_FINE_LOCATION", "ACCESS_COARSE_LOCATION") + if (Build.VERSION.SDK_INT >= 33) listOf("POST_NOTIFICATIONS") else emptyList()
        for (p in permissions) shell("pm grant $PACKAGE android.permission.$p")
        val extras = listOf("uiTesting" to true, "resetState" to true) + options
        shell(
            "am start -W -n $PACKAGE/.MainActivity" + extras.joinToString("") { (key, value) -> " --ez $key $value" } +
                if (deeplink != null) " --es deeplink $deeplink" else "",
        )
    }

    /** App 已經開著時打開連結 */
    fun open(link: String) = shell("am start -n $PACKAGE/.MainActivity -a android.intent.action.VIEW -d $link")

    /** App 裡有沒有包進這個檔案（只看有沒有，不讀內容） */
    fun hasAsset(name: String): Boolean =
        instrumentation.context.packageManager.getResourcesForApplication(PACKAGE).assets.list("").orEmpty().contains(name)

    val isInForeground: Boolean get() = device.currentPackageName == PACKAGE

    fun shell(command: String): String = device.executeShellCommand(command)

    /** 假裝人在 `latitude`,`longitude`；結束時要呼叫 `clearLocation`。Android 12 起才有這個指令，更舊的回傳 false */
    fun setLocation(latitude: Double, longitude: Double): Boolean {
        if (Build.VERSION.SDK_INT < 31) return false
        allowMockLocation("allow")
        for (provider in providers) {
            shell("cmd location providers add-test-provider $provider")
            shell("cmd location providers set-test-provider-enabled $provider true")
            shell("cmd location providers set-test-provider-location $provider --location $latitude,$longitude --accuracy 10")
        }
        return true
    }

    fun clearLocation() {
        if (Build.VERSION.SDK_INT < 31) return
        for (provider in providers) shell("cmd location providers remove-test-provider $provider")
        allowMockLocation("default")
    }

    private var originalFontScale: String? = null

    /** 改系統的「字型大小」；結束時要呼叫 `resetFontScale` */
    fun setFontScale(scale: Float) {
        if (originalFontScale == null) originalFontScale = shell("settings get system font_scale").trim()
        shell("settings put system font_scale $scale")
    }

    fun resetFontScale() {
        val original = originalFontScale ?: return
        shell(if (original == "null") "settings delete system font_scale" else "settings put system font_scale $original")
        originalFontScale = null
    }

    /** 允許執行指令的使用者（手機上是 shell，有 root 的模擬器是 root）模擬位置 */
    private fun allowMockLocation(mode: String) = shell("appops set ${shell("id -u").trim()} android:mock_location $mode")

    private val providers = listOf("fused", "gps", "network")

    // MARK: 找元件

    /** 每次都重新讀畫面：系統會快取元件內容，內容換了而沒有通知時會一直讀到舊的 */
    private fun refresh() {
        val automation = instrumentation.uiAutomation
        if (Build.VERSION.SDK_INT >= 33) automation.clearCache() else automation.serviceInfo = automation.serviceInfo
    }

    fun find(selector: BySelector): UiObject2? {
        refresh()
        return device.findObject(selector)
    }

    fun all(selector: BySelector): List<UiObject2> {
        refresh()
        return device.findObjects(selector)
    }

    /** 等到 `body` 有結果（不是 null、不是 false）；畫面更新到一半拿到過期的元件就再試一次 */
    fun <T : Any> waitFor(timeout: Double, body: () -> T?): T? {
        val end = SystemClock.uptimeMillis() + (timeout * 1000).toLong()
        while (true) {
            val value = try {
                body()
            } catch (_: StaleObjectException) {
                null
            }
            if (value != null && value != false) return value
            if (SystemClock.uptimeMillis() >= end) return null
            SystemClock.sleep(150)
        }
    }

    fun wait(selector: BySelector, timeout: Double = 5.0): UiObject2? = waitFor(timeout) { find(selector) }

    /** 文字或說明裡有 `text` 的元件 */
    fun containing(text: String): UiObject2? = find(By.textContains(text)) ?: find(By.descContains(text))

    fun waitContaining(text: String, timeout: Double = 5.0): UiObject2? = waitFor(timeout) { containing(text) }

    /** 文字或說明就是 `text` 的元件 */
    fun exactly(text: String): UiObject2? = find(By.text(text)) ?: find(By.desc(text))

    fun waitExactly(text: String, timeout: Double = 5.0): UiObject2? = waitFor(timeout) { exactly(text) }

    /** 元件自己和裡面所有的文字 */
    fun label(element: UiObject2): String {
        val parts = ArrayList<String>()
        fun visit(o: UiObject2) {
            o.contentDescription?.let { if (it.isNotEmpty()) parts += it }
            o.text?.let { if (it.isNotEmpty()) parts += it }
            o.children.forEach(::visit)
        }
        visit(element)
        return parts.joinToString(" ")
    }

    /** 識別碼符合 `tag`（正規表示式），而且裡面的文字包含每一個 `texts` 的元件 */
    fun find(tag: String, vararg texts: String): UiObject2? =
        all(By.res(Pattern.compile(tag))).firstOrNull { e -> label(e).let { label -> texts.all { it in label } } }

    /**
     * 清單只有畫面上的列存在：往前、往後捲，直到看得到 `tag` 裡有 `texts` 的那一列。
     * 在清單範圍裡慢慢拖，放開後不會繼續滑。
     */
    fun scrollTo(tag: String, vararg texts: String): UiObject2? {
        val rows = By.res(Pattern.compile(tag))
        for (goesBack in listOf(true, false)) {
            var previous: List<String>? = null
            for (attempt in 0 until 15) {
                val visible = all(rows)
                if (visible.isEmpty()) return null
                visible.firstOrNull { e -> label(e).let { l -> texts.all { it in l } } && frame(e).let { it.bottom - it.top >= 30 } }?.let { return it }
                val labels = visible.map(::label)
                if (labels == previous) break // 到底了
                previous = labels
                val top = visible.minOf { it.visibleBounds.top }
                val bottom = visible.maxOf { it.visibleBounds.bottom }
                val near = top + (bottom - top) / 5
                val far = bottom - (bottom - top) / 5
                val x = device.displayWidth / 2
                if (goesBack) device.swipe(x, near, x, far, 40) else device.swipe(x, far, x, near, 40)
                SystemClock.sleep(300)
            }
        }
        return null
    }

    /** 頁面上方的標題 */
    fun waitTitle(containing: String, timeout: Double = 5.0): UiObject2? = wait(By.res("page.title").textContains(containing), timeout)

    /** 元件的範圍，單位 dp */
    fun frame(element: UiObject2): Frame = element.visibleBounds.let { Frame(it, density) }

    class Frame(rect: Rect, density: Float) {
        val left = rect.left / density
        val top = rect.top / density
        val right = rect.right / density
        val bottom = rect.bottom / density
        val height = bottom - top
        val midX = (left + right) / 2
    }

    /** 螢幕鍵盤上緣的位置（dp）；沒有打開時是 null */
    fun keyboardTop(): Float? = instrumentation.uiAutomation.windows.firstOrNull { it.type == AccessibilityWindowInfo.TYPE_INPUT_METHOD }?.let { window ->
        Rect().also(window::getBoundsInScreen).takeIf { it.height() > 0 }?.let { it.top / density }
    }

    // MARK: 動作

    /** 在輸入框打字（鍵盤打不出中文，直接放進去） */
    fun type(field: UiObject2, text: String) {
        field.click()
        SystemClock.sleep(300)
        field.text = text
    }

    fun swipeLeft() {
        SystemClock.sleep(800) // 換頁動畫還沒結束時滑動不算
        val y = device.displayHeight / 2
        device.swipe(device.displayWidth * 5 / 6, y, device.displayWidth / 6, y, 40)
    }

    /** 兩指繞著地圖中央轉 `radians`，或張開／捏合 `scale` 倍 */
    fun twoFingers(radians: Double = 0.0, scale: Double = 1.0) {
        val map = device.findObject(UiSelector().description("地圖"))
        val center = map.visibleBounds.let { Point(it.centerX(), it.centerY()) }
        val radius = 90.0 * density
        fun finger(angle: Double, distance: Double) = Point(center.x + (cos(angle) * distance).roundToInt(), center.y + (sin(angle) * distance).roundToInt())
        val start = radius / maxOf(1.0, scale)
        val end = start * scale
        map.performTwoPointerGesture(finger(0.0, start), finger(PI, start), finger(radians, end), finger(radians + PI, end), 80)
        SystemClock.sleep(800)
    }

    /** 截圖存在 `Android/media/…uitest/additional_test_output`（用 Gradle 跑時會自動複製回電腦），看得到每一步的畫面 */
    fun screenshot(name: String) {
        val folder = InstrumentationRegistry.getArguments().getString("additionalTestOutputDir")?.let(::File)
            ?: instrumentation.context.getExternalFilesDir("screenshots") ?: return
        folder.mkdirs()
        device.takeScreenshot(File(folder, "$name.png"))
    }

    companion object {
        const val PACKAGE = "com.louishsueh.taiwantransit"
    }
}
