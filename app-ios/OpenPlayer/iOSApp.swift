import BackgroundTasks
import Network
import SwiftUI
import shared

final class IosSyncScheduler {
    static let shared = IosSyncScheduler()
    static let refreshTaskId = "org.openplayer.catalog.refresh"
    static let reconcileTaskId = "org.openplayer.catalog.reconcile"

    private let monitor = NWPathMonitor()
    private let monitorQueue = DispatchQueue(label: "org.openplayer.network.monitor")
    private let stateLock = NSLock()
    private var isUnmeteredValue = false
    private var isRegistered = false

    private init() {
        monitor.pathUpdateHandler = { [weak self] path in
            let unmetered = (path.status == .satisfied) && !path.isExpensive && !path.isConstrained
            self?.setUnmetered(unmetered)
        }
        monitor.start(queue: monitorQueue)
    }

    private func setUnmetered(_ value: Bool) {
        stateLock.lock()
        isUnmeteredValue = value
        stateLock.unlock()
    }

    var isUnmetered: Bool {
        stateLock.lock()
        defer { stateLock.unlock() }
        return isUnmeteredValue
    }

    func registerBackgroundTasks() {
        stateLock.lock()
        let alreadyRegistered = isRegistered
        isRegistered = true
        stateLock.unlock()
        guard !alreadyRegistered else { return }

        BGTaskScheduler.shared.register(forTaskWithIdentifier: Self.refreshTaskId, using: nil) { [weak self] task in
            guard let refreshTask = task as? BGAppRefreshTask else {
                task.setTaskCompleted(success: false)
                return
            }
            self?.handleAppRefresh(task: refreshTask)
        }

        BGTaskScheduler.shared.register(forTaskWithIdentifier: Self.reconcileTaskId, using: nil) { [weak self] task in
            guard let processingTask = task as? BGProcessingTask else {
                task.setTaskCompleted(success: false)
                return
            }
            self?.handleProcessing(task: processingTask)
        }
    }

    func scheduleBackgroundTasks() {
        let refreshRequest = BGAppRefreshTaskRequest(identifier: Self.refreshTaskId)
        refreshRequest.earliestBeginDate = Date(timeIntervalSinceNow: 6 * 3600)
        try? BGTaskScheduler.shared.submit(refreshRequest)

        let processingRequest = BGProcessingTaskRequest(identifier: Self.reconcileTaskId)
        processingRequest.earliestBeginDate = Date(timeIntervalSinceNow: 24 * 3600)
        processingRequest.requiresNetworkConnectivity = true
        processingRequest.requiresExternalPower = true
        try? BGTaskScheduler.shared.submit(processingRequest)
    }

    func triggerForegroundSyncIfDue() {
        MainViewControllerKt.triggerIosForegroundSyncIfDue(isUnmetered: isUnmetered)
    }

    private func makeTaskCompleter(for task: BGTask) -> (Bool) -> Void {
        let completionLock = NSLock()
        var completed = false
        return { success in
            completionLock.lock()
            let shouldComplete = !completed
            completed = true
            completionLock.unlock()
            if shouldComplete {
                task.setTaskCompleted(success: success)
            }
        }
    }

    private func handleAppRefresh(task: BGAppRefreshTask) {
        scheduleBackgroundTasks()
        let completeOnce = makeTaskCompleter(for: task)
        let handle = MainViewControllerKt.startIosBackgroundRefreshSync(
            isUnmetered: isUnmetered,
            onSuccess: {
                completeOnce(true)
            },
            onFailure: {
                completeOnce(false)
            }
        )
        task.expirationHandler = {
            handle.cancel()
            completeOnce(false)
        }
    }

    private func handleProcessing(task: BGProcessingTask) {
        scheduleBackgroundTasks()
        let completeOnce = makeTaskCompleter(for: task)
        let handle = MainViewControllerKt.startIosBackgroundProcessingSync(
            isUnmetered: isUnmetered,
            onSuccess: {
                completeOnce(true)
            },
            onFailure: {
                completeOnce(false)
            }
        )
        task.expirationHandler = {
            handle.cancel()
            completeOnce(false)
        }
    }
}

@main
struct iOSApp: App {
    @Environment(\.scenePhase) private var scenePhase

    init() {
        MainViewControllerKt.setupOpenPlayerIos()
        IosSyncScheduler.shared.registerBackgroundTasks()
    }

    var body: some Scene {
        WindowGroup {
            OpenPlayerComposeView()
                .ignoresSafeArea(.all)
                .onChange(of: scenePhase) { _, newPhase in
                    switch newPhase {
                    case .active:
                        IosSyncScheduler.shared.triggerForegroundSyncIfDue()
                    case .background:
                        IosSyncScheduler.shared.scheduleBackgroundTasks()
                    default:
                        break
                    }
                }
        }
    }
}

struct OpenPlayerComposeView: UIViewControllerRepresentable {
    func makeUIViewController(context: Context) -> UIViewController {
        MainViewControllerKt.MainViewController()
    }

    func updateUIViewController(_ uiViewController: UIViewController, context: Context) {}
}
