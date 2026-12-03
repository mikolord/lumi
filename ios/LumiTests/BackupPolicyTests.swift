import XCTest
@testable import LumiCore

final class BackupPolicyTests: XCTestCase {
    func testAddressRejectsCredentialsRemoteHTTPAndPaths() throws {
        for address in ["http://example.com", "https://a:b@example.com", "https://example.com/api", "https://example.com?token=x", "file:///tmp/x", "https://example.com#x", "http://192.168.999.2", "https://", "https://example.com:0", "https://example.com:65536"] {
            XCTAssertThrowsError(try ServerAddress(address), address)
        }
        XCTAssertEqual(try ServerAddress(" https://EXAMPLE.com:443/ ").url.absoluteString, "https://example.com:443")
        XCTAssertNoThrow(try ServerAddress("http://192.168.1.3:8098"))
        XCTAssertFalse(try ServerAddress("https://example.com").contains(URL(string: "https://evil.example.com")!))
        XCTAssertFalse(try ServerAddress("https://example.com").contains(URL(string: "http://example.com")!))
    }
    func testMonthlyUsesCalendarAndDisabledNeverRuns() {
        var calendar = Calendar(identifier: .gregorian); calendar.timeZone = TimeZone(secondsFromGMT: 0)!
        let january = calendar.date(from: DateComponents(year: 2028, month: 1, day: 31))!
        let february = BackupInterval.monthly.next(after: january, calendar: calendar)
        XCTAssertEqual(calendar.component(.day, from: february), 29)
        var settings = BackupSettings()
        XCTAssertFalse(settings.isDue(at: .distantFuture))
        settings.enabled = true; settings.lastScan = nil
        XCTAssertTrue(settings.isDue())
        settings.interval = .weekly; settings.lastScan = january
        XCTAssertFalse(settings.isDue(at: january.addingTimeInterval(6 * 86400)))
        XCTAssertTrue(settings.isDue(at: january.addingTimeInterval(8 * 86400)))
    }
    func testReceiptIDStableAndAccountScoped() {
        func id(_ owner: String, _ date: Date = Date(timeIntervalSince1970: 42), _ resource: Int = 0) -> String {
            UploadJob.identifier(account: owner, asset: "asset", modified: date, resource: resource, filename: "IMG.HEIC")
        }
        XCTAssertEqual(id("one"), id("one"))
        XCTAssertNotEqual(id("one"), id("two"))
        XCTAssertNotEqual(id("one"), id("one", Date(timeIntervalSince1970: 43)))
        XCTAssertNotEqual(id("one"), id("one", Date(timeIntervalSince1970: 42), 1))
        XCTAssertEqual(id("one").count, 64)
    }
}
