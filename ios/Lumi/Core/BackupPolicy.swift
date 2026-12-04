import Foundation
import CryptoKit

enum BackupInterval: String, Codable, CaseIterable, Identifiable {
    case continuous, daily, weekly, monthly
    var id: String { rawValue }
    var title: String {
        switch self { case .continuous: "При появлении новых файлов"; case .daily: "Раз в день"; case .weekly: "Раз в неделю"; case .monthly: "Раз в месяц" }
    }
    func next(after date: Date, calendar: Calendar = .current) -> Date {
        switch self {
        case .continuous: date.addingTimeInterval(15 * 60)
        case .daily: calendar.date(byAdding: .day, value: 1, to: date)!
        case .weekly: calendar.date(byAdding: .day, value: 7, to: date)!
        case .monthly: calendar.date(byAdding: .month, value: 1, to: date)!
        }
    }
}

struct BackupSettings: Codable, Equatable {
    var enabled = false
    var photos = true
    var videos = true
    var livePhotos = true
    var wifiOnly = true
    var chargingOnly = false
    var interval: BackupInterval = .daily
    // Empty means all accessible albums. Limited Photos permission still applies.
    var albumIDs: Set<String> = []
    var lastScan: Date?
    func isDue(at now: Date = Date()) -> Bool {
        guard enabled else { return false }
        guard let lastScan else { return true }
        return now >= interval.next(after: lastScan)
    }
}

struct ServerAddress: Equatable {
    let url: URL
    init(_ text: String) throws {
        guard let parts = URLComponents(string: text.trimmingCharacters(in: .whitespacesAndNewlines)),
              let scheme = parts.scheme?.lowercased(), let host = parts.host?.lowercased(), !host.isEmpty,
              parts.user == nil, parts.password == nil, parts.query == nil, parts.fragment == nil,
              parts.path.isEmpty || parts.path == "/", parts.port == nil || (1...65535).contains(parts.port!),
              scheme == "https" || (scheme == "http" && Self.isLocal(host)),
              let origin = URL(string: "\(scheme)://\(parts.port.map { "\(host.contains(":") ? "[\(host)]" : host):\($0)" } ?? (host.contains(":") ? "[\(host)]" : host))") else {
            throw LumiError.message("Укажи HTTPS-адрес сервера без пути. HTTP разрешён только в локальной сети.")
        }
        url = origin
    }
    static func isLocal(_ host: String) -> Bool {
        if host == "localhost" || host == "::1" || host.hasSuffix(".local") { return true }
        let values = host.split(separator: ".").compactMap { Int($0) }
        guard values.count == 4, values.allSatisfy({ (0...255).contains($0) }) else { return false }
        return values[0] == 10 || values[0] == 127 || (values[0] == 192 && values[1] == 168) || (values[0] == 172 && (16...31).contains(values[1]))
    }
    func contains(_ other: URL) -> Bool {
        other.scheme?.lowercased() == url.scheme && other.host?.lowercased() == url.host && (other.port ?? (other.scheme == "https" ? 443 : 80)) == (url.port ?? (url.scheme == "https" ? 443 : 80))
    }
}

enum LumiError: LocalizedError {
    case message(String)
    var errorDescription: String? { if case let .message(text) = self { return text }; return nil }
}

struct Account: Codable, Equatable {
    var origin: String
    var owner: String
    var name: String
    var cookie: String
    var key: String { Self.digest(origin + "|" + owner) }
    static func digest(_ value: String) -> String { SHA256.hash(data: Data(value.utf8)).map { String(format: "%02x", $0) }.joined() }
}

struct UploadJob: Codable, Identifiable {
    enum State: String, Codable { case waiting, preparing, uploading, completed, failed }
    var id: String
    var assetID: String
    var resourceIndex: Int
    var filename: String
    var state: State = .waiting
    var attempts = 0
    var error: String?
    var retryAfter: Date?
    var taskID: Int?
    var bytes: Int64 = 0
    static func identifier(account: String, asset: String, modified: Date?, resource: Int, filename: String) -> String {
        Account.digest("\(account)|\(asset)|\(modified?.timeIntervalSince1970 ?? 0)|\(resource)|\(filename)")
    }
}
