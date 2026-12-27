package com.louishsueh.taiwantransit.util

import java.io.ByteArrayInputStream
import java.io.InputStream
import java.util.zip.GZIPInputStream

/** 解壓 gzip 檔（臺北市公車開放資料提供 .gz 檔）。 */
object Gunzip {
    fun isGzip(data: ByteArray): Boolean =
        data.size > 18 && data[0] == 0x1f.toByte() && data[1] == 0x8b.toByte()

    /** 若不是 gzip 格式則原樣回傳。 */
    fun decompress(data: ByteArray): ByteArray = if (isGzip(data)) stream(data).use { it.readBytes() } else data

    /** 邊解壓邊讀（大檔案不必整份展開在記憶體裡） */
    fun stream(data: ByteArray): InputStream =
        if (isGzip(data)) GZIPInputStream(ByteArrayInputStream(data), 64 * 1024) else ByteArrayInputStream(data)
}
