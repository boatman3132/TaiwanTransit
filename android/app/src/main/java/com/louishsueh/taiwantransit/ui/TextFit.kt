package com.louishsueh.taiwantransit.ui

import androidx.compose.ui.text.AnnotatedString
import androidx.compose.ui.text.SpanStyle
import androidx.compose.ui.text.buildAnnotatedString
import androidx.compose.ui.text.style.BaselineShift
import androidx.compose.ui.text.withStyle
import androidx.compose.ui.unit.em

/**
 * 把文字的大小、字距調成和 iOS 的系統字型一樣，每行放得下的字數、換行的位置才會相同：
 * - 中文：同樣字級，Android 的中文字比 iOS 大一點（20 點以上差更多）
 * - 英文、數字：iOS 的小字字距比較鬆、粗體比較寬，逗號、連字號、百分號等標點也比較寬
 * - 中文和英文、數字相鄰時空八分之一個字寬（見 `AutoSpacing`）
 * - 全形括號、引號外側的空白縮小，連續兩個標點時各佔半個字寬
 */
object TextFit {
    /**
     * @param text 調整過的文字；整段都是同一種字時為 null，直接把 `whole` 套在整段
     * @param whole `text` 是 null 時，整段要改的大小（倍率）、字距（字級的倍率）
     */
    class Fitted(val text: AnnotatedString?, val whole: Run)

    /** 一種字的大小（倍率）、字距（字級的倍率）、往上移多少（字高的倍率） */
    data class Run(val scale: Float, val spacing: Float, val shift: Float = 0f) {
        val span get() = SpanStyle(fontSize = scale.em, letterSpacing = spacing.em, baselineShift = if (shift == 0f) null else BaselineShift(shift))
    }

    fun fit(text: String, size: Float, weight: Int, isTabular: Boolean = false, isMonospaced: Boolean = false): Fitted {
        val plain = Run(1f, 0f)
        if (text.isEmpty()) return Fitted(null, plain)
        val ideograph = ideographs(size)
        val letter = if (isMonospaced) plain else Run(1f, letters(size, weight))
        val digits = digits(size, weight)
        // 空白、箭頭的寬度不隨粗細改變
        val space = if (isMonospaced) plain else Run(1f, letters(size, 400) - 0.01f)
        fun run(c: Char): Run = when {
            c in '0'..'9' -> if (isMonospaced) plain else Run(1f, digits + if (isTabular) 0.023f else digitShapes[c - '0'])
            c == ' ' || c == '\u00A0' -> space
            c == '/' -> if (isMonospaced) plain else Run(1f, letter.spacing - 0.13f)
            c == '・' -> ideograph.copy(spacing = ideograph.spacing - 0.035f)
            // 箭頭在 Android 是中文字型的大箭頭，縮小後往上移到字的中間
            c in "→←⇄↔" -> Run(0.76f, (space.spacing - 0.09f + 0.24f) / 0.76f, 0.1f)
            c == '≡' -> Run(0.65f, 0f)
            // 全形標點也是中文字型的字
            AutoSpacing.isIdeograph(c) || c in '\u3000'..'\u303F' || c in '\uFF00'..'\uFFEF' -> ideograph
            c.isSurrogate() || c in '\u2600'..'\u27BF' || c in "\uFE0F\u200D\u20E3" || c == WordWrap.JOINER -> plain
            isMonospaced -> plain
            else -> marks[c]?.let { letter.copy(spacing = letter.spacing + mark(c, it, size, weight)) } ?: letter
        }
        val runs = Array(text.length) { run(text[it]) }
        if (runs.all { it == runs[0] } && text.none { isPunctuation(it) }) return Fitted(null, runs[0])
        val gaps = AutoSpacing.positions(text).toSet()
        val result = buildAnnotatedString {
            var start = 0
            while (start < text.length) {
                gap(
                    if (start in gaps) AutoSpacing.width(text[start - 1], text[start]) else punctuationGap(text, start),
                    breaks = text[start] !in CLOSING && text[start] !in CENTERED,
                )
                var end = start + 1
                while (end < text.length && runs[end] == runs[start] && end !in gaps && punctuationGap(text, end) == 0f) end++
                withStyle(runs[start].span) { append(text, start, end) }
                start = end
            }
            gap(punctuationGap(text, text.length), breaks = false)
        }
        return Fitted(result, plain)
    }

    /** 空一點（或縮回一點）：用一個改過字距的空白；`breaks`：這裡可不可以換行 */
    private fun AnnotatedString.Builder.gap(width: Float, breaks: Boolean) {
        if (width == 0f) return
        withStyle(SpanStyle(fontSize = SPACE_SCALE.em, letterSpacing = (width / SPACE_SCALE - SPACE_WIDTH).em)) { append(if (breaks) ' ' else '\u00A0') }
    }

    /** 空白字元的寬度（字級的倍率）、縮成多大來用 */
    private const val SPACE_WIDTH = 0.248f
    private const val SPACE_SCALE = 0.5f

    private const val OPENING = "（「『《〈【"
    private const val CLOSING = "）」』》〉】"
    private const val CENTERED = "，、。：；！？"
    private fun isPunctuation(c: Char) = c in OPENING || c in CLOSING || c in CENTERED

    /** 第 `i` 個字前面要縮回多少（字級的倍率）：左括號往左靠，右括號、句讀後面少空一點 */
    private fun punctuationGap(text: String, i: Int): Float {
        val next = text.getOrNull(i)
        // 開頭的左括號靠齊左邊
        val previous = text.getOrNull(i - 1) ?: return if (next != null && next in OPENING) -0.48f else 0f
        var width = 0f
        if (previous in CLOSING) width -= if (next == null || isPunctuation(next)) 0.48f else if (previous == '）') 0.3f else 0.25f
        if (previous in CENTERED) width -= if (next == null) 0.24f else if (next in CLOSING) 0.12f else 0f
        if (next != null && next in OPENING) width -= if (isPunctuation(previous)) 0.48f else if (next == '（') 0.28f else 0.23f
        return width
    }

    // MARK: 以下都是實際量出來的：iOS 的平均字寬減掉 Android 的平均字寬（字級的倍率）

    /** 中文：iOS 在 20 點換成另一套比較窄的標題字 */
    fun ideographs(size: Float): Run {
        val scale = if (size < 20) 0.967f else 0.935f
        val advance = when {
            size < 12 -> 0.994f
            size < 13 -> 0.993f
            size < 17 -> 0.992f
            size < 20 -> 0.991f
            size < 22 -> 0.958f
            size < 30 -> 0.952f
            else -> 0.948f
        }
        return Run(scale, advance / scale - 1)
    }

    /** 0～9 各自的寬度差：iOS 的「1」窄很多、「7」窄一點，Android 的數字都一樣寬 */
    private val digitShapes = floatArrayOf(.009f, -.158f, -.017f, .006f, .021f, -.003f, .016f, -.066f, .018f, .016f)

    /** 英文標點各自的寬度差（粗細 400、500、600、700 各一個） */
    private val marks: Map<Char, FloatArray> = mapOf(
        ',' to floatArrayOf(.068f, .050f, .045f, .041f),
        '.' to floatArrayOf(.001f, -.005f, -.005f, -.003f),
        ':' to floatArrayOf(.023f, .011f, .007f, .005f),
        ';' to floatArrayOf(.054f, .034f, .029f, .024f),
        '!' to floatArrayOf(.021f, .021f, .023f, .025f),
        '%' to floatArrayOf(.160f, .188f, .208f, .235f),
        '$' to floatArrayOf(.036f, .036f, .036f, .038f),
        '+' to floatArrayOf(.030f, .050f, .058f, .066f),
        '&' to floatArrayOf(.058f, .042f, .034f, .027f),
        '-' to floatArrayOf(.163f, .096f, .065f, .031f),
        '(' to floatArrayOf(.007f, .012f, .015f, .019f),
        ')' to floatArrayOf(.001f, .009f, .012f, .017f),
        '–' to floatArrayOf(-.106f, -.084f, -.074f, -.063f),
        '×' to floatArrayOf(.066f, .073f, .077f, .082f),
        '©' to floatArrayOf(.077f, .069f, .062f, .054f),
        '=' to floatArrayOf(.050f, .042f, .040f, .038f),
    )
    private val markWeights = floatArrayOf(400f, 500f, 600f, 700f)

    /** 逗號、句點這類細的標點，iOS 換成標題字（20 點以上）時又窄一點 */
    private fun mark(c: Char, gaps: FloatArray, size: Float, weight: Int): Float =
        interpolate(markWeights, gaps, weight.toFloat()) + if (c in ",.:;") interpolate(titleSizes, titleGaps, size) else 0f

    private val titleSizes = floatArrayOf(19.9f, 24f)
    private val titleGaps = floatArrayOf(0f, -.03f)

    private val sizes = floatArrayOf(8f, 9f, 10f, 11f, 12f, 13f, 14f, 15f, 16f, 17f, 19.9f, 20f, 22f, 24f, 28f, 34f, 40f)
    private val digitGaps = floatArrayOf(.069f, .062f, .055f, .049f, .043f, .037f, .033f, .028f, .024f, .018f, .017f, .014f, .017f, .023f, .028f, .026f, .024f)
    private val letterGaps = floatArrayOf(.055f, .048f, .041f, .035f, .030f, .024f, .019f, .014f, .010f, .004f, .001f, -.006f, -.012f, -.014f, -.014f, -.016f, -.018f)
    private val weights = floatArrayOf(100f, 400f, 500f, 600f, 700f, 800f)
    private val digitWeights = floatArrayOf(-.008f, 0f, .010f, .020f, .034f, .048f)
    private val letterWeights = floatArrayOf(-.008f, 0f, .009f, .017f, .028f, .040f)

    private fun digits(size: Float, weight: Int): Float = interpolate(sizes, digitGaps, size) + interpolate(weights, digitWeights, weight.toFloat())

    private fun letters(size: Float, weight: Int): Float = interpolate(sizes, letterGaps, size) + interpolate(weights, letterWeights, weight.toFloat())

    private fun interpolate(xs: FloatArray, ys: FloatArray, x: Float): Float {
        if (x <= xs.first()) return ys.first()
        val i = xs.indexOfFirst { it >= x }
        if (i < 0) return ys.last()
        return ys[i - 1] + (ys[i] - ys[i - 1]) * (x - xs[i - 1]) / (xs[i] - xs[i - 1])
    }
}
