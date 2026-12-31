import Foundation

/// The app's word to the Control UI on whether anyone can see it, so the gateway
/// alerts this phone through native push while nobody is looking.
///
/// The page reports its own document visibility to the gateway, and the gateway
/// counts a visible report for a short while only. A web view is not always told
/// it went to the background before iOS suspends it, and a suspended page cannot
/// say anything, so the app says it here, from scenePhase, which it always hears:
/// it dispatches `openclaw:shell-visibility` on the page's window with
/// `detail: { visible }`, and the page answers by setting `detail.reported` to the
/// promise of its report. The script awaits that promise, bounded, so a caller
/// holding a background task knows when it may let the app be suspended. A page
/// that does not listen (an older Control UI) answers nothing and the script
/// resolves false.
enum ShellVisibility {
    static let event = "openclaw:shell-visibility"

    /// The longest the script waits for the page's report, in milliseconds.
    static let reportTimeoutMs = 4000

    /// The body of an async function, run with `visible` as its one argument.
    static let script = """
    var detail = { visible: visible === true };
    window.dispatchEvent(new CustomEvent("\(event)", { detail: detail }));
    var reported = detail.reported;
    if (!reported || typeof reported.then !== "function") { return false; }
    var late = new Promise(function (resolve) { setTimeout(function () { resolve(false); }, \(reportTimeoutMs)); });
    return (await Promise.race([reported, late])) === true;
    """
}
