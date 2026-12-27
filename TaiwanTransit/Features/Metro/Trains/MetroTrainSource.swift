import Foundation

/// 一條路線的列車：軌道、資料來源，以及把原始資料換成每班車的行程。
struct MetroTrainLine: Sendable {
    enum Source: Equatable, Sendable {
        /// 北捷 API 的全路網到站倒數（每 15 秒更新）
        case live
        /// TDX 逐站時刻表
        case timetable(operator: String)
    }

    let id: String
    let line: MetroLine
    let system: MetroSystem
    let source: Source
    let tracks: [MetroTrack]

    /// 沒有公開即時資料也沒有逐站時刻表的路線（台中捷運、貓空纜車）回傳 nil：不畫列車
    static func source(for line: MetroLine, trtcConfigured: Bool) -> Source? {
        switch (line.tdxOperator, line.id) {
        case (_, "MK"), ("TMRT", _): return nil
        case ("NTMC", "V"): return .timetable(operator: "NTDLRT")
        case ("NTMC", "K"): return .timetable(operator: "NTALRT")
        case (let op, let id):
            let isTRTC = (op == "TRTC" || op == "NTMC") && MetroLiveService.trtcLiveLineIDs.contains(id)
            return isTRTC && trtcConfigured ? .live : .timetable(operator: op)
        }
    }

    init?(line: MetroLine, system: MetroSystem, trtcConfigured: Bool) {
        guard let source = Self.source(for: line, trtcConfigured: trtcConfigured) else { return nil }
        self.source = source
        self.line = line
        self.system = system
        id = "\(system.id)|\(line.id)"
        // 環狀輕軌的時刻表以籬仔內（C1）為起訖站
        tracks = line.branches.compactMap { MetroTrack(line: line, branch: $0, system: system, loopStart: "C1") }
    }

    // MARK: 即時：到站倒數 → 每班車的行程

    /// 中和新蘆線往南勢角的車來自兩個分支：車次號 43x、44x 是蘆洲的車，其他是迴龍的車。
    static func isLuzhouTrain(_ number: String) -> Bool { number.hasPrefix("43") || number.hasPrefix("44") }

    /// 北捷資料沒有路線代碼：板南線、文湖線都有「忠孝復興往南港展覽館」，有車次號的是板南線
    private func owns(_ track: TRTCRaw.Track, station: String, destination: String) -> Bool {
        guard station == "忠孝復興", destination == "南港展覽館" else { return true }
        let numbered = !(track.TrainNumber ?? "").trimmed.isEmpty
        return numbered == (line.id != MetroLiveService.wenhuLineID)
    }

    func observations(from snapshot: TRTCRaw.TrackSnapshot, now: Date) -> [MetroTrainTracker.Observation] {
        struct Key: Hashable { var track: Int; var destination: Int; var forward: Bool }
        var arrivals: [Key: [MetroLiveSolver.Arrival]] = [:]
        let names = tracks.map { $0.names.map(MetroLiveService.normalizedStationName) }
        for raw in snapshot.tracks {
            guard let station = raw.StationName.map(MetroLiveService.normalizedStationName),
                  let destination = raw.DestinationName.map(MetroLiveService.normalizedStationName),
                  let seconds = MetroLiveService.countdownSeconds(raw.CountDown),
                  owns(raw, station: station, destination: destination) else { continue }
            let number = raw.TrainNumber.flatMap { $0.trimmed.isEmpty ? nil : $0.trimmed }
            let time = MetroLiveService.countdownStart(raw.NowDateTime, fetchedAt: snapshot.fetchedAt)
                .addingTimeInterval(TimeInterval(seconds)).timeIntervalSinceReferenceDate
            for t in tracks.indices {
                guard let i = names[t].firstIndex(of: station), let d = names[t].firstIndex(of: destination), i != d else { continue }
                arrivals[Key(track: t, destination: d, forward: d > i), default: []]
                    .append(.init(index: d > i ? i : names[t].count - 1 - i, time: time, number: number))
            }
        }
        var result: [MetroTrainTracker.Observation] = []
        // 兩個分支共用的路段會各推算出同一班車，只留一班
        var seen = Set<String>()
        for (key, items) in arrivals.sorted(by: { $0.key.track < $1.key.track }) {
            let track = tracks[key.track]
            let order = key.forward ? Array(0...key.destination) : Array((key.destination..<track.codes.count).reversed())
            let destination = track.names[key.destination]
            for train in MetroLiveSolver.trains(items, leg: Self.leg(track: track, order: order), now: now.timeIntervalSinceReferenceDate) {
                if line.id == "O", let number = train.number {
                    guard Self.isLuzhouTrain(number) == track.names.contains("蘆洲") else { continue }
                } else if !seen.insert("\(destination)|\(track.codes[order[train.nextIndex]])").inserted {
                    continue
                }
                result.append(.init(group: "\(track.id)>\(destination)", number: train.number, plan: train.plan))
            }
        }
        return result
    }

    private static func leg(track: MetroTrack, order: [Int]) -> MetroLiveSolver.Leg {
        let meters = order.map { track.stationMeters[$0] }
        let times = MetroRunTimes.shared
        return .init(meters: meters,
                     runs: zip(order, order.dropFirst()).map { a, b in
                         times.run(from: track.codes[a], to: track.codes[b], meters: abs(track.stationMeters[a] - track.stationMeters[b]))
                     },
                     dwells: order.map { times.dwell(at: track.codes[$0]) })
    }

    // MARK: 時刻表 → 每班車的行程

    /// 時刻表上的一班車
    struct ScheduledTrain: Sendable {
        var group: String
        var plan: MetroTrainPlan
    }

    /// 營運日：凌晨 4 點前算前一天
    static func serviceDay(at now: Date) -> (midnight: Date, weekday: Int) {
        var calendar = Calendar(identifier: .gregorian)
        calendar.timeZone = TimeZone(identifier: "Asia/Taipei")!
        let shifted = now.addingTimeInterval(TimeInterval(-MetroLiveService.serviceDayStartHour * 3600))
        return (calendar.startOfDay(for: shifted), calendar.component(.weekday, from: shifted))
    }

    func scheduledTrains(from raw: [TDXMetroRaw.StationTimeTable], now: Date) -> [ScheduledTrain] {
        struct Key: Hashable { var route: String; var direction: String; var destination: String; var type: Int }
        let day = Self.serviceDay(at: now)
        let midnight = day.midnight.timeIntervalSinceReferenceDate
        var departures: [Key: [String: Set<Int>]] = [:]
        for table in raw where table.LineID == nil || table.LineID == line.id {
            guard table.ServiceDay?.runs(onWeekday: day.weekday) ?? true, let station = table.StationID,
                  let destination = table.DestinationStaionID else { continue }
            for t in table.Timetables ?? [] {
                guard let minutes = MetroLiveService.minutesOfDay(t.DepartureTime ?? t.ArrivalTime) else { continue }
                let key = Key(route: table.RouteID ?? "", direction: table.Direction?.value ?? "", destination: destination, type: t.TrainType?.int ?? 0)
                departures[key, default: [:]][station, default: []].insert(minutes)
            }
        }
        return departures.flatMap { key, stations -> [ScheduledTrain] in
            // 同一個終點有兩個分支時（淡海輕軌往紅樹林），選包含最多車站的那一條
            func covered(_ track: MetroTrack) -> Int { stations.keys.filter(track.codes.contains).count }
            guard let track = tracks.filter({ $0.codes.contains(key.destination) }).max(by: { covered($0) < covered($1) }),
                  let order = Self.order(on: track, destination: key.destination, stations: Set(stations.keys), direction: key.direction) else { return [] }
            var byIndex: [Int: [TimeInterval]] = [:]
            for (k, i) in order.enumerated().dropLast() {
                if let minutes = stations[track.codes[i]] { byIndex[k] = minutes.map { midnight + Double($0) * 60 } }
            }
            return MetroTimetableSolver.plans(departures: byIndex, meters: order.map { track.stationMeters[$0] })
                .map { ScheduledTrain(group: "\(track.id)>\(track.names[order[order.count - 1]])", plan: $0) }
        }
    }

    /// 往 `destination` 的車依序經過軌道上的哪些站
    static func order(on track: MetroTrack, destination: String, stations: Set<String>, direction: String) -> [Int]? {
        let all = Array(track.codes.indices)
        // 環狀線：TDX 方向 0 是站碼遞增，1 是遞減
        if track.isLoop { return direction == "1" ? all.reversed() : all }
        guard let d = track.codes.firstIndex(of: destination) else { return nil }
        let before = track.codes[..<d].filter(stations.contains).count
        let after = track.codes[(d + 1)...].filter(stations.contains).count
        guard before + after > 0 else { return nil }
        return before >= after ? Array(0...d) : Array((d..<track.codes.count).reversed())
    }

    /// 今天的逐站時刻表。每種營運日各一份，只下載今天這一種（TDX 快取存在手機 7 天）。
    static func timetable(lineID: String, operator op: String, now: Date) async throws -> [TDXMetroRaw.StationTimeTable] {
        let days = ["Sunday", "Monday", "Tuesday", "Wednesday", "Thursday", "Friday", "Saturday"]
        let day = days[serviceDay(at: now).weekday - 1]
        return try await TDXClient.shared.get("basic/v2/Rail/Metro/StationTimeTable/\(op)", query: [
            "$filter": "LineID eq \(TDXClient.literal(lineID)) and ServiceDay/\(day) eq true",
        ])
    }
}
