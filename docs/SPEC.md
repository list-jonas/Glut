# Glut – shared specification (Android + iOS)

Glut is an independent, native viewer for the **Thermal Master / InfiRay P2 Pro** thermal camera.
Two native apps, one behaviour: `android/` (Kotlin, Compose, Material 3 Expressive) and `ios/` (Swift, SwiftUI, Liquid Glass).
App id on both: `dev.listjonas.glut`. Display name: `Glut`. UI languages: **German and English** (follow system, override in settings).
No accounts, no ads, no analytics, no internet use. Say nowhere that this is an official product.

Priorities, in order: correct temperatures → opens instantly → never drops the picture → looks native → features.

## 1. Camera

USB `0BDA:5830`, UVC, YUY2, frame 256×384 @ 25 fps, 196 608 bytes:

- rows 0–191: YUY2 preview rendered by the camera. Y is useful as a camera-processed image; we colour ourselves.
- rows 192–383: 256×192 `uint16` little-endian. **Kelvin = raw / 64**, °C = raw/64 − 273.15.

Sanity-check a frame before showing it (size; median between −60 °C and 700 °C); count and drop bad ones.

### 1.1 Vendor commands (USB EP0; Android only)

OUT: `bmRequestType 0x41, bRequest 0x45, wValue 0x0078, wIndex = mailbox`. IN: `0xC1, 0x44, 0x0078, mailbox`.
Status: IN 1 byte from `0x0200`; ready when bits 0 and 1 are clear; `& 0xFC` ≠ 0 is an error (check only if not ready); poll every 1 ms, 5 s timeout.

- **Standard write, no payload:** 8 bytes to `0x1D00`: `code LE16, param LE32, 0x0000`; wait ready.
- **Standard read, ≤256 bytes:** 8 bytes to `0x1D00`: `code LE16, param LE32, length BE16`; wait; IN from `0x1D08`.
- **Long write:** `0x9D00` ← `code LE16, P1 BE16, P2 BE32`; `0x1D08` ← `P3 BE32, P4 BE32`; wait.
- **Long read:** same with P2=0, P3=0, P4=length; wait; IN length bytes from `0x1D10`. 2-byte results are BE16.

| Code | Meaning |
|---|---|
| `0x8405` read | device info; param→length: 0 chip id 8, 1 fw date 8, 5 fw version 50, 6 part number 48, 7 serial 16 |
| `0x8B0D` read 2 | sensor vtemp (≈36 counts per °C, relative drift only) |
| `0x410C` std write, param 0/1 | shutter control disable/enable |
| `0x830C` read 2 | [control enabled, shutter state] |
| `0x420C` std write, param 0/1 | shutter open/close (needs control disabled first) |
| `0xC10D` std write, param 0/1/2 | NUC/FFC: B / OOC / both |
| `0xC214` long write, P1=id P2=value; `0x8214` long read | auto shutter: 0 switch 0/1, 1 min interval s (5–655), 2 max interval s (5–655), 3 OOC vtemp threshold, 4 B vtemp threshold (36≈1 °C), 5 protect switch, 6 any-interval s, 7 protect threshold high gain, 8 low gain |
| `0xC514` long write; `0x8514` long read | TPD: 0 distance, 1 reflected K, 2 ambient K, 3 emissivity 0–128, 4 transmittance 0–128, 5 gain (0 low = wide range, 1 high) |

Never send: `0x0805`, `0x8201` or any SPI/flash/save-config command. All settings above are volatile and must stay so.

Manual NUC = `0x410C(1)` then `0xC10D(0)`. The image freezes ~0.5–1 s; hold the last good frame and show a subtle "Abgleich" indicator.
Burn protection close = `0x410C(0)`, `0x420C(1)`; release = `0x420C(0)`, `0x410C(1)`, `0xC10D(0)`.
Commands run on one serial queue, never on the frame thread; each one failing is non-fatal: log it to diagnostics, retry once.
**The vendor codes come from public reverse engineering and have not been verified by us on hardware.** Read back what can be read back, and show the result in diagnostics.

On connect write neutral TPD values (distance 41 = 0.25 m, emissivity 128, transmittance 128, gain high) once streaming, because **the app does all radiometric correction itself** — exactly once, the same on every source.

### 1.2 Sources (common interface: frames in, optional commands out, capability flags)

1. **USB** – Android: own USB host driver. iPad: `AVCaptureDevice.DiscoverySession(.external)`, activeFormat 256×384, output pixel format `yuvs`, no conversion. No commands there (shutter runs on the camera's own schedule), so hide or explain disabled controls.
2. **Bridge** – LAN stream from another Glut (§6). This is how an **iPhone** gets a live picture: iOS gives iPhone apps no access to UVC devices or raw USB.
3. **Demo** – synthetic, moving, plausible 256×192 radiometric scene (a house on a winter evening, rendered by `tools/demo-scene`, −11 to 56 °C, noise, fixed sensor shading so flat-field can be tried). Always labelled "Demo".
4. **File** – a saved radiometric capture.

Auto-connect on start and on plug-in; reconnect after unplug without user action; stall watchdog 5 s (15 s before first frame).

## 2. Per-frame pipeline (budget: < 6 ms CPU on a mid-range phone; no allocation per frame)

raw u16 → sensor-shading correction (§3.2) → temporal denoise → radiometric LUT (§2.1, 65 536-entry, rebuilt only on change) → stats/spots/alarm/isotherm on **temperatures** → range (auto/manual) → GPU: R16/float texture, edge-aware/bicubic upscale, palette LUT, isotherm, fusion.

Measurements never read smoothed/sharpened/enhanced pixels. Image processing (contrast, sharpen, DDE, upscale) is display only.

### 2.1 Radiometric correction (Kelvin)

`tau = tau_user ?? exp(-0.006 * max(0, d - 0.25))` (d metres)
`T_obj⁴ = (T_app⁴ − (1−ε)·tau·T_refl⁴ − (1−tau)·T_atm⁴) / (ε·tau)`, clamp ≥ 0 before the root; then user correction `T_c = T·gain + offset` (§3.3, in °C). Identity when ε = 1, tau = 1, no user correction. If the bracket is ≤ 0, show "—", not a number.

### 2.2 Range
Auto: 0.5/99.5 percentile, exponentially smoothed (~300 ms), minimum span 2 °C (setting: 0.5–10). Lockable by one tap on the colour bar; manual by dragging both ends or entering numbers. Tone mapping: linear, histogram equalised (plateau), DDE/detail.

## 3. Calibration (own screen "Kalibrierung")

1. **Shutter / NUC:** manual button (also on the live screen). **Auto shutter**: on/off, min interval (default 30 s), max interval (default 180 s), trigger by sensor drift (°C, default 1). Written to the camera's own auto-shutter registers. If the camera rejects them, or they read back differently, the app runs the same schedule itself (max interval; vtemp drift polled every 5 s; never inside min interval). "Now" countdown/last-calibration time visible. Warn when auto is off; suspend during video recording as an option.
2. **Oberflächenausgleich (sensor shading / flat field):** removes temperature differences that the *camera* adds to an evenly warm surface (vignetting, warm corners, column noise). Wizard: explain → hold on an evenly warm matte surface or closed cap, camera warmed up ≥ 5 min → NUC → 3 s settle → average 64 frames → reject if motion (frame-to-frame) or a real gradient/edge structure (local-gradient outliers) is found, say why → offset map `O(x,y) = mean(x,y) − median(mean)` with separately stored low-frequency (σ≈12 px Gaussian) and residual part → preview before/after with measured non-uniformity (std dev and max−min in °C).
   Optional second point at a different temperature (≥ 10 °C apart) → per-pixel gain+offset. Stored per gain mode with date, sensor temperature, camera serial; several named profiles; strength 0–100 %; on/off with quick A/B hold-to-compare; delete/reset. Maps apply **before** measurement.
   Also: **column/row noise removal** toggle (median of column minus smoothed column profile, clamp ±0.5 °C), and dead-pixel repair (3×3 median where the residual > 6 σ).
   Never auto-learn from the live scene without the user asking: it would erase real temperature differences.
3. **Temperature correction:** one-point (known reference → offset) and two-point (gain+offset; e.g. ice water/boiling water), plausibility limits gain 0.8–1.2, offset ±20 °C, reset. Show clearly on the live screen when active.
4. **Alignment** of visible and thermal picture (§5).
5. Factory reset of calibration only.

## 4. Display and measurement

**Palettes (all as 256-entry tables, identical on both platforms; control points in Appendix A):** White Hot, Black Hot, Iron, Rainbow, Rainbow HC, Red Hot, Hot Red, Arctic, Lava, Night Vision (green), Medical, Aurora, Jungle, Glowbow, Sepia, Magma, Viridis. Invert any of them. User palettes from 2–8 colour stops. Favourites.

**View modes (the usual thermal-camera modes):** Thermal; Visible; Fusion (alpha blend); Edges/MSX-style (visible edges over thermal); Hotspot fusion (thermal only above/below/inside a threshold, visible elsewhere); Picture-in-picture (movable, resizable, either way round); Side by side; Split slider.

**Isotherm:** above, below, between, outside; solid colour or palette-inside/grey-outside.

**Tools:** centre spot, hottest and coldest marker (tracked, hysteresis), up to 10 free spots, lines (min/max/avg + profile chart), rectangles, ellipses, polygons (min/max/avg), delta between any two measurements, per-tool emissivity override, histogram, temperature-over-time chart (per tool, CSV export). Simple mode (centre/hot/cold only) and Pro mode, like the vendor app. Drag to move, tap to select, delete one, delete all.

**Image settings:** brightness, contrast (0–255, default 128 like the vendor app), sharpness/DDE, noise reduction (off/low/medium/high), upscale (nearest / bilinear / bicubic edge-aware "X³-like"), image optimise master toggle, zoom 1–15× with pan, rotate 0/90/180/270, mirror horizontal/vertical, freeze frame.

**Temperature range mode:** High quality (high gain, −20…120 °C), Wide (low gain, 20…550 °C), Auto (switch to wide when >0.1 % of pixels > 115 °C for 1 s; back when max < 100 °C for 5 s; NUC after switching). Values outside the range get a "<" or ">" prefix.

**Environment profiles:** default (not deletable, resettable) + custom: name, emissivity 0.01–1.00, distance 0.25–5 m, ambient, reflected temperature. Material list: human skin .98, water .96, matte paint/plastic .95, paper .93, wood .92, concrete .94, brick .93, glass .92, rubber .95, electrical tape .95, PCB solder mask .90, rusted iron .85, oxidised copper .65, anodised aluminium .77, polished steel .10, polished aluminium .05, polished copper .04. Warn below 0.5 that readings are unreliable.

**Alarms:** high and low, each on/off, threshold, whole picture or one tool; sound, vibration, flash/red frame; 1 °C hysteresis. **Burn protection:** threshold (default 500 °C) + duration (3 s): close shutter and show a dialog with "open shutter" (only with commands available; otherwise a warning).

**Units:** °C, °F, K. **Capture:** photo (rendered, thermal only, visible only, composite of all; overlay on/off), burst while holding (interval setting), timer 3/5/10 s, interval/time-lapse, video H.264/HEVC with optional audio, photo during video. Optional watermark: time, palette, ε, place name entered by hand.

**Gallery:** own in-app gallery; every photo also stores the radiometric frame, so palette, range, tools, emissivity can be changed later; save copy/overwrite; before/after compare of two captures; share; delete; export JPEG/PNG, CSV (temperature matrix), PDF report (picture, visible picture, measurement table, parameters, notes, title). Also save rendered pictures/videos to the system photo library (setting).

**Settings groups:** Measurement (mode, units, range mode, environment) · Image · Shutter & calibration · Alarms & protection · Capture · Connection (bridge) · General (language, theme, keep screen on, show FPS, haptics, reset all) · Help (quick guide, tips on emissivity/reflections, limits of thermal cameras, diagnostics, licences, version).

**Diagnostics:** source, USB descriptors/alt setting/endpoint type/packet size, fps, dropped/bad frames, device info strings, command log with results, vtemp, share as text. This is what makes field problems fixable.

## 5. Fusion geometry
Thermal FOV 56.0°×42.2°. Visible image: phone rear wide camera. Alignment = scale, x/y offset, rotation, plus distance-dependent parallax: `offset = base + k/d`. Manual alignment with drag/pinch/rotate over a live 50 % edge view; saved per orientation and per phone lens; distance slider on the live view when fusion is on. Front/rear switch. Ask for camera permission only when a visible mode is first used (**Android exception:** the CAMERA permission is required to open any UVC device, so it is asked on first connect, with an explanation).

## 6. Bridge protocol (LAN)
Off by default; the sender shows a random 6-digit code per session. Advertised as Bonjour/NSD `_glut._tcp`, port 47800 (or any free one), TXT `v=1,name=<device>`. Also manual IP. TCP, no delay. All integers **big-endian** except pixel data.

Message: `u32 length (of type+payload), u8 type, payload`. Max length 1 MiB, reject larger.

| Type | Dir | Payload |
|---|---|---|
| 1 HELLO | C→S | JSON `{"v":1,"name":"…","nonce":"<16 random bytes hex>"}` |
| 2 CHALLENGE | S→C | JSON `{"v":1,"name":"…","nonce":"<hex>"}` |
| 3 AUTH | C→S | JSON `{"mac":"<hex>"}` = HMAC-SHA256(key = code as ASCII, msg = serverNonce bytes ‖ clientNonce bytes) |
| 4 READY | S→C | JSON `{"width":256,"height":192,"fps":25,"model":"P2 Pro","serial":"…","commands":true,"gain":"high"}` |
| 5 ERROR | S→C | JSON `{"code":"auth"\|"busy"\|"version","message":"…"}` then close |
| 6 FRAME | S→C | `u32 seq, u64 timestampMs, u8 flags (bit0 calibrating, bit1 low gain, bit2 zlib/deflate raw), u8 reserved`, then the 98 304-byte radiometric LE u16 image, before any correction (deflated if bit2) |
| 7 COMMAND | C→S | JSON `{"id":n,"cmd":"nuc"\|"gain"\|"autoShutter"\|"shutterOpen"\|"shutterClose","value":…}`; gain value `"high"/"low"`; autoShutter value `{"on":bool,"min":s,"max":s,"drift":°C}` |
| 8 RESULT | S→C | JSON `{"id":n,"ok":bool,"message":"…"}` |
| 9 PING | both | empty, every 2 s; 6 s silence = dead |

Slow receiver: drop frames, never queue more than 2. Three wrong codes → 30 s lockout per address. Up to 3 viewers. Sender keeps running with the screen off on Android (foreground service, type connectedDevice).
Test vector: code `123456`, serverNonce `000102030405060708090a0b0c0d0e0f`, clientNonce `101112131415161718191a1b1c1d1e1f` — both apps must have a unit test with the MAC computed independently (e.g. python).

## 7. Capture file `.glut` (same on both platforms, so files can be exchanged)
ZIP: `meta.json` (`version:1, created ISO8601, width, height, gain, environment{emissivity,distance,ambientC,reflectedC,tau}, correction{gain,offset}, palette, inverted, range{min,max,auto}, isotherm, tools[], rotation, mirrorH, mirrorV, viewMode, title, notes, device, app`), `thermal.u16` (LE, after sensor-shading correction, before radiometric correction), `preview.jpg`, optional `visible.jpg` with `alignment` in meta. Unknown keys are ignored. Tools use normalised 0–1 sensor coordinates (unrotated): `{"id","type":"spot|line|rect|ellipse|polygon","points":[[x,y]…],"emissivity":null,"name":""}`.

## 8. UI
Live screen first, no onboarding wall, picture edge to edge on black. Top: source/status, range-mode, shutter button (with auto-shutter state), settings. Right/left: colour bar with min/max (tap = lock, drag = manual). Bottom: gallery, big capture button (photo/video), palette, view mode, tools. Palette picker shows live thumbnails of the current scene. Disconnected state: friendly plug-in illustration with "Demo" and "Bridge" as options and platform-specific help. Portrait and landscape, phone and tablet. Controls ≥ 44 pt / 48 dp, screen reader labels, Dynamic Type, reduce motion, one-handed reach.
Cold start target: < 500 ms to first UI, picture as soon as USB delivers. Do no disk or palette work on the main thread at launch.

**Visual identity:** warm ember. Accent `#FF6A2B`; dark first, neutral greys, no gradients behind text. Icon motif: a simple **ember/drop-shaped glow inside a lens ring** – concentric soft shapes going deep violet → magenta → orange → pale yellow, on a near-black plum background. Bold, readable at 24 px, no text, no camera clip-art.

## Appendix A – palette control points (position 0–1 : hex, linear interpolation in sRGB)
- White Hot 0:000000 1:FFFFFF · Black Hot 0:FFFFFF 1:000000
- Iron 0:000014 .13:1E0064 .3:7A0A96 .45:B9197D .6:E64632 .75:FA8C0A .9:FFD746 1:FFFFF0
- Rainbow 0:00004B .17:0028FF .34:00C8FF .5:00DC50 .67:F0F000 .84:FF6400 1:DC0000
- Rainbow HC 0:000000 .1:50008C .22:0000FF .36:00B4FF .48:00FF96 .6:78FF00 .72:FFFF00 .84:FF7800 .94:FF0000 1:FFFFFF
- Red Hot 0:000000 .6:8C8C8C .75:C8A08C .85:FF5A28 1:FF0000 · Hot Red 0:000000 .4:780000 .7:FF1E00 .88:FFB400 1:FFFFFF
- Arctic 0:000A32 .25:0050C8 .5:50D2F0 .65:DCDCDC .8:FFB43C 1:FF5000 · Lava 0:050A1E .25:0F3C5A .45:7D1E3C .65:DC3214 .82:FF9614 1:FFFAC8
- Night Vision 0:000A00 .5:0A8C1E .8:50E650 1:E6FFDC · Medical 0:140028 .2:3C1EB4 .4:0096C8 .55:1EC878 .7:F0E63C .85:F05A28 1:FFE6F0
- Aurora 0:050519 .25:0F3278 .45:0AA08C .6:50E678 .78:C85ADC 1:FFF0FA · Jungle 0:0A140A .3:1E5028 .55:8CA028 .75:E6B432 .9:F05014 1:FFEBC8
- Glowbow 0:000000 .25:5A0000 .5:C83200 .75:FFAA00 1:FFFFC8 · Sepia 0:0F0A05 .5:8C6440 1:FFF0D7
- Magma 0:000004 .25:51127C .5:B73779 .75:FC8961 1:FCFDBF · Viridis 0:440154 .25:3B528B .5:21918C .75:5EC962 1:FDE725
