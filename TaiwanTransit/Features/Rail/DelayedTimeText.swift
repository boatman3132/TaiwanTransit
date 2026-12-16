import SwiftUI

/// 臺鐵誤點時的時間（所有顯示車次時間的地方共用）：
/// 原定時間加刪除線（灰色、小一點），旁邊或上方是誤點後的時間；沒有誤點就照原時間顯示。
/// 誤點後時間的顏色依晚幾分鐘而定：2 分內原色、3–5 分黃、6–9 分橘、10 分以上紅。
struct DelayedTimeText: View {
    /// 原定時間
    let scheduled: String
    /// 誤點後的時間（nil：沒有誤點）
    let delayed: String?
    /// 時間的字型（誤點後的紅字也用這個）
    var font: Font = .body.weight(.semibold)
    /// 被劃掉的原定時間的字型
    var scheduledFont: Font = .caption
    /// 原定時間與誤點後時間的排法：橫排（左右）或直排（原定在上）
    var axis: Axis = .horizontal
    /// 直排時兩行的對齊方式
    var alignment: HorizontalAlignment = .leading
    /// 沒誤點時的顏色
    var normalStyle: AnyShapeStyle = AnyShapeStyle(.primary)

    var body: some View {
        if let delayed, delayed != scheduled {
            let layout = axis == .horizontal
                ? AnyLayout(HStackLayout(alignment: .firstTextBaseline, spacing: 4))
                : AnyLayout(VStackLayout(alignment: alignment, spacing: 0))
            layout {
                Text(scheduled)
                    .font(scheduledFont)
                    .strikethrough(true, color: .secondary)
                    .foregroundStyle(.secondary)
                Text(delayed)
                    .font(font)
                    .foregroundStyle(Self.style(forDelay: Self.minutes(from: scheduled, to: delayed), normal: normalStyle))
            }
            .monospacedDigit()
            .lineLimit(1)
            .accessibilityElement(children: .ignore)
            .accessibilityLabel("原定 \(scheduled)，誤點後 \(delayed)")
        } else {
            onTimeText
        }
    }

    /// 誤點程度：2 分內不算（原色）、3–5 分黃、6–9 分橘、10 分以上紅
    enum DelayLevel: Equatable {
        case minor, yellow, orange, red

        init(minutes: Int) {
            switch minutes {
            case ...2: self = .minor
            case 3...5: self = .yellow
            case 6...9: self = .orange
            default: self = .red
            }
        }
    }

    /// 誤點分鐘數對應的顏色
    static func style(forDelay minutes: Int, normal: AnyShapeStyle = AnyShapeStyle(.primary)) -> AnyShapeStyle {
        switch DelayLevel(minutes: minutes) {
        case .minor: return normal
        case .yellow: return AnyShapeStyle(Color.delayYellow)
        case .orange: return AnyShapeStyle(Color.delayOrange)
        case .red: return AnyShapeStyle(Color.etaRed)
        }
    }

    /// 原定與誤點後時間相差幾分鐘（跨午夜也算得對）
    static func minutes(from scheduled: String, to delayed: String) -> Int {
        guard let a = Fmt.minutes(ofDay: scheduled), let b = Fmt.minutes(ofDay: delayed) else { return 0 }
        return ((b - a) % 1440 + 1440) % 1440
    }

    private var onTimeText: some View {
        Text(scheduled)
            .font(font)
            .monospacedDigit()
            .foregroundStyle(normalStyle)
            .lineLimit(1)
    }
}
