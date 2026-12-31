import AVFoundation
import UIKit

/// Reads one pairing code (core/spec/pairing-code.json) from a QR code, for the
/// shared settings page's `scanPairingCode` command.
///
/// The camera is behind `PairingCameraSource`, so a test drives the real scanner
/// screen and the real pairing path with a stub that "sees" a payload, where a
/// simulator has no camera at all. The scanner hands back what it read and nothing
/// else: reading the code, adding the gateway and handing the token to the page
/// are `PairingCode` and `SettingsHost`, the same path a pasted code takes. What a
/// camera read is never logged.
enum PairingScanner {
    enum Outcome: Equatable {
        case code(String)
        case cancelled
        case unavailable
    }

    /// Opens the scanner over whatever is on screen and answers once it has read a
    /// code, been cancelled, or found no camera it may use.
    @MainActor
    static func scan() async -> Outcome {
        let source: PairingCameraSource
        #if DEBUG
        if let stub = StubPairingCamera.fromLaunch() {
            source = stub
        } else {
            guard let camera = await AVPairingCamera.authorized() else { return .unavailable }
            source = camera
        }
        #else
        guard let camera = await AVPairingCamera.authorized() else { return .unavailable }
        source = camera
        #endif
        guard let presenter = topViewController() else { return .unavailable }
        return await withCheckedContinuation { continuation in
            let scanner = PairingScannerViewController(source: source) { outcome in
                continuation.resume(returning: outcome)
            }
            presenter.present(scanner, animated: true)
        }
    }

    @MainActor
    private static func topViewController() -> UIViewController? {
        let window = UIApplication.shared.connectedScenes
            .compactMap { $0 as? UIWindowScene }
            .flatMap(\.windows)
            .first(where: \.isKeyWindow)
        var top = window?.rootViewController
        while let presented = top?.presentedViewController { top = presented }
        return top
    }
}

/// Where scanned codes come from: the camera, or in a test, a stub.
@MainActor
protocol PairingCameraSource: AnyObject {
    /// Starts reading into `view`, calling `found` with each QR payload read.
    func start(in view: UIView, found: @escaping (String) -> Void) throws
    func stop()
}

/// The camera, through AVFoundation's QR metadata output.
@MainActor
final class AVPairingCamera: NSObject, PairingCameraSource, AVCaptureMetadataOutputObjectsDelegate {
    enum Failure: Error { case noCamera }

    // Started and stopped off the main thread, as AVFoundation asks; the session is
    // only ever touched by that one start and stop, never concurrently.
    nonisolated(unsafe) private let session = AVCaptureSession()
    private var preview: AVCaptureVideoPreviewLayer?
    private var found: ((String) -> Void)?

    /// The camera when this app may use it, asking the first time; nil when there
    /// is none (a simulator) or the person has said no.
    static func authorized() async -> AVPairingCamera? {
        guard AVCaptureDevice.default(for: .video) != nil else { return nil }
        switch AVCaptureDevice.authorizationStatus(for: .video) {
        case .authorized:
            return AVPairingCamera()
        case .notDetermined:
            return await AVCaptureDevice.requestAccess(for: .video) ? AVPairingCamera() : nil
        default:
            return nil
        }
    }

    func start(in view: UIView, found: @escaping (String) -> Void) throws {
        guard let device = AVCaptureDevice.default(for: .video) else { throw Failure.noCamera }
        let input = try AVCaptureDeviceInput(device: device)
        let output = AVCaptureMetadataOutput()
        guard session.canAddInput(input), session.canAddOutput(output) else { throw Failure.noCamera }
        session.addInput(input)
        session.addOutput(output)
        output.setMetadataObjectsDelegate(self, queue: .main)
        output.metadataObjectTypes = [.qr]
        let layer = AVCaptureVideoPreviewLayer(session: session)
        layer.videoGravity = .resizeAspectFill
        layer.frame = view.bounds
        view.layer.insertSublayer(layer, at: 0)
        preview = layer
        self.found = found
        nonisolated(unsafe) let session = self.session
        DispatchQueue.global(qos: .userInitiated).async { session.startRunning() }
    }

    func stop() {
        found = nil
        nonisolated(unsafe) let session = self.session
        DispatchQueue.global(qos: .userInitiated).async { session.stopRunning() }
    }

    nonisolated func metadataOutput(
        _ output: AVCaptureMetadataOutput,
        didOutput metadataObjects: [AVMetadataObject],
        from connection: AVCaptureConnection
    ) {
        let payload = metadataObjects
            .compactMap { ($0 as? AVMetadataMachineReadableCodeObject)?.stringValue }
            .first
        guard let payload else { return }
        MainActor.assumeIsolated { found?(payload) }
    }

    func layout(in bounds: CGRect) {
        preview?.frame = bounds
    }
}

#if DEBUG
/// A camera that sees one payload, for tests and simulator captures: a simulator
/// has no camera, and a script cannot hold a QR code up to one. Active only with
/// `-claw-scan-stub`, and the payload comes from `OPENCLAW_SEED_SCAN_PAYLOAD` in
/// the environment rather than an argument, because it carries a bootstrap token
/// and a process listing shows arguments. Compiled out of a release build.
@MainActor
final class StubPairingCamera: PairingCameraSource {
    private let payload: String
    private var live = false

    init(payload: String) {
        self.payload = payload
    }

    static func fromLaunch(
        arguments: [String] = ProcessInfo.processInfo.arguments,
        environment: [String: String] = ProcessInfo.processInfo.environment
    ) -> StubPairingCamera? {
        guard arguments.contains("-claw-scan-stub") else { return nil }
        return StubPairingCamera(payload: environment["OPENCLAW_SEED_SCAN_PAYLOAD"] ?? "")
    }

    func start(in view: UIView, found: @escaping (String) -> Void) throws {
        live = true
        // Long enough for the scanner screen to be on screen and captured, the way a
        // real camera takes a moment to focus.
        Task { @MainActor [weak self] in
            try? await Task.sleep(for: .milliseconds(1500))
            guard let self, self.live else { return }
            found(self.payload)
        }
    }

    func stop() {
        live = false
    }
}
#endif

/// The scanner screen: the camera's picture, the spec's title and hint, and
/// Cancel. It closes itself on the first code it reads.
@MainActor
final class PairingScannerViewController: UIViewController {
    private let source: PairingCameraSource
    private var completion: ((PairingScanner.Outcome) -> Void)?

    init(source: PairingCameraSource, completion: @escaping (PairingScanner.Outcome) -> Void) {
        self.source = source
        self.completion = completion
        super.init(nibName: nil, bundle: nil)
        modalPresentationStyle = .fullScreen
    }

    @available(*, unavailable)
    required init?(coder: NSCoder) {
        fatalError("not built from a storyboard")
    }

    override func viewDidLoad() {
        super.viewDidLoad()
        let copy = PairingCode.spec.copy
        view.backgroundColor = .black
        view.accessibilityIdentifier = "pairing-scanner"

        let title = UILabel()
        title.text = copy.scanTitle
        title.font = .preferredFont(forTextStyle: .headline)
        title.textColor = .white
        title.accessibilityIdentifier = "pairing-scanner-title"
        let hint = UILabel()
        hint.text = copy.scanHint
        hint.font = .preferredFont(forTextStyle: .subheadline)
        hint.textColor = UIColor(white: 1, alpha: 0.8)
        hint.numberOfLines = 0
        hint.textAlignment = .center
        let cancel = UIButton(type: .system)
        cancel.setTitle(copy.cancel, for: .normal)
        cancel.titleLabel?.font = .preferredFont(forTextStyle: .body)
        cancel.tintColor = .white
        cancel.accessibilityIdentifier = "pairing-scanner-cancel"
        cancel.addAction(UIAction { [weak self] _ in self?.finish(.cancelled) }, for: .touchUpInside)

        let frame = UIView()
        frame.layer.borderColor = UIColor(white: 1, alpha: 0.9).cgColor
        frame.layer.borderWidth = 2
        frame.layer.cornerRadius = 16
        frame.isUserInteractionEnabled = false

        for subview in [title, hint, cancel, frame] {
            subview.translatesAutoresizingMaskIntoConstraints = false
            view.addSubview(subview)
        }
        let guide = view.safeAreaLayoutGuide
        NSLayoutConstraint.activate([
            title.topAnchor.constraint(equalTo: guide.topAnchor, constant: 24),
            title.centerXAnchor.constraint(equalTo: guide.centerXAnchor),
            hint.topAnchor.constraint(equalTo: title.bottomAnchor, constant: 8),
            hint.leadingAnchor.constraint(equalTo: guide.leadingAnchor, constant: 24),
            hint.trailingAnchor.constraint(equalTo: guide.trailingAnchor, constant: -24),
            frame.centerXAnchor.constraint(equalTo: guide.centerXAnchor),
            frame.centerYAnchor.constraint(equalTo: guide.centerYAnchor),
            frame.widthAnchor.constraint(equalTo: guide.widthAnchor, multiplier: 0.7),
            frame.heightAnchor.constraint(equalTo: frame.widthAnchor),
            cancel.bottomAnchor.constraint(equalTo: guide.bottomAnchor, constant: -24),
            cancel.centerXAnchor.constraint(equalTo: guide.centerXAnchor),
        ])

        do {
            try source.start(in: view) { [weak self] payload in self?.finish(.code(payload)) }
        } catch {
            finish(.unavailable)
        }
    }

    override func viewDidLayoutSubviews() {
        super.viewDidLayoutSubviews()
        (source as? AVPairingCamera)?.layout(in: view.bounds)
    }

    /// Answers once, whichever comes first, and closes the screen.
    private func finish(_ outcome: PairingScanner.Outcome) {
        guard let completion else { return }
        self.completion = nil
        source.stop()
        if presentingViewController != nil {
            dismiss(animated: true) { completion(outcome) }
        } else {
            completion(outcome)
        }
    }
}
