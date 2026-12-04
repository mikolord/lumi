import Foundation

struct ThumbnailAsset: Codable, Equatable {
    let index: Int
    let identity: String
    let revision: String
    var key: String { Account.digest("\(index)|\(identity)|\(revision)") }
    var path: String { "/media/\(index)/thumbnail" + (revision.isEmpty ? "" : "?v=" + revision.addingPercentEncoding(withAllowedCharacters: .alphanumerics)!) }
}

/// Private app storage: account-separated, revision-aware, and excluded from iCloud backup.
final class ThumbnailStore {
    struct Record: Codable { var size: Int; var stored: Date }
    private let root: URL
    private let limit: Int
    private(set) var scope = ""
    private(set) var assets: [String: ThumbnailAsset] = [:]
    private var records: [String: Record] = [:]
    private var available = Set<String>()
    private var dirty = 0
    private var directory: URL { root.appendingPathComponent(scope, isDirectory: true) }
    init(root: URL, limit: Int = 300 * 1024 * 1024) throws {
        self.root = root; self.limit = limit
        try FileManager.default.createDirectory(at: root, withIntermediateDirectories: true)
        var location = root, values = URLResourceValues(); values.isExcludedFromBackup = true
        try location.setResourceValues(values)
    }
    func authorize(scope: String, assets: [ThumbnailAsset]) throws {
        guard scope.count == 64, scope.allSatisfy({ $0.isHexDigit }) else { throw LumiError.message("Некорректный аккаунт кэша.") }
        self.scope = scope
        self.assets = Dictionary(assets.map { ($0.key, $0) }, uniquingKeysWith: { first, _ in first })
        try FileManager.default.createDirectory(at: directory, withIntermediateDirectories: true)
        records = (try? JSONDecoder().decode([String: Record].self, from: Data(contentsOf: directory.appendingPathComponent("index.json")))) ?? [:]
        for key in Array(records.keys) where self.assets[key] == nil {
            try? FileManager.default.removeItem(at: directory.appendingPathComponent(key + ".jpg")); records.removeValue(forKey: key)
        }
        available = []
        for key in self.assets.keys {
            let file = directory.appendingPathComponent(key + ".jpg")
            if FileManager.default.fileExists(atPath: file.path) {
                available.insert(key)
                if records[key] == nil, let size = try? file.resourceValues(forKeys: [.fileSizeKey]).fileSize { records[key] = Record(size: size, stored: Date()) }
            } else { records.removeValue(forKey: key) }
        }
        try persist()
    }
    func data(scope: String, key: String) -> Data? {
        guard scope == self.scope, assets[key] != nil else { return nil }
        return try? Data(contentsOf: directory.appendingPathComponent(key + ".jpg"))
    }
    func contains(_ key: String) -> Bool { assets[key] != nil && available.contains(key) }
    func put(_ data: Data, scope: String, key: String) throws {
        guard scope == self.scope, assets[key] != nil else { return }
        guard data.count <= 1024 * 1024, data.starts(with: [0xff, 0xd8]) else { throw LumiError.message("Сервер не вернул миниатюру JPEG.") }
        #if os(iOS)
        try data.write(to: directory.appendingPathComponent(key + ".jpg"), options: [.atomic, .completeFileProtectionUntilFirstUserAuthentication])
        #else
        try data.write(to: directory.appendingPathComponent(key + ".jpg"), options: .atomic)
        #endif
        records[key] = Record(size: data.count, stored: Date()); available.insert(key)
        var size = records.values.reduce(0) { $0 + $1.size }
        for (old, value) in records.sorted(by: { $0.value.stored < $1.value.stored }) where size > limit {
            try? FileManager.default.removeItem(at: directory.appendingPathComponent(old + ".jpg"))
            records.removeValue(forKey: old); available.remove(old); size -= value.size
        }
        dirty += 1
        if dirty >= 16 { try persist() }
    }
    func clear() throws {
        if !scope.isEmpty { try FileManager.default.removeItem(at: directory) }
        scope = ""; assets = [:]; records = [:]; available = []
    }
    func flush() throws { if dirty > 0 { try persist() } }
    private func persist() throws {
        dirty = 0
        try JSONEncoder().encode(records).write(to: directory.appendingPathComponent("index.json"), options: .atomic)
    }
    var storedCount: Int { available.count }
}
