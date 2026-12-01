import Foundation

enum Fmt {
    static let taipeiTimeZone = TimeZone(identifier: "Asia/Taipei") ?? .current

    static func distance(_ meters: Double) -> String {
        if meters < 1000 { return "\(Int(meters.rounded()))m" }
        return String(format: "%.1fkm", meters / 1000)
    }

    /// "0440" → "04:40"
    static func hhmm(_ raw: String?) -> String? {
        guard let raw = raw?.trimmingCharacters(in: .whitespaces), !raw.isEmpty else { return nil }
        if raw.count == 4, Int(raw) != nil {
            return "\(raw.prefix(2)):\(raw.suffix(2))"
        }
        return raw
    }

    /// "0715" → "7-15 分"
    static func headway(_ raw: String?) -> String? {
        guard let raw = raw?.trimmingCharacters(in: .whitespaces), !raw.isEmpty else { return nil }
        guard raw.count == 4, let a = Int(raw.prefix(2)), let b = Int(raw.suffix(2)) else { return raw }
        if a == 0 && b == 0 { return nil }
        return a == b ? "\(a) 分" : "\(a)-\(b) 分"
    }

    private static let timeFormatter: DateFormatter = {
        let f = DateFormatter()
        f.locale = Locale(identifier: "zh_TW")
        f.timeZone = taipeiTimeZone
        f.dateFormat = "HH:mm"
        return f
    }()

    private static let dateFormatter: DateFormatter = {
        let f = DateFormatter()
        f.locale = Locale(identifier: "en_US_POSIX")
        f.timeZone = taipeiTimeZone
        f.dateFormat = "yyyy-MM-dd"
        return f
    }()

    private static let displayDateFormatter: DateFormatter = {
        let f = DateFormatter()
        f.locale = Locale(identifier: "zh_TW")
        f.timeZone = taipeiTimeZone
        f.dateFormat = "yyyy/MM/dd EEE"
        return f
    }()

    static func time(_ date: Date) -> String { timeFormatter.string(from: date) }
    static func apiDate(_ date: Date) -> String { dateFormatter.string(from: date) }
    static func displayDate(_ date: Date) -> String { displayDateFormatter.string(from: date) }

    static func parseISO(_ string: String?) -> Date? {
        guard let string, !string.isEmpty else { return nil }
        let f = ISO8601DateFormatter()
        f.formatOptions = [.withInternetDateTime]
        if let d = f.date(from: string) { return d }
        f.formatOptions = [.withInternetDateTime, .withFractionalSeconds]
        return f.date(from: string)
    }

    /// "08:05" → 從午夜起算的分鐘數
    static func minutes(ofDay hhmm: String) -> Int? {
        let parts = hhmm.split(separator: ":")
        guard parts.count >= 2, let h = Int(parts[0]), let m = Int(parts[1]) else { return nil }
        return h * 60 + m
    }

    static func duration(minutes: Int) -> String {
        let h = minutes / 60, m = minutes % 60
        if h == 0 { return "\(m) 分" }
        return m == 0 ? "\(h) 小時" : "\(h) 小時 \(m) 分"
    }
}

extension String {
    var trimmed: String { trimmingCharacters(in: .whitespacesAndNewlines) }
    /// 空字串（含只有空白）時為 nil
    var nonEmpty: String? { trimmed.isEmpty ? nil : self }
}
