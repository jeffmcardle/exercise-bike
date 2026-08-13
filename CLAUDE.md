# CLAUDE.md

This file provides guidance to Claude Code (claude.ai/code) when working with code in this repository.

## What this is

Reverse-engineered BLE client for a **Nautilus R618 recumbent bike**, built from the
discontinued "Nautilus Trainer 2" Android app (`com.nautilus.omni` v1.2.0-47).

**Goal: a phone app / website showing realtime stats plus historical workout data.**
`nautilus_omni.py` is the reference implementation and protocol proof — it is not the
end product. Read "Building the phone app" below before designing that.

The bike used for all verification: `NAUTILUS B618` at `80:4B:50:BD:E5:6D`.

## Layout

| Path | What |
|---|---|
| `nautilus_omni.py` | The client. All protocol knowledge lives here, heavily commented with source citations. |
| `verify.py` | Offline regression suite. No bike needed. |
| `captures/` | Real BLE captures with the workout records they correspond to. Ground truth for calibration. |
| `decompiled/` | jadx output, 3,721 files. Protocol source of truth is `sources/com/nautilus/omni/bleservices/`. |
| `com.nautilus.omni_*.apk` | Original APK. |
| `android/` | The Android app (Kotlin + Compose). `OmniProtocol.kt` is a port of the Python; keep the two in step. |
| `android/…/OmniBle.kt` | GATT transport. Subscribes to **both** ACK and EVENT — the original app subscribed only to ACK, which is why it never saw live data. |
| `omni-bike-v*.apk` | Built debug APK for sideloading. |

## Commands

```bash
python3 verify.py                    # regression suite; run after touching protocol code
pip install bleak                    # only runtime dependency

python3 nautilus_omni.py scan        # find consoles, decode advertised state
python3 nautilus_omni.py info        # product / system / user data
python3 nautilus_omni.py sync        # download stored workout records
python3 nautilus_omni.py live --big  # realtime telemetry, giant digits
python3 nautilus_omni.py explore     # probe undocumented characteristics
```

Add `--address 80:4B:50:BD:E5:6D` to skip scanning, `--debug` to hexdump every packet.

Android app. The toolchain is local-only — **the system JVMs are JREs with no `javac`**,
so the build pins a downloaded JDK via `org.gradle.java.home` in `android/gradle.properties`.
Gradle and the JDK live under `~/.local/`; the SDK is at `~/Android/Sdk` (platform
android-36).

```bash
cd android && ~/.local/gradle/gradle-8.13/bin/gradle :app:assembleDebug
adb install -r app/build/outputs/apk/debug/app-debug.apk   # or sideload the APK
```

Re-decompiling (jadx installed at `~/.local/jadx/bin/jadx`):
```bash
~/.local/jadx/bin/jadx -d decompiled --show-bad-code -j 8 com.nautilus.omni_*.apk
```
Exits non-zero with 2 errors in unrelated third-party code; output is complete.

## Environment quirks

- `find` is `bfs` — it rejects `-newermt "-10 minutes"` and wants ISO 8601 timestamps.
- The Gradle launcher runs on system Java 25 and prints "restricted method" WARNINGs no
  matter which JDK the build is pinned to — harmless noise; filter with
  `grep -v "^WARNING"`.
- `bleak` exposes no `__version__`; use `importlib.metadata.version("bleak")`.

## Architecture: the protocol

Fully proprietary. **No FTMS** (`0x1826`) anywhere. The `00001816`/`00001818` UUIDs in
`decompiled/sources/com/ua/sdk/` belong to a bundled Under Armour SDK for third-party
heart-rate straps and have nothing to do with the console.

The R618 advertises service `44f8d44f-7e03-4baf-9cc1-bd5a9c7a076b` ("MY17 618 Bike").
`UnderArmourUtil.java:15` maps it to `RECUMBENT_BIKE` — the app's log string calling it
"Upright" is wrong.

### Two independent data paths

**This is the key architectural fact.** The console exposes two unrelated mechanisms,
and the app only ever used one of them.

**1. Stored-record sync** (what the app used) — request/response over three
characteristics. Every value is a workout AVERAGE or TOTAL. 300 records; index 0 is
newest.

**2. Live telemetry** (what the app ignored) — notifications on `CHAR_EVENT`. The app
stores this characteristic and reads only byte 1 for logging
(`OmniBLEService.java:837-843`); it never enables notifications. This is where realtime
stats come from.

### How much history is reachable

The user record's `num_workouts` field reports **300** and stays pinned there as new
workouts are added (record IDs climbed 415→418 while the count did not move), so it is a
ring-buffer capacity, not a live count.

But **only the most recent 256 records are addressable**: the request's record-index
field is one byte. Verified on hardware — index 255 returns a valid record, and index
256+ cannot be encoded. So roughly 44 records exist that no client can read, including
the original app.

Record IDs are a monotonic lifetime counter; index 0 is newest and
`record_id = newest_id - index`. On the reference bike: index 0 = #418 (2026-08-12),
index 255 = #163 (2024-03-29) — about 2.4 years of history.

`MAX_RECORD_INDEX` in `nautilus_omni.py` enforces this. The app instead does
`(byte) recordIndex`, truncating silently, while computing the checksum from the
untruncated value — so an out-of-range request reaches the console with a bad checksum
and comes back as "checksum was not correct" rather than anything meaningful.

### Characteristics

| UUID | Props | Role |
|---|---|---|
| `1717b3c0-…c51b` | write | command records |
| `35ddd0a0-…c51b` | read, notify | ACK |
| `4ed124e0-…c51b` | read | response records (latches last response) |
| `5c7d82a0-…c51b` | notify | **live telemetry** |
| `4e349c00-…c51b` | read | status; reads `00 00 00 00` at idle, app never touches |

Plus seven characteristics present on real firmware but absent from the entire APK:
`b8066ec0`, `d57cda20`, `a46a4a80`, `6be8f580` (notify), `5ec4e520` (read/write, reads
`ab cd 78 56`), `7241b880` (read, 20-byte counter block that ticks even at idle),
`ec865fc0` (write-without-response). Unexplored.

### Command/response framing

```
[0] length  [1] sequence  [2] checksum  [3] status  [4] command  [5..] TLV
```

Checksum makes the **whole packet sum to 0 mod 256**. Payload is TLV, little-endian,
parsed while `offset < length`.

Exchange cycle: write command → wait for ACK notify → if `ack[2] & 1` the console is
busy, re-read ACK every 500 ms → read the response record.

MY16/MY17 consoles (including the R618) do **not** need `REQUEST_BLE_ACCESS`; that is a
MY14-only handshake.

### Live frame (17 bytes, ~every 1.5 s while a workout runs)

```
11 20 00 60 42 01 00 00 57 d4 0a 9c 03 00 00 00 04
   │  │  └─seq×32──┘  │  └─A──┘ └────B─────┘  └─ resistance level
   │  └ event code    └ always 0
   └ length
```

- `[8:10]` u16 **A** — distance accumulator, wraps at 65536
- `[10:14]` u32 **B** — work/energy accumulator
- `[16]` resistance level, matches the console display (user-confirmed)

Event `0x09` is a console state change (`05 09 <user> <state> 00`); state 1 = workout
started, 0 = ended. Byte indices match the otherwise-unused `CONSOLE_STATE_EVENT_*`
constants in `OmniConstants.java`.

## Scaling — the house convention is hundredths

`avg_speed`, `distance`, `avg_power`, `weight` and `height` are all hundredths of their
unit. `Util.java:128,181` divides speed and distance by 100; **it never divides power,
weight or height**, so the original app displayed those wrong (`4325` rendered as
"4325 W" when it means 43.25 W). Do not replicate that bug.

Native units are imperial; `×1.6093440055847168` for metric. `units == 1` in user data
means the console *displays* metric, but the wire is always imperial.

## Calibration constants

```python
MILES_PER_COUNT  = 2.964653e-06   #   337,308 counts/mile
JOULES_PER_COUNT = 2.194351e-04   #     4,557 counts/joule
```

Solved from `captures/2026-08-12_ride3_record418_COMPLETE.log` against the record the
console stored for that ride (92 s, 11.03 mph, 36.60 W). Neither derivation involves
timing. Cross-checked to 2.4% on an independent ride. `verify.py` re-derives both.

To re-derive after a firmware change or on a different machine, capture a workout from
the state-1 event through "End Workout" without the link dropping, then:

```
MILES_PER_COUNT  = (avg_mph × covered_s / 3600) / A_total
JOULES_PER_COUNT = (avg_w × covered_s) / B_total
```

Use the record's `avg_speed` rather than its `distance` field — distance is quantised to
0.01 mi and only carries two significant figures on short rides.

## Traps that have already cost time

**The `[3:7]` field is NOT a clock.** It advances by exactly 32 every frame (58/58 and
43/43 in two captures) but the implied rate differs between rides (24.1 Hz vs 20.5 Hz vs
wall clock). It is a frame sequence number. An earlier revision treated it as a 24 Hz
clock, which made displayed speed read ~7% high, and because `MILES_PER_COUNT` had been
calibrated *against* that bad clock the two errors partly cancelled and hid each other.
**Derive rates from notification arrival time.** Cumulative distance/energy need no
timing at all and are the numbers to trust.

**Record 0 does not update mid-workout.** The console commits only on "End Workout" —
verified twice. Polling for live data does not work.

**`explore` mode drops the connection.** Polling 15 characteristics every second
alongside notifications killed a capture at 26.7 s of a 73 s ride. Use `live` (one
subscription, no polling) for anything that must not drop.

**The console RTC is ~1 hour off** system time. Records look like they didn't save if
you go looking by timestamp.

**`avg_cadence` is intermittently 0** (0, 0, 39, 35 across four records). There is no
cadence field in the live frame, so it cannot be recovered live either.

**TLV `0x36` (finish time) skips its first value byte**, then reads sec, min, hour —
`OmniBLEService.java:601-609`.

**Do not `pkill -f "nautilus_omni.py"`** — it matches and kills the calling shell too.

**Compose needs `windowInsetsPadding`** or the status line renders under the system
clock. Verified on a Pixel 9 Pro / Android 17.

## Android app status

v0.1 is **verified on hardware** (Pixel 9 Pro, Android 17 / SDK 37): scan by service
UUID, connect, notification subscribe, and live decode all work, showing 11.0 mph /
resistance 4 / 37 W / 0.10 mi against a real ride. logcat was clean — no GATT errors, no
dropped frames. The Android decode agrees with the Python one and with record #418.

Debugging: `adb logcat -v time | grep -iE "shamsway|BluetoothGatt"`. Screenshot with
`adb exec-out screencap -p > shot.png`. Note the phone must be unlocked for screenshots
to show the app rather than the always-on display.

- Diagnose USB debugging from the USB product ID: `lsusb | grep 18d1` — `4ee1` is MTP
  only (debugging OFF), `4ee2`/`4ee7` mean the ADB interface is present. This separates
  a cable/port problem from an Android-settings problem in one command.
- `screencap` returns full device resolution (1280x2856 on the Pixel 9 Pro); scale
  coordinates accordingly when computing `adb shell input tap`.
- The test device runs Android 17 (SDK 37) while the app targets 36 — installs and runs
  fine; no need to chase the newer platform.

Not built yet: history sync and storage, any charting, and a foreground service (so the
app currently holds the connection only while in the foreground — it uses
`FLAG_KEEP_SCREEN_ON` rather than a service).

## No write/control path exists

`OmniCommands.java` defines 8 commands, all reads. The entire APK contains exactly one
`writeCharacteristic` call site (`OmniBLEService.java:1246`) and it only ever sends
command records. There is no resistance setter. If control exists it is behind
`ec865fc0` or `5ec4e520`; **nothing has ever been written to those** — treat poking them
as a deliberate decision, not a casual experiment.

## Building the phone app

**Decided and built: a native Android app (Kotlin + Compose) in `android/`.**

Native was chosen over a PWA for three protocol-specific reasons, not general
preference: Web Bluetooth cannot see manufacturer advertising data (so no
console-state-before-connect), cannot hold a BLE connection with the screen off, and
needs HTTPS or `localhost` to expose `navigator.bluetooth` at all. If iPhone support
ever matters, iOS has no Web Bluetooth either — that forces native or a Raspberry Pi
bridge regardless, so it is not a reason to reconsider the web route.

- BLE allows **one connection at a time** — a bridge and a phone cannot both be attached.
- Realtime and history need different code paths: history is request/response and can run
  at connect time; realtime is notify-only and only produces data while a workout runs.
- Nothing is emitted at all until a workout starts on the console. An idle console is
  silent — that is not a bug.
- Calories only exist post-workout; there is no live calorie field.
- A full history pull is 256 sequential request/response round-trips at roughly 1-2 s
  each — call it 5-8 minutes. Sync once into local storage and thereafter fetch only
  records newer than the highest `record_id` you already hold; that is what the original
  app did (`BLECallbacksHandlerService.java:685-700`).
