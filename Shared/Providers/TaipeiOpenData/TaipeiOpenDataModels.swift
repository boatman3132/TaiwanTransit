import Foundation

/// 臺北市公車動態資訊開放資料（https://tcgbusfs.blob.core.windows.net/blobbus/）原始格式。
enum TPRaw {
    struct Envelope<T: Decodable>: Decodable {
        var BusInfo: [T]
    }

    struct Route: Decodable {
        var Id: FlexString
        var nameZh: String?
        var departureZh: String?
        var destinationZh: String?
        var providerName: String?
        var pathAttributeId: FlexString?
        var goFirstBusTime: String?
        var goLastBusTime: String?
        var backFirstBusTime: String?
        var backLastBusTime: String?
        var holidayGoFirstBusTime: String?
        var holidayGoLastBusTime: String?
        var holidayBackFirstBusTime: String?
        var holidayBackLastBusTime: String?
        var peakHeadway: String?
        var offPeakHeadway: String?
        var holidayPeakHeadway: String?
        var holidayOffPeakHeadway: String?
        var headwayDesc: String?
        var ticketPriceDescriptionZh: String?
        var segmentBufferZh: String?
        var roadMapUrl: String?
    }

    struct Stop: Decodable {
        var Id: FlexString
        var routeId: FlexString
        var nameZh: String?
        var seqNo: FlexString?
        var goBack: FlexString?
        var longitude: FlexString?
        var latitude: FlexString?
        var stopLocationId: FlexString?
    }

    struct Estimate: Decodable {
        var RouteID: FlexString
        var StopID: FlexString
        var EstimateTime: FlexString
        var GoBack: FlexString?
    }

    /// 路線軌跡（GetBusShape.gz）：每筆是一條路線一個方向的 WKT 線型。
    struct Shape: Decodable {
        var RouteID: FlexString
        var SubRouteID: FlexString?
        var GoBack: FlexString?
        var wkt: String?
    }

    struct Bus: Decodable {
        var BusID: FlexString?
        var CarType: FlexString?
        var RouteID: FlexString?
        var GoBack: FlexString?
        var Longitude: FlexString?
        var Latitude: FlexString?
        var Azimuth: FlexString?
        var Speed: FlexString?
        var DataTime: FlexString?
        var DutyStatus: FlexString?
    }

    struct BusEvent: Decodable {
        var BusID: FlexString?
        var CarType: FlexString?
        var RouteID: FlexString?
        var GoBack: FlexString?
        var StopID: FlexString?
        var CarOnStop: FlexString?
        var DataTime: FlexString?
    }

    struct StopLocation: Decodable {
        var id: FlexString
        var name: String?
        var lon: FlexString?
        var lat: FlexString?
    }
}

/// 一個實體站位（多條路線共用）。
struct TPLocation: Hashable, Sendable {
    var id: Int
    var name: String
    var point: GeoPoint
}

struct TPStopMeta: Hashable, Sendable {
    var stopID: Int
    var routeID: Int
    var direction: Int
    var name: String
}

/// 處理過的靜態資料（路線、站牌、站位）。
struct TPStaticData: Sendable {
    var routes: [Int: BusRoute]
    /// pathAttributeId → route Id（車輛資料的 RouteID 有時是 pathAttributeId）
    var pathToRoute: [Int: Int]
    /// route Id → 方向 → 依序的站牌
    var stopsByRoute: [Int: [Int: [BusStop]]]
    var stopMeta: [Int: TPStopMeta]
    var locations: [TPLocation]
    /// 站位 id → 站牌 id
    var stopsByLocation: [Int: [Int]]
    var loadedAt: Date

    func routeID(forVehicleRouteID raw: Int) -> Int? {
        if routes[raw] != nil { return raw }
        return pathToRoute[raw]
    }
}

enum TPParser {
    static func estimateState(_ raw: String) -> ArrivalState {
        guard let v = Int(raw.trimmingCharacters(in: .whitespaces)) else { return .unknown }
        switch v {
        case 0...: return .seconds(v)
        case -1: return .notDeparted(nil)
        case -2: return .noStop
        case -3: return .lastBusPassed
        case -4: return .notOperating
        default: return .unknown
        }
    }

    static func makeRoute(_ r: TPRaw.Route, id: Int) -> BusRoute {
        var details: [InfoItem] = []
        func add(_ title: String, _ value: String?) {
            if let v = value?.trimmed, !v.isEmpty { details.append(InfoItem(title: title, value: v)) }
        }
        func range(_ a: String?, _ b: String?) -> String? {
            guard let a = Fmt.hhmm(a), let b = Fmt.hhmm(b) else { return nil }
            return "\(a) – \(b)"
        }
        add("營運業者", r.providerName)
        add("去程首末班（平日）", range(r.goFirstBusTime, r.goLastBusTime))
        add("返程首末班（平日）", range(r.backFirstBusTime, r.backLastBusTime))
        add("去程首末班（假日）", range(r.holidayGoFirstBusTime, r.holidayGoLastBusTime))
        add("返程首末班（假日）", range(r.holidayBackFirstBusTime, r.holidayBackLastBusTime))
        add("尖峰班距", Fmt.headway(r.peakHeadway))
        add("離峰班距", Fmt.headway(r.offPeakHeadway))
        add("假日尖峰班距", Fmt.headway(r.holidayPeakHeadway))
        add("假日離峰班距", Fmt.headway(r.holidayOffPeakHeadway))
        add("班距說明", r.headwayDesc)
        add("票價", r.ticketPriceDescriptionZh)
        add("分段緩衝區", r.segmentBufferZh)
        add("路線圖", r.roadMapUrl)

        return BusRoute(
            source: .taipeiOpenData,
            providerID: String(id),
            name: r.nameZh?.trimmed ?? String(id),
            departure: r.departureZh?.trimmed ?? "",
            destination: r.destinationZh?.trimmed ?? "",
            city: "Taipei",
            cityName: "雙北",
            operatorName: r.providerName?.trimmed ?? "",
            details: details
        )
    }

    static func buildStatic(routeData: Data, stopData: Data, locationData: Data) throws -> TPStaticData {
        let routes = try HTTPClient.decode(TPRaw.Envelope<TPRaw.Route>.self, from: routeData).BusInfo
        let stops = try HTTPClient.decode(TPRaw.Envelope<TPRaw.Stop>.self, from: stopData).BusInfo
        let locations = try HTTPClient.decode(TPRaw.Envelope<TPRaw.StopLocation>.self, from: locationData).BusInfo

        var routeMap: [Int: BusRoute] = [:]
        var pathMap: [Int: Int] = [:]
        for r in routes {
            guard let id = r.Id.int else { continue }
            if let p = r.pathAttributeId?.int { pathMap[p] = id }
            if routeMap[id] == nil { routeMap[id] = makeRoute(r, id: id) }
        }

        var byRoute: [Int: [Int: [BusStop]]] = [:]
        var meta: [Int: TPStopMeta] = [:]
        var byLocation: [Int: [Int]] = [:]
        for s in stops {
            guard let sid = s.Id.int, let rid = s.routeId.int, routeMap[rid] != nil else { continue }
            let dir = s.goBack?.int ?? 0
            let name = s.nameZh?.trimmed ?? ""
            let point = GeoPoint(lat: s.latitude?.double ?? 0, lon: s.longitude?.double ?? 0)
            let locID = s.stopLocationId?.int
            let stop = BusStop(id: String(sid), name: name, location: point, sequence: s.seqNo?.int ?? 0,
                               stationID: locID.map(String.init))
            byRoute[rid, default: [:]][dir, default: []].append(stop)
            meta[sid] = TPStopMeta(stopID: sid, routeID: rid, direction: dir, name: name)
            if let locID { byLocation[locID, default: []].append(sid) }
        }
        for (rid, dirs) in byRoute {
            for (dir, list) in dirs {
                byRoute[rid]?[dir] = list.sorted { $0.sequence < $1.sequence }
            }
        }

        let locs: [TPLocation] = locations.compactMap { l in
            guard let id = l.id.int else { return nil }
            let p = GeoPoint(lat: l.lat?.double ?? 0, lon: l.lon?.double ?? 0)
            guard p.isValid else { return nil }
            return TPLocation(id: id, name: l.name?.trimmed ?? "", point: p)
        }

        return TPStaticData(routes: routeMap, pathToRoute: pathMap, stopsByRoute: byRoute, stopMeta: meta,
                            locations: locs, stopsByLocation: byLocation, loadedAt: Date())
    }

    /// route Id → stop Id → 狀態
    static func parseEstimates(_ data: Data) throws -> [Int: [Int: ArrivalState]] {
        let list = try HTTPClient.decode(TPRaw.Envelope<TPRaw.Estimate>.self, from: data).BusInfo
        var map: [Int: [Int: ArrivalState]] = [:]
        for e in list {
            guard let r = e.RouteID.int, let s = e.StopID.int else { continue }
            let state = estimateState(e.EstimateTime.value)
            if let existing = map[r]?[s], existing.sortValue <= state.sortValue { continue }
            map[r, default: [:]][s] = state
        }
        return map
    }

    /// route Id → 方向（0 去程、1 返程）→ 線型座標。只取主路線（SubRouteID 為 -1 或沒填），支線略過。
    /// 檔案本身是陣列；保險起見也接受 `{"BusInfo": [...]}` 外層。
    static func parseShapes(_ data: Data) throws -> [Int: [Int: [GeoPoint]]] {
        let list: [TPRaw.Shape]
        if let array = try? HTTPClient.decode([TPRaw.Shape].self, from: data) {
            list = array
        } else {
            list = try HTTPClient.decode(TPRaw.Envelope<TPRaw.Shape>.self, from: data).BusInfo
        }
        var map: [Int: [Int: [GeoPoint]]] = [:]
        for s in list {
            guard let r = s.RouteID.int, let wkt = s.wkt else { continue }
            if let sub = s.SubRouteID?.int, sub != -1 { continue }
            let dir = s.GoBack?.int ?? 0
            guard map[r]?[dir] == nil else { continue }
            let points = WKT.parsePoints(wkt)
            if points.count >= 2 { map[r, default: [:]][dir] = points }
        }
        return map
    }
}
