import CryptoKit
import Foundation
import Security
import UserNotifications

/// An attention notice the Gateway sealed for this phone: an approval waiting, a
/// question, or an agent's reply, with the Control UI path a tap opens.
///
/// The Gateway seals each one with AES-256-GCM under the key this phone made, as
/// base64url of the 12-byte nonce, the ciphertext and the 16-byte tag, which is
/// CryptoKit's combined form. The relay, Firebase and Apple carry only those bytes
/// and a placeholder alert. Compiled into both the app and the notification
/// service extension; `core/fixtures/push-notice.json` holds the cases both this
/// and the JavaScript test open.
struct SealedNotice: Decodable, Equatable, Sendable {
    let v: Int
    let category: String
    let title: String
    /// The line under the title, or nil. The gateway sends the agent's name here
    /// when the agent is not its default one; an older gateway sends none.
    let subtitle: String?
    let body: String
    let tag: String
    /// A Control UI path without a leading slash, naming the exact item.
    let path: String
    let sessionKey: String?
    /// The alert's thread: its session, or its category for an alert about no one
    /// session. Added within version 1; an older gateway sends none.
    let thread: String?
    /// `time-sensitive` for an approval or a question, `active` otherwise. Added
    /// within version 1; an older gateway sends none.
    let interruption: String?
    /// The Gateway's time it sent this alert, in milliseconds since the epoch, which a
    /// withdrawal is compared with (`Withdrawals.withdrawn`). Added within version 1;
    /// an older gateway sends none.
    var at: Double?

    /// The notice inside `sealed`, or nil when it does not open with `key`: a
    /// wrong key, a tampered or truncated message, or a version this build does
    /// not read. Nothing half-read is ever returned.
    static func open(_ sealed: String, key: String) -> SealedNotice? {
        guard let plain = plaintext(sealed, key: key),
              let notice = try? JSONDecoder().decode(SealedNotice.self, from: plain),
              notice.v == 1
        else { return nil }
        return notice
    }

    /// The JSON inside `sealed`, or nil when it does not open with `key`.
    static func plaintext(_ sealed: String, key: String) -> Data? {
        guard let keyData = base64url(key), keyData.count == 32,
              let bytes = base64url(sealed), bytes.count > 28,
              let box = try? AES.GCM.SealedBox(combined: bytes),
              let plain = try? AES.GCM.open(box, using: SymmetricKey(data: keyData))
        else { return nil }
        return plain
    }

    /// Shows this notice in `content`, the relay's placeholder alert: its title,
    /// its subtitle when it carries a non-empty one (otherwise the subtitle is left
    /// as it was, which is what a notice from an older gateway has always done),
    /// its body, one thread per session, how strongly it interrupts, and the path a
    /// tap opens. The thread, the tag and the Gateway's time ride in `userInfo` too,
    /// which is what a withdrawal is matched against (`Withdrawals.delivered`).
    func show(in content: UNMutableNotificationContent) {
        content.title = title
        if let subtitle, !subtitle.isEmpty { content.subtitle = subtitle }
        content.body = body
        // One thread per session (issue 212, rule 5): the extension replaces an
        // earlier alert in it, and the app clears it once the session is viewed.
        content.threadIdentifier = threadIdentifier
        // Approvals and questions block work, so they break through a Focus.
        content.interruptionLevel = timeSensitive ? .timeSensitive : .active
        content.userInfo["path"] = path
        content.userInfo["tag"] = tag
        content.userInfo["thread"] = threadIdentifier
        if let at { content.userInfo["at"] = at }
    }

    /// The thread this notice belongs to (`Attention.thread`).
    var threadIdentifier: String {
        Attention.thread(named: thread, sessionKey: sessionKey, category: category)
    }

    /// Whether this notice is time-sensitive (`Attention.isTimeSensitive`).
    var timeSensitive: Bool {
        Attention.isTimeSensitive(interruption: interruption, category: category)
    }

    static func base64url(_ text: String) -> Data? {
        var standard = text.replacingOccurrences(of: "-", with: "+").replacingOccurrences(of: "_", with: "/")
        while standard.count % 4 != 0 { standard += "=" }
        return Data(base64Encoded: standard)
    }
}

/// A clear notice: `{ v: 1, kind: "clear", thread }`, sealed exactly as an alert is.
///
/// The Gateway sends one when a thread's session was viewed elsewhere, to a phone that
/// asked for them (`Attention.acceptsClear`), and the relay delivers it as a silent
/// background push, so the app tells it from an alert only by what the bytes open to.
/// `core/fixtures/push-clear.json` holds the cases this and the JavaScript test open.
enum SealedClear {
    private struct Notice: Decodable {
        let v: Int
        let kind: String
        let thread: String?
    }

    /// The thread `sealed` clears, or nil when it is not a clear this build reads.
    static func thread(_ sealed: String, key: String) -> String? {
        guard let plain = SealedNotice.plaintext(sealed, key: key),
              let notice = try? JSONDecoder().decode(Notice.self, from: plain),
              notice.v == 1, notice.kind == "clear",
              let thread = notice.thread, !thread.isEmpty
        else { return nil }
        return thread
    }
}

/// The phone's push key: 32 random bytes, base64url, made once and kept in the
/// Keychain group the app shares with its notification service extension, so the
/// extension can open a notice. Readable after the first unlock, because a push
/// arrives while the phone is locked.
enum PushKey {
    static let account = "push.key"

    static func read(service: String) -> String? {
        let query: [String: Any] = [
            kSecClass as String: kSecClassGenericPassword,
            kSecAttrService as String: service,
            kSecAttrAccount as String: account,
            kSecReturnData as String: true,
            kSecMatchLimit as String: kSecMatchLimitOne,
        ]
        var item: CFTypeRef?
        guard SecItemCopyMatching(query as CFDictionary, &item) == errSecSuccess,
              let data = item as? Data,
              let value = String(data: data, encoding: .utf8),
              !value.isEmpty
        else { return nil }
        return value
    }

    /// The existing key, or a new one stored for next time; nil if the Keychain refuses.
    static func readOrCreate(service: String) -> String? {
        if let existing = read(service: service) { return existing }
        var bytes = [UInt8](repeating: 0, count: 32)
        guard SecRandomCopyBytes(kSecRandomDefault, bytes.count, &bytes) == errSecSuccess else { return nil }
        let value = Data(bytes).base64EncodedString()
            .replacingOccurrences(of: "+", with: "-")
            .replacingOccurrences(of: "/", with: "_")
            .replacingOccurrences(of: "=", with: "")
        let item: [String: Any] = [
            kSecClass as String: kSecClassGenericPassword,
            kSecAttrService as String: service,
            kSecAttrAccount as String: account,
            kSecValueData as String: Data(value.utf8),
            kSecAttrAccessible as String: kSecAttrAccessibleAfterFirstUnlockThisDeviceOnly,
        ]
        return SecItemAdd(item as CFDictionary, nil) == errSecSuccess ? value : nil
    }
}
