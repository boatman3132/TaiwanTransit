import SwiftUI

extension TravelMode {
    var icon: String { self == .ride ? "bicycle" : "figure.walk" }
    var verb: String { self == .ride ? "騎車" : "步行" }
    var color: Color { Color(uiColor: self == .ride ? BikeMapNavigation.rideColor : BikeMapNavigation.walkColor) }
}

/// 導航指示對應的圖示（Apple 只給文字，依關鍵字判斷）
enum ManeuverIcon {
    static func name(for instruction: String) -> String {
        func has(_ words: String...) -> Bool { words.contains { instruction.localizedCaseInsensitiveContains($0) } }
        if instruction.hasPrefix("抵達") { return "flag.checkered" }
        if has("迴轉", "回轉", "u-turn") { return "arrow.uturn.left" }
        if has("稍向左", "稍左", "靠左", "slight left", "keep left") { return "arrow.up.left" }
        if has("稍向右", "稍右", "靠右", "slight right", "keep right") { return "arrow.up.right" }
        if has("左轉", "向左", "left") { return "arrow.turn.up.left" }
        if has("右轉", "向右", "right") { return "arrow.turn.up.right" }
        if has("階梯", "樓梯", "stairs") { return "figure.stairs" }
        return "arrow.up"
    }
}

private func minutesText(_ seconds: TimeInterval) -> String { "\(max(1, Int((seconds / 60).rounded()))) 分" }

/// 選了目的地後的卡片：規劃中 → 三段行程與「開始導航」
struct BikeTripCard: View {
    let navigator: BikeNavigator
    let onStart: () -> Void
    let onOverview: () -> Void
    let onRetry: () -> Void
    let onClose: () -> Void
    @Environment(\.theme) private var theme

    var body: some View {
        VStack(alignment: .leading, spacing: 12) {
            HStack(alignment: .top, spacing: 10) {
                VStack(alignment: .leading, spacing: 2) {
                    Text(navigator.destination?.name ?? "").font(.headline).lineLimit(2)
                    if let address = navigator.destination?.address, !address.isEmpty {
                        Text(address).font(.caption).foregroundStyle(.secondary).lineLimit(1)
                    }
                }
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
                .accessibilityIdentifier("bike.trip.close")
            }

            switch navigator.phase {
            case .planning:
                HStack(spacing: 10) {
                    ProgressView()
                    Text(navigator.destinationStation == nil ? "正在找最近的 YouBike 站、規劃路線…" : "正在規劃步行路線…").font(.subheadline).foregroundStyle(.secondary)
                }
            case .failed:
                HStack(alignment: .top) {
                    Label(navigator.error ?? "無法規劃路線", systemImage: "exclamationmark.triangle")
                        .font(.subheadline)
                        .foregroundStyle(.secondary)
                    Spacer(minLength: 0)
                    Button("重試", action: onRetry).font(.subheadline.weight(.semibold)).tint(theme.accent)
                }
            default:
                if let plan = navigator.plan { summary(plan) }
            }
        }
        .modifier(BikeFloatingCard())
        .accessibilityElement(children: .contain)
        .accessibilityIdentifier("bike.trip")
    }

    @ViewBuilder
    private func summary(_ plan: BikeTripPlan) -> some View {
        HStack(alignment: .firstTextBaseline, spacing: 8) {
            Text(minutesText(plan.duration)).font(.system(size: 26, weight: .semibold, design: .rounded)).monospacedDigit()
            Text("\(Fmt.distance(plan.distance))・約 \(Fmt.time(Date().addingTimeInterval(plan.duration))) 抵達")
                .font(.subheadline)
                .foregroundStyle(.secondary)
            if navigator.isConfirming {
                Spacer(minLength: 0)
                ProgressView().controlSize(.small).accessibilityLabel("正在更新車輛數")
            }
        }
        if let notice = navigator.notice {
            Text(notice).font(.footnote).foregroundStyle(.orange).fixedSize(horizontal: false, vertical: true)
        }
        VStack(alignment: .leading, spacing: 8) {
            ForEach(plan.legs) { BikeTripLegRow(leg: $0, destination: plan.destination.name) }
        }
        if let walk = plan.walkInstead {
            HStack {
                Text("直接走路約 \(minutesText(walk.duration))，比騎車快").font(.footnote).foregroundStyle(.secondary)
                Spacer(minLength: 0)
                Button("改成走路") { navigator.walkInstead() }
                    .font(.footnote.weight(.semibold))
                    .tint(theme.accent)
                    .accessibilityIdentifier("bike.trip.walk")
            }
        }
        HStack(spacing: 10) {
            Button(action: onOverview) {
                Label("看全程", systemImage: "map").font(.subheadline.weight(.semibold)).padding(.vertical, 4)
            }
            .buttonStyle(.bordered)
            .tint(theme.accent)
            .accessibilityIdentifier("bike.trip.overview")
            Button(action: onStart) {
                Label("開始導航", systemImage: "location.north.fill")
                    .font(.subheadline.weight(.semibold))
                    .frame(maxWidth: .infinity)
                    .padding(.vertical, 4)
            }
            .buttonStyle(.borderedProminent)
            .tint(theme.accent)
            .accessibilityIdentifier("bike.trip.start")
        }
        .buttonBorderShape(.capsule)
    }
}

/// 行程的一段：步行／騎車、時間、到哪裡、站點目前的數量
private struct BikeTripLegRow: View {
    let leg: BikeTripLeg
    let destination: String

    private var title: String {
        switch leg.kind {
        case .walkToBike(let s): return "借車：\(s.name)"
        case .ride(_, let to): return "還車：\(to.name)"
        case .walkToDestination: return destination
        }
    }

    var body: some View {
        HStack(spacing: 10) {
            Image(systemName: leg.route.mode.icon)
                .font(.system(size: 14, weight: .semibold))
                .foregroundStyle(.white)
                .frame(width: 28, height: 28)
                .background(Circle().fill(leg.route.mode.color))
            VStack(alignment: .leading, spacing: 1) {
                Text(title).font(.subheadline.weight(.medium)).lineLimit(1)
                Text("\(leg.route.mode.verb) \(minutesText(leg.route.duration))・\(Fmt.distance(leg.route.length))")
                    .font(.caption)
                    .foregroundStyle(.secondary)
            }
            Spacer(minLength: 0)
            BikeStationCount(leg: leg)
        }
        .accessibilityElement(children: .combine)
    }
}

/// 借車站「可借 N」、還車站「空位 N」
private struct BikeStationCount: View {
    let leg: BikeTripLeg

    var body: some View {
        switch leg.kind {
        case .walkToBike(let s):
            Text("可借 \(s.availableBikes)")
                .font(.subheadline.weight(.semibold)).monospacedDigit()
                .foregroundStyle(BikeMarker.color(count: s.availableBikes, active: s.isActive))
        case .ride(_, let s):
            Text("空位 \(s.emptyDocks)")
                .font(.subheadline.weight(.semibold)).monospacedDigit()
                .foregroundStyle(s.emptyDocks <= 3 ? BikeMarker.dockColor(count: s.emptyDocks, active: s.isActive) : .primary)
        case .walkToDestination:
            EmptyView()
        }
    }
}

/// 導航中畫面上方的指示：還有多遠、要做什麼
struct BikeGuidanceBanner: View {
    let navigator: BikeNavigator

    var body: some View {
        if let leg = navigator.leg, let next = navigator.nextStep {
            VStack(alignment: .leading, spacing: 8) {
                HStack(spacing: 14) {
                    Image(systemName: ManeuverIcon.name(for: next.instruction))
                        .font(.system(size: 30, weight: .bold))
                        .frame(width: 42)
                    VStack(alignment: .leading, spacing: 2) {
                        Text(Fmt.distance((next.distance / 10).rounded() * 10))
                            .font(.system(size: 28, weight: .bold, design: .rounded))
                            .monospacedDigit()
                        Text(next.instruction)
                            .font(.headline)
                            .lineLimit(3)
                            .fixedSize(horizontal: false, vertical: true)
                    }
                    Spacer(minLength: 0)
                }
                .accessibilityElement(children: .combine)
                .accessibilityIdentifier("bike.nav.step")
                if let status {
                    HStack(spacing: 8) {
                        if navigator.isReplanning { ProgressView().controlSize(.small).tint(.white) }
                        Text(status).font(.footnote.weight(.medium)).fixedSize(horizontal: false, vertical: true)
                    }
                    .accessibilityIdentifier("bike.nav.notice")
                }
            }
            .foregroundStyle(.white)
            .padding(14)
            .frame(maxWidth: .infinity, alignment: .leading)
            .background(RoundedRectangle(cornerRadius: 18, style: .continuous).fill(leg.route.mode.color))
            .shadow(color: .black.opacity(0.2), radius: 10, y: 3)
        }
    }

    private var status: String? {
        if navigator.isReplanning { return "正在重新規劃路線…" }
        if navigator.isSignalWeak { return "定位訊號不夠準確，走到空曠處會自動恢復" }
        return navigator.notice
    }
}

/// 導航中畫面下方的卡片：目前這段、剩餘時間與操作
struct BikeGuidanceCard: View {
    let navigator: BikeNavigator
    /// 地圖正在顯示全程（不是跟著使用者）
    let isOverview: Bool
    let onToggleOverview: () -> Void
    let onEnd: () -> Void
    @State private var confirmsEnd = false

    var body: some View {
        if let plan = navigator.plan, let leg = navigator.leg {
            VStack(alignment: .leading, spacing: 12) {
                progress(plan)
                HStack(alignment: .firstTextBaseline) {
                    Text(title(leg, plan)).font(.headline).lineLimit(2)
                    Spacer(minLength: 8)
                    if !navigator.isAtBorrowStation { BikeStationCount(leg: leg) }
                }
                Text("剩 \(minutesText(navigator.remainingTime))・\(Fmt.distance(navigator.remainingDistance))・約 \(Fmt.time(Date().addingTimeInterval(navigator.remainingTime))) 抵達")
                    .font(.subheadline)
                    .monospacedDigit()
                    .foregroundStyle(.secondary)
                    .accessibilityIdentifier("bike.nav.remaining")
                HStack(spacing: 6) {
                    control("結束", icon: "xmark", tint: .etaRed, id: "end") { confirmsEnd = true }
                    control(isOverview ? "跟隨" : "全程", icon: isOverview ? "location.north.fill" : "map", id: "overview",
                            action: onToggleOverview)
                    control(navigator.isMuted ? "靜音中" : "語音", icon: navigator.isMuted ? "speaker.slash.fill" : "speaker.wave.2.fill",
                            id: "mute") { navigator.isMuted.toggle() }
                    if leg.station != nil {
                        control(switchTitle(leg), icon: "arrow.triangle.2.circlepath", id: "switch") { navigator.switchStation() }
                            .disabled(navigator.isReplanning)
                    }
                    if let done = doneTitle(leg) {
                        control(done, icon: "checkmark", tint: leg.route.mode.color, id: "done") { navigator.advance() }
                    }
                }
            }
            .modifier(BikeFloatingCard())
            .confirmationDialog("要結束導航嗎？", isPresented: $confirmsEnd, titleVisibility: .visible) {
                Button("結束導航", role: .destructive, action: onEnd)
                Button("繼續導航", role: .cancel) {}
            }
            .accessibilityElement(children: .contain)
            .accessibilityIdentifier("bike.nav")
        }
    }

    private func title(_ leg: BikeTripLeg, _ plan: BikeTripPlan) -> String {
        switch leg.kind {
        case .walkToBike(let s): return "步行到「\(s.name)」借車"
        case .ride(let from, let to):
            return navigator.isAtBorrowStation ? "在「\(from.name)」借車後出發" : "騎到「\(to.name)」還車"
        case .walkToDestination: return "步行到「\(plan.destination.name)」"
        }
    }

    private func switchTitle(_ leg: BikeTripLeg) -> String {
        if case .ride = leg.kind, !navigator.isAtBorrowStation { return "沒位換站" }
        return "沒車換站"
    }

    private func doneTitle(_ leg: BikeTripLeg) -> String? {
        switch leg.kind {
        case .walkToBike: return "已借到車"
        case .ride: return navigator.isAtBorrowStation ? nil : "已還車"
        case .walkToDestination: return "已抵達"
        }
    }

    /// 步行 → 騎車 → 步行，目前這段用顏色標出
    private func progress(_ plan: BikeTripPlan) -> some View {
        HStack(spacing: 6) {
            ForEach(Array(plan.legs.enumerated()), id: \.element.id) { i, leg in
                let color = i == navigator.legIndex ? leg.route.mode.color : Color(uiColor: .tertiaryLabel)
                HStack(spacing: 5) {
                    Image(systemName: i < navigator.legIndex ? "checkmark" : leg.route.mode.icon).font(.system(size: 12, weight: .bold))
                    Capsule().fill(color).frame(height: 4)
                }
                .foregroundStyle(color)
            }
        }
        .accessibilityHidden(true)
    }

    private func control(_ title: String, icon: String, tint: Color = .primary, id: String,
                         action: @escaping () -> Void) -> some View {
        Button(action: action) {
            VStack(spacing: 4) {
                Image(systemName: icon).font(.system(size: 17, weight: .semibold)).frame(height: 20)
                Text(title).font(.caption2.weight(.medium)).lineLimit(1).minimumScaleFactor(0.8)
            }
            .foregroundStyle(tint)
            .frame(maxWidth: .infinity, minHeight: 50)
            .background(RoundedRectangle(cornerRadius: 12, style: .continuous).fill(Color(uiColor: .secondarySystemBackground)))
            .contentShape(Rectangle())
        }
        .buttonStyle(.plain)
        .accessibilityLabel(title)
        .accessibilityIdentifier("bike.nav.\(id)")
    }
}

/// 抵達目的地
struct BikeArrivedCard: View {
    let name: String
    let onDone: () -> Void
    @Environment(\.theme) private var theme

    var body: some View {
        HStack(spacing: 12) {
            Image(systemName: "flag.checkered").font(.title2).foregroundStyle(theme.accent)
            VStack(alignment: .leading, spacing: 2) {
                Text("已抵達").font(.headline)
                Text(name).font(.subheadline).foregroundStyle(.secondary).lineLimit(2)
            }
            Spacer(minLength: 0)
            Button("完成", action: onDone)
                .font(.subheadline.weight(.semibold))
                .buttonStyle(.borderedProminent)
                .buttonBorderShape(.capsule)
                .tint(theme.accent)
                .accessibilityIdentifier("bike.nav.finish")
        }
        .modifier(BikeFloatingCard())
    }
}

/// 浮在地圖上的卡片底（同站點詳情卡片）
private struct BikeFloatingCard: ViewModifier {
    func body(content: Content) -> some View {
        content
            .padding(16)
            .frame(maxWidth: .infinity, alignment: .leading)
            .background(RoundedRectangle(cornerRadius: 20, style: .continuous).fill(Color(uiColor: .systemBackground)))
            .shadow(color: .black.opacity(0.18), radius: 14, y: 4)
    }
}
