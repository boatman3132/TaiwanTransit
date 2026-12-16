import SwiftUI

/// 臺鐵班次詳細：整班車的停靠站與到站／發車時間（版面同高鐵班次詳細），
/// 標示上車站、下車站與列車目前位置。
struct TRATrainDetailView: View {
    let trip: TrainTrip
    let from: RailStation
    let to: RailStation
    let date: Date

    @Environment(AppSettings.self) private var settings
    @Environment(\.theme) private var theme
    /// 每次打開都是簡易時刻表（只從上車站開始列）；點「詳細時刻」才列出整班車並同時顯示到站與發車
    @State private var detailedTimes = false
    /// 簡易時刻表中，使用者點了「顯示上車前的 N 站」
    @State private var showsEarlierStops = false

    @State private var run: TrainRun?
    @State private var isLoading = true
    @State private var error: String?
    @State private var isDemo = false
    @State private var now = Date()

    private var stops: [TrainStop] { run?.stops ?? trip.stops }
    private var isToday: Bool { Calendar.current.isDateInToday(date) }
    private var accent: Color { TrainTypeBadge.color(for: trip.typeName) }
    private var fromIndex: Int? { stops.firstIndex { $0.stationID == from.id } }
    private var toIndex: Int? { stops.lastIndex { $0.stationID == to.id } }
    private var delay: Int { run?.live?.delayMinutes ?? trip.delayMinutes ?? 0 }
    /// 上車站的停靠月台（快到站時 TDX 才會給）
    private var platform: String? { isToday ? run?.platform : nil }
    /// 列表從第幾站開始顯示：簡易時刻表隱藏上車站之前的站
    private var firstVisibleIndex: Int {
        guard !detailedTimes, !showsEarlierStops, let f = fromIndex else { return 0 }
        return f
    }

    var body: some View {
        ScrollViewReader { proxy in
            List {
                headerSection
                stopsSection
            }
            .listStyle(.insetGrouped)
            .safeAreaInset(edge: .top, spacing: 0) {
                if isDemo {
                    DemoBanner(text: "示範資料：停靠站與時間依路網推算，非真實時刻。設定 TDX 金鑰後顯示真實停靠站。")
                        .padding(.horizontal)
                        .padding(.vertical, 6)
                        .background(.bar)
                }
            }
            .refreshable { await load() }
            .task {
                await load()
                // 列出整班車且停靠站很多時，捲到上車站附近
                if firstVisibleIndex == 0, let i = fromIndex, i > 5 {
                    try? await Task.sleep(nanoseconds: 150_000_000)
                    withAnimation { proxy.scrollTo("stop-\(i)", anchor: UnitPoint(x: 0.5, y: 0.3)) }
                }
            }
            .task {
                // 每 30 秒更新「已過站」與預估位置
                while !Task.isCancelled {
                    try? await Task.sleep(nanoseconds: 30_000_000_000)
                    now = Date()
                }
            }
        }
        .navigationTitle("\(trip.trainNo) 車次")
        .navigationBarTitleDisplayMode(.inline)
    }

    // MARK: Sections

    private var headerSection: some View {
        Section {
            HStack(spacing: 14) {
                let typeStyle = TrainTypeBadge.style(for: trip.typeName)
                Text(TrainTypeBadge.shortName(for: trip.typeName))
                    .font(.system(size: 24, weight: .medium))
                    .foregroundStyle(typeStyle.foreground)
                    .frame(width: 52, height: 52)
                    .background(Circle().fill(typeStyle.background))
                    .overlay {
                        if let border = typeStyle.border { Circle().strokeBorder(border, lineWidth: 1.5) }
                    }
                VStack(alignment: .leading, spacing: 3) {
                    HStack(spacing: 6) {
                        Text("\(trip.trainNo) 車次").font(.title3.bold())
                        if let line = trip.tripLine {
                            Text(line)
                                .font(.caption.weight(.semibold))
                                .padding(.horizontal, 6).padding(.vertical, 2)
                                .background(Capsule().fill(theme.accent.opacity(0.15)))
                                .foregroundStyle(theme.accent)
                        }
                        // 誤點時不另外標示晚幾分（時間已改成誤點後的時間並依晚幾分鐘上色）
                        if isToday, delay <= 0, run?.live != nil || trip.delayMinutes != nil {
                            Text("準點")
                                .font(.caption2.weight(.semibold))
                                .foregroundStyle(.white)
                                .padding(.horizontal, 6).padding(.vertical, 2)
                                .background(Capsule().fill(delay > 0 ? Color.etaRed : Color(hex: "#3BA57A")))
                        }
                    }
                    Text(routeTitle).font(.subheadline).foregroundStyle(.secondary)
                    HStack(spacing: 8) {
                        Text(Fmt.displayDate(date))
                        if trip.wheelchair { Image(systemName: "figure.roll").accessibilityLabel("無障礙") }
                        if trip.bike { Image(systemName: "bicycle").accessibilityLabel("可攜自行車") }
                        if trip.dining { Image(systemName: "fork.knife").accessibilityLabel("餐車") }
                    }
                    .font(.caption)
                    .foregroundStyle(.secondary)
                }
            }
            .padding(.vertical, 4)

            // 這趟乘車：上車 → 下車
            HStack(spacing: 8) {
                VStack(alignment: .leading, spacing: 2) {
                    Text(from.name).font(.subheadline.weight(.semibold))
                    timeText(trip.departureTime)
                    if let platform { platformChip(platform) }
                }
                Image(systemName: "arrow.right").foregroundStyle(.secondary)
                VStack(alignment: .leading, spacing: 2) {
                    Text(to.name).font(.subheadline.weight(.semibold))
                    timeText(rideArrival)
                }
                Spacer()
                VStack(alignment: .trailing, spacing: 2) {
                    if let d = rideDuration { Text(Fmt.duration(minutes: d)).font(.subheadline) }
                    if let fare = trip.fare { Text("$\(fare)").font(.subheadline.weight(.semibold)).monospacedDigit() }
                }
                .foregroundStyle(.secondary)
            }
            .accessibilityElement(children: .combine)

            if let note = trip.note {
                Text(note).font(.footnote).foregroundStyle(.secondary)
            }
        }
    }

    private var stopsSection: some View {
        Section {
            if stops.isEmpty && isLoading {
                LoadingStateView(text: "載入停靠站…").listRowSeparator(.hidden)
            } else if stops.isEmpty, let error {
                ErrorStateView(message: error) { Task { await load() } }.listRowSeparator(.hidden)
            } else {
                if firstVisibleIndex > 0 {
                    Button {
                        withAnimation(.easeInOut(duration: 0.2)) { showsEarlierStops = true }
                    } label: {
                        Label("顯示上車前的 \(firstVisibleIndex) 站", systemImage: "chevron.up")
                            .font(.footnote.weight(.semibold))
                            .foregroundStyle(theme.accent)
                            .frame(maxWidth: .infinity, alignment: .leading)
                    }
                    .buttonStyle(.plain)
                    .padding(.leading, 34)
                    .listRowSeparator(.hidden)
                    .accessibilityIdentifier("train.showEarlierStops")
                }
                ForEach(Array(stops.enumerated()).dropFirst(firstVisibleIndex), id: \.offset) { index, stop in
                    stationRow(stop, index: index)
                        .id("stop-\(index)")
                        .listRowInsets(EdgeInsets(top: 0, leading: 16, bottom: 0, trailing: 16))
                        .listRowSeparator(.hidden)
                }
                if isLoading {
                    HStack { Spacer(); ProgressView(); Spacer() }.listRowSeparator(.hidden)
                }
            }
        } header: {
            RailStopsHeader(title: "停靠站 \(stops.isEmpty ? "" : "（\(stops.count) 站）")",
                            detailed: $detailedTimes, tint: theme.accent)
        }
    }

    // MARK: Row

    private func stationRow(_ stop: TrainStop, index: Int) -> some View {
        let isFrom = index == fromIndex
        let isTo = index == toIndex
        let inRide = (fromIndex ?? 0) <= index && index <= (toIndex ?? stops.count - 1)
        let passed = isPassed(index)
        return HStack(spacing: 10) {
            VStack(spacing: 0) {
                Rectangle().fill(index == firstVisibleIndex ? Color.clear : accent.opacity(lineOpacity(index - 1, index)))
                    .frame(width: 3)
                Circle()
                    .fill(isFrom || isTo ? accent : Color(uiColor: .systemBackground))
                    .frame(width: 14, height: 14)
                    .overlay(Circle().strokeBorder(inRide ? accent : accent.opacity(0.45), lineWidth: 3))
                Rectangle().fill(index == stops.count - 1 ? Color.clear : accent.opacity(lineOpacity(index, index + 1)))
                    .frame(width: 3)
            }
            .frame(width: 24)

            VStack(alignment: .leading, spacing: 2) {
                HStack(spacing: 6) {
                    Text(stop.name)
                        .font(.system(size: 17, weight: isFrom || isTo ? .bold : .regular))
                        .foregroundStyle(inRide ? .primary : .secondary)
                    // 臺北  1A 月台  上車
                    if isFrom, let platform { platformChip(platform) }
                    if isFrom { roleChip("上車") }
                    if isTo { roleChip("下車") }
                }
                if let sub = subtitle(for: stop, index: index, passed: passed) {
                    Text(sub.text).font(.caption2).foregroundStyle(sub.highlight ? Color.etaRed : .secondary)
                }
            }
            .frame(maxWidth: .infinity, alignment: .leading)

            // 起站不顯示到站、終點站不顯示發車（TDX 兩者給相同時間）
            // 誤點時：列車還沒開到的站直接顯示誤點後的時間（紅字）
            let arrival = index == 0 ? nil : stop.arrival
            let departure = index == stops.count - 1 ? nil : stop.departure
            let late = showsDelay(at: index, passed: passed)
            if detailedTimes {
                ForEach(Array([arrival, departure].enumerated()), id: \.offset) { _, time in
                    stopTimeText(time, late: late).frame(width: RailTimeColumns.columnWidth)
                }
            } else if isFrom {
                // 上車站：抵達與發車都顯示
                RailBoardingTimeCell(hasArrival: arrival != nil) {
                    stopTimeText(arrival, late: late)
                } departure: {
                    stopTimeText(departure, late: late)
                }
            } else {
                // 其他站只顯示抵達；列車起站沒有抵達時間，改顯示發車時間
                RailSimpleTimeCell {
                    stopTimeText(arrival ?? departure, late: late)
                }
            }
        }
        .font(.system(size: 16, design: .monospaced))
        .frame(minHeight: 54)
        .opacity(passed ? 0.45 : 1)
        // 列車圖示畫在站與站之間的線上（不蓋在站的圓圈上），中心對齊兩列的交界：
        // 列表的下一列會蓋住超出本列的部分，所以前一站這列畫上半、下一站那列畫下半，兩半剛好接成一個圖示。
        // 圖示不跟著已開過的站變淡。
        .overlay(alignment: .bottomLeading) {
            if trainGap == index { trainMarkerHalf(top: true) }
        }
        .overlay(alignment: .topLeading) {
            // 前一站被隱藏時上半不會畫出來，下半也不畫
            if let g = trainGap, g + 1 == index, index > firstVisibleIndex { trainMarkerHalf(top: false) }
        }
        .background(isFrom || isTo ? accent.opacity(0.08) : Color.clear)
        .accessibilityElement(children: .combine)
        .accessibilityIdentifier("train.stop.\(stop.stationID)")
    }

    /// 停靠站的時間：誤點時原定時間劃掉（上方小字），下方是誤點後的時間（依晚幾分鐘上色）
    @ViewBuilder
    private func stopTimeText(_ time: String?, late: Bool) -> some View {
        if let time {
            DelayedTimeText(scheduled: time, delayed: late ? TrainTrip.shift(time, by: delay) : nil,
                            font: .system(size: 16, design: .monospaced),
                            scheduledFont: .system(size: 11, design: .monospaced), axis: .vertical,
                            alignment: .center)
        } else {
            Text("—").foregroundStyle(.tertiary)
        }
    }

    private static let trainMarkerSize: CGFloat = 20

    /// 列車圖示的上半或下半（裁切），水平置中在時間軸上
    private func trainMarkerHalf(top: Bool) -> some View {
        trainMarker
            .frame(height: Self.trainMarkerSize / 2, alignment: top ? .top : .bottom)
            .clipped()
            .padding(.leading, (24 - Self.trainMarkerSize) / 2)
    }

    private var trainMarker: some View {
        Image(systemName: "train.side.front.car")
            .font(.system(size: 10, weight: .bold))
            .foregroundStyle(.white)
            .frame(width: Self.trainMarkerSize, height: Self.trainMarkerSize)
            .background(Circle().fill(Color.etaRed))
            .accessibilityHidden(true)
    }

    private func roleChip(_ text: String) -> some View {
        Text(text).font(.caption2.weight(.bold)).foregroundStyle(.white)
            .padding(.horizontal, 5).padding(.vertical, 1)
            .background(Capsule().fill(accent))
    }

    /// 上車月台，例如「1A 月台」
    private func platformChip(_ platform: String) -> some View {
        Text("\(platform) 月台")
            .font(.caption2.weight(.bold))
            .foregroundStyle(accent)
            .padding(.horizontal, 5).padding(.vertical, 1)
            .overlay(Capsule().strokeBorder(accent, lineWidth: 1))
            .fixedSize()
            .accessibilityIdentifier("train.platform")
    }

    private func lineOpacity(_ a: Int, _ b: Int) -> Double {
        guard let f = fromIndex, let t = toIndex else { return 0.5 }
        return (a >= f && b <= t) ? 0.85 : 0.3
    }

    /// 今天有誤點、且列車還沒開到這站：時間改顯示誤點後的時間
    private func showsDelay(at index: Int, passed: Bool) -> Bool {
        isToday && delay > 0 && !passed && index >= (trainIndex ?? 0)
    }

    /// 上方「上車 → 下車」的時間：今天有誤點就把原定時間劃掉（上方小字），下方顯示誤點後的時間（依晚幾分鐘上色）
    private func timeText(_ time: String) -> some View {
        DelayedTimeText(scheduled: time, delayed: isToday ? TrainTrip.shift(time, by: delay) : nil,
                        font: .title3.weight(.semibold), axis: .vertical)
            .fixedSize()
    }

    /// 站名下方的說明：上車後多久抵達（只顯示時間長度）
    private func subtitle(for stop: TrainStop, index: Int, passed: Bool) -> (text: String, highlight: Bool)? {
        guard let t = stop.time.flatMap(Fmt.minutes(ofDay:)) else { return nil }
        guard let f = fromIndex, index != f,
              let origin = stops[f].time.flatMap(Fmt.minutes(ofDay:)) else { return nil }
        let arr = (stop.arrival ?? stop.departure).flatMap(Fmt.minutes(ofDay:)) ?? t
        var diff = arr - origin
        if diff < -720 { diff += 1440 }
        // 上車後多久抵達：只顯示時間長度（例如「1 小時 20 分」「15 分」）
        if diff > 0 { return (Fmt.duration(minutes: diff), false) }
        if diff < 0 { return ("上車前 \(Fmt.duration(minutes: -diff))", false) }
        return nil
    }

    // MARK: 位置

    /// 依時間（今天）判斷這站是否已開過；有即時位置時以即時位置為準
    private func isPassed(_ index: Int) -> Bool {
        guard isToday else { return false }
        if let live = run?.live, let li = stops.firstIndex(where: { $0.stationID == live.stationID }) {
            return index < li || (index == li && live.status == 2)
        }
        guard let nowMin = Fmt.minutes(ofDay: Fmt.time(now)),
              let t = stops[index].time.flatMap(Fmt.minutes(ofDay:)) else { return false }
        return t + delay < nowMin
    }

    /// 列車圖示所在的區間：第 g 站與第 g+1 站之間的線上。
    /// 即時位置「已離站」→ 該站之後的區間；「進站中」「停靠中」→ 該站之前的區間（剛從前一站開過來）。
    /// 沒有即時位置時依時刻推算：最後開過的站之後的區間。
    private var trainGap: Int? {
        guard isToday, stops.count >= 2 else { return nil }
        let lastGap = stops.count - 2
        if let live = run?.live, let li = stops.firstIndex(where: { $0.stationID == live.stationID }) {
            let gap = live.status == 2 ? li : li - 1
            return min(max(gap, 0), lastGap)
        }
        guard let i = trainIndex else { return nil }
        return min(i, lastGap)
    }

    /// 列車目前所在（或剛離開）的車站
    private var trainIndex: Int? {
        guard isToday else { return nil }
        if let live = run?.live { return stops.firstIndex { $0.stationID == live.stationID } }
        guard let nowMin = Fmt.minutes(ofDay: Fmt.time(now)),
              let first = stops.first?.time.flatMap(Fmt.minutes(ofDay:)),
              let last = (stops.last?.arrival ?? stops.last?.time).flatMap(Fmt.minutes(ofDay:)),
              first <= nowMin, nowMin <= last + delay else { return nil }
        return stops.lastIndex { ($0.arrival ?? $0.departure).flatMap(Fmt.minutes(ofDay:)).map { $0 + delay <= nowMin } ?? false }
    }

    /// 下車站的抵達時間：從車站時刻表點進來的班次沒有附抵達時間，改用停靠站資料
    private var rideArrival: String {
        if !trip.arrivalTime.isEmpty { return trip.arrivalTime }
        guard let i = toIndex else { return "—" }
        return stops[i].arrival ?? stops[i].departure ?? "—"
    }

    private var rideDuration: Int? {
        if let d = trip.durationMinutes { return d }
        guard let d = Fmt.minutes(ofDay: trip.departureTime), let a = Fmt.minutes(ofDay: rideArrival) else { return nil }
        return a >= d ? a - d : a + 1440 - d
    }

    private var routeTitle: String {
        let start = trip.startingStation?.nonEmpty ?? stops.first?.name ?? from.name
        let end = trip.endingStation.nonEmpty ?? stops.last?.name ?? to.name
        return "\(start) → \(end)・\(trip.typeName)"
    }

    // MARK: Load

    private func load() async {
        let provider = RailProviders.provider(for: .tra, demo: !settings.tdxConfigured)
        isDemo = provider.isDemo
        isLoading = true
        defer { isLoading = false }
        do {
            run = try await provider.trainRun(for: trip, from: from, to: to, date: date)
            error = nil
            now = Date()
        } catch where !error.isCancellation {
            self.error = error.userMessage
        } catch {}
    }
}

/// 從高鐵起訖站查詢結果進入班次詳細：載入當天班表後顯示該車次的停靠站。
struct THSRTrainLoaderView: View {
    let trainNo: String
    let stationID: String
    let date: Date

    @Environment(AppSettings.self) private var settings
    @State private var train: THSRTrain?
    @State private var error: String?

    var body: some View {
        Group {
            if let train {
                THSRTrainDetailView(train: train, stationID: stationID, date: date)
            } else if let error {
                ErrorStateView(message: error) { Task { await load() } }
                    .navigationTitle("\(trainNo) 車次")
            } else {
                LoadingStateView(text: "載入停靠站…")
                    .navigationTitle("\(trainNo) 車次")
            }
        }
        .navigationBarTitleDisplayMode(.inline)
        .task { await load() }
    }

    private func load() async {
        let provider = THSRTimetableProviders.provider(demo: !settings.tdxConfigured)
        do {
            let trains = try await THSRTimetableCache.shared.trains(on: date, using: provider)
            if let t = trains.first(where: { $0.trainNo == trainNo }) {
                train = t
                error = nil
            } else {
                error = "找不到 \(trainNo) 車次的停靠站資料"
            }
        } catch where !error.isCancellation {
            self.error = error.userMessage
        } catch {}
    }
}
