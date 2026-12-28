import SwiftUI

/// 到站時間膠囊：進站中（紅）、將到站（綠）、N 分（灰）、未發車（淡灰）；
/// 還沒發車但時刻表推算得出來時，寫「尚未發車」「預估 N 分」兩行，N 是倒數幾分鐘到站。
/// 平常不一定會開的班次（`marksUnsure`）小字改成「不一定開」，外框改成虛線。
struct ETAPill: View {
    let state: ArrivalState?
    var compact = false
    /// 語音朗讀時加在前面的文字（兩欄並列時的路線名稱）
    var spokenPrefix = ""
    /// 標出平常不一定會開的班次
    var marksUnsure = false
    @Environment(\.theme) private var theme

    var body: some View {
        if state?.scheduledValue != nil {
            // 推算的倒數會自己往下數。所有膠囊都在同一個時刻一起更新：資料沒變的列不會重畫，
            // 各列各自看時間的話，前面的站會停在舊的分鐘數，看起來比後面的站還晚到。
            TimelineView(.periodic(from: Self.clockOrigin, by: 10)) { context in
                pill(now: context.date)
            }
        } else {
            pill(now: Date())
        }
    }

    private static let clockOrigin = Date(timeIntervalSinceReferenceDate: 0)

    private func pill(now: Date) -> some View {
        let d = (state ?? .unknown).display(now: now, marksUnsure: marksUnsure)
        let color = tint(for: d.tone)
        return HStack(alignment: .firstTextBaseline, spacing: 1) {
            if state == nil {
                ProgressView().controlSize(.mini)
            } else if let note = d.note {
                // 推算的時間：上面小字「尚未發車」、下面大一點的「預估12分」，和官方即時資料分開
                VStack(spacing: -1) {
                    Text(note)
                        .font(.system(size: compact ? 8 : 9, weight: .medium))
                        .opacity(0.8)
                    Text(d.text)
                        .font(.system(size: compact ? 11 : 13, weight: .semibold))
                        .monospacedDigit()
                }
                .lineLimit(1)
                .minimumScaleFactor(0.8)
                .padding(.horizontal, 5)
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
        .overlay(Capsule().strokeBorder(color.opacity(d.tone == .inactive ? 0.6 : 0.95), style: StrokeStyle(lineWidth: 1.6, dash: d.isUnsure ? [4, 3] : [])))
        .accessibilityElement(children: .ignore)
        .accessibilityLabel(spokenPrefix + (state?.spokenText(now: now, marksUnsure: marksUnsure) ?? "載入中"))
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
        ETAPill(state: .scheduled(ScheduledArrival(departure: Date() + 600, arrival: Date() + 900, origin: "內湖")))
        ETAPill(state: .notOperating, compact: true)
        ETAPill(state: nil)
        PlateBadge(vehicle: BusVehicle(plate: "863-FR", direction: 0, location: nil, stopID: nil, isAtStop: true, isAccessible: true, heading: nil))
    }
    .padding()
}
