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

    var body: some View {
        HStack(alignment: .center, spacing: 12) {
            // 左：車種、車次、終點
            VStack(alignment: .leading, spacing: 4) {
                TrainTypeBadge(name: trip.typeName)
                    .lineLimit(1)
                    .minimumScaleFactor(0.7)
                HStack(spacing: 3) {
                    Text(trip.trainNo)
                        .font(.subheadline.weight(.semibold))
                        .monospacedDigit()
                    TripLineTag(tripLine: visibleTripLine)
                }
                if !trip.endingStation.isEmpty {
                    Text("往\(trip.endingStation)")
                        .font(.caption)
                        .foregroundStyle(.secondary)
                        .lineLimit(1)
                        .minimumScaleFactor(0.8)
                }
            }
            .frame(width: leftColumnWidth, alignment: .leading)

            // 中：發車 → 抵達、所需時間、誤點
            VStack(alignment: .leading, spacing: 6) {
                // 誤點時：原定時間劃掉、上方小字，下方紅字是誤點後的時間
                HStack(alignment: .lastTextBaseline, spacing: 6) {
                    DelayedTimeText(scheduled: trip.departureTime, delayed: trip.delayedDepartureTime,
                                    font: .title3.weight(.semibold), axis: .vertical)
                    Image(systemName: "arrow.right").font(.caption).foregroundStyle(.secondary)
                    DelayedTimeText(scheduled: trip.arrivalTime, delayed: trip.delayedArrivalTime,
                                    font: .title3.weight(.semibold), axis: .vertical)
                }
                .lineLimit(1)
                HStack(spacing: 6) {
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
                    HStack(spacing: 4) {
                        if trip.wheelchair { Image(systemName: "figure.roll") }
                        if trip.bike { Image(systemName: "bicycle") }
                        if trip.dining { Image(systemName: "fork.knife") }
                    }
                    .font(.caption2)
                    .foregroundStyle(.secondary)
                }
                .lineLimit(1)
            }

            Spacer(minLength: 8)

            // 右：票價
            VStack(alignment: .trailing, spacing: 4) {
                if let fare = trip.fare {
                    Text("$\(fare)").font(.headline).monospacedDigit()
                }
                if isNext {
                    Text("下一班").font(.caption2.weight(.bold)).foregroundStyle(.orange)
                }
            }
        }
        .padding(.vertical, 4)
        .opacity(isPast ? 0.4 : 1)
        .accessibilityElement(children: .combine)
    }
}

/// 走山線或海線的車次：車次後面的「山」「海」小標
struct TripLineTag: View {
    /// 山線、海線、成追線（只標山、海）
    let tripLine: String?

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
                .fixedSize()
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
