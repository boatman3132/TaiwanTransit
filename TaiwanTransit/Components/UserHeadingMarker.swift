import SwiftUI
import MapKit

/// 地圖旋轉角度。公車圖示與「目前位置」的朝向扇形讀取；只在角度改變時更新，拖動、縮放地圖時不會重畫。
@MainActor
@Observable
final class MapCameraTracker {
    private(set) var heading: Double = 0

    func update(heading newValue: Double) {
        if abs(newValue - heading) > 0.5 { heading = newValue }
    }
}

/// 地圖上的「目前位置」：藍色圓點＋手機朝向的扇形（像手電筒光束），讓使用者知道自己面向哪個方向。
/// 放在 `UserAnnotation { ... }` 裡（SwiftUI `Map`），或由 `UserHeadingAnnotationView` 放進 `MKMapView`。
/// 出現時才開始讀指南針，消失時停止。
struct UserHeadingAnnotation: View {
    let location: LocationManager
    /// 地圖旋轉角度；地圖不能旋轉時可為 nil
    var tracker: MapCameraTracker?

    var body: some View {
        UserHeadingMarker(screenHeading: location.heading.map { $0 - (tracker?.heading ?? 0) })
            .onAppear { location.beginHeadingUpdates() }
            .onDisappear { location.endHeadingUpdates() }
            .accessibilityElement()
            .accessibilityLabel(accessibilityText)
    }

    private var accessibilityText: String {
        guard let h = location.heading else { return "目前位置" }
        let names = ["北", "東北", "東", "東南", "南", "西南", "西", "西北"]
        let index = Int(((h.truncatingRemainder(dividingBy: 360) + 360 + 22.5) / 45)) % 8
        return "目前位置，面向\(names[index])方"
    }
}

/// 「目前位置」圖示本身（不讀定位資料，方便預覽）。
struct UserHeadingMarker: View {
    /// 扇形在畫面上的角度（度；畫面正上方為 0、順時針）；nil 時只畫圓點
    let screenHeading: Double?

    static let dotColor = Color(red: 0, green: 122 / 255, blue: 1)
    static let dotDiameter: CGFloat = 16
    static let beamRadius: CGFloat = 50
    /// 扇形張開的角度
    static let beamSpread: Double = 70
    static var size: CGFloat { beamRadius * 2 }

    /// 不跨 0°／360° 繞一大圈：記住累積角度，每次只轉最短的那一邊
    @State private var angle: Double?

    var body: some View {
        ZStack {
            if let angle {
                HeadingBeam(spread: Self.beamSpread)
                    .fill(RadialGradient(colors: [Self.dotColor.opacity(0.6), Self.dotColor.opacity(0)],
                                         center: .center, startRadius: Self.dotDiameter / 2, endRadius: Self.beamRadius))
                    .frame(width: Self.size, height: Self.size)
                    .rotationEffect(.degrees(angle))
                    .animation(.linear(duration: 0.15), value: angle)
            }
            Circle()
                .fill(Self.dotColor)
                .frame(width: Self.dotDiameter, height: Self.dotDiameter)
                .overlay(Circle().strokeBorder(.white, lineWidth: 3).padding(-3))
                .shadow(color: .black.opacity(0.3), radius: 2, y: 1)
        }
        .frame(width: Self.size, height: Self.size)
        .allowsHitTesting(false)
        .onAppear { angle = screenHeading }
        .onChange(of: screenHeading) { _, new in
            guard let new else { angle = nil; return }
            if let old = angle {
                angle = old + LocationManager.angleDelta(from: old, to: new)
            } else {
                angle = new
            }
        }
    }
}

/// 以中心為頂點、朝正上方張開的扇形
private struct HeadingBeam: Shape {
    let spread: Double

    func path(in rect: CGRect) -> Path {
        let center = CGPoint(x: rect.midX, y: rect.midY)
        var p = Path()
        p.move(to: center)
        // SwiftUI 的角度以正右方為 0、順時針；正上方是 -90°
        p.addArc(center: center, radius: min(rect.width, rect.height) / 2,
                 startAngle: .degrees(-90 - spread / 2), endAngle: .degrees(-90 + spread / 2), clockwise: false)
        p.closeSubpath()
        return p
    }
}

/// `MKMapView`（YouBike 地圖）用的「目前位置」：把同一個 SwiftUI 圖示放進 UIKit 標註。
final class UserHeadingAnnotationView: MKAnnotationView {
    static let reuseID = "userHeading"
    private var host: UIHostingController<UserHeadingAnnotation>?

    func configure(location: LocationManager, tracker: MapCameraTracker) {
        canShowCallout = false
        displayPriority = .required
        zPriority = .max
        let size = UserHeadingMarker.size
        frame = CGRect(x: 0, y: 0, width: size, height: size)
        let root = UserHeadingAnnotation(location: location, tracker: tracker)
        if let host {
            host.rootView = root
            return
        }
        let h = UIHostingController(rootView: root)
        h.view.backgroundColor = .clear
        h.view.isUserInteractionEnabled = false
        h.view.frame = bounds
        h.view.autoresizingMask = [.flexibleWidth, .flexibleHeight]
        addSubview(h.view)
        host = h
    }
}

#Preview {
    HStack(spacing: 20) {
        UserHeadingMarker(screenHeading: nil)
        UserHeadingMarker(screenHeading: 45)
    }
    .padding()
    .background(Color(white: 0.92))
}
