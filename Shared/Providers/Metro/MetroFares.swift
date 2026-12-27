import Foundation

/// 臺北捷運公司的官方票價表：臺北捷運五條路線與環狀線任兩站的票價。
///
/// 內建在 `metro_fares.json`，由 `tools/metro-fares/build_metro_fares.py` 從政府資料開放平臺產生。
/// 沒有機場捷運、淡海與安坑輕軌、三鶯線、貓空纜車。
struct MetroFareTable: Sendable {
    struct Fare: Hashable, Sendable {
        /// 全票（單程票、電子票證）
        var full: Int
        /// 敬老卡、愛心卡、愛心陪伴卡、臺北市與新北市兒童
        var concession: Int
    }

    /// 這一版票價的生效日「2026-09-29」
    let effective: String
    /// 站名 → 第幾站
    private let index: [String: Int]
    /// `levels[i][j]`（j < i）：第 i 站與第 j 站之間是第幾個價位。來回同價，只存一半
    private let levels: [[Int]]
    private let prices: [Fare]

    static let shared: MetroFareTable? = Bundle.main.url(forResource: "metro_fares", withExtension: "json")
        .flatMap { try? Data(contentsOf: $0) }
        .flatMap { try? MetroFareTable(data: $0) }

    init(data: Data) throws {
        struct File: Decodable {
            var effective: String
            var full: [Int]
            var concession: [Int]
            var stations: [String]
            var rows: [String]
        }
        let file = try JSONDecoder().decode(File.self, from: data)
        effective = file.effective
        prices = zip(file.full, file.concession).map { Fare(full: $0, concession: $1) }
        index = Dictionary(uniqueKeysWithValues: file.stations.enumerated().map { ($1, $0) })
        levels = file.rows.map { $0.compactMap(\.wholeNumberValue) }
    }

    /// 兩站之間的票價；同一站或不在表裡時是 nil
    func fare(from: String, to: String) -> Fare? {
        guard let a = index[from], let b = index[to], a != b else { return nil }
        return prices[levels[max(a, b)][min(a, b)]]
    }

    /// 「2026/9/29」
    var effectiveText: String { effective.split(separator: "-").compactMap { Int($0).map(String.init) }.joined(separator: "/") }

    /// 這趟車的官方票價；查不到時是 nil。
    /// 兩站都在機場捷運上時（例如機捷台北車站到三重）搭的是機捷，票價另計，不適用。
    static func official(from: MetroStation, to: MetroStation, system: MetroSystem) -> Fare? {
        guard system.id == MetroLiveService.trtcSystemID,
              MetroLiveService.commonOperatorPair(from: from, to: to, system: system)?.from.tdxOperator != "TYMC" else { return nil }
        return shared?.fare(from: from.name, to: to.name)
    }
}
