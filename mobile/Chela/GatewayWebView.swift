import UIKit
import WebKit

/// The gateway page's web view: a `WKWebView` that holds back iOS's edit menu while
/// the Control UI's own selection toolbar is up over a passage that is not editable.
///
/// WKWebView validates every item of its edit menu (Copy, Look Up, Translate, Share
/// and the rest) through `canPerformAction(_:withSender:)` on the web view itself, so
/// answering no to all of them while the page's toolbar is up leaves the menu with
/// nothing to show and it is not presented. The selection, its handles and the page's
/// own toolbar are untouched. In an editable field (the composer, any input) the
/// report says editable and every answer is the platform's own, so Paste and the rest
/// stay. A key command (Command-C on a hardware keyboard) is never held back.
///
/// The page's toolbar can arrive just after iOS has already shown its menu, so a
/// report that turns suppression on also takes a visible edit menu down.
final class GatewayWebView: WKWebView {
    /// The page's last report, nil until it posts one (`SelectionMenu`).
    var selectionReport: SelectionMenu.Report? {
        didSet {
            if suppressesSystemMenu { dismissSystemEditMenu() }
        }
    }

    /// True while iOS's own edit menu is held back.
    var suppressesSystemMenu: Bool { !SelectionMenu.systemMenuAllowed(selectionReport) }

    override func canPerformAction(_ action: Selector, withSender sender: Any?) -> Bool {
        if suppressesSystemMenu, !(sender is UIKeyCommand) { return false }
        return super.canPerformAction(action, withSender: sender)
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
