---
summary: "Chela is the client for Núcleo: the way you talk to your gateway, on desktop, iPhone, Android and the web."
title: "Chela"
---

# Chela

If Núcleo is the nucleus of the system, Chela is how you talk to it. It is the Control UI as an app of its own, on every device you use, with the gateway's token kept for you so you never paste one in.

| Platform | Status |
| --- | --- |
| macOS, Windows, Linux | Ships today. [Install](/chela/install#desktop) |
| iPhone | Delivered through TestFlight. [Install](/chela/install#iphone) |
| Android | In development. |
| Web | The Control UI in any browser, served by your gateway. |

Every platform shows the same pages from one shared core, so a feature lands everywhere at once, and Chela names itself first on the version surfaces, then the Núcleo gateway it is connected to.

## What it does

- Keeps a list of gateways and their tokens, encrypted on the device, and supplies the token on every connect.
- Trusts a self-signed gateway only on your explicit choice, pinned to that exact certificate for that host.
- On the desktop: a window of its own, a tray icon, close to tray, open at login and a global shortcut (`Cmd/Ctrl+Shift+O`).
- Updates itself on the desktop; on iPhone, TestFlight does.

Chela is a client only. It does not run a gateway or make the device a node.

## Next

- [Install Chela](/chela/install)
- [Connect and pair](/chela/pairing)
