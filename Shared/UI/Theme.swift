import SwiftUI

/// App 主題（漸層頂部配色）。
struct AppTheme: Identifiable, Hashable {
    let id: String
    let name: String
    let top: Color
    let bottom: Color
    /// 主要強調色（按鈕、選取中的分頁、路線線條）
    let accent: Color
    /// 漸層上的強調文字（例如選取中的方向）
    let highlight: Color

    var gradient: LinearGradient {
        LinearGradient(colors: [top, bottom], startPoint: .top, endPoint: .bottom)
    }

    var horizontalGradient: LinearGradient {
        LinearGradient(colors: [top, bottom], startPoint: .leading, endPoint: .trailing)
    }

    static let all: [AppTheme] = [
        AppTheme(id: "lake", name: "湖水綠", top: Color(hex: "#5DBA9C"), bottom: Color(hex: "#2F6A82"), accent: Color(hex: "#3D9A82"), highlight: Color(hex: "#FFE27A")),
        AppTheme(id: "ocean", name: "海洋藍", top: Color(hex: "#5AA9E6"), bottom: Color(hex: "#2B4E8C"), accent: Color(hex: "#3778C2"), highlight: Color(hex: "#FFE27A")),
        AppTheme(id: "dusk", name: "暮光紫", top: Color(hex: "#9B86D6"), bottom: Color(hex: "#46387A"), accent: Color(hex: "#7460B8"), highlight: Color(hex: "#FFD6F2")),
        AppTheme(id: "sunset", name: "夕陽橘", top: Color(hex: "#F4A261"), bottom: Color(hex: "#C2514A"), accent: Color(hex: "#D8693F"), highlight: Color(hex: "#FFF3B0")),
        AppTheme(id: "forest", name: "森林綠", top: Color(hex: "#86BE6A"), bottom: Color(hex: "#2E6640"), accent: Color(hex: "#4C9554"), highlight: Color(hex: "#F5F7A8")),
        AppTheme(id: "sakura", name: "櫻花粉", top: Color(hex: "#F2A7BC"), bottom: Color(hex: "#B8597B"), accent: Color(hex: "#C9638A"), highlight: Color(hex: "#FFF0B3")),
        AppTheme(id: "night", name: "夜幕黑", top: Color(hex: "#59606B"), bottom: Color(hex: "#1F2329"), accent: Color(hex: "#5E8FB8"), highlight: Color(hex: "#FFE27A")),
    ]

    static func with(id: String) -> AppTheme {
        all.first { $0.id == id } ?? all[0]
    }
}

private struct ThemeKey: EnvironmentKey {
    static let defaultValue = AppTheme.all[0]
}

extension EnvironmentValues {
    var theme: AppTheme {
        get { self[ThemeKey.self] }
        set { self[ThemeKey.self] = newValue }
    }
}

extension Color {
    init(hex: String) {
        var s = hex.trimmingCharacters(in: .whitespacesAndNewlines)
        if s.hasPrefix("#") { s.removeFirst() }
        var value: UInt64 = 0
        Scanner(string: s).scanHexInt64(&value)
        let r, g, b: Double
        if s.count == 6 {
            r = Double((value >> 16) & 0xFF) / 255
            g = Double((value >> 8) & 0xFF) / 255
            b = Double(value & 0xFF) / 255
        } else {
            r = 0.5; g = 0.5; b = 0.5
        }
        self.init(red: r, green: g, blue: b)
    }

    /// 用於捷運線色（OSM 可能給 "orange" 這類名稱）。
    init(lineColor: String) {
        if lineColor.hasPrefix("#") {
            self.init(hex: lineColor)
        } else {
            switch lineColor.lowercased() {
            case "orange": self.init(hex: "#F8B61C")
            case "red": self.init(hex: "#E3002C")
            case "blue": self.init(hex: "#0070BD")
            case "green": self.init(hex: "#008659")
            default: self.init(hex: "#888888")
            }
        }
    }

    static let etaRed = Color(hex: "#E0464E")
    /// 臺鐵誤點 3–5 分：淺色模式用深一點的黃，白底上才看得清楚
    static let delayYellow = Color(UIColor { $0.userInterfaceStyle == .dark
        ? UIColor(red: 1.0, green: 0.84, blue: 0.04, alpha: 1)
        : UIColor(red: 0.80, green: 0.62, blue: 0.0, alpha: 1) })
    /// 臺鐵誤點 6–9 分
    static let delayOrange = Color(hex: "#F08A24")
    static let plateBlue = Color(hex: "#3B7DC4")
}
