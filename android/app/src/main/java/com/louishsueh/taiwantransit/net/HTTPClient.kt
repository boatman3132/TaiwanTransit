package com.louishsueh.taiwantransit.net

import com.louishsueh.taiwantransit.util.Gunzip
import com.louishsueh.taiwantransit.util.TransitJson
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.suspendCancellableCoroutine
import kotlinx.serialization.DeserializationStrategy
import kotlinx.serialization.MissingFieldException
import kotlinx.serialization.SerializationException
import kotlinx.serialization.json.decodeFromStream
import kotlinx.serialization.serializer
import okhttp3.Call
import okhttp3.Callback
import okhttp3.Dispatcher
import okhttp3.Headers
import okhttp3.HttpUrl.Companion.toHttpUrlOrNull
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.Response
import java.io.IOException
import java.util.concurrent.TimeUnit
import kotlin.coroutines.resume
import kotlin.coroutines.resumeWithException

/** 伺服器回應（已讀完內容）。 */
class HTTPResponse(val code: Int, val headers: Headers, val body: ByteArray)

object HTTPClient {
    const val userAgent = "TaiwanTransit-Android/1.0"

    val client: OkHttpClient by lazy {
        OkHttpClient.Builder()
            .connectTimeout(25, TimeUnit.SECONDS)
            .readTimeout(25, TimeUnit.SECONDS)
            .writeTimeout(25, TimeUnit.SECONDS)
            .callTimeout(60, TimeUnit.SECONDS)
            .dispatcher(Dispatcher().apply { maxRequestsPerHost = 6 })
            .addInterceptor { chain ->
                val request = chain.request()
                chain.proceed(
                    if (request.header("User-Agent") != null) request
                    else request.newBuilder().header("User-Agent", userAgent).build(),
                )
            }
            .build()
    }

    suspend fun data(request: Request): ByteArray {
        val response = response(request)
        validate(response.code)
        return response.body
    }

    /** 依 HTTP 狀態碼轉成 TransitError（2xx 不丟錯）。 */
    fun validate(code: Int) {
        when (code) {
            in 200 until 300 -> return
            401, 403 -> throw TransitError.Unauthorized
            404 -> throw TransitError.NotFound
            429 -> throw TransitError.RateLimited
            else -> throw TransitError.Http(code)
        }
    }

    /** 送出請求，回傳資料與回應標頭（不檢查狀態碼，呼叫端可讀 Retry-After 等標頭）。 */
    suspend fun response(request: Request, client: OkHttpClient = this.client): HTTPResponse =
        suspendCancellableCoroutine { continuation ->
            val call = client.newCall(request)
            continuation.invokeOnCancellation { call.cancel() }
            call.enqueue(object : Callback {
                override fun onFailure(call: Call, e: IOException) {
                    if (!continuation.isActive) return
                    continuation.resumeWithException(if (call.isCanceled() && e.message == "Canceled") CancellationException("已取消") else TransitError.Offline)
                }

                override fun onResponse(call: Call, response: Response) {
                    val result = try {
                        response.use { HTTPResponse(it.code, it.headers, it.body?.bytes() ?: ByteArray(0)) }
                    } catch (_: IOException) {
                        if (continuation.isActive) continuation.resumeWithException(TransitError.Offline)
                        return
                    }
                    if (continuation.isActive) continuation.resume(result)
                }
            })
        }

    suspend fun get(url: String, headers: Map<String, String> = emptyMap()): ByteArray {
        val httpUrl = url.toHttpUrlOrNull() ?: throw TransitError.BadResponse
        val builder = Request.Builder().url(httpUrl)
        for ((k, v) in headers) builder.header(k, v)
        return data(builder.build())
    }

    inline fun <reified T> decode(data: ByteArray): T = decode(serializer<T>(), data)

    /** 解析 JSON（gzip 會邊解壓邊讀，不必整份展開）；失敗時轉成看得懂的訊息 */
    fun <T> decode(strategy: DeserializationStrategy<T>, data: ByteArray): T =
        try {
            Gunzip.stream(data).buffered().use { TransitJson.decodeFromStream(strategy, it) }
        } catch (e: MissingFieldException) {
            throw TransitError.Decoding("缺少欄位 ${e.missingFields.joinToString("、")}")
        } catch (e: SerializationException) {
            throw TransitError.Decoding(e.message?.lineSequence()?.firstOrNull()?.take(120) ?: "格式不符")
        } catch (e: IllegalArgumentException) {
            throw TransitError.Decoding(e.message?.lineSequence()?.firstOrNull()?.take(120) ?: "格式不符")
        } catch (_: IOException) {
            throw TransitError.Decoding("檔案不完整")
        }
}
