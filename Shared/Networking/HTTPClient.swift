import Foundation

enum TransitError: LocalizedError, Equatable {
    case needsCredentials
    case unauthorized
    case rateLimited
    case http(Int)
    case badResponse
    case decoding(String)
    case offline
    case notFound
    /// 資料來源回報的錯誤（訊息直接顯示給使用者）
    case service(String)

    var errorDescription: String? {
        switch self {
        case .needsCredentials:
            return "此功能需要 TDX 金鑰。請到「設定 › TDX 金鑰」填入 Client ID 與 Client Secret。"
        case .unauthorized:
            return "TDX 金鑰無效或已過期，請到設定確認。"
        case .rateLimited:
            return "查詢太頻繁，TDX 免費額度暫時用完（已自動重試），請稍候幾秒再試。"
        case .http(let code):
            return "伺服器回應錯誤（\(code)），請稍後再試。"
        case .badResponse:
            return "伺服器回應格式不正確。"
        case .decoding(let message):
            return "資料解析失敗：\(message)"
        case .offline:
            return "無法連線，請檢查網路連線。"
        case .notFound:
            return "查無資料。"
        case .service(let message):
            return message
        }
    }
}

enum HTTPClient {
    static let session: URLSession = {
        let config = URLSessionConfiguration.default
        config.timeoutIntervalForRequest = 25
        config.timeoutIntervalForResource = 60
        config.requestCachePolicy = .reloadIgnoringLocalCacheData
        config.httpAdditionalHeaders = ["User-Agent": "TaiwanTransit-iOS/1.0"]
        return URLSession(configuration: config)
    }()

    static func data(for request: URLRequest) async throws -> Data {
        let (data, http) = try await response(for: request)
        try validate(http)
        return data
    }

    /// 依 HTTP 狀態碼轉成 TransitError（2xx 不丟錯）。
    static func validate(_ http: HTTPURLResponse) throws {
        switch http.statusCode {
        case 200..<300: return
        case 401, 403: throw TransitError.unauthorized
        case 404: throw TransitError.notFound
        case 429: throw TransitError.rateLimited
        default: throw TransitError.http(http.statusCode)
        }
    }

    /// 送出請求，回傳資料與回應標頭（不檢查狀態碼，呼叫端可讀 Retry-After 等標頭）。
    static func response(for request: URLRequest, session: URLSession = HTTPClient.session) async throws -> (Data, HTTPURLResponse) {
        do {
            let (data, response) = try await session.data(for: request)
            guard let http = response as? HTTPURLResponse else { throw TransitError.badResponse }
            return (data, http)
        } catch let error as TransitError {
            throw error
        } catch let error as URLError {
            switch error.code {
            case .notConnectedToInternet, .networkConnectionLost, .timedOut,
                 .cannotFindHost, .cannotConnectToHost, .dnsLookupFailed, .dataNotAllowed:
                throw TransitError.offline
            case .cancelled:
                throw CancellationError()
            default:
                throw error
            }
        }
    }

    static func get(_ url: URL, headers: [String: String] = [:]) async throws -> Data {
        var request = URLRequest(url: url)
        for (k, v) in headers { request.setValue(v, forHTTPHeaderField: k) }
        return try await data(for: request)
    }

    static func decode<T: Decodable>(_ type: T.Type, from data: Data) throws -> T {
        do {
            return try JSONDecoder().decode(T.self, from: data)
        } catch let DecodingError.keyNotFound(key, ctx) {
            throw TransitError.decoding("缺少欄位 \(key.stringValue) @ \(ctx.codingPath.map(\.stringValue).joined(separator: "."))")
        } catch let DecodingError.typeMismatch(_, ctx) {
            throw TransitError.decoding("型別不符 @ \(ctx.codingPath.map(\.stringValue).joined(separator: "."))")
        } catch let DecodingError.valueNotFound(_, ctx) {
            throw TransitError.decoding("缺少值 @ \(ctx.codingPath.map(\.stringValue).joined(separator: "."))")
        } catch {
            throw TransitError.decoding(error.localizedDescription)
        }
    }
}
