import SwiftUI

/// 捷運車站浮動卡片（像 YouBike 站點卡片）：切換旅程時間／票價、選擇目的地、進站動態。
struct MetroStationSheet: View {
    let station: MetroStation
    let system: MetroSystem
    @Bindable var origin: MetroOriginModel
    /// 按右上角關閉（地圖上到各站的時間／票價會保留）
    var onClose: () -> Void = {}

    @Environment(AppSettings.self) private var settings
    @Environment(\.theme) private var theme

    @State private var destination: MetroStation?
    @State private var pickingDestination = false
    @State private var fares: [MetroFare] = []
    @State private var tdxTravelMinutes: Int?
    @State private var fareError: String?
    @State private var fareLoading = false
    @State private var liveBoard: [MetroArrival] = []
    @State private var liveError: String?
    @State private var liveLoaded = false

    private var codes: [(code: String, color: Color)] {
        system.stations(named: station.name).compactMap { st in
            guard let line = system.lines.first(where: { $0.branches.contains { $0.contains(st.id) } }) else { return nil }
            return (st.code, Color(lineColor: line.color))
        }
    }

    var body: some View {
        VStack(alignment: .leading, spacing: 12) {
            HStack(spacing: 6) {
                ForEach(codes, id: \.code) { LineCodeBadge(code: $0.code, color: $0.color) }
                Text(station.name).font(.title3.bold()).padding(.leading, 4)
                if origin.tdxLoading { ProgressView().controlSize(.small).padding(.leading, 4) }
                Spacer(minLength: 0)
                Button(action: onClose) {
                    Image(systemName: "xmark")
                        .font(.system(size: 13, weight: .bold))
                        .foregroundStyle(.secondary)
                        .frame(width: 30, height: 30)
                        .background(Circle().fill(Color(uiColor: .tertiarySystemFill)))
                }
                .buttonStyle(.plain)
                .accessibilityLabel("關閉")
                .accessibilityIdentifier("metro.card.close")
            }
            // 內容不多時卡片依內容高度；選了目的地等內容變長時才可捲動
            ScrollView { cardContent }
                .scrollBounceBehavior(.basedOnSize)
                .frame(maxHeight: 330)
                .fixedSize(horizontal: false, vertical: true)
        }
        .padding(16)
        .background(RoundedRectangle(cornerRadius: 20, style: .continuous).fill(Color(uiColor: .systemBackground)))
        .shadow(color: .black.opacity(0.18), radius: 14, y: 4)
        .accessibilityIdentifier("metro.card")
        .sheet(isPresented: $pickingDestination) {
            MetroStationPicker(system: system, exclude: station.name) { destination = $0 }
        }
        .task(id: destination) { await loadFares() }
        .task { await liveLoop() }
        .tint(theme.accent)
    }

    private var cardContent: some View {
                VStack(alignment: .leading, spacing: 14) {
                    Picker("顯示", selection: $origin.mode) {
                        ForEach(MetroValueMode.allCases) { Text($0.title).tag($0) }
                    }
                    .pickerStyle(.segmented)
                    .accessibilityIdentifier("metro.valueMode")

                    if origin.mode == .fare && !origin.hasFares && !origin.tdxLoading {
                        DemoBanner(text: "\(origin.fareUnavailableReason)。點此前往設定。", dismissesSheet: true)
                    }

                    Button { pickingDestination = true } label: {
                        HStack {
                            Image(systemName: "flag.checkered")
                            Text(destination.map { "目的地：\($0.name)" } ?? "選擇目的地")
                            Spacer()
                            Image(systemName: "chevron.right").font(.caption)
                        }
                        .padding(12)
                        .background(RoundedRectangle(cornerRadius: 10).fill(theme.accent.opacity(0.1)))
                        .foregroundStyle(theme.accent)
                    }
                    .buttonStyle(.plain)
                    .accessibilityIdentifier("metro.pickDestination")

                    if let destination {
                        if origin.mode == .time { journeySection(to: destination) } else { fareSection(to: destination) }
                    }

                    liveSection
                }
                .fixedSize(horizontal: false, vertical: true)
    }

    // MARK: 旅程時間（內建路網估算，有 TDX 時另顯示官方旅行時間）

    @ViewBuilder
    private func journeySection(to dest: MetroStation) -> some View {
        if let j = MetroRouter.journey(in: system, from: station, to: dest) {
            VStack(alignment: .leading, spacing: 10) {
                HStack(alignment: .firstTextBaseline) {
                    let tdxMinutes = tdxTravelMinutes ?? origin.tdxMinutes[dest.name]
                    Text("約 \(tdxMinutes ?? j.estimatedMinutes) 分鐘").font(.title3.bold())
                    Text(tdxMinutes != nil ? "（TDX 旅行時間）" : "（依站數估算）").font(.caption).foregroundStyle(.secondary)
                }
                Text("經過 \(j.totalStops) 站・轉乘 \(j.transfers) 次").font(.subheadline).foregroundStyle(.secondary)
                ForEach(Array(j.legs.enumerated()), id: \.offset) { index, leg in
                    HStack(alignment: .top, spacing: 10) {
                        RoundedRectangle(cornerRadius: 3).fill(Color(lineColor: leg.color)).frame(width: 6, height: 44)
                        VStack(alignment: .leading, spacing: 2) {
                            Text(leg.lineName).font(.subheadline.weight(.semibold))
                            Text("\(leg.from) → \(leg.to)（\(leg.stops) 站）").font(.caption).foregroundStyle(.secondary)
                        }
                    }
                    if index < j.legs.count - 1 {
                        Label("在 \(leg.to) 轉乘", systemImage: "arrow.triangle.swap").font(.caption).foregroundStyle(.orange).padding(.leading, 16)
                    }
                }
            }
            .padding()
            .frame(maxWidth: .infinity, alignment: .leading)
            .background(RoundedRectangle(cornerRadius: 12).fill(Color(uiColor: .secondarySystemBackground)))
        } else {
            Text("查無路線（兩站不在同一路網）").font(.footnote).foregroundStyle(.secondary)
        }
    }

    // MARK: 票價（TDX；未設定金鑰時臺北捷運以距離估算）

    @ViewBuilder
    private func fareSection(to dest: MetroStation) -> some View {
        VStack(alignment: .leading, spacing: 8) {
            if !settings.tdxConfigured {
                if let estimate = origin.fare(to: dest.name) {
                    HStack(alignment: .firstTextBaseline) {
                        Text("約 $\(estimate.price)").font(.title3.bold()).monospacedDigit()
                        Text("（成人單程，依路網距離 \(String(format: "%.1f", origin.destinations[dest.name]?.distanceKm ?? 0)) 公里估算）")
                            .font(.caption).foregroundStyle(.secondary)
                    }
                    DemoBanner(text: "精確票價（含各票種）需要 TDX 金鑰。點此前往設定。", dismissesSheet: true)
                } else {
                    DemoBanner(text: "\(fareNeedsKeyReason(to: dest))需要 TDX 金鑰。點此前往設定。", dismissesSheet: true)
                }
            } else if fareLoading {
                ProgressView().frame(maxWidth: .infinity)
            } else if let fareError {
                Text(fareError).font(.footnote).foregroundStyle(.secondary)
            } else if fares.isEmpty {
                Text("查無票價資料").font(.footnote).foregroundStyle(.secondary)
            } else {
                ForEach(fares) { f in
                    HStack {
                        Text(f.label)
                        Spacer()
                        Text("$\(f.price)").font(.headline).monospacedDigit()
                    }
                    Divider()
                }
            }
        }
        .padding()
        .background(RoundedRectangle(cornerRadius: 12).fill(Color(uiColor: .secondarySystemBackground)))
    }

    /// 沒有估算票價時的原因說明
    private func fareNeedsKeyReason(to dest: MetroStation) -> String {
        let lines = origin.destinations[dest.name]?.fareLines ?? []
        return lines.contains("A") ? "機場捷運票價" : "票價查詢"
    }

    private func loadFares() async {
        fares = []
        tdxTravelMinutes = nil
        fareError = nil
        guard let destination, settings.tdxConfigured else { return }
        fareLoading = true
        defer { fareLoading = false }
        do {
            if let result = try await MetroLiveService.fares(from: station, to: destination, system: system) {
                fares = result.fares
                tdxTravelMinutes = result.travelMinutes
            } else {
                fareError = "起訖站分屬不同營運單位（例如臺北捷運與機場捷運），需分段購票，請分別查詢。"
            }
        } catch where !error.isCancellation {
            fareError = error.userMessage
        } catch {}
    }

    // MARK: 進站動態（TDX）

    private var liveSection: some View {
        VStack(alignment: .leading, spacing: 8) {
            HStack {
                Text("進站動態").font(.headline)
                Spacer()
                if settings.tdxConfigured && !liveLoaded { ProgressView().controlSize(.small) }
            }
            if !settings.tdxConfigured {
                DemoBanner(text: "進站動態需要 TDX 金鑰。點此前往設定。", dismissesSheet: true)
            } else if let liveError {
                Text(liveError).font(.footnote).foregroundStyle(.secondary)
            } else if liveLoaded && liveBoard.isEmpty {
                Text("目前沒有列車資訊").font(.footnote).foregroundStyle(.secondary)
            } else {
                ForEach(liveBoard) { a in
                    HStack(spacing: 12) {
                        Text(a.minutes.map { $0 <= 0 ? "進站" : "\($0) 分" } ?? "--")
                            .font(.subheadline.weight(.semibold))
                            .monospacedDigit()
                            .frame(width: 56, height: 28)
                            .overlay(Capsule().strokeBorder((a.minutes ?? 9) <= 1 ? Color.etaRed : Color.secondary, lineWidth: 1.5))
                        if let line = system.lines.first(where: { $0.id == a.lineID || a.lineID.hasPrefix($0.id) }) {
                            Circle().fill(Color(lineColor: line.color)).frame(width: 10, height: 10)
                        }
                        Text("往 \(a.destination)")
                        Spacer()
                    }
                }
            }
        }
    }

    private func liveLoop() async {
        guard settings.tdxConfigured else { return }
        while !Task.isCancelled {
            do {
                liveBoard = try await MetroLiveService.liveBoard(at: station, system: system)
                liveError = nil
            } catch where !error.isCancellation {
                liveError = error.userMessage
            } catch {}
            liveLoaded = true
            try? await Task.sleep(nanoseconds: 30_000_000_000)
        }
    }
}

struct MetroStationPicker: View {
    let system: MetroSystem
    let exclude: String
    let onPick: (MetroStation) -> Void
    @Environment(\.dismiss) private var dismiss
    @State private var query = ""

    var body: some View {
        NavigationStack {
            List {
                ForEach(system.lines) { line in
                    let stations = candidates(on: line)
                    if !stations.isEmpty {
                        Section(line.name) {
                            ForEach(stations) { st in
                                Button {
                                    onPick(st)
                                    dismiss()
                                } label: {
                                    HStack {
                                        LineCodeBadge(code: st.code, color: Color(lineColor: line.color))
                                        Text(st.name).foregroundStyle(.primary)
                                    }
                                }
                            }
                        }
                    }
                }
            }
            .searchable(text: $query, prompt: "站名或站碼")
            .navigationTitle("選擇目的地")
            .navigationBarTitleDisplayMode(.inline)
            .toolbar { ToolbarItem(placement: .cancellationAction) { Button("取消") { dismiss() } } }
        }
    }

    /// 路線上的車站（主線＋支線去重，依序），套用搜尋條件。
    private func candidates(on line: MetroLine) -> [MetroStation] {
        var seen = Set<String>()
        return line.branches.flatMap { $0 }
            .filter { seen.insert($0).inserted }
            .compactMap(system.station)
            .filter { $0.name != exclude }
            .filter { query.isEmpty || $0.name.contains(query) || $0.code.localizedCaseInsensitiveContains(query) }
    }
}
