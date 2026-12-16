import SwiftUI

/// 離開 App（進到背景）再回來時執行一次，例如立刻重新查詢到站時間，不用等倒數完。
/// 只是拉下通知中心、控制中心不算離開。
private struct ReturnToForeground: ViewModifier {
    let action: () -> Void
    @Environment(\.scenePhase) private var scenePhase
    @State private var wasInBackground = false

    func body(content: Content) -> some View {
        content.onChange(of: scenePhase) { _, phase in
            switch phase {
            case .background:
                wasInBackground = true
            case .active where wasInBackground:
                wasInBackground = false
                action()
            default:
                break
            }
        }
    }
}

extension View {
    func onReturnToForeground(_ action: @escaping () -> Void) -> some View {
        modifier(ReturnToForeground(action: action))
    }
}
