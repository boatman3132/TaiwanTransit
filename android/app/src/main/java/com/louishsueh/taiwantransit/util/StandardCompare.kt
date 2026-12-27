package com.louishsueh.taiwantransit.util

import java.text.Collator
import java.util.Locale

/** 像檔案總管一樣排序：數字依大小（9 < 10）、文字依繁體中文習慣。 */
object StandardCompare : Comparator<String> {
    private val collator = ThreadLocal.withInitial { Collator.getInstance(Locale.TAIWAN) }

    override fun compare(a: String, b: String): Int {
        var i = 0
        var j = 0
        while (i < a.length && j < b.length) {
            val aDigit = a[i].isAsciiDigit()
            val bDigit = b[j].isAsciiDigit()
            val ai = a.chunkEnd(i, aDigit)
            val bj = b.chunkEnd(j, bDigit)
            val x = a.substring(i, ai)
            val y = b.substring(j, bj)
            val c = if (aDigit && bDigit) compareNumbers(x, y) else collator.get()!!.compare(x, y)
            if (c != 0) return c
            i = ai
            j = bj
        }
        val rest = (a.length - i).compareTo(b.length - j)
        return if (rest != 0) rest else a.compareTo(b)
    }

    private fun compareNumbers(x: String, y: String): Int {
        val a = x.trimStart('0')
        val b = y.trimStart('0')
        return if (a.length != b.length) a.length.compareTo(b.length) else a.compareTo(b)
    }

    private fun Char.isAsciiDigit() = this in '0'..'9'

    private fun String.chunkEnd(start: Int, digit: Boolean): Int {
        var k = start
        while (k < length && this[k].isAsciiDigit() == digit) k++
        return k
    }
}
