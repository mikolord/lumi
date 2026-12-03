import Foundation

// Foreground API requests never follow a redirect with session credentials.
final class LumiAPI: NSObject, URLSessionTaskDelegate, @unchecked Sendable {
    static let shared = LumiAPI()
    private let configuration: URLSessionConfiguration
    init(configuration: URLSessionConfiguration = .ephemeral) { self.configuration = configuration; super.init() }
    private lazy var session: URLSession = {
        let config = configuration
        config.timeoutIntervalForRequest = 30
        config.httpShouldSetCookies = false
        return URLSession(configuration: config, delegate: self, delegateQueue: nil)
    }()
    func urlSession(_ session: URLSession, task: URLSessionTask, willPerformHTTPRedirection response: HTTPURLResponse, newRequest request: URLRequest, completionHandler: @escaping (URLRequest?) -> Void) { completionHandler(nil) }
    func json(account: Account, path: String) async throws -> ([String: Any], String) {
        guard let address = try? ServerAddress(account.origin), let url = URL(string: path, relativeTo: address.url), address.contains(url) else { throw LumiError.message("Некорректный адрес сервера.") }
        var request = URLRequest(url: url)
        request.setValue(account.cookie, forHTTPHeaderField: "Cookie")
        request.setValue(account.origin, forHTTPHeaderField: "X-Photo-App-Origin")
        let (data, response) = try await session.data(for: request)
        guard let response = response as? HTTPURLResponse, (200...299).contains(response.statusCode), let json = try JSONSerialization.jsonObject(with: data) as? [String: Any] else { throw LumiError.message("Сервер недоступен или сессия истекла. Открой фототеку и войди снова.") }
        let cookies = HTTPCookie.cookies(withResponseHeaderFields: response.allHeaderFields.reduce(into: [String: String]()) { if let k = $1.key as? String, let v = $1.value as? String { $0[k] = v } }, for: url)
        var values = account.cookie.split(separator: ";").reduce(into: [String: String]()) { result, part in
            let pieces = part.trimmingCharacters(in: .whitespaces).split(separator: "=", maxSplits: 1)
            if pieces.count == 2 { result[String(pieces[0])] = String(pieces[1]) }
        }
        for cookie in cookies where ["photo_account", "photo_csrf"].contains(cookie.name) { values[cookie.name] = cookie.value }
        return (json, values.sorted(by: { $0.key < $1.key }).map { "\($0.key)=\($0.value)" }.joined(separator: "; "))
    }
    func authenticated(_ account: Account) async throws -> (Account, String) {
        let (status, cookie) = try await json(account: account, path: "/api/account/status")
        guard status["authenticated"] as? Bool == true, status["id"] as? String == account.owner, let csrf = status["csrf"] as? String, !csrf.isEmpty else { throw LumiError.message("Войди в нужный аккаунт Lumi заново. Автозагрузка приостановлена.") }
        var fresh = account; fresh.cookie = cookie
        return (fresh, csrf)
    }
}
