package com.louishsueh.taiwantransit.net

/** 查詢失敗的原因，訊息可以直接顯示給使用者。 */
sealed class TransitError(message: String) : Exception(message) {
    data object NeedsCredentials :
        TransitError("此功能需要 TDX 金鑰。請到「設定 › TDX 金鑰」填入 Client ID 與 Client Secret。") {
        private fun readResolve(): Any = NeedsCredentials
    }

    data object Unauthorized : TransitError("TDX 金鑰無效或已過期，請到設定確認。") {
        private fun readResolve(): Any = Unauthorized
    }

    data object RateLimited : TransitError("查詢太頻繁，TDX 免費額度暫時用完（已自動重試），請稍候幾秒再試。") {
        private fun readResolve(): Any = RateLimited
    }

    data class Http(val code: Int) : TransitError("伺服器回應錯誤（$code），請稍後再試。")

    data object BadResponse : TransitError("伺服器回應格式不正確。") {
        private fun readResolve(): Any = BadResponse
    }

    data class Decoding(val detail: String) : TransitError("資料解析失敗：$detail")

    data object Offline : TransitError("無法連線，請檢查網路連線。") {
        private fun readResolve(): Any = Offline
    }

    data object NotFound : TransitError("查無資料。") {
        private fun readResolve(): Any = NotFound
    }

    /** 資料來源回報的錯誤（訊息直接顯示給使用者） */
    data class Service(val text: String) : TransitError(text)
}

/** 顯示給使用者看的錯誤訊息 */
val Throwable.userMessage: String get() = message?.takeIf { it.isNotBlank() } ?: "發生未知錯誤，請稍後再試。"
