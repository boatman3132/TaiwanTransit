package com.louishsueh.taiwantransit.persistence

import com.louishsueh.taiwantransit.net.HTTPClient
import com.louishsueh.taiwantransit.util.attempt
import java.io.File
import java.io.InputStream

/** App 內建的資料檔（路網、時刻表…）。手機上讀 assets；單元測試直接讀專案裡的原始檔。 */
object AppResources {
    @Volatile
    var opener: (String) -> InputStream? = { name ->
        listOf("transit.resources", "transit.shared").firstNotNullOfOrNull { property ->
            System.getProperty(property)?.let { File(it, name) }?.takeIf { it.exists() }?.inputStream()
        }
    }

    fun open(name: String): InputStream? = attempt { opener(name) }

    fun bytes(name: String): ByteArray? = attempt { open(name)?.use { it.readBytes() } }

    /** 讀取並解析內建的 JSON；檔案不存在或格式不符時回 null */
    inline fun <reified T> json(name: String): T? {
        val data = bytes(name) ?: return null
        return attempt { HTTPClient.decode<T>(data) }
    }
}
