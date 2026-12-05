import Foundation

/// 站牌詳細頁的一個行進方向（例如同一條路上往東、往西的公車分開顯示）。
struct StationDirectionGroup: Hashable, Identifiable, Sendable {
    /// 顯示名稱，例如「往東」「往西北」「北側站牌」
    var title: String
    /// 行進方位角（度，正北 0、順時針）；依站牌位置分組時為 nil
    var bearing: Double?
    /// 組內最常見的下一站
    var nextStopName: String?
    var stops: [StationRouteStop]
    var id: String { title }
}

/// 同一行進方向裡，下一站相同的路線（例如都往東，但有的下一站是捷運士林站、有的是士林）。
struct NextStopGroup: Hashable, Identifiable, Sendable {
    /// 下一站；終點站或沒有站序資料時為 nil
    var nextStopName: String?
    var stops: [StationRouteStop]
    var id: String { nextStopName ?? "" }
}

enum StationDirectionGrouping {
    /// 行進方向與群組平均方向相差多少度以內算同一群
    static let clusterTolerance: Double = 50

    /// 依公車在此站的行進方向分組。
    ///
    /// - 有行進方位角的站牌：依方位角分群（相差 50° 以內同一群），以八方位命名（往東、往東北…）。
    /// - 沒有方位角的（例如 TDX 站位、無站序資料）：依實體站牌位置分在站位中心的哪一側。
    /// - 只有一群時回傳單一群組，畫面不需要分開顯示。
    static func group(_ stops: [StationRouteStop]) -> [StationDirectionGroup] {
        guard !stops.isEmpty else { return [] }
        let withHeading = stops.filter { $0.heading != nil }
        let withoutHeading = stops.filter { $0.heading == nil }

        var groups = headingGroups(withHeading)
        if !withoutHeading.isEmpty {
            if groups.isEmpty {
                groups = sideGroups(withoutHeading)
            } else {
                groups.append(StationDirectionGroup(title: "其他", bearing: nil,
                                                    nextStopName: commonNextStop(withoutHeading), stops: withoutHeading))
            }
        }
        if groups.count <= 1 {
            return [StationDirectionGroup(title: "全部", bearing: nil, nextStopName: nil, stops: stops)]
        }
        return groups
    }

    // MARK: - 依行進方向

    private struct Cluster {
        var sumSin = 0.0
        var sumCos = 0.0
        var stops: [StationRouteStop] = []
        var mean: Double { normalized(atan2(sumSin, sumCos) * 180 / .pi) }
        mutating func add(_ stop: StationRouteStop, heading: Double) {
            sumSin += sin(heading * .pi / 180)
            sumCos += cos(heading * .pi / 180)
            stops.append(stop)
        }
    }

    static func headingGroups(_ stops: [StationRouteStop]) -> [StationDirectionGroup] {
        var clusters: [Cluster] = []
        // 依方位角排序，讓分群結果穩定
        for stop in stops.sorted(by: { ($0.heading ?? 0) < ($1.heading ?? 0) }) {
            guard let h = stop.heading else { continue }
            if let i = clusters.indices.min(by: { angleDiff(clusters[$0].mean, h) < angleDiff(clusters[$1].mean, h) }),
               angleDiff(clusters[i].mean, h) <= clusterTolerance {
                clusters[i].add(stop, heading: h)
            } else {
                var c = Cluster()
                c.add(stop, heading: h)
                clusters.append(c)
            }
        }
        // 同一個八方位名稱的群合併（例如兩群都落在「往東」）
        var merged: [String: Cluster] = [:]
        var order: [String] = []
        for c in clusters.sorted(by: { $0.stops.count > $1.stops.count }) {
            let title = "往" + compassName(c.mean)
            if var existing = merged[title] {
                existing.sumSin += c.sumSin
                existing.sumCos += c.sumCos
                existing.stops += c.stops
                merged[title] = existing
            } else {
                merged[title] = c
                order.append(title)
            }
        }
        return order.compactMap { title in
            guard let c = merged[title] else { return nil }
            return StationDirectionGroup(title: title, bearing: c.mean, nextStopName: commonNextStop(c.stops), stops: c.stops)
        }
        .sorted { a, b in
            a.stops.count != b.stops.count ? a.stops.count > b.stops.count : (a.bearing ?? 0) < (b.bearing ?? 0)
        }
    }

    // MARK: - 依站牌位置

    static func sideGroups(_ stops: [StationRouteStop]) -> [StationDirectionGroup] {
        let points = stops.compactMap(\.signLocation).filter(\.isValid)
        guard points.count >= 2 else { return [] }
        let center = GeoPoint(lat: points.map(\.lat).reduce(0, +) / Double(points.count),
                              lon: points.map(\.lon).reduce(0, +) / Double(points.count))
        var bySide: [String: (bearing: Double, stops: [StationRouteStop])] = [:]
        var unplaced: [StationRouteStop] = []
        for stop in stops {
            // 離中心 5 公尺內視為同一點（只有一個站牌時無法分側）
            guard let p = stop.signLocation, p.isValid, p.distance(to: center) > 5 else {
                unplaced.append(stop)
                continue
            }
            let side = center.bearing(to: p)
            let name = compassName(side) + "側站牌"
            bySide[name, default: (side, [])].stops.append(stop)
        }
        guard bySide.count >= 2 else { return [] }
        // bearing 只代表行進方向；依站牌位置分的群不知道行進方向，留 nil（畫面不畫箭頭）
        var groups = bySide.sorted { $0.value.bearing < $1.value.bearing }.map { name, v in
            StationDirectionGroup(title: name, bearing: nil, nextStopName: commonNextStop(v.stops), stops: v.stops)
        }
        if !unplaced.isEmpty {
            groups.append(StationDirectionGroup(title: "其他", bearing: nil, nextStopName: nil, stops: unplaced))
        }
        return groups
    }

    // MARK: - 工具

    /// 八方位中文名稱：北、東北、東、東南、南、西南、西、西北
    static func compassName(_ bearing: Double) -> String {
        let names = ["北", "東北", "東", "東南", "南", "西南", "西", "西北"]
        let index = Int((normalized(bearing) + 22.5) / 45) % 8
        return names[index]
    }

    static func angleDiff(_ a: Double, _ b: Double) -> Double {
        let d = abs(normalized(a) - normalized(b))
        return min(d, 360 - d)
    }

    static func normalized(_ degrees: Double) -> Double {
        let d = degrees.truncatingRemainder(dividingBy: 360)
        return d < 0 ? d + 360 : d
    }

    /// 依下一站細分：路線多的排前面，下一站不明的放最後。
    static func byNextStop(_ stops: [StationRouteStop]) -> [NextStopGroup] {
        var order: [String?] = []
        var buckets: [String?: [StationRouteStop]] = [:]
        for stop in stops {
            let trimmed = stop.nextStopName?.trimmingCharacters(in: .whitespaces) ?? ""
            let key: String? = trimmed.isEmpty ? nil : trimmed
            if buckets[key] == nil { order.append(key) }
            buckets[key, default: []].append(stop)
        }
        return order
            .map { NextStopGroup(nextStopName: $0, stops: buckets[$0] ?? []) }
            .sorted { a, b in
                if (a.nextStopName == nil) != (b.nextStopName == nil) { return b.nextStopName == nil }
                if a.stops.count != b.stops.count { return a.stops.count > b.stops.count }
                return (a.nextStopName ?? "") < (b.nextStopName ?? "")
            }
    }

    static func commonNextStop(_ stops: [StationRouteStop]) -> String? {
        let counts = Dictionary(grouping: stops.compactMap(\.nextStopName), by: { $0 }).mapValues(\.count)
        return counts.max { a, b in a.value != b.value ? a.value < b.value : a.key > b.key }?.key
    }

    /// 由路線某方向的站序推算在第 index 站的行進方位角與下一站。
    static func travelInfo(stops: [BusStop], at index: Int) -> (heading: Double?, next: String?) {
        guard stops.indices.contains(index) else { return (nil, nil) }
        let here = stops[index].location
        let next = index + 1 < stops.count ? stops[index + 1] : nil
        let prev = index > 0 ? stops[index - 1].location : nil
        guard here.isValid else { return (nil, next?.name) }
        // 往下一站的方向為主（權重 2），進站方向為輔（權重 1），減少路線在下一個路口轉彎造成的偏差
        var x = 0.0, y = 0.0
        if let n = next?.location, n.isValid, n.distance(to: here) > 1 {
            let b = here.bearing(to: n) * .pi / 180
            x += 2 * sin(b); y += 2 * cos(b)
        }
        if let p = prev, p.isValid, p.distance(to: here) > 1 {
            let b = p.bearing(to: here) * .pi / 180
            x += sin(b); y += cos(b)
        }
        let heading: Double? = (x == 0 && y == 0) ? nil : normalized(atan2(x, y) * 180 / .pi)
        return (heading, next?.name)
    }
}
