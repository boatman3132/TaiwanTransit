import SwiftUI

struct RailResultsView: View {
    let system: RailSystem
    let from: RailStation
    let to: RailStation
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
                                TrainTripRow(trip: trip, isPast: isPast(trip), isNext: trip.id == firstUpcomingID)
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

    /// 左欄固定寬度，讓每一列的時間欄對齊；隨動態字級放大
    @ScaledMetric(relativeTo: .subheadline) private var leftColumnWidth: CGFloat = 64

    var body: some View {
        HStack(alignment: .center, spacing: 12) {
            // 左：車種、車次、終點
            VStack(alignment: .leading, spacing: 4) {
                TrainTypeBadge(name: trip.typeName)
                    .lineLimit(1)
                    .minimumScaleFactor(0.7)
                Text(trip.trainNo)
                    .font(.subheadline.weight(.semibold))
                    .monospacedDigit()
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
                // 誤點時直接顯示誤點後的時間（紅字）
                HStack(spacing: 6) {
                    Text(trip.delayedDepartureTime ?? trip.departureTime)
                        .font(.title3.weight(.semibold)).monospacedDigit()
                        .foregroundStyle(trip.delayedDepartureTime != nil ? Color.etaRed : .primary)
                    Image(systemName: "arrow.right").font(.caption).foregroundStyle(.secondary)
                    Text(trip.delayedArrivalTime ?? trip.arrivalTime)
                        .font(.title3.weight(.semibold)).monospacedDigit()
                        .foregroundStyle(trip.delayedArrivalTime != nil ? Color.etaRed : .primary)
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

struct TrainTypeBadge: View {
    let name: String

    private var color: Color { Self.color(for: name) }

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
        if name.contains("自強") { return Color(hex: "#E2553E") }
        if name.contains("莒光") { return Color(hex: "#E8A33D") }
        if name.contains("復興") { return Color(hex: "#5B9BD5") }
        if name.contains("區間") { return Color(hex: "#2E7DC9") }
        if name.contains("高鐵") { return Color(hex: "#E36F1E") }
        return .gray
    }

    var body: some View {
        Text(name)
            .font(.caption.weight(.bold))
            .foregroundStyle(.white)
            .padding(.horizontal, 7)
            .padding(.vertical, 3)
            .background(RoundedRectangle(cornerRadius: 5).fill(color))
    }
}
