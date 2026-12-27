import SwiftUI
import UserNotifications

struct SettingsView: View {
    @Environment(AppSettings.self) private var settings
    @Environment(\.theme) private var theme
    @State private var storedBytes: Int?

    private var sourceFooter: String {
        let tdx = settings.tdxConfigured
            ? "已啟用 TDX：公車可查全台，臺鐵、高鐵、捷運票價與進站動態使用即時資料。"
            : "未設定 TDX 金鑰時：雙北公車使用臺北市開放資料，YouBike 使用雙北、桃園、臺中、高雄的市政府開放資料（皆免金鑰），臺鐵、高鐵以示範資料呈現。"
        return settings.trtcConfigured ? tdx : tdx + "臺北捷運精確到秒的進站倒數、列車即時位置與車廂擁擠度，需要臺北捷運金鑰。"
    }

    var body: some View {
        @Bindable var settings = settings
        Form {
            Section {
                HStack(spacing: 14) {
                    Image(systemName: "bus.fill")
                        .font(.system(size: 26))
                        .foregroundStyle(.white)
                        .frame(width: 54, height: 54)
                        .background(RoundedRectangle(cornerRadius: 13).fill(theme.gradient))
                    VStack(alignment: .leading, spacing: 3) {
                        Text("搭車通").font(.title3.bold())
                        Text("公車・捷運・臺鐵・高鐵・YouBike").font(.caption).foregroundStyle(.secondary)
                    }
                }
                .padding(.vertical, 4)
            }

            Section {
                LabeledContent("公車資料", value: settings.busSourceDescription)
                NavigationLink(value: Destination.tdxSettings) {
                    LabeledContent("TDX 金鑰") {
                        Text(settings.tdxConfigured ? "已設定" : "未設定")
                            .foregroundStyle(settings.tdxConfigured ? theme.accent : .secondary)
                    }
                }
                .accessibilityIdentifier("settings.tdx")
                if settings.tdxConfigured {
                    NavigationLink(value: Destination.tdxCities) {
                        LabeledContent("公車查詢縣市", value: "\(settings.tdxCities.count) 個")
                    }
                }
                NavigationLink(value: Destination.trtcSettings) {
                    LabeledContent("臺北捷運金鑰") {
                        Text(settings.trtcSource == .user ? "已設定" : settings.trtcConfigured ? "使用內建" : "未設定")
                            .foregroundStyle(settings.trtcConfigured ? theme.accent : .secondary)
                    }
                }
                .accessibilityIdentifier("settings.trtc")
            } header: {
                Text("資料來源")
            } footer: {
                Text(sourceFooter)
            }

            if settings.tdxConfigured {
                Section {
                    LabeledContent("已存在手機的 TDX 資料") {
                        Text(storedBytes.map { ByteCountFormatter.string(fromByteCount: Int64($0), countStyle: .file) } ?? "計算中")
                    }
                    Button("清除本機資料", role: .destructive) {
                        Task {
                            await TDXClient.shared.clearCache()
                            await TDXRouteIndex.shared.removeAll()
                            await TDXStopSequenceStore.shared.removeAll()
                            await loadStoredBytes()
                        }
                    }
                } header: {
                    Text("本機資料")
                } footer: {
                    Text("公車路線清單、路線站序與線型、車站、票價與時刻表會存在手機裡，用到時直接讀取，不必再呼叫 TDX。App 啟動後也會在背景預先下載收藏路線，以及常用臺鐵／高鐵路線今天的時刻表。到站時間、列車位置等即時資料無法事先下載。")
                }
                .task { await loadStoredBytes() }
            }

            Section("外觀") {
                NavigationLink(value: Destination.themePicker) {
                    HStack {
                        Text("主題顏色")
                        Spacer()
                        RoundedRectangle(cornerRadius: 5).fill(theme.gradient).frame(width: 22, height: 22)
                        Text(theme.name).foregroundStyle(.secondary)
                    }
                }
            }

            Section("動態資訊") {
                Picker("自動更新間隔（首頁、站牌）", selection: $settings.refreshInterval) {
                    ForEach(AppSettings.refreshOptions, id: \.self) { Text("\($0) 秒").tag($0) }
                }
                Stepper(value: $settings.reminderLeadMinutes, in: AppSettings.reminderMinuteRange) {
                    LabeledContent("到站提醒", value: "到站前 \(settings.reminderLeadMinutes) 分鐘")
                }
                Toggle("\(settings.reminderLeadMinutes) 分鐘內每分鐘持續提醒", isOn: $settings.reminderContinuous)
                NotificationStatusRow()
            }

            BikeBackgroundSection()

            Section("收藏") {
                NavigationLink(value: Destination.favoriteGroups) { Text("管理收藏群組") }
            }

            Section("關於") {
                NavigationLink(value: Destination.about) { Text("關於與資料來源") }
                LabeledContent("版本", value: Bundle.main.object(forInfoDictionaryKey: "CFBundleShortVersionString") as? String ?? "1.0")
            }
        }
        .navigationTitle("設定")
        .tint(theme.accent)
    }

    private func loadStoredBytes() async {
        let responses = await TDXClient.shared.diskUsage().bytes
        let routes = await TDXRouteIndex.shared.diskBytes()
        let sequences = await TDXStopSequenceStore.shared.diskBytes()
        storedBytes = responses + routes + sequences
    }
}

/// 設定 › YouBike 背景更新（見 `BikeBackgroundRefresh`）
struct BikeBackgroundSection: View {
    @Environment(LocationManager.self) private var location
    @State private var enabled = BikeBackgroundRefresh.isEnabled
    @State private var cellular = BikeBackgroundRefresh.allowsCellular
    /// 系統只會問一次「永遠」；問過還是沒開，就帶使用者去「設定」
    @AppStorage("location.askedAlways") private var askedAlways = false

    var body: some View {
        Section {
            Toggle("背景更新附近站點", isOn: $enabled)
                .accessibilityIdentifier("settings.bikeBackground")
                .onChange(of: enabled) { _, on in
                    BikeBackgroundRefresh.isEnabled = on
                    BikeBackgroundRefresh.schedule()
                    location.updateBackgroundMonitoring()
                }
            if enabled {
                Toggle("沒有 Wi-Fi 時使用行動網路", isOn: $cellular)
                    .onChange(of: cellular) { _, on in BikeBackgroundRefresh.allowsCellular = on }
                LabeledContent("跟著我移動") {
                    if location.authorization == .authorizedAlways {
                        Text("已開啟").foregroundStyle(.secondary)
                    } else {
                        Button("允許「永遠」定位", action: allowAlways)
                    }
                }
                LabeledContent("上次背景更新", value: lastRunText)
            }
        } header: {
            Text("YouBike")
        } footer: {
            Text("App 在背景時，約每 30 分鐘更新你附近 1 公里的可借／可還數量，實際時間由 iOS 依電量與使用習慣決定。每次下載約 0.3～1.7 MB，耗電很少。沒有允許「永遠」定位時，更新的是你上次打開 App 的地方；位置只存在手機裡。")
        }
    }

    private var lastRunText: String {
        guard let last = BikeBackgroundRefresh.lastRun else { return "還沒有" }
        return "\(last.date.formatted(.relative(presentation: .named)))・\(last.count) 站"
    }

    private func allowAlways() {
        if location.authorization == .notDetermined || (location.authorization == .authorizedWhenInUse && !askedAlways) {
            askedAlways = true
            location.requestAlways()
        } else if let url = URL(string: UIApplication.openSettingsURLString) {
            UIApplication.shared.open(url)
        }
    }
}

struct NotificationStatusRow: View {
    @State private var status: UNAuthorizationStatus = .notDetermined

    var body: some View {
        LabeledContent("通知權限") {
            switch status {
            case .authorized, .provisional, .ephemeral:
                Text("已開啟").foregroundStyle(.secondary)
            case .denied:
                Button("前往開啟") {
                    if let url = URL(string: UIApplication.openSettingsURLString) { UIApplication.shared.open(url) }
                }
            default:
                Button("開啟") {
                    Task {
                        _ = try? await UNUserNotificationCenter.current().requestAuthorization(options: [.alert, .sound])
                        await refresh()
                    }
                }
            }
        }
        .task { await refresh() }
    }

    private func refresh() async {
        status = await UNUserNotificationCenter.current().notificationSettings().authorizationStatus
    }
}

// MARK: - TDX

struct TDXSettingsView: View {
    @Environment(AppSettings.self) private var settings
    @Environment(\.theme) private var theme
    @State private var clientID = ""
    @State private var clientSecret = ""
    @State private var status: String?
    @State private var statusIsError = false
    @State private var isVerifying = false

    var body: some View {
        Form {
            Section {
                Text("TDX（交通部運輸資料流通服務）提供全台公車、臺鐵、高鐵、捷運與公共自行車的即時資料。免費註冊會員後，在「會員中心 › 資料服務 › API 金鑰」可取得 Client ID 與 Client Secret。")
                    .font(.footnote)
                    .foregroundStyle(.secondary)
                Link(destination: TDXClient.registerURL) {
                    Label("前往 TDX 註冊（免費）", systemImage: "arrow.up.right.square")
                }
            }

            Section("API 金鑰") {
                TextField("Client ID", text: $clientID)
                    .textInputAutocapitalization(.never)
                    .autocorrectionDisabled()
                    .accessibilityIdentifier("tdx.clientID")
                SecureField("Client Secret", text: $clientSecret)
                    .textInputAutocapitalization(.never)
                    .autocorrectionDisabled()
                    .accessibilityIdentifier("tdx.clientSecret")
            }

            Section {
                Button {
                    Task { await saveAndVerify() }
                } label: {
                    HStack {
                        Text("儲存並測試連線")
                        if isVerifying { Spacer(); ProgressView() }
                    }
                }
                .disabled(clientID.trimmed.isEmpty || clientSecret.trimmed.isEmpty || isVerifying)

                if settings.tdxConfigured {
                    Button("清除金鑰", role: .destructive) {
                        TDXCredentialsStore.save(nil)
                        clientID = ""
                        clientSecret = ""
                        settings.reloadTDXStatus()
                        status = "已清除，改用免金鑰資料。"
                        statusIsError = false
                    }
                }
            } footer: {
                if let status {
                    Text(status).foregroundStyle(statusIsError ? Color.etaRed : theme.accent)
                }
            }
        }
        .navigationTitle("TDX 金鑰")
        .navigationBarTitleDisplayMode(.inline)
        .onAppear {
            if let c = TDXCredentialsStore.load() {
                clientID = c.clientID
                clientSecret = c.clientSecret
            }
        }
    }

    private func saveAndVerify() async {
        let creds = TDXCredentials(clientID: clientID.trimmed, clientSecret: clientSecret.trimmed)
        isVerifying = true
        defer { isVerifying = false }
        do {
            try await TDXClient.shared.verify(creds)
            TDXCredentialsStore.save(creds)
            settings.reloadTDXStatus()
            status = "連線成功！已啟用 TDX 全台資料。"
            statusIsError = false
        } catch {
            status = "連線失敗：\(error.userMessage)"
            statusIsError = true
        }
    }
}

struct TDXCitiesView: View {
    @Environment(AppSettings.self) private var settings
    @State private var indexStatus: [TDXCity: TDXRouteIndex.Status] = [:]
    @State private var isRefreshingIndex = false
    @State private var indexError: String?

    var body: some View {
        List {
            Section {
                ForEach(TDXCity.allCases) { city in
                    Button {
                        toggle(city)
                    } label: {
                        HStack {
                            Text(city.zhName).foregroundStyle(.primary)
                            Spacer()
                            if settings.tdxCities.contains(city) {
                                Image(systemName: "checkmark").foregroundStyle(settings.theme.accent)
                            }
                        }
                    }
                }
            } footer: {
                Text("搜尋公車路線時會在勾選縣市的路線中搜尋。附近站牌與收藏不受影響。")
            }

            Section {
                ForEach(TDXCity.allCases.filter { settings.tdxCities.contains($0) }) { city in
                    LabeledContent(city.zhName) {
                        if let s = indexStatus[city] {
                            Text("\(s.routeCount) 條・\(s.fetchedAt.formatted(.dateTime.month().day().hour().minute()))")
                        } else {
                            Text("搜尋時下載")
                        }
                    }
                }
                Button {
                    Task { await refreshIndex() }
                } label: {
                    HStack {
                        Label("重新下載路線資料", systemImage: "arrow.clockwise")
                        if isRefreshingIndex {
                            Spacer()
                            ProgressView()
                        }
                    }
                }
                .disabled(isRefreshingIndex)
                if let indexError {
                    Text(indexError).font(.footnote).foregroundStyle(Color.etaRed)
                }
            } header: {
                Text("本機路線資料")
            } footer: {
                Text("每個縣市的路線清單只向 TDX 下載一次並存在手機裡（每 7 天自動更新），之後搜尋路線不再呼叫 TDX，不會用到流量額度。")
            }
        }
        .task { await loadIndexStatus() }
        .navigationTitle("公車查詢縣市")
        .navigationBarTitleDisplayMode(.inline)
    }

    private func loadIndexStatus() async {
        let list = await TDXRouteIndex.shared.statuses()
        indexStatus = Dictionary(list.map { ($0.city, $0) }, uniquingKeysWith: { a, _ in a })
    }

    private func refreshIndex() async {
        isRefreshingIndex = true
        indexError = nil
        defer { isRefreshingIndex = false }
        for city in settings.tdxCities {
            do {
                try await TDXRouteIndex.shared.refresh(city)
            } catch where !error.isCancellation {
                indexError = "\(city.zhName)：\(error.userMessage)"
            } catch {}
            await loadIndexStatus()
        }
    }

    private func toggle(_ city: TDXCity) {
        if let idx = settings.tdxCities.firstIndex(of: city) {
            if settings.tdxCities.count > 1 { settings.tdxCities.remove(at: idx) }
        } else {
            settings.tdxCities.append(city)
        }
    }
}

// MARK: - Theme

struct ThemePickerView: View {
    @Environment(AppSettings.self) private var settings

    var body: some View {
        ScrollView {
            LazyVGrid(columns: [GridItem(.adaptive(minimum: 100), spacing: 14)], spacing: 14) {
                ForEach(AppTheme.all) { t in
                    Button {
                        withAnimation { settings.themeID = t.id }
                    } label: {
                        VStack(spacing: 8) {
                            ZStack(alignment: .topTrailing) {
                                RoundedRectangle(cornerRadius: 16)
                                    .fill(t.gradient)
                                    .frame(height: 120)
                                    .overlay(
                                        VStack(alignment: .leading, spacing: 4) {
                                            Capsule().fill(.white.opacity(0.35)).frame(height: 10)
                                            Text("12°").font(.system(size: 24, weight: .thin)).foregroundStyle(.white)
                                            Capsule().fill(t.highlight).frame(width: 22, height: 3)
                                        }
                                        .padding(12),
                                        alignment: .topLeading
                                    )
                                if settings.themeID == t.id {
                                    Image(systemName: "checkmark.circle.fill")
                                        .font(.title2)
                                        .foregroundStyle(.white)
                                        .padding(8)
                                }
                            }
                            Text(t.name).font(.subheadline).foregroundStyle(.primary)
                        }
                    }
                    .buttonStyle(.plain)
                }
            }
            .padding()
        }
        .navigationTitle("主題顏色")
        .navigationBarTitleDisplayMode(.inline)
    }
}

// MARK: - Favorite groups

struct FavoriteGroupsView: View {
    @Environment(FavoritesStore.self) private var favorites
    @State private var editing: FavoriteGroup?
    @State private var creating = false

    var body: some View {
        List {
            Section {
                ForEach(favorites.groups) { g in
                    Button { editing = g } label: {
                        HStack {
                            Text(g.title).foregroundStyle(.primary)
                            Spacer()
                            Text("\(favorites.items(in: g.id).count) 個站牌").foregroundStyle(.secondary)
                        }
                    }
                }
                .onMove { favorites.moveGroups(from: $0, to: $1) }
                .onDelete { offsets in
                    for i in offsets { favorites.deleteGroup(favorites.groups[i].id) }
                }
                .deleteDisabled(favorites.groups.count <= 1)
            } footer: {
                Text("群組會顯示在首頁分頁。點選可重新命名，拖曳可調整順序。")
            }
            Section {
                Button { creating = true } label: { Label("新增群組", systemImage: "plus") }
            }
        }
        .toolbar { EditButton() }
        .navigationTitle("收藏群組")
        .navigationBarTitleDisplayMode(.inline)
        .sheet(item: $editing) { GroupEditorSheet(group: $0) }
        .sheet(isPresented: $creating) { GroupEditorSheet(group: nil) }
    }
}

// MARK: - About

struct AboutView: View {
    private struct SourceItem: Identifiable {
        let name: String
        let detail: String
        let url: String
        var id: String { name }
    }

    private let sources: [SourceItem] = [
        SourceItem(name: "交通部 TDX 運輸資料流通服務", detail: "全台公車、臺鐵、高鐵、捷運、公共自行車（需金鑰）", url: "https://tdx.transportdata.tw"),
        SourceItem(name: "臺北市公車動態資訊", detail: "雙北公車路線、站牌、到站時間、車輛位置（臺北市政府資料開放授權）", url: "https://data.taipei"),
        SourceItem(name: "臺北市 YouBike 2.0 即時資料", detail: "臺北市公共自行車站點與車輛數", url: "https://data.taipei"),
        SourceItem(name: "新北市 YouBike 2.0 即時資料", detail: "新北市公共自行車站點與車輛數（新北市資料開放平台）", url: "https://data.ntpc.gov.tw"),
        SourceItem(name: "桃園市公共自行車即時服務資料", detail: "桃園市 YouBike 2.0 站點與車輛數（桃園市政府資料開放平台）", url: "https://opendata.tycg.gov.tw"),
        SourceItem(name: "臺中市 YouBike 2.0 租借站及即時車位", detail: "臺中市公共自行車站點與車輛數（臺中市政府資料開放平台）", url: "https://opendata.taichung.gov.tw"),
        SourceItem(name: "高雄 YouBike 2.0 租賃站即時資訊", detail: "高雄市公共自行車站點與車輛數（高雄市政府資料開放平台）", url: "https://data.kcg.gov.tw"),
        SourceItem(name: "臺北捷運公司 API", detail: "臺北捷運與環狀線的進站倒數、列車位置、車廂擁擠度、旅程時間（需 API 會員帳號）", url: TRTCClient.registerURL.absoluteString),
        SourceItem(name: "臺北捷運系統票價", detail: "臺北捷運與環狀線任兩站的票價（臺北大眾捷運股份有限公司，政府資料開放授權條款）", url: "https://data.gov.tw/dataset/128418"),
        SourceItem(name: "OpenStreetMap", detail: "捷運路線圖、車站位置、地下街出口，以及韓國鐵路、中國高速鐵路的路線與車站（© OpenStreetMap contributors，ODbL）", url: "https://www.openstreetmap.org/copyright"),
        SourceItem(name: "日本國土交通省 國土數值情報", detail: "日本新幹線與 JR 主要幹線的路線、車站：「国土数値情報（鉄道データ）」（国土交通省）を加工して作成（CC BY 4.0）", url: "https://nlftp.mlit.go.jp/ksj/gml/datalist/KsjTmplt-N02-2025.html"),
        SourceItem(name: "Wikipedia", detail: "韓國高速鐵路的車站名稱與順序（Wikipedia 貢獻者，CC BY-SA 4.0）", url: "https://en.wikipedia.org/wiki/Gyeongbu_high-speed_railway"),
        SourceItem(name: "Wikidata", detail: "韓國一般鐵路車站的中文名（CC0 1.0）", url: "https://www.wikidata.org/"),
        SourceItem(name: "Open-Meteo", detail: "天氣資訊（CC BY 4.0）", url: "https://open-meteo.com"),
        SourceItem(name: "Apple 地圖", detail: "地圖、地點搜尋與路線規劃", url: "https://www.apple.com/maps/"),
    ]

    var body: some View {
        List {
            Section {
                Text("搭車通是一款整合公車動態、捷運、臺鐵、高鐵與公共自行車的大眾運輸查詢 App。本 App 為獨立開發，與其他同類 App 及其開發商無關。")
                    .font(.subheadline)
            }
            Section("資料來源與授權") {
                ForEach(sources) { s in
                    if let url = URL(string: s.url) {
                        Link(destination: url) {
                            VStack(alignment: .leading, spacing: 3) {
                                Text(s.name).foregroundStyle(.primary)
                                Text(s.detail).font(.caption).foregroundStyle(.secondary)
                            }
                        }
                    }
                }
            }
            Section("免責聲明") {
                Text("本 App 所提供之資料均取自上述公開資料來源，僅供參考。對於資料之正確性、即時性與完整性不作任何保證；因使用本 App 資料所生之任何損失，開發者不負賠償責任。實際班次與到站時間請以各營運單位公告為準。")
                    .font(.footnote)
                    .foregroundStyle(.secondary)
            }
        }
        .navigationTitle("關於與資料來源")
        .navigationBarTitleDisplayMode(.inline)
    }
}
