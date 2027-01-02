import crypto from "node:crypto";
import fs from "node:fs";
import http from "node:http";
import os from "node:os";
import path from "node:path";
import { spawn } from "node:child_process";
import { fileURLToPath } from "node:url";

const __dirname = path.dirname(fileURLToPath(import.meta.url));
const PORT = Number(process.env.ANSH_PC_PORT || 8787);
const BIND_HOST = process.env.ANSH_PC_BIND || "0.0.0.0";
const STATE_PATH = path.join(__dirname, ".state.json");
const MAX_BODY_BYTES = 16 * 1024;
const IS_WIN = process.platform === "win32";

function hashSecret(val) {
  return crypto.createHash("sha256").update(String(val)).digest("hex");
}

function safeEqualHex(a, b) {
  const ba = Buffer.from(String(a || ""), "hex");
  const bb = Buffer.from(String(b || ""), "hex");
  if (ba.length === 0 || ba.length !== bb.length) return false;
  return crypto.timingSafeEqual(ba, bb);
}

function loadState() {
  try {
    const parsed = JSON.parse(fs.readFileSync(STATE_PATH, "utf8"));
    return {
      tokens: Array.isArray(parsed.tokens) ? parsed.tokens : [],
    };
  } catch {
    return { tokens: [] };
  }
}

function saveState(state) {
  fs.writeFileSync(STATE_PATH, JSON.stringify(state, null, 2), { mode: 0o600 });
}

const state = loadState();
const pairingPin =
  /^\d{6}$/.test(process.env.ANSH_PAIR_PIN || "")
    ? process.env.ANSH_PAIR_PIN
    : String(crypto.randomInt(100000, 1000000));
const pairingPinHash = hashSecret(pairingPin);

const pairFailures = new Map(); // ip -> { count, resetAt }

export function isAllowedClientIp(rawAddr) {
  const ip = String(rawAddr || "").trim().replace(/^::ffff:/i, "");
  if (ip === "::1" || ip === "127.0.0.1") return true;
  const parts = ip.split(".").map((n) => Number(n));
  if (parts.length !== 4 || parts.some((n) => !Number.isInteger(n) || n < 0 || n > 255)) return false;
  const [a, b] = parts;
  if (a === 10) return true;
  if (a === 192 && b === 168) return true;
  if (a === 172 && b >= 16 && b <= 31) return true;
  // Tailscale CGNAT range 100.64.0.0/10
  if (a === 100 && b >= 64 && b <= 127) return true;
  return false;
}

function getLanIps() {
  const out = [];
  const ifaces = os.networkInterfaces();
  for (const entries of Object.values(ifaces)) {
    for (const info of entries || []) {
      if (info.family === "IPv4" && !info.internal) {
        out.push(info.address);
      }
    }
  }
  return out;
}

function runPowerShell(script, envVars = {}, timeoutMs = 15000) {
  return new Promise((resolve, reject) => {
    if (!IS_WIN) {
      reject(new Error("Windows PowerShell is only available on Windows."));
      return;
    }
    const encoded = Buffer.from(script, "utf16le").toString("base64");
    const child = spawn(
      "powershell.exe",
      ["-NoProfile", "-NonInteractive", "-ExecutionPolicy", "Bypass", "-EncodedCommand", encoded],
      {
        env: { ...process.env, ...envVars },
        windowsHide: true,
        stdio: ["ignore", "pipe", "pipe"],
      },
    );
    let stdout = "";
    let stderr = "";
    const timer = setTimeout(() => {
      try {
        child.kill("SIGKILL");
      } catch {}
      reject(new Error("PC command timed out."));
    }, timeoutMs);
    child.stdout.on("data", (d) => {
      if (stdout.length < 4 * 1024 * 1024) stdout += d.toString("utf8");
    });
    child.stderr.on("data", (d) => {
      if (stderr.length < 64 * 1024) stderr += d.toString("utf8");
    });
    child.on("error", (err) => {
      clearTimeout(timer);
      reject(err);
    });
    child.on("close", (code) => {
      clearTimeout(timer);
      if (code === 0) resolve(stdout.trim());
      else reject(new Error(stderr.trim() || `PowerShell exited with code ${code}`));
    });
  });
}

function sendJson(res, status, data) {
  const body = JSON.stringify(data);
  res.writeHead(status, {
    "Content-Type": "application/json; charset=utf-8",
    "Content-Length": Buffer.byteLength(body),
    "Cache-Control": "no-store",
    "X-Content-Type-Options": "nosniff",
  });
  res.end(body);
}

function readJsonBody(req) {
  return new Promise((resolve, reject) => {
    let size = 0;
    const chunks = [];
    req.on("data", (chunk) => {
      size += chunk.length;
      if (size > MAX_BODY_BYTES) {
        reject(Object.assign(new Error("Request body too large."), { status: 413 }));
        req.destroy();
        return;
      }
      chunks.push(chunk);
    });
    req.on("end", () => {
      if (chunks.length === 0) return resolve({});
      try {
        resolve(JSON.parse(Buffer.concat(chunks).toString("utf8")));
      } catch {
        reject(Object.assign(new Error("Invalid JSON body."), { status: 400 }));
      }
    });
    req.on("error", reject);
  });
}

function isAuthorized(req) {
  const header = String(req.headers.authorization || "");
  if (!header.toLowerCase().startsWith("bearer ")) return false;
  const token = header.slice(7).trim();
  if (token.length < 32) return false;
  const h = hashSecret(token);
  return state.tokens.some((entry) => safeEqualHex(entry.hash, h));
}

const APP_MAP = {
  chrome: `Start-Process chrome.exe`,
  edge: `Start-Process msedge.exe`,
  vscode: `Start-Process code`,
  notepad: `Start-Process notepad.exe`,
  explorer: `Start-Process explorer.exe`,
  calc: `Start-Process calc.exe`,
  taskmgr: `Start-Process taskmgr.exe`,
  settings: `Start-Process ms-settings:`,
  spotify: `Start-Process spotify:`,
  discord: `Start-Process "$env:LOCALAPPDATA\\Discord\\Update.exe" -ArgumentList "--processStart Discord.exe"`,
  whatsapp: `Start-Process "whatsapp:"`,
  paint: `Start-Process mspaint.exe`,
  cmd: `Start-Process cmd.exe`,
  powershell: `Start-Process powershell.exe`,
};

const KEY_MAP = {
  enter: "{ENTER}",
  space: " ",
  escape: "{ESC}",
  esc: "{ESC}",
  backspace: "{BACKSPACE}",
  tab: "{TAB}",
  alt_tab: "%{TAB}",
  ctrl_w: "^w",
  ctrl_t: "^t",
  ctrl_l: "^l",
  ctrl_c: "^c",
  ctrl_v: "^v",
  ctrl_z: "^z",
  ctrl_s: "^s",
  arrow_up: "{UP}",
  arrow_down: "{DOWN}",
  arrow_left: "{LEFT}",
  arrow_right: "{RIGHT}",
  page_up: "{PGUP}",
  page_down: "{PGDN}",
  f5: "{F5}",
  f11: "{F11}",
};

const MEDIA_VK = {
  play_pause: 0xb3,
  next: 0xb0,
  previous: 0xb1,
  stop: 0xb2,
  vol_up: 0xaf,
  vol_down: 0xae,
  mute: 0xad,
};

async function sendVirtualKey(vk, repeats = 1) {
  const safeCount = Math.min(Math.max(1, Number(repeats) || 1), 25);
  const ps = `
Add-Type -TypeDefinition @"
using System.Runtime.InteropServices;
public class AnshKeys {
  [DllImport("user32.dll")] public static extern void keybd_event(byte bVk, byte bScan, uint dwFlags, int dwExtraInfo);
}
"@
for ($i = 0; $i -lt ${safeCount}; $i++) {
  [AnshKeys]::keybd_event(${vk}, 0, 0, 0)
  Start-Sleep -Milliseconds 15
  [AnshKeys]::keybd_event(${vk}, 0, 2, 0)
  Start-Sleep -Milliseconds 20
}
`;
  await runPowerShell(ps);
}

async function setExactVolumePercent(pct) {
  const clamped = Math.min(100, Math.max(0, Math.round(Number(pct) || 0)));
  const scalar = (clamped / 100).toFixed(2);
  const ps = `
Add-Type -TypeDefinition @"
using System;
using System.Runtime.InteropServices;
[Guid("5CDF2C82-841E-4546-9722-0CF74078229A"), InterfaceType(ComInterfaceType.InterfaceIsIUnknown)]
interface IAudioEndpointVolume {
  int f0(); int f1(); int f2(); int f3();
  int SetMasterVolumeLevelScalar(float fLevel, Guid pguidEventContext);
  int f5();
  int GetMasterVolumeLevelScalar(out float pfLevel);
  int f7(); int f8(); int f9(); int f10(); int f11(); int f12(); int f13();
  int SetMute([MarshalAs(UnmanagedType.Bool)] bool bMute, Guid pguidEventContext);
}
[Guid("D666063F-1587-4E43-81F1-B948E807363F"), InterfaceType(ComInterfaceType.InterfaceIsIUnknown)]
interface IMMDevice {
  int Activate(ref Guid id, int clsCtx, int activationParams, out IAudioEndpointVolume aev);
}
[Guid("A95664D2-9614-4F35-A746-DE8DB63617E6"), InterfaceType(ComInterfaceType.InterfaceIsIUnknown)]
interface IMMDeviceEnumerator {
  int f0();
  int GetDefaultAudioEndpoint(int dataFlow, int role, out IMMDevice endpoint);
}
[ComImport, Guid("BCDE0395-E52F-467C-8E3D-C4579291692E")] class MMDeviceEnumeratorCom {}
public class AnshVol {
  public static void Set(float v) {
    var en = (IMMDeviceEnumerator)new MMDeviceEnumeratorCom();
    IMMDevice dev;
    en.GetDefaultAudioEndpoint(0, 1, out dev);
    Guid g = typeof(IAudioEndpointVolume).GUID;
    IAudioEndpointVolume vol;
    dev.Activate(ref g, 23, 0, out vol);
    vol.SetMute(false, Guid.Empty);
    vol.SetMasterVolumeLevelScalar(v, Guid.Empty);
  }
}
"@
[AnshVol]::Set(${scalar})
`;
  await runPowerShell(ps);
  return clamped;
}

async function readWindowsTelemetry() {
  if (!IS_WIN) {
    return { activeWindow: "", batteryPct: -1, charging: false, volumePct: -1 };
  }
  try {
    const ps = `
Add-Type -TypeDefinition @"
using System;
using System.Text;
using System.Runtime.InteropServices;
public class AnshWin {
  [DllImport("user32.dll")] public static extern IntPtr GetForegroundWindow();
  [DllImport("user32.dll", CharSet=CharSet.Unicode)] public static extern int GetWindowText(IntPtr h, StringBuilder s, int n);
}
[Guid("5CDF2C82-841E-4546-9722-0CF74078229A"), InterfaceType(ComInterfaceType.InterfaceIsIUnknown)]
interface IAudioEndpointVolumeR {
  int f0(); int f1(); int f2(); int f3();
  int SetMasterVolumeLevelScalar(float fLevel, Guid pguidEventContext);
  int f5();
  int GetMasterVolumeLevelScalar(out float pfLevel);
}
[Guid("D666063F-1587-4E43-81F1-B948E807363F"), InterfaceType(ComInterfaceType.InterfaceIsIUnknown)]
interface IMMDeviceR {
  int Activate(ref Guid id, int clsCtx, int activationParams, out IAudioEndpointVolumeR aev);
}
[Guid("A95664D2-9614-4F35-A746-DE8DB63617E6"), InterfaceType(ComInterfaceType.InterfaceIsIUnknown)]
interface IMMDeviceEnumeratorR {
  int f0();
  int GetDefaultAudioEndpoint(int dataFlow, int role, out IMMDeviceR endpoint);
}
[ComImport, Guid("BCDE0395-E52F-467C-8E3D-C4579291692E")] class MMDeviceEnumeratorComR {}
public class AnshVolRead {
  public static int Get() {
    try {
      var en = (IMMDeviceEnumeratorR)new MMDeviceEnumeratorComR();
      IMMDeviceR dev;
      en.GetDefaultAudioEndpoint(0, 1, out dev);
      Guid g = typeof(IAudioEndpointVolumeR).GUID;
      IAudioEndpointVolumeR vol;
      dev.Activate(ref g, 23, 0, out vol);
      float v;
      vol.GetMasterVolumeLevelScalar(out v);
      return (int)Math.Round(v * 100f);
    } catch { return -1; }
  }
}
"@
$h = [AnshWin]::GetForegroundWindow()
$sb = New-Object System.Text.StringBuilder 256
[void][AnshWin]::GetWindowText($h, $sb, 256)
$bat = Get-CimInstance Win32_Battery -ErrorAction SilentlyContinue | Select-Object -First 1
$obj = @{
  activeWindow = $sb.ToString()
  batteryPct = if ($bat) { [int]$bat.EstimatedChargeRemaining } else { -1 }
  charging = if ($bat) { ($bat.BatteryStatus -eq 2 -or $bat.BatteryStatus -eq 6 -or $bat.BatteryStatus -eq 7 -or $bat.BatteryStatus -eq 8 -or $bat.BatteryStatus -eq 9) } else { $false }
  volumePct = [AnshVolRead]::Get()
}
$obj | ConvertTo-Json -Compress
`;
    const raw = await runPowerShell(ps, {}, 8000);
    return JSON.parse(raw);
  } catch {
    return { activeWindow: "", batteryPct: -1, charging: false, volumePct: -1 };
  }
}

async function captureScreenJpeg() {
  const ps = `
Add-Type -TypeDefinition @"
using System.Runtime.InteropServices;
public class AnshDpi {
  [DllImport("user32.dll")] public static extern bool SetProcessDPIAware();
}
"@
[void][AnshDpi]::SetProcessDPIAware()
Add-Type -AssemblyName System.Windows.Forms
Add-Type -AssemblyName System.Drawing
$bounds = [System.Windows.Forms.Screen]::PrimaryScreen.Bounds
$bmp = New-Object System.Drawing.Bitmap $bounds.Width, $bounds.Height
$g = [System.Drawing.Graphics]::FromImage($bmp)
$g.CopyFromScreen($bounds.Location, [System.Drawing.Point]::Empty, $bounds.Size)
$g.Dispose()
$maxW = 1024
if ($bmp.Width -gt $maxW) {
  $scale = $maxW / [double]$bmp.Width
  $h = [int]([double]$bmp.Height * $scale)
  $resized = New-Object System.Drawing.Bitmap $maxW, $h
  $rg = [System.Drawing.Graphics]::FromImage($resized)
  $rg.InterpolationMode = [System.Drawing.Drawing2D.InterpolationMode]::HighQualityBicubic
  $rg.DrawImage($bmp, 0, 0, $maxW, $h)
  $rg.Dispose()
  $bmp.Dispose()
  $bmp = $resized
}
$codec = [System.Drawing.Imaging.ImageCodecInfo]::GetImageEncoders() | Where-Object { $_.MimeType -eq "image/jpeg" }
$ep = New-Object System.Drawing.Imaging.EncoderParameters 1
$ep.Param[0] = New-Object System.Drawing.Imaging.EncoderParameter([System.Drawing.Imaging.Encoder]::Quality, 62L)
$ms = New-Object System.IO.MemoryStream
$bmp.Save($ms, $codec, $ep)
$bmp.Dispose()
$ep.Dispose()
[Convert]::ToBase64String($ms.ToArray())
$ms.Dispose()
`;
  const b64 = await runPowerShell(ps, {}, 12000);
  return Buffer.from(b64, "base64");
}

function createServer() {
  return http.createServer(async (req, res) => {
    const clientIp = req.socket.remoteAddress || "";
    if (!isAllowedClientIp(clientIp)) {
      sendJson(res, 403, { ok: false, error: "Only private LAN, loopback, or Tailscale clients are allowed." });
      return;
    }

    const url = new URL(req.url || "/", `http://${req.headers.host || "localhost"}`);
    const p = url.pathname;
    const method = (req.method || "GET").toUpperCase();

    try {
      if (method === "GET" && p === "/api/ping") {
        sendJson(res, 200, {
          ok: true,
          name: os.hostname(),
          version: "1.0.0",
          pairedCount: state.tokens.length,
        });
        return;
      }

      if (method === "POST" && p === "/api/pair") {
        const now = Date.now();
        if (pairFailures.size > 100) {
          for (const [k, v] of pairFailures.entries()) {
            if (v.resetAt <= now) pairFailures.delete(k);
          }
        }
        const f = pairFailures.get(clientIp);
        if (f && f.resetAt > now && f.count >= 5) {
          sendJson(res, 429, { ok: false, error: "Too many wrong PIN attempts. Wait 60 seconds." });
          return;
        }
        const body = await readJsonBody(req);
        const pin = String(body.pin || "").trim();
        if (!/^\d{6}$/.test(pin) || !safeEqualHex(hashSecret(pin), pairingPinHash)) {
          const prev = f && f.resetAt > now ? f.count : 0;
          pairFailures.set(clientIp, { count: prev + 1, resetAt: now + 60_000 });
          sendJson(res, 401, { ok: false, error: "Wrong 6-digit pairing PIN. Check the PC Companion console window." });
          return;
        }
        pairFailures.delete(clientIp);
        const token = crypto.randomBytes(32).toString("hex");
        const deviceName = String(body.deviceName || "ANSH Android").slice(0, 60);
        state.tokens.push({ hash: hashSecret(token), deviceName, createdAt: new Date().toISOString() });
        if (state.tokens.length > 10) state.tokens.splice(0, state.tokens.length - 10);
        saveState(state);
        console.log(`[ANSH PC] Paired with "${deviceName}" from ${clientIp}`);
        sendJson(res, 200, {
          ok: true,
          token,
          name: os.hostname(),
          os: `${os.type()} ${os.release()}`,
          summary: `Paired with ${os.hostname()}.`,
        });
        return;
      }

      if (!isAuthorized(req)) {
        sendJson(res, 401, { ok: false, error: "Unauthorized. Pair your phone with the 6-digit PIN first." });
        return;
      }

      if (method === "GET" && p === "/api/status") {
        const extra = await readWindowsTelemetry();
        sendJson(res, 200, {
          ok: true,
          host: os.hostname(),
          user: os.userInfo().username,
          os: `${os.type()} ${os.release()}`,
          uptimeSec: Math.round(os.uptime()),
          cpuCount: os.cpus().length,
          ramFreeGb: Number((os.freemem() / 1024 ** 3).toFixed(1)),
          ramTotalGb: Number((os.totalmem() / 1024 ** 3).toFixed(1)),
          batteryPct: extra.batteryPct ?? -1,
          charging: Boolean(extra.charging),
          volumePct: extra.volumePct ?? -1,
          activeWindow: String(extra.activeWindow || ""),
          ips: getLanIps(),
        });
        return;
      }

      if (method === "GET" && p === "/api/screen") {
        const jpeg = await captureScreenJpeg();
        res.writeHead(200, {
          "Content-Type": "image/jpeg",
          "Content-Length": jpeg.length,
          "Cache-Control": "no-store",
        });
        res.end(jpeg);
        return;
      }

      if (method === "POST" && p === "/api/app") {
        const body = await readJsonBody(req);
        const appKey = String(body.app || "").trim().toLowerCase();
        const cmd = APP_MAP[appKey];
        if (!cmd) {
          sendJson(res, 400, {
            ok: false,
            error: `Unsupported app '${appKey}'. Allowed: ${Object.keys(APP_MAP).join(", ")}`,
          });
          return;
        }
        await runPowerShell(cmd);
        sendJson(res, 200, { ok: true, summary: `Opened ${appKey} on ${os.hostname()}.` });
        return;
      }

      if (method === "POST" && p === "/api/url") {
        const body = await readJsonBody(req);
        let raw = String(body.url || "").trim();
        if (!raw) {
          sendJson(res, 400, { ok: false, error: "URL is required." });
          return;
        }
        if (/^www\./i.test(raw)) raw = `https://${raw}`;
        let parsed;
        try {
          parsed = new URL(raw);
        } catch {
          sendJson(res, 400, { ok: false, error: "Invalid URL." });
          return;
        }
        if (parsed.protocol !== "https:" && parsed.protocol !== "http:") {
          sendJson(res, 400, { ok: false, error: "Only http:// and https:// URLs are allowed." });
          return;
        }
        await runPowerShell(`Start-Process -FilePath $env:ANSH_TARGET_URL`, { ANSH_TARGET_URL: parsed.toString() });
        sendJson(res, 200, { ok: true, summary: `Opened ${parsed.hostname} on ${os.hostname()}.` });
        return;
      }

      if (method === "POST" && p === "/api/volume") {
        const body = await readJsonBody(req);
        const action = String(body.action || "").trim().toLowerCase();
        if (action === "set") {
          const pct = await setExactVolumePercent(body.value);
          sendJson(res, 200, { ok: true, summary: `PC volume set to ${pct}%.` });
        } else if (action === "up") {
          await sendVirtualKey(MEDIA_VK.vol_up, body.value || 4);
          sendJson(res, 200, { ok: true, summary: "PC volume raised." });
        } else if (action === "down") {
          await sendVirtualKey(MEDIA_VK.vol_down, body.value || 4);
          sendJson(res, 200, { ok: true, summary: "PC volume lowered." });
        } else if (action === "mute") {
          await sendVirtualKey(MEDIA_VK.mute, 1);
          sendJson(res, 200, { ok: true, summary: "Toggled PC mute." });
        } else {
          sendJson(res, 400, { ok: false, error: "Volume action must be up, down, mute, or set." });
        }
        return;
      }

      if (method === "POST" && p === "/api/media") {
        const body = await readJsonBody(req);
        const action = String(body.action || "").trim().toLowerCase();
        const vk = MEDIA_VK[action];
        if (!vk || action.startsWith("vol_") || action === "mute") {
          sendJson(res, 400, { ok: false, error: "Media action must be play_pause, next, previous, or stop." });
          return;
        }
        await sendVirtualKey(vk, 1);
        sendJson(res, 200, { ok: true, summary: `PC media: ${action.replace("_", " ")}.` });
        return;
      }

      if (method === "POST" && p === "/api/key") {
        const body = await readJsonBody(req);
        const key = String(body.key || "").trim().toLowerCase();
        if (key === "win_d") {
          await runPowerShell(`(New-Object -ComObject Shell.Application).MinimizeAll()`);
          sendJson(res, 200, { ok: true, summary: "Minimized all windows (Win+D)." });
          return;
        }
        const seq = KEY_MAP[key];
        if (!seq) {
          sendJson(res, 400, { ok: false, error: `Unsupported key '${key}'.` });
          return;
        }
        await runPowerShell(
          `$w = New-Object -ComObject WScript.Shell; $w.SendKeys($env:ANSH_KEY_SEQ)`,
          { ANSH_KEY_SEQ: seq },
        );
        sendJson(res, 200, { ok: true, summary: `Pressed ${key} on ${os.hostname()}.` });
        return;
      }

      if (method === "POST" && p === "/api/type") {
        const body = await readJsonBody(req);
        const text = String(body.text || "");
        if (!text || text.length > 500) {
          sendJson(res, 400, { ok: false, error: "Text must be 1–500 characters." });
          return;
        }
        await runPowerShell(
          `$prev = $null; try { $prev = Get-Clipboard -Raw -ErrorAction SilentlyContinue } catch {}; ` +
            `try { Set-Clipboard -Value $env:ANSH_TYPE_TEXT; Start-Sleep -Milliseconds 45; (New-Object -ComObject WScript.Shell).SendKeys('^v'); Start-Sleep -Milliseconds 120 } ` +
            `finally { if ($null -ne $prev) { try { Set-Clipboard -Value $prev } catch {} } }`,
          { ANSH_TYPE_TEXT: text },
        );
        sendJson(res, 200, { ok: true, summary: `Typed ${text.length} chars on ${os.hostname()}.` });
        return;
      }

      if (method === "POST" && p === "/api/mouse") {
        const body = await readJsonBody(req);
        const action = String(body.action || "click").trim().toLowerCase();
        const rawNx = Number(body.nx ?? 0.5);
        const rawNy = Number(body.ny ?? 0.5);
        const rawDelta = Number(body.delta ?? -360);
        if (!Number.isFinite(rawNx) || !Number.isFinite(rawNy) || !Number.isFinite(rawDelta)) {
          sendJson(res, 400, { ok: false, error: "Invalid numeric mouse coordinates or scroll delta." });
          return;
        }
        const nx = Math.min(1, Math.max(0, rawNx));
        const ny = Math.min(1, Math.max(0, rawNy));
        const delta = Math.min(1200, Math.max(-1200, Math.round(rawDelta)));
        if (!["move", "click", "right_click", "double_click", "scroll"].includes(action)) {
          sendJson(res, 400, { ok: false, error: "Unsupported mouse action." });
          return;
        }
        const ps = `
Add-Type -TypeDefinition @"
using System.Runtime.InteropServices;
public class AnshMouse {
  [DllImport("user32.dll")] public static extern bool SetProcessDPIAware();
  [DllImport("user32.dll")] public static extern void mouse_event(uint flags, uint dx, uint dy, int data, int extra);
}
"@
[void][AnshMouse]::SetProcessDPIAware()
Add-Type -AssemblyName System.Windows.Forms
$b = [System.Windows.Forms.Screen]::PrimaryScreen.Bounds
$x = [int]($b.Left + ([double]$env:ANSH_NX * $b.Width))
$y = [int]($b.Top + ([double]$env:ANSH_NY * $b.Height))
[System.Windows.Forms.Cursor]::Position = New-Object System.Drawing.Point($x, $y)
Start-Sleep -Milliseconds 25
switch ($env:ANSH_MACT) {
  "click" { [AnshMouse]::mouse_event(0x02, 0, 0, 0, 0); [AnshMouse]::mouse_event(0x04, 0, 0, 0, 0) }
  "double_click" {
    [AnshMouse]::mouse_event(0x02, 0, 0, 0, 0); [AnshMouse]::mouse_event(0x04, 0, 0, 0, 0)
    Start-Sleep -Milliseconds 60
    [AnshMouse]::mouse_event(0x02, 0, 0, 0, 0); [AnshMouse]::mouse_event(0x04, 0, 0, 0, 0)
  }
  "right_click" { [AnshMouse]::mouse_event(0x08, 0, 0, 0, 0); [AnshMouse]::mouse_event(0x10, 0, 0, 0, 0) }
  "scroll" { [AnshMouse]::mouse_event(0x0800, 0, 0, [int]$env:ANSH_DELTA, 0) }
}
`;
        await runPowerShell(ps, {
          ANSH_NX: String(nx),
          ANSH_NY: String(ny),
          ANSH_MACT: action,
          ANSH_DELTA: String(delta),
        });
        sendJson(res, 200, { ok: true, summary: `PC mouse ${action.replace("_", " ")} done.` });
        return;
      }

      if (method === "POST" && p === "/api/power") {
        const body = await readJsonBody(req);
        const action = String(body.action || "").trim().toLowerCase();
        if (action === "lock") {
          await runPowerShell(`rundll32.exe user32.dll,LockWorkStation`);
          sendJson(res, 200, { ok: true, summary: `Locked ${os.hostname()}.` });
        } else if (action === "sleep") {
          sendJson(res, 200, { ok: true, summary: `Putting ${os.hostname()} to sleep.` });
          setTimeout(() => {
            runPowerShell(`Add-Type -AssemblyName System.Windows.Forms; [void][System.Windows.Forms.Application]::SetSuspendState('Suspend', $false, $false)`).catch(() => {});
          }, 400);
        } else if (action === "restart") {
          sendJson(res, 200, { ok: true, summary: `Restarting ${os.hostname()} in 5 seconds.` });
          setTimeout(() => {
            runPowerShell(`shutdown.exe /r /t 5`).catch(() => {});
          }, 200);
        } else if (action === "shutdown") {
          sendJson(res, 200, { ok: true, summary: `Shutting down ${os.hostname()} in 5 seconds.` });
          setTimeout(() => {
            runPowerShell(`shutdown.exe /s /t 5`).catch(() => {});
          }, 200);
        } else {
          sendJson(res, 400, { ok: false, error: "Power action must be lock, sleep, restart, or shutdown." });
        }
        return;
      }

      sendJson(res, 404, { ok: false, error: "Not found." });
    } catch (err) {
      const code = Number(err?.status) || 500;
      sendJson(res, code, { ok: false, error: err?.message || "PC Companion error." });
    }
  });
}

if (process.argv[1] && path.resolve(process.argv[1]) === fileURLToPath(import.meta.url)) {
  const server = createServer();
  server.listen(PORT, BIND_HOST, () => {
    const ips = getLanIps();
    console.log("========================================");
    console.log("  ANSH Windows PC Companion  (v1.0.0)");
    console.log("========================================");
    console.log(`PC Name     : ${os.hostname()}`);
    console.log(`Port        : ${PORT}`);
    console.log(`LAN URL(s)  : ${ips.map((ip) => `http://${ip}:${PORT}`).join("  |  ") || "localhost"}`);
    console.log(`PAIRING PIN : ${pairingPin}`);
    console.log("----------------------------------------");
    console.log("Open ANSH Android -> PC & TV Devices ->");
    console.log("Enter your PC IP + Port 8787 + Pairing PIN above.");
    console.log("Keep this window open while using PC control.");
    console.log("Only private LAN / Tailscale IPs are accepted.");
    console.log("========================================");
  });
}

export { createServer };
