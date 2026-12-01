import Foundation
import Compression

enum GunzipError: Error, Equatable {
    case invalidHeader
    case decompressionFailed
}

/// 解壓 gzip 檔（臺北市公車開放資料提供 .gz 檔）。
enum Gunzip {
    static func isGzip(_ data: Data) -> Bool {
        data.count > 18 && data[data.startIndex] == 0x1f && data[data.startIndex + 1] == 0x8b
    }

    /// 若不是 gzip 格式則原樣回傳。
    static func decompress(_ data: Data) throws -> Data {
        guard isGzip(data) else { return data }
        let bytes = [UInt8](data)
        let n = bytes.count
        guard bytes[2] == 8 else { throw GunzipError.invalidHeader } // deflate
        let flags = bytes[3]
        var idx = 10
        if flags & 0x04 != 0 { // FEXTRA
            guard idx + 2 <= n else { throw GunzipError.invalidHeader }
            let xlen = Int(bytes[idx]) | (Int(bytes[idx + 1]) << 8)
            idx += 2 + xlen
        }
        if flags & 0x08 != 0 { // FNAME
            while idx < n && bytes[idx] != 0 { idx += 1 }
            idx += 1
        }
        if flags & 0x10 != 0 { // FCOMMENT
            while idx < n && bytes[idx] != 0 { idx += 1 }
            idx += 1
        }
        if flags & 0x02 != 0 { idx += 2 } // FHCRC
        guard idx < n - 8 else { throw GunzipError.invalidHeader }

        let isize = Int(bytes[n - 4]) | (Int(bytes[n - 3]) << 8) | (Int(bytes[n - 2]) << 16) | (Int(bytes[n - 1]) << 24)
        let source = Array(bytes[idx..<(n - 8)])
        var capacity = max(isize + 1, source.count * 4, 1024)

        for _ in 0..<8 {
            var destination = [UInt8](repeating: 0, count: capacity)
            let cap = capacity
            let written = source.withUnsafeBufferPointer { src -> Int in
                destination.withUnsafeMutableBufferPointer { dst -> Int in
                    compression_decode_buffer(dst.baseAddress!, cap, src.baseAddress!, src.count, nil, COMPRESSION_ZLIB)
                }
            }
            if written == 0 { throw GunzipError.decompressionFailed }
            if written < capacity { return Data(destination[0..<written]) }
            capacity *= 2
        }
        throw GunzipError.decompressionFailed
    }
}
