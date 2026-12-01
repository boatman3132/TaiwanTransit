import Foundation

/// 可容忍數字或字串的 JSON 欄位（開放資料欄位型別常不一致）。
struct FlexString: Decodable, Hashable, Sendable {
    var value: String

    init(_ value: String) { self.value = value }

    init(from decoder: Decoder) throws {
        let c = try decoder.singleValueContainer()
        if c.decodeNil() { value = ""; return }
        if let s = try? c.decode(String.self) { value = s; return }
        if let i = try? c.decode(Int.self) { value = String(i); return }
        if let d = try? c.decode(Double.self) {
            value = d == d.rounded() && abs(d) < 1e15 ? String(Int(d)) : String(d)
            return
        }
        if let b = try? c.decode(Bool.self) { value = b ? "true" : "false"; return }
        value = ""
    }

    var int: Int? { Int(value.trimmingCharacters(in: .whitespaces)) }
    var double: Double? { Double(value.trimmingCharacters(in: .whitespaces)) }
}
