import Network
import SwiftUI
import WebKit
import XCTest

@testable import Nucleo

/// The Behaviour tab's switch, from the store it writes to the frame the gateway
/// page's own socket sends.
///
/// The real `WebView` is made the way `ContentView` makes it and hosted in a
/// window, so the scripts asserted here are the ones `makeUIView` installs and
/// the push is the one `updateUIView` makes. The gateway is two loopback
/// listeners started by this test: one serves a page that opens a socket, the
/// other is that socket and records every text frame it is sent. Android's
/// `HostedPageTest.aChatSendCarriesThisClientsContextOnceTheBehaviourSwitchIsOn`
/// proves the same outcome on a device.
@MainActor
final class PromptMetadataSwitchTests: XCTestCase {
    private var suiteName = ""
    private var defaults: UserDefaults!
    private var socket: FixtureSocketServer!
    private var server: FixturePageServer!
    private var window: UIWindow?

    override func setUp() async throws {
        suiteName = "claw.tests.prompt-switch.\(UUID().uuidString)"
        defaults = UserDefaults(suiteName: suiteName)
        socket = try FixtureSocketServer()
        let socketPort = try await socket.start()
        server = try FixturePageServer(page: """
        <!doctype html><html><head><meta charset="utf-8"></head><body><main>The gateway page</main>
        <script>
          window.__socket = new WebSocket('ws://127.0.0.1:\(socketPort)/');
          window.__socket.addEventListener('open', function () { window.__open = true; });
        </script></body></html>
        """)
        _ = try await server.start()
    }

    override func tearDown() async throws {
        window?.isHidden = true
        window = nil
        socket.stop()
        server.stop()
        defaults.removePersistentDomain(forName: suiteName)
    }

    private func store() -> GatewayStore {
        GatewayStore(defaults: defaults, key: "gateway", legacyKey: "legacy")
    }

    /// The page, made from the stored config the way `ContentView.controlUiPage` makes it.
    private func page(_ store: GatewayStore, control: GatewayPage, cover: PageCover) throws -> Nucleo.WebView {
        let url = try XCTUnwrap(URL(string: "http://127.0.0.1:\(server.port)/"))
        return Nucleo.WebView(
            gateway: Gateway(id: "fixture", label: "Fixture", url: url),
            appearance: AppearanceMode.system,
            themeColour: .constant(.black),
            themeReports: .constant(0),
            notices: NoticeBoard(),
            connection: ConnectionState(),
            pairing: PairingState(),
            onOpenAppSettings: {},
            pageControl: control,
            promptMetadata: store.config.promptMetadata,
            cover: cover
        )
    }

    private func host(_ view: Nucleo.WebView) -> UIHostingController<Nucleo.WebView> {
        let controller = UIHostingController(rootView: view)
        let window = UIWindow(frame: CGRect(x: 0, y: 0, width: 402, height: 874))
        window.rootViewController = controller
        window.isHidden = false
        self.window = window
        return controller
    }

    private func until(_ what: String, timeout: TimeInterval = 15, _ condition: () async -> Bool) async {
        let deadline = Date().addingTimeInterval(timeout)
        while Date() < deadline {
            if await condition() { return }
            try? await Task.sleep(for: .milliseconds(100))
        }
        XCTFail("timed out after \(Int(timeout)) s waiting for \(what)")
    }

    private func evaluate(_ control: GatewayPage, _ script: String) async -> Any? {
        guard let web = control.webView else { return nil }
        return try? await web.evaluateJavaScript(script)
    }

    /// Send a chat.send through the page's own socket, so it passes every hook the
    /// page carries, and answer with the message the gateway received.
    private func sent(_ control: GatewayPage, id: String, message: String) async throws -> String {
        let frame = ["type": "req", "id": id, "method": "chat.send", "params": ["sessionKey": "main", "message": message]] as [String: Any]
        let json = try XCTUnwrap(String(data: JSONSerialization.data(withJSONObject: frame), encoding: .utf8))
        let quoted = try XCTUnwrap(String(data: JSONSerialization.data(withJSONObject: [json]), encoding: .utf8))
        let ok = await evaluate(control, "window.__socket.send(\(quoted)[0]); true") as? Bool
        XCTAssertEqual(ok, true, "the page could not send through its socket")
        await until("the frame \(id) to reach the gateway") { socket.frames.contains { $0.contains("\"\(id)\"") } }
        let raw = try XCTUnwrap(socket.frames.first { $0.contains("\"\(id)\"") })
        let parsed = try XCTUnwrap(JSONSerialization.jsonObject(with: Data(raw.utf8)) as? [String: Any])
        let params = try XCTUnwrap(parsed["params"] as? [String: Any])
        return try XCTUnwrap(params["message"] as? String)
    }

    private func block() -> String { PromptMetadata.formatBlock(PromptMetadata.collect()) }

    func testTheStoredSwitchReachesTheHookTheGatewayPageIsGiven() async throws {
        // The reader turned it on in the Behaviour tab at some earlier launch.
        let store = store()
        store.setPromptMetadata(true)
        XCTAssertTrue(store.config.promptMetadata)

        let control = GatewayPage()
        _ = host(try page(store, control: control, cover: PageCover()))
        await until("the page to open its socket") { await evaluate(control, "window.__open === true") as? Bool == true }

        let received = try await sent(control, id: "ctx-stored", message: "hello")
        XCTAssertEqual(
            received,
            block() + "\n\nhello",
            "the switch is stored on, and the page's socket sent the prompt without this client's block"
        )
        let command = try await sent(control, id: "ctx-command", message: "/status")
        XCTAssertEqual(command, "/status", "a slash command stays a command")
    }

    func testTheSwitchReachesTheLivePageAsTheReaderMovesIt() async throws {
        let store = store()
        XCTAssertFalse(store.config.promptMetadata, "off until the reader turns it on")
        let control = GatewayPage()
        let cover = PageCover()
        let controller = host(try page(store, control: control, cover: cover))
        await until("the page to open its socket") { await evaluate(control, "window.__open === true") as? Bool == true }
        _ = await evaluate(control, "window.__document = 'first'; true")
        let off = try await sent(control, id: "ctx-off", message: "hello")
        XCTAssertEqual(off, "hello", "with the switch off the prompt leaves as it was typed")

        // What the Behaviour tab's switch writes, and the body ContentView draws from it.
        store.setPromptMetadata(true)
        controller.rootView = try page(store, control: control, cover: cover)
        controller.view.setNeedsLayout()
        controller.view.layoutIfNeeded()
        await until("the switch to reach the page") {
            await evaluate(control, "!!window.__clawPromptMetadata && window.__clawPromptMetadata.enabled === true") as? Bool == true
        }
        let on = try await sent(control, id: "ctx-on", message: "hello")
        XCTAssertEqual(on, block() + "\n\nhello", "the switch is on and the live page sent the prompt without the block")
        let document = await evaluate(control, "window.__document") as? String
        XCTAssertEqual(document, "first", "the page was reloaded to get there")

        // And off again, on the same live page.
        store.setPromptMetadata(false)
        controller.rootView = try page(store, control: control, cover: cover)
        controller.view.setNeedsLayout()
        controller.view.layoutIfNeeded()
        await until("the switch to go off on the page") {
            await evaluate(control, "!!window.__clawPromptMetadata && window.__clawPromptMetadata.enabled === false") as? Bool == true
        }
        let offAgain = try await sent(control, id: "ctx-off-again", message: "hello again")
        XCTAssertEqual(offAgain, "hello again")

        // A later load of the same page starts from the switch as it now stands.
        store.setPromptMetadata(true)
        controller.rootView = try page(store, control: control, cover: cover)
        controller.view.layoutIfNeeded()
        await until("the switch to reach the page again") {
            await evaluate(control, "!!window.__clawPromptMetadata && window.__clawPromptMetadata.enabled === true") as? Bool == true
        }
        _ = await evaluate(control, "window.__open = false; location.reload(); true")
        await until("the reloaded page to open its socket") {
            await evaluate(control, "window.__open === true && window.__document === undefined") as? Bool == true
        }
        let reloaded = try await sent(control, id: "ctx-reloaded", message: "after a reload")
        XCTAssertEqual(reloaded, block() + "\n\nafter a reload", "a load after the switch moved started from the old switch")
    }
}

// MARK: - The loopback gateway

/// Serves one page to any request, over plain HTTP on a loopback port.
final class FixturePageServer: @unchecked Sendable {
    private let listener: NWListener
    private let page: String
    private let queue = DispatchQueue(label: "claw.tests.fixture-page")
    private(set) var port: UInt16 = 0

    init(page: String) throws {
        self.page = page
        let parameters = NWParameters.tcp
        parameters.requiredLocalEndpoint = NWEndpoint.hostPort(host: "127.0.0.1", port: .any)
        listener = try NWListener(using: parameters)
    }

    func start() async throws -> UInt16 {
        listener.newConnectionHandler = { [weak self] connection in self?.serve(connection) }
        port = try await FixtureListening.ready(listener, on: queue)
        return port
    }

    func stop() { listener.cancel() }

    private func serve(_ connection: NWConnection) {
        connection.start(queue: queue)
        connection.receive(minimumIncompleteLength: 1, maximumLength: 65536) { [page] _, _, _, _ in
            let body = Data(page.utf8)
            let head = "HTTP/1.1 200 OK\r\nContent-Type: text/html; charset=utf-8\r\nContent-Length: \(body.count)\r\nConnection: close\r\n\r\n"
            connection.send(content: Data(head.utf8) + body, completion: .contentProcessed { _ in connection.cancel() })
        }
    }
}

/// A WebSocket endpoint on a loopback port that records every text frame.
final class FixtureSocketServer: @unchecked Sendable {
    private let listener: NWListener
    private let queue = DispatchQueue(label: "claw.tests.fixture-socket")
    private let lock = NSLock()
    private var received: [String] = []

    var frames: [String] { lock.withLock { received } }

    init() throws {
        let parameters = NWParameters.tcp
        parameters.requiredLocalEndpoint = NWEndpoint.hostPort(host: "127.0.0.1", port: .any)
        parameters.defaultProtocolStack.applicationProtocols.insert(NWProtocolWebSocket.Options(), at: 0)
        listener = try NWListener(using: parameters)
    }

    func start() async throws -> UInt16 {
        listener.newConnectionHandler = { [weak self] connection in
            connection.start(queue: self?.queue ?? .main)
            self?.read(connection)
        }
        return try await FixtureListening.ready(listener, on: queue)
    }

    func stop() { listener.cancel() }

    private func read(_ connection: NWConnection) {
        connection.receiveMessage { [weak self] data, _, _, error in
            guard let self, error == nil else { return }
            if let data, let text = String(data: data, encoding: .utf8) {
                self.lock.withLock { self.received.append(text) }
            }
            self.read(connection)
        }
    }
}

enum FixtureListening {
    /// Start [listener] and answer with its port once it is ready, bounded.
    static func ready(_ listener: NWListener, on queue: DispatchQueue) async throws -> UInt16 {
        try await withCheckedThrowingContinuation { (continuation: CheckedContinuation<UInt16, Error>) in
            let once = FixtureOnce(continuation)
            listener.stateUpdateHandler = { state in
                switch state {
                case .ready: once.finish(.success(listener.port?.rawValue ?? 0))
                case .failed(let error): once.finish(.failure(error))
                default: break
                }
            }
            listener.start(queue: queue)
            queue.asyncAfter(deadline: .now() + 10) { once.finish(.failure(URLError(.timedOut))) }
        }
    }
}

/// A continuation resumed exactly once, whichever of its callers gets there first.
final class FixtureOnce: @unchecked Sendable {
    private let lock = NSLock()
    private var continuation: CheckedContinuation<UInt16, Error>?

    init(_ continuation: CheckedContinuation<UInt16, Error>) { self.continuation = continuation }

    func finish(_ result: Result<UInt16, Error>) {
        let pending: CheckedContinuation<UInt16, Error>? = lock.withLock {
            defer { continuation = nil }
            return continuation
        }
        pending?.resume(with: result)
    }
}
