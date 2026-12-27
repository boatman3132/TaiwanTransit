package com.louishsueh.taiwantransit

import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import com.louishsueh.taiwantransit.net.HTTPClient
import com.louishsueh.taiwantransit.ui.map.MapSetup
import okhttp3.Headers
import okhttp3.OkHttpClient
import okhttp3.Protocol
import okhttp3.Response
import okhttp3.ResponseBody.Companion.toResponseBody
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.maplibre.android.http.HttpResponder
import org.maplibre.android.module.http.HttpRequestImpl
import org.maplibre.android.module.http.HttpRequestUtil
import java.util.concurrent.CompletableFuture
import java.util.concurrent.TimeUnit

/** 地圖元件的連線設定 */
@RunWith(AndroidJUnit4::class)
class MapSetupTests {
    /** 向地圖服務要圖磚時用通用的名稱，不帶套件名稱（MapLibre 預設會帶） */
    @Test fun testRequestsDoNotNameThePackage() {
        val instrumentation = InstrumentationRegistry.getInstrumentation()
        val context = instrumentation.targetContext
        instrumentation.runOnMainSync { MapSetup.prepare(context) }
        val field = HttpRequestImpl::class.java.getDeclaredField("client").apply { isAccessible = true }
        val client = field.get(null) as OkHttpClient
        val sent = CompletableFuture<Headers>()
        // 接在設定好的連線後面：記下送出的標頭，不真的連線
        HttpRequestUtil.setOkHttpClient(
            client.newBuilder().addInterceptor { chain ->
                sent.complete(chain.request().headers)
                Response.Builder().request(chain.request()).protocol(Protocol.HTTP_1_1).code(404).message("").body("".toResponseBody()).build()
            }.build(),
        )
        try {
            HttpRequestImpl().executeRequest(IgnoredResponse, 0, "https://example.com/", "", "", "", false)
            val headers = sent.get(10, TimeUnit.SECONDS)
            assertEquals(HTTPClient.userAgent, headers["User-Agent"])
            assertTrue(headers.none { it.second.contains(context.packageName) })
        } finally {
            HttpRequestUtil.setOkHttpClient(client)
        }
    }

    private object IgnoredResponse : HttpResponder {
        override fun onResponse(
            responseCode: Int, etag: String?, lastModified: String?, cacheControl: String?, expires: String?,
            retryAfter: String?, xRateLimitReset: String?, body: ByteArray?,
        ) = Unit

        override fun handleFailure(type: Int, errorMessage: String?) = Unit
    }
}
