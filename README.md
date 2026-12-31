# Núcleo

Native clients for the [OpenClaw](https://github.com/openclaw/openclaw) Control
UI. **One project, one shared core, one interface per form factor.**

**Installing and using the app** is documented with the gateway it talks to, in
Núcleo's docs: [the Núcleo app](https://nucleo.azuretek.com/clients), with
[install](https://nucleo.azuretek.com/clients/install) and
[connect and pair](https://nucleo.azuretek.com/clients/pairing). This repository
holds the code and how it is built and released.

| Tree | What it is |
|---|---|
| [`core/`](core/) | The platform-agnostic rules both interfaces share: gateway config model, token handoff, connection state, loading progress, notices, the release primitives, and the app's own pages. No Electron, no SwiftUI. |
| [`desktop/`](desktop/) | The desktop interface (`nucleo-desktop`), an Electron app for macOS, Windows and Linux. Ships today. |
| [`mobile/`](mobile/) | The iOS interface (`nucleo-mobile`), native SwiftUI. Distributed through our own releases. |
| [`docs/`](docs/) | The shared documentation: how the trees fit together, how a release works, and what runs where. |

These are not separate projects that happen to share code. The interfaces differ
in how they present things and in what the platform makes possible, and
everything else has one owner: it lives in core, or in a spec that both sides
import or mirror, or in a shared script both workflows call.

## Working on it

The repo root is a real workspace root: `core` and `desktop` are its pnpm
workspace members, `pnpm-lock.yaml` is the one lockfile, and the root scripts fan
out to every platform. `mobile` is Swift and keeps its own tooling, reached
through `scripts/mobile.mjs`, so no platform's directory is the root.

```sh
pnpm install     # the workspace install, at the root, once
pnpm run lint    # ESLint over core + desktop, SwiftLint over mobile
pnpm run test    # every platform's tests, through the root fan-out
pnpm run build   # each platform's build
```

The local git hooks (`.githooks`) run root scripts too: a commit measures the
rendered pages, a push runs the desktop suite and boots the app. Install them with
`npm run hooks:install`; CI is still the gate that cannot be skipped.

## Start here

- **Using or building the desktop app:** [`desktop/README.md`](desktop/README.md).
- **Building the iOS client:** [`mobile/README.md`](mobile/README.md).
- **How the shared rules work and how to change one:** [`core/README.md`](core/README.md).
- **How a build becomes a release:** [`docs/RELEASE.md`](docs/RELEASE.md).
- **What to run before pushing:** [`docs/TESTING.md`](docs/TESTING.md).
- **Where something belongs:** [`docs/DESIGN.md`](docs/DESIGN.md).

## Why a shared core

The interfaces must behave identically where it counts: how a token is handed to
the Control UI, what a connection failure says, how the loading bar moves, which
certificate is trusted, what a release must contain. Those rules live once in
`core/` and both interfaces consume them, so a change is made in one place
and cannot drift. `core/fixtures/` pins that behaviour as input/output pairs
each side's tests reproduce, which is what turns "should match" into "does match".

## Status and licence

A personal project, shared because it might be useful, not a product. No support
commitment, no release schedule.

**Not affiliated with the OpenClaw project.** These are independent clients for
its Control UI.

MIT, see [LICENSE](LICENSE).
