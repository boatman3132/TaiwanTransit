package com.louishsueh.taiwantransit.persistence

/** TDX 金鑰。注意：TDX 金鑰屬於免費開放資料的存取憑證，這裡存在 App 的設定中以便小工具使用。 */
data class TDXCredentials(val clientID: String, val clientSecret: String) {
    val isComplete: Boolean get() = clientID.isNotBlank() && clientSecret.isNotBlank()

    /** 金鑰不能出現在記錄檔裡 */
    override fun toString(): String = "TDXCredentials(…)"
}

object TDXCredentialsStore {
    private const val idKey = "tdx.clientID"
    private const val secretKey = "tdx.clientSecret"

    fun load(): TDXCredentials? {
        val d = AppGroup.defaults
        val id = d.string(idKey) ?: return null
        val secret = d.string(secretKey) ?: return null
        return TDXCredentials(id.trim(), secret.trim()).takeIf { it.isComplete }
    }

    fun save(credentials: TDXCredentials?) {
        val d = AppGroup.defaults
        if (credentials != null && credentials.isComplete) {
            d.set(idKey, credentials.clientID.trim())
            d.set(secretKey, credentials.clientSecret.trim())
        } else {
            d.remove(idKey)
            d.remove(secretKey)
        }
    }

    val hasCredentials: Boolean get() = load() != null
}
