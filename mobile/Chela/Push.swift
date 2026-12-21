@preconcurrency import FirebaseCore
@preconcurrency import FirebaseMessaging
import Foundation
import UIKit
import UserNotifications

/// Attention notifications while the app is not in front: an approval waiting,
/// an agent's question, or an agent's reply.
///
/// The web view has no Web Push, so the gateway reaches this phone through a push
/// relay instead. The phone gets a Firebase push token for itself and makes a
/// 32-byte key once (`PushKey`); the Control UI hands both to the gateway for this
/// paired device once it connects (`PushBridge`). The gateway seals each alert
/// with the key, so the relay, Firebase and Apple carry only bytes they cannot
/// read, and only while this device has no open connection; the notification
/// service extension opens them.
///
/// A build without `GoogleService-Info.plist` (a local build, or a fork without
/// its own Firebase project) runs without push rather than failing to start.
@MainActor
final class Push: NSObject {
    static let shared = Push()

    /// The Keychain service the key is stored under: this app's bundle id, which
    /// the extension reads from its own Info.plist so no id is spelled twice.
    static var keyService: String { Bundle.main.bundleIdentifier ?? "com.azuretek.claw-mobile" }

    private(set) var configured = false
    private var token: String?
    private var waiters: [TokenWaiter] = []

    /// Called at launch. Firebase reads the bundled `GoogleService-Info.plist`.
    func configure() {
        guard !configured, Bundle.main.path(forResource: "GoogleService-Info", ofType: "plist") != nil else { return }
        FirebaseApp.configure()
        Messaging.messaging().delegate = self
        configured = true
    }

    /// Apple's device token, handed to Firebase, which maps it to the push token the relay sends to.
    func apnsToken(_ data: Data) {
        guard configured else { return }
        Messaging.messaging().apnsToken = data
    }

    /// What the page registers with the gateway: the push token, the platform and
    /// the key, or nil when push cannot work here (no Firebase config, notifications
    /// not allowed, or no token within the wait). Asks for permission the first time.
    func registration() async -> [String: String]? {
        guard configured else { return nil }
        let center = UNUserNotificationCenter.current()
        if await center.notificationSettings().authorizationStatus == .notDetermined {
            _ = try? await center.requestAuthorization(options: [.alert, .sound, .badge])
        }
        switch await center.notificationSettings().authorizationStatus {
        case .authorized, .provisional, .ephemeral: break
        default: return nil
        }
        UIApplication.shared.registerForRemoteNotifications()
        guard let token = await waitForToken(seconds: 15),
              let key = PushKey.readOrCreate(service: Self.keyService)
        else { return nil }
        return ["token": token, "platform": "ios", "key": key]
    }

    fileprivate func receive(_ value: String?) {
        if let value { token = value }
        let pending = waiters
        waiters = []
        pending.forEach { $0.settle(value) }
    }

    private func waitForToken(seconds: Double) async -> String? {
        if let token { return token }
        let waiter = TokenWaiter()
        return await withCheckedContinuation { continuation in
            waiter.continuation = continuation
            waiters.append(waiter)
            // Firebase may already hold a token from an earlier launch; asking settles the wait at once.
            Messaging.messaging().token { value, _ in
                guard let value else { return }
                Task { @MainActor in Push.shared.receive(value) }
            }
            Task { @MainActor in
                try? await Task.sleep(for: .seconds(seconds))
                waiter.settle(nil)
            }
        }
    }
}

extension Push: MessagingDelegate {
    nonisolated func messaging(_ messaging: Messaging, didReceiveRegistrationToken fcmToken: String?) {
        Task { @MainActor in Push.shared.receive(fcmToken) }
    }
}

/// One pending wait for the push token, settled once by the token or the timeout.
@MainActor
private final class TokenWaiter {
    var continuation: CheckedContinuation<String?, Never>?

    func settle(_ value: String?) {
        continuation?.resume(returning: value)
        continuation = nil
    }
}

/// The application delegate SwiftUI keeps, for what it has no other way to hear:
/// Apple's device token, and a tap on a notification.
final class AppDelegate: NSObject, UIApplicationDelegate, UNUserNotificationCenterDelegate {
    func application(
        _ application: UIApplication,
        didFinishLaunchingWithOptions launchOptions: [UIApplication.LaunchOptionsKey: Any]? = nil
    ) -> Bool {
        UNUserNotificationCenter.current().delegate = self
        Push.shared.configure()
        return true
    }

    func application(_ application: UIApplication, didRegisterForRemoteNotificationsWithDeviceToken deviceToken: Data) {
        Push.shared.apnsToken(deviceToken)
    }

    /// Nothing is shown while the app is in front: the page on screen is the
    /// notification, and the gateway sends none to a device it holds open.
    nonisolated func userNotificationCenter(
        _ center: UNUserNotificationCenter,
        willPresent notification: UNNotification
    ) async -> UNNotificationPresentationOptions {
        let active = await MainActor.run { UIApplication.shared.applicationState == .active }
        return active ? [] : [.banner, .list, .sound]
    }

    /// A tap opens the app straight onto the item that raised the notification.
    nonisolated func userNotificationCenter(
        _ center: UNUserNotificationCenter,
        didReceive response: UNNotificationResponse
    ) async {
        let path = response.notification.request.content.userInfo["path"] as? String
        await MainActor.run { AttentionPath.shared.open(path) }
    }
}
