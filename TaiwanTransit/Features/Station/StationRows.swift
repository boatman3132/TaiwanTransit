import SwiftUI

/// 站位、站牌列表共用的小元件（距離、路線列）。

struct DistanceChip: View {
    let meters: Double

    var body: some View {
        Text(Fmt.distance(meters))
            .font(.caption2.weight(.medium))
            .foregroundStyle(.secondary)
            .padding(.horizontal, 7)
            .padding(.vertical, 2)
            .background(Capsule().fill(Color(uiColor: .tertiarySystemFill)))
    }
}

/// 站位上一條路線的列（到站時間、路線、方向、收藏）。
struct StationStopRow: View {
    let stop: StationRouteStop
    let state: ArrivalState?
    /// 同站成對的主線／區間車（紅7 ↔ 紅7區）：收藏時一起加入、一起移除
    var companion: StationRouteStop? = nil
    @Environment(AppRouter.self) private var router
    @Environment(FavoritesStore.self) private var favorites
    @Environment(\.theme) private var theme

    var body: some View {
        HStack(spacing: 14) {
            Button {
                router.push(.route(stop.route, focusStopID: stop.stopID, direction: stop.direction))
            } label: {
                HStack(spacing: 14) {
                    ETAPill(state: state, marksUnsure: true)
                    VStack(alignment: .leading, spacing: 2) {
                        Text(stop.route.name).font(.headline)
                        Text([stop.headsign, state?.departureText()].compactMap { $0 }.joined(separator: "・"))
                            .font(.caption).foregroundStyle(.secondary).lineLimit(1)
                    }
                    Spacer(minLength: 0)
                }
                .contentShape(Rectangle())
            }
            .buttonStyle(.plain)

            let isFav = favorites.isInDefaultGroup(route: stop.route, stopID: stop.stopID)
            Button {
                favorites.toggleInDefaultGroup(route: stop.route, stopID: stop.stopID, stopName: stop.stopName,
                                               direction: stop.direction, location: stop.signLocation,
                                               companions: companion.map {
                                                   [FavoritesStore.Entry(route: $0.route, stopID: $0.stopID, stopName: $0.stopName,
                                                                         direction: $0.direction, location: $0.signLocation)]
                                               } ?? [])
            } label: {
                Image(systemName: isFav ? "heart.fill" : "heart")
                    .font(.system(size: 20))
                    .foregroundStyle(isFav ? Color.etaRed : Color(uiColor: .systemGray3))
                    .frame(width: 40, height: 40)
            }
            .buttonStyle(.plain)
            .accessibilityLabel(isFav ? "取消收藏" : "加入最愛")
        }
        .padding(.horizontal)
        .padding(.vertical, 8)
    }
}

/// 公共自行車站列。
struct BikeStationRow: View {
    let station: BikeStation
    @Environment(\.theme) private var theme

    var body: some View {
        HStack(spacing: 14) {
            VStack(spacing: 0) {
                Text("\(station.availableBikes)")
                    .font(.system(size: 22, weight: .medium, design: .rounded))
                    .foregroundStyle(station.availableBikes == 0 ? Color.etaRed : theme.accent)
                Text("可借").font(.system(size: 10)).foregroundStyle(.secondary)
            }
            .frame(width: 58, height: 44)
            .background(RoundedRectangle(cornerRadius: 10).strokeBorder(Color(uiColor: .systemGray4)))

            VStack(alignment: .leading, spacing: 3) {
                Text(station.name).font(.headline).lineLimit(1)
                HStack(spacing: 8) {
                    if let e = station.electricBikes, let g = station.generalBikes {
                        Text("一般 \(g)・電輔 \(e)")
                    }
                    Text("可還 \(station.emptyDocks)")
                    if !station.isActive { Text("暫停營運").foregroundStyle(Color.etaRed) }
                }
                .font(.caption)
                .foregroundStyle(.secondary)
            }
            Spacer(minLength: 0)
            VStack(alignment: .trailing, spacing: 3) {
                Text(Fmt.distance(station.distance)).font(.caption).foregroundStyle(.secondary)
                Text(station.systemName).font(.system(size: 10)).foregroundStyle(.tertiary)
            }
        }
        .padding(.horizontal)
        .padding(.vertical, 6)
        .contentShape(Rectangle())
    }
}
