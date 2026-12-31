# Núcleo for Android (nucleo-android)

The native Android shell for the OpenClaw Control UI: a Kotlin app hosting
core's own pages in a `WebView`, with the shared rules carried rather than
ported, the gateway token in the Android Keystore, and a host bridge that answers
the same command vocabulary the desktop and iOS clients answer.

Status: **in development**. This directory is the shell, its pipeline and a
debug APK that builds and boots. The design and the phased plan live in the
Projects database, and this directory fills in as the phases land.

## Why a shell and not a port

The desktop client is Electron, which cannot be cross compiled to Android: there
is no Android target and the architecture has no path there. Android is therefore
a third interface, not a build flag.

What this tree does NOT reimplement, because `core/` already owns it:

- **The pages themselves.** `core/ui/settings.html`, `about.html`, `pairing.html`,
  `loading.html` and their stylesheets and scripts are copied into the APK's
  assets by the build, so the shipped page IS the repository's page. One
  implementation of every surface, rendered by three clients.
- **The specs.** `core/spec/*.json` is bundled and read at runtime through one
  loader, `BundledSpec`. Nothing is mirrored into Kotlin constants, which is the
  rule `core/test/specs.test.js` enforces with an empty `MIRRORED` map: a Kotlin
  copy of a script would be a second copy of the program in another language.
- **The fixtures.** `core/fixtures/*.json` ships with the app so the parity tests
  on this side run against the same golden pairs as the other two clients.

What is native, because it has no cross-platform form:

- The web view host (`WebView` and a `WebViewAssetLoader` instead of a
  `WKWebView` or an Electron `WebContentsView`).
- Per-gateway secrets in the Android Keystore, write-only from the page.
- The one host bridge, reached over a `JavascriptInterface`.

## The asset layout is core's own, deliberately

The copied tree keeps `ui/` and `spec/` as siblings, because
`core/ui/motion.js` imports `../spec/tokens.json`. A flatter layout would break
that import with no error anywhere, which is the class of fault this repository
keeps paying for.

## Building

From the repo root, the same three verbs every platform answers:

```
node scripts/android.mjs build    # :app:assembleDebug
node scripts/android.mjs test     # the JVM unit tests, including the parity suite
node scripts/android.mjs lint     # the Gradle lint task
```

They are reached from the root fan out too, so `pnpm run lint`, `pnpm run test`
and `pnpm run build` all include Android.

**On a host with no Android SDK the leg SKIPS BY NAME rather than failing**,
because most of our hosts have none and a checkout with no Java has no business
failing a platform it cannot touch. The reason is printed, so a green root script
cannot hide a platform that was never exercised. Where the caller knows the tools
must be present, `CHELA_REQUIRE_ANDROID_TOOLS=1` turns that skip into a failure:
the CI job sets it, so a missing SDK there is a broken job rather than a host
that cannot build for Android.

From this directory, Gradle directly:

```
./gradlew :app:assembleDebug
./gradlew :app:testDebugUnitTest
```

The wrapper is committed, so no Gradle install is required. The instrumented
tests need a running emulator or a device:

```
./gradlew :app:connectedDebugAndroidTest
```

## The pipeline

`.github/workflows/android.yml` is the Android half. On every pull request it
builds the debug app, boots it in an emulator, captures
`android/proof/android-boot.png` and runs the instrumented tests. A shell that
only compiles is not a shell that runs, so the boot is the acceptance rather than
the compile.

**It publishes nothing itself, on purpose.** The signed release APK is built by
`.github/workflows/android-release.yml`, which the desktop release run
(`release.yml`) calls once per shipping commit, and it goes onto the same GitHub
Release as the desktop installers, with a manifest naming its size, SHA-256 and
signer. The signer is read back out of the APK with `apksigner` and the job fails
unless it is the keystore's certificate. Both publishing pipelines wait on every
job this one lists, and so does the pull-request merge gate, so a red Android leg
holds back every release and every merge. The rule is
`.github/workflows/CONVENTIONS.md`; signing, the version code and the manifest are
in `docs/RELEASE.md`.

The application id is `com.azuretek.claw.android` and never changes, because
Android ties an installed app's updates to it and to the signing certificate.

## Settings, and pointing the app at a gateway

With nothing configured, the screen is the shared Settings page
(`core/ui/settings.html`), the same file the desktop and the iPhone load, answered by
`SettingsHost` over `window.clawSettings`. Which tabs and commands this client has is
`core/spec/settings.json`'s `android` entry: the gateways tab in full (the list, add,
edit, remove, Test connection, Connect, and the token and password), and the way to
the Control UI's own settings and to About. Everything else is absent there with its
reason. The list is `GatewayStore` (SharedPreferences, with the rules in
`ConfigModel`, the port of `core/config-model.js`), and each gateway's token and
password are kept against its id in the Keystore; the page can set or clear one and
learn whether it exists, never read it back.

Over the gateway page, Settings opens from the page's own App settings control (the
injected affordance, this app's one way in), and on its own when a signed-in session is
revoked, on the gateways tab, where the row says the device needs approval.

## Notices

Conditions that stay until they are fixed go on the bar: the desktop's own banner and
sweep pages (`core/ui/banner.html`, `core/ui/sweep.html`), hosted by `NoticeLayer` over
every other surface and handed `core/spec/banner.json`'s page half. The store is
`NoticeStore`, the port of `core/notices.js`. A gateway that cannot be reached raises
the connection notice (`failureNotice` in `core/connection.js`), whose Open Settings
opens Settings, and a load that arrives clears it. A build that keeps failing to start
says so (`BootstrapHealth`, the port of `core/bootstrap-health.js`): the app writes a
boot-attempt marker before it builds its screen and clears it once a page has loaded.
Android installs nothing lower than what is installed, so the notice tells the reader
to reinstall from the release page rather than offering a rollback.

## Signing in

With an active gateway that holds a credential, the screen is `GatewaySession`: the Control UI in a
`WebView` under the shared loading cover (`core/ui/loading.html`), with the
pairing screen over both while the device waits for approval. The order is the
other clients':

1. **The address is identified before a web view points at it.** `GatewayProbe`
   asks for the document and the health marker, and `GatewayIdentity` reads the
   answer by `core/spec/gateway-identity.json`. Anything that is not an OpenClaw
   gateway lands on the cover's Try again, with nothing loaded.
2. **The shared scripts go in at document start**, each one read from its spec
   through `BundledSpec` and installed as the file holds it: the client identity,
   the token on `window.__OPENCLAW_NATIVE_CONTROL_AUTH__` (`NativeControlAuth`, the
   token read from the Keystore at connect time), the device identity's seed and
   capture (`DeviceIdentity`, persisted in the Keystore), the pairing observer
   (`Pairing`) and the login gate's watcher (`LoginGateConnect`). Those scripts post
   to `window.webkit.messageHandlers`, which Android does not have, so
   `GatewayTransport` defines exactly those handlers over one door restricted to the
   gateway's origin, the way the desktop defines its transport.
3. **The gateway's own address is loaded**, with no token on it. Only a debug run
   seeded with a setup code carries `#bootstrapToken=` (`GatewayUrl`).
4. **What the page reports decides the screen.** The cover comes down once the
   page's session socket has opened and stayed open for the pairing settle window. A
   pairing close raises the pairing screen with the exact approve command and runs
   the reconnect cadence underneath it until an approval lands. The page's own login
   gate is never the surface: it holds the cover and lands it on Try again.

The page carries the rest of what the other clients install on it, each from its spec:
the app frame inset, the reconnect-resume shim, the outbox reconcile and the App
settings control. The wake rule (`core/spec/wake.json`) is told when the app leaves and
comes back to the front and when the network goes and returns, and a reconnect it asks
for makes the page's own transport recheck its socket without replacing the document.

A DEBUG build may also be launched pointed at a gateway (`claw-gateway-url`,
`claw-seed-token`, `claw-seed-bootstrap-token`), which is the seam most instrumented
tests use; such a run keeps its list in memory, and a release build ignores the extras.

A Keystore key is removed with the app, so the persisted device identity survives the
web view's storage being cleared and an in-place update, but not an uninstall, where
the iPhone's Keychain item does survive.

## Updating in the app

About opens over Settings from its own About link, and `AboutHost` answers the shared About page's
`window.clawDesktop` door. `ApkUpdater` (`ApkUpdate.kt`) reads the releases feed
at launch in a release build and on Check for updates, offers a newer build in a
dialog, and on Update downloads the release's manifest and APK, verifies them
(`ApkVerify`: the manifest rule is `androidManifestProblem()` in
`core/release.js`, the size and SHA-256 against the manifest, and the signer
against both the manifest and this app's own signature), and hands the APK to
`PackageInstaller`. The `REQUEST_INSTALL_PACKAGES` permission is declared, and
Android's per-app "install unknown apps" setting is opened, with the reason, only
when a verified update is ready to install. Progress and every refusal land on
About's status line. A debug build checks only when asked, so a test run never
meets an offer.

`ReleasesParityTest` holds the feed reading to `core/fixtures/feed.json` and
`core/fixtures/version.json`; `ApkVerifyParityTest` holds the manifest rule to
`core/fixtures/release.json`.

A local `assembleRelease` without the keystore variables produces an unsigned APK
(`app-release-unsigned.apk`), which is the expected result on any host but CI.

## Notifications

Attention notifications (an approval waiting, a question, an agent's reply) reach
Android the way they reach the iPhone, through the same push relay (#205):

- **Registration.** `Push` (`Push.kt`) configures Firebase from four build settings
  that `app/build.gradle.kts` reads out of `google-services.json`: the file at the
  path in `CHELA_GOOGLE_SERVICES_JSON` (the release writes it from that secret), or
  `app/google-services.json` for a local build. Neither is committed, and a build
  without one runs without push. The device's 32-byte key is made once and kept in
  the Keystore-backed `SecureStore`. The hosted Control UI asks for both through
  `window.openclawShell.pushRegistration()` (`PushBridge`, over the gateway
  transport's door, which only the gateway's origin can reach) and registers them
  with `push.native.register`, platform `android`. Android 13 and later ask the
  person once, the first time the page registers. The registration also names the
  app as `client` (its id, product and version, `ClientIdentity.registrationClient`),
  which a gateway keeps for its Devices list ("Núcleo app 0.0.1-dev.450 on ..."); a
  gateway whose Control UI does not read it drops it in the page and registers the
  phone as before. `PushRegistrationParityTest` holds it to
  `core/fixtures/push-registration.json`.
- **Opening a notice.** `PushService` receives the relay's data message and opens the
  sealed notice with `SealedNotice.open`, the AES-GCM rule `SealedNoticeParityTest`
  holds to `core/fixtures/push-notice.json`.
- **Per session (#212).** `Notifier` posts nothing while the app is in front, holds
  one notification per session thread under the thread as its tag (a new alert for a
  session replaces the last), posts each category on its own channel (approvals and
  questions on channels of high importance), and cancels a session's notification
  when the page reports it viewed: the shared observer in `core/spec/attention.json`
  reads the page's `push.presence.set` frame. `AttentionParityTest` holds the five
  rules to `core/fixtures/attention.json`, and `AttentionNotificationTest` posts,
  replaces and cancels real notifications on a device.
- **A tap** opens the app on the exact item: the page takes the path with
  `takeAttentionPath()`. Leaving the screen dispatches `openclaw:shell-visibility`
  with `visible: false`, so the page reports itself hidden and the gateway notifies.
- **Settings, Notifications** shows the push row (`PushStatus`), with the way to
  Android's notification settings when they are off.
- **Clear notices** are asked for (`acceptsClear` in `core/spec/attention.json`): the
  shared observer adds `accepts: ["clear"]` to the page's registration, the relay
  sends a clear as a data-only message, and `Notifier.receive` cancels that thread's
  notification (`PushClearParityTest` holds it to `core/fixtures/push-clear.json`).
- **A dropped clear is caught up**: on resume, on a page load, when the page's socket
  connects or the page becomes visible, and when any push arrives, the page is asked to
  call `attention.withdrawals.since` with the cursor stored for the gateway's origin
  (`Withdrawals.kt`), one call in flight at a time with one rerun queued. The answer
  cancels the notifications whose thread or notice tag was withdrawn and that the Gateway
  sent no later than the withdrawal (the notice's `at`, kept in the notification's
  extras; one without it counts as earlier), so a newer alert in the same thread stays.
  The cursor is stored once the page is applied, with who it was issued for, and the page
  is asked again while there is more; an answer for another signed-in profile replaces
  or clears it. A gateway without the method is asked once per process
  (`WithdrawalsParityTest` holds it to `core/fixtures/withdrawals.json`).

## Where Android runs

CI runs the emulator on a standard GitHub Linux runner, which carries the
virtualization it needs. **No household host has an Android toolchain**, so this
workflow is the gate rather than a fallback for one, and a local build loop is a
host to be provisioned before it can be promised.

## Layout

| Path | What it is |
|---|---|
| `app/` | The app module: the activity and its web view host, the host bridge, the Keystore store and the spec loader. |
| `app/src/test/` | JVM unit tests, including the parity suite against `core/fixtures/`. |
| `app/src/androidTest/` | Instrumented tests, run in the emulator: Settings, sign-in, pairing, the login gate, the device identity and the hosted page's scripts, against a gateway the test serves itself on the loopback address. |
| `app/src/debug/` | The debug build's loopback cleartext exception, which those tests need and a release build does not carry. |
| `scripts/boot-proof.sh` | The capture the pipeline runs: build, install, launch, screenshot. |
| `gradlew`, `gradle/wrapper/` | The wrapper a builder needs, so no Gradle install is required. |
