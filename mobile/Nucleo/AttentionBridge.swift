import Foundation
import UserNotifications
import WebKit

/// Clears a session's delivered notifications once the page shows it (issue 212,
/// rules 1 and 2).
///
/// The Control UI reports what it shows to the gateway with `push.presence.set`:
/// whether it is in front, the session on screen and whether its latest message is
/// in view. The observer in `core/spec/attention.json`, the same bytes the Android
/// app installs, reads that report off the page's own socket without changing a
/// frame and posts it here; a report that shows a session in front removes that
/// session's notifications from Notification Center, and any other report removes
/// nothing (`Attention.cleared`).
///
/// The Gateway also sends a clear notice when the session is viewed elsewhere, which
/// arrives as a background push and is applied by `ClearNotice`.
@MainActor
final class AttentionBridge: NSObject, WKScriptMessageHandler {
    private struct Spec: Decodable {
        let messageName: String
        let observerScript: String
        let acceptsClear: Bool
    }

    private static let spec: Spec? = {
        guard let url = Bundle.main.url(forResource: "attention", withExtension: "json"),
              let data = try? Data(contentsOf: url),
              let spec = try? JSONDecoder().decode(Spec.self, from: data),
              !spec.messageName.isEmpty, !spec.observerScript.isEmpty
        else {
            // A build that did not bundle the spec installs nothing rather than
            // something invented, and `AttentionParityTests` fails that build.
            return nil
        }
        return spec
    }()

    /// The handler name the observer posts to.
    nonisolated static let messageName = "chelaAttention"

    /// The observer, exactly as `core/spec/attention.json` holds it, or "" when unbundled.
    static var script: String { spec?.observerScript ?? "" }

    /// The spec's handler name and its clear-notice flag, for the parity test.
    static var specMessageName: String? { spec?.messageName }
    static var specAcceptsClear: Bool? { spec?.acceptsClear }

    /// Where a report's removals go; Notification Center unless a test says otherwise.
    var center: any AttentionCenter = SystemAttentionCenter()

    func userContentController(_ userContentController: WKUserContentController, didReceive message: WKScriptMessage) {
        clear(for: Attention.Report(message.body))
    }

    /// Removes what `report` clears from the delivered notifications.
    func clear(for report: Attention.Report?) {
        guard Attention.viewedThread(report) != nil else { return }
        let center = self.center
        Task {
            let delivered = await center.delivered()
            let ids = Attention.cleared(delivered, by: report)
            if !ids.isEmpty { center.remove(ids) }
        }
    }
}

/// A clear notice applied: the delivered notifications of its thread removed, and no others.
enum ClearNotice {
    static func apply(_ thread: String, to center: any AttentionCenter) async -> [String] {
        let ids = Attention.cleared(await center.delivered(), byClearOf: thread)
        if !ids.isEmpty { center.remove(ids) }
        return ids
    }
}

/// The two Notification Center calls the bridge makes, so a test can stand in for them.
protocol AttentionCenter: Sendable {
    func delivered() async -> [Attention.Delivered]
    func remove(_ ids: [String])
}

struct SystemAttentionCenter: AttentionCenter {
    func delivered() async -> [Attention.Delivered] {
        await UNUserNotificationCenter.current().deliveredNotifications().map {
            Attention.Delivered(id: $0.request.identifier, thread: $0.request.content.threadIdentifier)
        }
    }

    func remove(_ ids: [String]) {
        UNUserNotificationCenter.current().removeDeliveredNotifications(withIdentifiers: ids)
    }
}
