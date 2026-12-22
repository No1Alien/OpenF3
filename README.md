# OpenF3

Clean-room, open-source native Android companion app for the **Segway-Ninebot F3 Pro D / F3 series** (`dev.openf3.app`).

- **Tiny & dependency-free (~255 KB APK)** — zero Gradle, zero Google Play Services, zero analytics, zero ads, zero cloud account.
- **No tuning / no firmware flashing** — strictly read-only telemetry, verified stock controls, ride logging, and free handlebar TFT turn-by-turn navigation & call alerts.
- **Privacy-first** — `INTERNET` is used solely to fetch cached OpenStreetMap raster tiles in the ride route viewer; BLE scanning uses `neverForLocation` (no Location permission required unless you opt in to Passive GPS).

<p align="center">
  <img src="docs/screenshots/dashboard.png" alt="OpenF3 Dashboard" width="31%" />
  &nbsp;
  <img src="docs/screenshots/tacho.png" alt="OpenF3 Tacho" width="31%" />
  &nbsp;
  <img src="docs/screenshots/controls.png" alt="OpenF3 Controls" width="31%" />
</p>

For live-verified BLE registers, TFT navigation packets, arrow IDs, sound behavior, and Classic BT AirLock/HFP findings, see [PROTOCOL.md](PROTOCOL.md).

---

## Compatibility

| Model / Series | Status | Notes |
| --- | --- | --- |
| **F3 Pro D** | **Verified** | Tested live on VCU `1.6.2` / MCU `1.5.0` / BMS `1.6.8` / BLE `0.4.5` |
| **Other F3 series** (`F3`, `F3 Pro`, `F3 E`, `F3 D`) | **Expected to work** | Same Gen2 protocol, boards, and 13S pack; speed gauges are scaled to `22 km/h` (German `"D"` limit) |
| **Other x3 series** (`MAX G3`, `ZT3 Pro`, `GT3`, `E3`) | **Untested (partial)** | Shared Gen2 BLE/VCU/TFT base, but `bms1:0xA0` assumes **13S** cells, `bms1:0x8D` current sign is negated for F3 Pro D, and gauges cap at `22 km/h` / `1200 W` |
| **Older Ninebot / Xiaomi** (`G30`, `G2`, `F2`, `ES`, `M365`) | **Not supported** | Different board IDs and older/non-Gen2 framing |

---

## Features

### Dashboard & Battery Telemetry
- Live battery %, voltage, signed current & power, 13S cell voltages (min / max / delta), body & BMS temperatures, odometer, charge cycles, firmware versions (`VCU / MCU / BMS / BLE`), and AirLock status.
- Symmetrical **2×4 stat grid**:
  - `REAL RANGE (TO 20%)` (conservative usable range with a `20%` reserve floor) | `MAX RANGE (TO 0%)` (theoretical full range)
  - `ODOMETER` | `CURRENT TRIP`
  - `SPEED` | `TEMP (BODY / BMS)`
  - `BATTERY HEALTH` | `EFFICIENCY` (learned `km/%`)
- Color-coded padlock badge next to battery % and separate idempotent **`Unlock`** / **`Lock`** buttons (write-with-response + up to 3 retries + `VCU_BOOL` verification).

### Tacho, Vertical PiP & Floating Maps HUD
- **Tacho tab:** Giant live speed & `1200 W` power bar with signed **regen power** (`REGEN POWER` in green with `-W` during braking/regen; `bms1:0x8D` negated at source to match F3 Pro D's inverted sign), battery, usable range, trip, since-charge km, max speed, peak discharge watts, ride time, temperature, and one-tap **Reset** (cleanly splits the active trip segment without deleting saved rides).
- **Vertical Picture-in-Picture (`10:17`):** Compact slim overlay with auto-sized large numbers (`Speed` up to `48 sp`, `Watts` & `Battery %` up to `28 sp`, stacked `RNG` / `TRP` up to `26 sp`) and a full-height **vertical power/regen bar** (`0 → 1200 W` rising up in blue/amber/red; `0 → -400 W` regen dropping down in green). Auto-enters PiP on Home while connected on Tacho and auto-closes when the scooter powers down.
- **Floating Maps HUD (optional `SYSTEM_ALERT_WINDOW`):** Translucent frosted dark pill (`118 × 268 dp`, `#D60D1117`) with one-glance readouts and an `18 dp` full-height vertical power/regen bar.
  - Auto-shows **only** when **`CONNECTED && awake (powered ON) && actively navigating`** — transporting the scooter powered off in a car trunk will never trigger it.
  - Draggable with left/right edge-snapping (position remembered), double-tap to hide for the current route, and `0.8 s` live polling only while visible.

### Free Handlebar TFT Navigation & Call Alerts
- **Turn-by-turn navigation (`tft:0x23 cmd 0x71`):** Mirrors Google Maps & OsmAnd directly to the scooter TFT with no Segway subscription.
  - **`MapsIconMatcher`:** Reads Google Maps' own installed `maneuver_*` drawables (via `<queries>` package visibility) and matches `n.getLargeIcon()` by L2-normalized bitmap template similarity for accurate left/right/slight/sharp/U-turn/roundabout/exit arrows even on symbol-only notifications, with text + geometric fallback.
  - **Pre-started navigation & reconnect recovery:** Starting Google Maps before walking up to the scooter automatically pushes the active route to the TFT (and opens the Floating HUD) as soon as the scooter unlocks.
  - Paced sub-packets (`650 ms` burst coalescing, `35–40 ms` spacing) and F3 Pro D verified icon set including roundabout straight exit (`12`), tunnel (`16`), and UK/LHD variants (`17–19`).
- **Incoming & missed call alerts (zero headset hijacking):**
  - Keeps Classic BT **Phone calls (HFP)** turned **OFF** so Bluetooth headsets/earbuds keep call audio cleanly.
  - Reads `CATEGORY_CALL` + `FLAG_ONGOING_EVENT` notifications (cellular + VoIP apps like WhatsApp/Signal) with zero Contacts/Call Log permission and zero caller-ID logging.
  - Strips invisible Unicode bidi/format/emoji characters that render as tofu (`□`) on the TFT while keeping normal spacing and Latin-1 letters (`ä ö ü ß`).
  - Displays `<caller>` (or `[!!] <caller>` on 2nd+ ringing call) while keeping live turn arrow/distance/ETA intact; restores `[N] <streetname>` when missed, or shows `[N] <last caller>` for up to 5 min when idle before restoring the speedometer.
  - Plays scooter buzzer (`vcu:0x16 reg 0x77`) only when nav screen was already open (`startNav()` already beeps automatically).

### Ride Logging, Efficiency & OpenStreetMap Viewer
- Odometer-based trip splitting (`10 min` idle window based on `lastMoveMs`, splits cleanly even across offline rides before reconnect, skips locked/charging polls).
- **"Since Last Charge"** resets automatically on charge (`≥ 10%` SOC jump) while **learned `km/%` efficiency persists across cycles** and groups observed efficiency by temperature (`< 5°C`, `5–12°C`, `12–20°C`, `≥ 20°C`).
- **Opportunistic Passive GPS (0% extra GPS battery drain):** Uses Android's `LocationManager.PASSIVE_PROVIDER`, so OpenF3 **never powers on the GPS chip itself**. Whenever Google Maps, OsmAnd, or another navigation app is already running, OpenF3 piggybacks those high-accuracy fixes (ignoring coarse `> 50 m` cell/Wi-Fi estimates and stale `> 15 s` fixes) to attach coordinates & altitude to your ride. When no navigation app is running, rides still record full telemetry curves and distance without GPS.
- Built-in `Canvas` ride curves (**Speed**, **signed Power** with `0 W` baseline, **Battery %**, **Pack Voltage**, **Temperature °C (Body + BMS)**), interactive **OpenStreetMap route viewer** (zero-library Web Mercator slippy-tile renderer with 30-day disk cache, Dark/Light map toggle, pinch-zoom/pan/Fit, live distance scale bar, and Speed / Power+Regen color legend), and CSV/GPX Share export.

### Controls & Background Auto-Connect
- Write-verified controls for **KERS** (`Off / Weak / Strong`), **Alarm Sensitivity**, **Range Display**, **Auto-Off Timer**, and **Charge Limit**.
- Hardware-filtered low-power BLE scan with RSSI threshold, 4-bar signal indicator, **1-hit immediate connect** when very close (`RSSI ≥ -68 dBm`), 2-hit hysteresis for weaker signals, `CONNECTION_PRIORITY_BALANCED` (5.0 s supervision timeout), strong-signal fast recovery (`2.5 s` retry up to 3×), exponential anti-flap backoff, and app-side idle auto-off matching `rAutoOff`.
- Silent persistent notification showing live `% · Locked/Unlocked · temp` when connected, **last-seen time** when disconnected/paused, and `Unlock | Lock | Pause 2h` quick actions.

---

## First-Time Setup

On first launch, **OpenF3** walks you through a live 4-page **Setup Wizard** (re-openable anytime under **Settings → Quick Setup Guide**):

1. **Scan & Pair Scooter:** Live BLE scanner filtered to Ninebot / F3 devices sorted by signal strength — tap your scooter and press its **Power button** once when prompted. *(Using the official Segway app later rotates the BLE key; just tap **Re-pair** in Settings afterward.)*
2. **Recommended Bluetooth Setup:** If bonded to `Segway ScooterXXXX` in Android Bluetooth settings, disable **Phone calls** (prevents headset hijacking) and **Input device** (eliminates BLE disconnects while OpenF3 still wakes the scooter for hands-free walk-up AirLock).
3. **Navigation & Maps HUD:** Grant **Notification Access** and optional **Overlay Access** right from the wizard.
4. **Background & Route Maps:** Disable **Battery Optimization** and optionally enable **Passive GPS** (`Allow all the time` for screen-off OSM tracks).

---

## Build, Test & Install

Requires **JDK 17+** and **Android SDK** (`platforms/android-35` + `build-tools`). [build.py](build.py) auto-discovers `ANDROID_SDK_ROOT` / `ANDROID_HOME` / `JAVA_HOME` / standard SDK paths (or override via `ANDROID_JAR`, `BUILD_TOOLS`, `JDK_BIN`).

```bash
# Run JVM crypto tests + build & sign APK
python3 build.py

# Build explicitly without seeding any local ../.pairing_key.json
python3 build.py --no-seed

# Install via adb
adb install -r build/OpenF3-debug.apk
```

Local secrets and build outputs (`build/`, `*.apk`, `*.jks`, `*.keystore`, `.pairing_key.json`) are gitignored. Never hardcode pairing keys or personal MAC addresses into tracked files.

---

## Project Layout

```text
openf3/
├── AndroidManifest.xml
├── build.py                                     # Test, compile, dex, align, sign APK (no Gradle)
├── LICENSE                                      # MIT + NO CLAUDE License (MITNC-1.0)
├── PROTOCOL.md                                  # Live-verified F3 Pro D BLE / TFT / BT reference
├── README.md                                    # This file
├── docs/screenshots/                            # README screenshots
├── tests/CryptoTest.java                        # Gen2/Gen3, replay, MAC, counter, FrameBuffer tests
├── res/                                         # Adaptive launcher icon, status icons, strings, styles
└── src/dev/openf3/app/
    ├── data/
    │   ├── ChargeTracker.java                   # Since-charge odo & learned km/% range estimator
    │   ├── ExportProvider.java                  # FileProvider-free Share export (CSV / GPX)
    │   ├── OsmTileCache.java                    # Zero-dep OSM raster tile memory + disk cache
    │   ├── Prefs.java                           # SharedPreferences wrapper
    │   └── TripStore.java                       # SQLite DB v2 (trips + trip_samples)
    ├── proto/
    │   ├── Encryption2.java                     # AES-128-ECB CTR + 4B CBC-MAC + chained counter
    │   ├── F3Nav.java                           # TFT 0x23 cmd 0x71 encoder + verified icon IDs
    │   ├── F3Regs.java                          # Verified boards, commands, registers, bitmasks
    │   ├── FrameBuffer.java                     # Fragmented 0x5A 0xA5 frame reassembler
    │   ├── ScooterBleClient.java                # Serialized GATT client, auth, telemetry, controls, nav, sound
    │   └── ScooterState.java                    # Immutable telemetry snapshot & Builder
    ├── service/
    │   ├── BootReceiver.java                    # Starts ScooterService on boot
    │   ├── MapsIconMatcher.java                 # Exact bitmap matcher against Google Maps maneuver_* drawables
    │   ├── NavHudOverlay.java                   # Translucent draggable floating HUD overlay over Maps
    │   ├── NavNotificationListener.java         # Maps/OsmAnd & CATEGORY_CALL listener + sanitizer
    │   ├── ScooterService.java                  # Foreground BLE service, backoff, trips, nav, HUD & call state machine
    │   └── ScooterStateBus.java                 # In-process state & ring-buffer log bus
    └── ui/
        ├── MainActivity.java                    # Dashboard, Tacho/Vertical PiP, Controls, Rides, Wizard, BLE Scanner
        └── RideDetailActivity.java              # OSM route map + scales, Canvas charts, CSV/GPX export
```

---

## Troubleshooting

### Notification Access greyed out on Android 13+ (sideloaded APK)
Android restricts Notification Access for sideloaded APKs (`ACCESS_RESTRICTED_SETTINGS`). Open **App Info → ⋮ (top right) → Allow restricted settings** (also linked directly in Step 3 of the Setup Wizard), or grant via ADB:

```bash
adb shell cmd notification allow_listener dev.openf3.app/dev.openf3.app.service.NavNotificationListener
```

### Diagnostics
Inspect live BLE link, pairing, HUD, and navigation matching logs with:

```bash
adb logcat -v time -s OpenF3 OpenF3Nav
```

---

## Acknowledgements & See Also

OpenF3 is a clean-room implementation informed by the reverse-engineering and protocol documentation work of the Segway-Ninebot community:

- **[segway-ninebot-ble](https://codeberg.org/NootNooot/segway-ninebot-ble)** ([documentation](https://nootnooot.codeberg.page/segway-ninebot-ble/)) — comprehensive BLE protocol, `Encryption2`, register, and SimpleNavi documentation.
- **[segMod](https://github.com/MacintoshKeyboardHacking/segMod)** — reverse-engineered docs and tooling for Segway-Ninebot x3-series scooters (F3 / GT3 Pro / G3 / ZT3).
- **[g3-connect](https://github.com/sfw9/g3-connect)** — Bluetooth companion web & Android app for the Ninebot MAX G3.
- **[OpenStreetMap](https://www.openstreetmap.org/copyright)** — map tiles (`© OpenStreetMap contributors`) used by the ride route viewer.

---

## License

Licensed under the **MIT + NO CLAUDE License (MITNC-1.0)** (`LicenseRef-MITNC-1.0`) — see [LICENSE](LICENSE).

---

## Disclaimer

OpenF3 is an independent, clean-room project and is not affiliated with or endorsed by Segway or Ninebot. It does not modify firmware, speed limits, odometers, or serial numbers. Use at your own risk.
