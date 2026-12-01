import Foundation

struct WeatherSnapshot: Hashable, Sendable {
    var temperature: Double
    var high: Double?
    var low: Double?
    var code: Int
    var precipitationProbability: Int?
    var isDay: Bool
    var fetchedAt: Date

    var summary: String { WeatherService.describe(code: code) }
    var symbolName: String { WeatherService.symbol(code: code, isDay: isDay) }
}

/// 天氣資料：Open-Meteo（免金鑰，CC BY 4.0）。
enum WeatherService {
    struct Response: Decodable {
        struct Current: Decodable {
            var temperature_2m: Double
            var weather_code: Int
            var is_day: Int?
        }
        struct Daily: Decodable {
            var temperature_2m_max: [Double?]?
            var temperature_2m_min: [Double?]?
            var precipitation_probability_max: [Int?]?
        }
        var current: Current
        var daily: Daily?
    }

    static func fetch(at point: GeoPoint) async throws -> WeatherSnapshot {
        var c = URLComponents(string: "https://api.open-meteo.com/v1/forecast")!
        c.queryItems = [
            URLQueryItem(name: "latitude", value: String(format: "%.3f", point.lat)),
            URLQueryItem(name: "longitude", value: String(format: "%.3f", point.lon)),
            URLQueryItem(name: "current", value: "temperature_2m,weather_code,is_day"),
            URLQueryItem(name: "daily", value: "temperature_2m_max,temperature_2m_min,precipitation_probability_max"),
            URLQueryItem(name: "timezone", value: "Asia/Taipei"),
            URLQueryItem(name: "forecast_days", value: "1"),
        ]
        let data = try await HTTPClient.get(c.url!)
        return try parse(data)
    }

    static func parse(_ data: Data) throws -> WeatherSnapshot {
        let r = try HTTPClient.decode(Response.self, from: data)
        return WeatherSnapshot(
            temperature: r.current.temperature_2m,
            high: r.daily?.temperature_2m_max?.first ?? nil,
            low: r.daily?.temperature_2m_min?.first ?? nil,
            code: r.current.weather_code,
            precipitationProbability: r.daily?.precipitation_probability_max?.first ?? nil,
            isDay: (r.current.is_day ?? 1) == 1,
            fetchedAt: Date()
        )
    }

    /// WMO 天氣代碼 → 中文
    static func describe(code: Int) -> String {
        switch code {
        case 0: return "晴天"
        case 1: return "晴時多雲"
        case 2: return "多雲"
        case 3: return "陰天"
        case 45, 48: return "有霧"
        case 51, 53, 55, 56, 57: return "毛毛雨"
        case 61, 63, 66: return "下雨"
        case 65, 67: return "大雨"
        case 71, 73, 75, 77: return "下雪"
        case 80, 81: return "陣雨"
        case 82: return "豪雨"
        case 85, 86: return "陣雪"
        case 95: return "雷雨"
        case 96, 99: return "雷雨冰雹"
        default: return "—"
        }
    }

    static func symbol(code: Int, isDay: Bool) -> String {
        switch code {
        case 0: return isDay ? "sun.max.fill" : "moon.stars.fill"
        case 1, 2: return isDay ? "cloud.sun.fill" : "cloud.moon.fill"
        case 3: return "cloud.fill"
        case 45, 48: return "cloud.fog.fill"
        case 51, 53, 55, 56, 57: return "cloud.drizzle.fill"
        case 61, 63, 66: return "cloud.rain.fill"
        case 65, 67, 82: return "cloud.heavyrain.fill"
        case 71, 73, 75, 77, 85, 86: return "cloud.snow.fill"
        case 80, 81: return isDay ? "cloud.sun.rain.fill" : "cloud.moon.rain.fill"
        case 95, 96, 99: return "cloud.bolt.rain.fill"
        default: return "cloud.fill"
        }
    }
}
