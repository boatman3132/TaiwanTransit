import SwiftUI

/// 點選站牌後的動作：查看此站所有路線、加入收藏、到站提醒（單次或 N 分鐘內持續）。
struct StopActionSheet: View {
    let route: BusRoute
    let stop: BusStop
    let direction: Int
    let state: ArrivalState?
    let vehicles: [BusVehicle]
    /// 一起加入收藏的站牌（例如紅7 這站的紅7區）
    var companions: [FavoritesStore.Entry] = []

    @Environment(FavoritesStore.self) private var favorites
    @Environment(ReminderManager.self) private var reminders
    @Environment(AppSettings.self) private var settings
    @Environment(AppRouter.self) private var router
    @Environment(\.theme) private var theme
    @Environment(\.dismiss) private var dismiss
    @State private var message: String?
    /// 這次提醒的設定；未調整前沿用「設定」裡的預設值
    @State private var leadOverride: Int?
    @State private var continuousOverride: Bool?

    private var lead: Int { leadOverride ?? settings.reminderLeadMinutes }
    private var continuous: Bool { continuousOverride ?? settings.reminderContinuous }
    private var leadBinding: Binding<Int> { Binding { lead } set: { leadOverride = $0 } }
    private var continuousBinding: Binding<Bool> { Binding { continuous } set: { continuousOverride = $0 } }

    var body: some View {
        let groupIDs = favorites.groupIDs(containing: route, stopID: stop.id)
        let reminderOn = reminders.isActive(route: route, stopID: stop.id)
        NavigationStack {
            List {
                Section {
                    Button {
                        dismiss()
                        router.push(.stationAt(name: stop.name, point: stop.location, source: route.source))
                    } label: {
                        Label("查看此站所有路線", systemImage: "list.bullet.rectangle")
                    }
                    .disabled(!stop.location.isValid)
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
                    // 預設加入「最愛」：排在第一個；沒有「最愛」群組時也先列出，點了會新建
                    if favorites.defaultGroup == nil {
                        Button {
                            favorites.toggleInDefaultGroup(route: route, stopID: stop.id, stopName: stop.name, direction: direction,
                                                           location: stop.location, companions: companions)
                        } label: {
                            groupLabel(title: FavoritesData.defaultGroupName, added: false)
                        }
                    }
                    ForEach(orderedGroups) { group in
                        Button {
                            favorites.toggle(route: route, stopID: stop.id, stopName: stop.name, direction: direction,
                                             location: stop.location, companions: companions, in: group.id)
                        } label: {
                            groupLabel(title: group.title, added: groupIDs.contains(group.id))
                        }
                    }
                }

                Section {
                    if let active = reminders.reminder(route: route, stopID: stop.id) {
                        Label(active.continuous
                              ? "\(active.leadMinutes) 分鐘內每分鐘提醒"
                              : "到站前 \(active.leadMinutes) 分鐘提醒",
                              systemImage: "bell.fill")
                        Button(role: .destructive) {
                            reminders.cancel(route: route, stopID: stop.id)
                            message = "已取消到站提醒"
                        } label: {
                            Label("取消到站提醒", systemImage: "bell.slash")
                        }
                    } else {
                        Stepper(value: leadBinding, in: AppSettings.reminderMinuteRange) {
                            LabeledContent("提醒時間", value: "到站前 \(lead) 分鐘")
                        }
                        Toggle("\(lead) 分鐘內每分鐘持續提醒", isOn: continuousBinding)
                        Button {
                            setReminder()
                        } label: {
                            Label(continuous ? "開始持續提醒" : "到站前 \(lead) 分鐘提醒我", systemImage: "bell")
                        }
                    }
                } header: {
                    Text("到站提醒")
                } footer: {
                    if !reminderOn && continuous {
                        Text("公車在 \(lead) 分鐘內進站時，每分鐘通知一次，直到公車進站。")
                    }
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

    /// 「最愛」群組排第一，其餘照原順序。
    private var orderedGroups: [FavoriteGroup] {
        let defaultID = favorites.defaultGroup?.id
        return favorites.groups.filter { $0.id == defaultID } + favorites.groups.filter { $0.id != defaultID }
    }

    private func groupLabel(title: String, added: Bool) -> some View {
        HStack {
            Image(systemName: added ? "heart.fill" : "heart")
                .foregroundStyle(added ? Color.etaRed : .secondary)
            Text(added ? "已加入「\(title)」" : "加入「\(title)」")
                .foregroundStyle(.primary)
        }
    }

    private func setReminder() {
        let lead = lead, continuous = continuous
        Task {
            message = await reminders.set(route: route, stopID: stop.id, stopName: stop.name, direction: direction,
                                          leadMinutes: lead, continuous: continuous, current: state)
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
