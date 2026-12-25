---
summary: "Install Chela on macOS, Windows, Linux or iPhone."
title: "Install Chela"
---

# Install Chela

## Desktop

Take the installer for your platform from [Chela's releases](https://github.com/azuretek/chela/releases):

- **macOS**: open the `.dmg` and drag Chela to Applications. Releases are signed and notarized, so it opens without a warning.
- **Windows**: run `chela-desktop-Setup-<version>-<arch>.exe`. It installs for you only and needs no admin. Windows builds are not signed yet, so SmartScreen warns: choose *More info*, then *Run anyway*.
- **Linux**: `chmod +x` the `.AppImage` and run it; there is nothing to install. Keep it somewhere writable, because an update replaces that file in place.

Updates install by themselves unless you turn that off in Settings; Chela still tells you when a release exists.

Where Chela keeps its data:

| Platform | Folder |
| --- | --- |
| macOS | `~/Library/Application Support/Chela/` |
| Windows | `%APPDATA%\Chela\` |
| Linux | `~/.config/Chela/` |

`config.json` holds your gateways and preferences and no secrets. Tokens are in `credentials.json`, encrypted with the operating system's key store.

## iPhone

Chela for iPhone is delivered through TestFlight. To be added as a tester, [ask on Chela's issues](https://github.com/azuretek/chela/issues).

## Android

Chela for Android is in development.

## Next

[Connect and pair](/chela/pairing).
