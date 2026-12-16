import WidgetKit
import SwiftUI
import AppIntents
#if WIDGET_SNAPSHOT_TESTS
@testable import TaiwanTransit
#endif

// MARK: - 設定：選擇收藏群組

struct FavoriteGroupEntity: AppEntity {
    var id: String
    var name: String

    static var typeDisplayRepresentation: TypeDisplayRepresentation = "收藏群組"
    static var defaultQuery = FavoriteGroupQuery()

    var displayRepresentation: DisplayRepresentation { DisplayRepresentation(title: "\(name)") }
}

struct FavoriteGroupQuery: EntityQuery {
    private func all() -> [FavoriteGroupEntity] {
        FavoritesPersistence.load().groups.map { FavoriteGroupEntity(id: $0.id.uuidString, name: $0.title) }
    }

    func entities(for identifiers: [String]) async throws -> [FavoriteGroupEntity] {
        all().filter { identifiers.contains($0.id) }
    }

    func suggestedEntities() async throws -> [FavoriteGroupEntity] { all() }

    func defaultResult() async -> FavoriteGroupEntity? {
        let data = FavoritesPersistence.load()
        let group = data.groups.first { !data.items(in: $0.id).isEmpty } ?? data.groups.first
        return group.map { FavoriteGroupEntity(id: $0.id.uuidString, name: $0.title) }
    }
}

struct SelectGroupIntent: WidgetConfigurationIntent {
    static var title: LocalizedStringResource = "選擇收藏群組"
    static var description = IntentDescription("顯示哪一個收藏群組的到站時間")

    @Parameter(title: "群組")
    var group: FavoriteGroupEntity?
}

// MARK: - Timeline

struct FavoriteArrival: Identifiable, Hashable {
    var item: FavoriteItem
    var state: ArrivalState?
    var id: UUID { item.id }
}

struct FavoritesEntry: TimelineEntry {
    var date: Date
    var groupName: String
    var rows: [FavoriteArrival]
    var themeID: String
    var error: String?
    var isPlaceholder = false
}

struct FavoritesProvider: AppIntentTimelineProvider {
    func placeholder(in context: Context) -> FavoritesEntry {
        FavoritesEntry(date: Date(), groupName: "最愛", rows: Self.sampleRows, themeID: AppTheme.all[0].id, isPlaceholder: true)
    }

    func snapshot(for configuration: SelectGroupIntent, in context: Context) async -> FavoritesEntry {
        if context.isPreview && FavoritesPersistence.load().items.isEmpty {
            return placeholder(in: context)
        }
        return await makeEntry(for: configuration)
    }

    func timeline(for configuration: SelectGroupIntent, in context: Context) async -> Timeline<FavoritesEntry> {
        let entry = await makeEntry(for: configuration)
        // 小工具無法秒級更新；每 5 分鐘請系統重新整理
        return Timeline(entries: [entry], policy: .after(Date().addingTimeInterval(5 * 60)))
    }

    private func makeEntry(for configuration: SelectGroupIntent) async -> FavoritesEntry {
        let data = FavoritesPersistence.load()
        let themeID = AppGroup.defaults.string(forKey: "settings.theme") ?? AppTheme.all[0].id
        let group = configuration.group.flatMap { g in data.groups.first { $0.id.uuidString == g.id } }
            ?? data.groups.first { !data.items(in: $0.id).isEmpty }
            ?? data.groups.first
        guard let group else {
            return FavoritesEntry(date: Date(), groupName: "最愛", rows: [], themeID: themeID)
        }
        let items = Array(data.items(in: group.id).prefix(6))
        guard !items.isEmpty else {
            return FavoritesEntry(date: Date(), groupName: group.title, rows: [], themeID: themeID)
        }
        do {
            let arrivals = try await BusProviders.arrivals(for: items.map(\.ref))
            return FavoritesEntry(date: Date(), groupName: group.title,
                                  rows: items.map { FavoriteArrival(item: $0, state: arrivals[$0.key] ?? .unknown) },
                                  themeID: themeID)
        } catch {
            return FavoritesEntry(date: Date(), groupName: group.title,
                                  rows: items.map { FavoriteArrival(item: $0, state: nil) },
                                  themeID: themeID, error: "無法更新")
        }
    }

    static var sampleRows: [FavoriteArrival] {
        let route = BusRoute(source: .taipeiOpenData, providerID: "0", name: "307", departure: "板橋", destination: "撫遠街",
                             city: "Taipei", cityName: "雙北", operatorName: "")
        let route2 = BusRoute(source: .taipeiOpenData, providerID: "1", name: "225", departure: "民生社區", destination: "三重",
                              city: "Taipei", cityName: "雙北", operatorName: "")
        let route3 = BusRoute(source: .taipeiOpenData, providerID: "2", name: "1", departure: "萬華", destination: "松仁路",
                              city: "Taipei", cityName: "雙北", operatorName: "")
        func item(_ r: BusRoute, _ stop: String, _ dir: Int) -> FavoriteItem {
            FavoriteItem(id: UUID(), groupID: FavoritesData.favoritesGroupID, route: r, stopID: stop, stopName: stop, direction: dir, addedAt: Date())
        }
        return [
            FavoriteArrival(item: item(route, "新東里", 1), state: .seconds(40)),
            FavoriteArrival(item: item(route3, "捷運公館站", 1), state: .seconds(150)),
            FavoriteArrival(item: item(route2, "三重國小", 0), state: .seconds(200)),
        ]
    }
}

// MARK: - Views

struct WidgetETAPill: View {
    let state: ArrivalState?
    var large = false

    var body: some View {
        let d = (state ?? .unknown).display
        let color: Color = {
            switch d.tone {
            case .arriving: return .etaRed
            case .approaching: return Color(hex: "#3BA57A")
            case .normal: return Color(white: 0.3)
            case .inactive: return Color(white: 0.6)
            }
        }()
        let size: CGFloat = d.unit != nil ? (large ? 22 : 17) : (large ? 13 : 11)
        Group {
            if let note = d.note {
                VStack(spacing: -1) {
                    Text(note).font(.system(size: large ? 8 : 7, weight: .medium)).opacity(0.8)
                    Text(d.text).font(.system(size: large ? 12 : 10, weight: .semibold))
                }
            } else {
                HStack(alignment: .firstTextBaseline, spacing: 1) {
                    Text(state == nil ? "--" : d.text)
                        .font(.system(size: size, weight: d.unit != nil ? .regular : .semibold, design: .rounded))
                        .minimumScaleFactor(0.7)
                    if let u = d.unit { Text(u).font(.system(size: 9)) }
                }
            }
        }
        .lineLimit(1)
        .foregroundStyle(color)
        .frame(width: large ? 70 : 58, height: large ? 32 : 26)
        .overlay(Capsule().strokeBorder(color, lineWidth: 1.3))
    }
}

/// 從環境取得小工具尺寸後交給 FavoritesWidgetView。
struct FamilyAwareWidgetView: View {
    let entry: FavoritesEntry
    @Environment(\.widgetFamily) private var family

    var body: some View {
        FavoritesWidgetView(entry: entry, family: family)
    }
}

struct FavoritesWidgetView: View {
    let entry: FavoritesEntry
    let family: WidgetFamily

    private var theme: AppTheme { AppTheme.with(id: entry.themeID) }

    var body: some View {
        switch family {
        case .accessoryRectangular: accessory
        case .accessoryInline: inline
        case .systemSmall: small
        case .systemLarge: large
        default: medium
        }
    }

    private var header: some View {
        HStack(spacing: 5) {
            Image(systemName: "bus.fill").font(.system(size: 11, weight: .bold))
            Text("即時查").font(.system(size: 12, weight: .semibold))
            Text(entry.groupName).font(.system(size: 11)).opacity(0.85)
            Spacer()
            Text(entry.error ?? Fmt.time(entry.date)).font(.system(size: 10)).opacity(0.85)
        }
        .foregroundStyle(.white)
    }

    private var emptyView: some View {
        VStack(spacing: 4) {
            Image(systemName: "heart.text.square").font(.title3)
            Text("在 App 中收藏站牌").font(.caption)
        }
        .foregroundStyle(.secondary)
        .frame(maxWidth: .infinity, maxHeight: .infinity)
    }

    private var small: some View {
        VStack(alignment: .leading, spacing: 6) {
            header
            if let row = entry.rows.first {
                Spacer(minLength: 0)
                Text(row.item.stopName).font(.headline).foregroundStyle(.white).lineLimit(1)
                Text("\(row.item.route.name) \(row.item.headsign)").font(.caption).foregroundStyle(.white.opacity(0.85)).lineLimit(1)
                Spacer(minLength: 0)
                WidgetETAPill(state: row.state, large: true)
                    .background(Capsule().fill(.white))
            } else {
                Text("尚無收藏").font(.caption).foregroundStyle(.white.opacity(0.85))
            }
        }
        .widgetURL(entry.rows.first.map { URL(string: "taiwantransit://favorite/\($0.item.id.uuidString)")! } ?? URL(string: "taiwantransit://home"))
        .containerBackground(for: .widget) { theme.gradient }
    }

    private var medium: some View {
        VStack(spacing: 8) {
            header
            if entry.rows.isEmpty {
                emptyView.background(RoundedRectangle(cornerRadius: 12).fill(.white))
            } else {
                HStack(spacing: 0) {
                    ForEach(Array(entry.rows.prefix(3).enumerated()), id: \.element.id) { index, row in
                        Link(destination: URL(string: "taiwantransit://favorite/\(row.item.id.uuidString)")!) {
                            VStack(spacing: 3) {
                                Text(row.item.stopName).font(.system(size: 12, weight: .semibold)).lineLimit(1).minimumScaleFactor(0.7)
                                Text(row.item.route.name).font(.system(size: 17, weight: .bold)).lineLimit(1).minimumScaleFactor(0.6)
                                Text(row.item.headsign).font(.system(size: 9)).foregroundStyle(.secondary).lineLimit(1)
                                WidgetETAPill(state: row.state)
                            }
                            .frame(maxWidth: .infinity)
                            .padding(.vertical, 6)
                        }
                        if index < min(entry.rows.count, 3) - 1 {
                            Divider().padding(.vertical, 8)
                        }
                    }
                }
                .foregroundStyle(.primary)
                .background(RoundedRectangle(cornerRadius: 12).fill(Color(uiColor: .systemBackground)))
            }
        }
        .containerBackground(for: .widget) { theme.gradient }
    }

    private var large: some View {
        VStack(spacing: 8) {
            header
            if entry.rows.isEmpty {
                emptyView.background(RoundedRectangle(cornerRadius: 12).fill(.white))
            } else {
                VStack(spacing: 0) {
                    ForEach(entry.rows.prefix(6)) { row in
                        Link(destination: URL(string: "taiwantransit://favorite/\(row.item.id.uuidString)")!) {
                            HStack(spacing: 10) {
                                WidgetETAPill(state: row.state, large: true)
                                VStack(alignment: .leading, spacing: 1) {
                                    Text("\(row.item.route.name) \(row.item.headsign)").font(.caption).foregroundStyle(.secondary).lineLimit(1)
                                    Text(row.item.stopName).font(.subheadline.weight(.semibold)).lineLimit(1)
                                }
                                Spacer(minLength: 0)
                            }
                            .padding(.horizontal, 10)
                            .frame(maxHeight: .infinity)
                        }
                        if row.id != entry.rows.prefix(6).last?.id { Divider().padding(.leading, 90) }
                    }
                }
                .foregroundStyle(.primary)
                .background(RoundedRectangle(cornerRadius: 12).fill(Color(uiColor: .systemBackground)))
            }
        }
        .containerBackground(for: .widget) { theme.gradient }
    }

    private var accessory: some View {
        VStack(alignment: .leading, spacing: 1) {
            if let row = entry.rows.first {
                Text("\(row.item.route.name)・\(row.item.stopName)").font(.headline).lineLimit(1)
                Text(row.state?.spokenText ?? "--").font(.body)
                Text(row.item.headsign).font(.caption).lineLimit(1)
            } else {
                Text("搭車通").font(.headline)
                Text("尚無收藏站牌").font(.caption)
            }
        }
        .containerBackground(for: .widget) { Color.clear }
    }

    private var inline: some View {
        Group {
            if let row = entry.rows.first {
                Text("\(row.item.route.name) \(row.state?.spokenText ?? "--")")
            } else {
                Text("搭車通")
            }
        }
        .containerBackground(for: .widget) { Color.clear }
    }
}

