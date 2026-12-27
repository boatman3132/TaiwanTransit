import XCTest
import MapKit
@testable import TaiwanTransit

/// 地圖圖示（SwiftUI 畫面放進 UIKit 標註）一定要畫在標註正中央。
/// 在實機上，標註裡的 UIHostingController 會留著螢幕頂端（瀏海、動態島）的安全區 62pt，
/// 標註早就不在螢幕頂端了也一樣；SwiftUI 因此把圖示往下推半個高度（30pt），公車看起來就偏離路線好幾百公尺。
@MainActor
final class MapMarkerPlacementTests: XCTestCase {
    private var window: UIWindow!

    override func setUp() async throws {
        let scene = try XCTUnwrap(UIApplication.shared.connectedScenes.compactMap { $0 as? UIWindowScene }.first)
        window = UIWindow(windowScene: scene)
        window.rootViewController = UIViewController()
        window.isHidden = false
    }

    override func tearDown() async throws {
        window.isHidden = true
        window = nil
    }

    /// 標註裡的 SwiftUI 畫面帶著螢幕頂端的安全區時，圖示畫出來的部分離標註正中央多遠
    private func drawnOffset(of view: MKAnnotationView) throws -> CGPoint {
        let host = try XCTUnwrap(view.subviews.first?.next as? UIViewController)
        host.additionalSafeAreaInsets.top = 62
        view.frame.origin = CGPoint(x: 150, y: 300)
        window.rootViewController!.view.addSubview(view)
        window.layoutIfNeeded()
        RunLoop.main.run(until: Date().addingTimeInterval(0.3))

        // 上下左右多留一些，偏出標註範圍的也畫得到
        let margin: CGFloat = 80
        let size = CGSize(width: view.bounds.width + margin * 2, height: view.bounds.height + margin * 2)
        let format = UIGraphicsImageRendererFormat()
        format.scale = 1
        let image = UIGraphicsImageRenderer(size: size, format: format).image { context in
            context.cgContext.translateBy(x: margin, y: margin)
            view.layer.render(in: context.cgContext)
        }
        let cg = try XCTUnwrap(image.cgImage)
        let w = cg.width, h = cg.height
        var pixels = [UInt8](repeating: 0, count: w * h * 4)
        let bitmap = try XCTUnwrap(CGContext(data: &pixels, width: w, height: h, bitsPerComponent: 8, bytesPerRow: w * 4,
                                             space: CGColorSpaceCreateDeviceRGB(),
                                             bitmapInfo: CGImageAlphaInfo.premultipliedLast.rawValue))
        bitmap.draw(cg, in: CGRect(x: 0, y: 0, width: w, height: h))
        // 不透明的像素
        var rect = CGRect.null
        for y in 0..<h {
            for x in 0..<w where pixels[(y * w + x) * 4 + 3] > 128 {
                rect = rect.union(CGRect(x: x, y: y, width: 1, height: 1))
            }
        }
        XCTAssertFalse(rect.isNull, "圖示沒有畫出來")
        return CGPoint(x: rect.midX - size.width / 2, y: rect.midY - size.height / 2)
    }

    func testBusPinIgnoresSafeArea() throws {
        let view = BusPinAnnotationView(annotation: nil, reuseIdentifier: nil)
        // 沒有行駛方向時只有圓圈，上下左右對稱，量得出中心
        let pin = BusPinMapAnnotation(plate: "EAL-1859", coordinate: .init(latitude: 25.0936, longitude: 121.5204), bearing: nil)
        view.configure(pin, tracker: MapCameraTracker())
        let offset = try drawnOffset(of: view)
        XCTAssertEqual(offset.x, 0, accuracy: 1.5)
        XCTAssertEqual(offset.y, 0, accuracy: 1.5)
    }

    func testUserLocationIgnoresSafeArea() throws {
        let view = UserHeadingAnnotationView(annotation: nil, reuseIdentifier: nil)
        view.configure(location: LocationManager(), tracker: MapCameraTracker())
        let offset = try drawnOffset(of: view)
        XCTAssertEqual(offset.x, 0, accuracy: 1.5)
        XCTAssertEqual(offset.y, 0, accuracy: 1.5)
    }
}
