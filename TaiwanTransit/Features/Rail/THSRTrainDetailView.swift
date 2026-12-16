import SwiftUI

/// 高鐵班次詳細：每一站的到站／發車時間（含不停靠的「通過」站），並標示從目前車站出發所需時間。
struct THSRTrainDetailView: View {
    let train: THSRTrain
    /// 從哪一站點進來（標示為「本站」）
    let stationID: String
    let date: Date

    @Environment(\.theme) private var theme
    /// 預設只顯示發車時間；點「詳細時刻」同時顯示到站與發車（與臺鐵班次詳細共用）
    @AppStorage(RailTimeColumns.storageKey) private var detailedTimes = false

    private var isToday: Bool { Calendar.current.isDateInToday(date) }
    private var nowMinutes: Int? { Fmt.minutes(ofDay: Fmt.time(Date())) }
    private var originTime: Int? { train.stop(at: stationID)?.time.flatMap(Fmt.minutes(ofDay:)) }

    var body: some View {
        List {
            Section {
                HStack(spacing: 14) {
                    Text(train.kind.badge)
                        .font(.system(size: 26, weight: .medium))
                        .foregroundStyle(.white)
                        .frame(width: 52, height: 52)
                        .background(Circle().fill(Color(hex: train.kind.colorHex)))
                    VStack(alignment: .leading, spacing: 3) {
                        HStack(spacing: 6) {
                            Text("\(train.trainNo) 車次").font(.title3.bold())
                            Text(train.isSouthbound ? "南下" : "北上")
                                .font(.caption.weight(.semibold))
                                .padding(.horizontal, 6).padding(.vertical, 2)
                                .background(Capsule().fill(theme.accent.opacity(0.15)))
                                .foregroundStyle(theme.accent)
                        }
                        Text("\(train.originName) → \(train.destinationName)・\(train.kind.title)")
                            .font(.subheadline).foregroundStyle(.secondary)
                        Text(Fmt.displayDate(date)).font(.caption).foregroundStyle(.secondary)
                    }
                }
                .padding(.vertical, 4)
                if let note = train.note {
                    Text(note).font(.footnote).foregroundStyle(.secondary)
                }
            }

            Section {
                // 只列出有停靠的車站（通過不停的站不顯示）
                ForEach(Array(train.stops.enumerated()), id: \.element.id) { index, stop in
                    stationRow(stop.stationID, isFirst: index == 0, isLast: index == train.stops.count - 1)
                        .listRowInsets(EdgeInsets(top: 0, leading: 16, bottom: 0, trailing: 16))
                        .listRowSeparator(.hidden)
                }
            } header: {
                RailStopsHeader(title: "停靠站", detailed: $detailedTimes, tint: theme.accent)
            }
        }
        .listStyle(.insetGrouped)
        .navigationTitle("\(train.trainNo) 車次")
        .navigationBarTitleDisplayMode(.inline)
    }

    private func stationRow(_ sid: String, isFirst: Bool, isLast: Bool) -> some View {
        let stop = train.stop(at: sid)
        let isCurrent = sid == stationID
        let passed: Bool = {
            guard isToday, let now = nowMinutes, let t = stop?.time.flatMap(Fmt.minutes(ofDay:)) else { return false }
            return t < now
        }()
        let accent = Color(hex: train.kind.colorHex)
        return HStack(spacing: 10) {
            // 路線時間軸
            VStack(spacing: 0) {
                Rectangle().fill(isFirst ? Color.clear : accent.opacity(0.5)).frame(width: 3)
                Circle()
                    .fill(stop == nil ? Color(uiColor: .systemBackground) : (isCurrent ? accent : Color(uiColor: .systemBackground)))
                    .frame(width: stop == nil ? 8 : 14, height: stop == nil ? 8 : 14)
                    .overlay(Circle().strokeBorder(stop == nil ? Color(uiColor: .systemGray3) : accent, lineWidth: 3))
                Rectangle().fill(isLast ? Color.clear : accent.opacity(0.5)).frame(width: 3)
            }
            .frame(width: 24)

            VStack(alignment: .leading, spacing: 2) {
                HStack(spacing: 6) {
                    Text(THSRLine.name(of: sid))
                        .font(.system(size: 17, weight: isCurrent ? .bold : .regular))
                        .foregroundStyle(stop == nil ? .secondary : .primary)
                    if isCurrent {
                        Text("本站").font(.caption2.weight(.bold)).foregroundStyle(.white)
                            .padding(.horizontal, 5).padding(.vertical, 1)
                            .background(Capsule().fill(accent))
                    }
                }
                if let rel = relativeText(for: stop) {
                    Text(rel).font(.caption2).foregroundStyle(.secondary)
                }
            }
            .frame(maxWidth: .infinity, alignment: .leading)

            if detailedTimes {
                Text(stop?.arrival ?? "—")
                    .frame(width: RailTimeColumns.columnWidth)
                    .foregroundStyle(stop?.arrival == nil ? .tertiary : .primary)
                Text(stop?.departure ?? "—")
                    .frame(width: RailTimeColumns.columnWidth)
                    .foregroundStyle(stop?.departure == nil ? .tertiary : .primary)
            } else if isCurrent {
                // 上車站：抵達與發車都顯示（列車起站沒有抵達）
                let arrival = isFirst ? nil : stop?.arrival
                RailBoardingTimeCell(hasArrival: arrival != nil) {
                    Text(arrival ?? "—")
                } departure: {
                    Text(stop?.departure ?? "—").foregroundStyle(stop?.departure == nil ? .tertiary : .primary)
                }
            } else {
                // 其他站只顯示抵達；列車起站沒有抵達時間，改顯示發車時間
                let arrival = isFirst ? nil : stop?.arrival
                let time = arrival ?? stop?.departure
                RailSimpleTimeCell {
                    Text(time ?? "—").foregroundStyle(time == nil ? .tertiary : .primary)
                }
            }
        }
        .font(.system(size: 16, design: .monospaced))
        .frame(minHeight: stop == nil ? 40 : 54)
        .opacity(passed ? 0.45 : 1)
        .background(isCurrent ? accent.opacity(0.08) : Color.clear)
        .accessibilityElement(children: .combine)
    }

    /// 相對本站的時間：之後的站只顯示時間長度（例如「45 分」「1 小時 20 分」），與臺鐵一致
    private func relativeText(for stop: THSRStopTime?) -> String? {
        guard let stop, stop.stationID != stationID, let origin = originTime,
              let t = (stop.arrival ?? stop.departure).flatMap(Fmt.minutes(ofDay:)) else { return nil }
        let diff = t - origin
        if diff > 0 { return Fmt.duration(minutes: diff) }
        if diff < 0 { return "本站前 \(Fmt.duration(minutes: -diff))" }
        return nil
    }
}
