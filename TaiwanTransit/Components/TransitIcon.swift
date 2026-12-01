import SwiftUI

/// 功能按鈕圖示：SF Symbol（跟隨主題色）或圖片（保留原色，例如臺鐵、高鐵、捷運標誌）。
enum TransitIcon: Hashable {
    case symbol(String)
    case image(String)
}

struct TransitIconView: View {
    let icon: TransitIcon
    let color: Color
    /// 圖示高度（圖片依比例縮放；較寬的圖片寬度最多為高度的 1.6 倍）
    var size: CGFloat
    var symbolSize: CGFloat? = nil

    var body: some View {
        switch icon {
        case .symbol(let name):
            Image(systemName: name)
                .font(.system(size: symbolSize ?? size * 0.8, weight: .light))
                .foregroundStyle(color)
                .frame(height: size)
        case .image(let name):
            Image(name)
                .resizable()
                .renderingMode(.original)
                .interpolation(.high)
                .scaledToFit()
                .frame(maxWidth: size * 1.6, maxHeight: size)
                .frame(height: size)
                .accessibilityHidden(true)
        }
    }
}
