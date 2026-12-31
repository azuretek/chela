import Combine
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

    // What Settings, Notifications reports (`PushStatus`). Each is recorded where
    // this type or `PushBridge` already learns it, so the row reads the push path
    // itself rather than a second copy of its rules.

    /// What iOS last answered about notifications for this app.
    private(set) var authorization: PushStatus.Authorization = .notAsked
    /// The gateway pages (by origin) that were handed this device's registration
    /// and have not had the gateway's answer yet.
    private var awaitingAnswer: Set<String> = []
    /// Each gateway's latest answer to `push.native.register`, by origin.
    private var outcomes: [String: PushStatus.Outcome] = [:]
    /// The key could not be made or read, so there was nothing to hand over.
    private var keyUnavailable = false
    /// Raised whenever one of the facts above, or the token, changes.
    let changed = PassthroughSubject<Void, Never>()
    private var becameActive: NSObjectProtocol?

    /// Called at launch. Firebase reads the bundled `GoogleService-Info.plist`.
    func configure() {
        guard !configured, Bundle.main.path(forResource: "GoogleService-Info", ofType: "plist") != nil else { return }
        FirebaseApp.configure()
        Messaging.messaging().delegate = self
        configured = true
        // Notifications can be switched on or off in iOS Settings while Núcleo is
        // away, and coming back is when the row should say so.
        becameActive = NotificationCenter.default.addObserver(
            forName: UIApplication.didBecomeActiveNotification, object: nil, queue: .main
        ) { _ in
            Task { @MainActor in await Push.shared.refreshAuthorization() }
        }
        Task { await refreshAuthorization() }
    }

    /// The row for the gateway at `origin`, named `gatewayName`.
    func status(origin: String?, gatewayName: String?) -> PushStatus {
        PushStatus.derive(PushStatus.Facts(
            configured: configured,
            authorization: authorization,
            hasToken: token != nil,
            handedOver: origin.map { awaitingAnswer.contains($0) } ?? false,
            outcome: origin.flatMap { outcomes[$0] },
            keyUnavailable: keyUnavailable,
            gatewayName: gatewayName
        ))
    }

    /// Reads what iOS currently allows, and says so when it moved.
    func refreshAuthorization() async {
        guard configured else { return }
        let read = Self.authorization(await UNUserNotificationCenter.current().notificationSettings().authorizationStatus)
        guard read != authorization else { return }
        authorization = read
        changed.send()
    }

    /// The registration was handed to the page at `origin`, which sends it to its gateway.
    func handedOver(origin: String) {
        awaitingAnswer.insert(origin)
        outcomes[origin] = nil
        changed.send()
    }

    /// The gateway at `origin` answered `push.native.register`.
    func answered(origin: String, outcome: PushStatus.Outcome) {
        awaitingAnswer.remove(origin)
        outcomes[origin] = outcome
        changed.send()
    }

    private static func authorization(_ status: UNAuthorizationStatus) -> PushStatus.Authorization {
        switch status {
        case .authorized, .provisional, .ephemeral: .allowed
        case .denied: .denied
        default: .notAsked
        }
    }

    /// Apple's device token, handed to Firebase, which maps it to the push token the relay sends to.
    func apnsToken(_ data: Data) {
        guard configured else { return }
        Messaging.messaging().apnsToken = data
    }

    /// What the page registers with the gateway: the push token, the platform, the
    /// key and the app (`registrationBody`), or nil when push cannot work here (no
    /// Firebase config, notifications not allowed, or no token within the wait). Asks
    /// for permission the first time.
    func registration() async -> [String: Any]? {
        guard configured else { return nil }
        let center = UNUserNotificationCenter.current()
        if await center.notificationSettings().authorizationStatus == .notDetermined {
            _ = try? await center.requestAuthorization(options: [.alert, .sound, .badge])
        }
        let allowed = Self.authorization(await center.notificationSettings().authorizationStatus)
        if allowed != authorization {
            authorization = allowed
            changed.send()
        }
        guard allowed == .allowed else { return nil }
        UIApplication.shared.registerForRemoteNotifications()
        guard let token = await waitForToken(seconds: 15) else { return nil }
        let key = PushKey.readOrCreate(service: Self.keyService)
        if keyUnavailable != (key == nil) {
            keyUnavailable = key == nil
            changed.send()
        }
        guard let key else { return nil }
        return Self.registrationBody(token: token, key: key, acceptsClear: Attention.acceptsClear, client: ClientIdentity.registrationClient())
    }

    /// The registration itself, by one rule with Android's (core/fixtures/push-registration.json).
    /// It names the notices beyond alerts this phone handles (`accepts`) when clears
    /// are on; the page drops that, so the shared observer adds it to the page's own
    /// registration frame. It names the app (`client`), which a Control UI that reads
    /// it forwards for the gateway's Devices list, and an older one drops, so a gateway
    /// that does not know the field registers this phone exactly as before.
    nonisolated static func registrationBody(token: String, key: String, acceptsClear: Bool, client: [String: String]) -> [String: Any] {
        var registration: [String: Any] = ["token": token, "platform": "ios", "key": key, "client": client]
        if acceptsClear { registration["accepts"] = ["clear"] }
        return registration
    }

    fileprivate func receive(_ value: String?) {
        if let value, value != token {
            token = value
            changed.send()
        }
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

    /// A silent background push: a clear notice (issue 212). The relay sends one as
    /// `content-available` with the sealed bytes and nothing to show, and this removes
    /// the delivered notifications of the thread it names (`ClearNotice`). Anything
    /// that does not open as a clear is left alone.
    func application(
        _ application: UIApplication,
        didReceiveRemoteNotification userInfo: [AnyHashable: Any]
    ) async -> UIBackgroundFetchResult {
        // Any push is a trigger to catch up on what was withdrawn (`Withdrawals`), in
        // case the clear that would have removed a notification here was dropped.
        WithdrawalsBridge.shared.begin()
        guard let sealed = userInfo["sealed"] as? String,
              let key = PushKey.read(service: Push.keyService),
              let thread = SealedClear.thread(sealed, key: key)
        else { return .noData }
        let removed = await ClearNotice.apply(thread, to: SystemAttentionCenter())
        return removed.isEmpty ? .noData : .newData
    }

    /// Nothing is shown while the app is in front (issue 212, rules 1 to 3): the
    /// page on screen is the notice, as the Control UI's banner or its New reply
    /// pill, and the gateway sends none to a device it holds open.
    nonisolated func userNotificationCenter(
        _ center: UNUserNotificationCenter,
        willPresent notification: UNNotification
    ) async -> UNNotificationPresentationOptions {
        let active = await MainActor.run {
            // An alert arriving is a trigger too (`Withdrawals`).
            WithdrawalsBridge.shared.begin()
            return UIApplication.shared.applicationState == .active
        }
        return Attention.showsSystemNotification(appInFront: active) ? [.banner, .list, .sound] : []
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
