import UIKit

/// 把北捷的車廂擁擠度對應到地圖上的每一班車。
///
/// - 淡水信義、松山新店、中和新蘆、板南線：用車次號對應
/// - 文湖線：到站資料沒有車次號，用「下一站的到站時刻」找出是哪班車（見 `MetroLiveService.wenhuTrain`），
///   對上之後就一直跟著同一班車，不必每次重找
/// - 其他路線沒有公開的擁擠度，回傳的結果裡沒有那些車
struct MetroTrainCrowding {
    /// 一班在路上的車
    struct Train {
        var id: String
        var number: String?
        var plan: MetroTrainPlan
        var track: MetroTrack
        var destination: String
    }

    /// 地圖上的列車 → 文湖線擁擠度資料的車組
    private var wenhuMatches: [String: String] = [:]

    /// 每班車各車廂的擁擠度（從車頭數來第 1 節起排）；沒有資料的車不在結果裡
    mutating func cars(for trains: [Train], crowding: TRTCRaw.Crowding, system: MetroSystem, now: Date) -> [String: [Int]] {
        var result: [String: [Int]] = [:]
        var wenhu: [Train] = []
        for train in trains {
            if train.track.codes.first?.hasPrefix(MetroLiveService.wenhuLineID) == true {
                wenhu.append(train)
            } else if let number = train.number, let cars = crowding.byTrainNumber[number] {
                result[train.id] = cars
            }
        }
        guard !wenhu.isEmpty else { return result }

        let byNumber = Dictionary(crowding.wenhu.map { ($0.trainNumber, $0) }, uniquingKeysWith: { $1 })
        var matches: [String: String] = [:]
        // 已經對上的先保留；到終點折返後方向相反，要重新找
        for train in wenhu {
            guard let number = wenhuMatches[train.id], let record = byNumber[number],
                  record.upward == Self.isUpward(train) else { continue }
            matches[train.id] = number
        }
        var used = Set(matches.values)
        for train in wenhu where matches[train.id] == nil {
            guard let record = Self.wenhuRecord(for: train, in: crowding.wenhu, system: system, now: now),
                  used.insert(record.trainNumber).inserted else { continue }
            matches[train.id] = record.trainNumber
        }
        for (id, number) in matches { result[id] = byNumber[number]?.cars }
        wenhuMatches = matches
        return result
    }

    /// 往站碼數字變大的方向（往南港展覽館）
    private static func isUpward(_ train: Train) -> Bool {
        let forward = (train.plan.stops.last?.meters ?? 0) >= (train.plan.stops.first?.meters ?? 0)
        let ascending = (train.track.codes.first ?? "") < (train.track.codes.last ?? "")
        return forward == ascending
    }

    private static func wenhuRecord(for train: Train, in records: [TRTCRaw.WenhuTrain], system: MetroSystem, now: Date) -> TRTCRaw.WenhuTrain? {
        guard let next = train.plan.stops.first(where: { $0.arrive > now.timeIntervalSinceReferenceDate }),
              let i = train.track.stationMeters.firstIndex(where: { abs($0 - next.meters) < 1 }),
              let station = system.stations.first(where: { $0.code == train.track.codes[i] }) else { return nil }
        let arrival = MetroArrival(lineID: MetroLiveService.wenhuLineID, destination: train.destination,
                                   arrival: Date(timeIntervalSinceReferenceDate: next.arrive))
        return MetroLiveService.wenhuTrain(for: arrival, crowding: records, at: station, system: system)
    }

    /// 北捷的四級顏色：1 舒適（綠）、2 正常（黃）、3 略擠（橘）、4 擁擠（紅）；這節沒有資料時為灰色
    static func color(_ level: Int) -> UIColor {
        switch level {
        case 1: return UIColor(red: 0.13, green: 0.75, blue: 0.33, alpha: 1)
        case 2: return UIColor(red: 1.00, green: 0.86, blue: 0.10, alpha: 1)
        case 3: return UIColor(red: 1.00, green: 0.52, blue: 0.00, alpha: 1)
        case 4: return UIColor(red: 0.90, green: 0.08, blue: 0.12, alpha: 1)
        default: return UIColor(white: 0.62, alpha: 1)
        }
    }
}
