import Foundation

/// App 與小工具共用的設定儲存區。
enum AppGroup {
    static let identifier = "group.com.louishsueh.TaiwanTransit"

    /// UI 自動化測試（啟動參數 -uiTesting YES）：收藏、設定、TDX 金鑰改存到獨立的測試儲存區，
    /// 測試清空資料時不會動到使用者自己的收藏與金鑰。
    static let isUITesting = UserDefaults.standard.bool(forKey: "uiTesting")
    static let uiTestSuite = "com.louishsueh.TaiwanTransit.uitest"
    static let uiTestAppSuite = "com.louishsueh.TaiwanTransit.uitest.app"

    /// App 與小工具共用的設定（收藏、主題、TDX 金鑰）
    static var defaults: UserDefaults {
        if isUITesting { return UserDefaults(suiteName: uiTestSuite) ?? .standard }
        return UserDefaults(suiteName: identifier) ?? .standard
    }

    /// 只有 App 用的設定（最近搜尋、常用臺鐵路線、捷運系統等）
    static var appDefaults: UserDefaults {
        if isUITesting { return UserDefaults(suiteName: uiTestAppSuite) ?? .standard }
        return .standard
    }

    /// 清空測試儲存區（只在 UI 測試模式下有作用）
    static func resetUITestStorage() {
        guard isUITesting else { return }
        for suite in [uiTestSuite, uiTestAppSuite] {
            UserDefaults(suiteName: suite)?.removePersistentDomain(forName: suite)
        }
    }

    static var cacheDirectory: URL {
        let base = FileManager.default.containerURL(forSecurityApplicationGroupIdentifier: identifier)?
            .appendingPathComponent("Library/Caches", isDirectory: true)
            ?? FileManager.default.urls(for: .cachesDirectory, in: .userDomainMask)[0]
        try? FileManager.default.createDirectory(at: base, withIntermediateDirectories: true)
        return base
    }
}

/// TDX 金鑰。注意：TDX 金鑰屬於免費開放資料的存取憑證，這裡存在 App Group 設定中以便小工具使用。
struct TDXCredentials: Codable, Hashable, Sendable {
    var clientID: String
    var clientSecret: String

    var isComplete: Bool { !clientID.trimmed.isEmpty && !clientSecret.trimmed.isEmpty }
}

enum TDXCredentialsStore {
    private static let idKey = "tdx.clientID"
    private static let secretKey = "tdx.clientSecret"

    static func load() -> TDXCredentials? {
        let d = AppGroup.defaults
        guard let id = d.string(forKey: idKey), let secret = d.string(forKey: secretKey) else { return nil }
        let c = TDXCredentials(clientID: id.trimmed, clientSecret: secret.trimmed)
        return c.isComplete ? c : nil
    }

    static func save(_ credentials: TDXCredentials?) {
        let d = AppGroup.defaults
        if let c = credentials, c.isComplete {
            d.set(c.clientID.trimmed, forKey: idKey)
            d.set(c.clientSecret.trimmed, forKey: secretKey)
        } else {
            d.removeObject(forKey: idKey)
            d.removeObject(forKey: secretKey)
        }
    }

    static var hasCredentials: Bool { load() != nil }
}
