import SwiftUI
import Observation

@Observable
final class AppSettings {
    private let defaults = AppGroup.defaults

    var themeID: String {
        didSet { defaults.set(themeID, forKey: "settings.theme") }
    }

    /// 首頁、站牌頁的自動更新間隔（秒）；公車路線頁固定每 20 秒（見 `RouteDetailViewModel.refreshInterval`）
    var refreshInterval: Int {
        didSet { defaults.set(refreshInterval, forKey: "settings.refreshInterval") }
    }

    /// 到站提醒預設提前分鐘數（使用者自訂，範圍見 reminderMinuteRange）
    var reminderLeadMinutes: Int {
        didSet { defaults.set(reminderLeadMinutes, forKey: "settings.reminderLead") }
    }

    /// 到站提醒預設是否「N 分鐘內每分鐘持續提醒」
    var reminderContinuous: Bool {
        didSet { defaults.set(reminderContinuous, forKey: "settings.reminderContinuous") }
    }

    /// 是否已設定 TDX 金鑰（存檔後呼叫 reloadTDXStatus 更新）
    private(set) var tdxConfigured: Bool

    /// 臺北捷運 API 帳密的來源（存檔後呼叫 reloadTRTCStatus 更新）
    private(set) var trtcSource: TRTCCredentialsStore.Source

    /// 有沒有臺北捷運 API 帳密（自己填的或內建的）
    var trtcConfigured: Bool { trtcSource != .none }

    var tdxCities: [TDXCity] {
        didSet { TDXCitySettings.save(tdxCities) }
    }

    init() {
        themeID = defaults.string(forKey: "settings.theme") ?? AppTheme.all[0].id
        let interval = defaults.integer(forKey: "settings.refreshInterval")
        refreshInterval = interval > 0 ? interval : 20
        let lead = defaults.integer(forKey: "settings.reminderLead")
        reminderLeadMinutes = lead > 0 ? min(lead, Self.reminderMinuteRange.upperBound) : 3
        reminderContinuous = defaults.bool(forKey: "settings.reminderContinuous")
        tdxConfigured = TDXCredentialsStore.hasCredentials
        trtcSource = TRTCCredentialsStore.source
        tdxCities = TDXCitySettings.load()
    }

    var theme: AppTheme { AppTheme.with(id: themeID) }

    var busSourceDescription: String {
        tdxConfigured ? BusSource.tdx.displayName : "\(BusSource.taipeiOpenData.displayName)（免金鑰，雙北）"
    }

    func reloadTDXStatus() {
        tdxConfigured = TDXCredentialsStore.hasCredentials
    }

    func reloadTRTCStatus() {
        trtcSource = TRTCCredentialsStore.source
    }

    static let refreshOptions = [10, 15, 20, 30, 60]
    /// 到站提醒可設定的分鐘數
    static let reminderMinuteRange = 1...30
}
