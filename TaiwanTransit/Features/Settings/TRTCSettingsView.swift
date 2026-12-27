import SwiftUI

/// 設定 › 臺北捷運金鑰：填自己的北捷 API 帳密，連線測試通過才儲存
struct TRTCSettingsView: View {
    @Environment(AppSettings.self) private var settings
    @Environment(\.theme) private var theme
    @State private var username = ""
    @State private var password = ""
    @State private var status: String?
    @State private var statusIsError = false
    @State private var isVerifying = false

    var body: some View {
        Form {
            Section {
                Text("臺北捷運公司核發的 API 帳號與密碼，用來顯示列車到站倒數、列車位置與車廂擁擠度。需要向臺北捷運公司申請；沒有的話，進站資訊改用 TDX。帳密存在這支手機裡，只會送到臺北捷運的伺服器。")
                    .font(.footnote)
                    .foregroundStyle(.secondary)
                Link(destination: TRTCClient.registerURL) {
                    Label("使用規範與申請方式", systemImage: "arrow.up.right.square")
                }
            }

            Section("API 帳號密碼") {
                TextField("帳號", text: $username)
                    .textInputAutocapitalization(.never)
                    .autocorrectionDisabled()
                    .accessibilityIdentifier("trtc.username")
                SecureField("密碼", text: $password)
                    .textInputAutocapitalization(.never)
                    .autocorrectionDisabled()
                    .accessibilityIdentifier("trtc.password")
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
                .disabled(username.trimmed.isEmpty || password.trimmed.isEmpty || isVerifying)
                .accessibilityIdentifier("trtc.verify")

                if settings.trtcSource == .user {
                    Button("清除帳密", role: .destructive) {
                        TRTCCredentialsStore.save(nil)
                        username = ""
                        password = ""
                        settings.reloadTRTCStatus()
                        status = "已清除。"
                        statusIsError = false
                    }
                }
            } footer: {
                if let status {
                    Text(status).foregroundStyle(statusIsError ? Color.etaRed : theme.accent)
                }
            }
        }
        .navigationTitle("臺北捷運金鑰")
        .navigationBarTitleDisplayMode(.inline)
        .onAppear {
            if let c = TRTCCredentialsStore.saved() {
                username = c.username
                password = c.password
            }
        }
    }

    private func saveAndVerify() async {
        let credentials = TRTCCredentials(username: username.trimmed, password: password.trimmed)
        isVerifying = true
        defer { isVerifying = false }
        do {
            try await TRTCClient.shared.verify(credentials)
            TRTCCredentialsStore.save(credentials)
            settings.reloadTRTCStatus()
            status = "連線成功！已啟用臺北捷運的進站倒數、列車位置與車廂擁擠度。"
            statusIsError = false
        } catch {
            status = "連線失敗：\(error.userMessage)"
            statusIsError = true
        }
    }
}
