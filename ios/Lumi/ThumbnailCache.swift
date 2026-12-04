import Foundation
import WebKit
import UIKit

@MainActor
final class ThumbnailCache: NSObject {
    static let shared = ThumbnailCache()
    static let sessionID = "club.netcraze.lumi.thumbnails.v1"
    private struct Manifest: Codable { var scope: String; var assets: [ThumbnailAsset] }
    private var account: Account?
    private var authorizedManifest = false
    private var assets: [String: ThumbnailAsset] = [:]
    private var pending: [String] = []
    private var active = Set<String>()
    private var failed = Set<String>()
    private var generation = UUID()
    private var completion: (() -> Void)?
    private var requests: [String: Task<Data, Error>] = [:]
    var changed: ((Int, Int) -> Void)?
    private var root: URL {
        let root = FileManager.default.urls(for: .applicationSupportDirectory, in: .userDomainMask)[0].appendingPathComponent("LumiThumbnails", isDirectory: true)
        try? FileManager.default.createDirectory(at: root, withIntermediateDirectories: true, attributes: [.protectionKey: FileProtectionType.completeUntilFirstUserAuthentication])
        return root
    }
    private lazy var store = try? ThumbnailStore(root: root)
    private lazy var foreground = URLSession(configuration: .ephemeral, delegate: LumiAPI.shared, delegateQueue: nil)
    private lazy var background: URLSession = {
        let config = URLSessionConfiguration.background(withIdentifier: Self.sessionID)
        config.sessionSendsLaunchEvents = true
        config.httpMaximumConnectionsPerHost = 3
        config.allowsCellularAccess = false
        config.allowsExpensiveNetworkAccess = false
        config.httpShouldSetCookies = false
        config.timeoutIntervalForResource = 86400
        return URLSession(configuration: config, delegate: self, delegateQueue: .main)
    }()
    func configure(account: Account, assets list: [ThumbnailAsset]) async throws -> [[String: Any]] {
        generation = UUID()
        let token = generation
        let (fresh, _) = try await LumiAPI.shared.authenticated(account)
        guard token == generation, BackupManager.shared.account?.key == fresh.key else { return [] }
        let tasks = await background.allTasks
        guard token == generation else { return [] }
        self.account = fresh
        self.assets = Dictionary(list.map { ($0.key, $0) }, uniquingKeysWith: { first, _ in first })
        try store?.authorize(scope: fresh.key, assets: list)
        authorizedManifest = true
        active = []
        for task in tasks {
            let pieces = task.taskDescription?.split(separator: ":").map(String.init) ?? []
            if pieces.count == 2, pieces[0] == fresh.key, assets[pieces[1]] != nil { active.insert(pieces[1]) }
            else { task.cancel() }
        }
        failed = []
        pending = list.filter { store?.contains($0.key) != true && !active.contains($0.key) }.map(\.key)
        try JSONEncoder().encode(Manifest(scope: fresh.key, assets: list)).write(to: root.appendingPathComponent("pending.json"), options: [.atomic, .completeFileProtectionUntilFirstUserAuthentication])
        pump()
        report()
        return list.map { ["index": $0.index, "revision": $0.revision, "url": "lumi-thumbnail://\(fresh.key)/\($0.key)"] }
    }
    func signOut() async {
        generation = UUID(); authorizedManifest = false; account = nil; assets = [:]; pending = []; active = []
        requests.values.forEach { $0.cancel() }; requests = [:]
        for task in await background.allTasks { task.cancel() }
        try? store?.clear()
        try? FileManager.default.removeItem(at: root.appendingPathComponent("pending.json"))
    }
    func data(for url: URL) async throws -> Data {
        let key = url.lastPathComponent
        guard authorizedManifest, let account, url.host == account.key, let asset = assets[key] else { throw LumiError.message("Миниатюра недоступна.") }
        if let data = store?.data(scope: account.key, key: key) { return data }
        if let request = requests[key] { return try await request.value }
        let task = Task<Data, Error> {
            let (data, response) = try await foreground.data(for: request(account: account, asset: asset))
            guard let response = response as? HTTPURLResponse, response.statusCode == 200,
                  let location = response.url, (try? ServerAddress(account.origin))?.contains(location) == true,
                  self.account?.key == account.key, assets[key] != nil else { throw LumiError.message("Не удалось загрузить миниатюру.") }
            try store?.put(data, scope: account.key, key: key)
            report()
            return data
        }
        requests[key] = task
        defer { requests.removeValue(forKey: key) }
        return try await task.value
    }
    private func request(account: Account, asset: ThumbnailAsset) -> URLRequest {
        var request = URLRequest(url: URL(string: account.origin + asset.path)!)
        request.setValue(account.cookie, forHTTPHeaderField: "Cookie")
        request.setValue(account.origin, forHTTPHeaderField: "X-Photo-App-Origin")
        request.cachePolicy = .reloadIgnoringLocalCacheData
        return request
    }
    private func pump() {
        guard let account else { return }
        // Bounded queue; completed batches continue through URLSession background events.
        while active.count < 24, !pending.isEmpty {
            let key = pending.removeFirst()
            guard let asset = assets[key], store?.contains(key) != true, !failed.contains(key) else { continue }
            let task = background.downloadTask(with: request(account: account, asset: asset))
            task.taskDescription = account.key + ":" + key; task.priority = URLSessionTask.lowPriority
            active.insert(key); task.resume()
        }
    }
    private func report() { changed?(store?.storedCount ?? 0, assets.count) }
    func flush() { try? store?.flush() }
    func handleEvents(completion: @escaping () -> Void) {
        self.completion = completion
        // Accept already-authorized HTTP download results before the daemon delivers callbacks.
        // Serving cached data to the UI still waits for a fresh library manifest.
        if account == nil, let current = SecureStore.read(), current.origin == UserDefaults.standard.string(forKey: "server.origin"),
           let data = try? Data(contentsOf: root.appendingPathComponent("pending.json")),
           let saved = try? JSONDecoder().decode(Manifest.self, from: data), saved.scope == current.key {
            account = current; assets = Dictionary(saved.assets.map { ($0.key, $0) }, uniquingKeysWith: { first, _ in first })
            try? store?.authorize(scope: saved.scope, assets: saved.assets)
        }
        _ = background
        Task {
            guard let current = SecureStore.read(), current.origin == UserDefaults.standard.string(forKey: "server.origin"),
                  let data = try? Data(contentsOf: root.appendingPathComponent("pending.json")),
                  let saved = try? JSONDecoder().decode(Manifest.self, from: data), saved.scope == current.key else { return }
            guard let (library, _) = try? await LumiAPI.shared.json(account: current, path: "/api/library"), let items = library["items"] as? [[String: Any]] else { return }
            let list = items.enumerated().compactMap { index, item -> ThumbnailAsset? in
                guard item["state"] as? String == "public" else { return nil }
                return ThumbnailAsset(index: index, identity: String(describing: item["key"] ?? item["id"] ?? index), revision: item["revision"].map { String(describing: $0) } ?? "")
            }
            _ = try? await configure(account: current, assets: list)
        }
    }
}

extension ThumbnailCache: URLSessionDownloadDelegate {
    nonisolated func urlSession(_ session: URLSession, downloadTask: URLSessionDownloadTask, didFinishDownloadingTo location: URL) {
        // URLSession deletes its temporary file after this delegate returns.
        guard let size = try? location.resourceValues(forKeys: [.fileSizeKey]).fileSize, size <= 1024 * 1024, let data = try? Data(contentsOf: location) else { return }
        let description = downloadTask.taskDescription ?? ""
        let status = (downloadTask.response as? HTTPURLResponse)?.statusCode ?? 0
        let finalURL = downloadTask.response?.url
        Task { @MainActor in
            let pieces = description.split(separator: ":").map(String.init)
            guard pieces.count == 2, let account, pieces[0] == account.key, assets[pieces[1]] != nil,
                  status == 200, let finalURL, (try? ServerAddress(account.origin))?.contains(finalURL) == true else { return }
            do { try store?.put(data, scope: account.key, key: pieces[1]); report() } catch { failed.insert(pieces[1]) }
        }
    }
    nonisolated func urlSession(_ session: URLSession, task: URLSessionTask, didCompleteWithError error: Error?) {
        let description = task.taskDescription ?? ""
        let status = (task.response as? HTTPURLResponse)?.statusCode ?? 0
        Task { @MainActor in
            let pieces = description.split(separator: ":").map(String.init)
            guard pieces.count == 2, pieces[0] == account?.key else { return }
            active.remove(pieces[1])
            if error != nil || status != 200 { failed.insert(pieces[1]) }
            pump(); report()
        }
    }
    nonisolated func urlSessionDidFinishEvents(forBackgroundURLSession session: URLSession) {
        Task { @MainActor in
            pump(); try? store?.flush()
            let done = completion; completion = nil; done?()
        }
    }
}

final class ThumbnailSchemeHandler: NSObject, WKURLSchemeHandler {
    @MainActor private var tasks: [ObjectIdentifier: Task<Void, Never>] = [:]
    nonisolated func webView(_ webView: WKWebView, start urlSchemeTask: WKURLSchemeTask) {
        Task { @MainActor in
            let id = ObjectIdentifier(urlSchemeTask)
            tasks[id] = Task {
                defer { tasks.removeValue(forKey: id) }
                do {
                    guard let url = urlSchemeTask.request.url else { return }
                    let data = try await ThumbnailCache.shared.data(for: url)
                    guard !Task.isCancelled else { return }
                    urlSchemeTask.didReceive(URLResponse(url: url, mimeType: "image/jpeg", expectedContentLength: data.count, textEncodingName: nil))
                    urlSchemeTask.didReceive(data); urlSchemeTask.didFinish()
                } catch { if !Task.isCancelled { urlSchemeTask.didFailWithError(error) } }
            }
        }
    }
    nonisolated func webView(_ webView: WKWebView, stop urlSchemeTask: WKURLSchemeTask) {
        Task { @MainActor in tasks.removeValue(forKey: ObjectIdentifier(urlSchemeTask))?.cancel() }
    }
}
