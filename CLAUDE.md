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
| `android/…/ui/theme/` | `AppTheme` wrapper + Color/Type/Spacing tokens. Screens use `AppTheme.spacing.md` / `AppTheme.metrics.cadence`, never a raw dp or Color. |
| `android/…/ui/RideScreen.kt` | The live UI. `RidePhase` state model, landscape + portrait layouts, animated readouts. |
| `android/…/ui/SettingsSheet.kt` | `ModalBottomSheet`: dynamic-colour toggle, ride goal, resistance ceiling, HR pairing + zones. |
| `android/…/ui/RideChart.kt` | Live BPM line over the whole ride goal (Vico); cadence when no watch. |
| `android/…/HrBle.kt` | Standard BLE Heart Rate Profile client (`0x180D`/`0x2A37`) for the Fitbit Air. |
| `android/…/ui/HrZoneBar.kt` | Full-width raster-gradient heart-rate meter + `HrZoneConfig` boundaries. |
| `android/…/ui/RideTrace.kt` | Every sample of the ride it plots. Immutable, copy-on-append. |
| `android/…/health/` | Health Connect export. `RideRecords.kt` is the record mapping, `HealthConnectSync.kt` the client plus the dedupe guarantees, `RideRecorder.kt` the per-ride scalars and the cadence series. |
| `android/…/Energetics.kt` | The 22%-efficiency kcal estimate. Shared by the UI and the Health Connect export so the constant has one home. |
| `omni-bike-v*.apk` | Local debug builds, **gitignored**. Build with `./gradlew :app:assembleDebug`; do not commit them. |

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

Android app. Gradle 9.7.0 / AGP 9.3.1 / Kotlin 2.4.10, compiling against android-37.0.
**Use the wrapper** — `~/.local/gradle/gradle-8.13` is stale and its Gradle 8 cannot
apply AGP 9.

```bash
cd android && ./gradlew :app:assembleDebug
adb install -r app/build/outputs/apk/debug/app-debug.apk   # or sideload the APK
```

The toolchain is local-only and **the system JVMs are JREs with no `javac`**, so a JDK
has to come from somewhere else. That is now `gradle/gradle-daemon-jvm.properties`
(`toolchainVendor=JETBRAINS`, `toolchainVersion=25`, written by Android Studio's
`updateDaemonJvm`), which the foojay resolver in `settings.gradle.kts` auto-downloaded to
`~/.gradle/jdks/jetbrains_s_r_o_-25-amd64-linux.2`. **Daemon JVM criteria outrank
`org.gradle.java.home`**, so do not re-add that property to `gradle.properties` — setting
both just makes the effective JDK unguessable. The SDK is at `~/Android/Sdk`.

Two traps this replaced, worth remembering if the versions ever get rolled back:

- Kotlin ≤ 2.1.x dies on JBR 25 with a bare `IllegalArgumentException: 25.0.4` from
  `intellij.util.lang.JavaVersion.parse` — the message is just the version string, with
  no hint that the JVM is the problem. Kotlin 2.4.10 parses it fine.
- AGP 9 has **built-in Kotlin**: applying `org.jetbrains.kotlin.android` is now a hard
  error. Only `com.android.application` and `org.jetbrains.kotlin.plugin.compose` are
  applied, `android.kotlinOptions` is gone (use a top-level `kotlin { compilerOptions }`),
  and the Compose plugin version must match AGP's bundled Kotlin — 2.4.10 for AGP 9.3.1.

`compileSdk` is 37 because compose-bom 2026.08.00 requires it; `targetSdk` stays 36
deliberately, so lint's `OldTargetApi` warning is expected rather than a regression.

Re-decompiling (jadx installed at `~/.local/jadx/bin/jadx`):
```bash
~/.local/jadx/bin/jadx -d decompiled --show-bad-code -j 8 com.nautilus.omni_*.apk
```
Exits non-zero with 2 errors in unrelated third-party code; output is complete.

## Environment quirks

- `find` is `bfs` — it rejects `-newermt "-10 minutes"` and wants ISO 8601 timestamps.
- The "restricted method" WARNING spam from the Gradle launcher is **gone** as of Gradle
  9.7.0 (`./gradlew --version` now emits zero). `grep -v "^WARNING"` is harmless to keep
  in a pipeline but is no longer needed.
- `bleak` exposes no `__version__`; use `importlib.metadata.version("bleak")`.
- **The Bash tool's cwd resets between calls.** Every Gradle command needs its own
  `cd android &&` — the repo root has no `settings.gradle.kts` and fails with
  "does not contain a Gradle build".
- **zsh `nomatch` aborts the entire command when any glob fails to match.**
  `ls -d ~/a /b/*` with `/b/*` unmatched runs *nothing* and prints only the glob error,
  which reads as "`~/a` doesn't exist". Split the paths across calls before concluding
  anything is missing.
- Host `sleep` is blocked; use `adb shell 'sleep N'` to wait on the device.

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

Plus seven characteristics present on real firmware but absent from the entire APK.
**Six of them have now been probed read-only and none carries rider data** — do not
spend another ride on them (`captures/2026-08-13_probe_ride.log`):

| UUID | Props | What it actually does |
|---|---|---|
| `b8066ec0` `d57cda20` `a46a4a80` `6be8f580` | notify | Accept a CCCD write, then **never fire** — silent through a full 99 s workout |
| `5ec4e520` | read/write | **A read counter.** Byte 0 increments by exactly 1 per read (`b4 b5 b6 b7 b8` in one 0.7 s burst); `cd 78 56` is fixed. The documented "reads `ab cd 78 56`" was a snapshot of a value our own read had bumped |
| `7241b880` | read | 20-byte latched block, refreshed ~every 150 ms. Three free-running counters — `[1:3]` ~50 Hz, `[4:8]` ~44 Hz, `[8:12]` ~5 Hz — plus constants at `[12:16]` (`0x6E3`) and `[16:20]`. **All flat to <1% across a 1.43× cadence swing** |
| `ec865fc0` | write-without-response | Never touched. See "No write/control path" |

Standard services are worth knowing too: `0x180a` gives firmware **`R04.12.004P`**,
software `H65_R7`, model/hardware `NAUTILUS B618`, manufacturer `Nautilus, Inc.`

The upshot: **there is no hidden live-speed source.** The revolution counter (cadence),
B (work) and the resistance byte are everything the console exposes about the rider.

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

### Live frame (17 bytes, one per pedal revolution — NOT a fixed interval)

```
11 20 00 a0 51 01 00 20 8d 13 97 aa 04 00 00 00 04
   │  │  └─rev×32───┘ └──A───┘ └────B─────┘  └─ resistance level
   │  └ event code
   └ length
```

- `[3:7]` u32 **revolution counter**, +32 every frame, without exception. The
  console emits one frame per fixed pedal increment, so **the frame arrival rate
  is cadence** — the only place cadence exists live.
- `[7:10]` u24 **A** — **not distance and not usable.** Flat within a ride
  regardless of how it is ridden, but its rate is not a fixed constant either
  (see below). `[7]` is its fractional byte; `[8:10]` is the whole-count part and
  wraps at 65536.
- `[10:14]` u32 **B** — responds to cadence and resistance within a ride, but has
  **no stable absolute scale** across rides (see below). Directionally real,
  quantitatively uncalibrated.
- `[16]` resistance level, matches the console display (user-confirmed)

**A does not measure the rider — proven, see
`captures/2026-08-13_cadence_sweep.log`.** A deliberate 30 s easy / 30 s sprint /
30 s easy / resistance-4→9 ride:

| segment | frame/s | → rpm | A counts/s | B → W |
|---|---|---|---|---|
| easy L4 | 0.691 | 41.5 | 1022.1 | 37.6 |
| sprint L4 | 1.095 | 65.7 | 1022.7 | 45.7 |
| easy L4 | 0.753 | 45.2 | 1025.0 | 39.1 |
| easy L9 | 0.700 | 42.0 | 1022.9 | 48.4 |

A holds to 0.3% through a 58% cadence swing and a resistance change. The L9 row
is the control that isolates cadence from load: power +29%, frame rate +1.3%.

**But A is not a clock either**, and calling it one was the second wrong guess.
Its rate is stable within a session and shifts between them — far too much for an
oscillator:

| capture | rpm | A counts/s | B counts/s | console W | implied JPC |
|---|---|---|---|---|---|
| #416 (Aug 12) | 44.9 | 1157.4 | 190,265 | — | — |
| #418 (Aug 12) | 45.0 | 1207.3 | 194,945 | 36.60 | 1.88e-04 |
| #423 (Aug 13) | 48.7 | 1023.3 | 194,666 | 55.12 | 2.83e-04 |
| #424 (Aug 13) | 41.0 | 1024.3 | 170,684 | 40.29 | 2.36e-04 |

**Neither accumulator has a fixed scale.** #418 and #423 have B rates within 0.2%
of each other against console power of 36.60 W and 55.12 W — so `JOULES_PER_COUNT`
is not a constant, and a value solved from any single ride will simply be wrong on
the next one. Do not re-derive it and declare victory; that is the mistake this
whole line of investigation has now made twice.

**Cadence is the exception and the one live number that validates.** Frame rate
41.0 rpm against the console's own `avg_cadence` of 40 (a u8, so it rounds down)
on `captures/2026-08-13_calibration_steady.log` — 205 frames, 99% of the ride,
resistance fixed, cadence held to 2.4% across thirds.

**The console derives speed from power, not cadence.** Across six records spanning
36-55 W, `speed_mph = 2.325 × W^0.433` fits to 1.4%. Cadence predicts nothing:
34 rpm gave 12.01 mph while 40 rpm gave 11.64. So a mi/revolution constant cannot
exist — the R618's speedometer is a simulated road speed, not a wheel measurement.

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

`nautilus_omni.py` shipped this exact bug in its own printers until it was caught by
eye — the raw u16 was stored as `avg_power_w`, and a `_w` suffix on an unscaled value is
an invitation to print it as watts. It is `avg_power_raw` / `avg_power_watts` now, and
`verify.py` guards both the scaling and the absence of the old key.

## Calibration constants

```python
MILES_PER_COUNT  = 2.964653e-06   #   337,308 counts/mile  <-- INVALID, see below
JOULES_PER_COUNT = 2.194351e-04   #     4,557 counts/joule  <-- suspect
```

**`MILES_PER_COUNT` is not a distance constant and must not be used as one.** It was
solved as `distance / A_total`, but A is a 1023 Hz clock, so what it actually encodes is
*the calibration ride's average speed divided by 1023* — which is why every ride decodes
to a flat 10.9 mph. The "cross-checked to 2.4% on an independent ride" claim was
degenerate: both check rides averaged ~11-12 mph, so of course a clock reproduced them.
`verify.py`'s "cumulative distance reproduces record #418" passes for the same reason and
is a tautology (avg speed × duration = distance).

**`JOULES_PER_COUNT` is not a constant either** — see the rate table above. A textbook
calibration ride was run to fix it (`captures/2026-08-13_calibration_steady.log`, 5 min,
steady cadence, fixed resistance, 99% captured) and it yielded 2.36e-04, which is simply
that ride's number: #418 implies 1.88e-04 and #423 implies 2.83e-04 from near-identical B
rates. Re-deriving it from one more ride will produce one more wrong constant.

**There is currently no way to get trustworthy absolute speed, distance or power out of
the live stream.** What survives:

| quantity | status |
|---|---|
| **cadence** | solid — frame rate, validated against the console's own `avg_cadence` |
| **resistance** | solid — byte `[16]`, matches the display |
| power / speed / distance | directionally right, absolutely uncalibrated |

The stored-record path is unaffected and remains the source of truth for a finished ride;
it is the *live* derivation that has no footing. Anything better needs either an external
reference (a power meter, or a metronome-held cadence measured against the console) or
working out what actually varies A and B between sessions — the same-day pairs agree to
4% and 0.1%, so whatever it is, it is stable within a session.

To re-derive after a firmware change or on a different machine, capture a workout from
the state-1 event through "End Workout" without the link dropping, then:

```
MILES_PER_COUNT  = (avg_mph × covered_s / 3600) / A_total
JOULES_PER_COUNT = (avg_w × covered_s) / B_total
```

Use the record's `avg_speed` rather than its `distance` field — distance is quantised to
0.01 mi and only carries two significant figures on short rides.

## Traps that have already cost time

**The `[3:7]` field is NOT a clock — it is the revolution counter, and that is the
whole point.** It advances by exactly 32 every frame, and the observation that its
implied rate "differs between rides" (24.1 Hz vs 20.5 Hz) was the finding, misread as
noise: those rides had different cadences. Two earlier revisions got burned here — one
treated it as a 24 Hz clock, then the correction dismissed it as a meaningless sequence
number and threw away the cadence signal with it. **Rate of `[3:7]` = cadence; A = wall
clock.** The two fields are the exact opposite of what the first two revisions assumed.

**Record 0 does not update mid-workout.** The console commits only on "End Workout" —
verified twice. Polling for live data does not work.

**`explore` mode drops the connection.** Polling 15 characteristics every second
alongside notifications killed a capture at 26.7 s of a 73 s ride. Use `live` (one
subscription, no polling) for anything that must not drop.

**The console RTC is ~1 hour off** system time. Records look like they didn't save if
you go looking by timestamp.

**`avg_cadence` is intermittently 0** in stored records (0, 0, 39, 35 across four).
**Live cadence is fine though** — it is the frame arrival rate. Note the stored field
disagrees with it by ~16% (record #423 said 41 rpm against a measured 48.7 frames/min),
so treat `avg_cadence` as the unreliable one, not the frame rate.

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

That "11.0 mph" was the bug wearing a lab coat: A is a clock, so 10.9-11.0 is the only
value it can emit. Transport and framing were genuinely verified; the *number* was not.
**Agreement between the Python and Kotlin decoders proves nothing about correctness** —
they are ports of each other and share every assumption. Only the console's own stored
record is independent ground truth.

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

### UI layer (v0.2)

Material 3 + dynamic colour, wrapped by a single `AppTheme`. **Both** layouts exist and
branch on `BoxWithConstraints` (`maxWidth > maxHeight`) rather than on resource
qualifiers, so rotation needs no code change and there is no `layout-land` to keep in
sync. Landscape is ~952x427dp — only ~340dp of content height, which is why Disconnect
sits in the app bar and the settings sheet is two columns.

Orientation is `fullUser` (all four, honouring the system auto-rotate lock; `fullSensor`
ignores that lock). **It is paired with `android:configChanges` and must stay that way.**
Without it, every rotation destroys and recreates the activity: `onCreate` builds a fresh
`OmniBle`, the GATT connection drops and the `RideTrace` empties — mid-ride. This was
invisible while the app was pinned to `sensorLandscape`, because a 180° landscape flip is
not a configuration change. `uiMode` is deliberately left out of `configChanges`; handling
it would break the dark/light theme switch.

- `RidePhase` folds the three BLE signals into one state. `AnimatedContent` keys on
  phase *kind*, not the phase value — keying on the value re-runs the enter transition
  on every live frame.
- Numeric readouts must stay monospace with `fontFeatureSettings = "tnum"`. Proportional
  digits change width mid-animation and the whole readout twitches.
- `Scaffold` uses `WindowInsets.safeDrawing`, not the systemBars default — in landscape
  the cutout is on a side edge.
- Previews pass `dynamicColor = false`; Layoutlib has no wallpaper to derive from.
- `ui-tooling-preview` is `implementation`, not `debugImplementation` — the previews
  live in `main/`.
- Resistance is a **read-only meter, deliberately** (see "No write/control path"). The
  summary card's kcal is estimated from the work accumulator at ~22% efficiency and
  labelled with an asterisk; the console has no live calorie field, and since v0.8 the
  live screen shows no kcal at all.
- **RPM is the cadence readout, and MPH appears nowhere on the live screen.** Neither
  does MILES. Both derive from accumulator A, so both were constants dressed as
  measurements; showing a number that cannot move is worse than showing nothing. As of
  v0.8 the live screen is three full-width bands, identical in both orientations: the
  heart-rate meter along the top edge (its BPM is the biggest number on screen,
  `metricType.readout` in landscape / `primary` in portrait), the chart taking all the
  height in between, and the elapsed-time wave (`TimeBand` / `TimeWave`) along the
  bottom edge. The wave's label row is `0:25 ELAPSED` on the left edge, `REMAINING
  12:30` on the right edge (caption inboard, number outboard, so the two clocks
  mirror; past the goal it reads `OVER +1:23`), and the `MinorStat` readout
  "53 RPM · 4 / 20 RESISTANCE" centred between them in landscape — portrait cannot fit
  the three groups on one line, so the minor readout gets its own line above the
  clocks. RPM and resistance are deliberately that small: the stored record is the
  source of truth for them and mid-ride they are noise next to heart rate.
  There is no 96sp hero, no elapsed ring, no stat tiles and no kcal footnote on the
  live screen any more. The summary card still shows AVG RPM (hero) / PEAK RPM / AVG W
  / KCAL*. Cadence gets its own `MetricColors.cadence` role, Violet in the static
  palettes and collapsed onto `secondary` under dynamic colour, since the wallpaper has
  no fourth accent to give.
- **The elapsed wave is hand-drawn, and that was checked, not assumed.** Material 3
  Expressive's `LinearWavyProgressIndicator` is exactly this widget, but it only exists
  in material3 **1.5.0-alpha**; the stable 1.4.0 that compose-bom 2026.08.00 pins has
  the flat `LinearProgressIndicator` (with the M3 gap + stop dot) and no `Wavy*` class
  at all — verified by listing the resolved AAR's `classes.jar`, not just the sources.
  `TimeWave` copies the M3 shape (travelling sine for the done part, flat dimmed track
  with a gap, stop dot at the end) so swapping in the real component when 1.5 goes
  stable is a like-for-like change. Both animated values (sweep, wave phase) are read
  inside the `Canvas` draw lambda; the wave moves continuously, and reading them in
  composition would recompose the band at 60 Hz for the whole ride.
- **A Column puts a weighted child's unfilled share at the end, not in place.** The
  chart is the single `weight(1f)` child (fill = true) between the meter and the wave.
  Giving it `fill = false` and adding a weighted `Spacer` to "push the wave down" left
  the chart 70dp tall with 100dp of dead space *under* the wave — the spacer measured
  to zero and its share went to the bottom of the column. Seen on the Pixel.
- `LiveDecoder.Sample` still carries `speedMph` and `distanceMiles`. They are unused by
  the UI and documented as known-wrong; they stay only because the Health Connect export
  has not been rethought yet.
- Screenshot right after `adb install` catches the system "Updating…" dialog — wait for
  package optimisation first.

Not built yet: history sync and storage, historical charting, and a foreground service
(so the app currently holds the connection only while in the foreground — it uses
`FLAG_KEEP_SCREEN_ON` rather than a service). The Health Connect export is derived
from the live stream, so a ride done without the app connected never reaches it —
back-filling that needs the stored-record path, which does not exist yet.

### Live chart (v0.3, reshaped in v0.8)

One line — heart rate, or cadence when no watch is paired — over the **whole ride
goal**, drawn with **Vico 3.2.3** (`com.patrykandpatrick.vico:compose` +
`:compose-m3`). Vico 3 folded the old `:core` artifact into `:compose`; everything is
under `com.patrykandpatrick.vico.compose.*`.

`RideTrace` is an immutable value rebuilt on every frame rather than a mutable buffer,
so Compose sees a genuinely new object and `LaunchedEffect(trace)` is all the change
detection the chart needs. `MainActivity` owns it and clears it on the same three paths
that call `decoder.reset()`. It was a rolling five-minute window until v0.8; it is now
the whole ride, with a 6000-point backstop (same ceiling as `RideRecorder`).

**The x-axis is pinned to `0..goalSeconds`** by a custom `CartesianLayerRangeProvider`
(`RideRange` in `RideChart.kt`), so the plot fills in from the left as the ride goes on
— half the goal done, half the chart drawn — and stretches past the goal instead of
clipping. Label spacing is chosen per goal (`labelIntervalSeconds`): a 5-minute goal
labels every minute, a 30-minute one every five. Verified on the Pixel that the aligned
placer labels both range ends (`0:00` and the goal) despite what a read of its source
suggests — trust the screenshot over the code there.

History, because each step was a bug: it plotted speed until v0.6 — a flat line at
~10.9 on every ride, the accumulator-A bug in visual form, on screen for three versions
without anyone reading it as one — then cadence + power on independent y-axes, then
power was dropped in v0.8 for the same reason MPH left the readouts: B has no stable
scale across rides, so the watts trace was shape without a number.

Traps hit while building it:

- **Two frames in one second must replace, not nudge.** `RideTrace.plus` used to push
  a same-second sample to `x+1`. One frame per crank revolution means anything over
  60 rpm delivers more than one sample a second, so on the goal-width axis the line
  ran ~20 s ahead of the elapsed ring within a minute of an 84 rpm sprint (seen on the
  demo ride). Harmless on the old rolling window, which is why it survived. The later
  sample now overwrites the earlier one and x stays the clock.
- **Vico infers its x-step from the GCD of the x deltas** and throws "The x-values are too
  precise" past four decimal places (`CartesianChart.getDefaultXStep`). Feeding it raw
  fractional `elapsedSec` — a free-running double off notification arrival times — is
  exactly the input that blows up. `RideTrace.seconds` is therefore whole seconds, and
  `RideChart` pins `getXStep = { _, _, _ -> 1.0 }` so axis labels never depend on the
  console's frame cadence or on dropped frames. Use the three-arg `getXStep` overload; the
  one-arg one is deprecated.
- `LineCartesianLayer.rememberLine` is a **top-level extension** on the companion —
  importing `LineCartesianLayer` alone leaves it unresolved.
- `VerticalAxis.ItemPlacer.count`'s last parameter is `shiftTopLines: Boolean`, so a
  trailing lambda binds to *that*, not to the count. Pass `count = { n }` by name.
- **`count` is a ceiling, not a promise, and it trims to ugly values.** Asked for 8
  labels on the fixed 80–150 HR axis, the ~114dp landscape plot got 6: 80, 94, 108,
  122, 136, 150. `ItemPlacer.step(step = { 10.0 })` honours the step when it fits and
  otherwise widens it to a clean multiple (20), so the HR axis uses that; the label
  component also gets `padding = Insets(4.dp, 0.dp)` because the default vertical
  padding is what cost the plot its last two rows.
- `ProvideVicoTheme` takes no modifier and its content lambda is not a `ColumnScope`, so
  a `weight` for the chart has to be claimed by a wrapper outside it.
- `lineSeries` is deprecated in 3.x — use `lineModel`. Partial order maps to layer order:
  the first `lineModel` feeds the first layer.
- The chart is gated on `RideTrace.plottable` (≥2 points). Leaving composition on reset is
  what discards the model producer — otherwise a new ride flashes the previous ride's
  trace before the first frame lands.
- Adding a parameter *before* `modifier` trips lint's `ModifierParameter`. `trace` is
  required rather than defaulted, which keeps `modifier` the first optional parameter.
- **Every appended point animated up from zero** with the stock interpolator, which reads
  as the speed collapsing and recovering on each frame. `LineCartesianLayerDrawingModel`
  `.Entry.transform` resolves the previous value as `(from as? Entry)?.y.orZero`, and a
  just-arrived sample has a brand-new x, so `from` is null and `orZero` hands it 0.
  `AppendedPointSnapInterpolator` in `RideChart.kt` draws new x values at their real value
  and interpolates only the ones that were already on screen — which still smooths the
  rescale when a new maximum widens the y-axis. It is stateful, so each layer gets its own
  instance. `animationSpec = null` also kills the artifact, but it throws away the rescale
  animation with it; the animation fraction drives nothing else (ranges are recomputed per
  model, not lerped).

### Launcher icon

Adaptive icon only — a cyan gauge (`res/drawable/ic_launcher_foreground.xml`) on Ink,
with a `<monochrome>` layer so themed icons work. minSdk 26 means no raster fallbacks are
needed. Verified rendering on the Pixel via the App info screen.

**Lint's `ObsoleteSdkInt` on `mipmap-anydpi-v26` is a trap.** It says to drop the `-v26`
because minSdk is already 26; doing so makes the resource merger *silently* skip both
files — they never appear in `merged_res` — and the build fails with
`resource mipmap/ic_launcher not found` pointing at the manifest, which reads like a typo
rather than a folder-naming problem. Keep the qualifier and expect the warning.

### Health Connect sync (v0.4)

Finished rides are written to Health Connect as `ExerciseSessionRecord`
(`EXERCISE_TYPE_BIKING_STATIONARY`), `TotalCaloriesBurnedRecord`, and — since
v0.6 — `CyclingPedalingCadenceRecord`. No `SpeedRecord`/`PowerRecord`, so no
`WRITE_SPEED`/`WRITE_POWER` on the consent screen; **average power survives only
as prose in the session `notes`**, since Health Connect has no scalar power field.

**`DistanceRecord` was removed in v0.6 and must not come back.** It was built
from the `[8:10]` accumulator, so every ride filed roughly `10.9 mph × duration`
as though it were measured — fabricated data in a store other apps read and sum.
Nothing is lost against Google Fit goals either: **Move Minutes and Heart Points
both derive from the session's activity type and duration**, not from distance or
calories. Heart Points will read as moderate (~1/min) regardless of effort, since
intensity falls back to the activity type's MET when there is no heart rate.

Cadence is the one series that earns a place, because the arrival times *are* the
measurement rather than an interpolation over a scalar — one frame per crank
revolution. `RideRecorder` caps the buffer at `MAX_CADENCE_SAMPLES` (6000, over
two hours) so a forgotten connection cannot grow it without limit, and its
`avgCadenceRpm` is **time-weighted, not the mean of the samples** — frames bunch
up exactly where the rider sped up, so a plain mean is revolution-weighted and
reads high.

`androidx.health.connect:connect-client:1.1.0` (1.2.0-alpha05 exists; stable was
the right call for a phone app). Write-only — no `READ_*` permission is declared.

Calories are the 22%-efficiency estimate from `Energetics.kt`, since the console
reports none live. Note the semantics: `TotalCaloriesBurnedRecord` strictly means
total expenditure *including BMR*, while what we have is the activity's own cost
— nearer `ActiveCaloriesBurnedRecord`. Using the total type is what most fitness
apps read for a workout, but it can overlap with whatever a watch already logs
for the same window.

**No heart rate — that one really is not fixable.** The live frame has none, and
stored `avg_hr` (only if a strap was paired) is a post-hoc scalar with no
timestamps. Writing it would mean inventing samples, so `WRITE_HEART_RATE` is not
requested at all — an unused permission is just an extra scary line on the consent
screen. Resistance has no Health Connect record type; it goes in the notes.

Cadence *is* filed, as a real series — see above.

**Verify the API against the sources jar, not from memory.** Two signatures are
counterintuitive enough to cost a build each:

```bash
curl -sO https://dl.google.com/dl/android/maven2/androidx/health/connect/\
connect-client/1.1.0/connect-client-1.1.0-sources.jar
```

- `ExerciseSessionRecord` takes **`metadata` before `exerciseType`** — the
  opposite of every other record type, where metadata is last.
- `Device`'s first positional parameter is **`type`**, not `manufacturer`.
- Its primary constructor is `@RestrictTo internal`; the public one is a
  secondary constructor further down the file.

#### Nothing gets filed twice

Duplicate workouts inflate every downstream weekly total and have to be picked
out of the Health Connect UI one at a time. Three layers, in `RideRecords` and
`HealthConnectSync`:

1. **`clientRecordId`** seeded from `CompletedRide.id`, a pure function of the
   ride's start instant. Health Connect dedupes on it within a package, so a
   resubmission overwrites. The only layer that survives a process restart, and
   the one that actually guarantees the invariant.
2. **`clientRecordVersion` is set explicitly** (the ride's end-instant millis),
   not left at its `0` default. The documented rule is that the *higher* version
   wins, so leaving every insert at 0 makes a repeat a version tie — and
   tie-break behaviour is not something to bet a workout history on.
3. **Memo + mutex.** A set of synced ride ids short-circuits repeats before IPC;
   a `Mutex` serialises the auto-sync (console-state edge) against "Sync now" (a
   tap), which would otherwise both pass the memo check before either recorded
   itself. Ids are added only *after* `insertRecords` returns, so a failure stays
   retryable. `sync(force = true)` skips this layer only — never layer 1.

#### Traps hit while building it

- **`LiveDecoder`'s accumulators run from connection, not from workout start**,
  and it is reset on connect/disconnect/dismiss but *not* on the console's
  end-of-workout event. Two back-to-back workouts on one connection would file
  the second with both rides' distance and energy. `RideRecorder` zeroes against
  the first frame of each ride. Costs one frame (~0.005 mi); under-reporting by a
  rounding error beats double-reporting a whole workout.
- **The permissions-rationale activity is mandatory and fails invisibly.**
  Without it the provider rejects grants with
  `INVALID_PERMISSION_RATIONALE_DECLARATION`, which the client converts to a bare
  `SecurityException` — indistinguishable at the call site from a revoked grant.
  Needs *both* declarations: an intent filter on
  `androidx.health.connect.action.SHOW_PERMISSIONS_RATIONALE` for API < 34, and a
  `VIEW_PERMISSION_USAGE` + `category.HEALTH_PERMISSIONS` `<activity-alias>` for
  API 34+. Neither covers the other's range.
- **`<queries><package android:name="com.google.android.apps.healthdata" /></queries>`**
  is required for API 30-33. Without it `getSdkStatus` cannot see an installed
  provider and the install prompt loops forever. Irrelevant on 34+, where the
  provider is in the platform.
- **`SDK_UNAVAILABLE_PROVIDER_UPDATE_REQUIRED` also means "not installed at
  all"** on API 28-33 — `getSdkStatus` returns it whenever `isPackageInstalled`
  is false, despite the name. One Play Store trip fixes either, so they do not
  need separating. `SDK_UNAVAILABLE` is API 26-27 and work profiles: no path
  forward, disable the feature.
- **Auto-sync must not be awaited inside `LaunchedEffect(consoleState)`.** The
  next state change cancels the effect and the in-flight insert with it, and the
  ride goes unsaved with nothing to show for it. Launch it in the screen's scope.
- **A heterogeneous record list needs its element type pinned.** `listOf(session,
  distance, calories)` left to infer collapses to `IntervalRecord`, which is not
  public API, and Kotlin warns that leaking it will become an error. `build()` now
  uses `buildList` against the declared `List<Record>` return type, which pins it
  the same way while allowing the cadence record to be added conditionally — a
  series record with no samples is rejected by the provider.
- **`CyclingPedalingCadenceRecord` takes `metadata` last**, unlike
  `ExerciseSessionRecord` where it precedes `exerciseType`. Its `Sample` is
  `(time, revolutionsPerMinute)` and the rpm field is `@FloatRange(0..10_000)`, so
  values are clamped before insert — one bad decode should not get the whole
  batch rejected.
- **`buildFeatures { buildConfig = true }`** is needed for `BuildConfig.DEBUG`
  (off by default since AGP 8). That flag is what gates the test-ride button out
  of release builds.
- The auto-sync toggle is in **SharedPreferences, not `rememberSaveable`** like
  the other settings. Ride goal resetting on a cold start is cosmetic; this one
  resetting means rides silently stop being saved.

`DebugRide.today()` files a synthetic 20-minute ride **pinned to 07:00 today**
rather than `now()`, so repeated taps recompute the same id and overwrite one
record instead of littering. Paired with `force = true` so the tap actually
reaches the provider and layer 1 is what you observe working.

Hardware state: on a Pixel 9 Pro / Android 17 the app installs and launches
clean and declares exactly the three permissions. **The consent flow and a real
insert are not yet verified on hardware** — the phone was locked at the time.

### Live heart rate (v0.7)

A second GATT connection to anything broadcasting the standard **Heart Rate
Profile** — service `0x180D`, Heart Rate Measurement `0x2A37`, notify. Built
for a Fitbit Air with "Share heart rate" on (Google Health app → Connections),
but any Polar/Garmin-style strap speaks the same published spec, so for once
nothing needed reverse engineering. The console's one-central-at-a-time limit
is the console's; the phone holds both links simultaneously without issue.

- `HrBle.kt` is the client — notify-only, none of OmniBle's command machinery.
  `0x2A37` parsing: flags bit 0 picks u8 vs u16-LE BPM. A 0 reading is the
  sensor's "no contact" value and surfaces as null, as does any disconnect —
  the `bpm` flow never shows a stale number as live.
- Pairing is a **picker in the settings sheet, not connect-to-first-found** —
  any other wearable in the house broadcasting `0x180D` would hijack an
  auto-connect. The chosen MAC + name persist in SharedPreferences
  (`HrSettings`), and reconnection is by address with `autoConnect = true`,
  which hands the retry loop to the stack: the watch comes back whenever it is
  next in range. First-time pairing deliberately uses a direct connect — an
  autoConnect attempt has no timeout, and a first pairing that waits silently
  forever reads as broken.
- **The chart plots HR once the trace holds ≥2 real BPM samples**
  (`RideTrace.hasHeartRate`) **and falls back to cadence otherwise** — a
  watchless ride keeps its graph. HR gaps are NaN in `RideTrace.heartRateBpm`
  and get filtered out, so a watch that joins mid-ride draws a line starting
  partway along the goal-width axis. **The HR axis is fixed at 80–150 bpm**
  (`HR_AXIS_MIN/MAX`, guidelines every 10) rather than auto-scaled, so the
  same climb looks the same on every ride and a steady effort is a flat line
  instead of noise stretched to fill the plot; samples outside the window are
  clamped so a Peak spike pins to the top edge rather than drawing over the
  legend. The BPM readout above the chart always shows the true value.
- The zone bar (`HrZoneBar.kt`) uses **the user's own Fitbit boundaries, not a
  %-of-max model**: Light <118, Moderate 118–135, Vigorous 136–158, Peak 159+
  (defaults in `HrSettings`, sliders in settings). Matching Fitbit's numbers
  keeps this bar and the watch's own app scoring a ride identically. The four
  zones get equal widths with a piecewise-linear marker, because the bpm spans
  are wildly unequal (Light covers ~90 bpm, Moderate ~18). The settings
  callbacks drag uphill boundaries along rather than letting zones invert.
- Since v0.8 the bar is a **full-width raster meter** drawn in one `Canvas`,
  sitting at the top of the ride screen: a cool-to-hot gradient with a colour
  stop at each zone's *centre* (so a boundary is a 50/50 blend), quantised
  into 4dp cells with 2dp gaps, lit from the left edge up to the BPM marker
  and dimmed to `DIM_ALPHA` beyond it, with one dark cell per zone boundary as
  a tick. The cell under the marker is split at the line so the fill edge is
  exactly where the marker is. The animated position is read *inside the draw
  lambda*, so the 700 ms sweep invalidates drawing only — never composition.
- Zone colours are a fixed cool-to-hot ramp that ignores the wallpaper; the
  `heartRate` accent falls back to `colorScheme.error` under dynamic colour —
  the one M3 role that stays red-toned no matter the wallpaper, and red is
  what heart rate reads as.
- Before the Canvas rewrite the marker used the **lambda `Modifier.offset`
  overload** to keep the sweep out of composition (lint's
  `UseOfNonLambdaOffsetOverload` catches the non-lambda version). Same rule
  now, different form: animated state is read in the draw lambda, not above it.
- **The stale-GATT-cache trap, seen on real hardware.** The Fitbit app holds
  its own link to the watch, so our connect attaches to that ACL in ~1 ms and
  "service discovery" answers from the stack's cached db in ~6 ms — cached
  from before "Share heart rate" was ever enabled, i.e. Fitbit's proprietary
  services (`fd00`, `ff00`) and **no `0x180D`**. The first build read that as
  "not a heart-rate device" and gave up. `HrBle` now calls the hidden
  `BluetoothGatt#refresh()` (reflection — the workaround every BLE library
  ships) and rediscovers, at which point `180d` appears and the CCCD write
  returns 0. Diagnose with `adb logcat | grep shamsway.hr` — it logs the
  service list on every discovery pass.
- **The HR link follows the ride, not the app.** A subscribed HR client keeps
  the watch's optical sensor at continuous workout-grade sampling — the
  documented battery cost of heart-rate sharing — while the phone-side cost is
  negligible (the link rides the ACL the Fitbit app holds anyway). So the link
  is torn down on the workout-end edge (console 1→0) and re-opened on
  workout-start, with the launch-time connect covering the pre-ride readout.
  Deliberately **not** tied to `onStop`: the bike link survives a mid-ride app
  switch and HR must too, or a 30-second text-message detour punches a hole in
  the trace for no battery win.
- Health Connect `HeartRateRecord` export is **not built yet**. The live
  stream now has real timestamped samples, so the "not fixable" verdict above
  no longer holds — it is the natural follow-up, and would also fix Heart
  Points falling back to the activity-type MET.

Debug builds get a **demo ride** (settings sheet → Demo ride): `DemoScript`'s
four-minute warm-up/effort/sprint/recovery loop, synthesized as real
`Event.Live` frames through the production decoder — the emission interval *is*
the cadence and the work-delta *is* the power, so `delay()` is the entire
simulation. It exists because emulators have no Bluetooth (the live screen is
otherwise unreachable on one) and a UI tweak should not cost a workout. Demo
rides never reach Health Connect — the recorder is cleared, never completed —
and the demo overrides `bpm`/`hrPaired` so the zone bar and BPM chart run
without the watch. Verified end-to-end on the Pixel: zone bar, marker position,
and chart all match the script's targets to the second.

Hardware state: **pairing and live BPM are verified against the real Fitbit
Air** (Pixel 9 Pro) — scan finds it, pairing sticks, auto-reconnect on launch
works through the cache-refresh path, and the settings sheet showed a live
"Connected · 80 bpm". Still unverified: the zone bar and BPM chart during an
actual ride, and the mid-ride dropout / reconnect path. One watch caveat to
keep an eye on: the saved address came from the `0x180D` advertisement, which
may be a rotating RPA — if reconnect-by-address ever stops finding the watch
after a day or two, that is why, and the fix is a short rescan fallback.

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
