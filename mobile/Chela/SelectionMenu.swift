import Foundation
import WebKit

/// The phone's own text-selection menu over the gateway page, and when it is hidden.
///
/// The Control UI draws its own selection toolbar over a selected chat passage
/// (Copy, Add to chat, Ask in side chat, New session), and iOS drew its edit menu
/// (Copy, Look Up, Translate) over it at the same time: two menus for one
/// selection. The page cannot turn the system menu off; the web view can.
///
/// `core/spec/selection-menu.json` is the one owner of the script that reports the
/// selection's two facts (is it editable, is the page's toolbar up) and of the
/// decision cases. This client bundles that file, installs the script through a
/// `WKUserScript` at document start, keeps the page's last report on the web view
/// (`GatewayWebView`) and answers the cases with `systemMenuAllowed`, the same
/// answer `core/selection-menu.js` and Android's `SelectionMenu` give.
/// `SelectionMenuParityTests` holds all of it to the spec.
enum SelectionMenu {
    /// What the page last said about its selection.
    struct Report: Decodable, Equatable {
        let editable: Bool
        let toolbar: Bool
    }

    /// One of the spec's decision cases.
    struct Case: Decodable {
        let name: String
        let report: Report?
        let systemMenu: Bool
    }

    private struct Spec: Decodable {
        let messageName: String
        let toolbarMarker: String
        let script: [String]
        let cases: [Case]
    }

    /// The keys this reader decodes, and the one it leaves alone (`BundledSpecTests`):
    /// `fields` documents the report for a reader of the file, not for this client.
    static let decodedKeys: Set<String> = ["messageName", "toolbarMarker", "script", "cases"]
    static let ignoredKeys: Set<String> = ["fields"]

    /// Nil when the build did not bundle the spec: then nothing is installed and the
    /// system menu is left exactly as iOS draws it, and the parity tests fail the build.
    private static let spec: Spec? = try? BundledSpec.load("selection-menu", as: Spec.self)

    static var messageName: String { spec?.messageName ?? "" }
    static var toolbarMarker: String { spec?.toolbarMarker ?? "" }
    static var cases: [Case] { spec?.cases ?? [] }

    /// The injected script, exactly as the spec holds it.
    static var script: String { spec?.script.joined(separator: "\n") ?? "" }

    /// Whether iOS's own edit menu may be shown: hidden only while the page's toolbar
    /// is up over a selection that is not in an editable field, and left alone when
    /// the page has said nothing.
    static func systemMenuAllowed(_ report: Report?) -> Bool {
        guard let report else { return true }
        return report.editable || !report.toolbar
    }

    /// Whether a report may come from this sender: the main frame, on the origin of
    /// the page the web view shows.
    static func accepts(isMainFrame: Bool, origin: String?, shown: URL?) -> Bool {
        guard isMainFrame, let origin, let shown, let page = PushStatus.origin(of: shown) else { return false }
        return origin == page
    }

    /// The report out of a message body; nil for anything that is not one.
    static func report(from body: Any) -> Report? {
        guard let fields = body as? [String: Any],
              let editable = fields["editable"] as? Bool,
              let toolbar = fields["toolbar"] as? Bool
        else { return nil }
        return Report(editable: editable, toolbar: toolbar)
    }
}

/// Where the page's report lands: the gateway web view's own copy of it.
@MainActor
final class SelectionMenuBridge: NSObject, WKScriptMessageHandler {
    weak var webView: GatewayWebView?

    func userContentController(_ controller: WKUserContentController, didReceive message: WKScriptMessage) {
        guard message.name == SelectionMenu.messageName else { return }
        let page = message.frameInfo.securityOrigin
        receive(
            message.body,
            isMainFrame: message.frameInfo.isMainFrame,
            origin: PushStatus.origin(scheme: page.protocol, host: page.host, port: page.port)
        )
    }

    /// A report counts only from the main frame of the Gateway page this web view
    /// shows, as `PushBridge` and `Withdrawals` require: a message handler is reachable
    /// from every frame, so an embedded frame or a page from another origin could
    /// otherwise hide the edit menu over text it does not own.
    func receive(_ body: Any, isMainFrame: Bool, origin: String?) {
        guard let webView else { return }
        guard SelectionMenu.accepts(isMainFrame: isMainFrame, origin: origin, shown: webView.url) else { return }
        webView.selectionReport = SelectionMenu.report(from: body)
    }
}
