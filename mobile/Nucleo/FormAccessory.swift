import ObjectiveC
import UIKit
import WebKit

/// The form accessory bar iOS draws above the keyboard for a field in a web page:
/// previous and next arrows and a Done button. A native composer has none, and the
/// gateway page is the app's composer, so the gateway web view drops it.
///
/// WebKit gives no supported switch for it (none in the iOS 27 SDK's WebKit
/// headers). The bar is the `inputAccessoryView` of WebKit's content view, the view
/// inside the web view's scroll view that becomes first responder for a focused
/// field. `install()` replaces that one getter on WebKit's content view class, once
/// per process: it answers nil when the content view belongs to a `GatewayWebView`
/// and calls WebKit's own implementation for any other web view, so every other web
/// view in the app keeps its bar, and the system keyboards and other apps are never
/// touched. The keyboard, its suggestions and the field's editing are WebKit's own.
///
/// Rejected: moving the content view onto a runtime subclass of its own class. On
/// the iOS 27 simulator a field in the page then never took focus and the app was
/// busy for 19 seconds after the tap. The class of a view WebKit owns is not ours to
/// change; one getter on its class, scoped to our web view, is the smaller change.
@MainActor
enum FormAccessory {
    /// WebKit's content view class, the first responder for a focused field.
    static let contentViewClassName = "WKContentView"

    /// WebKit's own getter, kept so every other web view still gets its bar. Nil until
    /// `install()` has run, and when the class or the getter cannot be found. Written
    /// once, on the main thread, before any field can take focus.
    private(set) nonisolated(unsafe) static var original: IMP?

    /// Whether the getter has been replaced in this process.
    static var isInstalled: Bool { original != nil }

    /// The view that becomes first responder for a focused field: WebKit's content
    /// view, a direct subview of the web view's scroll view.
    static func contentView(of webView: WKWebView) -> UIView? {
        guard let base = contentViewClass else { return nil }
        return webView.scrollView.subviews.first { $0.isKind(of: base) }
    }

    /// The web view a content view belongs to: the nearest `WKWebView` above it.
    static func webView(owning view: UIView) -> WKWebView? {
        var next = view.superview
        while let current = next {
            if let webView = current as? WKWebView { return webView }
            next = current.superview
        }
        return nil
    }

    /// Whether the content view's bar is dropped: only under a `GatewayWebView`.
    static func dropsBar(for view: UIView) -> Bool {
        webView(owning: view) is GatewayWebView
    }

    private static var contentViewClass: AnyClass? { NSClassFromString(contentViewClassName) }

    /// Replaces the getter, once. Safe to call from every gateway web view.
    static func install() {
        guard original == nil, let base = contentViewClass else { return }
        let selector = #selector(getter: UIResponder.inputAccessoryView)
        guard let method = class_getInstanceMethod(base, selector) else { return }
        typealias Getter = @convention(c) (AnyObject, Selector) -> UIView?
        let webKits = method_getImplementation(method)
        let replacement: @convention(block) (UIView) -> UIView? = { view in
            // UIKit asks a responder for its accessory view on the main thread only.
            if MainActor.assumeIsolated({ FormAccessory.dropsBar(for: view) }) { return nil }
            return unsafeBitCast(webKits, to: Getter.self)(view, selector)
        }
        // class_replaceMethod adds the getter to WebKit's class when it only inherits
        // UIResponder's, and replaces it when the class has its own.
        original = class_replaceMethod(base, selector, imp_implementationWithBlock(replacement), method_getTypeEncoding(method)) ?? webKits
    }
}
