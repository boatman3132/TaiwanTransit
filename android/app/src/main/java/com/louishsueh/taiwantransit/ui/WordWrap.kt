package com.louishsueh.taiwantransit.ui

import android.icu.text.BreakIterator
import android.icu.util.ULocale

/**
 * 折行時盡量不把一個詞拆到兩行（「高鐵」不會變成「高／鐵」），最後一行也不會只剩一個詞。
 * iOS 的中文段落就是這樣換行；Android 是每個字之間都可以換，所以在不要換行的地方放零寬字元。
 */
object WordWrap {
    /** 不可換行的零寬字元 */
    const val JOINER = '\uFEFF'

    /** 最後一個詞（含標點）在這個長度以內時，和前一個詞留在同一行 */
    private const val SHORT_ENDING = 4

    private val words by lazy { BreakIterator.getWordInstance(ULocale.TRADITIONAL_CHINESE) }

    /** 先載入中文詞典（第一次要幾十毫秒），之後在畫面上用才不會卡 */
    fun prepare() {
        keepWords("臺北車站")
    }

    /** 段落：每個詞都不拆開，最後一行不會只剩一個詞 */
    fun keepWords(text: String): String = join(text, everyWord = true)

    /** 表單的說明文字：只管最後一行不會只剩一個詞 */
    fun keepEnding(text: String): String = join(text, everyWord = false)

    private fun join(text: String, everyWord: Boolean): String = synchronized(this) {
        fun isInsideText(i: Int) = AutoSpacing.isIdeograph(text[i]) && AutoSpacing.isIdeograph(text[i - 1])
        words.setText(text)
        val starts = generateSequence(words.first()) { words.next().takeIf { it != BreakIterator.DONE } }.toSet()
        // 最後一個詞、前一個詞的開頭
        val last = (text.length - 1 downTo maxOf(1, text.length - SHORT_ENDING)).firstOrNull { it in starts && isInsideText(it) }
            ?.takeIf { i -> (i until text.length).all { AutoSpacing.isIdeograph(text[it]) || text[it] in "。，；：！？）」" } }
        val previous = last?.let { starts.filter { start -> start < it }.max() }
        buildString(text.length * 2) {
            text.forEachIndexed { i, c ->
                val isJoined = everyWord && i !in starts || previous != null && i > previous
                if (i > 0 && isJoined && isInsideText(i)) append(JOINER)
                append(c)
            }
        }
    }
}
