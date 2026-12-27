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
    /// 北捷 API 的旅程時間（臺北捷運路網內兩站）
    @State private var trtcTravelMinutes: Int?
    @State private var fareError: String?
    @State private var fareLoading = false
    @State private var liveBoard: [MetroArrival] = []
    @State private var liveError: String?
    @State private var liveLoaded = false
    /// 轉乘站點了某條路線的站碼：進站動態只顯示這條路線（nil = 全部）
    @State private var selectedLineID: String?

    /// 進站動態只列 10 分鐘內的車；更久的代表還要等很久，不顯示
    static let maxArrivalMinutes = 10
    /// 機場捷運（顯示開車時間與車種）班距較長，列出 30 分鐘內各車種的下一班
    static let maxScheduledDepartureMinutes = 30

    private static let clock: DateFormatter = {
        let f = DateFormatter()
        f.locale = Locale(identifier: "zh_TW")
        f.timeZone = TimeZone(identifier: "Asia/Taipei")
        f.dateFormat = "HH:mm"
        return f
    }()

    private struct StationLine: Identifiable {
        let line: MetroLine
        let code: String
        let color: Color
        var id: String { line.id }
    }

    private var stationLines: [StationLine] {
        system.stations(named: station.name).compactMap { st in
            guard let line = system.lines.first(where: { $0.branches.contains { $0.contains(st.id) } }) else { return nil }
            return StationLine(line: line, code: st.code, color: Color(lineColor: line.color(of: st.id)))
        }
    }

    var body: some View {
        VStack(alignment: .leading, spacing: 12) {
            HStack(spacing: 6) {
                lineBadges
                Text(station.placeName).font(.title3.bold()).padding(.leading, 4)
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
            MetroStationPicker(system: system, exclude: station.placeName) { destination = $0 }
        }
        .task(id: destination) { await loadFares() }
        .task(id: destination) { await loadTRTCTravelTime() }
        .task(id: hasLiveSource) { await liveLoop() }
        .tint(theme.accent)
    }

    /// 站碼；轉乘站可點選，只看那條路線的進站動態（再點一次取消）
    @ViewBuilder
    private var lineBadges: some View {
        let lines = stationLines
        ForEach(lines) { item in
            if lines.count > 1 {
                let dimmed = selectedLineID != nil && selectedLineID != item.id
                Button {
                    withAnimation(.easeOut(duration: 0.15)) {
                        selectedLineID = selectedLineID == item.id ? nil : item.id
                    }
                } label: {
                    LineCodeBadge(code: item.code, color: item.color)
                        .opacity(dimmed ? 0.3 : 1)
                        .overlay(
                            RoundedRectangle(cornerRadius: 6)
                                .strokeBorder(Color.primary.opacity(selectedLineID == item.id ? 0.6 : 0), lineWidth: 1.5)
                                .padding(-2)
                        )
                        .padding(.vertical, 6)
                        .contentShape(Rectangle())
                }
                .buttonStyle(.plain)
                .accessibilityLabel(selectedLineID == item.id ? "顯示全部路線" : "只看\(item.line.name)")
                .accessibilityAddTraits(selectedLineID == item.id ? .isSelected : [])
            } else {
                LineCodeBadge(code: item.code, color: item.color)
            }
        }
    }

    private var cardContent: some View {
                VStack(alignment: .leading, spacing: 14) {
                    // 進站動態放第一個：打開車站卡片最想知道的是下一班車
                    liveSection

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
                            Text(destination.map { "目的地：\($0.placeName)" } ?? "選擇目的地")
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
                }
                .fixedSize(horizontal: false, vertical: true)
    }

    // MARK: 旅程時間（內建路網估算，有 TDX 時另顯示官方旅行時間）

    @ViewBuilder
    private func journeySection(to dest: MetroStation) -> some View {
        if let j = MetroRouter.journey(in: system, from: station, to: dest) {
            VStack(alignment: .leading, spacing: 10) {
                HStack(alignment: .firstTextBaseline) {
                    let minutes = trtcTravelMinutes ?? tdxTravelMinutes ?? origin.minutes(to: dest) ?? j.estimatedMinutes
                    let isTDX = tdxTravelMinutes != nil || origin.hasOfficialMinutes(to: dest)
                    Text("約 \(minutes) 分鐘").font(.title3.bold())
                    Text(trtcTravelMinutes != nil ? "（北捷旅程時間）" : isTDX ? "（TDX 旅行時間）" : "（依站數估算）")
                        .font(.caption).foregroundStyle(.secondary)
                }
                Text("經過 \(j.totalStops) 站・轉乘 \(j.transfers) 次").font(.subheadline).foregroundStyle(.secondary)
                ForEach(Array(j.legs.enumerated()), id: \.offset) { index, leg in
                    if leg.transferBefore > 0 {
                        transferLabel(from: index > 0 ? j.legs[index - 1].to : station.placeName, to: leg.from, minutes: leg.transferBefore)
                    }
                    HStack(alignment: .top, spacing: 10) {
                        RoundedRectangle(cornerRadius: 3).fill(Color(lineColor: leg.color)).frame(width: 6, height: 44)
                        VStack(alignment: .leading, spacing: 2) {
                            Text(leg.lineName).font(.subheadline.weight(.semibold))
                            Text("\(leg.from) → \(leg.to)（\(leg.stops) 站）").font(.caption).foregroundStyle(.secondary)
                        }
                    }
                }
                if j.transferAfter > 0 {
                    transferLabel(from: j.legs.last?.to ?? station.placeName, to: dest.placeName, minutes: j.transferAfter)
                }
            }
            .padding()
            .frame(maxWidth: .infinity, alignment: .leading)
            .background(RoundedRectangle(cornerRadius: 12).fill(Color(uiColor: .secondarySystemBackground)))
        } else {
            Text("查無路線（兩站不在同一路網）").font(.footnote).foregroundStyle(.secondary)
        }
    }

    private func transferLabel(from: String, to: String, minutes: Double) -> some View {
        let time = "約 \(Int(minutes.rounded())) 分鐘"
        return Label(from == to ? "在 \(from) 轉乘（\(time)）" : "從 \(from) 步行到 \(to)（\(time)）",
                     systemImage: from == to ? "arrow.triangle.swap" : "figure.walk")
            .font(.caption).foregroundStyle(.orange).padding(.leading, 16)
    }

    // MARK: 票價（臺北捷運用內建的官方票價表，其他用 TDX；未設定金鑰時輕軌、三鶯線以距離估算）

    @ViewBuilder
    private func fareSection(to dest: MetroStation) -> some View {
        VStack(alignment: .leading, spacing: 8) {
            if dest.name == station.name {
                Text("步行就能到，不需要車資").font(.footnote).foregroundStyle(.secondary)
            } else if let official = MetroFareTable.official(from: station, to: dest, system: system) {
                fareRow("全票", official.full)
                Divider()
                fareRow("優惠票", official.concession)
                Text(officialFareNote(to: dest)).font(.caption).foregroundStyle(.secondary)
            } else if !settings.tdxConfigured {
                if let estimate = origin.fare(to: dest) {
                    HStack(alignment: .firstTextBaseline) {
                        Text("約 $\(estimate.price)").font(.title3.bold()).monospacedDigit()
                        Text("（成人單程，依路網距離 \(String(format: "%.1f", origin.destinations[dest.placeName]?.distanceKm ?? 0)) 公里估算）")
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
                    fareRow(f.label, f.price)
                    Divider()
                }
            }
        }
        .padding()
        .background(RoundedRectangle(cornerRadius: 12).fill(Color(uiColor: .secondarySystemBackground)))
    }

    private func fareRow(_ label: String, _ price: Int) -> some View {
        HStack {
            Text(label)
            Spacer()
            Text("$\(price)").font(.headline).monospacedDigit()
        }
    }

    /// 官方票價的說明。最快的走法有一段搭機場捷運時，票價表上的是全程搭臺北捷運的價錢，要講清楚
    private func officialFareNote(to dest: MetroStation) -> String {
        let source = "優惠票適用敬老卡、愛心卡、愛心陪伴卡、臺北市與新北市兒童。票價來自臺北捷運公司，\(MetroFareTable.shared?.effectiveText ?? "") 起適用。"
        let usesAirportLine = MetroRouter.journey(in: system, from: station, to: dest)?.legs.contains { $0.lineID == "A" } ?? false
        return usesAirportLine ? "這是全程搭臺北捷運的票價；最快的走法會搭機場捷運，票價另計。\n" + source : source
    }

    /// 沒有估算票價時的原因說明
    private func fareNeedsKeyReason(to dest: MetroStation) -> String {
        let lines = origin.destinations[dest.placeName]?.fareLines ?? []
        return lines.contains("A") ? "機場捷運票價" : "票價查詢"
    }

    private func loadFares() async {
        fares = []
        tdxTravelMinutes = nil
        fareError = nil
        guard let destination, destination.name != station.name, settings.tdxConfigured,
              MetroFareTable.official(from: station, to: destination, system: system) == nil else { return }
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

    private func loadTRTCTravelTime() async {
        trtcTravelMinutes = nil
        guard let destination, destination.name != station.name else { return }
        trtcTravelMinutes = try? await MetroLiveService.trtcTravelMinutes(from: station, to: destination, system: system)
    }

    // MARK: 進站動態（北捷 API；其他營運單位用 TDX）

    private var liveSection: some View {
        let lines = stationLines
        let selected = lines.first { $0.id == selectedLineID }
        let groups = arrivalGroups(lines: lines)
        return VStack(alignment: .leading, spacing: 8) {
            HStack(alignment: .firstTextBaseline) {
                Text("進站動態").font(.headline)
                if let selected {
                    Text(selected.line.name).font(.subheadline).foregroundStyle(selected.color)
                } else if lines.count > 1 {
                    Text("點站碼只看單一路線").font(.caption).foregroundStyle(.secondary)
                }
                Spacer()
                if hasLiveSource && !liveLoaded { ProgressView().controlSize(.small) }
            }
            if !hasLiveSource {
                // 臺北捷運的車站有兩種來源可以選，打開設定的首頁
                if MetroLiveService.isCoveredByTRTC(station, system: system) {
                    DemoBanner(text: "進站動態需要臺北捷運金鑰或 TDX 金鑰，點此前往設定。", destination: nil, dismissesSheet: true)
                } else {
                    DemoBanner(text: "進站動態需要 TDX 金鑰。點此前往設定。", dismissesSheet: true)
                }
            } else if let liveError {
                Text(liveError).font(.footnote).foregroundStyle(.secondary)
            } else if liveLoaded && groups.isEmpty {
                Text(liveBoard.isEmpty ? "目前沒有列車資訊" : "\(Self.maxArrivalMinutes) 分鐘內沒有列車")
                    .font(.footnote).foregroundStyle(.secondary)
            } else {
                ForEach(groups) { group in
                    VStack(alignment: .leading, spacing: 6) {
                        // 好幾條路線一起顯示時標出路線
                        if groups.count > 1, let line = group.line {
                            HStack(spacing: 6) {
                                Capsule().fill(line.color).frame(width: 14, height: 4)
                                Text(line.line.name).font(.caption.weight(.semibold)).foregroundStyle(.secondary)
                            }
                        }
                        // 不同方向分左右兩側；端點站只有一個方向，全部放左側
                        HStack(alignment: .top, spacing: 10) {
                            if group.isTerminal {
                                arrivalColumn(group.left + group.right, showsEmpty: false)
                                Color.clear.frame(maxWidth: .infinity, maxHeight: 0)
                            } else {
                                arrivalColumn(group.left)
                                arrivalColumn(group.right)
                            }
                        }
                    }
                }
            }
        }
    }

    private struct ArrivalGroup: Identifiable {
        let line: StationLine?
        /// 這站是這條路線的端點站（只有一個方向）
        var isTerminal = false
        var left: [MetroArrival] = []
        var right: [MetroArrival] = []
        var id: String { line?.id ?? "-" }
    }

    /// 依路線分組（套用路線篩選、10 分鐘上限），每組再依方向分左右。
    private func arrivalGroups(lines: [StationLine]) -> [ArrivalGroup] {
        let shown = liveBoard.filter {
            ($0.minutes ?? .max) <= ($0.trainType != nil ? Self.maxScheduledDepartureMinutes : Self.maxArrivalMinutes)
        }
        var groups: [ArrivalGroup] = []
        var unknownSide: [String: [MetroArrival]] = [:]
        for a in shown {
            let line = system.line(forArrivalLineID: a.lineID, at: station)
            if let selectedLineID, line?.id != selectedLineID { continue }
            let item = line.flatMap { l in lines.first { $0.id == l.id } }
            let key = item?.id ?? "-"
            if !groups.contains(where: { $0.id == key }) {
                groups.append(ArrivalGroup(line: item, isTerminal: line.map { system.isTerminal(station, on: $0) } ?? false))
            }
            let idx = groups.firstIndex { $0.id == key }!
            switch line.flatMap({ system.side(toward: a.destination, from: station, on: $0) }) {
            case .left: groups[idx].left.append(a)
            case .right: groups[idx].right.append(a)
            case nil: unknownSide[key, default: []].append(a)
            }
        }
        // 找不到目的地的車：放到同路線還空著的那一側（兩側都有或都空就放左邊）
        for (key, arrivals) in unknownSide {
            guard let idx = groups.firstIndex(where: { $0.id == key }) else { continue }
            if groups[idx].right.isEmpty && !groups[idx].left.isEmpty {
                groups[idx].right += arrivals
            } else {
                groups[idx].left += arrivals
            }
        }
        // 路線依站碼順序；每側依分鐘數
        let order = lines.map(\.id)
        return groups
            .map { g in
                var g = g
                if g.isTerminal {
                    g.left += g.right
                    g.right = []
                }
                g.left.sort { $0.isSooner(than: $1) }
                g.right.sort { $0.isSooner(than: $1) }
                return g
            }
            .sorted { (order.firstIndex(of: $0.id) ?? 99) < (order.firstIndex(of: $1.id) ?? 99) }
    }

    /// 距離進站還有幾秒（無條件進位：剩 0.3 秒仍顯示 00:01，到了才顯示「進站」）
    static func countdownSeconds(to arrival: Date, now: Date) -> Int {
        max(0, Int(arrival.timeIntervalSince(now).rounded(.up)))
    }

    /// 88 →「01:28」；0 →「進站」
    static func countdownText(_ seconds: Int) -> String {
        seconds <= 0 ? "進站" : String(format: "%02d:%02d", seconds / 60, seconds % 60)
    }

    /// 「機場第二航廈站」→「機場第二航廈」（欄位較窄）；「台北車站」這類「車站」保留
    static func shortName(_ name: String) -> String {
        guard name.hasSuffix("站"), !name.hasSuffix("車站"), name.count > 2 else { return name }
        return String(name.dropLast())
    }

    private func arrivalColumn(_ arrivals: [MetroArrival], showsEmpty: Bool = true) -> some View {
        VStack(alignment: .leading, spacing: 6) {
            if arrivals.isEmpty && showsEmpty {
                Text("\(Self.maxArrivalMinutes) 分內無車")
                    .font(.caption).foregroundStyle(.tertiary)
                    .frame(height: 28)
            }
            ForEach(arrivals) { a in
              VStack(alignment: .leading, spacing: 4) {
                HStack(spacing: 6) {
                    if let type = a.trainType, let departure = a.departure {
                        // 機場捷運：直接顯示開車時間與車種
                        Text(Self.clock.string(from: departure))
                            .font(.subheadline.weight(.semibold))
                            .monospacedDigit()
                            .frame(width: 52, height: 28)
                            .overlay(Capsule().strokeBorder(Color.secondary, lineWidth: 1.5))
                        VStack(alignment: .leading, spacing: 0) {
                            Text(type.title)
                                .font(.caption2.weight(.bold))
                                .foregroundStyle(type == .express ? Color(red: 0.55, green: 0.24, blue: 0.62) : Color(red: 0.0, green: 0.45, blue: 0.75))
                            Text("往 \(Self.shortName(a.destination))")
                                .font(.subheadline)
                                .lineLimit(1)
                                .minimumScaleFactor(0.7)
                        }
                        .accessibilityElement(children: .combine)
                    } else if let arrival = a.arrival {
                        // 北捷 API 精確到秒：每秒倒數 mm:ss
                        TimelineView(.periodic(from: .now, by: 1)) { context in
                            let seconds = Self.countdownSeconds(to: arrival, now: context.date)
                            Text(Self.countdownText(seconds))
                                .font(.subheadline.weight(.semibold))
                                .monospacedDigit()
                                .frame(width: 58, height: 28)
                                .overlay(Capsule().strokeBorder(seconds <= 60 ? Color.etaRed : Color.secondary, lineWidth: 1.5))
                        }
                        Text("往 \(a.destination)")
                            .font(.subheadline)
                            .lineLimit(1)
                            .minimumScaleFactor(0.7)
                    } else {
                        Text(a.minutes.map { $0 <= 0 ? "進站" : "\($0) 分" } ?? "--")
                            .font(.subheadline.weight(.semibold))
                            .monospacedDigit()
                            .frame(width: 52, height: 28)
                            .overlay(Capsule().strokeBorder((a.minutes ?? 9) <= 1 ? Color.etaRed : Color.secondary, lineWidth: 1.5))
                        Text("往 \(a.destination)")
                            .font(.subheadline)
                            .lineLimit(1)
                            .minimumScaleFactor(0.7)
                    }
                    if !a.isLive && a.trainType == nil {
                        Image(systemName: "calendar")
                            .font(.system(size: 10))
                            .foregroundStyle(.secondary)
                            .accessibilityLabel("時刻表推算")
                    }
                }
                // 車廂擁擠度：每節車廂一條
                if let cars = a.cars, !cars.isEmpty {
                    MetroCrowdingBar(levels: cars)
                }
              }
            }
        }
        .frame(maxWidth: .infinity, alignment: .leading)
    }

    /// 有沒有進站資料來源：臺北捷運的車站用北捷 API（不需 TDX 金鑰），其他車站需要 TDX 金鑰。
    /// 讀 `settings` 讓設定好以後畫面跟著更新。
    private var hasLiveSource: Bool {
        settings.tdxConfigured || (settings.trtcConfigured && MetroLiveService.isCoveredByTRTC(station, system: system))
    }

    private func liveLoop() async {
        guard hasLiveSource else { return }
        var quickRetries = 0
        while !Task.isCancelled {
            do {
                liveBoard = try await MetroLiveService.stationBoard(at: station, system: system)
                liveError = nil
            } catch where !error.isCancellation {
                liveError = error.userMessage
            } catch {}
            liveLoaded = true
            // 轉乘站某條路線一筆資料都沒有（多半是 TDX 一次查太多被擋），5 秒後先補查，最多 3 次
            // （北捷 API 一次回傳全路網，有快取，補查不會多打）
            let covered = Set(liveBoard.compactMap { system.line(forArrivalLineID: $0.lineID, at: station)?.id })
            let missing = stationLines.contains { !covered.contains($0.id) }
            // 北捷 API 精確到秒：10 秒更新一次，倒數到「進站」的車才不會停留太久（北捷資料也有 10 秒快取）
            let normal: UInt64 = MetroLiveService.usesTRTCAPI(at: station, system: system) ? 10 : 30
            let seconds: UInt64 = missing && quickRetries < 3 ? 5 : normal
            if seconds == 5 { quickRetries += 1 }
            try? await Task.sleep(nanoseconds: seconds * 1_000_000_000)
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
                                        LineCodeBadge(code: st.code, color: Color(lineColor: line.color(of: st.id)))
                                        Text(st.placeName).foregroundStyle(.primary)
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
            .filter { $0.placeName != exclude }
            .filter { query.isEmpty || $0.placeName.contains(query) || $0.code.localizedCaseInsensitiveContains(query) }
    }
}

/// 車廂擁擠度：每節車廂一條橫條（1 號車在左），顏色表示擁擠程度。
struct MetroCrowdingBar: View {
    let levels: [Int]

    var body: some View {
        HStack(spacing: 2) {
            ForEach(Array(levels.enumerated()), id: \.offset) { _, level in
                RoundedRectangle(cornerRadius: 2)
                    .fill(Self.color(level))
                    .frame(maxWidth: 20)
                    .frame(height: 6)
            }
        }
        .frame(maxWidth: CGFloat(levels.count) * 22, alignment: .leading)
        .accessibilityElement(children: .ignore)
        .accessibilityLabel("車廂擁擠度：" + levels.enumerated()
            .map { "\($0.offset + 1) 號車\(Self.title($0.element))" }
            .joined(separator: "、"))
    }

    /// 1 舒適（綠）、2 正常（黃）、3 略擠（紅）、4 擁擠（深紅）；沒有資料為灰色
    static func color(_ level: Int) -> Color {
        switch level {
        case 1: return Color(red: 0.20, green: 0.70, blue: 0.35)
        case 2: return Color(red: 0.98, green: 0.76, blue: 0.10)
        case 3: return Color(red: 0.90, green: 0.22, blue: 0.21)
        case 4: return Color(red: 0.55, green: 0.05, blue: 0.10)
        default: return Color.secondary.opacity(0.3)
        }
    }

    static func title(_ level: Int) -> String {
        switch level {
        case 1: return "舒適"
        case 2: return "正常"
        case 3: return "略擠"
        case 4: return "擁擠"
        default: return "無資料"
        }
    }
}
