# ANSH Windows PC Companion (v1.0.0)

Zero-dependency local Windows agent that gives **ANSH Android** full authenticated control over your PC over private Wi-Fi / LAN or Tailscale.

## Quick Start
1. Double-click **`start-pc-companion.bat`** (or run `node server.mjs` inside this folder).
2. Note the **PC IP** (e.g. `192.168.1.4`), **Port** (`8787`), and **6-digit Pairing PIN** shown in the console.
3. On your phone: open **ANSH → Home → PC & TV Devices → PC Companion Pairing**.
4. Enter IP, Port, and PIN → tap **`Pair PC`**.

## What You Can Control
- **Live PC Screen Preview** (tap directly on the screenshot to remote-click!)
- **Apps**: Chrome, Edge, VS Code, Notepad, Explorer, Calculator, Task Manager, Settings, Spotify, Discord, WhatsApp, Paint, CMD, PowerShell
- **Web / YouTube URLs**
- **Volume** (exact %, up, down, mute) & **Media** (Play/Pause, Next, Previous, Stop)
- **Keyboard shortcuts & Unicode typing** (works with Hindi/Hinglish/English)
- **Mouse move, click, right-click, double-click, scroll**
- **Power**: Lock, Sleep, Restart, Shutdown (confirmation prompted on phone)
- **Voice commands**: *"Ansh, PC par Chrome kholo"*, *"PC screen dikhao"*, *"PC volume 50% karo"*, *"PC lock karo"*

## Security
- Only accepts **private LAN (`10.x`, `172.16-31.x`, `192.168.x`), loopback, or Tailscale (`100.64.0.0/10`)** clients.
- 6-digit pairing PIN with brute-force lockout (5 attempts / 60s).
- Pairing tokens are stored **SHA-256 hashed** in `.state.json` on PC and **Android Keystore encrypted** on phone.
- **Zero raw shell access** — strictly allowlisted actions with environment-variable input passing (no injection).
- Delete `pc-companion/.state.json` and restart to revoke all paired phones instantly.

> **Firewall tip:** If your phone can't reach port `8787` on the first run, click **Allow** on the Windows Firewall prompt for **Private networks**.
