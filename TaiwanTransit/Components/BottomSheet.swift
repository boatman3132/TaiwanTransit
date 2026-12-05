import SwiftUI

enum SheetDetent: CaseIterable {
    case collapsed, half, expanded
}

enum BottomSheetMetrics {
    /// 拖曳把手那一條的高度（7 + 5 + 3）
    static let handleHeight: CGFloat = 15
    static let spring = Animation.spring(response: 0.35, dampingFraction: 0.86)
}

extension EnvironmentValues {
    /// 抽屜目前比所在段位高出多少（拖曳中往上拉為正、往下為負，停住時為 0）。
    /// 內容可以據此在拖曳時調整自己（例如讓選定的列一直保持在露出範圍的正中間）。
    @Entry var bottomSheetLift: CGFloat = 0
}

/// 覆蓋在地圖上的可拖曳抽屜（拖曳標題列切換高度，內容可捲動）。
///
/// 抽屜的底部對齊所在容器的底部：容器沒有忽略底部安全區時，內容停在最下方分頁列（或 Home 指示條）上方，
/// 抽屜背景則延伸到螢幕最下緣，不會露出一條縫或白邊。
struct BottomSheet<Header: View, Content: View>: View {
    @Binding var detent: SheetDetent
    var collapsedHeight: CGFloat = 132
    var halfFraction: CGFloat = 0.52
    var expandedFraction: CGFloat = 0.9
    /// 可以停靠的段位（預設三段）
    var detents: [SheetDetent] = SheetDetent.allCases
    /// 自訂各段高度：(段位, 容器高度) → 抽屜高度；設定後取代上面三個高度
    var customHeight: ((SheetDetent, CGFloat) -> CGFloat)? = nil
    var handleColor: Color = .white.opacity(0.75)
    /// 拖曳把手那一條的底色；與標題列同色，避免標題列上方出現一條白邊
    var handleBackground: Color = Color(uiColor: .systemBackground)
    @ViewBuilder var header: () -> Header
    @ViewBuilder var content: () -> Content

    /// 拖曳中手指的位移（往上為負）
    @State private var dragTranslation: CGFloat = 0
    /// 手勢被系統中斷（沒有收到 onEnded）時用來把抽屜彈回原位
    @GestureState private var isDragging = false

    private func height(_ d: SheetDetent, total: CGFloat) -> CGFloat {
        if let customHeight { return min(customHeight(d, total), total) }
        switch d {
        case .collapsed: return collapsedHeight
        case .half: return max(collapsedHeight, total * halfFraction)
        case .expanded: return total * expandedFraction
        }
    }

    var body: some View {
        GeometryReader { geo in
            let total = geo.size.height
            let heights = detents.map { height($0, total: total) }
            let base = height(detent, total: total)
            let current = Self.rubberBand(base - dragTranslation,
                                          min: heights.min() ?? base, max: heights.max() ?? base)
            VStack(spacing: 0) {
                VStack(spacing: 0) {
                    Capsule()
                        .fill(handleColor)
                        .frame(width: 38, height: 5)
                        .padding(.top, 7)
                        .padding(.bottom, 3)
                    header()
                }
                // 標題列固定原本高度，不會被下方列表擠扁（抽屜高度是依標題列高度算的）
                .fixedSize(horizontal: false, vertical: true)
                .background(handleBackground)
                .contentShape(Rectangle())
                .gesture(dragGesture(base: base, total: total))
                content()
                    .environment(\.bottomSheetLift, current - base)
                    .frame(maxWidth: .infinity, maxHeight: .infinity, alignment: .top)
                    .background(Color(uiColor: .systemBackground))
            }
            .frame(width: geo.size.width, height: current, alignment: .top)
            .clipShape(UnevenRoundedRectangle(topLeadingRadius: 18, topTrailingRadius: 18))
            .background(alignment: .top) {
                // 背景延伸到分頁列與 Home 指示條後方（內容不延伸，最後一列不會被切一半露在下面）
                UnevenRoundedRectangle(topLeadingRadius: 18, topTrailingRadius: 18)
                    .fill(Color(uiColor: .systemBackground))
                    .shadow(color: .black.opacity(0.18), radius: 12, y: -2)
                    .ignoresSafeArea(edges: .bottom)
            }
            .frame(maxWidth: .infinity, maxHeight: .infinity, alignment: .bottom)
            .animation(BottomSheetMetrics.spring, value: detent)
        }
        .onChange(of: isDragging) { _, dragging in
            // 手勢被取消時 onEnded 不會被呼叫，彈回目前段位
            if !dragging, dragTranslation != 0 {
                withAnimation(BottomSheetMetrics.spring) { dragTranslation = 0 }
            }
        }
    }

    private func dragGesture(base: CGFloat, total: CGFloat) -> some Gesture {
        // 用整個畫面的座標計算位移：標題列本身會跟著抽屜移動，用自己的座標會一邊拖一邊回饋，造成快速抖動
        DragGesture(minimumDistance: 4, coordinateSpace: .global)
            .updating($isDragging) { _, state, _ in state = true }
            .onChanged { value in
                var transaction = Transaction()
                transaction.disablesAnimations = true
                withTransaction(transaction) { dragTranslation = value.translation.height }
            }
            .onEnded { value in
                let projected = base - value.predictedEndTranslation.height
                let target = detents.min {
                    abs(height($0, total: total) - projected) < abs(height($1, total: total) - projected)
                } ?? detent
                // 段位與拖曳位移在同一個動畫裡更新，放手時不會先跳回原位再彈過去
                withAnimation(BottomSheetMetrics.spring) {
                    detent = target
                    dragTranslation = 0
                }
            }
    }

    /// 拖超過最高／最低段位時加阻力，不會一下子拉出很多
    static func rubberBand(_ value: CGFloat, min lower: CGFloat, max upper: CGFloat) -> CGFloat {
        if value < lower { return lower - min((lower - value) * 0.25, 30) }
        if value > upper { return upper + min((value - upper) * 0.25, 30) }
        return value
    }
}

/// 圓形浮動按鈕（地圖上的關閉、更多、定位）。
struct CircleIconButton: View {
    let systemName: String
    var size: CGFloat = 40
    let action: () -> Void

    var body: some View {
        Button(action: action) {
            Image(systemName: systemName)
                .font(.system(size: size * 0.42, weight: .semibold))
                .foregroundStyle(.white)
                .frame(width: size, height: size)
                .background(Circle().fill(Color.black.opacity(0.45)))
        }
        .buttonStyle(.plain)
    }
}
