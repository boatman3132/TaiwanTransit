import Foundation
import XCTest

final class FixtureBundleToken {}

enum Fixture {
    static func data(_ name: String, file: StaticString = #filePath, line: UInt = #line) throws -> Data {
        let bundle = Bundle(for: FixtureBundleToken.self)
        let parts = name.split(separator: ".", maxSplits: 1).map(String.init)
        let url = bundle.url(forResource: parts[0], withExtension: parts.count > 1 ? parts[1] : nil)
        return try Data(contentsOf: XCTUnwrap(url, "找不到測試資料 \(name)", file: file, line: line))
    }
}
