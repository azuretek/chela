import Foundation
import UserNotifications

/// Opens each sealed attention notice before iOS shows it.
///
/// What arrives readable is a placeholder alert; the notice itself is the
/// `sealed` field, which only this phone's key opens (`SealedNotice`). The
/// title and body become the notice's own, and the path rides along in
/// `userInfo` so a tap opens the exact approval, question or reply. A notice
/// that cannot be opened is shown as the placeholder rather than dropped.
final class NotificationService: UNNotificationServiceExtension {
    private var handler: ((UNNotificationContent) -> Void)?
    private var content: UNMutableNotificationContent?

    override func didReceive(
        _ request: UNNotificationRequest,
        withContentHandler contentHandler: @escaping (UNNotificationContent) -> Void
    ) {
        handler = contentHandler
        let mutable = (request.content.mutableCopy() as? UNMutableNotificationContent) ?? UNMutableNotificationContent()
        content = mutable
        if let sealed = request.content.userInfo["sealed"] as? String,
           let service = Bundle.main.object(forInfoDictionaryKey: "ChelaAppBundleID") as? String,
           let key = PushKey.read(service: service),
           let notice = SealedNotice.open(sealed, key: key) {
            mutable.title = notice.title
            mutable.body = notice.body
            // One thread per session, so a phone groups a session's alerts together.
            mutable.threadIdentifier = notice.sessionKey ?? notice.category
            mutable.userInfo["path"] = notice.path
            mutable.userInfo["tag"] = notice.tag
        }
        mutable.userInfo["sealed"] = nil
        contentHandler(mutable)
    }

    override func serviceExtensionTimeWillExpire() {
        if let handler, let content { handler(content) }
    }
}
