import SwiftUI

struct LoadingStateView: View {
    var text = "載入中…"

    var body: some View {
        VStack(spacing: 10) {
            ProgressView()
            Text(text).font(.footnote).foregroundStyle(.secondary)
        }
        .frame(maxWidth: .infinity, minHeight: 160)
    }
}

struct ErrorStateView: View {
    let message: String
    var retry: (() -> Void)?
    @Environment(AppRouter.self) private var router
    @Environment(\.theme) private var theme

    private var needsCredentials: Bool {
        message == TransitError.needsCredentials.errorDescription || message == TransitError.unauthorized.errorDescription
    }

    var body: some View {
        VStack(spacing: 12) {
            Image(systemName: needsCredentials ? "key.horizontal" : "exclamationmark.triangle")
                .font(.system(size: 32))
                .foregroundStyle(.secondary)
            Text(message)
                .font(.subheadline)
                .multilineTextAlignment(.center)
                .foregroundStyle(.secondary)
                .padding(.horizontal, 24)
            HStack(spacing: 12) {
                if let retry {
                    Button("重試", action: retry).buttonStyle(.bordered)
                }
                if needsCredentials {
                    Button("前往設定") {
                        router.openSettings(.tdxSettings)
                    }
                    .buttonStyle(.borderedProminent)
                }
            }
            .tint(theme.accent)
        }
        .frame(maxWidth: .infinity, minHeight: 180)
        .padding(.vertical, 12)
    }
}

struct EmptyStateView: View {
    let systemImage: String
    let title: String
    var message: String?

    var body: some View {
        VStack(spacing: 10) {
            Image(systemName: systemImage)
                .font(.system(size: 36))
                .foregroundStyle(.tertiary)
            Text(title).font(.headline).foregroundStyle(.secondary)
            if let message {
                Text(message)
                    .font(.footnote)
                    .multilineTextAlignment(.center)
                    .foregroundStyle(.secondary)
                    .padding(.horizontal, 32)
            }
        }
        .frame(maxWidth: .infinity, minHeight: 200)
    }
}

/// 頁面底部的「N 秒後更新」。
struct RefreshFooter: View {
    let countdown: Int
    var lastUpdated: Date?
    var source: String?

    var body: some View {
        HStack(spacing: 6) {
            Image(systemName: "arrow.clockwise")
            if countdown > 0 {
                Text("\(countdown) 秒後更新")
            } else {
                Text("更新中…")
            }
            if let lastUpdated {
                Text("・\(Fmt.time(lastUpdated)) 已更新")
            }
            if let source {
                Text("・\(source)")
            }
        }
        .font(.caption2)
        .foregroundStyle(.secondary)
        .frame(maxWidth: .infinity)
        .padding(.vertical, 8)
    }
}

/// 頂部提示訊息。
struct ToastView: View {
    let message: String

    var body: some View {
        Text(message)
            .font(.subheadline)
            .foregroundStyle(.white)
            .padding(.horizontal, 16)
            .padding(.vertical, 10)
            .background(Capsule().fill(Color.black.opacity(0.78)))
            .padding(.horizontal, 24)
            .multilineTextAlignment(.center)
    }
}

/// 示範資料提示列。
struct DemoBanner: View {
    var text = "目前顯示示範資料（非真實班次）。設定 TDX 金鑰後即可查詢即時資料。"
    /// 點了打開哪一個設定頁；nil 是設定的首頁（有好幾種來源可以選時）
    var destination: Destination? = .tdxSettings
    /// 放在 sheet 裡時設為 true：先關閉 sheet 再切到設定頁，避免 sheet 蓋在設定頁上
    var dismissesSheet = false
    @Environment(AppRouter.self) private var router
    @Environment(\.dismiss) private var dismiss

    var body: some View {
        Button {
            if dismissesSheet {
                dismiss()
                Task { @MainActor in
                    try? await Task.sleep(nanoseconds: 350_000_000)
                    router.openSettings(destination)
                }
            } else {
                router.openSettings(destination)
            }
        } label: {
            HStack(alignment: .top, spacing: 8) {
                Image(systemName: "info.circle.fill")
                Text(text).multilineTextAlignment(.leading)
                Spacer(minLength: 0)
                Image(systemName: "chevron.right").font(.caption)
            }
            .font(.footnote)
            .foregroundStyle(Color(hex: "#7A5B00"))
            .padding(10)
            .background(RoundedRectangle(cornerRadius: 10).fill(Color(hex: "#FFF4CC")))
        }
        .buttonStyle(.plain)
    }
}

extension Collection {
    subscript(safe index: Index) -> Element? {
        indices.contains(index) ? self[index] : nil
    }
}

extension Error {
    var userMessage: String {
        (self as? LocalizedError)?.errorDescription ?? localizedDescription
    }

    var isCancellation: Bool {
        self is CancellationError || (self as? URLError)?.code == .cancelled
    }
}
