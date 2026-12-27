import Foundation

/// 內建捷運路網（資料來源：© OpenStreetMap contributors，ODbL）。
struct MetroNetwork: Decodable, Sendable {
    var source: String
    var systems: [MetroSystem]

    /// - Parameter merged: true 時把可互相轉乘的路網合併成同一張圖（例如臺北捷運＋桃園機場捷運）。
    static func loadBundled(bundle: Bundle = .main, merged: Bool = true) -> MetroNetwork? {
        guard let url = bundle.url(forResource: "metro_network", withExtension: "json"),
              let data = try? Data(contentsOf: url),
              let network = try? JSONDecoder().decode(MetroNetwork.self, from: data) else { return nil }
        return merged ? network.merged() : network
    }

    /// 顯示用分組：同一組的路網畫在同一張地圖上，並可跨路網計算轉乘。
    static let displayGroups: [(id: String, name: String, members: [String])] = [
        (id: "TRTC", name: "台北捷運・機捷", members: ["TRTC", "TYMC"]),
    ]

    func merged() -> MetroNetwork {
        var result: [MetroSystem] = []
        var consumed = Set<String>()
        for system in systems where !consumed.contains(system.id) {
            if let group = Self.displayGroups.first(where: { $0.members.contains(system.id) }) {
                let members = group.members.compactMap { id in systems.first { $0.id == id } }
                consumed.formUnion(members.map(\.id))
                result.append(MetroSystem(id: group.id, name: group.name,
                                          lines: members.flatMap(\.lines),
                                          stations: members.flatMap(\.stations)))
            } else {
                consumed.insert(system.id)
                result.append(system)
            }
        }
        return MetroNetwork(source: source, systems: result)
    }
}

struct MetroSystem: Decodable, Identifiable, Hashable, Sendable {
    var id: String
    var name: String
    var lines: [MetroLine]
    var stations: [MetroStation]

    func station(_ id: String) -> MetroStation? { stations.first { $0.id == id } }

    /// 同名車站（轉乘站在不同路線有不同站碼）
    func stations(named name: String) -> [MetroStation] { stations.filter { $0.name == name } }

    func lines(serving station: MetroStation) -> [MetroLine] {
        let ids = Set(stations(named: station.name).map(\.id))
        return lines.filter { line in line.branches.contains { $0.contains(where: ids.contains) } }
    }

    /// 地圖上的轉乘站合併（每個站名一個點）
    var uniqueStations: [MetroStation] {
        var seen = Set<String>()
        return stations.filter { seen.insert($0.name).inserted }
    }
}

struct MetroLine: Decodable, Identifiable, Hashable, Sendable {
    var id: String
    var name: String
    var color: String
    var tdxOperator: String
    var branches: [[String]]
    /// 主線線型（不含 `branchLines`）
    var path: [[[Double]]]
    /// 有自己顏色的支線（新北投支線、小碧潭支線）
    var branchLines: [BranchLine]?

    /// 支線：營運上屬於這條線，路線圖上用另一個顏色
    struct BranchLine: Decodable, Hashable, Sendable {
        var name: String
        var color: String
        /// 只在支線上的車站
        var stations: [String]
        var path: [[[Double]]]
    }

    /// 全部線型（主線＋支線）
    var segments: [[GeoPoint]] {
        styledPaths.flatMap(\.segments)
    }

    /// 依顏色分開的線型：主線在前、支線在後
    var styledPaths: [(color: String, segments: [[GeoPoint]])] {
        [(color, Self.points(path))] + (branchLines ?? []).map { ($0.color, Self.points($0.path)) }
    }

    /// 車站在路線圖上的顏色：支線車站用支線色
    func color(of stationID: String) -> String {
        branchLines?.first { $0.stations.contains(stationID) }?.color ?? color
    }

    private static func points(_ path: [[[Double]]]) -> [[GeoPoint]] {
        path.map { seg in seg.compactMap { $0.count >= 2 ? GeoPoint(lat: $0[0], lon: $0[1]) : nil } }
    }
}

struct MetroStation: Decodable, Identifiable, Hashable, Sendable {
    var id: String
    var code: String
    var name: String
    var lat: Double
    var lon: Double
    var tdxOperator: String

    var location: GeoPoint { GeoPoint(lat: lat, lon: lon) }

    /// 計算時間時的地點：同名的轉乘站是同一個地點，只有「機捷台北車站」離北捷台北車站很遠，另外算
    var placeName: String { MetroMapLayout.displayName(stationID: id, name: name) }
}

/// 進站動態的左右兩側：往站碼數字較大的一端放右邊（例如淡水信義線往淡水、北投），往較小的一端放左邊。
enum MetroSide: Hashable, Sendable {
    case left, right
}

extension MetroSystem {
    /// 進站資料的路線代碼（TDX LineID）對應到這一站經過的路線。
    func line(forArrivalLineID lineID: String, at station: MetroStation) -> MetroLine? {
        let candidates = lines(serving: station)
        return candidates.first { $0.id == lineID } ?? candidates.first { lineID.hasPrefix($0.id) }
    }

    /// 在 `line` 上從 `station` 往 `destination` 的列車該放哪一側；找不到目的地時為 nil。
    func side(toward destination: String, from station: MetroStation, on line: MetroLine) -> MetroSide? {
        func normalized(_ name: String) -> String {
            var n = name.trimmingCharacters(in: .whitespaces)
            if n.hasSuffix("站") && n.count > 2 { n.removeLast() }
            return n
        }
        let target = normalized(destination)
        let here = Set(stations(named: station.name).map(\.id))
        for branch in line.branches {
            guard let i = branch.firstIndex(where: here.contains),
                  let j = branch.firstIndex(where: { id in self.station(id).map { normalized($0.name) == target } ?? false }),
                  i != j else { continue }
            // 這條支線上站碼數字遞增的方向（用這一站和相鄰站的站碼判斷）
            guard let increasing = codeIncreases(along: branch, at: i) else { continue }
            return (j > i) == increasing ? .right : .left
        }
        return nil
    }

    /// `station` 是否為 `line` 的端點站（列車只往一個方向開，例如機場捷運台北車站 A1）。
    /// 每條經過這站的支線都以這站為頭或尾才算；環狀支線（頭尾同站）不算。
    func isTerminal(_ station: MetroStation, on line: MetroLine) -> Bool {
        let here = Set(stations(named: station.name).map(\.id))
        let branches = line.branches.filter { $0.contains(where: here.contains) }
        guard !branches.isEmpty else { return false }
        return branches.allSatisfy { branch in
            guard let first = branch.first, let last = branch.last, first != last else { return false }
            return here.contains(first) || here.contains(last)
        }
    }

    /// 支線在第 i 站附近，索引變大時站碼數字是否變大。
    private func codeIncreases(along branch: [String], at i: Int) -> Bool? {
        func number(_ id: String) -> Int? {
            guard let code = station(id)?.code else { return nil }
            return Int(code.filter(\.isNumber))
        }
        guard let here = number(branch[i]) else { return nil }
        if i + 1 < branch.count, let next = number(branch[i + 1]), next != here { return next > here }
        if i > 0, let prev = number(branch[i - 1]), prev != here { return here > prev }
        return nil
    }
}

/// 旅程時間估算參數。
enum MetroTiming {
    /// 每次轉乘（換月台＋候車）
    static let transferMinutes = 5.0
    /// 機捷台北車站（A1）與北捷台北車站之間：走路、進出站與候車
    static let airportTaipeiTransferMinutes = 10.0

    /// 同名的兩個站（不同路線）之間轉乘要多久
    static func transferMinutes(from a: MetroStation, to b: MetroStation) -> Double {
        a.placeName == b.placeName ? transferMinutes : airportTaipeiTransferMinutes
    }

    /// 兩個站碼不在同一個地點時要另外加的時間（同一個地點是 0）
    static func walkMinutes(from a: MetroStation, to b: MetroStation) -> Int {
        a.name == b.name && a.placeName != b.placeName ? Int(airportTaipeiTransferMinutes) : 0
    }

    /// 每站平均分鐘數：一般捷運約 2 分；桃園機場捷運站距長，普通車約 4 分；貓空纜車約 8 分。
    static func minutesPerStop(lineID: String) -> Double {
        switch lineID {
        case "A": return 4.0
        // 貓空纜車：動物園到貓空 3 段約 25 分鐘
        case "MK": return 8.0
        default: return 2.0
        }
    }
}

/// 以內建路網估算旅程（時間最短，含轉乘），不需金鑰。
struct MetroJourney: Hashable, Sendable {
    struct Leg: Hashable, Sendable {
        var lineID: String
        var lineName: String
        var color: String
        var from: String
        var to: String
        var stops: Int
        /// 搭這段之前轉乘（步行）的分鐘數；從出發站直接上車是 0
        var transferBefore = 0.0
    }
    var legs: [Leg]
    var totalStops: Int
    var transfers: Int
    /// 下車後還要走到目的地的分鐘數（例如北捷台北車站 → 機捷台北車站）
    var transferAfter = 0.0

    /// 出發後要先走到另一個台北車站（機捷／北捷）才上車
    var startsWithWalk: Bool { (legs.first?.transferBefore ?? transferAfter) > 0 }

    var estimatedMinutes: Int {
        let ride = legs.reduce(0.0) { $0 + Double($1.stops) * MetroTiming.minutesPerStop(lineID: $1.lineID) }
        return Int((ride + legs.reduce(transferAfter) { $0 + $1.transferBefore }).rounded())
    }
}

/// 從某站出發到另一站的摘要。
struct MetroDestinationInfo: Hashable, Sendable {
    var stops: Int
    var transfers: Int
    /// 時間最短路線的估計分鐘數
    var minutes: Int
    /// 最短路網距離（公里，依相鄰車站座標累加）
    var distanceKm: Double
    /// 最短距離路線經過的路線（用來判斷能否以公式估算票價）
    var fareLines: Set<String>

    var estimatedMinutes: Int { minutes }
}

/// 路網圖：一次算出某站到所有車站的時間與距離（Dijkstra）。
struct MetroGraph {
    struct Node: Hashable { var stationID: String; var lineID: String }
    struct Edge { var to: Node; var isTransfer: Bool; var km: Double; var minutes: Double }

    let system: MetroSystem
    private(set) var adjacency: [Node: [Edge]] = [:]
    private(set) var nodesByName: [String: [Node]] = [:]
    /// 地點（見 `MetroStation.placeName`）→ 各路線的節點
    private(set) var nodesByPlace: [String: [Node]] = [:]

    init(system: MetroSystem) {
        self.system = system
        let stationByID = Dictionary(system.stations.map { ($0.id, $0) }, uniquingKeysWith: { a, _ in a })
        for line in system.lines {
            for branch in line.branches {
                for (i, sid) in branch.enumerated() {
                    let node = Node(stationID: sid, lineID: line.id)
                    if let station = stationByID[sid], !(nodesByName[station.name]?.contains(node) ?? false) {
                        nodesByName[station.name, default: []].append(node)
                        nodesByPlace[station.placeName, default: []].append(node)
                    }
                    guard i + 1 < branch.count else { continue }
                    let next = Node(stationID: branch[i + 1], lineID: line.id)
                    var km = 1.5
                    let minutes = MetroTiming.minutesPerStop(lineID: line.id)
                    if let a = stationByID[sid], let b = stationByID[branch[i + 1]] {
                        km = a.location.distance(to: b.location) / 1000
                    }
                    adjacency[node, default: []].append(Edge(to: next, isTransfer: false, km: km, minutes: minutes))
                    adjacency[next, default: []].append(Edge(to: node, isTransfer: false, km: km, minutes: minutes))
                }
            }
        }
        for (_, nodes) in nodesByName where nodes.count > 1 {
            for a in nodes {
                for b in nodes where a != b {
                    guard let from = stationByID[a.stationID], let to = stationByID[b.stationID] else { continue }
                    adjacency[a, default: []].append(Edge(to: b, isTransfer: true, km: 0, minutes: MetroTiming.transferMinutes(from: from, to: to)))
                }
            }
        }
    }

    /// 地點（`MetroStation.placeName`）→ 由 origin 出發的摘要（包含 origin 自己，站數 0）。
    func destinations(from origin: MetroStation) -> [String: MetroDestinationInfo] {
        let sources = nodesByPlace[origin.placeName] ?? []
        guard !sources.isEmpty else { return [:] }
        // 時間：依各線每站分鐘數＋轉乘分鐘（與 MetroRouter.journey 相同）
        let byTime = dijkstra(from: sources) { $0.minutes }
        // 票價：依最短距離
        let byDistance = dijkstra(from: sources) { $0.km }

        var result: [String: MetroDestinationInfo] = [:]
        for (name, nodes) in nodesByPlace {
            guard let fastest = nodes.compactMap({ byTime[$0] }).min(by: { $0.cost < $1.cost }),
                  let shortest = nodes.compactMap({ byDistance[$0] }).min(by: { $0.cost < $1.cost }) else { continue }
            result[name] = MetroDestinationInfo(stops: fastest.stops, transfers: fastest.transfers,
                                                minutes: Int(fastest.cost.rounded()),
                                                distanceKm: shortest.cost, fareLines: shortest.lines)
        }
        return result
    }

    /// 已知部分車站的官方時間（站 ID → 分鐘）時，到每個地點的時間：官方時間照用，
    /// 其他車站從最近的已知車站接著算轉乘與行車（例如到機捷各站＝到台北車站的官方時間＋轉乘＋機捷）。
    func minutes(from origin: MetroStation, official: [String: Int]) -> [String: Int] {
        var fixed: [Node: Double] = [:]
        let sources = nodesByPlace[origin.placeName] ?? []
        let estimates = dijkstra(from: sources) { $0.minutes }
        // 另一個台北車站（機捷／北捷）的營運單位：官方時間要先走過去才適用，有更快的走法時（例如在三重轉乘）不用
        let walkedOperators = Set(system.stations(named: origin.name).filter { $0.placeName != origin.placeName }.map(\.tdxOperator))
        for node in nodesByName.values.joined() {
            guard let m = official[node.stationID] else { continue }
            let walked = system.station(node.stationID).map { walkedOperators.contains($0.tdxOperator) } ?? false
            if walked, estimates[node]?.startsWithWalk != true { continue }
            fixed[node] = Double(m)
        }
        for node in sources { fixed[node] = 0 }
        let best = dijkstra(from: Array(fixed.keys), startingAt: fixed) { $0.minutes }
        return nodesByPlace.compactMapValues { nodes in
            nodes.compactMap { best[$0]?.cost }.min().map { Int($0.rounded()) }
        }
    }

    private struct Best {
        var cost: Double
        var stops: Int
        var transfers: Int
        var lines: Set<String>
        var startsWithWalk = false
    }

    /// `startingAt`：各起點已經花掉的時間；起點的值固定，不會再被改短
    private func dijkstra(from sources: [Node], startingAt initial: [Node: Double] = [:], weight: (Edge) -> Double) -> [Node: Best] {
        var best: [Node: Best] = [:]
        var frontier = Set(sources)
        var done = Set<Node>()
        let fixed = Set(sources)
        for s in sources { best[s] = Best(cost: initial[s] ?? 0, stops: 0, transfers: 0, lines: []) }
        while let current = frontier.min(by: { best[$0]!.cost < best[$1]!.cost }) {
            frontier.remove(current)
            done.insert(current)
            let c = best[current]!
            for edge in adjacency[current] ?? [] where !done.contains(edge.to) && !fixed.contains(edge.to) {
                var lines = c.lines
                if !edge.isTransfer { lines.insert(edge.to.lineID) }
                let candidate = Best(cost: c.cost + weight(edge),
                                     stops: c.stops + (edge.isTransfer ? 0 : 1),
                                     transfers: c.transfers + (edge.isTransfer ? 1 : 0),
                                     lines: lines,
                                     startsWithWalk: c.startsWithWalk || (edge.isTransfer && c.stops == 0))
                if candidate.cost < best[edge.to]?.cost ?? .infinity {
                    best[edge.to] = candidate
                    frontier.insert(edge.to)
                }
            }
        }
        return best
    }
}

/// 票價估算：官方票價表沒有的輕軌、三鶯線，在未設定 TDX 金鑰時使用（畫面上會標示「估算」）。
enum MetroFareEstimator {
    /// 臺北捷運單程票：5 公里內 20 元，之後每 3 公里加 5 元，最高 65 元。
    static func taipei(distanceKm: Double) -> Int {
        guard distanceKm > 5 else { return 20 }
        return min(65, 20 + 5 * Int(ceil((distanceKm - 5) / 3 - 1e-9)))
    }

    /// 適用臺北捷運票價公式的路線（桃園機場捷運票價另計，需 TDX）。
    static let taipeiFormulaLines: Set<String> = ["BR", "R", "G", "O", "BL", "Y", "V", "K", "LB"]

    /// 這個路網是否有任何路線可以用公式估算票價
    static func supports(_ system: MetroSystem) -> Bool {
        system.id == "TRTC"
    }

    /// 某趟路線（最短距離經過的路線）能否用公式估算
    static func canEstimate(system: MetroSystem, lines: Set<String>) -> Bool {
        supports(system) && lines.isSubset(of: taipeiFormulaLines)
    }
}

enum MetroRouter {
    struct Node: Hashable { var stationID: String; var lineID: String }

    /// 時間最短的路線（每站分鐘數依路線，轉乘另加時間）。
    static func journey(in system: MetroSystem, from: MetroStation, to: MetroStation) -> MetroJourney? {
        if from.placeName == to.placeName { return MetroJourney(legs: [], totalStops: 0, transfers: 0) }
        // 成本以 0.1 分鐘為單位的整數
        func cost(_ minutes: Double) -> Int { Int((minutes * 10).rounded()) }
        var adjacency: [Node: [(Node, Int)]] = [:]
        var nodesByName: [String: [Node]] = [:]
        for line in system.lines {
            let hop = cost(MetroTiming.minutesPerStop(lineID: line.id))
            for branch in line.branches {
                for (i, sid) in branch.enumerated() {
                    let node = Node(stationID: sid, lineID: line.id)
                    if let name = system.station(sid)?.name, !(nodesByName[name]?.contains(node) ?? false) {
                        nodesByName[name, default: []].append(node)
                    }
                    if i + 1 < branch.count {
                        let next = Node(stationID: branch[i + 1], lineID: line.id)
                        adjacency[node, default: []].append((next, hop))
                        adjacency[next, default: []].append((node, hop))
                    }
                }
            }
        }
        for (_, nodes) in nodesByName where nodes.count > 1 {
            for a in nodes { for b in nodes where a != b { adjacency[a, default: []].append((b, cost(transferMinutes(system, a, b)))) } }
        }
        // 出發、到達只算同一個地點的月台（機捷台北車站與北捷台北車站分開）
        func nodes(at station: MetroStation) -> [Node] {
            (nodesByName[station.name] ?? []).filter { system.station($0.stationID)?.placeName == station.placeName }
        }
        let starts = nodes(at: from)
        let goals = Set(nodes(at: to))
        guard !starts.isEmpty, !goals.isEmpty else { return nil }

        // Dijkstra（節點數少，簡單實作即可）
        var dist: [Node: Int] = [:]
        var prev: [Node: Node] = [:]
        var frontier = Set(starts)
        for s in starts { dist[s] = 0 }
        var visited = Set<Node>()
        var found: Node?
        while let current = frontier.min(by: { dist[$0, default: .max] < dist[$1, default: .max] }) {
            frontier.remove(current)
            if goals.contains(current) { found = current; break }
            visited.insert(current)
            for (next, c) in adjacency[current] ?? [] where !visited.contains(next) {
                let nd = dist[current, default: .max] + c
                if nd < dist[next, default: .max] {
                    dist[next] = nd
                    prev[next] = current
                    frontier.insert(next)
                }
            }
        }
        guard let end = found else { return nil }
        var path: [Node] = [end]
        while let p = prev[path[0]] { path.insert(p, at: 0) }

        var legs: [MetroJourney.Leg] = []
        var legStart = path[0]
        var count = 0
        var transfers = 0
        // 上一段下車之後走了多久
        var walk = 0.0
        for i in 1..<path.count {
            let a = path[i - 1], b = path[i]
            if a.lineID == b.lineID {
                count += 1
            } else {
                if count > 0 {
                    legs.append(makeLeg(system, legStart, a, count, transferBefore: walk))
                    walk = 0
                }
                walk += transferMinutes(system, a, b)
                transfers += 1
                legStart = b
                count = 0
            }
        }
        if count > 0 {
            legs.append(makeLeg(system, legStart, path.last!, count, transferBefore: walk))
            walk = 0
        }
        let total = legs.reduce(0) { $0 + $1.stops }
        return MetroJourney(legs: legs, totalStops: total, transfers: transfers, transferAfter: walk)
    }

    private static func transferMinutes(_ system: MetroSystem, _ a: Node, _ b: Node) -> Double {
        guard let from = system.station(a.stationID), let to = system.station(b.stationID) else { return MetroTiming.transferMinutes }
        return MetroTiming.transferMinutes(from: from, to: to)
    }

    private static func makeLeg(_ system: MetroSystem, _ a: Node, _ b: Node, _ stops: Int, transferBefore: Double) -> MetroJourney.Leg {
        let line = system.lines.first { $0.id == a.lineID }
        return MetroJourney.Leg(lineID: a.lineID, lineName: line?.name ?? a.lineID, color: line?.color ?? "#888888",
                                from: system.station(a.stationID)?.placeName ?? "", to: system.station(b.stationID)?.placeName ?? "",
                                stops: stops, transferBefore: transferBefore)
    }
}
