import SwiftUI

/// 臺鐵／高鐵班次詳細的時刻欄位：預設精簡顯示（上車站顯示抵達與發車，其他站只顯示抵達），
/// 點「顯示詳細時刻」才每站都分兩欄顯示到站與發車。
/// 高鐵班次詳細會記住上次的選擇；臺鐵班次詳細每次都從簡易時刻表開始（並隱藏上車站之前的站）。
enum RailTimeColumns {
    static let storageKey = "rail.detailedTimes"
    static let columnWidth: CGFloat = 56
}

/// 停靠站列表的標題列：左邊「停靠站」，中間切換按鈕，右邊欄位名稱
struct RailStopsHeader: View {
    let title: String
    @Binding var detailed: Bool
    var tint: Color

    var body: some View {
        // 平常依原本的字體大小排成一行；螢幕較窄或字體較大放不下時，標題與按鈕一起縮小，都不折成兩行
        ViewThatFits(in: .horizontal) {
            row(shrinks: false)
            row(shrinks: true)
        }
        .font(.caption)
        .textCase(nil)
        .padding(.leading, 34)
    }

    private func row(shrinks: Bool) -> some View {
        let minimumScale: CGFloat = shrinks ? 0.3 : 1
        return HStack(spacing: 8) {
            Text(title)
                .lineLimit(1)
                .minimumScaleFactor(minimumScale)
                .frame(maxWidth: .infinity, alignment: .leading)
            Button {
                withAnimation(.easeInOut(duration: 0.2)) { detailed.toggle() }
            } label: {
                Text(detailed ? "顯示簡易時刻" : "顯示詳細時刻")
                    .font(.caption.weight(.semibold))
                    .lineLimit(1)
                    .minimumScaleFactor(minimumScale)
                    .padding(.horizontal, 8)
                    .padding(.vertical, 3)
                    .background(Capsule().fill(tint.opacity(0.15)))
                    .foregroundStyle(tint)
            }
            .buttonStyle(.plain)
            .layoutPriority(shrinks ? 0 : 1)
            .accessibilityLabel(detailed ? "顯示簡易時刻" : "顯示每站詳細的到站與發車時間")
            .accessibilityIdentifier("rail.detailedTimes")
            // 欄位寬度固定：字體很大時縮小
            Group {
                if detailed {
                    Text("到站").frame(width: RailTimeColumns.columnWidth)
                    Text("發車").frame(width: RailTimeColumns.columnWidth)
                } else {
                    Text("時刻表").frame(width: RailTimeColumns.columnWidth)
                }
            }
            .lineLimit(1)
            .minimumScaleFactor(0.3)
        }
    }
}

/// 精簡模式的時間欄：只顯示一個時間（抵達時間；列車起站沒有抵達，顯示發車時間，不另外標字）
struct RailSimpleTimeCell<Time: View>: View {
    @ViewBuilder var time: () -> Time

    var body: some View {
        time().frame(width: RailTimeColumns.columnWidth)
    }
}

/// 精簡模式的上車站：同時顯示進站與發車。「進站」「發車」小字放在時間左側，時間仍對齊時刻表欄。
/// 上車站是列車起站時沒有抵達時間，只顯示發車。
struct RailBoardingTimeCell<Arrival: View, Departure: View>: View {
    let hasArrival: Bool
    @ViewBuilder var arrival: () -> Arrival
    @ViewBuilder var departure: () -> Departure

    var body: some View {
        Grid(alignment: .trailing, horizontalSpacing: 2, verticalSpacing: 2) {
            if hasArrival {
                GridRow {
                    label("進站")
                    arrival().frame(width: RailTimeColumns.columnWidth)
                }
            }
            GridRow {
                label("發車")
                departure().frame(width: RailTimeColumns.columnWidth)
            }
        }
        .padding(.vertical, 4)
    }

    private func label(_ text: String) -> some View {
        Text(text).font(.system(size: 10, weight: .semibold)).foregroundStyle(.secondary)
    }
}
