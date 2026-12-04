import SwiftUI
import BackgroundTasks

final class AppDelegate: NSObject, UIApplicationDelegate {
    func application(_ application: UIApplication, didFinishLaunchingWithOptions launchOptions: [UIApplication.LaunchOptionsKey: Any]? = nil) -> Bool {
        BGTaskScheduler.shared.register(forTaskWithIdentifier: BackupManager.backgroundID, using: .main) { task in
            guard let task = task as? BGProcessingTask else { return }
            Task { @MainActor in BackupManager.shared.handleProcessing(task) }
        }
        return true
    }
    func application(_ application: UIApplication, handleEventsForBackgroundURLSession identifier: String, completionHandler: @escaping () -> Void) {
        if identifier == ThumbnailCache.sessionID { ThumbnailCache.shared.handleEvents(completion: completionHandler) }
        else { BackupManager.shared.handleBackgroundEvents(completion: completionHandler) }
    }
}

@main
struct LumiApp: App {
    @UIApplicationDelegateAdaptor(AppDelegate.self) var delegate
    @StateObject private var backup = BackupManager.shared
    @Environment(\.scenePhase) private var phase
    var body: some Scene {
        WindowGroup {
            ContentView().environmentObject(backup)
                .onChange(of: phase) { _, value in
                    if value == .active { backup.foreground() }
                    if value == .background { backup.schedule(); ThumbnailCache.shared.flush() }
                }
        }
    }
}
