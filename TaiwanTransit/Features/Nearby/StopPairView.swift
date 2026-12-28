import SwiftUI

/// 起訖站公車：從起點站直達終點站的所有路線，以及各自還有多久到起點站。
struct StopPairView: View {
    @Environment(AppSettings.self) private var settings
    @Environment(ReminderManager.self) private var reminders
    @Environment(\.theme) private var theme

    @State private var from: NearbyStation
    @State private var to: NearbyStation
    @State private var result: DirectBusRoutes.Result?
    @State private var arrivals: [ArrivalKey: ArrivalState] = [:]
    @State private var error: String?
    @State private var countdown = 0
    @State private var lastUpdated: Date?
    /// 離開 App 再回來的次數：每次回來都立刻重新查詢
    @State private var foregroundCount = 0
    /// 按「重試」的次數
    @State private var retryCount = 0

    init(from: NearbyStation, to: NearbyStation) {
        _from = State(initialValue: from)
        _to = State(initialValue: to)
    }

    var body: some View {
        List {
            Section { stationsCard }
            if let result {
                if result.routes.isEmpty {
                    Section {
                        EmptyStateView(systemImage: "bus", title: "沒有直達公車", message: emptyMessage(result))
                    }
                } else {
                    routeSections(result)
                    RefreshFooter(countdown: countdown, lastUpdated: lastUpdated).listRowSeparator(.hidden)
                }
            } else if let error {
                Section { ErrorStateView(message: error) { retryCount += 1 } }
            } else {
                Section { LoadingStateView(text: "查詢直達公車…") }
            }
        }
        .listStyle(.insetGrouped)
        .refreshable { if result?.routes.isEmpty == false { await refresh() } }
        .navigationTitle("起訖站公車")
        .navigationBarTitleDisplayMode(.inline)
        .onReturnToForeground { foregroundCount += 1 }
        .task(id: TaskID(from: from.id, to: to.id, interval: settings.refreshInterval, foreground: foregroundCount, retry: retryCount)) {
            await run()
        }
    }

    private struct TaskID: Hashable {
        let from: String, to: String
        let interval: Int, foreground: Int, retry: Int
    }

    // MARK: 起訖站

    private var stationsCard: some View {
        HStack(spacing: 12) {
            VStack(alignment: .leading, spacing: 10) {
                stationRow(.from, name: from.name)
                stationRow(.to, name: to.name)
            }
            Spacer(minLength: 0)
            Button(action: swap) {
                Image(systemName: "arrow.up.arrow.down")
                    .font(.system(size: 17, weight: .semibold))
                    .foregroundStyle(theme.accent)
                    .frame(width: 44, height: 44)
                    .contentShape(Rectangle())
            }
            .buttonStyle(.plain)
            .accessibilityLabel("對調起訖站")
            .accessibilityIdentifier("stopPair.swap")
        }
    }

    private func stationRow(_ role: StopPairSelection.Role, name: String) -> some View {
        HStack(spacing: 10) {
            StopPairBadge(role: role)
            Text(name).font(.headline)
        }
        .accessibilityElement(children: .ignore)
        .accessibilityLabel("\(role.title)：\(name)")
        .accessibilityIdentifier(role == .from ? "stopPair.from" : "stopPair.to")
    }

    private func swap() {
        (from, to) = (to, from)
        result = nil
        arrivals = [:]
        lastUpdated = nil
        error = nil
    }

    // MARK: 路線

    @ViewBuilder
    private func routeSections(_ result: DirectBusRoutes.Result) -> some View {
        let sorted = Self.sorted(result.routes, arrivals: arrivals)
        let running = sorted.filter { !Self.isSkipped($0, arrivals: arrivals) }
        let skipped = sorted.filter { Self.isSkipped($0, arrivals: arrivals) }
        Section {
            if let error { Text(error).font(.footnote).foregroundStyle(.secondary) }
            rows(running)
        } header: {
            Text("\(running.count) 條直達路線・到「\(from.name)」的時間").textCase(nil)
        } footer: {
            if !result.unresolved.isEmpty {
                Text("查不到站序，無法確認方向：\(result.unresolved.joined(separator: "、"))")
            }
        }
        if !skipped.isEmpty {
            Section { rows(skipped) } header: { Text("目前不停靠起點或終點").textCase(nil) }
        }
    }

    private func rows(_ routes: [DirectBusRoute]) -> some View {
        ForEach(routes) { route in
            StationStopRow(stop: route.origin, state: arrivals[Self.key(route.origin)] ?? (lastUpdated == nil ? nil : .unknown),
                           companion: ShortTurnRoutes.companion(of: route.origin, in: from.stops))
                .listRowInsets(EdgeInsets())
        }
    }

    private func emptyMessage(_ result: DirectBusRoutes.Result) -> String {
        guard result.unresolved.isEmpty else {
            return "這些路線兩站都有停，但查不到站序，無法確認方向：\(result.unresolved.joined(separator: "、"))"
        }
        return "沒有公車從「\(from.name)」直接開到「\(to.name)」。可以對調起訖站，或回地圖改選附近的其他站。"
    }

    private static func key(_ stop: StationRouteStop) -> ArrivalKey {
        ArrivalKey(routeProviderID: stop.route.providerID, stopID: stop.stopID)
    }

    /// 依到起點站的時間排序，一樣時依路線名稱
    static func sorted(_ routes: [DirectBusRoute], arrivals: [ArrivalKey: ArrivalState]) -> [DirectBusRoute] {
        routes.sorted {
            let a = arrivals[key($0.origin)]?.sortValue ?? Int.max, b = arrivals[key($1.origin)]?.sortValue ?? Int.max
            return a == b ? $0.origin.route.name.localizedStandardCompare($1.origin.route.name) == .orderedAscending : a < b
        }
    }

    /// 起點或終點目前不停靠（交管、改道）：有車也搭不到
    static func isSkipped(_ route: DirectBusRoute, arrivals: [ArrivalKey: ArrivalState]) -> Bool {
        arrivals[key(route.origin)] == .noStop || arrivals[key(route.destination)] == .noStop
    }

    // MARK: 查詢

    private func run() async {
        if result == nil {
            error = nil
            do {
                let found = try await DirectBusRoutes.search(from: from, to: to)
                guard !Task.isCancelled else { return }
                result = found
            } catch where !error.isCancellation {
                if !Task.isCancelled { self.error = error.userMessage }
                return
            } catch { return }
        }
        guard result?.routes.isEmpty == false else { return }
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

    private func refresh() async {
        guard let routes = result?.routes else { return }
        do {
            let latest = try await BusProviders.arrivals(for: routes.flatMap { [$0.origin.ref, $0.destination.ref] })
            // 查詢途中對調了起訖站：這份結果是舊的
            guard !Task.isCancelled, result?.routes == routes else { return }
            arrivals = latest
            reminders.update(with: latest)
            error = nil
        } catch where !error.isCancellation {
            self.error = "到站時間更新失敗：\(error.userMessage)"
        } catch { return }
        lastUpdated = Date()
    }
}

extension StopPairSelection.Role {
    var title: String { self == .from ? "起點" : "終點" }
    /// 顏色與標示字同臺鐵地圖選站
    var badge: String { self == .from ? "起" : "迄" }
    var color: Color { self == .from ? Color(hex: "#2E9E5B") : .etaRed }
}

/// 起點（綠）、終點（紅）的圓形標示
struct StopPairBadge: View {
    let role: StopPairSelection.Role
    var size: CGFloat = 24

    var body: some View {
        Text(role.badge)
            .font(.system(size: size / 2, weight: .bold))
            .foregroundStyle(.white)
            .frame(width: size, height: size)
            .background(Circle().fill(role.color))
            .accessibilityHidden(true)
    }
}

/// 附近站牌地圖下方的選站面板：依序點地圖上的起點、終點。
struct StopPairPanel: View {
    @Binding var selection: StopPairSelection
    let onSearch: () -> Void
    let onClose: () -> Void
    @Environment(\.theme) private var theme

    var body: some View {
        VStack(spacing: 6) {
            HStack {
                Text(selection.note ?? "選起訖站，查直達公車")
                    .font(.footnote.weight(.medium))
                    .foregroundStyle(selection.note == nil ? Color.secondary : Color.etaRed)
                Spacer(minLength: 8)
                Button("結束", action: onClose)
                    .font(.footnote.weight(.semibold))
                    .accessibilityIdentifier("stopPair.close")
            }
            HStack(spacing: 4) {
                VStack(spacing: 4) {
                    row(.from, station: selection.from)
                    row(.to, station: selection.to)
                }
                Button { selection.swap() } label: {
                    Image(systemName: "arrow.up.arrow.down")
                        .font(.system(size: 16, weight: .semibold))
                        .frame(width: 40, height: 60)
                        .contentShape(Rectangle())
                }
                .disabled(selection.from == nil && selection.to == nil)
                .accessibilityLabel("對調起訖站")
            }
            if selection.pair != nil {
                Button(action: onSearch) {
                    Text("查詢直達公車")
                        .font(.subheadline.weight(.semibold))
                        .foregroundStyle(.white)
                        .frame(maxWidth: .infinity, minHeight: 40)
                        .background(RoundedRectangle(cornerRadius: 10).fill(theme.accent))
                }
                .buttonStyle(.plain)
                .accessibilityIdentifier("stopPair.search")
            }
        }
        .tint(theme.accent)
        .padding(12)
        .background(RoundedRectangle(cornerRadius: 16).fill(.regularMaterial).shadow(color: .black.opacity(0.15), radius: 6, y: 2))
    }

    private func row(_ role: StopPairSelection.Role, station: NearbyStation?) -> some View {
        let isActive = selection.active == role
        return HStack(spacing: 0) {
            Button { selection.activate(role) } label: {
                HStack(spacing: 10) {
                    StopPairBadge(role: role)
                    Text(station?.name ?? "點地圖上的站牌選\(role.title)")
                        .font(.subheadline.weight(station == nil ? .regular : .semibold))
                        .foregroundStyle(station == nil ? .secondary : .primary)
                        .lineLimit(1)
                        .minimumScaleFactor(0.7)
                    Spacer(minLength: 0)
                }
                .padding(.leading, 8)
                .frame(minHeight: 40)
                .contentShape(Rectangle())
            }
            .buttonStyle(.plain)
            .accessibilityLabel("\(role.title)：\(station?.name ?? "尚未選擇")")
            .accessibilityAddTraits(isActive ? .isSelected : [])
            .accessibilityIdentifier(role == .from ? "stopPair.pickFrom" : "stopPair.pickTo")
            if station != nil {
                Button { selection.clear(role) } label: {
                    Image(systemName: "xmark.circle.fill")
                        .foregroundStyle(.secondary)
                        .frame(width: 40, height: 40)
                        .contentShape(Rectangle())
                }
                .buttonStyle(.plain)
                .accessibilityLabel("清除\(role.title)")
            }
        }
        .background(RoundedRectangle(cornerRadius: 10).fill(isActive ? role.color.opacity(0.14) : .clear))
        .overlay(RoundedRectangle(cornerRadius: 10).strokeBorder(isActive ? role.color.opacity(0.6) : .clear))
    }
}
