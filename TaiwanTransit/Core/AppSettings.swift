import SwiftUI
import Observation

@Observable
final class AppSettings {
    private let defaults = AppGroup.defaults

    var themeID: String {
        didSet { defaults.set(themeID, forKey: "settings.theme") }
    }

    /// 動態資料自動更新間隔（秒）
    var refreshInterval: Int {
        didSet { defaults.set(refreshInterval, forKey: "settings.refreshInterval") }
    }

    /// 到站提醒預設提前分鐘數
    var reminderLeadMinutes: Int {
        didSet { defaults.set(reminderLeadMinutes, forKey: "settings.reminderLead") }
    }

    /// 是否已設定 TDX 金鑰（存檔後呼叫 reloadTDXStatus 更新）
    private(set) var tdxConfigured: Bool

    var tdxCities: [TDXCity] {
        didSet { TDXCitySettings.save(tdxCities) }
    }

    init() {
        themeID = defaults.string(forKey: "settings.theme") ?? AppTheme.all[0].id
        let interval = defaults.integer(forKey: "settings.refreshInterval")
        refreshInterval = interval > 0 ? interval : 20
        let lead = defaults.integer(forKey: "settings.reminderLead")
        reminderLeadMinutes = lead > 0 ? lead : 3
        tdxConfigured = TDXCredentialsStore.hasCredentials
        tdxCities = TDXCitySettings.load()
    }

    var theme: AppTheme { AppTheme.with(id: themeID) }

    var busSourceDescription: String {
        tdxConfigured ? BusSource.tdx.displayName : "\(BusSource.taipeiOpenData.displayName)（免金鑰，雙北）"
    }

    func reloadTDXStatus() {
        tdxConfigured = TDXCredentialsStore.hasCredentials
    }

    static let refreshOptions = [10, 15, 20, 30, 60]
    static let reminderOptions = [1, 3, 5, 10]
}
