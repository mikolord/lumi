import Foundation
import Photos

/// Streams PhotoKit chunks directly to disk and cancels iCloud retrieval on interruption.
final class ResourceExport: @unchecked Sendable {
    private let lock = NSLock()
    private var requestID: PHAssetResourceDataRequestID?
    private var cancelled = false
    private var writeError: Error?
    private var written: Int64 = 0
    private let file: URL
    private var nextCapacityCheck: Int64 = 64 * 1024 * 1024
    private let handle: FileHandle
    init(file: URL) throws {
        self.file = file
        guard FileManager.default.createFile(atPath: file.path, contents: nil, attributes: [.protectionKey: FileProtectionType.completeUntilFirstUserAuthentication]) else { throw LumiError.message("Не удалось подготовить файл. Проверь свободное место на iPhone.") }
        handle = try FileHandle(forWritingTo: file)
    }
    func begin(_ id: PHAssetResourceDataRequestID) {
        lock.lock(); requestID = id; let stop = cancelled; lock.unlock()
        if stop { PHAssetResourceManager.default().cancelDataRequest(id) }
    }
    func cancel() {
        lock.lock(); cancelled = true; let id = requestID; lock.unlock()
        if let id { PHAssetResourceManager.default().cancelDataRequest(id) }
    }
    func append(_ data: Data) {
        lock.lock()
        guard !cancelled, writeError == nil else { lock.unlock(); return }
        var stop = false
        do {
            written += Int64(data.count)
            guard written <= 10 * 1024 * 1024 * 1024 else { throw LumiError.message("Файл больше лимита сервера (10 ГБ).") }
            if written >= nextCapacityCheck {
                nextCapacityCheck = written + 64 * 1024 * 1024
                let free = try file.resourceValues(forKeys: [.volumeAvailableCapacityForImportantUsageKey]).volumeAvailableCapacityForImportantUsage ?? 0
                guard free > 128 * 1024 * 1024 else { throw LumiError.message("Недостаточно места для подготовки оригинала на iPhone.") }
            }
            try handle.write(contentsOf: data)
        } catch { writeError = error; stop = true }
        let id = requestID
        lock.unlock()
        if stop, let id { PHAssetResourceManager.default().cancelDataRequest(id) }
    }
    func finish(_ error: Error?) -> Error? {
        lock.lock(); defer { lock.unlock() }
        try? handle.close()
        return cancelled ? CancellationError() : writeError ?? error
    }
}
