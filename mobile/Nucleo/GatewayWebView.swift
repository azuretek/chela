import UIKit
import WebKit

/// The gateway page's web view: a `WKWebView` that holds back iOS's edit menu while
/// the Control UI's own selection toolbar is up over a passage that is not editable.
///
/// Two halves, because the edit menu is filled two ways. Its standard items (Copy,
/// Look Up, Translate, Share and the rest) are validated through
/// `canPerformAction(_:withSender:)` on the web view, so while the page's toolbar is up
/// every answer is no. WebKit also adds items of its own while the menu is built (Copy
/// Link with Highlight), which no validation reaches, so `buildMenu(with:)` empties the
/// context menu after WebKit has filled it. A menu with nothing in it is not presented.
/// The selection, its handles and the page's own toolbar are untouched, and the page's
/// toolbar carries Copy. Measured on the iOS 27 simulator: validation alone left Copy
/// (a key command, which an earlier exception let through) and Copy Link with
/// Highlight on screen.
///
/// In an editable field (the composer, any input) the report says editable and every
/// answer is the platform's own, so Paste and the rest stay.
///
/// The page's toolbar can arrive just after iOS has already shown its menu, so a report
/// that turns suppression on also takes a visible edit menu down.
final class GatewayWebView: WKWebView {
    /// The page's last report, nil until it posts one (`SelectionMenu`).
    var selectionReport: SelectionMenu.Report? {
        didSet {
            if suppressesSystemMenu { dismissSystemEditMenu() }
        }
    }

    /// True while iOS's own edit menu is held back.
    var suppressesSystemMenu: Bool { !SelectionMenu.systemMenuAllowed(selectionReport) }

    /// Whether a menu being built for `system` is emptied: only the edit menu (the
    /// context system), and only while suppressing.
    func emptiesMenu(for system: UIMenuSystem) -> Bool {
        suppressesSystemMenu && system == .context
    }

    /// The keyboard over the page carries no form accessory bar (previous, next,
    /// Done): the page is the app's composer, and a native composer's keyboard has
    /// none (`FormAccessory`). Installed once the web view is in a window, which is
    /// before any field in it can take focus.
    override func didMoveToWindow() {
        super.didMoveToWindow()
        if window != nil { FormAccessory.install() }
    }

    override func canPerformAction(_ action: Selector, withSender sender: Any?) -> Bool {
        if suppressesSystemMenu { return false }
        return super.canPerformAction(action, withSender: sender)
    }

    override func buildMenu(with builder: UIMenuBuilder) {
        super.buildMenu(with: builder)
        if emptiesMenu(for: builder.system) {
            builder.replaceChildren(ofMenu: .root) { _ in [] }
        }
    }

    /// Every edit menu interaction under the web view: WebKit keeps its own on the
    /// content view inside the scroll view.
    var editMenuInteractions: [UIEditMenuInteraction] {
        var found: [UIEditMenuInteraction] = []
        var pending: [UIView] = [self]
        while let view = pending.popLast() {
            found += view.interactions.compactMap { $0 as? UIEditMenuInteraction }
            pending += view.subviews
        }
        return found
    }

    private func dismissSystemEditMenu() {
        for interaction in editMenuInteractions { interaction.dismissMenu() }
    }
}
