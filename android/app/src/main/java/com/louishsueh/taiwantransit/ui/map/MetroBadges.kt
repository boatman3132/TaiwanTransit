package com.louishsueh.taiwantransit.ui.map

import android.graphics.Canvas
import android.graphics.RectF
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Rect
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Color
import com.louishsueh.taiwantransit.model.GeoPoint
import com.louishsueh.taiwantransit.provider.metro.MetroMapLayout
import com.louishsueh.taiwantransit.provider.metro.MetroSystem
import com.louishsueh.taiwantransit.ui.colorLine
import kotlin.math.max
import kotlin.math.pow

/** 捷運路線與車站的基本樣式（車站編號牌見 `MetroBadgeRenderer`） */
object MetroMapStyle {
    const val lineWidth = 4.5f

    /**
     * 站名除了編號牌正下方之外還能放哪裡（站名中心相對車站點的位移，依序嘗試）：
     * 上、右、左，接著是下方／上方往旁邊錯開、左右往上下錯開
     */
    fun nameOffsets(label: Size, badge: Size): List<Offset> {
        val v = (badge.height + label.height) / 2 + 1
        val h = (badge.width + label.width) / 2 + 2
        val result = arrayListOf(Offset(0f, -v), Offset(h, 0f), Offset(-h, 0f))
        for (k in SHIFTED) {
            result += Offset(h * k, v)
            result += Offset(h * -k, v)
            result += Offset(h * k, -v)
            result += Offset(h * -k, -v)
        }
        for (k in ASIDE) {
            result += Offset(h, badge.height * k)
            result += Offset(h, badge.height * -k)
            result += Offset(-h, badge.height * k)
            result += Offset(-h, badge.height * -k)
        }
        return result
    }

    private val SHIFTED = floatArrayOf(0.25f, 0.5f, 0.75f)
    private val ASIDE = floatArrayOf(0.25f, 0.5f)

    fun isInterchange(dot: MetroMapLayout.Dot): Boolean = dot.isInterchange || dot.lineColors.size > 1
    fun size(dot: MetroMapLayout.Dot): Float = if (isInterchange(dot)) 15f else 11f
    fun ringWidth(dot: MetroMapLayout.Dot): Float = if (isInterchange(dot)) 3f else 2.5f
    fun ring(dot: MetroMapLayout.Dot): Color = if (isInterchange(dot)) Color.Black.copy(alpha = 0.75f) else colorLine(dot.lineColors.firstOrNull() ?: "gray")

    /** 很淺的線色（淡海輕軌的淺粉紅、環狀線黃）白字看不清楚，改用深色字 */
    fun isLight(color: Color): Boolean {
        fun linear(c: Float): Double = if (c <= 0.04045f) c / 12.92 else ((c + 0.055) / 1.055).pow(2.4)
        return 0.2126 * linear(color.red) + 0.7152 * linear(color.green) + 0.0722 * linear(color.blue) > 0.56
    }
}

/**
 * 捷運車站編號牌的內容：帶圓角的長方形，裡面分兩行寫站碼（「R」「10」），樣式同車站裡的路線圖。
 * 選了出發站之後，同一個框改寫到這一站的時間（「12」「分」）或票價（「25」「元」），字體、大小、外框都一樣。
 */
data class MetroBadgeContent(
    val cells: List<Cell>,
    /** 轉乘站：外面再包一層黑框，一條線一格 */
    val isInterchange: Boolean,
    val value: Value? = null,
    /** 出發站：整格塗滿路線色 */
    val isOrigin: Boolean = false,
) {
    /** 一格：一條路線的站碼；`color` 是路線顏色（十六進位） */
    data class Cell(val code: String, val color: String)

    /** 框裡要寫的時間／票價（上下兩行） */
    data class Value(val top: String, val bottom: String)

    companion object {
        /** 站碼分兩行：「BL12」→「BL」「12」、「R22A」→「R」「22A」；沒有英文字首的（臺中捷運「103a」）只有一行 */
        fun lines(code: String): List<String> {
            val prefix = code.takeWhile { it.isLetter() }
            return listOf(prefix, code.drop(prefix.length)).filter { it.isNotEmpty() }
        }

        /** 地圖上的車站點 → 編號牌（合併在同一點的每條路線各一格） */
        operator fun invoke(dot: MetroMapLayout.Dot, system: MetroSystem): MetroBadgeContent {
            val cells = ArrayList<Cell>()
            for (id in dot.stationIDs) {
                val station = system.station(id) ?: continue
                val line = system.lines.firstOrNull { l -> l.branches.any { id in it } }
                val cell = Cell(station.code, line?.colorOf(id) ?: "#888888")
                if (cell !in cells) cells.add(cell)
            }
            return MetroBadgeContent(cells, dot.isInterchange)
        }
    }
}

/**
 * 編號牌的大小：捷運頁用標準大小，其他地圖（YouBike、公車路線、大眾運輸…）用小一號；
 * 太擠時縮成沒有字的小長方形。`dot` 是捷運頁縮小後用的圓點（空心圓圈，轉乘站大一點、黑框）
 */
enum class MetroBadgeSize(internal val scale: Float) {
    regular(1f), small(0.82f), mini(1f), dot(1f);

    /** 有寫字的牌子 */
    val showsText: Boolean get() = this == regular || this == small
}

/** 畫編號牌的圖 */
object MetroBadgeRenderer {
    private val cellSize = Size(22f, 27f)
    private val miniSize = Size(9f, 12f)
    private const val DOT = 11f
    private const val INTERCHANGE_DOT = 14f

    /** 轉乘站黑框的粗細、兩格之間的距離 */
    private const val FRAME = 2.5f
    private const val GAP = 1.5f
    private val frameColor = Color(0.1f, 0.1f, 0.1f)

    fun size(content: MetroBadgeContent, size: MetroBadgeSize): Size {
        if (size == MetroBadgeSize.mini) return if (content.isInterchange) Size(miniSize.width + 2, miniSize.height + 2) else miniSize
        if (size == MetroBadgeSize.dot) return (if (content.isInterchange) INTERCHANGE_DOT else DOT).let { Size(it, it) }
        val s = size.scale
        // 寫時間／票價時，轉乘站和一般車站的框一樣大
        if (content.value != null) return Size(cellSize.width * s, cellSize.height * s)
        val count = max(content.cells.size, 1)
        val w = (cellSize.width * count + GAP * (count - 1)) * s
        val h = cellSize.height * s
        return if (content.isInterchange) Size(w + FRAME * 2 * s, h + FRAME * 2 * s) else Size(w, h)
    }

    fun image(content: MetroBadgeContent, size: MetroBadgeSize): MapImage {
        val c = if (size.showsText) content else content.copy(value = null, isOrigin = false)
        val key = buildString {
            append("metro.").append(size.ordinal).append(if (c.isInterchange) "x" else "-").append(if (c.isOrigin) "o" else "-")
            if (size.showsText || !c.isInterchange) for (cell in c.cells) append('|').append(if (size.showsText && c.value == null) cell.code else "").append(cell.color)
            c.value?.let { append('=').append(it.top).append('/').append(it.bottom) }
        }
        val bounds = size(c, size)
        return MapImage(key, bounds) { canvas ->
            when (size) {
                MetroBadgeSize.mini -> drawMini(canvas, c, bounds)
                MetroBadgeSize.dot -> drawDot(canvas, c, bounds)
                else -> draw(canvas, c, bounds, size.scale)
            }
        }
    }

    private fun ring(content: MetroBadgeContent): Color = if (content.isInterchange) frameColor else colorLine(content.cells.firstOrNull()?.color ?: "#888888")

    private fun drawMini(canvas: Canvas, content: MetroBadgeContent, size: Size) {
        val box = RectF(1f, 1f, size.width - 1, size.height - 1)
        canvas.drawRoundRect(box, 2.5f, 2.5f, fillPaint(Color.White))
        canvas.drawRoundRect(box, 2.5f, 2.5f, strokePaint(ring(content), 2f))
    }

    private fun drawDot(canvas: Canvas, content: MetroBadgeContent, size: Size) {
        val line = if (content.isInterchange) 3f else 2.5f
        val r = size.width / 2
        canvas.drawCircle(r, r, r - line / 2, fillPaint(Color.White))
        canvas.drawCircle(r, r, r - line / 2, strokePaint(ring(content), line))
    }

    private fun draw(canvas: Canvas, content: MetroBadgeContent, size: Size, s: Float) {
        // 寫時間／票價時只有一格，大小和一般車站相同；轉乘站的框線左右各是一條路線的顏色
        content.value?.let {
            drawCell(canvas, listOf(it.top, it.bottom), content.cells.map { c -> c.color }, content.isOrigin, RectF(0f, 0f, size.width, size.height), s)
            return
        }
        var inset = 0f
        if (content.isInterchange) {
            canvas.drawRoundRect(0f, 0f, size.width, size.height, 8 * s, 8 * s, fillPaint(frameColor))
            inset = FRAME * s
        }
        content.cells.forEachIndexed { i, cell ->
            val x = inset + i * (cellSize.width + GAP) * s
            drawCell(
                canvas, MetroBadgeContent.lines(cell.code), listOf(cell.color), content.isOrigin, RectF(x, inset, x + cellSize.width * s, inset + cellSize.height * s), s,
            )
        }
    }

    private fun drawCell(canvas: Canvas, lines: List<String>, lineColors: List<String>, filled: Boolean, rect: RectF, s: Float) {
        val border = 2 * s
        val box = RectF(rect.left + border / 2, rect.top + border / 2, rect.right - border / 2, rect.bottom - border / 2)
        val colors = lineColors.ifEmpty { listOf("#888888") }.map { colorLine(it) }
        val step = rect.width() / colors.size
        colors.forEachIndexed { i, color ->
            canvas.save()
            canvas.clipRect(rect.left + i * step, rect.top, rect.left + (i + 1) * step, rect.bottom)
            canvas.drawRoundRect(box, 5.5f * s, 5.5f * s, fillPaint(if (filled) color else Color.White))
            canvas.drawRoundRect(box, 5.5f * s, 5.5f * s, strokePaint(color, border))
            canvas.restore()
        }
        val text = if (!filled || colors.any { MetroMapStyle.isLight(it) }) Color(0.08f, 0.08f, 0.08f) else Color.White
        val available = rect.width() - border * 2 - s
        val lineHeight = 10.5f * s
        var y = rect.centerY() - lineHeight * lines.size / 2
        for (line in lines) {
            var font = MapFont(10.5f * s, 500)
            val width = MapText.width(line, font)
            if (width > available) font = font.copy(size = font.size * available / width)
            // 以大寫字母的高度置中，英文、數字、中文上下才會平均
            MapText.draw(canvas, line, rect.centerX(), y + lineHeight / 2 + font.size * CAP_HEIGHT / 2, font, text)
            y += lineHeight
        }
    }

    private const val CAP_HEIGHT = 0.711f
}

/**
 * 排地圖上的捷運車站編號牌。
 * - 捷運頁、大眾運輸地圖（`allOrDots`）：整個路網的編號都放得下才顯示編號，否則全部是圓點；
 *   再縮小時只留進出站人數多的車站，最後只剩路線（見 `StationTier`）
 * - 其他地圖（`layout`）：依順序放，跟已放好的重疊就縮成沒有字的小長方形，放大地圖後再換回編號
 */
object MetroBadgeLayout {
    data class Item(
        val id: String,
        val name: String,
        val point: GeoPoint,
        val content: MetroBadgeContent,
        /** 屬於哪個路網（臺北、臺中、高雄…）：同一張地圖有好幾個路網時，各自決定要顯示站碼還是圓點 */
        val system: String = "",
        /** 縮小地圖時留不留這一站、放不下時誰優先（見 `StationTier`） */
        val tier: StationTier = StationTier.regular,
        val priority: Double = 0.0,
    )

    /** `offset`：牌子中心相對車站點的位移（兩站太近時把其中一個挪開）；`rect`：在畫面上的範圍 */
    data class Placement(val size: MetroBadgeSize, val offset: Offset, val rect: Rect)

    class Spot(val id: String, val center: Offset, val content: MetroBadgeContent)

    /**
     * 每個項目該用多大的牌子。`items` 的順序＝優先順序；`avoiding` 上不放有字的牌子。
     * 連小長方形都幾乎被別的牌子蓋住時不放（回傳裡沒有）。
     */
    fun place(items: List<Spot>, size: MetroBadgeSize, avoiding: List<Rect>): Map<String, Placement> {
        val result = LinkedHashMap<String, Placement>()
        val placed = ArrayList<Rect>()
        val crowded = ArrayList<Spot>()
        for (item in items) {
            val r = rectAround(item.center, MetroBadgeRenderer.size(item.content, size))
            val padded = r.insetBy(-1.5f, -1.5f)
            // 出發站排在最前面，一定放有字的牌子
            if (!(item.content.isOrigin && placed.isEmpty()) && (placed.any { it.intersects(padded) } || avoiding.any { it.intersects(r) })) {
                crowded.add(item)
                continue
            }
            placed.add(r)
            result[item.id] = Placement(size, Offset.Zero, r)
        }
        for (item in crowded) {
            val r = rectAround(item.center, MetroBadgeRenderer.size(item.content, MetroBadgeSize.mini))
            val core = r.insetBy(r.width * 0.3f, r.height * 0.3f)
            if (placed.any { it.intersects(core) }) continue
            placed.add(r)
            result[item.id] = Placement(MetroBadgeSize.mini, Offset.Zero, r)
        }
        return result
    }

    /** 同一個地方的兩站（轉乘但分開標示，例如十四張的環狀線與安坑輕軌）：距離在這以內時，牌子可以整個挪到旁邊 */
    const val samePlaceDistance = 220.0

    class FitItem(val center: Offset, val point: GeoPoint, val content: MetroBadgeContent)

    private val directions = listOf(
        Offset(1f, 0f), Offset(-1f, 0f), Offset(0f, 1f), Offset(0f, -1f), Offset(0.71f, 0.71f), Offset(-0.71f, 0.71f), Offset(0.71f, -0.71f), Offset(-0.71f, -0.71f),
    )

    /**
     * 所有站碼能不能同時放得下：放得下時回傳每個牌子要挪多少（大多是 0），只要有一個放不下就回傳 null。
     * 兩站靠得太近時把後面那個挪開一點，但不會離開自己的車站點太遠。
     */
    fun fitAll(items: List<FitItem>, size: MetroBadgeSize): List<Offset>? {
        val sizes = items.map { MetroBadgeRenderer.size(it.content, size) }
        fun rect(i: Int, offset: Offset = Offset.Zero) = rectAround(items[i].center + offset, sizes[i])
        val offsets = MutableList(items.size) { Offset.Zero }
        val placed = ArrayList<Pair<Int, Rect>>(items.size)
        val crowded = ArrayList<Int>()
        for (i in items.indices) {
            val padded = rect(i).insetBy(-1f, -1f)
            if (placed.any { it.second.intersects(padded) }) crowded.add(i) else placed.add(i to rect(i))
        }
        for (i in crowded) {
            val own = rect(i)
            val padded = own.insetBy(-1f, -1f)
            val samePlace = placed.any { it.second.intersects(padded) && items[it.first].point.distance(items[i].point) <= samePlaceDistance }
            val limit = if (samePlace) max(own.width, own.height) * 1.5f else own.width / 2 + 4
            var found: Offset? = null
            var distance = 1f
            while (distance <= limit && found == null) {
                for (d in directions) {
                    val offset = Offset(d.x * distance, d.y * distance)
                    val moved = rect(i, offset).insetBy(-1f, -1f)
                    if (placed.none { it.second.intersects(moved) }) {
                        found = offset
                        break
                    }
                }
                distance += 1
            }
            val offset = found ?: return null
            offsets[i] = offset
            placed.add(i to rect(i, offset))
        }
        return offsets
    }

    /** 畫面外多算一圈：移動地圖時邊緣已經有牌子，大小也不會因為畫面外的站進來而改變 */
    fun area(camera: MapCamera): Rect = camera.bounds.insetBy(-camera.size.width * 0.5f, -camera.size.height * 0.5f)

    /**
     * 捷運頁、大眾運輸地圖：整個路網的站碼都放得下才寫站碼，否則全部是圓點。
     * 用整個路網（不只畫面上的站）判斷，所以只跟縮放程度有關，移動地圖時不會忽然切換。
     * 選了出發站（框裡是時間／票價）時，放得下的站寫時間，其他的站是圓點。
     * 縮小地圖時 `items` 只有留下來的車站（見 `StationTier`），`showsCodes` 是 false：一律是圓點。
     */
    fun allOrDots(camera: MapCamera, items: List<Item>, showsCodes: Boolean, valueSize: MetroBadgeSize = MetroBadgeSize.regular): Map<String, Placement> {
        val result = LinkedHashMap<String, Placement>()
        for (group in items.groupBy { it.system }.values) result += placeAllOrDots(camera, group, showsCodes, valueSize)
        return result
    }

    private fun placeAllOrDots(camera: MapCamera, items: List<Item>, showsCodes: Boolean, valueSize: MetroBadgeSize): Map<String, Placement> {
        val area = area(camera)
        val centers = items.map { camera.project(it.point) }
        // 整個路網都不在畫面附近（例如看臺北時的高雄捷運）就不用算
        if (centers.none { area.contains(it) }) return emptyMap()
        val showsValues = items.any { it.content.value != null }
        val placed = LinkedHashMap<String, Placement>()
        // 站碼一律用小一號的牌子（iOS 版實際顯示的也是），時間／票價用指定的大小
        val size = if (showsValues) valueSize else if (showsCodes) MetroBadgeSize.small else null
        if (size != null) {
            val offsets = fitAll(items.mapIndexed { i, item -> FitItem(centers[i], item.point, item.content) }, size)
            if (offsets != null) items.forEachIndexed { i, item ->
                placed[item.id] = Placement(size, offsets[i], rectAround(centers[i] + offsets[i], MetroBadgeRenderer.size(item.content, size)))
            }
        }
        if (placed.isEmpty()) {
            if (showsValues) {
                val spots = items.mapIndexedNotNull { i, item -> if (item.content.value == null) null else Spot(item.id, centers[i], item.content) }
                for ((id, p) in place(spots, valueSize, emptyList())) if (p.size.showsText) placed[id] = p
            }
            val boxes = placed.values.map { it.rect }
            items.forEachIndexed { i, item ->
                // 圓點大半被時間的框蓋住就不畫
                if (item.id in placed || boxes.any { it.contains(centers[i]) }) return@forEachIndexed
                placed[item.id] = Placement(MetroBadgeSize.dot, Offset.Zero, rectAround(centers[i], MetroBadgeRenderer.size(item.content, MetroBadgeSize.dot)))
            }
        }
        val visible = HashSet<String>()
        items.forEachIndexed { i, item -> if (area.contains(centers[i])) visible.add(item.id) }
        return placed.filterKeys { it in visible }
    }

    /** YouBike、公車路線等地圖：依順序放，放不下的縮成小長方形 */
    fun layout(camera: MapCamera, items: List<Item>, size: MetroBadgeSize, avoiding: List<Rect> = emptyList()): Map<String, Placement> {
        val area = area(camera)
        val visible = items.mapNotNull { item -> camera.project(item.point).takeIf { area.contains(it) }?.let { Spot(item.id, it, item.content) } }
        return place(visible, size, avoiding)
    }

    /** 編號牌的標示 */
    fun markers(placed: Map<String, Placement>, items: List<Item>): List<MapMarker> = items.mapNotNull { item ->
        val p = placed[item.id] ?: return@mapNotNull null
        val label = "${item.name} ${item.content.cells.joinToString("、") { it.code }}" + (item.content.value?.let { " ${it.top}${it.bottom}" } ?: "")
        MapMarker(item.id, item.point, MetroBadgeRenderer.image(item.content, p.size), p.offset, sort = if (item.content.isOrigin) 1f else 0f, label = label)
    }
}
