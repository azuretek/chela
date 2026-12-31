---
summary: "Install Núcleo on macOS, Windows, Linux or iPhone."
title: "Install Núcleo"
---

# Install Núcleo

## Desktop

Take the installer for your platform from [Núcleo's releases](https://github.com/azuretek/nucleo-client/releases):

- **macOS**: open the `.dmg` and drag Núcleo to Applications. Releases are signed and notarized, so it opens without a warning.
- **Windows**: run `nucleo-desktop-Setup-<version>-<arch>.exe`. It installs for you only and needs no admin. Windows builds are not signed yet, so SmartScreen warns: choose *More info*, then *Run anyway*.
- **Linux**: `chmod +x` the `.AppImage` and run it; there is nothing to install. Keep it somewhere writable, because an update replaces that file in place.

Updates install by themselves unless you turn that off in Settings; Núcleo still tells you when a release exists.

Where Núcleo keeps its data:

| Platform | Folder |
| --- | --- |
| macOS | `~/Library/Application Support/Núcleo/` |
| Windows | `%APPDATA%\Núcleo\` |
| Linux | `~/.config/Núcleo/` |

`config.json` holds your gateways and preferences and no secrets. Tokens are in `credentials.json`, encrypted with the operating system's key store.

## iPhone

Núcleo for iPhone is delivered through TestFlight. To be added as a tester, [ask on the client's issues](https://github.com/azuretek/nucleo-client/issues).

## Android

Núcleo for Android is in development.

## Next

[Connect and pair](/chela/pairing).
