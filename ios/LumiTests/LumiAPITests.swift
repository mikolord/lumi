import XCTest
@testable import LumiCore

private final class StubProtocol: URLProtocol {
    static var respond: ((URLRequest) throws -> (Int, [String: String], String))?
    override class func canInit(with request: URLRequest) -> Bool { true }
    override class func canonicalRequest(for request: URLRequest) -> URLRequest { request }
    override func startLoading() {
        do {
            let (code, headers, body) = try Self.respond!(request)
            let response = HTTPURLResponse(url: request.url!, statusCode: code, httpVersion: "HTTP/1.1", headerFields: headers)!
            client?.urlProtocol(self, didReceive: response, cacheStoragePolicy: .notAllowed)
            client?.urlProtocol(self, didLoad: Data(body.utf8))
            client?.urlProtocolDidFinishLoading(self)
        } catch { client?.urlProtocol(self, didFailWithError: error) }
    }
    override func stopLoading() {}
}
final class LumiAPITests: XCTestCase {
    private var account: Account { Account(origin: "https://photos.example", owner: "alice", name: "Alice", cookie: "photo_account=test-session") }
    private func api() -> LumiAPI {
        let config = URLSessionConfiguration.ephemeral
        config.protocolClasses = [StubProtocol.self]
        return LumiAPI(configuration: config)
    }
    func testStatusUsesSessionAndRefreshesCSRFCookie() async throws {
        StubProtocol.respond = { request in
            XCTAssertEqual(request.url?.path, "/api/account/status")
            XCTAssertEqual(request.value(forHTTPHeaderField: "Cookie"), "photo_account=test-session")
            XCTAssertEqual(request.value(forHTTPHeaderField: "X-Photo-App-Origin"), "https://photos.example")
            return (200, ["Set-Cookie": "photo_csrf=fresh-token; Path=/; HttpOnly; Secure"], "{\"authenticated\":true,\"id\":\"alice\",\"csrf\":\"fresh-token\"}")
        }
        let (fresh, csrf) = try await api().authenticated(account)
        XCTAssertEqual(csrf, "fresh-token")
        XCTAssertTrue(fresh.cookie.contains("photo_csrf=fresh-token"))
        XCTAssertTrue(fresh.cookie.contains("photo_account=test-session"))
        XCTAssertEqual(fresh.key, account.key)
    }
    func testDifferentAccountOrExpiredSessionCannotUpload() async {
        for response in ["{\"authenticated\":true,\"id\":\"bob\",\"csrf\":\"x\"}", "{\"authenticated\":false,\"csrf\":\"x\"}", "{\"authenticated\":true,\"id\":\"alice\"}"] {
            StubProtocol.respond = { _ in (200, [:], response) }
            do { _ = try await api().authenticated(account); XCTFail("Must reject an unbound session") } catch {}
        }
    }
    func testRejectsForeignOriginBeforeSendingCredentials() async {
        var invoked = false
        StubProtocol.respond = { _ in invoked = true; return (200, [:], "{}") }
        do { _ = try await api().json(account: account, path: "https://foreign.example/api/account/status"); XCTFail("Cross-origin request must fail") } catch {}
        XCTAssertFalse(invoked)
    }
    func testServerErrorDoesNotBecomeAReceipt() async {
        StubProtocol.respond = { _ in (401, [:], "{\"error\":\"expired\"}") }
        do { _ = try await api().json(account: account, path: "/api/assets/upload-status?key=id"); XCTFail("401 must fail") } catch {}
    }
}
