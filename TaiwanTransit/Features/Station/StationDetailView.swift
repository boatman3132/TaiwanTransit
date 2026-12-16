import SwiftUI
import MapKit

/// 站牌詳細：此站所有路線的到站時間。
struct StationDetailView: View {
    enum Input: Hashable {
        case station(NearbyStation)
        case lookup(name: String, point: GeoPoint, source: BusSource)
    }

    let input: Input
    @Environment(AppSettings.self) private var settings
    @Environment(ReminderManager.self) private var reminders
    @Environment(LocationManager.self) private var location
    @Environment(\.theme) private var theme

    /// 離開 App 再回來的次數：每次回來都立刻重新查詢
    @State private var foregroundCount = 0
    @State private var station: NearbyStation?
    @State private var arrivals: [ArrivalKey: ArrivalState] = [:]
    @State private var error: String?
    @State private var countdown = 0
    @State private var lastUpdated: Date?
    @State private var sortByTime = true
    /// 只顯示某個行進方向（nil＝預設第一個方向；DirectionFilterBar.allID＝全部方向）
    @State private var directionFilter: String?

    var body: some View {
        Group {
            if let station {
                List {
                    Section {
                        Map(initialPosition: .region(MKCoordinateRegion(center: station.location.coordinate, latitudinalMeters: 350, longitudinalMeters: 350)),
                            interactionModes: []) {
                            Marker(station.name, systemImage: "bus.fill", coordinate: station.location.coordinate)
                                .tint(theme.accent)
                            UserLocationMapContent(location: location)
                        }
                        .frame(height: 140)
                        .listRowInsets(EdgeInsets())
                        HStack {
                            Label("\(station.signCount) 個站牌・\(station.stops.count) 條路線", systemImage: "signpost.right")
                            Spacer()
                            if station.distance > 0 { DistanceChip(meters: station.distance) }
                        }
                        .font(.footnote)
                        .foregroundStyle(.secondary)
                    }
                    let groups = StationDirectionGrouping.group(station.stops)
                    let showGroups = groups.count > 1
                    // 同方向再依下一站細分；只有一個方向、下一站也都相同時不分段
                    let singleSplit = showGroups ? [] : StationDirectionGrouping.byNextStop(groups.first?.stops ?? station.stops)
                    let showSections = showGroups || singleSplit.count > 1
                    let activeDirection = DirectionFilterBar.resolve(directionFilter, in: groups)
                    Section {
                        if let error {
                            Text(error).font(.footnote).foregroundStyle(.secondary)
                        }
                        if !showSections {
                            stopRows(groups.first?.stops ?? station.stops)
                        }
                    } header: {
                        VStack(alignment: .leading, spacing: 8) {
                            Picker("排序", selection: $sortByTime) {
                                Text("依到站時間").tag(true)
                                Text("依路線").tag(false)
                            }
                            .pickerStyle(.segmented)
                            if showGroups {
                                DirectionFilterBar(groups: groups, active: activeDirection, selection: $directionFilter)
                            }
                        }
                        .textCase(nil)
                        .padding(.bottom, 4)
                    }
                    if showGroups {
                        ForEach(groups.filter { activeDirection == DirectionFilterBar.allID || $0.id == activeDirection }) { group in
                            ForEach(StationDirectionGrouping.byNextStop(group.stops)) { sub in
                                Section {
                                    stopRows(sub.stops)
                                } header: {
                                    DirectionSectionHeader(title: group.title, bearing: group.bearing,
                                                           nextStopName: sub.nextStopName, count: sub.stops.count)
                                }
                            }
                        }
                    } else if showSections {
                        ForEach(singleSplit) { sub in
                            Section {
                                stopRows(sub.stops)
                            } header: {
                                DirectionSectionHeader(title: nil, bearing: nil,
                                                       nextStopName: sub.nextStopName, count: sub.stops.count)
                            }
                        }
                    }
                    RefreshFooter(countdown: countdown, lastUpdated: lastUpdated).listRowSeparator(.hidden)
                }
                .listStyle(.insetGrouped)
                .refreshable { await refresh() }
            } else if let error {
                ErrorStateView(message: error) { Task { await resolve() } }
            } else {
                LoadingStateView(text: "載入站牌…")
            }
        }
        .navigationTitle(station?.name ?? title)
        .navigationBarTitleDisplayMode(.inline)
        .onReturnToForeground { foregroundCount += 1 }
        .task(id: [settings.refreshInterval, foregroundCount]) {
            if station == nil { await resolve() }
            guard station != nil else { return }
            while !Task.isCancelled {
                await refresh()
                countdown = settings.refreshInterval
                while countdown > 0 {
                    try? await Task.sleep(nanoseconds: 1_000_000_000)
                    if Task.isCancelled { return }
                    countdown -= 1
                }
            }
        }
    }

    private var title: String {
        switch input {
        case .station(let s): return s.name
        case .lookup(let name, _, _): return name
        }
    }

    @ViewBuilder
    private func stopRows(_ stops: [StationRouteStop]) -> some View {
        ForEach(sortedStops(stops)) { stop in
            StationStopRow(stop: stop, state: arrivals[ArrivalKey(routeProviderID: stop.route.providerID, stopID: stop.stopID)]
                           ?? (lastUpdated == nil ? nil : .unknown),
                           companion: ShortTurnRoutes.companion(of: stop, in: station?.stops ?? stops))
                .listRowInsets(EdgeInsets())
        }
    }

    private func sortedStops(_ stops: [StationRouteStop]) -> [StationRouteStop] {
        guard sortByTime else { return stops }
        return stops.sorted {
            let a = arrivals[ArrivalKey(routeProviderID: $0.route.providerID, stopID: $0.stopID)]?.sortValue ?? Int.max
            let b = arrivals[ArrivalKey(routeProviderID: $1.route.providerID, stopID: $1.stopID)]?.sortValue ?? Int.max
            return a == b ? $0.route.name.localizedStandardCompare($1.route.name) == .orderedAscending : a < b
        }
    }

    private func resolve() async {
        switch input {
        case .station(let s):
            station = s
        case .lookup(let name, let point, let source):
            do {
                let list = try await BusProviders.provider(for: source).nearbyStations(around: point, radius: 120)
                let match = list.first(where: { $0.name == name })
                    ?? list.first(where: { $0.name.contains(name) || name.contains($0.name) })
                    ?? list.first
                guard var found = match else { throw TransitError.notFound }
                found.distance = 0
                station = found
                error = nil
            } catch where !error.isCancellation {
                self.error = error.userMessage
            } catch {}
        }
    }

    private func refresh() async {
        guard let station else { return }
        do {
            arrivals = try await BusProviders.arrivals(for: station.stops.map(\.ref))
            reminders.update(with: arrivals)
            error = nil
        } catch where !error.isCancellation {
            self.error = "到站時間更新失敗：\(error.userMessage)"
        } catch {}
        lastUpdated = Date()
    }
}

/// 行進方向篩選：往東、往西…、全部方向（預設選第一個方向，「全部方向」放最後）
private struct DirectionFilterBar: View {
    static let allID = "__all__"

    /// 使用者沒選、或選的方向已不存在時，預設第一個方向
    static func resolve(_ selection: String?, in groups: [StationDirectionGroup]) -> String {
        if let selection, selection == allID || groups.contains(where: { $0.id == selection }) {
            return selection
        }
        return groups.first?.id ?? allID
    }

    let groups: [StationDirectionGroup]
    let active: String
    @Binding var selection: String?
    @Environment(\.theme) private var theme

    var body: some View {
        ScrollView(.horizontal, showsIndicators: false) {
            HStack(spacing: 8) {
                ForEach(groups) { g in
                    chip(title: g.title, bearing: g.bearing, count: g.stops.count, id: g.id)
                }
                chip(title: "全部方向", bearing: nil, count: groups.reduce(0) { $0 + $1.stops.count }, id: Self.allID)
            }
        }
        .onChange(of: groups.map(\.id)) { _, ids in
            if let s = selection, s != Self.allID, !ids.contains(s) { selection = nil }
        }
    }

    private func chip(title: String, bearing: Double?, count: Int, id: String) -> some View {
        let selected = active == id
        return Button {
            selection = id
        } label: {
            HStack(spacing: 4) {
                if let bearing {
                    Image(systemName: "location.north.fill")
                        .font(.system(size: 10))
                        .rotationEffect(.degrees(bearing))
                }
                Text(title)
                Text("\(count)").foregroundStyle(selected ? .white.opacity(0.8) : .secondary)
            }
            .font(.footnote.weight(.medium))
            .padding(.horizontal, 12)
            .padding(.vertical, 6)
            .background(selected ? theme.accent : Color(uiColor: .secondarySystemGroupedBackground), in: Capsule())
            .foregroundStyle(selected ? .white : .primary)
        }
        .buttonStyle(.plain)
        .accessibilityAddTraits(selected ? .isSelected : [])
    }
}

/// 分段標題：箭頭＋往東＋下一站（同方向依下一站分開，每段各自標出下一站）
private struct DirectionSectionHeader: View {
    /// 方向名稱（往東…）；只有一個方向時為 nil
    let title: String?
    let bearing: Double?
    let nextStopName: String?
    let count: Int
    @Environment(\.theme) private var theme

    var body: some View {
        HStack(spacing: 6) {
            if let bearing {
                Image(systemName: "location.north.fill")
                    .font(.system(size: 11))
                    .rotationEffect(.degrees(bearing))
                    .foregroundStyle(theme.accent)
            }
            if let title {
                Text(title).font(.subheadline.weight(.semibold)).foregroundStyle(.primary)
            }
            if let nextStopName {
                Text("下一站")
                    .font(.caption)
                    .foregroundStyle(.secondary)
                Text(nextStopName)
                    .font(title == nil ? .subheadline.weight(.semibold) : .caption.weight(.semibold))
                    .foregroundStyle(title == nil ? .primary : .secondary)
                    .lineLimit(1)
            } else {
                Text(title == nil ? "終點站或下一站不明" : "・終點站或下一站不明")
                    .font(.caption).foregroundStyle(.secondary).lineLimit(1)
            }
            Spacer(minLength: 0)
            Text("\(count) 條").font(.caption).foregroundStyle(.secondary)
        }
        .textCase(nil)
    }
}
