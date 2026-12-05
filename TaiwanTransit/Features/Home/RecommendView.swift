import SwiftUI

/// 首頁「推薦」分頁：快速功能（一次顯示全部）。這頁沒有到站時間，所以不顯示更新倒數，也不自動更新。
struct RecommendView: View {
    @Environment(LocationManager.self) private var location

    var body: some View {
        ScrollView {
            VStack(spacing: 18) {
                QuickTilesRow()
                    .padding(.top, 14)

                if location.isDenied {
                    locationHint
                }
            }
            .padding(.bottom, 20)
        }
    }

    private var locationHint: some View {
        Button {
            if let url = URL(string: UIApplication.openSettingsURLString) { UIApplication.shared.open(url) }
        } label: {
            Label("未開啟定位，目前以臺北車站為中心。點此開啟定位權限。", systemImage: "location.slash")
                .font(.footnote)
                .foregroundStyle(.secondary)
                .padding(10)
                .frame(maxWidth: .infinity, alignment: .leading)
                .background(RoundedRectangle(cornerRadius: 10).fill(Color(uiColor: .secondarySystemBackground)))
        }
        .buttonStyle(.plain)
        .padding(.horizontal)
    }
}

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

/// 快速功能磚：依螢幕寬度平均分配，不需左右滑動。
/// 公車、YouBike、臺鐵、捷運已在最下方分頁列，這裡只放分頁列沒有的功能，按鈕做大一點。
struct QuickTilesRow: View {
    @Environment(AppRouter.self) private var router
    @Environment(\.theme) private var theme

    private struct Tile: Identifiable {
        let id: String
        let title: String
        let icon: TransitIcon
        let action: (AppRouter) -> Void
    }

    private let tiles: [Tile] = [
        Tile(id: "nearby", title: "附近站牌", icon: .symbol("mappin.and.ellipse")) { $0.push(.nearbyMap) },
        Tile(id: "transitMap", title: "大眾運輸地圖", icon: .symbol("map")) { $0.push(.transitMap) },
        Tile(id: "thsr", title: "高鐵時刻", icon: .image("LogoTHSR")) { $0.push(.rail(.thsr)) },
    ]

    @Environment(\.dynamicTypeSize) private var typeSize

    /// 一般字級並排；輔助使用的超大字級改成每列一個，避免文字被擠到看不清楚
    private var columns: [GridItem] {
        Array(repeating: GridItem(.flexible(), spacing: 12), count: typeSize.isAccessibilitySize ? 1 : tiles.count)
    }

    var body: some View {
        LazyVGrid(columns: columns, spacing: 12) {
            ForEach(tiles) { tile in
                Button { tile.action(router) } label: {
                    VStack(spacing: 10) {
                        TransitIconView(icon: tile.icon, color: theme.accent, size: 48, symbolSize: 38)
                            .frame(height: 48)
                        Text(tile.title)
                            .font(.headline)
                            .foregroundStyle(theme.accent)
                            .lineLimit(1)
                            .minimumScaleFactor(0.7)
                    }
                    .padding(.horizontal, 8)
                    .frame(maxWidth: .infinity, minHeight: 120)
                    .background(RoundedRectangle(cornerRadius: 16).fill(theme.accent.opacity(0.09)))
                    .contentShape(RoundedRectangle(cornerRadius: 16))
                }
                .buttonStyle(.plain)
                .accessibilityIdentifier("tile.\(tile.id)")
            }
        }
        .padding(.horizontal)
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
                    ETAPill(state: state)
                    VStack(alignment: .leading, spacing: 2) {
                        Text(stop.route.name).font(.headline)
                        Text(stop.headsign).font(.caption).foregroundStyle(.secondary).lineLimit(1)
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
