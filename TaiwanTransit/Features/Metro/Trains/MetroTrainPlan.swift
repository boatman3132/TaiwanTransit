import Foundation

/// 一班車接下來的行程：幾點到哪一站、幾點開。時間都是 `timeIntervalSinceReferenceDate`，位置是離軌道起點多遠（公尺）。
///
/// 列車在任何時刻的位置都由行程算出來：站間依實際行車時間「加速 → 等速 → 減速」，到站停著等開車。
struct MetroTrainPlan: Equatable, Sendable {
    struct Stop: Equatable, Sendable {
        var meters: Double
        var arrive: TimeInterval
        var depart: TimeInterval
    }
    var stops: [Stop]

    /// 到終點後再停多久才收起來
    static let terminalHold: TimeInterval = 20

    var start: TimeInterval { stops.first?.arrive ?? .infinity }
    var end: TimeInterval { (stops.last?.arrive ?? -.infinity) + Self.terminalHold }

    func isRunning(at t: TimeInterval) -> Bool { t >= start && t <= end }

    func position(at t: TimeInterval) -> Double {
        guard let first = stops.first else { return 0 }
        guard t > first.depart else { return first.meters }
        for (a, b) in zip(stops, stops.dropFirst()) where t < b.depart || b == stops.last {
            guard t > a.depart else { return a.meters }
            guard t < b.arrive else { return b.meters }
            let distance = b.meters - a.meters
            let progress = Self.travelled(distance: abs(distance), duration: b.arrive - a.depart, elapsed: t - a.depart)
            return a.meters + (distance < 0 ? -progress : progress)
        }
        return stops[stops.count - 1].meters
    }

    /// 捷運列車的加速度、減速度（公尺／秒²）
    static let acceleration = 1.0

    /// 用 `duration` 秒走完 `distance` 公尺（起點、終點都停著），過了 `elapsed` 秒走了多遠。
    static func travelled(distance d: Double, duration T: Double, elapsed: Double) -> Double {
        guard T > 0, d > 0 else { return d }
        let t = min(max(elapsed, 0), T)
        // 時間太短、照正常加速度趕不到時，用剛好趕得到的加速度
        let a = max(acceleration, 4 * d / (T * T))
        let cruise = (a * T - max(a * a * T * T - 4 * a * d, 0).squareRoot()) / 2
        let ramp = cruise / a
        if t < ramp { return a * t * t / 2 }
        if t > T - ramp { return d - a * (T - t) * (T - t) / 2 }
        return cruise * ramp / 2 + cruise * (t - ramp)
    }
}

/// 北捷各線與環狀線的站間行駛、停站秒數（官方資料，內建）
struct MetroRunTimes: Decodable, Sendable {
    var runSeconds: [String: Double]
    var dwellSeconds: [String: Double]

    static let shared: MetroRunTimes = {
        guard let url = Bundle.main.url(forResource: "metro_run_times", withExtension: "json"),
              let data = try? Data(contentsOf: url),
              let value = try? JSONDecoder().decode(MetroRunTimes.self, from: data) else {
            return MetroRunTimes(runSeconds: [:], dwellSeconds: [:])
        }
        return value
    }()

    static let defaultDwell = 25.0

    func run(from a: String, to b: String, meters: Double) -> Double {
        runSeconds["\(a)>\(b)"] ?? runSeconds["\(b)>\(a)"] ?? Self.estimatedRun(meters: meters)
    }

    func dwell(at code: String) -> Double { dwellSeconds[code] ?? Self.defaultDwell }

    /// 沒有官方時間時：最高約時速 50 公里，加上起步、煞車多花的時間
    static func estimatedRun(meters: Double) -> Double { meters / 14 + 14 }
}

/// 由「每站下一班車幾點到」推算目前路上有哪些車、各在哪裡。
///
/// 沿行駛方向看各站的到站時刻：同一班車會越後面越晚到；一旦後一站比前一站早到，代表那是前面另一班車，
/// 而且它已經離開前一站、正開往後一站。所以每個轉折就是一班車。
enum MetroLiveSolver {
    /// 一站的下一班車
    struct Arrival: Equatable, Sendable {
        /// 沿行駛方向的第幾站
        var index: Int
        var time: TimeInterval
        var number: String?
    }

    /// 一個行駛方向上的車站（依行駛順序，最後一站是終點）
    struct Leg: Sendable {
        var meters: [Double]
        /// 第 i 站到第 i+1 站的行駛秒數
        var runs: [Double]
        var dwells: [Double]
    }

    struct Train: Equatable, Sendable {
        var number: String?
        /// 下一個有到站時刻的車站
        var nextIndex: Int
        var plan: MetroTrainPlan
    }

    /// 起點站的車在開車前多久出現
    static let originLead: TimeInterval = 40
    /// 推算起來還要這麼久才離開上一站：資料對不上，不畫
    static let maxHold: TimeInterval = 180
    static let minDwell: TimeInterval = 10

    static func trains(_ arrivals: [Arrival], leg: Leg, now: TimeInterval) -> [Train] {
        let last = leg.meters.count - 1
        let sorted = arrivals.filter { $0.index >= 0 && $0.index < last }.sorted { $0.index < $1.index }
        var groups: [(previous: Int?, items: [Arrival])] = []
        for a in sorted {
            if let p = groups.last?.items.last, isSameTrain(p, a, leg: leg) {
                groups[groups.count - 1].items.append(a)
            } else {
                groups.append((groups.last?.items.last?.index, [a]))
            }
        }
        return groups.compactMap { train($0.items, after: $0.previous, leg: leg, now: now) }
    }

    private static func isSameTrain(_ a: Arrival, _ b: Arrival, leg: Leg) -> Bool {
        if let x = a.number, let y = b.number, x != y { return false }
        let nominal = leg.runs[a.index..<b.index].reduce(0, +)
        return b.time - a.time >= nominal * 0.3
    }

    private static func train(_ items: [Arrival], after previous: Int?, leg: Leg, now: TimeInterval) -> Train? {
        guard let first = items.first, let final = items.last else { return nil }
        var stops: [Int: MetroTrainPlan.Stop] = [:]
        for a in items {
            stops[a.index] = .init(meters: leg.meters[a.index], arrive: a.time, depart: a.time + leg.dwells[a.index])
        }
        // 兩個已知的站之間：依站間時間往回推開車時刻；中間沒有資料的站按比例補上
        for (a, b) in zip(items, items.dropFirst()) {
            let origin = previous == nil && a == first
            let earliest = a.time + (origin ? 0 : minDwell)
            let inner = Array((a.index + 1)..<b.index)
            let nominal = leg.runs[a.index..<b.index].reduce(0, +) + inner.reduce(0) { $0 + leg.dwells[$1] }
            let depart = min(max(earliest, b.time - nominal), b.time - nominal * 0.3)
            stops[a.index]!.depart = max(depart, a.time)
            let scale = (b.time - stops[a.index]!.depart) / nominal
            var t = stops[a.index]!.depart
            for i in inner {
                t += leg.runs[i - 1] * scale
                stops[i] = .init(meters: leg.meters[i], arrive: t, depart: t + leg.dwells[i] * scale)
                t += leg.dwells[i] * scale
            }
        }
        if let previous {
            // 從下一站往回推：現在在哪一段（最遠到前面那個已經輪到別班車的站）
            var index = first.index
            while index > previous {
                let depart = stops[index]!.arrive - leg.runs[index - 1]
                index -= 1
                stops[index] = .init(meters: leg.meters[index], arrive: depart - leg.dwells[index], depart: depart)
                if stops[index]!.arrive <= now { break }
            }
            guard stops[index]!.depart - now <= maxHold else { return nil }
            stops[index]!.arrive = min(stops[index]!.arrive, now)
        } else {
            // 起點站：開車前才出現
            stops[first.index]!.arrive = first.time - originLead
        }
        // 最後一個有資料的站之後，再往前推一站，等下次更新接上
        let next = final.index + 1
        stops[next] = .init(meters: leg.meters[next], arrive: stops[final.index]!.depart + leg.runs[final.index], depart: 0)
        stops[next]!.depart = stops[next]!.arrive + leg.dwells[next]
        let number = items.lazy.compactMap(\.number).first
        return Train(number: number, nextIndex: first.index, plan: MetroTrainPlan(stops: stops.sorted { $0.key < $1.key }.map(\.value)))
    }
}

/// 沒有即時資料的路線：把「每站幾點開車」串成一班一班的車。
enum MetroTimetableSolver {
    /// - Parameters:
    ///   - departures: 沿行駛方向第幾站 → 開車時刻
    ///   - meters: 每站位置，最後一站是終點（時刻表沒有終點的時刻）
    static func plans(departures: [Int: [TimeInterval]], meters: [Double]) -> [MetroTrainPlan] {
        let last = meters.count - 1
        var open: [[(index: Int, time: TimeInterval)]] = []
        var closed: [[(index: Int, time: TimeInterval)]] = []
        for index in departures.keys.filter({ $0 >= 0 && $0 < last }).sorted() {
            let times = (departures[index] ?? []).sorted()
            var trips: [[(index: Int, time: TimeInterval)]] = []
            var j = 0
            for trip in open {
                let previous = trip[trip.count - 1]
                let nominal = MetroRunTimes.estimatedRun(meters: abs(meters[index] - meters[previous.index]))
                // 時刻表只到分鐘：至少要晚一點才可能是同一班車；早於它的是從這站開始的車
                while j < times.count, times[j] < previous.time + min(nominal * 0.4, 55) {
                    trips.append([(index, times[j])])
                    j += 1
                }
                if j < times.count, times[j] <= previous.time + nominal * 2 + 420 {
                    trips.append(trip + [(index, times[j])])
                    j += 1
                } else {
                    closed.append(trip)
                }
            }
            trips += times[min(j, times.count)...].map { [(index, $0)] }
            open = trips
        }
        let served = departures.keys.filter { $0 < last }.max()
        return (open + closed).compactMap { trip in
            var stops: [MetroTrainPlan.Stop] = []
            for (i, call) in trip.enumerated() {
                var arrive = call.time - MetroLiveSolver.originLead
                if i > 0 {
                    let from = trip[i - 1]
                    let gap = call.time - from.time
                    let slowest = abs(meters[call.index] - meters[from.index]) / 7 + 30
                    // 停站時間很長（直達車越過普通車）時，車早就到站等著，不是慢慢開
                    arrive = from.time + min(max(gap - MetroRunTimes.defaultDwell, gap * 0.6), slowest)
                }
                stops.append(.init(meters: meters[call.index], arrive: arrive, depart: call.time))
            }
            guard let end = trip.last else { return nil }
            if end.index == served {
                let run = MetroRunTimes.estimatedRun(meters: abs(meters[last] - meters[end.index]))
                stops.append(.init(meters: meters[last], arrive: end.time + run, depart: end.time + run))
            }
            return stops.count >= 2 ? MetroTrainPlan(stops: stops) : nil
        }
    }
}

/// 即時列車在兩次更新之間照行程一直開；收到新資料時慢慢修正，不會跳動、不會倒退。
final class MetroTrainTracker {
    /// 這次更新推算出來的一班車
    struct Observation {
        /// 同一條軌道、同一個終點（只在同一組裡比對是不是同一班車）
        var group: String
        var number: String?
        var plan: MetroTrainPlan
    }

    struct Train {
        let id: Int
        let group: String
        fileprivate(set) var number: String?
        fileprivate(set) var plan: MetroTrainPlan
        fileprivate var offset: Double = 0
        fileprivate var offsetAt: TimeInterval = 0
        fileprivate var seenAt: TimeInterval
        fileprivate var shown: Double?

        fileprivate var direction: Double {
            (plan.stops.last?.meters ?? 0) >= (plan.stops.first?.meters ?? 0) ? 1 : -1
        }
    }

    /// 相差超過這個距離（公尺）就不是同一班車
    static let matchDistance = 900.0
    /// 修正超過這個距離（公尺）就直接移過去
    static let snapDistance = 500.0
    /// 修正量在幾秒內補完
    static let correctionTime = 15.0
    /// 這麼久沒再看到就收起來（往終點的最後一段本來就看不到，照行程開完）
    static let missingLimit = 35.0

    private(set) var trains: [Train] = []
    private var nextID = 0

    func update(_ observations: [Observation], now: TimeInterval) {
        var candidates: [(train: Int, observation: Int, distance: Double)] = []
        for (i, train) in trains.enumerated() {
            let current = train.shown ?? train.plan.position(at: now)
            for (j, o) in observations.enumerated() where o.group == train.group {
                let sameNumber = train.number != nil && train.number == o.number
                if !sameNumber, train.number != nil, o.number != nil { continue }
                let distance = abs(o.plan.position(at: now) - current)
                guard sameNumber || distance <= Self.matchDistance else { continue }
                candidates.append((i, j, sameNumber ? distance - 1_000_000 : distance))
            }
        }
        var matchedTrains = Set<Int>(), matchedObservations = Set<Int>()
        for c in candidates.sorted(by: { $0.distance < $1.distance })
        where !matchedTrains.contains(c.train) && !matchedObservations.contains(c.observation) {
            matchedTrains.insert(c.train)
            matchedObservations.insert(c.observation)
            var train = trains[c.train]
            let o = observations[c.observation]
            let current = train.shown ?? train.plan.position(at: now)
            train.plan = o.plan
            train.number = o.number ?? train.number
            train.seenAt = now
            let offset = current - o.plan.position(at: now)
            if abs(offset) > Self.snapDistance {
                train.offset = 0
                train.shown = nil
            } else {
                train.offset = offset
                train.offsetAt = now
            }
            trains[c.train] = train
        }
        trains = trains.enumerated().filter { i, train in
            if matchedTrains.contains(i) { return true }
            // 已經離開最後一個有資料的站：開到行程的最後一站為止
            let lastLeg = train.plan.stops.dropLast().last.map { now >= $0.arrive } ?? false
            return lastLeg ? now <= train.plan.end : now - train.seenAt <= Self.missingLimit
        }.map(\.element)
        for (j, o) in observations.enumerated() where !matchedObservations.contains(j) {
            nextID += 1
            trains.append(Train(id: nextID, group: o.group, number: o.number, plan: o.plan, seenAt: now))
        }
    }

    func removeAll() { trains = [] }

    /// 現在每班車的位置（離軌道起點幾公尺）
    func positions(at now: TimeInterval) -> [(train: Train, meters: Double)] {
        trains.indices.compactMap { i in
            guard trains[i].plan.isRunning(at: now) else { return nil }
            let direction = trains[i].direction
            let fade = max(0, 1 - (now - trains[i].offsetAt) / Self.correctionTime)
            var meters = trains[i].plan.position(at: now) + trains[i].offset * fade
            // 畫面上的車跑太前面時停住等，不倒退
            if let shown = trains[i].shown, (meters - shown) * direction < 0 { meters = shown }
            trains[i].shown = meters
            return (trains[i], meters)
        }
    }
}
