import SwiftUI

/// 到站時間膠囊：進站中（紅）、將到站（綠）、N 分（灰）、未發車（淡灰）。
struct ETAPill: View {
    let state: ArrivalState?
    var compact = false
    @Environment(\.theme) private var theme

    var body: some View {
        let d = (state ?? .unknown).display
        let color = tint(for: d.tone)
        HStack(alignment: .firstTextBaseline, spacing: 1) {
            if state == nil {
                ProgressView().controlSize(.mini)
            } else {
                Text(d.text)
                    .font(d.unit != nil
                          ? .system(size: compact ? 19 : 23, weight: .regular, design: .rounded)
                          : .system(size: compact ? 12 : 14, weight: .semibold))
                    .monospacedDigit()
                    .minimumScaleFactor(0.7)
                    .lineLimit(1)
                if let unit = d.unit {
                    Text(unit).font(.system(size: compact ? 9 : 11, weight: .medium))
                }
            }
        }
        .foregroundStyle(color)
        .frame(width: compact ? 62 : 74, height: compact ? 30 : 36)
        .background(Capsule().fill(Color(uiColor: .systemBackground)))
        .overlay(Capsule().strokeBorder(color.opacity(d.tone == .inactive ? 0.6 : 0.95), lineWidth: 1.6))
        .accessibilityElement(children: .ignore)
        .accessibilityLabel(state?.spokenText ?? "載入中")
    }

    private func tint(for tone: ArrivalTone) -> Color {
        switch tone {
        case .arriving: return .etaRed
        case .approaching: return theme.accent
        case .normal: return Self.normalGray
        case .inactive: return Color(uiColor: .systemGray2)
        }
    }

    /// 一般分鐘數：淺色模式深灰；深色模式改淺灰，黑底上才看得清楚
    static let normalGray = Color(uiColor: UIColor { traits in
        traits.userInterfaceStyle == .dark ? UIColor(white: 0.86, alpha: 1) : .darkGray
    })
}

/// 車牌標籤（藍底，低地板車輛附輪椅圖示）。
struct PlateBadge: View {
    let vehicle: BusVehicle

    var body: some View {
        HStack(spacing: 2) {
            if vehicle.isAccessible {
                Image(systemName: "figure.roll").font(.system(size: 9, weight: .bold))
            }
            Text(vehicle.plate).font(.system(size: 11, weight: .semibold)).monospacedDigit()
        }
        .foregroundStyle(.white)
        .padding(.horizontal, 5)
        .padding(.vertical, 3)
        .background(RoundedRectangle(cornerRadius: 4).fill(Color.plateBlue))
        .accessibilityLabel("\(vehicle.isAccessible ? "低地板公車" : "公車") \(vehicle.plate)\(vehicle.isAtStop ? " 在站" : "")")
    }
}

#Preview {
    VStack(spacing: 10) {
        ETAPill(state: .seconds(20))
        ETAPill(state: .seconds(150))
        ETAPill(state: .seconds(420))
        ETAPill(state: .notDeparted(nil))
        ETAPill(state: .notOperating, compact: true)
        ETAPill(state: nil)
        PlateBadge(vehicle: BusVehicle(plate: "863-FR", direction: 0, location: nil, stopID: nil, isAtStop: true, isAccessible: true, heading: nil))
    }
    .padding()
}
