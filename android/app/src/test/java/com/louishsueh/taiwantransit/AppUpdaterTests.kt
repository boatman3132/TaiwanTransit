package com.louishsueh.taiwantransit

import com.louishsueh.taiwantransit.core.AppReleases
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

class AppUpdaterTests {
    private fun release(tag: String, extra: String = "", host: String = "https://github.com/${AppReleases.repository}") = """
        {"tag_name":"$tag"$extra,"body":"說明","assets":[{"name":"a.apk","size":5,"digest":"sha256:ab",
        "browser_download_url":"$host/releases/download/$tag/a.apk"}]}
    """
    private fun list(vararg releases: String) = "[${releases.joinToString()}]".toByteArray()

    @Test
    fun picksNewestAndroidRelease() {
        val found = AppReleases.newer(list(release("android-v1.9.0"), release("ios-v3.0.0"), release("android-v1.10.0")), "1.0.0")!!
        assertEquals("1.10.0", found.version)
        assertEquals("ab", found.sha256)
    }

    @Test
    fun ignoresSameOlderDraftPrereleaseAndForeignDownloads() {
        val json = list(
            release("android-v1.0.0"), release("android-v0.9"), release("android-v2.0.0", ""","draft":true"""),
            release("android-v2.0.1", ""","prerelease":true"""), release("android-v2.0.2", host = "https://example.com"),
        )
        assertNull(AppReleases.newer(json, "1.0.0"))
    }

    @Test
    fun comparesNumbersAndSummarizesNotes() {
        assertEquals(0, AppReleases.compare("1.2", "1.2.0"))
        assertEquals("安裝\n1. 下載 a.apk", AppReleases.summary("## 安裝\n\n1. 下載 `a.apk`。".dropLast(1)))
    }
}
