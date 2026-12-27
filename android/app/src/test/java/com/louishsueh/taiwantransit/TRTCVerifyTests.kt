package com.louishsueh.taiwantransit

import com.louishsueh.taiwantransit.net.TransitError
import com.louishsueh.taiwantransit.provider.metro.TRTCClient
import com.louishsueh.taiwantransit.provider.metro.TRTCCredentials
import kotlinx.coroutines.runBlocking
import okhttp3.Interceptor
import okhttp3.OkHttpClient
import okhttp3.Protocol
import okhttp3.Response
import okhttp3.ResponseBody.Companion.toResponseBody
import okio.Buffer
import org.junit.Assert.assertTrue
import org.junit.Assert.fail
import org.junit.Test

/** 設定頁的「儲存並測試連線」：用畫面上填的帳密查，帳密錯誤要丟出錯誤 */
class TRTCVerifyTests {
    private var sent = ""

    private fun client(body: String) = TRTCClient(
        http = OkHttpClient.Builder().addInterceptor(Interceptor { chain ->
            sent = Buffer().also { chain.request().body!!.writeTo(it) }.readUtf8()
            Response.Builder().request(chain.request()).protocol(Protocol.HTTP_1_1).code(200).message("OK").body(body.toResponseBody()).build()
        }).build(),
        loadCredentials = { null },
    )

    @Test
    fun sendsTypedCredentials() = runBlocking {
        client("[]<?xml version=\"1.0\"?>").verify(TRTCCredentials(" someone ", "secret"))
        assertTrue("<userName>someone</userName>" in sent && "<passWord>secret</passWord>" in sent)
    }

    @Test
    fun wrongPasswordThrows() = runBlocking {
        try {
            client("\"您的帳號或密碼錯誤!\"<?xml version=\"1.0\"?>").verify(TRTCCredentials("a", "b"))
            fail()
        } catch (e: TransitError.Service) {
        }
    }
}
