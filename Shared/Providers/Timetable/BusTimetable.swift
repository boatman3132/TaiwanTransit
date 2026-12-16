import Foundation

/// 依公告時刻表推算的一班公車（公車還沒從起站發車，官方沒有預估到站時間時用）。
struct ScheduledArrival: Codable, Hashable, Sendable {
    /// 起站發車時間
    var departure: Date
    /// 預計到這一站的時間
    var arrival: Date
    /// 發車的站名
    var origin: String
    /// 發車時間怎麼來的
    var basis = Basis.timetable

    enum Basis: String, Codable, Sendable {
        /// 公告的時刻表
        case timetable
        /// 沒有公告時刻：用過去幾天實際發車的規律推算
        case history
        /// 連歷史紀錄都沒有：用公告班距，或去程開到再接著開推算
        case estimate
    }
}

/// 一條雙北公車路線的公告時刻表與各段行車時間（`Shared/Resources/bus_timetable.txt` 的一行）。
/// 檔案由 `tools/bus-timetable/build_bus_timetable.py` 產生，欄位說明也在那裡。
struct BusTimetable: Decodable, Sendable {
    /// 從同一站、同一方向發車的固定班次
    struct Trips: Decodable, Sendable {
        /// 0 去程、1 返程
        var direction: Int
        /// 從該方向的第幾站發車（沒寫就是起站）
        var startIndex: Int?
        /// 從中途站發車時，那一站的站名
        var startName: String?
        /// 1＝只開單程，到終點後不接著開返程
        var oneWay: Int?
        /// 只在這些星期行駛（0＝星期一…6＝星期日）
        var weekdays: [Int]?
        /// 從午夜起算的分鐘數；超過 1440 是跨午夜的班次
        var times: [Int]

        enum CodingKeys: String, CodingKey {
            case direction = "d", startIndex = "i", startName = "n", oneWay = "half", weekdays = "w", times = "t"
        }
    }

    /// 班距規則
    struct Headway: Decodable, Hashable, Sendable {
        enum Period: Hashable, Sendable {
            case peak, offPeak, allDay
            /// 這個時間（從午夜起算的分鐘數）以後
            case after(Int)
        }
        var period: Period
        var min: Int
        var max: Int

        init(period: Period, min: Int, max: Int) {
            self.period = period
            self.min = min
            self.max = max
        }

        var text: String { min == max ? "\(min) 分" : "\(min)–\(max) 分" }

        init(from decoder: Decoder) throws {
            var c = try decoder.unkeyedContainer()
            if let minute = try? c.decode(Int.self) {
                period = .after(minute)
            } else {
                switch try c.decode(String.self) {
                case "p": period = .peak
                case "o": period = .offPeak
                default: period = .allDay
                }
            }
            min = try c.decode(Int.self)
            max = try c.decode(Int.self)
        }
    }

    struct Day: Decodable, Sendable {
        var trips: [Trips]?
        var headways: [Headway]?
        /// 首末班（分鐘），只有班距路線才有；過午夜的末班是 24:00 之後的分鐘數
        var first: Int?
        var last: Int?
        /// 歷史紀錄歸納出的常態發車時刻 [去程, 返程]，從午夜起算的分鐘數，由早到晚
        var usual: [[Int]]?

        enum CodingKeys: String, CodingKey {
            case trips = "p", headways = "k", first = "f", last = "l", usual = "a"
        }

        /// 公告 `minute` 發車的這班，平常實際幾點開（不會早於公告時間）；歷史紀錄裡沒有相近的就回 nil
        func usualStart(near minute: Int, direction: Int, midnight: Date) -> Date? {
            guard let times = usual, times.indices.contains(direction),
                  let nearest = times[direction].min(by: { abs($0 - minute) < abs($1 - minute) }),
                  Double(abs(nearest - minute)) * 60 <= BusTimetable.usualTolerance else { return nil }
            return midnight.addingTimeInterval(Double(max(nearest, minute)) * 60)
        }

        /// 這個時間適用的班距。只公告尖峰班距、離峰是固定班次的路線，離峰時回 nil。
        func headway(atMinute minute: Int) -> Headway? {
            let rules = headways ?? []
            var late: (start: Int, rule: Headway)?
            for rule in rules {
                if case .after(let start) = rule.period, start <= minute, start > (late?.start ?? -1) { late = (start, rule) }
            }
            if let late { return late.rule }
            let period: Headway.Period = BusTimetable.isPeak(minute: minute) ? .peak : .offPeak
            return rules.first { $0.period == period } ?? rules.first { $0.period == .allDay }
        }
    }

    /// 各方向的站牌代碼（開放資料的 StopID），第一個是去程、第二個是返程
    var stops: [[Int]]
    /// 各方向相鄰兩站的行車秒數（傍晚尖峰實測）
    var segments: [[Int]]
    /// 去程終點到返程起點的秒數：多數路線是同一台車接著開返程
    var turnaround: Int?
    /// 各方向起站的站名
    var origins: [String]
    var weekday: Day?
    var holiday: Day?

    enum CodingKeys: String, CodingKey {
        case stops = "s", segments = "t", turnaround = "g", origins = "o", weekday = "w", holiday = "h"
    }

    /// 尖峰時段：7–9 時、17–19 時
    static func isPeak(minute: Int) -> Bool { (420..<540).contains(minute) || (1020..<1140).contains(minute) }
}

/// 平日／假日的判斷：週末之外，再加上國定假日與補班日。
struct ServiceCalendar: Sendable {
    /// 平日放假的日期（20261225）
    var daysOff: Set<Int> = []
    /// 週末補班的日期
    var workdays: Set<Int> = []
    /// 各小時的行車時間是基準的幾倍：[平日 24 個值, 假日 24 個值]，由歷史進出站紀錄算出
    var hourlyPace: [[Double]] = []

    static let gregorian: Calendar = {
        var c = Calendar(identifier: .gregorian)
        c.timeZone = Fmt.taipeiTimeZone
        return c
    }()

    func isHoliday(_ date: Date) -> Bool {
        let c = Self.gregorian.dateComponents([.year, .month, .day, .weekday], from: date)
        let key = c.year! * 10_000 + c.month! * 100 + c.day!
        if daysOff.contains(key) { return true }
        if workdays.contains(key) { return false }
        return c.weekday == 1 || c.weekday == 7
    }

    /// 0＝星期一…6＝星期日；平日放假的國定假日當成星期日
    func weekdayIndex(_ date: Date) -> Int {
        let index = (Self.gregorian.component(.weekday, from: date) + 5) % 7
        return index < 5 && isHoliday(date) ? 6 : index
    }
}

extension ServiceCalendar {
    /// 這個時間的行車時間是基準的幾倍（尖峰大於 1、清晨深夜小於 1）
    func pace(at date: Date) -> Double {
        let hours = hourlyPace[safeIndex: isHoliday(date) ? 1 : 0] ?? []
        return hours[safeIndex: Self.gregorian.component(.hour, from: date)] ?? 1
    }
}

private extension Array {
    subscript(safeIndex i: Int) -> Element? { indices.contains(i) ? self[i] : nil }
}

// MARK: - 推算

extension BusTimetable {
    /// 超過發車時間這麼久還沒有車，就當這班已經錯過，改看下一班
    static let lateTolerance: TimeInterval = 3 * 60
    /// 上一班車實際發車時間的推算誤差：比它早（或只晚這麼多）的班次視為已經開走
    static let matchTolerance: TimeInterval = 2 * 60
    /// 兩班固定班次相隔這麼久以內，中間不會再有班距車（分鐘）
    static let fixedGap = 60
    /// 班距路線早就該發車卻還沒開：當成這麼久之後開
    static let overdueDelay: TimeInterval = 2 * 60
    /// 實際發車和常態時刻（或公告時刻）差這麼多以內，視為同一班
    static let usualTolerance: TimeInterval = 5 * 60
    /// 這次推算的下一班和上次顯示的差這麼多以內，維持上次的時間。
    /// 沒有公告時刻的班次是用路上車輛的即時預估推算的，每次更新都會差一兩分，畫面上的發車時間就一直跳。
    static let stickiness: TimeInterval = 4 * 60

    /// 替「未發車」的站推算下一班車。
    /// - Parameter states: 這條路線目前每一站的官方到站狀態（StopID → 狀態）
    /// - Returns: 推算得出來的站才有值。只處理官方標成未發車、而且前面沒有車要來的站。
    func predictions(states: [Int: ArrivalState], now: Date, calendar: ServiceCalendar) -> [Int: ScheduledArrival] {
        var shown: [Int: Date] = [:]
        return predictions(states: states, now: now, calendar: calendar, shown: &shown)
    }

    /// - Parameter shown: 各方向上次顯示的下一班發車時間；推算完換成這次的
    func predictions(states: [Int: ArrivalState], now: Date, calendar: ServiceCalendar,
                     shown: inout [Int: Date]) -> [Int: ScheduledArrival] {
        let offsets = segments.map(Self.cumulative)
        let live = livePace(states: states)
        var result: [Int: ScheduledArrival] = [:]
        for d in stops.indices {
            // 第一個有預估時間的站之前，才是下一班車的範圍
            let firstLive = stops[d].firstIndex { states[$0]?.secondsValue != nil } ?? stops[d].count
            let waiting = (0..<firstLive).filter { states[stops[d][$0]] == .notDeparted(nil) }
            guard !waiting.isEmpty else { shown[d] = nil; continue }
            let started = liveStarts(direction: d, states: states, offsets: offsets, pace: live ?? calendar.pace(at: now), now: now)
            var runs = upcomingRuns(direction: d, offsets: offsets, live: live, started: started, now: now, calendar: calendar)
            if let previous = shown[d], var first = runs.first, first.basis != .timetable,
               Self.keepsShown(previous, over: first.departure, lastStart: started.max(), now: now) {
                first.start.addTimeInterval(previous.timeIntervalSince(first.departure))
                first.departure = previous
                runs[0] = first
            }
            shown[d] = runs.first?.departure
            for i in waiting {
                guard let run = runs.first(where: { $0.startIndex <= i }) else { continue }
                let ride = (offsets[d][i] - offsets[d][run.startIndex]) * pace(live: live, at: run.start, now: now, calendar: calendar)
                // 起站寫公告的發車時間。已過發車時間但車還沒動：最快也是現在才開
                let arrival = i == run.startIndex && run.basis == .timetable ? run.departure
                    : max(run.start, now).addingTimeInterval(ride)
                result[stops[d][i]] = ScheduledArrival(departure: run.departure, arrival: arrival,
                                                       origin: run.origin, basis: run.basis)
            }
        }
        return result
    }

    /// 上次顯示的發車時間 `shown` 還能不能沿用（這次推算是 `new`）：
    /// 差不多同一個時間、還沒過發車時間太久，而且路上沒有在那時候開走的車（那班已經開了，要換下一班）。
    static func keepsShown(_ shown: Date, over new: Date, lastStart: Date?, now: Date) -> Bool {
        abs(new.timeIntervalSince(shown)) <= stickiness
            && now < shown.addingTimeInterval(lateTolerance)
            && (lastStart.map { $0 < shown.addingTimeInterval(-matchTolerance) } ?? true)
    }

    /// 開進某個方向的一班車
    private struct Run {
        /// 起站發車時間（返程接著去程開的，是去程起站的發車時間）
        var departure: Date
        var origin: String
        /// 從這個方向的第幾站開始、什麼時候
        var startIndex: Int
        var start: Date
        var basis = ScheduledArrival.Basis.timetable
    }

    /// 這個方向接下來的班次，依時間先後
    private func upcomingRuns(direction d: Int, offsets: [[Double]], live: Double?, started: [Date],
                              now: Date, calendar: ServiceCalendar) -> [Run] {
        let cal = ServiceCalendar.gregorian
        let today = cal.startOfDay(for: now)
        var runs: [Run] = []
        // 昨天的班表只用來找跨午夜的末幾班
        for midnight in [cal.date(byAdding: .day, value: -1, to: today) ?? today, today] {
            guard let day = calendar.isHoliday(midnight) ? holiday : weekday else { continue }
            let weekdayIndex = calendar.weekdayIndex(midnight)
            let trips = (day.trips ?? []).filter { $0.weekdays?.contains(weekdayIndex) ?? true }
            let own = trips.filter { $0.direction == d && ($0.startIndex ?? 0) < stops[d].count }
            for t in own {
                let i = t.startIndex ?? 0
                for m in t.times {
                    let time = midnight.addingTimeInterval(Double(m) * 60)
                    runs.append(Run(departure: time, origin: t.startName ?? origin(direction: d), startIndex: i,
                                    start: i == 0 ? day.usualStart(near: m, direction: d, midnight: midnight) ?? time : time))
                }
            }
            // 返程沒有自己的班表：去程的車到終點後接著開
            if d == 1, own.isEmpty {
                for t in trips where t.direction == 0 && t.oneWay != 1 {
                    let i = min(t.startIndex ?? 0, stops[0].count - 1)
                    let outbound = (offsets[0].last ?? 0) - offsets[0][i] + Double(turnaround ?? 0)
                    for m in t.times {
                        let time = midnight.addingTimeInterval(Double(m) * 60)
                        runs.append(Run(departure: time, origin: t.startName ?? origin(direction: 0), startIndex: 0,
                                        start: time.addingTimeInterval(outbound * pace(live: live, at: time, now: now, calendar: calendar)),
                                        basis: .estimate))
                    }
                }
            }
        }
        runs.sort { $0.start < $1.start }
        let lastStart = started.max()
        func isUpcoming(_ start: Date) -> Bool {
            start >= now.addingTimeInterval(-Self.lateTolerance)
                && start > (lastStart?.addingTimeInterval(Self.matchTolerance) ?? .distantPast)
        }
        let upcoming = runs.filter { isUpcoming($0.start) }

        // 有公告班距的路線：固定班次只涵蓋部分時段（例如晚上 9 點以後、離峰），前後兩班隔太久就表示現在是班距時段。
        var (midnight, minute) = (today, Int(now.timeIntervalSince(today) / 60))
        var service = calendar.isHoliday(today) ? holiday : weekday
        // 過了午夜、昨天的末班還沒開：還在昨天的班表裡
        if let yesterday = cal.date(byAdding: .day, value: -1, to: today),
           let day = calendar.isHoliday(yesterday) ? holiday : weekday, minute + 1440 <= day.last ?? 0 {
            (midnight, minute, service) = (yesterday, minute + 1440, day)
        }
        let day = service
        let hasHeadways = !(day?.headways ?? []).isEmpty
        let next = upcoming.first { $0.startIndex == 0 && $0.basis == .timetable }
        let rule = day?.headway(atMinute: minute)
        if hasHeadways {
            if let next, let previous = runs.last(where: { $0.startIndex == 0 && $0.start <= now }),
               case let gap = next.start.timeIntervalSince(previous.start) / 60, gap <= Double(Self.fixedGap),
               // 公告的班距比固定班次密得多：固定班次只是其中幾班（例如 918 尖峰 6–8 分一班，固定班次隔 34 分）
               rule.map({ gap <= Double($0.max) * 2 }) ?? true {
                return upcoming
            }
        } else if runs.contains(where: { $0.basis == .timetable }) {
            return upcoming
        }

        // 首末班公告的是去程起站的時間；返程等去程的車開過來
        let outbound = d == 0 ? 0 : (offsets[0].last ?? 0) + Double(turnaround ?? 0)
        func start(_ minute: Int) -> Date {
            let time = midnight.addingTimeInterval(Double(minute) * 60)
            return time.addingTimeInterval(outbound * pace(live: live, at: time, now: now, calendar: calendar))
        }
        if d == 0, let first = day?.first, now < start(first) {
            return [Run(departure: start(first), origin: origin(direction: 0), startIndex: 0, start: start(first))]
        }
        // 沒有公告時刻：看過去幾天這時候都幾點開
        let usual = usualDates(direction: d, today: today, calendar: calendar)
        if var time = Self.nextUsualStart(usual, lastStart: lastStart, now: now, followsHeadway: d == 0 && hasHeadways) {
            // 發車不固定的路線，常態時刻會有缺口：比公告班距晚太多就不採用
            if let rule, lastStart != nil {
                let expected = Self.nextStart(rule: rule, started: started, now: now)
                if time.timeIntervalSince(expected) > Double(rule.max) * 60 { time = expected }
            }
            if let next, next.start <= time { return upcoming }
            return [Run(departure: time, origin: origin(direction: d), startIndex: 0, start: time, basis: .history)]
        }

        // 沒有歷史紀錄：用公告班距推算
        guard let day, let rule else { return usual.isEmpty ? upcoming : upcoming.filter { $0.basis == .timetable } }
        if let first = day.first, now < start(first) {
            return [Run(departure: start(first), origin: origin(direction: d), startIndex: 0, start: start(first), basis: .estimate)]
        }
        var estimate = Self.nextStart(rule: rule, started: started, now: now)
        if let next, next.start <= estimate { return upcoming }
        if let last = day.last, estimate > start(last) {
            // 末班也開走了，今天沒有車了
            guard isUpcoming(start(last)) else { return upcoming }
            estimate = max(start(last), now)
        }
        return [Run(departure: estimate, origin: origin(direction: d), startIndex: 0, start: estimate, basis: .estimate)]
    }

    /// 這個方向今天的常態發車時刻，加上過午夜的末幾班
    private func usualDates(direction d: Int, today: Date, calendar: ServiceCalendar) -> [Date] {
        func times(_ midnight: Date, before limit: Int) -> [Date] {
            let day = calendar.isHoliday(midnight) ? holiday : weekday
            return (day?.usual?[safeIndex: d] ?? []).filter { $0 < limit }.map { midnight.addingTimeInterval(Double($0) * 60) }
        }
        let tomorrow = ServiceCalendar.gregorian.date(byAdding: .day, value: 1, to: today)
        return times(today, before: 1440) + (tomorrow.map { times($0, before: 180) } ?? [])
    }

    /// 依常態發車時刻（由早到晚），下一班幾點開
    /// - Parameter followsHeadway: 今天的上一班和常態時刻對不上時，改用「上一班＋這時段的常態班距」
    static func nextUsualStart(_ usual: [Date], lastStart: Date?, now: Date, followsHeadway: Bool) -> Date? {
        let after = max(now.addingTimeInterval(-lateTolerance), lastStart?.addingTimeInterval(matchTolerance) ?? .distantPast)
        guard var time = usual.first(where: { $0 > after }) else { return nil }
        if followsHeadway, let lastStart, now.timeIntervalSince(lastStart) < 7200,
           !usual.contains(where: { abs($0.timeIntervalSince(lastStart)) <= lateTolerance }) {
            let gaps = zip(usual, usual.dropFirst())
                .filter { abs($0.0.timeIntervalSince(lastStart)) <= 25 * 60 }
                .map { $1.timeIntervalSince($0) }.sorted()
            if !gaps.isEmpty { time = lastStart.addingTimeInterval((gaps[(gaps.count - 1) / 2] + gaps[gaps.count / 2]) / 2) }
        }
        return max(time, now.addingTimeInterval(overdueDelay))
    }

    /// 沒有歷史紀錄時，班距時段的下一班幾點開：上一班＋班距。班距取「路上幾台車實際隔多久」和公告值的平均，
    /// 2026-12-14 傍晚實測比只用公告班距準（±5 分內 78% 比 71%）。
    static func nextStart(rule: Headway, started: [Date], now: Date) -> Date {
        let average = Double(rule.min + rule.max) / 2
        let recent = started.sorted(by: >)
        // 路上沒有車，或上一班開走太久、和公告對不上：不知道等了多久，當成等到一半
        guard let last = recent.first, now.timeIntervalSince(last) <= Double(rule.max) * 60 * 2 else {
            return now.addingTimeInterval(average / 2 * 60)
        }
        // 實際班次通常比公告的平均疏一點
        let usual = average * 1.15
        let gaps = zip(recent, recent.dropFirst()).prefix(4).map { $0.timeIntervalSince($1) / 60 }.filter { $0 >= 2 }.sorted()
        var headway = usual
        if !gaps.isEmpty {
            let median = (gaps[(gaps.count - 1) / 2] + gaps[gaps.count / 2]) / 2
            headway = min(max((median + usual) / 2, Double(rule.min)), Double(rule.max) * 1.5)
        }
        return max(last.addingTimeInterval(headway * 60), now.addingTimeInterval(overdueDelay))
    }

    private func origin(direction: Int) -> String {
        origins.indices.contains(direction) ? origins[direction] : ""
    }

    // MARK: 行車時間

    private static func cumulative(_ segments: [Int]) -> [Double] {
        var total = 0.0
        return [0] + segments.map { total += Double($0); return total }
    }

    /// 路上每一台車大約幾點從這個方向的起站發車：用它的預估到站時間倒推回去，離起站最近的排最前面。
    /// 往下一站看，預估時間變小就是前面另一台車。去程的車開過頭了，就看返程的。
    private func liveStarts(direction d: Int, states: [Int: ArrivalState], offsets: [[Double]], pace: Double, now: Date) -> [Date] {
        var starts: [Date] = []
        var lead = 0.0
        var previous: Int?
        for k in d..<stops.count {
            for (i, stop) in stops[k].enumerated() {
                guard let eta = states[stop]?.secondsValue else {
                    if states[stop] != .notDeparted(nil) { previous = nil }
                    continue
                }
                if previous.map({ eta < $0 - 20 }) ?? true {
                    starts.append(now.addingTimeInterval(Double(eta) - (lead + offsets[k][i]) * pace))
                }
                previous = eta
            }
            lead += (offsets[k].last ?? 0) + Double(turnaround ?? 0)
        }
        return starts
    }

    /// 這條路線現在的車速和基準的比值：同一台車在相鄰兩站的預估時間相減，就是這一段現在要開多久。
    func livePace(states: [Int: ArrivalState]) -> Double? {
        var actual = 0.0, usual = 0.0
        for (d, ids) in stops.enumerated() {
            for i in segments[d].indices {
                guard let a = states[ids[i]]?.secondsValue, let b = states[ids[i + 1]]?.secondsValue,
                      a > 0, (5...1500).contains(b - a) else { continue }
                actual += Double(b - a)
                usual += Double(segments[d][i])
            }
        }
        guard usual >= 300 else { return nil }
        return min(max(actual / usual, 0.6), 1.6)
    }

    /// 一小時內發車的用現在的車速，更晚的用歷史紀錄裡那個時段的車速
    private func pace(live: Double?, at date: Date, now: Date, calendar: ServiceCalendar) -> Double {
        if let live, abs(date.timeIntervalSince(now)) <= 3600 { return live }
        return calendar.pace(at: date)
    }
}

// MARK: - 內建檔

/// 內建的雙北公車時刻表。整個檔案約 1 MB：只記住每條路線在哪一段，用到哪條才解析哪條（小工具的記憶體有限）。
final class BusTimetableStore: @unchecked Sendable {
    static let shared = BusTimetableStore(url: Bundle(for: TaiwanTransitBundleToken.self)
        .url(forResource: "bus_timetable", withExtension: "txt"))

    private let data: Data
    private let ranges: [String: Range<Int>]
    let calendar: ServiceCalendar
    /// 時刻表擷取日期（2026-12-14）
    let updatedOn: String

    private let lock = NSLock()
    private var cache: [String: BusTimetable?] = [:]
    /// 路線 → 各方向上次推算出的下一班發車時間（讓重新整理時的時間不要一直跳）
    private var shownDepartures: [String: [Int: Date]] = [:]

    convenience init(url: URL?) {
        self.init(data: url.flatMap { try? Data(contentsOf: $0, options: .mappedIfSafe) } ?? Data())
    }

    init(data: Data) {
        self.data = data
        var ranges: [String: Range<Int>] = [:]
        var calendar = ServiceCalendar()
        var updatedOn = ""
        data.withUnsafeBytes { (bytes: UnsafeRawBufferPointer) in
            var start = 0
            while start < bytes.count {
                let end = bytes[start...].firstIndex(of: UInt8(ascii: "\n")) ?? bytes.count
                if let tab = bytes[start..<end].firstIndex(of: UInt8(ascii: "\t")) {
                    let key = String(decoding: bytes[start..<tab], as: UTF8.self)
                    switch key {
                    case "#date":
                        updatedOn = String(decoding: bytes[(tab + 1)..<end], as: UTF8.self)
                    case "#holidays":
                        for item in String(decoding: bytes[(tab + 1)..<end], as: UTF8.self).split(separator: " ") {
                            guard let day = Int(item.dropFirst()) else { continue }
                            if item.hasPrefix("+") { calendar.daysOff.insert(day) } else { calendar.workdays.insert(day) }
                        }
                    case "#pace":
                        calendar.hourlyPace = String(decoding: bytes[(tab + 1)..<end], as: UTF8.self)
                            .split(separator: ";").map { $0.split(separator: ",").compactMap { Double($0) } }
                    default:
                        ranges[key] = (tab + 1)..<end
                    }
                }
                start = end + 1
            }
        }
        self.ranges = ranges
        self.calendar = calendar
        self.updatedOn = updatedOn
    }

    /// `uid` 是 TDX 寫法的路線代碼：TPE16111（臺北市）、NWT17360（新北市）
    func timetable(uid: String) -> BusTimetable? {
        lock.lock()
        defer { lock.unlock() }
        if let hit = cache[uid] { return hit }
        let value = ranges[uid].flatMap { try? JSONDecoder().decode(BusTimetable.self, from: data.subdata(in: $0)) }
        cache[uid] = value
        return value
    }

    /// 把官方標成「未發車」的站換成依時刻表推算的班次；推算不出來的維持原樣。
    func fillIn(_ states: [Int: ArrivalState], uid: String, now: Date = Date()) -> [Int: ArrivalState] {
        guard states.values.contains(.notDeparted(nil)), let timetable = timetable(uid: uid) else { return states }
        lock.lock()
        var shown = shownDepartures[uid] ?? [:]
        lock.unlock()
        let predictions = timetable.predictions(states: states, now: now, calendar: calendar, shown: &shown)
        lock.lock()
        shownDepartures[uid] = shown
        lock.unlock()
        var result = states
        for (stop, scheduled) in predictions {
            result[stop] = .scheduled(scheduled)
        }
        return result
    }

    /// 現在的公告班距（「12–15 分」）；沒有公告班距時回 nil
    func headwayText(uid: String, now: Date = Date()) -> String? {
        guard let timetable = timetable(uid: uid),
              let day = calendar.isHoliday(now) ? timetable.holiday : timetable.weekday else { return nil }
        let c = ServiceCalendar.gregorian.dateComponents([.hour, .minute], from: now)
        guard let rule = day.headway(atMinute: c.hour! * 60 + c.minute!) else { return nil }
        return rule.text
    }
}
