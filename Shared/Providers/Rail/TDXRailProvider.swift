import Foundation
import os

enum TDXRailLog {
    static let logger = Logger(subsystem: "com.louishsueh.TaiwanTransit", category: "TDXRail")
}

enum TDXRailRaw {
    // 臺鐵 v3
    struct TRAStationList: Decodable { var Stations: [TRAStation]? }
    struct TRAStation: Decodable {
        var StationID: String
        var StationName: TDXRaw.Name
        var LocationCity: String?
    }

    struct TRATimetableList: Decodable { var TrainTimetables: [TRATimetable]? }
    struct TRATimetable: Decodable {
        var TrainInfo: TRATrainInfo
        var StopTimes: [StopTime]?
    }
    struct TRATrainInfo: Decodable {
        var TrainNo: String
        var TrainTypeName: TDXRaw.Name?
        var TrainTypeCode: FlexString?
        var EndingStationName: TDXRaw.Name?
        var WheelChairFlag: Int?
        var BikeFlag: Int?
        var DiningFlag: Int?
        var Note: String?
        var StartingStationName: TDXRaw.Name?
        /// 0 不經山海線、1 山線、2 海線、3 成追線
        var TripLine: FlexString?
    }
    struct StopTime: Decodable {
        var StationID: String?
        var StationName: TDXRaw.Name?
        var ArrivalTime: String?
        var DepartureTime: String?
        var StopSequence: Int?
    }

    struct TRAFareList: Decodable { var ODFares: [TRAODFare]? }
    struct TRAODFare: Decodable {
        var TrainType: FlexString?
        var Fares: [Fare]?
    }
    struct Fare: Decodable {
        var TicketType: FlexString?
        var FareClass: FlexString?
        var CabinClass: FlexString?
        var Price: Int?
    }

    struct TRALiveBoardList: Decodable { var TrainLiveBoards: [TRALiveBoard]? }
    /// 車站即時到離站（含停靠月台）
    struct TRAStationLiveBoardList: Decodable { var StationLiveBoards: [TRAStationLiveBoard]? }
    struct TRAStationLiveBoard: Decodable {
        var TrainNo: String?
        /// 停靠月台；"00" 代表還沒確定
        var Platform: String?
    }
    struct TRALiveBoard: Decodable {
        var TrainNo: String?
        var DelayTime: Int?
        var StationID: String?
        var StationName: TDXRaw.Name?
        /// 0 進站中、1 在站上、2 已離站
        var TrainStationStatus: Int?
    }

    // 高鐵 v2
    struct THSRStation: Decodable {
        var StationID: String
        var StationName: TDXRaw.Name
    }
    struct THSRTimetable: Decodable {
        var DailyTrainInfo: THSRTrainInfo
        var OriginStopTime: StopTime?
        var DestinationStopTime: StopTime?
    }
    struct THSRTrainInfo: Decodable {
        var TrainNo: String
        var EndingStationName: TDXRaw.Name?
        var Note: TDXRaw.Name?
    }
    struct THSRODFare: Decodable {
        var Fares: [Fare]?
    }
}

enum TDXRailMapper {
    static func traTrips(_ list: [TDXRailRaw.TRATimetable], from: String, to: String,
                         delays: [String: Int], fares: [String: Int]) -> [TrainTrip] {
        list.compactMap { t -> TrainTrip? in
            let stops = t.StopTimes ?? []
            let origin = stops.first(where: { $0.StationID == from }) ?? stops.first
            let dest = stops.first(where: { $0.StationID == to }) ?? stops.last
            guard let dep = origin?.DepartureTime ?? origin?.ArrivalTime,
                  let arr = dest?.ArrivalTime ?? dest?.DepartureTime else { return nil }
            let typeName = cleanTypeName(t.TrainInfo.TrainTypeName?.zh ?? "")
            let code = t.TrainInfo.TrainTypeCode?.value
            return TrainTrip(
                trainNo: t.TrainInfo.TrainNo,
                typeName: typeName.isEmpty ? "列車" : typeName,
                typeCode: code,
                departureTime: String(dep.prefix(5)),
                arrivalTime: String(arr.prefix(5)),
                endingStation: t.TrainInfo.EndingStationName?.zh ?? "",
                note: t.TrainInfo.Note?.trimmed.isEmpty == false ? t.TrainInfo.Note?.trimmed : nil,
                delayMinutes: delays[t.TrainInfo.TrainNo],
                fare: code.flatMap { fares[$0] },
                wheelchair: t.TrainInfo.WheelChairFlag == 1,
                bike: t.TrainInfo.BikeFlag == 1,
                dining: t.TrainInfo.DiningFlag == 1,
                stops: traStops(stops),
                startingStation: t.TrainInfo.StartingStationName?.zh,
                tripLine: tripLineName(t.TrainInfo.TripLine?.value)
            )
        }
        .sorted { (Fmt.minutes(ofDay: $0.departureTime) ?? 0) < (Fmt.minutes(ofDay: $1.departureTime) ?? 0) }
    }

    /// TDX 停靠站 → 停靠站列表（依停靠順序）
    static func traStops(_ raw: [TDXRailRaw.StopTime]) -> [TrainStop] {
        raw.enumerated()
            .sorted { ($0.element.StopSequence ?? $0.offset) < ($1.element.StopSequence ?? $1.offset) }
            .compactMap { _, s -> TrainStop? in
                guard let id = s.StationID else { return nil }
                let name = s.StationName?.zh.nonEmpty ?? TRANetwork.shared?.station(id: id)?.name ?? id
                return TrainStop(stationID: id, name: name,
                                 arrival: s.ArrivalTime.map { String($0.prefix(5)) },
                                 departure: s.DepartureTime.map { String($0.prefix(5)) })
            }
    }

    static func tripLineName(_ code: String?) -> String? {
        switch code {
        case "1": return "山線"
        case "2": return "海線"
        case "3": return "成追線"
        default: return nil
        }
    }

    /// 月台代碼整理成顯示用：去掉前面的 0（"02" → "2"、"03A" → "3A"）；空白或 "00"（還沒確定）回傳 nil
    static func platformName(_ raw: String?) -> String? {
        guard let text = raw?.trimmed, !text.isEmpty else { return nil }
        let digits = text.prefix { $0.isNumber }
        let rest = text.dropFirst(digits.count)
        let number = digits.drop { $0 == "0" }
        if number.isEmpty && rest.isEmpty { return nil }
        return (number.isEmpty && !digits.isEmpty ? "0" : String(number)) + rest
    }

    /// 從全部列車即時位置中找出指定車次
    static func livePosition(_ boards: [TDXRailRaw.TRALiveBoard], trainNo: String) -> TrainLivePosition? {
        guard let b = boards.first(where: { $0.TrainNo == trainNo }), let sid = b.StationID else { return nil }
        let name = b.StationName?.zh.nonEmpty ?? TRANetwork.shared?.station(id: sid)?.name ?? sid
        return TrainLivePosition(stationID: sid, stationName: name, status: b.TrainStationStatus ?? 2, delayMinutes: b.DelayTime ?? 0)
    }

    /// 車種名稱只留主要名稱，但保留車型編號：
    /// "自強(推拉式自強號且無自行車車廂)" → "自強"、"自強(3000)(EMU3000 型電車)" → "自強3000"、"普悠瑪(普悠瑪)" → "普悠瑪"
    static func cleanTypeName(_ raw: String) -> String {
        let text = raw.replacingOccurrences(of: "（", with: "(").replacingOccurrences(of: "）", with: ")")
        guard let open = text.firstIndex(of: "(") else { return text.trimmed }
        let base = String(text[..<open]).trimmed
        // 第一個括號裡是車型編號（例如 3000）就接在名稱後面
        let rest = text[text.index(after: open)...]
        if let close = rest.firstIndex(of: ")") {
            let first = rest[..<close].trimmingCharacters(in: .whitespaces)
            if !first.isEmpty, first.count <= 6, first.allSatisfy({ $0.isASCII && ($0.isNumber || $0.isLetter) }),
               first.contains(where: \.isNumber) {
                return base + first
            }
        }
        return base
    }

    /// 車種代碼 → 成人全票票價。
    /// 同一車種常有兩筆（西部幹線與繞行東部的另一方向，後者約貴三成），取較低的一般路線票價。
    static func traFareMap(_ list: [TDXRailRaw.TRAODFare]) -> [String: Int] {
        var map: [String: Int] = [:]
        for f in list {
            guard let type = f.TrainType?.value, !type.isEmpty else { continue }
            let adult = (f.Fares ?? []).filter { ($0.TicketType?.value ?? "1") == "1" && ($0.FareClass?.value ?? "1") == "1" }
            if let price = (adult.isEmpty ? (f.Fares ?? []) : adult).compactMap(\.Price).min() {
                map[type] = min(map[type] ?? .max, price)
            }
        }
        return map
    }

    static func thsrTrips(_ list: [TDXRailRaw.THSRTimetable]) -> [TrainTrip] {
        list.compactMap { t -> TrainTrip? in
            guard let dep = t.OriginStopTime?.DepartureTime ?? t.OriginStopTime?.ArrivalTime,
                  let arr = t.DestinationStopTime?.ArrivalTime ?? t.DestinationStopTime?.DepartureTime else { return nil }
            return TrainTrip(trainNo: t.DailyTrainInfo.TrainNo, typeName: "高鐵", typeCode: nil,
                             departureTime: String(dep.prefix(5)), arrivalTime: String(arr.prefix(5)),
                             endingStation: t.DailyTrainInfo.EndingStationName?.zh ?? "",
                             note: t.DailyTrainInfo.Note?.zh.isEmpty == false ? t.DailyTrainInfo.Note?.zh : nil,
                             delayMinutes: nil, fare: nil)
        }
        .sorted { (Fmt.minutes(ofDay: $0.departureTime) ?? 0) < (Fmt.minutes(ofDay: $1.departureTime) ?? 0) }
    }

    /// 從整天時刻表找出起訖站的班次（起站在訖站之前停靠）。
    static func thsrTrips(_ trains: [THSRTrain], from: String, to: String) -> [TrainTrip] {
        trains.compactMap { t -> TrainTrip? in
            guard let a = t.stops.firstIndex(where: { $0.stationID == from }),
                  let b = t.stops.firstIndex(where: { $0.stationID == to }), a < b,
                  let dep = t.stops[a].departure ?? t.stops[a].arrival,
                  let arr = t.stops[b].arrival ?? t.stops[b].departure else { return nil }
            return TrainTrip(trainNo: t.trainNo, typeName: "高鐵", typeCode: nil,
                             departureTime: String(dep.prefix(5)), arrivalTime: String(arr.prefix(5)),
                             endingStation: t.destinationName, note: t.note, delayMinutes: nil, fare: nil)
        }
        .sorted { (Fmt.minutes(ofDay: $0.departureTime) ?? 0) < (Fmt.minutes(ofDay: $1.departureTime) ?? 0) }
    }

    static func thsrFares(_ list: [TDXRailRaw.THSRODFare]) -> [RailFare] {
        var result: [RailFare] = []
        for f in (list.first?.Fares ?? []) {
            guard let price = f.Price else { continue }
            let cabin = f.CabinClass?.value == "2" ? "商務車廂" : "標準車廂"
            let ticket: String
            switch f.TicketType?.value ?? "1" {
            case "1": ticket = "全票"
            case "2": ticket = "來回票"
            case "3": ticket = "敬老票"
            case "4": ticket = "愛心票"
            case "5": ticket = "兒童票"
            default: ticket = "票種 \(f.TicketType?.value ?? "")"
            }
            let seat = f.FareClass?.value == "3" ? "自由座" : "對號座"
            let label = "\(cabin)・\(seat)・\(ticket)"
            if !result.contains(where: { $0.label == label }) { result.append(RailFare(label: label, price: price)) }
        }
        return result.sorted { $0.price > $1.price }
    }
}

final class TDXRailProvider: RailProvider, @unchecked Sendable {
    let system: RailSystem
    let isDemo = false
    private let client: TDXClient

    init(system: RailSystem, client: TDXClient = .shared) {
        self.system = system
        self.client = client
    }

    func stations() async throws -> [RailStation] {
        switch system {
        case .tra:
            let raw: TDXRailRaw.TRAStationList = try await client.get("basic/v3/Rail/TRA/Station")
            return (raw.Stations ?? []).map { RailStation(id: $0.StationID, name: $0.StationName.zh, city: $0.LocationCity) }
        case .thsr:
            // 高鐵 12 站內建（代碼與 TDX 相同），不必呼叫 API
            return THSRLine.stations.map { RailStation(id: $0.id, name: $0.name, city: nil) }
        }
    }

    func trips(from: RailStation, to: RailStation, date: Date) async throws -> [TrainTrip] {
        let day = Fmt.apiDate(date)
        switch system {
        case .tra:
            async let timetableTask: TDXRailRaw.TRATimetableList = client.get(Self.traTimetablePath(from: from.id, to: to.id, day: day))
            async let fareTask: TDXRailRaw.TRAFareList = client.get(Self.traFarePath(from: from.id, to: to.id))
            async let liveTask: TDXRailRaw.TRALiveBoardList = client.get("basic/v3/Rail/TRA/TrainLiveBoard")
            let timetable = try await timetableTask
            let fareRaw = try? await fareTask
            let fares = fareRaw.map { TDXRailMapper.traFareMap($0.ODFares ?? []) } ?? [:]
            let isToday = Fmt.apiDate(Date()) == day
            var delays: [String: Int] = [:]
            if isToday, let live = try? await liveTask {
                delays = TDXRailMapper.delayMap(live.TrainLiveBoards ?? [])
            }
            return TDXRailMapper.traTrips(timetable.TrainTimetables ?? [], from: from.id, to: to.id, delays: delays, fares: fares)
        case .thsr:
            // 一天只下載一次整天時刻表（與車站時刻表、班次停靠站共用），任何起訖站都從裡面找，不再逐一呼叫 API
            let trains = try await THSRTimetableCache.shared.trains(on: date, using: TDXTHSRTimetableProvider())
            return TDXRailMapper.thsrTrips(trains, from: from.id, to: to.id)
        }
    }

    func stationDepartures(at station: RailStation) async throws -> [StationDeparture] {
        guard system == .tra else { return [] }
        async let timetableTask: TDXRailRaw.TRAStationTimetableList = client.get(Self.traStationTimetablePath(stationID: station.id))
        async let liveTask: TDXRailRaw.TRALiveBoardList = client.get("basic/v3/Rail/TRA/TrainLiveBoard")
        async let platformsTask = stationPlatforms(station)
        async let linesTask = todayTripLines()
        let timetable = try await timetableTask
        // 即時位置取不到時仍顯示時刻表（只是沒有誤點資訊）
        let delays = (try? await liveTask).map { TDXRailMapper.delayMap($0.TrainLiveBoards ?? []) } ?? [:]
        var list = Self.applyPlatforms(await platformsTask,
                                       to: TDXRailMapper.stationDepartures(timetable.StationTimetables ?? [], stationID: station.id, delays: delays))
        // 山線／海線取不到時照樣顯示（只是不標山、海）；從本站到終點不經過山海線區段的車次也不標
        if let lines = await linesTask {
            list = list.map { d in
                var d = d
                d.tripLine = TRAMountainSeaSection.visibleTripLine(lines[d.trainNo], from: station.id, to: d.destinationID)
                return d
            }
        }
        return list
    }

    /// 分階段：① 車站時刻表（一個請求，先顯示最近幾班）② 即時誤點 ③ 山線／海線（要下載當天全部列車，最慢）。
    /// 依序送出，不同時搶 TDX 的請求額度；山線／海線今天已經下載過就從第一步起直接標上
    func stationDepartureStages(at station: RailStation) -> AsyncThrowingStream<StationDepartureUpdate, Error> {
        AsyncThrowingStream { continuation in
            let task = Task {
                guard system == .tra else {
                    continuation.yield(StationDepartureUpdate(stage: .complete, departures: []))
                    continuation.finish()
                    return
                }
                do {
                    let timetable: TDXRailRaw.TRAStationTimetableList = try await client.get(Self.traStationTimetablePath(stationID: station.id))
                    let raw = timetable.StationTimetables ?? []
                    var lines = await TRATripLineCache.shared.cached(day: Fmt.apiDate(Date()))
                    var platforms: [String: String] = [:]
                    func build(_ delays: [String: Int]) -> [StationDeparture] {
                        Self.applyPlatforms(platforms, to: Self.applyTripLines(
                            lines, to: TDXRailMapper.stationDepartures(raw, stationID: station.id, delays: delays), at: station))
                    }
                    continuation.yield(StationDepartureUpdate(stage: .timetable, departures: build([:])))
                    try Task.checkCancellation()

                    // 即時位置取不到時仍顯示時刻表（只是沒有誤點資訊）；本站月台跟誤點一起查
                    async let liveTask: TDXRailRaw.TRALiveBoardList? = try? client.get("basic/v3/Rail/TRA/TrainLiveBoard")
                    async let platformsTask = stationPlatforms(station)
                    let live = await liveTask
                    platforms = await platformsTask
                    let delays = live.map { TDXRailMapper.delayMap($0.TrainLiveBoards ?? []) } ?? [:]
                    try Task.checkCancellation()
                    if lines != nil {
                        continuation.yield(StationDepartureUpdate(stage: .complete, departures: build(delays)))
                        continuation.finish()
                        return
                    }
                    continuation.yield(StationDepartureUpdate(stage: .live, departures: build(delays)))

                    // 山線／海線取不到時照樣顯示（只是不標山、海）
                    lines = await todayTripLines()
                    continuation.yield(StationDepartureUpdate(stage: .complete, departures: build(delays)))
                    continuation.finish()
                } catch {
                    continuation.finish(throwing: error)
                }
            }
            continuation.onTermination = { _ in task.cancel() }
        }
    }

    /// 本站各車次的停靠月台（車站即時到離站；取不到就沒有月台）
    private func stationPlatforms(_ station: RailStation) async -> [String: String] {
        let board: TDXRailRaw.TRAStationLiveBoardList? = try? await client.get(
            "basic/v3/Rail/TRA/StationLiveBoard/Station/\(station.id)")
        return TDXRailMapper.platformMap(board?.StationLiveBoards ?? [])
    }

    private static func applyPlatforms(_ platforms: [String: String], to list: [StationDeparture]) -> [StationDeparture] {
        guard !platforms.isEmpty else { return list }
        return list.map { d in
            var d = d
            d.platform = platforms[d.trainNo]
            return d
        }
    }

    /// 標上山線／海線；從本站到終點不經過山海線區段的車次不標
    private static func applyTripLines(_ lines: [String: String]?, to list: [StationDeparture], at station: RailStation) -> [StationDeparture] {
        guard let lines else { return list }
        return list.map { d in
            var d = d
            d.tripLine = TRAMountainSeaSection.visibleTripLine(lines[d.trainNo], from: station.id, to: d.destinationID)
            return d
        }
    }

    /// 今天各車次的山線／海線（全部列車只取 TrainInfo；伺服器不支援 $select 時改下載完整資料）
    private func todayTripLines() async -> [String: String]? {
        let client = client
        return await TRATripLineCache.shared.lines(day: Fmt.apiDate(Date())) {
            let path = TDXRailProvider.traTodayTrainsPath
            if let list: TDXRailRaw.TRATrainLineList = try? await client.get(path, query: ["$select": "TrainInfo"]) {
                return TDXRailMapper.tripLineMap(list.TrainTimetables ?? [])
            }
            guard let list: TDXRailRaw.TRATrainLineList = try? await client.get(path) else { return nil }
            return TDXRailMapper.tripLineMap(list.TrainTimetables ?? [])
        }
    }

    static func traTimetablePath(from: String, to: String, day: String) -> String {
        "basic/v3/Rail/TRA/DailyTrainTimetable/OD/\(from)/to/\(to)/\(day)"
    }

    static func traFarePath(from: String, to: String) -> String {
        "basic/v3/Rail/TRA/ODFare/\(from)/to/\(to)"
    }

    /// 預先下載某天某起訖站的時刻表與票價（存到手機，之後查詢直接讀取）。
    /// 臺鐵：起訖站時刻表＋票價；高鐵：整天時刻表（所有起訖站共用）。
    func prefetch(from: RailStation, to: RailStation, date: Date) async {
        switch system {
        case .tra:
            let day = Fmt.apiDate(date)
            let _: TDXRailRaw.TRATimetableList? = try? await client.get(Self.traTimetablePath(from: from.id, to: to.id, day: day))
            let _: TDXRailRaw.TRAFareList? = try? await client.get(Self.traFarePath(from: from.id, to: to.id))
        case .thsr:
            _ = try? await THSRTimetableCache.shared.trains(on: date, using: TDXTHSRTimetableProvider())
        }
    }

    func trainRun(for trip: TrainTrip, from: RailStation, to: RailStation, date: Date) async throws -> TrainRun {
        let day = Fmt.apiDate(date)
        var stops = trip.stops
        if system == .tra, let full = await fullTRAStops(trainNo: trip.trainNo, day: day), full.count >= stops.count {
            // 整班車的時刻（含上車站之前、下車站之後的停靠站）；取不到時用查詢結果附帶的停靠站
            stops = full
        }
        var live: TrainLivePosition?
        var platform: String?
        if system == .tra, Fmt.apiDate(Date()) == day {
            // 列車位置與上車站月台一起查（月台只在車站即時到離站資料裡，快到站的列車才有）
            async let boardTask: TDXRailRaw.TRALiveBoardList? = getWithRetry("basic/v3/Rail/TRA/TrainLiveBoard")
            async let stationTask: TDXRailRaw.TRAStationLiveBoardList? = getWithRetry(
                "basic/v3/Rail/TRA/StationLiveBoard/Station/\(from.id)",
                query: ["$filter": "TrainNo eq \(TDXClient.literal(trip.trainNo))"])
            if let board = await boardTask {
                live = TDXRailMapper.livePosition(board.TrainLiveBoards ?? [], trainNo: trip.trainNo)
            }
            if let station = await stationTask {
                platform = TDXRailMapper.platformName(
                    station.StationLiveBoards?.first { $0.TrainNo == trip.trainNo }?.Platform)
            }
        }
        guard !stops.isEmpty else { throw TransitError.notFound }
        return TrainRun(stops: stops, live: live, platform: platform)
    }

    /// 整班車停靠站：今天用「當日車次」、其他日期用「指定日期時刻表＋車次篩選」，都取不到再用定期時刻表。
    /// 同一天同車次會記住結果，避免重複呼叫（TDX 有流量限制）。
    private func fullTRAStops(trainNo: String, day: String) async -> [TrainStop]? {
        let cacheKey = "\(day)#\(trainNo)"
        if let cached = await TRAStopsCache.shared.get(cacheKey) { return cached }
        let isToday = Fmt.apiDate(Date()) == day
        let attempts: [(path: String, query: [String: String])] = [
            isToday ? ("basic/v3/Rail/TRA/DailyTrainTimetable/Today/TrainNo/\(trainNo)", [:])
                    : ("basic/v3/Rail/TRA/DailyTrainTimetable/TrainDate/\(day)",
                       ["$filter": "TrainInfo/TrainNo eq \(TDXClient.literal(trainNo))"]),
            ("basic/v3/Rail/TRA/GeneralTrainTimetable/TrainNo/\(trainNo)", [:]),
        ]
        for attempt in attempts {
            if let list: TDXRailRaw.TRATimetableList = await getWithRetry(attempt.path, query: attempt.query),
               let raw = list.TrainTimetables?.first(where: { $0.TrainInfo.TrainNo == trainNo })?.StopTimes, !raw.isEmpty {
                let stops = TDXRailMapper.traStops(raw)
                await TRAStopsCache.shared.set(cacheKey, stops)
                return stops
            }
        }
        return nil
    }

    /// 取不到就回 nil（429 的排隊與重試已由 TDXClient 統一處理，這裡不再自己重試）
    private func getWithRetry<T: Decodable>(_ path: String, query: [String: String] = [:]) async -> T? {
        do {
            let value: T = try await client.get(path, query: query)
            TDXRailLog.logger.debug("OK \(path, privacy: .public)")
            return value
        } catch {
            TDXRailLog.logger.debug("FAIL \(path, privacy: .public): \(String(describing: error), privacy: .public)")
            return nil
        }
    }

    func fares(from: RailStation, to: RailStation) async throws -> [RailFare] {
        switch system {
        case .tra:
            let raw: TDXRailRaw.TRAFareList = try await client.get(Self.traFarePath(from: from.id, to: to.id))
            return TDXRailMapper.traFareMap(raw.ODFares ?? []).map { RailFare(label: "車種 \($0.key)", price: $0.value) }
                .sorted { $0.price > $1.price }
        case .thsr:
            let raw: [TDXRailRaw.THSRODFare] = try await client.get("basic/v2/Rail/THSR/ODFare/\(from.id)/to/\(to.id)")
            return TDXRailMapper.thsrFares(raw)
        }
    }
}

/// 已取得的整班車停靠站（記憶體快取）
actor TRAStopsCache {
    static let shared = TRAStopsCache()
    private var store: [String: [TrainStop]] = [:]
    func get(_ key: String) -> [TrainStop]? { store[key] }
    func set(_ key: String, _ value: [TrainStop]) {
        if store.count > 200 { store.removeAll() }
        store[key] = value
    }
}

/// 示範資料：未設定 TDX 金鑰時用來預覽介面（不是真實班次）。
final class DemoRailProvider: RailProvider, @unchecked Sendable {
    let system: RailSystem
    let isDemo = true

    init(system: RailSystem) {
        self.system = system
    }

    /// 臺鐵用內建路網的完整車站（真實車站代碼）；高鐵用內建 12 站。
    func stations() async throws -> [RailStation] {
        if system == .tra, let network = TRANetwork.shared {
            return network.stations.map(\.railStation)
        }
        return RailProviders.builtinStations(for: system)
    }

    /// 臺鐵各車種示範參數：平均時速、每公里票價（約略依臺鐵費率）
    static let traTypes: [(name: String, kmh: Double, farePerKm: Double)] = [
        ("自強", 80, 2.27), ("區間", 45, 1.46), ("莒光", 65, 1.75), ("區間快", 60, 1.46),
    ]

    /// 兩站間示範距離（公里）
    func demoDistanceKm(from: RailStation, to: RailStation) -> Double {
        if system == .tra, let km = TRANetwork.shared?.estimatedRailKm(from: from.id, to: to.id) {
            return max(3, km)
        }
        let all = RailProviders.builtinStations(for: system)
        let i = all.firstIndex(where: { $0.id == from.id }) ?? 0
        let j = all.firstIndex(where: { $0.id == to.id }) ?? 1
        return Double(max(1, abs(j - i))) * 30
    }

    func trips(from: RailStation, to: RailStation, date: Date) async throws -> [TrainTrip] {
        try await Task.sleep(nanoseconds: 250_000_000)
        let km = demoDistanceKm(from: from, to: to)
        if system == .thsr {
            // 與高鐵車站時刻表用同一份示範班表，點班次才查得到同一車次的停靠站
            return DemoTHSRTimetableProvider.generate().compactMap { t -> TrainTrip? in
                guard let a = t.stops.firstIndex(where: { $0.stationID == from.id }),
                      let b = t.stops.firstIndex(where: { $0.stationID == to.id }), a < b,
                      let dep = t.stops[a].time, let arr = t.stops[b].arrival ?? t.stops[b].time else { return nil }
                return TrainTrip(trainNo: t.trainNo, typeName: "高鐵", typeCode: nil,
                                 departureTime: dep, arrivalTime: arr, endingStation: t.destinationName,
                                 note: t.kind.title, delayMinutes: nil,
                                 fare: max(40, Int((km * 4.5).rounded())), wheelchair: true)
            }
            .sorted { (Fmt.minutes(ofDay: $0.departureTime) ?? 0) < (Fmt.minutes(ofDay: $1.departureTime) ?? 0) }
        }
        var trips: [TrainTrip] = []
        let types: [(name: String, kmh: Double, farePerKm: Double)] = system == .thsr
            ? [("高鐵", 200, 4.5)]
            : Self.traTypes
        var no = system == .thsr ? 600 : 100
        for hour in 6...22 {
            for (k, t) in types.enumerated() where (hour + k) % 2 == 0 || types.count == 1 {
                let depMin = hour * 60 + (k * 17 + hour * 7) % 60
                let duration = Int((km / t.kmh * 60).rounded()) + 2
                let arrMin = depMin + duration
                no += 3
                trips.append(TrainTrip(
                    trainNo: String(no), typeName: t.name, typeCode: nil,
                    departureTime: String(format: "%02d:%02d", (depMin / 60) % 24, depMin % 60),
                    arrivalTime: String(format: "%02d:%02d", (arrMin / 60) % 24, arrMin % 60),
                    endingStation: to.name, note: nil,
                    delayMinutes: (no % 5 == 0) ? 3 : 0,
                    fare: max(system == .thsr ? 40 : 15, Int((km * t.farePerKm).rounded())),
                    wheelchair: true, bike: t.name == "區間", dining: false))
            }
        }
        return trips.sorted { (Fmt.minutes(ofDay: $0.departureTime) ?? 0) < (Fmt.minutes(ofDay: $1.departureTime) ?? 0) }
    }

    func fares(from: RailStation, to: RailStation) async throws -> [RailFare] {
        [RailFare(label: "示範票價", price: 100)]
    }

    /// 示範車站時刻表：往路線兩端各有自強、區間等班次（不是真實班次）
    func stationDepartures(at station: RailStation) async throws -> [StationDeparture] {
        try await Task.sleep(nanoseconds: 250_000_000)
        guard system == .tra else { return [] }
        let ends = Self.demoDestinations(for: station)
        var list: [StationDeparture] = []
        var no = 1100 + (Int(station.id) ?? 0) % 37 * 4
        for hour in 5...23 {
            for (k, t) in Self.traTypes.enumerated() where (hour + k) % 2 == 0 {
                for (dir, end) in ends.enumerated() {
                    let minute = (k * 17 + hour * 7 + dir * 23) % 60
                    no += 2
                    list.append(StationDeparture(trainNo: String(no), typeName: t.name, typeCode: nil,
                                                 departureTime: String(format: "%02d:%02d", hour, minute),
                                                 destinationID: end.id, destinationName: end.name,
                                                 direction: dir, delayMinutes: no % 5 == 0 ? 4 : 0,
                                                 platform: "\(dir + 1)\(no % 4 == 0 ? "B" : "A")"))
                }
            }
        }
        return TRAStationBoard.sorted(list)
    }

    /// 示範班次的終點：本站以外、往南與往北各一個主要車站
    static func demoDestinations(for station: RailStation) -> [RailStation] {
        let north = station.id == "0900" ? RailStation(id: "1000", name: "臺北") : RailStation(id: "0900", name: "基隆")
        let south = station.id == "4400" ? RailStation(id: "4080", name: "嘉義") : RailStation(id: "4400", name: "高雄")
        return [south, north]
    }

    func trainRun(for trip: TrainTrip, from: RailStation, to: RailStation, date: Date) async throws -> TrainRun {
        if !trip.stops.isEmpty { return TrainRun(stops: trip.stops, live: nil) }
        var trip = trip
        if trip.arrivalTime.isEmpty, let dep = Fmt.minutes(ofDay: trip.departureTime) {
            // 從車站時刻表點進來的示範班次沒有抵達時間：依距離與車種速度推算
            let kmh = Self.traTypes.first { trip.typeName.contains($0.name) }?.kmh ?? 60
            let arr = dep + Int((demoDistanceKm(from: from, to: to) / kmh * 60).rounded()) + 2
            trip.arrivalTime = String(format: "%02d:%02d", (arr / 60) % 24, arr % 60)
        }
        let stops = await Task.detached(priority: .userInitiated) { [trip] in
            DemoTrainStops.make(trip: trip, from: from, to: to)
        }.value
        return TrainRun(stops: stops, live: nil)
    }
}
