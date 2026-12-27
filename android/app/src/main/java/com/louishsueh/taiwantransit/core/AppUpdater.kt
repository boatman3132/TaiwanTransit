package com.louishsueh.taiwantransit.core

import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.net.Uri
import android.provider.Settings
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.core.content.FileProvider
import com.louishsueh.taiwantransit.BuildConfig
import com.louishsueh.taiwantransit.net.HTTPClient
import com.louishsueh.taiwantransit.net.TransitError
import java.io.File
import java.io.IOException
import java.security.MessageDigest
import java.util.concurrent.TimeUnit
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.MainScope
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import kotlinx.serialization.SerialName
import kotlinx.serialization.Serializable
import okhttp3.Request

/** GitHub 上比目前新的 Android 版本 */
data class AppRelease(val version: String, val notes: String, val url: String, val size: Long, val sha256: String?)

/** 解讀 GitHub 的 Release 清單。版本以 `android-v1.2.3` 標籤表示，其他標籤（例如 iOS 的）不看 */
object AppReleases {
    const val repository = "boatman3132/TaiwanTransit"
    private const val TAG_PREFIX = "android-v"

    @Serializable
    private data class Release(
        @SerialName("tag_name") val tag: String, val body: String? = null, val draft: Boolean = false, val prerelease: Boolean = false,
        val assets: List<Asset> = emptyList(),
    )

    @Serializable
    private data class Asset(val name: String, val size: Long = 0, val digest: String? = null, @SerialName("browser_download_url") val url: String)

    /** 比 `current` 新的版本裡最新的一個；沒有就是 null */
    fun newer(json: ByteArray, current: String): AppRelease? = HTTPClient.decode<List<Release>>(json)
        .filter { !it.draft && !it.prerelease && it.tag.startsWith(TAG_PREFIX) }
        .mapNotNull { release ->
            // 只下載這個專案自己的 Release 附件
            val asset = release.assets.firstOrNull { it.name.endsWith(".apk") && it.url.startsWith("https://github.com/$repository/releases/download/") }
                ?: return@mapNotNull null
            AppRelease(release.tag.removePrefix(TAG_PREFIX), release.body.orEmpty(), asset.url, asset.size, asset.digest?.removePrefix("sha256:"))
        }
        .filter { compare(it.version, current) > 0 }
        .maxWithOrNull { a, b -> compare(a.version, b.version) }

    /** 版本號逐段比數字：1.10 比 1.9 新 */
    fun compare(a: String, b: String): Int {
        val x = a.split('.').map { it.toIntOrNull() ?: 0 }
        val y = b.split('.').map { it.toIntOrNull() ?: 0 }
        for (i in 0 until maxOf(x.size, y.size)) {
            val order = x.getOrElse(i) { 0 }.compareTo(y.getOrElse(i) { 0 })
            if (order != 0) return order
        }
        return 0
    }

    /** 更新說明（Markdown）取前幾行當對話框的文字 */
    fun summary(notes: String): String {
        val lines = notes.lines().map { it.replace(Regex("^#+\\s*|\\*\\*|`|[<>]"), "").trim() }.filter { it.isNotEmpty() }
        val text = lines.take(8).joinToString("\n")
        return if (lines.size > 8 || text.length > 300) text.take(300).trimEnd() + "…" else text
    }
}

/**
 * 設定頁的「檢查更新」：從 GitHub 查最新版本、下載安裝檔、交給系統安裝。
 * 只在使用者按下時連線；Android 不讓 App 自己安裝，最後一步一定由使用者在系統畫面確認。
 */
object AppUpdater {
    sealed interface State {
        data object Idle : State
        data object Checking : State
        data object UpToDate : State
        data class Available(val release: AppRelease) : State
        data class Downloading(val release: AppRelease, val percent: Int) : State
        data class Downloaded(val release: AppRelease, val file: File) : State
        data class Failed(val message: String) : State
    }

    var state by mutableStateOf<State>(State.Idle)
        private set

    /** 剛查到新版本，要問使用者要不要更新 */
    var asks by mutableStateOf(false)

    /** 正在請使用者允許「安裝未知的應用程式」 */
    var needsPermission by mutableStateOf(false)
        private set

    // 下載中離開設定頁也繼續
    private val scope = MainScope()

    fun check() {
        if (state == State.Checking || state is State.Downloading) return
        state = State.Checking
        scope.launch {
            state = attempt {
                val request = Request.Builder()
                    .url("https://api.github.com/repos/${AppReleases.repository}/releases?per_page=30")
                    .header("Accept", "application/vnd.github+json")
                    .build()
                val response = HTTPClient.response(request)
                // 沒有登入的查詢有次數上限
                if (response.code == 403 || response.code == 429) return@attempt State.Failed("GitHub 查詢次數暫時用完，請稍後再試")
                HTTPClient.validate(response.code)
                val release = AppReleases.newer(response.body, BuildConfig.VERSION_NAME)
                if (release == null) State.UpToDate else State.Available(release).also { asks = true }
            }
        }
    }

    fun download(context: Context, release: AppRelease) {
        if (state is State.Downloading) return
        val app = context.applicationContext
        state = State.Downloading(release, 0)
        scope.launch {
            state = attempt { State.Downloaded(release, fetch(app, release)) }
            (state as? State.Downloaded)?.let { install(context, it.file) }
        }
    }

    /** 開啟系統的安裝畫面；還沒允許本 App 安裝時，先帶使用者去開啟，回來再按一次 */
    fun install(context: Context, file: File) {
        val app = context.applicationContext
        needsPermission = !app.packageManager.canRequestPackageInstalls()
        val intent = if (needsPermission) {
            Intent(Settings.ACTION_MANAGE_UNKNOWN_APP_SOURCES, Uri.parse("package:${app.packageName}"))
        } else {
            val uri = FileProvider.getUriForFile(app, "${app.packageName}.updates", file)
            Intent(Intent.ACTION_VIEW).setDataAndType(uri, "application/vnd.android.package-archive").addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
        }
        runCatching { app.startActivity(intent.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)) }
            .onFailure { state = State.Failed("無法開啟系統的安裝畫面") }
    }

    private suspend fun attempt(block: suspend () -> State): State = try {
        block()
    } catch (e: CancellationException) {
        throw e
    } catch (e: UpdateError) {
        State.Failed(e.message.orEmpty())
    } catch (e: TransitError) {
        State.Failed("連不上 GitHub，請確認網路後再試")
    } catch (e: IOException) {
        State.Failed("下載失敗，請確認網路與手機的儲存空間")
    }

    private class UpdateError(message: String) : Exception(message)

    private suspend fun fetch(context: Context, release: AppRelease): File = withContext(Dispatchers.IO) {
        val folder = File(context.cacheDir, "updates")
        folder.deleteRecursively()
        folder.mkdirs()
        val file = File(folder, "TaiwanTransit-${release.version}.apk")
        // 安裝檔約 40 MB，慢速網路會超過一般請求的時限
        val client = HTTPClient.client.newBuilder().callTimeout(0, TimeUnit.SECONDS).build()
        val digest = MessageDigest.getInstance("SHA-256")
        client.newCall(Request.Builder().url(release.url).build()).execute().use { response ->
            if (!response.isSuccessful) throw UpdateError("下載失敗（HTTP ${response.code}）")
            val body = response.body ?: throw UpdateError("下載失敗")
            val total = release.size.takeIf { it > 0 } ?: body.contentLength()
            body.byteStream().use { input ->
                file.outputStream().use { output ->
                    val buffer = ByteArray(64 * 1024)
                    var received = 0L
                    var percent = 0
                    while (true) {
                        ensureActive()
                        val count = input.read(buffer)
                        if (count < 0) break
                        output.write(buffer, 0, count)
                        digest.update(buffer, 0, count)
                        received += count
                        val now = if (total > 0) (received * 100 / total).toInt().coerceAtMost(100) else 0
                        if (now != percent) {
                            percent = now
                            state = State.Downloading(release, now)
                        }
                    }
                }
            }
        }
        val actual = digest.digest().joinToString("") { "%02x".format(it) }
        if (release.sha256 != null && !actual.equals(release.sha256, ignoreCase = true)) throw UpdateError("下載的檔案不完整，請重新下載")
        verify(context, file)
        file
    }

    /** 安裝前先確認是同一個 App、同一把簽章金鑰；不同時系統只會說「未安裝應用程式」，看不出原因 */
    @Suppress("DEPRECATION")
    private fun verify(context: Context, file: File) {
        val packages = context.packageManager
        val update = packages.getPackageArchiveInfo(file.path, PackageManager.GET_SIGNATURES)
        if (update == null || update.packageName != context.packageName) throw UpdateError("下載的檔案不是搭車通的安裝檔")
        val installed = packages.getPackageInfo(context.packageName, PackageManager.GET_SIGNATURES).signatures?.toSet().orEmpty()
        val downloaded = update.signatures?.toSet().orEmpty()
        if (downloaded.isNotEmpty() && downloaded != installed) {
            throw UpdateError("新版本的簽章和手機上的不同，要先移除目前的 App 再到 GitHub 下載安裝（收藏與金鑰會一起刪除）")
        }
    }
}
