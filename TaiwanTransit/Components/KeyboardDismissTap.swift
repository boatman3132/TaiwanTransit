import SwiftUI
import UIKit

/// 點一下就收起鍵盤（地圖上方有搜尋框時用）。
/// 不攔截觸控、和其他手勢同時辨識，所以點車站、點空白處、雙擊放大等原本的行為都照舊。
final class KeyboardDismissTap: UITapGestureRecognizer, UIGestureRecognizerDelegate {
    init() {
        super.init(target: nil, action: nil)
        addTarget(self, action: #selector(dismissKeyboard))
        cancelsTouchesInView = false
        delaysTouchesEnded = false
        delegate = self
    }

    @objc private func dismissKeyboard() {
        dismissKeyboardNow()
    }

    func gestureRecognizer(_ g: UIGestureRecognizer, shouldRecognizeSimultaneouslyWith other: UIGestureRecognizer) -> Bool {
        true
    }
}

/// 收起目前的鍵盤（不論是哪個文字欄位叫出來的）
@MainActor func dismissKeyboardNow() {
    UIApplication.shared.sendAction(#selector(UIResponder.resignFirstResponder), to: nil, from: nil, for: nil)
}

extension View {
    /// SwiftUI `Map` 用：點地圖任一處收起鍵盤，不影響地圖本身與標註的點擊
    func dismissesKeyboardOnTap() -> some View {
        simultaneousGesture(TapGesture().onEnded { dismissKeyboardNow() })
    }
}
