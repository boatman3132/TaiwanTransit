import SwiftUI
import MapKit

/// 各地圖共用的按鈕位置：「回到目前位置」在右下角（單手拇指按得到），指北針留在右上角搜尋列下方。
enum MapControlStyle {
    static let buttonSize: CGFloat = 46
    static let sideMargin: CGFloat = 14
    /// 定位鈕離下方分頁列（或浮動卡片）的距離
    static let bottomMargin: CGFloat = 14
    /// 指北針離地圖頂端的距離：在浮動搜尋列下方
    static let compassTop: CGFloat = 118
}

/// `MKMapView` 地圖（YouBike、捷運、大眾運輸）的定位鈕與指北針
@MainActor
final class MapCornerControls {
    private let tracking: MKUserTrackingButton
    private let bottom: NSLayoutConstraint
    private weak var container: UIView?

    /// 固定要讓開的高度：地圖延伸到分頁列後面時，安全區域只算到 Home 指示條，要另外加上分頁列
    private let baseMargin: CGFloat

    init(map: MKMapView, in container: UIView, tint: UIColor, extendsUnderTabBar: Bool) {
        baseMargin = MapControlStyle.bottomMargin + (extendsUnderTabBar ? AppTabBar.barHeight : 0)
        self.container = container
        // 定位按鈕（圓形底）
        let background = UIVisualEffectView(effect: UIBlurEffect(style: .systemThickMaterial))
        background.translatesAutoresizingMaskIntoConstraints = false
        background.layer.cornerRadius = MapControlStyle.buttonSize / 2
        background.clipsToBounds = true
        tracking = MKUserTrackingButton(mapView: map)
        tracking.translatesAutoresizingMaskIntoConstraints = false
        tracking.tintColor = tint
        tracking.accessibilityIdentifier = "map.userLocation"
        background.contentView.addSubview(tracking)
        // 指北針（地圖轉動時才出現）
        let compass = MKCompassButton(mapView: map)
        compass.translatesAutoresizingMaskIntoConstraints = false
        compass.compassVisibility = .adaptive
        container.addSubview(background)
        container.addSubview(compass)

        bottom = background.bottomAnchor.constraint(equalTo: container.safeAreaLayoutGuide.bottomAnchor,
                                                    constant: -baseMargin)
        NSLayoutConstraint.activate([
            bottom,
            background.trailingAnchor.constraint(equalTo: container.trailingAnchor, constant: -MapControlStyle.sideMargin),
            background.widthAnchor.constraint(equalToConstant: MapControlStyle.buttonSize),
            background.heightAnchor.constraint(equalToConstant: MapControlStyle.buttonSize),
            tracking.centerXAnchor.constraint(equalTo: background.contentView.centerXAnchor),
            tracking.centerYAnchor.constraint(equalTo: background.contentView.centerYAnchor),
            compass.topAnchor.constraint(equalTo: container.topAnchor, constant: MapControlStyle.compassTop),
            compass.centerXAnchor.constraint(equalTo: background.centerXAnchor),
        ])
    }

    var tint: UIColor? {
        get { tracking.tintColor }
        set { tracking.tintColor = newValue }
    }

    /// 下方有浮動卡片時，定位鈕往上移到卡片上方（`height`：卡片佔掉的高度，沒有卡片時是 0）
    func setBottomObstruction(_ height: CGFloat) {
        let constant = -(baseMargin + height)
        guard abs(bottom.constant - constant) > 0.5 else { return }
        bottom.constant = constant
        UIView.animate(withDuration: 0.25) { [weak container] in container?.layoutIfNeeded() }
    }
}

/// SwiftUI `Map`（附近站牌、臺鐵選站）的定位鈕：放在 `Map` 外面，用 `scope` 對應到那張地圖
struct MapLocationButton: View {
    let scope: Namespace.ID
    @Environment(\.theme) private var theme

    var body: some View {
        MapUserLocationButton(scope: scope)
            .labelStyle(.iconOnly)
            .buttonBorderShape(.circle)
            .tint(theme.accent)
            .frame(width: MapControlStyle.buttonSize, height: MapControlStyle.buttonSize)
            .background(Circle().fill(.regularMaterial))
            .clipShape(Circle())
            .shadow(color: .black.opacity(0.12), radius: 4, y: 1)
            .accessibilityIdentifier("map.userLocation")
    }
}

extension View {
    /// 量出浮動卡片的高度（含上下留白），讓定位鈕移到卡片上方
    func reportsHeight(to height: Binding<CGFloat>) -> some View {
        background(GeometryReader { geo in
            Color.clear
                .onAppear { height.wrappedValue = geo.size.height }
                .onChange(of: geo.size.height) { _, h in height.wrappedValue = h }
        })
        .onDisappear { height.wrappedValue = 0 }
    }
}
