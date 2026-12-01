import Foundation

/// 解析 TDX 路線線型（WKT 格式，例如 "LINESTRING(121.5 25.0, 121.6 25.1)"）。
enum WKT {
    static func parsePoints(_ wkt: String) -> [GeoPoint] {
        guard let open = wkt.firstIndex(of: "(") else { return [] }
        let body = wkt[open...]
            .replacingOccurrences(of: "(", with: "")
            .replacingOccurrences(of: ")", with: "")
        return body.split(separator: ",").compactMap { pair in
            let nums = pair.split(whereSeparator: { $0 == " " || $0 == "\t" || $0 == "\n" }).compactMap { Double($0) }
            guard nums.count >= 2 else { return nil }
            let p = GeoPoint(lat: nums[1], lon: nums[0])
            return p.isValid ? p : nil
        }
    }
}
