import XCTest
@testable import LumiCore

final class ThumbnailStoreTests: XCTestCase {
    private let a = String(repeating: "a", count: 64), b = String(repeating: "b", count: 64)
    private func temporary() throws -> URL {
        let root = FileManager.default.temporaryDirectory.appendingPathComponent(UUID().uuidString)
        try FileManager.default.createDirectory(at: root, withIntermediateDirectories: true)
        addTeardownBlock { try? FileManager.default.removeItem(at: root) }
        return root
    }
    func testSurvivesRestartButCannotCrossAccountsOrRevisions() throws {
        let root = try temporary(), asset = ThumbnailAsset(index: 1, identity: "file-one", revision: "1")
        let bytes = Data([0xff, 0xd8, 1, 2, 3])
        let first = try ThumbnailStore(root: root)
        try first.authorize(scope: a, assets: [asset]); try first.put(bytes, scope: a, key: asset.key)
        XCTAssertEqual(first.data(scope: a, key: asset.key), bytes)
        XCTAssertNil(first.data(scope: b, key: asset.key))
        // Recover even an image whose batched index write was interrupted.
        let restarted = try ThumbnailStore(root: root)
        try restarted.authorize(scope: a, assets: [asset])
        XCTAssertTrue(restarted.contains(asset.key)); XCTAssertEqual(restarted.storedCount, 1)
        try restarted.authorize(scope: b, assets: [asset])
        XCTAssertNil(restarted.data(scope: b, key: asset.key))
        let edited = ThumbnailAsset(index: 1, identity: "file-one", revision: "2")
        try restarted.authorize(scope: a, assets: [edited])
        XCTAssertNil(restarted.data(scope: a, key: asset.key)); XCTAssertEqual(restarted.storedCount, 0)
        try restarted.put(bytes, scope: a, key: edited.key)
        try restarted.authorize(scope: a, assets: [])
        XCTAssertNil(restarted.data(scope: a, key: edited.key), "A removed or hidden item must leave the readable cache")
    }
    func testStorageBoundAndInvalidResponses() throws {
        let store = try ThumbnailStore(root: temporary(), limit: 8)
        let one = ThumbnailAsset(index: 1, identity: "one", revision: ""), two = ThumbnailAsset(index: 2, identity: "two", revision: "")
        try store.authorize(scope: a, assets: [one, two])
        XCTAssertThrowsError(try store.put(Data("unauthorized".utf8), scope: a, key: one.key))
        try store.put(Data([0xff, 0xd8, 1, 2, 3]), scope: a, key: one.key)
        try store.put(Data([0xff, 0xd8, 4, 5, 6]), scope: a, key: two.key)
        XCTAssertEqual(store.storedCount, 1); XCTAssertTrue(store.contains(two.key))
        XCTAssertThrowsError(try store.authorize(scope: "../other", assets: []))
        try store.clear(); XCTAssertEqual(store.storedCount, 0)
    }
}
