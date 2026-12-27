import SwiftUI

struct RailResultsView: View {
    let system: RailSystem
    let from: RailStation
    let to: RailStation
    /// 起訖站之間會經過山海線區段才在車次後面標「山」「海」（例如臺北－基隆不標）
    private var showsTripLine: Bool { system == .tra && TRAMountainSeaSection.passes(from: from.id, to: to.id) }
    let date: Date

    @Environment(AppSettings.self) private var settings
    @Environment(AppRouter.self) private var router
    @Environment(\.theme) private var theme

    @State private var trips: [TrainTrip] = []
    @State private var isLoading = true
    @State private var error: String?
    @State private var filter = 0
    @State private var isDemo = false

    private var isToday: Bool { Fmt.apiDate(date) == Fmt.apiDate(Date()) }

    private var filtered: [TrainTrip] {
        switch filter {
        case 1: return trips.filter(\.isReserved)
        case 2: return trips.filter { !$0.isReserved }
        default: return trips
        }
    }

    /// 選定時間之後的第一班
    private var firstUpcomingID: String? {
        guard let target = Fmt.minutes(ofDay: Fmt.time(date)) else { return nil }
        return filtered.first { (Fmt.minutes(ofDay: $0.departureTime) ?? 0) >= target }?.id
    }

    var body: some View {
        ScrollViewReader { proxy in
            List {
                Section {
                    VStack(alignment: .leading, spacing: 8) {
                        HStack(spacing: 8) {
                            Text(from.name).font(.title2.bold())
                            Image(systemName: "arrow.right").foregroundStyle(.secondary)
                            Text(to.name).font(.title2.bold())
                        }
                        Text(Fmt.displayDate(date)).font(.subheadline).foregroundStyle(.secondary)
                        if system == .tra {
                            Picker("車種", selection: $filter) {
                                Text("全部").tag(0)
                                Text("對號").tag(1)
                                Text("非對號").tag(2)
                            }
                            .pickerStyle(.segmented)
                        }
                    }
                }

                if isLoading {
                    LoadingStateView(text: "查詢班次…").listRowSeparator(.hidden)
                } else if let error {
                    ErrorStateView(message: error) { Task { await load() } }.listRowSeparator(.hidden)
                } else if filtered.isEmpty {
                    EmptyStateView(systemImage: "train.side.front.car", title: "查無班次").listRowSeparator(.hidden)
                } else {
                    Section("\(filtered.count) 班") {
                        ForEach(filtered) { trip in
                            // 點班次看停靠站
                            Button {
                                router.push(.railTrain(system, trip, from: from, to: to, date: date))
                            } label: {
                                TrainTripRow(trip: trip, isPast: isPast(trip), isNext: trip.id == firstUpcomingID,
                                             showsTripLine: showsTripLine)
                                    .contentShape(Rectangle())
                            }
                            .buttonStyle(.plain)
                            .accessibilityIdentifier("train.\(trip.trainNo)")
                            .id(trip.id)
                        }
                    }
                }
            }
            .listStyle(.insetGrouped)
            .safeAreaInset(edge: .top, spacing: 0) {
                // 示範資料提示固定在頂端，捲動時也看得到
                if isDemo {
                    DemoBanner()
                        .padding(.horizontal)
                        .padding(.vertical, 6)
                        .background(.bar)
                }
            }
            .refreshable { await load() }
            .task {
                await load()
                if let id = firstUpcomingID {
                    try? await Task.sleep(nanoseconds: 200_000_000)
                    withAnimation { proxy.scrollTo(id, anchor: .top) }
                }
            }
        }
        .navigationTitle("\(system.displayName)時刻")
        .navigationBarTitleDisplayMode(.inline)
    }

    private func isPast(_ trip: TrainTrip) -> Bool {
        guard isToday, let dep = Fmt.minutes(ofDay: trip.departureTime), let now = Fmt.minutes(ofDay: Fmt.time(Date())) else { return false }
        return dep < now
    }

    private func load() async {
        let provider = RailProviders.provider(for: system, demo: !settings.tdxConfigured)
        isDemo = provider.isDemo
        isLoading = trips.isEmpty
        defer { isLoading = false }
        do {
            trips = try await provider.trips(from: from, to: to, date: date)
            error = nil
        } catch where !error.isCancellation {
            self.error = error.userMessage
        } catch {}
    }
}

struct TrainTripRow: View {
    let trip: TrainTrip
    let isPast: Bool
    let isNext: Bool
    /// 查詢的起訖站之間會經過山海線區段（竹南－彰化）時才標「山」「海」
    var showsTripLine = true

    private var visibleTripLine: String? { showsTripLine ? trip.tripLine : nil }

    /// 左欄固定寬度，讓每一列的時間欄對齊；隨動態字級放大
    @ScaledMetric(relativeTo: .subheadline) private var leftColumnWidth: CGFloat = 64
    /// 車種、時間、票價排成一列需要的寬度（票價以「$1,350」計）；隨動態字級放大
    @ScaledMetric(relativeTo: .title3) private var oneLineWidth = TrainTripRow.oneLineWidth
    static let oneLineWidth: CGFloat = 302
    @Environment(\.dynamicTypeSize) private var typeSize

    var body: some View {
        ViewThatFits(in: .horizontal) {
            // 用固定的寬度判斷放不放得下（不看這一列的內容），整份清單的排法才會一致
            oneLine.frame(idealWidth: oneLineWidth, maxWidth: .infinity)
            // 大字級放不下：時間自己一行，才不會被截成「21:…」
            stacked
        }
        .padding(.vertical, 4)
        .opacity(isPast ? 0.4 : 1)
        .accessibilityElement(children: .combine)
    }

    /// 一般排法：車種在左、時間在中間、票價在右
    private var oneLine: some View {
        HStack(alignment: .center, spacing: 12) {
            // 左：車種、車次、終點
            VStack(alignment: .leading, spacing: 4) {
                typeBadge
                    .lineLimit(1)
                    .minimumScaleFactor(0.7)
                HStack(spacing: 3) {
                    trainNumber
                    TripLineTag(tripLine: visibleTripLine)
                }
                destination
                    .lineLimit(1)
                    .minimumScaleFactor(0.8)
            }
            .frame(width: leftColumnWidth, alignment: .leading)

            // 中：發車 → 抵達、所需時間、誤點
            VStack(alignment: .leading, spacing: 6) {
                times
                HStack(spacing: 6) {
                    duration
                    amenities
                }
            }

            Spacer(minLength: 8)

            // 右：票價
            VStack(alignment: .trailing, spacing: 4) {
                fare
                nextMark
            }
        }
    }

    /// 大字級的排法：車種、車次、終點與票價在上，時間單獨一行，所需時間在下。
    /// 輔助使用的超大字級連這樣都排不下，上下兩行再各自折成兩行
    private var stacked: some View {
        VStack(alignment: .leading, spacing: 6) {
            Group {
                if typeSize.isAccessibilitySize {
                    ShrinkingRow(alignment: .firstTextBaseline, spacing: 6, pinsLast: false) {
                        typeBadge
                        trainNumber
                        TripLineTag(tripLine: visibleTripLine, shrinks: true)
                    }
                    ShrinkingRow(alignment: .firstTextBaseline, spacing: 6, pinsLast: trip.fare != nil) {
                        destination
                        fare
                    }
                } else {
                    ShrinkingRow(alignment: .firstTextBaseline, spacing: 6, pinsLast: trip.fare != nil) {
                        typeBadge
                        trainNumber
                        TripLineTag(tripLine: visibleTripLine, shrinks: true)
                        destination
                        fare
                    }
                }
            }
            .lineLimit(1)
            .minimumScaleFactor(0.4)
            times.minimumScaleFactor(0.6)
            if typeSize.isAccessibilitySize {
                HStack(spacing: 6) { duration }
                if isNext || trip.wheelchair || trip.bike || trip.dining {
                    HStack(spacing: 6) {
                        amenities
                        Spacer(minLength: 0)
                        nextMark
                    }
                }
            } else {
                HStack(spacing: 6) {
                    duration
                    amenities
                    Spacer(minLength: 0)
                    nextMark
                }
            }
        }
    }

    private var typeBadge: some View { TrainTypeBadge(name: trip.typeName) }

    private var trainNumber: some View {
        Text(trip.trainNo)
            .font(.subheadline.weight(.semibold))
            .monospacedDigit()
    }

    @ViewBuilder
    private var destination: some View {
        if !trip.endingStation.isEmpty {
            Text("往\(trip.endingStation)")
                .font(.caption)
                .foregroundStyle(.secondary)
        }
    }

    /// 發車 → 抵達。誤點時：原定時間劃掉、上方小字，下方紅字是誤點後的時間
    private var times: some View {
        HStack(alignment: .lastTextBaseline, spacing: 6) {
            DelayedTimeText(scheduled: trip.departureTime, delayed: trip.delayedDepartureTime,
                            font: .title3.weight(.semibold), axis: .vertical)
            Image(systemName: "arrow.right").font(.caption).foregroundStyle(.secondary)
            DelayedTimeText(scheduled: trip.arrivalTime, delayed: trip.delayedArrivalTime,
                            font: .title3.weight(.semibold), axis: .vertical)
        }
        .lineLimit(1)
    }

    /// 所需時間、準點
    @ViewBuilder
    private var duration: some View {
        Group {
            if let d = trip.durationMinutes {
                Text(Fmt.duration(minutes: d)).font(.caption).foregroundStyle(.secondary)
            }
            if let delay = trip.delayText {
                Text(delay)
                    .font(.caption2.weight(.semibold))
                    .foregroundStyle(.white)
                    .padding(.horizontal, 6)
                    .padding(.vertical, 2)
                    .background(Capsule().fill((trip.delayMinutes ?? 0) > 0 ? Color.etaRed : Color(hex: "#3BA57A")))
            }
        }
        .lineLimit(1)
        .minimumScaleFactor(0.7)
    }

    /// 無障礙、可攜自行車、餐車
    private var amenities: some View {
        HStack(spacing: 4) {
            if trip.wheelchair { Image(systemName: "figure.roll") }
            if trip.bike { Image(systemName: "bicycle") }
            if trip.dining { Image(systemName: "fork.knife") }
        }
        .font(.caption2)
        .foregroundStyle(.secondary)
    }

    @ViewBuilder
    private var fare: some View {
        if let fare = trip.fare {
            Text("$\(fare)").font(.headline).monospacedDigit().lineLimit(1)
        }
    }

    @ViewBuilder
    private var nextMark: some View {
        if isNext {
            Text("下一班").font(.caption2.weight(.bold)).foregroundStyle(.orange).lineLimit(1)
        }
    }
}

/// 排成一行的文字：放不下時整行等比例縮小，不會只擠扁其中一個。高度維持原來的，左右兩欄的列高才會一致。
/// 裡面的文字要設 `lineLimit(1)` 與 `minimumScaleFactor`
struct ShrinkingRow: Layout {
    var alignment: VerticalAlignment = .center
    var spacing: CGFloat
    /// 最後一個靠右對齊
    var pinsLast: Bool

    /// 不縮小時的寬度，以及對齊線上方、下方的高度
    struct Ideal {
        var widths: [CGFloat]
        var above: CGFloat
        var below: CGFloat
    }

    func makeCache(subviews: Subviews) -> Ideal {
        let items = subviews.map { $0.dimensions(in: .unspecified) }
        return Ideal(widths: items.map(\.width), above: items.map { $0[alignment] }.max() ?? 0,
                     below: items.map { $0.height - $0[alignment] }.max() ?? 0)
    }

    func sizeThatFits(proposal: ProposedViewSize, subviews: Subviews, cache: inout Ideal) -> CGSize {
        let ideal = cache.widths.reduce(0, +) + gaps(subviews.count)
        let width = proposal.width.map { pinsLast ? $0 : min($0, ideal) } ?? ideal
        return CGSize(width: width, height: cache.above + cache.below)
    }

    func placeSubviews(in bounds: CGRect, proposal: ProposedViewSize, subviews: Subviews, cache: inout Ideal) {
        let scale = Self.scale(widths: cache.widths, gaps: gaps(subviews.count), available: bounds.width)
        let proposals = cache.widths.map { ProposedViewSize(width: $0 * scale, height: nil) }
        let items = zip(subviews, proposals).map { $0.dimensions(in: $1) }
        // 縮小後在原本的高度裡上下置中
        let above = items.map { $0[alignment] }.max() ?? 0
        let below = items.map { $0.height - $0[alignment] }.max() ?? 0
        let line = bounds.midY + (above - below) / 2
        var x = bounds.minX
        for (i, item) in items.enumerated() {
            if pinsLast, i == items.count - 1 { x = max(x, bounds.maxX - item.width) }
            subviews[i].place(at: CGPoint(x: x, y: line - item[alignment]), proposal: proposals[i])
            x += item.width + spacing
        }
    }

    private func gaps(_ count: Int) -> CGFloat { spacing * CGFloat(max(0, count - 1)) }

    /// 要縮小成幾倍才放得下（放得下時是 1）
    static func scale(widths: [CGFloat], gaps: CGFloat, available: CGFloat) -> CGFloat {
        let total = widths.reduce(0, +)
        guard total > 0, total + gaps > available else { return 1 }
        return max(0, available - gaps) / total
    }
}

/// 走山線或海線的車次：車次後面的「山」「海」小標
struct TripLineTag: View {
    /// 山線、海線、成追線（只標山、海）
    let tripLine: String?
    /// 放在 `ShrinkingRow` 裡時跟著整行縮小
    var shrinks = false

    static func shortName(_ tripLine: String?) -> String? {
        switch tripLine {
        case "山線": return "山"
        case "海線": return "海"
        default: return nil
        }
    }

    static let mountainColor = Color(hex: "#3F8A4A")
    static let seaColor = Color(hex: "#2A78B8")

    var body: some View {
        if let short = Self.shortName(tripLine) {
            let color = short == "山" ? Self.mountainColor : Self.seaColor
            Text(short)
                .font(.caption2.weight(.bold))
                .foregroundStyle(color)
                .padding(.horizontal, 3).padding(.vertical, 1)
                .overlay(RoundedRectangle(cornerRadius: 3).strokeBorder(color, lineWidth: 1))
                .fixedSize(horizontal: !shrinks, vertical: !shrinks)
                .accessibilityLabel(tripLine ?? short)
        }
    }
}

struct TrainTypeBadge: View {
    let name: String

    /// 車種標籤的配色（所有顯示車次的地方共用）
    struct Style {
        let background: Color
        let foreground: Color
        /// 白底標籤加細黑框，放在白色畫面上才看得出邊界
        let border: Color?
    }

    /// 自強號（EMU3000 以外）的橘色
    static let tzeChiangOrange = Color(red: 234 / 255, green: 116 / 255, blue: 60 / 255)

    static func isEMU3000(_ name: String) -> Bool { name.contains("自強") && name.contains("3000") }

    static func style(for name: String) -> Style {
        if isEMU3000(name) { return Style(background: .white, foreground: .black, border: .black) }
        return Style(background: color(for: name), foreground: .white, border: nil)
    }

    /// 班次詳細頁圓章上的單字（區、快、自、莒…）
    static func shortName(for name: String) -> String {
        if name.contains("區間快") { return "快" }
        if name.contains("普悠瑪") { return "普" }
        if name.contains("太魯閣") { return "太" }
        return name.first.map(String.init) ?? "車"
    }

    static func color(for name: String) -> Color {
        if name.contains("普悠瑪") { return Color(hex: "#C8102E") }
        if name.contains("太魯閣") { return Color(hex: "#8E3A80") }
        // 自強3000 的標籤是白底黑字（見 `style(for:)`）；時刻表的路線、標記等需要有色的地方用黑色
        if isEMU3000(name) { return .black }
        if name.contains("自強") { return tzeChiangOrange }
        if name.contains("莒光") { return Color(hex: "#E8A33D") }
        if name.contains("復興") { return Color(hex: "#5B9BD5") }
        if name.contains("區間") { return Color(hex: "#2E7DC9") }
        if name.contains("高鐵") { return Color(hex: "#E36F1E") }
        return .gray
    }

    var body: some View {
        let style = Self.style(for: name)
        Text(name)
            .font(.caption.weight(.bold))
            .foregroundStyle(style.foreground)
            .padding(.horizontal, 7)
            .padding(.vertical, 3)
            .background(RoundedRectangle(cornerRadius: 5).fill(style.background))
            .overlay {
                if let border = style.border { RoundedRectangle(cornerRadius: 5).strokeBorder(border, lineWidth: 1) }
            }
    }
}
