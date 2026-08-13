# exercise-bike

A reverse-engineered Bluetooth LE client for the **Nautilus R618 recumbent
bike**, plus a native Android app for realtime stats.

Nautilus's official app for these consoles ("Nautilus Trainer 2") only
downloads post-workout summaries — it never reads the live telemetry stream
the console is broadcasting the whole time you're riding. This project does
both: it can sync historical workout records like the original app, and it
can show live speed/resistance/power while you ride, which no official app
ever did.

**Not affiliated with, endorsed by, or supported by Nautilus, Bowflex, or
Under Armour.** Built by observing Bluetooth traffic from a bike I own. Use
at your own risk — see [Disclaimer](#disclaimer).

## What's here

| Path | What |
|---|---|
| `nautilus_omni.py` | Python BLE client. Reference implementation of the protocol, scan/info/sync/live/explore modes. |
| `verify.py` | Offline regression suite for the protocol decode/encode logic — no bike required. |
| `android/` | Native Android app (Kotlin + Compose) showing realtime telemetry while you ride. |
| `captures/` | Real BLE captures paired with the workout records the console stored for them — used to calibrate distance/energy conversion constants. |

## Requirements

- A Nautilus/Bowflex console using the "Omni" BLE protocol (confirmed on a
  Nautilus R618; likely shared across the MY16/MY17 console family).
- Python 3.9+ and [`bleak`](https://github.com/hbldh/bleak) for the CLI client.
- Android Studio / a JDK 21 toolchain to build the Android app, or just
  sideload the prebuilt debug APK.

## Python client

```bash
pip install bleak

python3 nautilus_omni.py scan        # find consoles, decode advertised state
python3 nautilus_omni.py info        # product / system / user data
python3 nautilus_omni.py sync        # download stored workout records
python3 nautilus_omni.py live --big  # realtime telemetry, giant digits
python3 nautilus_omni.py explore     # probe undocumented characteristics
```

Add `--address AA:BB:CC:DD:EE:FF` to skip scanning (BLE scans can be slow to
find the right device), `--user N` to pick a console user slot (default 1),
and `--debug` to hexdump every packet.

Run the regression suite after touching any protocol code:

```bash
python3 verify.py
```

## Android app

The app scans for the console, connects, and shows live speed, resistance,
and power while you ride — nothing is emitted until a workout actually
starts on the console, so an idle bike will look silent.

```bash
cd android
gradle :app:assembleDebug     # or your local Gradle install / Android Studio
adb install -r app/build/outputs/apk/debug/app-debug.apk
```

`android/gradle.properties.example` shows the JDK toolchain setup — copy it
to `android/gradle.properties` and point `org.gradle.java.home` at a local
JDK 21 if your system `javac` isn't wired up.

History sync and charting aren't built yet; the app currently covers live
telemetry only.

## The protocol, in brief

The console exposes two unrelated mechanisms, and the original app only ever
used one of them:

1. **Stored-record sync** — request/response over a few characteristics.
   Every value is a workout average or total, committed only when a workout
   ends. This is what the Nautilus app does.
2. **Live telemetry** — notifications pushed every ~1.3 s while a workout is
   running, carrying a distance accumulator, an energy accumulator, and the
   current resistance level. The official app subscribes to this
   characteristic but only ever reads one byte of it for logging — it never
   decodes the live stream. This project does.

There's no known way to *set* resistance remotely: the entire original app
has exactly one BLE write call site, and it only ever sends read requests.

Full protocol notes — packet framing, characteristic UUIDs, calibration
constants, and the traps that cost real debugging time — live in
[`CLAUDE.md`](CLAUDE.md).

## Disclaimer

This is a hobby reverse-engineering project, not a commercial product. It
was built by capturing and decoding Bluetooth traffic from a bike the author
owns, for personal use. No warranty of any kind — see [LICENSE](LICENSE).
Bluetooth LE consoles vary by firmware and model year; nothing here is
guaranteed to work with hardware other than the one it was verified against.

## License

MIT — see [LICENSE](LICENSE). This covers the original code in this
repository only. It does not cover, and this repository does not
redistribute, any Nautilus/Bowflex application code, assets, or decompiled
output.
