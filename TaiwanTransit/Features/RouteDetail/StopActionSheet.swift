import SwiftUI

/// 點選站牌後的動作：加入收藏、到站提醒、查看此站所有路線。
struct StopActionSheet: View {
    let route: BusRoute
    let stop: BusStop
    let direction: Int
    let state: ArrivalState?
    let vehicles: [BusVehicle]

    @Environment(FavoritesStore.self) private var favorites
    @Environment(ReminderManager.self) private var reminders
    @Environment(AppSettings.self) private var settings
    @Environment(AppRouter.self) private var router
    @Environment(\.theme) private var theme
    @Environment(\.dismiss) private var dismiss
    @State private var message: String?

    var body: some View {
        let groupIDs = favorites.groupIDs(containing: route, stopID: stop.id)
        let reminderOn = reminders.isActive(route: route, stopID: stop.id)
        NavigationStack {
            List {
                Section {
                    HStack(spacing: 14) {
                        ETAPill(state: state)
                        VStack(alignment: .leading, spacing: 3) {
                            Text(stop.name).font(.title3.weight(.semibold))
                            Text("\(route.name)・\(route.headsign(direction: direction))").font(.subheadline).foregroundStyle(.secondary)
                        }
                    }
                    if !vehicles.isEmpty {
                        HStack {
                            Text(vehicles.contains(where: \.isAtStop) ? "在站公車" : "最近公車").font(.footnote).foregroundStyle(.secondary)
                            ForEach(vehicles) { PlateBadge(vehicle: $0) }
                        }
                    }
                    if let message {
                        Text(message).font(.footnote).foregroundStyle(theme.accent)
                    }
                }

                Section("收藏") {
                    ForEach(favorites.groups) { group in
                        Button {
                            favorites.toggle(route: route, stopID: stop.id, stopName: stop.name, direction: direction, in: group.id)
                        } label: {
                            HStack {
                                Image(systemName: groupIDs.contains(group.id) ? "heart.fill" : "heart")
                                    .foregroundStyle(groupIDs.contains(group.id) ? Color.etaRed : .secondary)
                                Text(groupIDs.contains(group.id) ? "已加入「\(group.title)」" : "加入「\(group.title)」")
                                    .foregroundStyle(.primary)
                            }
                        }
                    }
                }

                Section("到站提醒") {
                    if reminderOn {
                        Button(role: .destructive) {
                            reminders.cancel(route: route, stopID: stop.id)
                            message = "已取消到站提醒"
                        } label: {
                            Label("取消到站提醒", systemImage: "bell.slash")
                        }
                    } else {
                        Menu {
                            ForEach(AppSettings.reminderOptions, id: \.self) { m in
                                Button("到站前 \(m) 分鐘") { setReminder(lead: m) }
                            }
                        } label: {
                            Label("到站前 \(settings.reminderLeadMinutes) 分鐘提醒我", systemImage: "bell")
                        }
                    }
                }

                Section {
                    Button {
                        dismiss()
                        router.push(.stationAt(name: stop.name, point: stop.location, source: route.source))
                    } label: {
                        Label("查看此站所有路線", systemImage: "list.bullet.rectangle")
                    }
                    .disabled(!stop.location.isValid)
                }
            }
            .navigationTitle("站牌")
            .navigationBarTitleDisplayMode(.inline)
            .toolbar {
                ToolbarItem(placement: .confirmationAction) { Button("完成") { dismiss() } }
            }
        }
        .tint(theme.accent)
    }

    private func setReminder(lead: Int) {
        Task {
            message = await reminders.set(route: route, stopID: stop.id, stopName: stop.name, direction: direction,
                                          leadMinutes: lead, current: state)
        }
    }
}

/// 路線資訊（營運業者、首末班、班距、票價…）。
struct RouteInfoSheet: View {
    let route: BusRoute
    @Environment(\.dismiss) private var dismiss
    @Environment(\.theme) private var theme

    var body: some View {
        NavigationStack {
            List {
                Section("路線") {
                    LabeledContent("路線名稱", value: route.name)
                    if !route.endpointsText.isEmpty { LabeledContent("起訖站", value: route.endpointsText) }
                    if !route.cityName.isEmpty { LabeledContent("區域", value: route.cityName) }
                    LabeledContent("資料來源", value: route.source.displayName)
                }
                if !route.details.isEmpty {
                    Section("營運資訊") {
                        ForEach(route.details) { item in
                            if let url = item.url {
                                Link(destination: url) {
                                    LabeledContent(item.title) { Image(systemName: "arrow.up.right.square") }
                                }
                            } else {
                                VStack(alignment: .leading, spacing: 4) {
                                    Text(item.title).font(.caption).foregroundStyle(.secondary)
                                    Text(item.value).font(.body)
                                }
                                .padding(.vertical, 2)
                            }
                        }
                    }
                }
                Section {
                    Text("資料僅供參考，實際以業者公告為準。").font(.footnote).foregroundStyle(.secondary)
                }
            }
            .navigationTitle("\(route.name) 路線資訊")
            .navigationBarTitleDisplayMode(.inline)
            .toolbar {
                ToolbarItem(placement: .confirmationAction) { Button("完成") { dismiss() } }
            }
        }
        .tint(theme.accent)
    }
}
