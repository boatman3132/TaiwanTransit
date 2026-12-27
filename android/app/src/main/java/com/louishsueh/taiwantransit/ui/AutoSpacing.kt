package com.louishsueh.taiwantransit.ui

/**
 * 中文和英文、數字、括號相鄰時，中間空八分之一個字寬，例如「7分鐘後」「265夜」。
 * iOS 的文字系統會自動加，Android 沒有，所以自己加。
 */
object AutoSpacing {
    /** 空隙寬度（字級的倍率） */
    const val GAP = 0.125f

    /** 漢字、假名（含「・」） */
    fun isIdeograph(c: Char): Boolean =
        c in '\u4E00'..'\u9FFF' || c in '\u3040'..'\u30FF' || c in '\u3400'..'\u4DBF' || c in '\uF900'..'\uFAFF' || c == '\u3005' || c == '\u3007'

    private fun isWestern(c: Char): Boolean =
        c in '0'..'9' || c in 'A'..'Z' || c in 'a'..'z' || c in "/%+~@|·→←↑↓" || (c in '\u00C0'..'\u024F')

    /** `a`、`b` 之間的空隙寬度（字級的倍率）：數字和「月」「日」靠得比較近，例如「12月26日」 */
    fun width(a: Char, b: Char): Float =
        if ((a in "月日" && b in '0'..'9') || (b in "月日" && a in '0'..'9')) 0.04f else GAP

    /** 要加空隙的地方（在第幾個字元之前） */
    fun positions(text: String): List<Int> {
        var found: MutableList<Int>? = null
        for (i in 1 until text.length) {
            val a = text[i - 1]
            val b = text[i]
            // 括號只在外側空：「臺北車站 (忠孝)」
            if (isIdeograph(a) && (isWestern(b) || b == '(') || (isWestern(a) || a == ')') && isIdeograph(b)) found = (found ?: mutableListOf()).apply { add(i) }
        }
        return found ?: emptyList()
    }
}
