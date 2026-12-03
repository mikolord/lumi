import Foundation
import Photos
import BackgroundTasks
import Network
import UIKit
import Combine

@MainActor
final class BackupManager: NSObject, ObservableObject {
    static let shared = BackupManager()
    static let backgroundID = "club.netcraze.lumi.backup"
    @Published private(set) var account: Account?
    @Published var settings = BackupSettings()
    @Published private(set) var jobs: [UploadJob] = []
    @Published private(set) var message = "Войди в свою фототеку, затем включи автозагрузку."
    @Published private(set) var running = false
    @Published private(set) var backgroundStatus: String?
    @Published private(set) var authorization = PHPhotoLibrary.authorizationStatus(for: .readWrite)
    @Published private(set) var albums: [(id: String, title: String)] = []
    @Published private(set) var progress: [String: Double] = [:]
    private var scanTask: Task<Void, Never>?
    private var stopping = false
    private var backgroundCompletion: (() -> Void)?
    private let monitor = NWPathMonitor()
    private var wifi = false
    private var connected = false
    private var responseData: [Int: Data] = [:]
    private var activeExports = Set<String>()
    private var generation = UUID()
    private var foregroundTimer: Timer?
    private lazy var transfer: URLSession = {
        let config = URLSessionConfiguration.background(withIdentifier: "club.netcraze.lumi.uploads.v1")
        config.sessionSendsLaunchEvents = true
        config.isDiscretionary = false
        config.httpShouldSetCookies = false
        config.timeoutIntervalForResource = 7 * 86400
        config.httpMaximumConnectionsPerHost = 2
        return URLSession(configuration: config, delegate: self, delegateQueue: .main)
    }()
    private var root: URL {
        var url = FileManager.default.urls(for: .applicationSupportDirectory, in: .userDomainMask)[0].appendingPathComponent("LumiBackup", isDirectory: true)
        try? FileManager.default.createDirectory(at: url, withIntermediateDirectories: true, attributes: [.protectionKey: FileProtectionType.completeUntilFirstUserAuthentication])
        var values = URLResourceValues(); values.isExcludedFromBackup = true
        try? url.setResourceValues(values)
        return url
    }
    private var queueFile: URL { root.appendingPathComponent("queue.json") }
    private var settingsKey: String { "backup.settings." + (account?.key ?? "none") }
    private func exportURL(_ id: String) -> URL { root.appendingPathComponent(id + ".upload") }

    override init() {
        super.init()
        if let restored = SecureStore.read(), restored.origin == UserDefaults.standard.string(forKey: "server.origin") { account = restored }
        loadAccountData()
        monitor.pathUpdateHandler = { [weak self] path in
            Task { @MainActor in
                self?.connected = path.status == .satisfied
                self?.wifi = path.usesInterfaceType(.wifi) || path.usesInterfaceType(.wiredEthernet)
                if let self, self.settings.wifiOnly && !self.wifi { self.scanTask?.cancel() }
            }
        }
        monitor.start(queue: DispatchQueue(label: "lumi.network"))
        UIDevice.current.isBatteryMonitoringEnabled = true
        _ = transfer
        Task { await reconcile() }
        foregroundTimer = Timer.scheduledTimer(withTimeInterval: 60, repeats: true) { [weak self] _ in
            Task { @MainActor in
                guard let self, UIApplication.shared.applicationState == .active else { return }
                self.start(force: false)
            }
        }
    }
    private func loadAccountData() {
        if let data = UserDefaults.standard.data(forKey: settingsKey), let value = try? JSONDecoder().decode(BackupSettings.self, from: data) { settings = value } else { settings = BackupSettings() }
        // Each queue file belongs to exactly one server/account. Credentials stay in Keychain.
        if let data = try? Data(contentsOf: queueFile), let envelope = try? JSONDecoder().decode(QueueEnvelope.self, from: data), envelope.owner == account?.key { jobs = envelope.jobs } else { jobs = [] }
        if account != nil { message = settings.enabled ? "Очередь резервной копии восстановлена." : "Автозагрузка выключена. Выбери настройки и разреши доступ к фото." }
    }
    struct QueueEnvelope: Codable { var owner: String; var jobs: [UploadJob] }
    private func persist() throws {
        guard let account else { return }
        try JSONEncoder().encode(QueueEnvelope(owner: account.key, jobs: jobs)).write(to: queueFile, options: [.atomic, .completeFileProtectionUntilFirstUserAuthentication])
    }
    func applySettings(_ value: BackupSettings) async {
        await stopWork()
        settings = value
        if settings.enabled && authorization != .authorized && authorization != .limited {
            settings.enabled = false
            message = "Для автозагрузки нужен доступ к фото. Разреши его в настройках Lumi."
        }
        settings.lastScan = nil
        do {
            UserDefaults.standard.set(try JSONEncoder().encode(settings), forKey: settingsKey)
            if settings.enabled { schedule() }
        } catch { message = error.localizedDescription }
    }
    func adopt(_ candidate: Account?) async {
        if account?.key == candidate?.key {
            if let candidate { do { try SecureStore.save(candidate); account = candidate } catch { message = error.localizedDescription } }
            return
        }
        await stopWork()
        let tasks = await transfer.allTasks
        tasks.forEach { $0.cancel() }
        for job in jobs { try? FileManager.default.removeItem(at: exportURL(job.id)) }
        do { try SecureStore.save(candidate) } catch { message = error.localizedDescription; return }
        account = candidate
        jobs = []
        try? FileManager.default.removeItem(at: queueFile)
        loadAccountData()
        if candidate == nil { message = "Войди в фототеку. Автозагрузка остановлена." }
    }
    private func stopWork() async {
        stopping = true
        defer { stopping = false }
        generation = UUID()
        let previous = scanTask
        previous?.cancel()
        scanTask = nil
        BGTaskScheduler.shared.cancel(taskRequestWithIdentifier: Self.backgroundID)
        for task in await transfer.allTasks { task.cancel() }
        // Wait for cancellation before changing account scope or deleting staged files.
        await previous?.value
        for i in jobs.indices where jobs[i].state == .uploading || jobs[i].state == .preparing {
            jobs[i].state = .waiting; jobs[i].taskID = nil
        }
        try? persist()
        running = false
    }
    func requestPhotos() async {
        authorization = await PHPhotoLibrary.requestAuthorization(for: .readWrite)
        loadAlbums()
    }
    func loadAlbums() {
        authorization = PHPhotoLibrary.authorizationStatus(for: .readWrite)
        guard authorization == .authorized || authorization == .limited else { albums = []; return }
        var values: [(String, String)] = []
        let result = PHAssetCollection.fetchAssetCollections(with: .album, subtype: .any, options: nil)
        result.enumerateObjects { album, _, _ in values.append((album.localIdentifier, album.localizedTitle ?? "Альбом")) }
        albums = values.sorted { $0.1.localizedStandardCompare($1.1) == .orderedAscending }
    }
    func schedule() {
        guard settings.enabled, account != nil else { return }
        let request = BGProcessingTaskRequest(identifier: Self.backgroundID)
        request.requiresNetworkConnectivity = true
        request.requiresExternalPower = settings.chargingOnly
        request.earliestBeginDate = settings.lastScan.map { settings.interval.next(after: $0) } ?? Date()
        // A pending queue should get retry opportunities before the next full scan.
        if jobs.contains(where: { $0.state != .completed }) { request.earliestBeginDate = Date(timeIntervalSinceNow: 15 * 60) }
        Task {
            do { try await BGTaskScheduler.shared.submitTaskRequest(request); backgroundStatus = nil }
            catch { backgroundStatus = "Фоновый запуск пока недоступен. Открой Lumi для продолжения загрузки." }
        }
    }
    func handleProcessing(_ task: BGProcessingTask) {
        task.expirationHandler = { [weak self] in
            Task { @MainActor in
                self?.scanTask?.cancel()
            }
        }
        guard scanTask == nil, !stopping else { task.setTaskCompleted(success: true); schedule(); return }
        let token = generation
        scanTask = Task {
            await run(force: false)
            if token == generation { scanTask = nil }
            task.setTaskCompleted(success: !Task.isCancelled)
            schedule()
        }
    }
    func handleBackgroundEvents(completion: @escaping () -> Void) {
        backgroundCompletion = completion
        _ = transfer
    }
    func foreground() {
        loadAlbums()
        Task { await reconcile(); start(force: false) }
    }
    func start(force: Bool) {
        guard scanTask == nil, !stopping else { return }
        let token = generation
        scanTask = Task {
            await run(force: force)
            if token == generation { scanTask = nil }
        }
    }
    func retry() {
        for i in jobs.indices where jobs[i].state == .failed { jobs[i].state = .waiting; jobs[i].retryAfter = nil; jobs[i].attempts = 0 }
        do { try persist(); start(force: true) } catch { message = error.localizedDescription }
    }
    private func run(force: Bool) async {
        guard !running, settings.enabled, let initial = account else { return }
        running = true
        let token = generation
        defer { if token == generation { running = false; schedule() } }
        do {
            authorization = PHPhotoLibrary.authorizationStatus(for: .readWrite)
            guard authorization == .authorized || authorization == .limited else { throw LumiError.message("Разреши Lumi доступ к фото в настройках iPhone.") }
            guard connected else { throw LumiError.message("Ожидание сети.") }
            guard !settings.wifiOnly || wifi else { throw LumiError.message("Ожидание Wi-Fi.") }
            let battery = UIDevice.current.batteryState
            guard !settings.chargingOnly || battery == .charging || battery == .full else { throw LumiError.message("Ожидание подключения к зарядке.") }
            let (fresh, csrf) = try await LumiAPI.shared.authenticated(initial)
            try Task.checkCancellation()
            guard token == generation, account?.key == initial.key else { return }
            try SecureStore.save(fresh); account = fresh
            if force || settings.isDue() {
                try discover(account: fresh)
                settings.lastScan = Date()
                UserDefaults.standard.set(try JSONEncoder().encode(settings), forKey: settingsKey)
            }
            await reconcile()
            let inFlight = jobs.filter { $0.state == .uploading }.count
            let candidates = jobs.filter { ($0.state == .waiting || $0.state == .failed) && $0.attempts < 5 && ($0.retryAfter ?? .distantPast) <= Date() }.prefix(max(0, 4 - inFlight))
            for job in candidates {
                try Task.checkCancellation()
                guard token == generation, settings.enabled else { return }
                do {
                    message = "Подготовка: \(job.filename)"
                    let (receipt, _) = try await LumiAPI.shared.json(account: fresh, path: "/api/assets/upload-status?key=" + job.id)
                    guard token == generation else { return }
                    if receipt["complete"] as? Bool == true { try update(job.id) { $0.state = .completed; $0.error = nil }; try? FileManager.default.removeItem(at: exportURL(job.id)); continue }
                    let file = exportURL(job.id)
                    if !FileManager.default.fileExists(atPath: file.path) {
                        try update(job.id) { $0.state = .preparing }
                        try await export(job, to: file)
                    }
                    try Task.checkCancellation()
                    guard token == generation, settings.enabled else { return }
                    let size = (try file.resourceValues(forKeys: [.fileSizeKey])).fileSize ?? 0
                    guard size > 0, size <= 10 * 1024 * 1024 * 1024 else { throw LumiError.message("Файл пустой или больше лимита сервера (10 ГБ).") }
                    // Refresh short-lived CSRF immediately before each task is queued.
                    let (credentials, currentCSRF) = try await LumiAPI.shared.authenticated(fresh)
                    guard token == generation else { return }
                    var request = URLRequest(url: URL(string: fresh.origin + "/api/assets/upload")!)
                    request.httpMethod = "POST"
                    request.setValue(credentials.cookie, forHTTPHeaderField: "Cookie")
                    request.setValue(currentCSRF.isEmpty ? csrf : currentCSRF, forHTTPHeaderField: "X-Photo-CSRF")
                    request.setValue(fresh.origin, forHTTPHeaderField: "X-Photo-App-Origin")
                    request.setValue(job.id, forHTTPHeaderField: "X-Upload-ID")
                    let filename = job.filename.addingPercentEncoding(withAllowedCharacters: .alphanumerics)!
                    request.setValue(filename, forHTTPHeaderField: "X-File-Name")
                    request.setValue("application/octet-stream", forHTTPHeaderField: "Content-Type")
                    request.setValue(String(size), forHTTPHeaderField: "Content-Length")
                    request.allowsCellularAccess = !settings.wifiOnly
                    request.allowsExpensiveNetworkAccess = !settings.wifiOnly
                    request.allowsConstrainedNetworkAccess = !settings.wifiOnly
                    let upload = transfer.uploadTask(with: request, fromFile: file)
                    upload.taskDescription = fresh.key + ":" + job.id
                    if settings.chargingOnly { upload.earliestBeginDate = Date(); upload.countOfBytesClientExpectsToSend = Int64(size) }
                    do {
                        try update(job.id) { $0.state = .uploading; $0.taskID = upload.taskIdentifier; $0.bytes = Int64(size); $0.error = nil }
                        upload.resume()
                    } catch { upload.cancel(); throw error }
                } catch is CancellationError { throw CancellationError() }
                catch {
                    guard token == generation else { return }
                    try update(job.id) { $0.state = .failed; $0.attempts += 1; $0.error = error.localizedDescription; $0.retryAfter = Date(timeIntervalSinceNow: min(3600, pow(2, Double($0.attempts)) * 60)) }
                    try? FileManager.default.removeItem(at: exportURL(job.id))
                }
            }
            message = jobs.contains(where: { $0.state == .uploading }) ? "Файлы передаются в фоне. Можно закрыть Lumi." : "Очередь проверена. Загружено: \(jobs.filter { $0.state == .completed }.count)."
        } catch is CancellationError { message = "Подготовка приостановлена; очередь сохранена." }
        catch { message = error.localizedDescription }
    }
    private func discover(account: Account) throws {
        let options = PHFetchOptions()
        options.sortDescriptors = [NSSortDescriptor(key: "creationDate", ascending: false)]
        let assets: [PHFetchResult<PHAsset>]
        if settings.albumIDs.isEmpty { assets = [PHAsset.fetchAssets(with: options)] }
        else {
            let collections = PHAssetCollection.fetchAssetCollections(withLocalIdentifiers: Array(settings.albumIDs), options: nil)
            guard collections.count > 0 else { throw LumiError.message("Выбранные альбомы недоступны. Выбери их заново.") }
            assets = (0..<collections.count).map { PHAsset.fetchAssets(in: collections.object(at: $0), options: options) }
        }
        var known = Set(jobs.map(\.id))
        var eligible = Set<String>()
        for result in assets {
            for index in 0..<result.count {
                let asset = result.object(at: index)
                if asset.mediaType == .image && !settings.photos { continue }
                if asset.mediaType == .video && !settings.videos { continue }
                guard asset.mediaType == .image || asset.mediaType == .video else { continue }
                for (resourceIndex, resource) in PHAssetResource.assetResources(for: asset).enumerated() {
                    guard resource.type == .photo || resource.type == .video || (resource.type == .pairedVideo && settings.livePhotos && settings.photos) else { continue }
                    guard let filename = resource.filename else { continue }
                    let id = UploadJob.identifier(account: account.key, asset: asset.localIdentifier, modified: asset.modificationDate, resource: resourceIndex, filename: filename)
                    eligible.insert(id)
                    if known.insert(id).inserted { jobs.append(UploadJob(id: id, assetID: asset.localIdentifier, resourceIndex: resourceIndex, filename: filename)) }
                }
            }
        }
        jobs.removeAll { $0.state != .completed && !eligible.contains($0.id) }
        try persist()
    }
    private func export(_ job: UploadJob, to file: URL) async throws {
        activeExports.insert(job.id)
        defer { activeExports.remove(job.id) }
        let result = PHAsset.fetchAssets(withLocalIdentifiers: [job.assetID], options: nil)
        guard let asset = result.firstObject else { throw LumiError.message("Файл удалён или больше не доступен Lumi.") }
        let resources = PHAssetResource.assetResources(for: asset)
        guard resources.indices.contains(job.resourceIndex), resources[job.resourceIndex].filename == job.filename else { throw LumiError.message("Файл изменился. Обнови очередь.") }
        let options = PHAssetResourceRequestOptions(); options.isNetworkAccessAllowed = true
        let free = try root.resourceValues(forKeys: [.volumeAvailableCapacityForImportantUsageKey]).volumeAvailableCapacityForImportantUsage ?? 0
        guard free > 512 * 1024 * 1024 else { throw LumiError.message("На iPhone нужно хотя бы 512 МБ свободного места для подготовки оригиналов.") }
        let writer = try ResourceExport(file: file)
        try await withTaskCancellationHandler {
            try await withCheckedThrowingContinuation { (continuation: CheckedContinuation<Void, Error>) in
                let id = PHAssetResourceManager.default().requestData(for: resources[job.resourceIndex], options: options, dataReceivedHandler: { writer.append($0) }) { error in
                    if let error = writer.finish(error) { continuation.resume(throwing: error) } else { continuation.resume() }
                }
                writer.begin(id)
            }
        } onCancel: { writer.cancel() }
    }

    private func update(_ id: String, _ change: (inout UploadJob) -> Void) throws {
        guard let index = jobs.firstIndex(where: { $0.id == id }) else { return }
        change(&jobs[index]); try persist()
    }
    private func reconcile() async {
        let tasks = await transfer.allTasks
        let active = Set(tasks.compactMap(\.taskDescription))
        for index in jobs.indices {
            if (jobs[index].state == .preparing && !activeExports.contains(jobs[index].id)) || (jobs[index].state == .uploading && !active.contains((account?.key ?? "") + ":" + jobs[index].id)) {
                jobs[index].state = .waiting; jobs[index].taskID = nil
                // A killed export may have left a partial file. Always rebuild it.
                try? FileManager.default.removeItem(at: exportURL(jobs[index].id))
            }
        }
        do { try persist() } catch { message = error.localizedDescription }
    }
}

extension BackupManager: URLSessionDataDelegate {
    nonisolated func urlSession(_ session: URLSession, dataTask: URLSessionDataTask, didReceive data: Data) {
        Task { @MainActor in
            if (responseData[dataTask.taskIdentifier]?.count ?? 0) < 65536 { responseData[dataTask.taskIdentifier, default: Data()].append(data) }
        }
    }
    nonisolated func urlSession(_ session: URLSession, task: URLSessionTask, didSendBodyData bytesSent: Int64, totalBytesSent: Int64, totalBytesExpectedToSend: Int64) {
        guard let description = task.taskDescription else { return }
        Task { @MainActor in
            guard description.hasPrefix((account?.key ?? "!") + ":") else { return }
            progress[String(description.split(separator: ":").last ?? "")] = Double(totalBytesSent) / Double(max(1, totalBytesExpectedToSend))
        }
    }
    nonisolated func urlSession(_ session: URLSession, task: URLSessionTask, didCompleteWithError error: Error?) {
        let status = (task.response as? HTTPURLResponse)?.statusCode ?? 0
        let description = task.taskDescription ?? ""
        Task { @MainActor in
            defer { responseData.removeValue(forKey: task.taskIdentifier) }
            guard let account, description.hasPrefix(account.key + ":"), let id = description.split(separator: ":").last.map(String.init),
                  let job = jobs.first(where: { $0.id == id }), job.taskID == task.taskIdentifier else { return }
            let payload = responseData[task.taskIdentifier].flatMap { try? JSONSerialization.jsonObject(with: $0) as? [String: Any] }
            let success = error == nil && (200...299).contains(status) && payload?["id"] != nil
            do {
                try update(id) {
                    let cancelled = (error as? URLError)?.code == .cancelled
                    $0.state = success ? .completed : (cancelled ? .waiting : .failed); $0.taskID = nil
                    $0.error = success ? nil : (payload?["error"] as? String ?? error?.localizedDescription ?? "Сервер не подтвердил загрузку (\(status)).")
                    if !success && !cancelled { $0.attempts += 1; $0.retryAfter = Date(timeIntervalSinceNow: min(3600, pow(2, Double($0.attempts)) * 60)) }
                }
                if success { try? FileManager.default.removeItem(at: exportURL(id)); progress.removeValue(forKey: id) }
                message = success ? "Загружено: \(job.filename)" : "Загрузка приостановлена: \(jobs.first { $0.id == id }?.error ?? "ошибка")"
                if UIApplication.shared.applicationState == .active && (error as? URLError)?.code != .cancelled { start(force: false) }
                schedule()
            } catch { message = error.localizedDescription }
        }
    }
    nonisolated func urlSessionDidFinishEvents(forBackgroundURLSession session: URLSession) {
        Task { @MainActor in let completion = backgroundCompletion; backgroundCompletion = nil; completion?() }
    }
}
