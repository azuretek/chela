import Foundation
import UserNotifications

/// Opens each sealed attention notice before iOS shows it.
///
/// What arrives readable is a placeholder alert; the notice itself is the
/// `sealed` field, which only this phone's key opens (`SealedNotice`). The
/// title, subtitle and body become the notice's own, the thread is the session's,
/// an approval or a question is time-sensitive, and the path rides along in
/// `userInfo` so a tap opens the exact approval, question or reply. A notice
/// that cannot be opened is shown as the placeholder rather than dropped.
///
/// One notification per session (issue 212, rule 5): before the new one is
/// shown, the ones already delivered in its thread are removed, so a session's
/// next alert replaces its last rather than stacking under it.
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
        var opened: SealedNotice?
        if let sealed = request.content.userInfo["sealed"] as? String,
           let service = Bundle.main.object(forInfoDictionaryKey: "NucleoAppBundleID") as? String,
           let key = PushKey.read(service: service),
           let notice = SealedNotice.open(sealed, key: key) {
            notice.show(in: mutable)
            opened = notice
        }
        mutable.userInfo["sealed"] = nil
        guard let thread = opened?.threadIdentifier else {
            contentHandler(mutable)
            return
        }
        // Delivered once the earlier alerts in the thread are gone. The handler and
        // the content are only touched again here, after this method has returned,
        // so handing them to the completion is a hand-off rather than shared state.
        nonisolated(unsafe) let deliver = contentHandler
        nonisolated(unsafe) let shown = mutable
        let own = request.identifier
        UNUserNotificationCenter.current().getDeliveredNotifications { delivered in
            let earlier = Attention.replaced(
                delivered.map { Attention.Delivered(id: $0.request.identifier, thread: $0.request.content.threadIdentifier) },
                by: thread,
                except: own
            )
            if !earlier.isEmpty { UNUserNotificationCenter.current().removeDeliveredNotifications(withIdentifiers: earlier) }
            deliver(shown)
        }
    }

    override func serviceExtensionTimeWillExpire() {
        if let handler, let content { handler(content) }
    }
}
