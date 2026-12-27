package com.louishsueh.taiwantransit.util

import java.io.File
import java.time.Instant

/** 先寫到暫存檔再改名：寫到一半中斷時，原本的檔案不會壞掉 */
fun File.writeAtomically(bytes: ByteArray) {
    parentFile?.mkdirs()
    val temporary = File(parentFile, "$name.${System.nanoTime()}.tmp")
    try {
        temporary.writeBytes(bytes)
        if (!temporary.renameTo(this)) {
            delete()
            check(temporary.renameTo(this)) { "無法寫入 $name" }
        }
    } finally {
        temporary.delete()
    }
}

/** 最後修改時間；檔案不存在時回 null */
val File.modifiedAt: Instant? get() = lastModified().takeIf { it > 0 }?.let { Instant.ofEpochMilli(it) }

/** 資料夾裡檔案的總大小（bytes） */
fun File.directoryBytes(): Long = listFiles()?.sumOf { it.length() } ?: 0
