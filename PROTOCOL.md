# Segway-Ninebot F3 Pro D — Verified Protocol Notes

All findings below were verified directly against a live **F3 Pro D** (German `"D"` variant; VCU `1.6.2`, MCU `1.5.0`, BMS `1.6.8`, BLE `0.4.5`) using BLE test scripts and `OpenF3`, building on community protocol research from [segway-ninebot-ble](https://codeberg.org/NootNooot/segway-ninebot-ble), [segMod](https://github.com/MacintoshKeyboardHacking/segMod), and [g3-connect](https://github.com/sfw9/g3-connect).

> Safety note: No firmware/IAP, serial number, odometer, or speed-limit writes are documented or used.

---

## 1. Transport & Encryption

- **BLE GATT service (Nordic UART):**
  - Service: `6e400001-b5a3-f393-e0a9-e50e24dcca9e`
  - TX (write): `6e400002-b5a3-f393-e0a9-e50e24dcca9e`
  - RX (notify): `6e400003-b5a3-f393-e0a9-e50e24dcca9e`
  - Negotiated MTU: `251`
- **Dual-mode addresses on test unit:**
  - BLE peripheral: random/LE address advertising serial BT name (e.g. `1EFJG...`)
  - Classic BT sibling: separate BR/EDR address used for **AirLock** (HID `profile=4`) and **HFP** (`UUID=111F`)
- **Framing & crypto:** `Encryption2` Gen2 (`0x5A 0xA5`, AES-128-ECB custom CTR + 4-byte CBC-MAC + shared chained 16-bit counter across RX/TX).
- **Auth:** `PRE_COMM (0x5B)` → `SET_PWD (0x5C)` (requires brief Power button press) → `AUTH (0x5D)`. Subsequent sessions perform silent `AUTH` with the stored 16-byte key without pressing Power.
- **BLE link parameters:**
  - Default on connect: `interval=12` (15 ms), `latency=0`, `timeout=200` (2.0 s supervision timeout).
  - After `requestConnectionPriority(CONNECTION_PRIORITY_BALANCED)`: `interval=24`–`39` (30–48.75 ms), `latency=0`, `timeout=500` (5.0 s supervision timeout).

---

## 2. Boards & Core Commands

| Board | ID |
| --- | --- |
| BLE | `0x04` (returned dynamically in `PRE_COMM`) |
| BMS1 | `0x07` |
| VCU | `0x16` |
| TFT | `0x23` |

| Command | Value | Meaning |
| --- | --- | --- |
| `CMD_READ` | `0x01` | Read register (payload = 1-byte length) |
| `CMD_WRITE` | `0x02` | Write register (ACK `0x05`, though `bms1:0x82` skips ACK) |
| `CMD_WRITE_NR` | `0x03` | Write register without response |
| `CMD_READ_ACK` | `0x04` | Read response |
| `CMD_WRITE_ACK` | `0x05` | Write ACK |
| `CMD_PRE_COMM` | `0x5B` | Pre-auth challenge & serial |
| `CMD_SET_PWD` | `0x5C` | Pairing key write (button confirmation) |
| `CMD_AUTH` | `0x5D` | Authenticate session |
| `CMD_NAVI` | `0x71` | TFT SimpleNavi (board `0x23`) |
| `CMD_BLE_CFG` | `0x6F` | BLE AirLock / Classic BT config & status (board `0x04`) |
| `CMD_ACC` | `0x79` | Power on/unlock (`01 00`) or off/lock (`02 00`) |

---

## 3. Verified Registers & Quirks

### VCU (`0x16`)

| Register | Name | Format / Quirk |
| --- | --- | --- |
| `0x17` / `0x18` / `0x19` | `FW_CTRL` / `FW_MCU` / `FW_BMS` | 2B version nibbles |
| `0x1C` | `rBool` | `bit 0` awake/unlocked, `bit 1` off/locked, `bit 2` charging, `bit 11` activated (`0x0801`/`0x0802` unplugged, `0x0805`/`0x0806` charging) |
| `0x1D` | `rFunBool` | `bit 0` TCS, `bit 2` AirLock **enabled** (NOT current lock state) |
| `0x1F` | `rFunBool3` | `bit 0` auto light, `bit 11` front lamp (flips in register with no effect on `"D"` StVZO model) |
| `0x2F` | `rFunBool4` | `bit 4` range display |
| `0x49` | `rAutoOff` | Minutes. Active BLE polling prevents the scooter's internal timer from firing, so `OpenF3` enforces idle auto-off app-side |
| `0x4A` | `rCustomKey` | Custom button action (read `2` on test unit) |
| `0x55` | `rBattery` | % |
| `0x57` | `rSpeed` | Speed (`0.1 km/h`) |
| `0x58` / `0x59` | `rError` / `rWarn` | Fault/warning codes |
| `0x5A` | `rGearMode` | Gear mode |
| `0x5D` | `rTailLight` | Tail light mode |
| `0x5E` | `rPreciseMileage` | **Do not use for trip/odo** — rose `3312 → 3408` while parked & charging |
| `0x5F` | `rLeftMileage` | `0.01 km` units (`4140` = `41.40 km`, ~2× optimistic) |
| `0x62` | `rMileage` | Odometer, `uint32 LE`, `0.1 km` units (`10675` = `1067.5 km`) |
| `0x66` | `rRideTime` | Seconds |
| `0x68` | `rSingleMileage` | Trip register |
| `0x6B` | `rBodyTemp` | `0.1 °C` units |
| `0x70` | `KERS` | `0` = Off, `1` = Weak, `2` = Strong |
| `0x74` | `rAlarmLevel` | Alarm sensitivity (read `2` on test unit) |
| `0x76` | `rVoiceVolume` | Read `50` on test unit (write stayed at `50`) |
| `0x77` | `playSound` | `WRITE_NR (0x03)`, `uint16 LE` sound ID. All tested IDs (`1, 2, 3, 4, 5, 8, 14, 31`) produce the **same beep** on F3 Pro D. No persistent state |
| cmd `0x79` idx `0x00` | `openAcc` / `closeAcc` | `01 00` = unlock/on, `02 00` = lock/off. No `0x79` ACK; cold wakeups take `> 600 ms`, so verify via `vcu:0x1C` with ATT Write-with-Response + up to 3 retries |

### BMS1 (`0x07`)

| Register | Name | Format / Quirk |
| --- | --- | --- |
| `0x13` | `rDesignCap` | `10 mAh` units (`1020` = `10.20 Ah`) |
| `0x59` | `rCycles` | Charge cycle count |
| `0x82` | `rChargeLimit` | `%`. Accepts `CMD_WRITE (0x02)` without always returning `0x05` ACK; verify via readback |
| `0x8A` | `rRemainCap` | `10 mAh` units (`1003` = `10.03 Ah`) |
| `0x8C` / `0x8D` | `rVolt` / `rCur` | `0.01 V` / signed `int16 LE` `0.01 A` (F3 Pro max power = **`1200 W`**). **Live-verified on F3 Pro D:** raw register is `-` when discharging (motor) and `+` when charging/regen (inverted from older Ninebot models); `ScooterBleClient` negates it so `+` = output / `-` = regen across `OpenF3` |
| `0x8F` | `rSOC` | Battery % |
| `0x94` | `rTimeFull` | Minutes remaining |
| `0x96` | `rTemps` | 2× `uint16 LE` °C (no `-20` offset) |
| `0xA0` | `rCellVolts` | 13× `uint16 LE` mV (13S pack) |

---

## 4. TFT Turn-by-Turn Navigation (`tft:0x23 cmd 0x71`)

Works natively with zero Segway subscription.

| Sub-index | Type | Payload | Notes |
| --- | --- | --- | --- |
| `0x00` | request | `0x01` (start) / `0x00` (stop) | ACKed with `(0x23, 0x00, b'')`. Scooter **beeps automatically** when starting or leaving nav screen |
| `0x01` | `writeNR` | `uint32 LE` total meters | Send on start or large route changes (`> 100 m`) |
| `0x03` | `writeNR` | 18 bytes LE: `u32 remM, u32 remS, u16 icon, u32 stepM, u16 trafficLights(0), u16 gps(1)` | Updates arrow, distance, ETA |
| `0x10` | `writeNR` | UTF-8 NUL-terminated (≤ 39B + `\0`) | `roadCur` (not the primary visible text line on F3 Pro D) |
| `0x24` | `writeNR` | UTF-8 NUL-terminated (≤ 39B + `\0`) | `roadNext` — **visible street/text line on F3 Pro D TFT** |
| `0x38` | `writeNR` | undocumented | Listed in `segway-ninebot-ble` as `setNaviText`; not yet probed |

### Text, distance & font quirks on F3 Pro D TFT
- `0x01` (`totalM`), `0x03` offset `0` (`remM`), `0x03` offset `4` (`remS`), and `0x03` offset `10` (`stepM`) are strictly **`uint32 LE` integers** (not nullable or string fields — sending extreme placeholder values can also disturb/drop the BLE link, so stick to normal numeric values and the `0x24` text slot).
- Invisible Unicode bidi/formatting marks (e.g. `U+202A`, `U+202C`, `U+2068`, `U+2069` inserted by Google Dialer around phone numbers) and emojis render as **tofu boxes (`□`)**. Strip `FORMAT`, `CONTROL`, `SURROGATE`, `PRIVATE_USE`, and `OTHER_SYMBOL` code points; printable ASCII (including spaces) and Latin-1 letters (`ä ö ü ß`) render cleanly.
- Java regex on Android ICU rejects `\0` inside `[...]` (`PatternSyntaxException`) — use `.replace('\0', ' ')` instead.

### Live-verified TFT icon IDs (swept `0`–`65` on F3 Pro D)

| ID | Meaning |
| --- | --- |
| `2` | Left turn |
| `3` | Right turn |
| `4` | Slight left / keep left |
| `5` | Slight right / keep right |
| `6` | Sharp left |
| `7` | Sharp right |
| `8` | U-turn (LHD / EU) |
| `9` | Straight / depart |
| `10` | Straight (dashed) |
| `11` | Roundabout (RHD / EU, general) |
| `12` | Roundabout (RHD / EU, exit straight ahead) |
| `15` | Arrive / destination |
| `16` | Tunnel |
| `17` | Roundabout (LHD / UK, general) |
| `18` | Roundabout (LHD / UK, exit straight ahead) |
| `19` | U-turn (RHD / UK) |
| `21` / `22` | Duplicate left / right turn |

IDs above `30` repeated existing icons.

---

## 5. Incoming Calls & Classic Bluetooth (AirLock / HFP)

- There is **no BLE incoming-call command** on the F3 Pro D.
- Native incoming-call display on the TFT works without the stock Segway app by enabling **Phone calls (HFP, `UUID=111F`)** on the scooter's Classic BT bond (`Segway ScooterXXXX`).
  - **Quirk:** The scooter has no call mic/speaker, so enabling HFP disconnects/fights Bluetooth headsets on incoming calls.
- With **Phone calls OFF (`connectionPolicy=0`)** and **Input device (HID `profile=4`) ON**:
  - Bluetooth headsets keep call audio cleanly.
  - The scooter's Classic BT link stays active and retries HFP every ~19 s (rejected by Android → stays ~12 s → disconnects with `hciReason: 19` → repeats).
  - Dual-mode radio stalls can occasionally drop **both** Classic BT and BLE simultaneously with `Appro LSTO` / `hciReason: 8` (`HCI_ERR_CONNECTION_TOUT`), even at `-55 dBm` (`ReTx: 0, NoRX: 0, NAK: 0`), followed by `status=62` (`HCI_ERR_CONN_FAILED_ESTABLISHMENT`) during reconnect.
  - `OpenF3` avoids HFP entirely by mirroring `CATEGORY_CALL` notifications onto `tft:0x23 cmd 0x71 idx 0x24` with optional `vcu:0x77` beep.

### Live-verified AirLock + Classic BT / BLE interaction (with Input device OFF & Phone calls OFF)
Disabling **both** *Input device* (HID `profile=4`) and *Phone calls* (HFP `UUID=111F`) on the scooter's Classic BT bond (`Segway ScooterXXXX`) in Android Bluetooth settings **eliminated all spurious BLE disconnects** (`0` `Appro LSTO` drops across 5+ hours of riding/standby; only drop was genuinely out of range at `-92 dBm`), while revealing how the scooter's AirLock state machine works:

1. **Deep sleep (no BLE client connected):**
   - With `OpenF3` paused/disconnected and *Input device* OFF, the scooter sends **zero Classic BT pings** (`51+ s` of total silence observed via wireless `adb logcat`).
   - Walking up to the scooter almost never triggers AirLock unless something wakes it (e.g. pressing Power or toggling phone Bluetooth OFF→ON).
2. **BLE wake → 6-shot rapid Classic BT AirLock burst:**
   - Every time `OpenF3` connects or sends a BLE poll to the scooter's BLE MAC, **~1.2 s later** the scooter fires **6 rapid Classic BT ACL pings** (from its Classic BT MAC) spaced **~1.27 s** apart (each attempts `bta_hh_co_open`, rejected by Android → `ACL_DISCONNECTED` with `hciReason: 22` after ~`0.33 s`), then relaxes to a **~7.7 s** idle cadence while BLE remains connected.
   - Those 6 back-to-back RSSI samples in ~6 s satisfy AirLock's consecutive-RSSI unlock filter when within the scooter's calibrated AirLock threshold — giving **reliable walk-up AirLock + zero BLE disconnects + zero headset hijacking** with *Input device* OFF + *Phone calls* OFF + `OpenF3` running.
3. **Physical Power button wake:**
   - Pressing Power while asleep wakes Classic BT (`+3.8 s` / `+6.4 s` / `+1.27 s` pings), and unlocking triggers an immediate HFP (`HeadsetStateMachine`) attempt once the TFT powers on.

### Live-verified AirLock registers (`ble:0x04 cmd 0x6F` & `vcu:0x16 reg 0x1D`)
- **`ble:0x04 cmd 0x6F`** (active on F3 Pro D; `cmd 0x6E` `getHIDRSSI 0x0B` returned no response):
  - `sub 0x01 (getInfo)` → 14 bytes: `03 00 <6B bonded phone Classic BT MAC LE> <6B scooter Classic BT MAC LE>`.
  - `sub 0x05 (rssiGet)` → 1 byte: `01` (current AirLock distance tier).
  - `sub 0x0D (getConnectMode)` → 1 byte: `00`.
  - Documented write subcommands (payloads untested — do not blindly write): `0x02 unlockEnable`, `0x03 rssiCali`, `0x04 rssiSet`, `0x0C setConnectMode`.
- **`ble:0x04` capability flags:** `0x4F (rFunSupBool2) = 0x0001`, `0x50 (rFunSupBool) = 0x2090`.
- **`vcu:0x16 reg 0x1D` (`rFunBool`, bit 2 = `0x0004`, `"Auto Key lock; Walk-away Auto-Lock"`):**
  - Live reversible test (`0x8935 → 0x8931 → 0x8935` via `CMD_WRITE_NR`): accepted write and read back cleanly, **but** `ble:0x6F getInfo` remained `03 00 ...` and Classic BT ACL pings continued — confirming `vcu:0x1D` bit 2 is only the VCU-side auto-lock flag, while the BLE Classic BT AirLock engine lives behind `ble:0x04 cmd 0x6F`.
- **Android restriction:** Normal apps cannot toggle **Input device (HID `profile=4`)** programmatically because `BluetoothHidHost.setConnectionPolicy(...)` requires `BLUETOOTH_PRIVILEGED`.
- *(Do not blindly write to `clearAllKeys 0x80` or `0x6E` commands.)*
