#!/usr/bin/env python3
"""
verify.py -- offline regression checks for nautilus_omni.py.

Needs no bike. Two halves:

  1. Packet conformance: every command this tool builds must be byte-identical
     to the arrays hardcoded in the decompiled app
     (decompiled/sources/com/nautilus/omni/bleservices/OmniBLEService.java:42-51).

  2. Calibration: re-derives MILES_PER_COUNT and JOULES_PER_COUNT from the
     preserved capture in captures/ plus the workout record the console stored
     for that same ride, and checks nautilus_omni.py still agrees.

Run:  python3 verify.py
"""

import re
import struct
import sys

import nautilus_omni as n

CAPTURE = "captures/2026-08-12_ride3_record418_COMPLETE.log"

# Ground truth: workout record #418, read off the console immediately after the
# ride captured in CAPTURE. avg_speed is used rather than the distance field
# because distance is quantised to 0.01 mi (2 significant figures here).
REC_ELAPSED_S = 92
REC_AVG_MPH = 11.03
# Record #424, the 5-minute steady calibration ride. avg_cadence is a u8, so
# 40 means the true value is somewhere in [40.0, 41.0).
REC424_RPM = 40
REC_AVG_W = 36.60

fails = []


def check(name, got, want, tol=None):
    ok = (abs(got - want) <= tol) if tol is not None else (got == want)
    print(f"  {'PASS' if ok else 'FAIL'}  {name}")
    if not ok:
        print(f"          got  {got!r}\n          want {want!r}")
        fails.append(name)


def j(*b):
    """Java signed bytes -> unsigned bytes."""
    return bytes((x & 0xFF) for x in b)


print("packet conformance vs OmniBLEService.java")
check("REQUEST_BLE_ACCESS", n.cmd_request_ble(),      j(5, 1, -17, 0, 11))
check("GIVEUP_BLE_ACCESS",  n.cmd_giveup_ble(),       j(5, 2, -19, 0, 12))
check("CLEAR_NVM_FLAGS",    n.cmd_clear_nvm_flags(),  j(5, 2, -25, 0, 18))
check("GET_STATUS",         n.cmd_get_status(),       j(5, 3, -21, 0, 13))
check("GET_PRODUCT_DATA",   n.cmd_get_product_data(), j(5, 4, -30, 0, 21))
check("GET_SYSTEM_DATA",    n.cmd_get_system_data(),  j(5, 5, -33, 0, 23))
check("GET_USER_DATA(0)",   n.cmd_get_user_data(0),   j(7, 6, -77, 0, 24, 40, 0))

# getUserData checksum is (-77 - userIndex); getWorkoutData negates
# (userIndex + 125 + recordIndex + 20) mod 256.
ok = all(n.cmd_get_user_data(u)[2] == ((-77 - u) & 0xFF) for u in range(8))
check("GET_USER_DATA checksum formula, users 0-7", ok, True)

ok = True
for u in range(4):
    for r in (0, 1, 5, 40, 255):
        want = ((((u + 125 + r + 20) % 256) ^ -1) + 1) & 0xFF
        p = n.cmd_get_workout_data(u, r)
        ok &= (p[2] == want and p[6] == u and p[8] == r and p[0] == 10 and p[1] == 20)
check("GET_WORKOUT_DATA checksum formula, 20 combos", ok, True)

for name, pkt in [("status", n.cmd_get_status()),
                  ("workout", n.cmd_get_workout_data(3, 17)),
                  ("user", n.cmd_get_user_data(2))]:
    check(f"{name} packet sums to 0 mod 256", sum(pkt) % 256, 0)

print("\nTLV decode")
rec = bytearray([0, 20, 0, 0, n.CMD_GET_WORKOUT_DATA])
payload = (bytes([n.T_WORKOUT_RECORD_ID]) + struct.pack("<H", 415)
           + bytes([n.T_WORKOUT_DATE, 12, 8]) + struct.pack("<H", 2026)
           + bytes([n.T_WORKOUT_FINISH_TIME, 0x00, 13, 56, 15])
           + bytes([n.T_WORKOUT_ELAPSED_TIME]) + struct.pack("<H", 1656)
           + bytes([n.T_WORKOUT_DISTANCE]) + struct.pack("<H", 539)
           + bytes([n.T_WORKOUT_AVG_SPEED]) + struct.pack("<H", 1171)
           + bytes([n.T_WORKOUT_AVG_POWER]) + struct.pack("<H", 4325))
rec += payload
rec[0] = len(rec)
rec[2] = n._checksum(rec)
w = n.parse_workout(bytes(rec))
check("record id", w["record_id"], 415)
check("finish time skips its first value byte",
      (w["hour"], w["minute"], w["second"]), (15, 56, 13))
check("distance scaling (hundredths of a mile)", w["distance_mi"], 5.39, 1e-9)
check("speed scaling (hundredths of mph)", w["avg_speed_mph"], 11.71, 1e-9)
# Util.java scales speed and distance but not power, so the original app showed
# this exact value as "4325 W". Guarding it is the whole point of this check.
check("power scaling (hundredths of a watt)", w["avg_power_watts"], 43.25, 1e-9)
check("raw power is not named as watts", "avg_power_w" in w, False)
try:
    n.parse_workout(bytes([5, 20, 0, 2, 25]))
    check("status byte 2 raises OmniError", False, True)
except n.OmniError as e:
    check("status byte 2 raises OmniError", str(e), "no workout record")

print("\ncalibration re-derived from " + CAPTURE)
try:
    frames = [bytes.fromhex(m.group(1).replace(" ", "")) for m in
              (re.search(r"raw <- ([0-9a-f ]+)", l) for l in open(CAPTURE)) if m]
except FileNotFoundError:
    print(f"  SKIP  {CAPTURE} not found")
    frames = []

if frames:
    d = [f for f in frames if f[1] == n.EVENT_LIVE]
    check("live frames in capture", len(d), 59)

    deltas = set()
    prev = None
    for b in d:
        c = struct.unpack_from("<I", b, 3)[0]
        if prev is not None:
            deltas.add(c - prev)
        prev = c
    check("sequence field advances by exactly 32 every frame", deltas, {32})

    A0 = struct.unpack_from("<H", d[0], 8)[0]
    B0 = struct.unpack_from("<I", d[0], 10)[0]
    total_A, prev = 0, A0
    for b in d[1:]:
        A = struct.unpack_from("<H", b, 8)[0]
        total_A += (A - prev) % 65536
        prev = A
    total_B = struct.unpack_from("<I", d[-1], 10)[0] - B0
    check("A_total", total_A, 93468)
    check("B_total", total_B, 15084775)

    # The capture spans len(d)-1 frame intervals out of len(d) in the workout.
    covered = REC_ELAPSED_S * (len(d) - 1) / len(d)
    mpc = (REC_AVG_MPH * covered / 3600) / total_A
    jpc = (REC_AVG_W * covered) / total_B
    print(f"        derived MILES_PER_COUNT  = {mpc:.6e}"
          f"  ({1/mpc:,.0f} counts/mile)")
    print(f"        derived JOULES_PER_COUNT = {jpc:.6e}"
          f"  ({1/jpc:,.0f} counts/joule)")
    check("MILES_PER_COUNT matches nautilus_omni.py",
          n.MILES_PER_COUNT, mpc, mpc * 1e-4)
    check("JOULES_PER_COUNT matches nautilus_omni.py",
          n.JOULES_PER_COUNT, jpc, jpc * 1e-4)

    # This check used to be called "cumulative distance reproduces record #418",
    # which read as physical validation and is pure algebra: MILES_PER_COUNT is
    # *defined* six lines up as (distance / total_A), so multiplying it back by
    # total_A cannot fail unless the check above already has. A green test named
    # after a false claim is how the A-is-distance error survived v0.1 to v0.5.
    # Kept, labelled honestly, as a guard on the arithmetic and nothing more.
    check("MILES_PER_COUNT round-trips (algebraic identity, not evidence)",
          total_A * n.MILES_PER_COUNT,
          REC_AVG_MPH * covered / 3600, 1e-4)


# ---------------------------------------------------------------------------
# Live-frame semantics.
#
# The checks above can all pass while the decode is physically meaningless --
# they did, for four versions. These assert what the fields *are*, using the
# two captures where the bike was ridden deliberately rather than steadily.
# ---------------------------------------------------------------------------

def timed_frames(path):
    """[(t_seconds, frame)] for live frames, pairing each hexdump with the
    timestamped line the tool printed for it."""
    out, last = [], None
    for line in open(path):
        m = re.search(r"raw <- ((?:[0-9a-f]{2} )+[0-9a-f]{2})", line)
        if m:
            b = bytes.fromhex(m.group(1).replace(" ", ""))
            if len(b) >= 17 and b[1] == n.EVENT_LIVE:
                last = b
            continue
        m = re.match(r"\[\d\d:\d\d:\d\d\] t=\s*([\d.]+)s", line)
        if m and last is not None:
            out.append((float(m.group(1)), last))
            last = None
    return out


def intervals(rows):
    """[(dt, dA, revs)] per frame-to-frame gap."""
    a = lambda b: int.from_bytes(b[7:10], "little") / 256
    s = lambda b: int.from_bytes(b[3:7], "little")
    return [(rows[i + 1][0] - rows[i][0],
             (a(rows[i + 1][1]) - a(rows[i][1])) % 65536,
             (s(rows[i + 1][1]) - s(rows[i][1])) / 32)
            for i in range(len(rows) - 1)]


print("\nlive-frame semantics")
SWEEP = "captures/2026-08-13_cadence_sweep.log"
STEADY = "captures/2026-08-13_calibration_steady.log"
try:
    sweep, steady = timed_frames(SWEEP), timed_frames(STEADY)
except FileNotFoundError as e:
    print(f"  SKIP  {e.filename} not found")
    sweep = steady = []

if sweep:
    # Contiguous 20s blocks, NOT frames sorted by cadence. Sorting per-frame is
    # the obvious approach and it is wrong: cadence is revs/dt and A rate is
    # dA/dt, so the log's 0.1s timestamp quantisation lands in both
    # denominators. Ranking on one then measuring the other reads that shared
    # rounding error as a 6.5% slope that is not there. Aggregating over a
    # block telescopes the dt sum to (t_last - t_first), leaving ~0.5% error.
    BLOCK = 20.0
    t0 = sweep[0][0]
    blocks = {}
    for (dt, dA, revs), (t, _) in zip(intervals(sweep), sweep):
        blocks.setdefault(int((t - t0) // BLOCK), []).append((dt, dA, revs))
    rate = lambda g: (sum(x[1] for x in g) / sum(x[0] for x in g),
                      sum(x[2] for x in g) / sum(x[0] for x in g) * 60)
    stats = [rate(g) for g in blocks.values() if len(g) >= 5]
    (a_slow, rpm_slow) = min(stats, key=lambda s: s[1])
    (a_fast, rpm_fast) = max(stats, key=lambda s: s[1])
    print(f"        {len(stats)} blocks of {BLOCK:.0f}s")
    print(f"        slowest block {rpm_slow:5.1f} rpm -> A {a_slow:7.1f} c/s")
    print(f"        fastest block {rpm_fast:5.1f} rpm -> A {a_fast:7.1f} c/s")

    # The sweep has to actually contain a cadence swing, or the rest proves
    # nothing -- this is the guard the original "independent ride" lacked.
    check("sweep capture spans a real cadence range (>1.3x)",
          rpm_fast / rpm_slow > 1.3, True)
    # ...and across that swing A must not move. If this ever fails, A responds
    # to the rider after all and the whole conclusion is back open.
    check("A is independent of cadence (within 2%)",
          abs(a_fast - a_slow) / a_slow < 0.02, True)
    check("A is not a distance accumulator",
          abs(a_fast / a_slow - rpm_fast / rpm_slow) > 0.3, True)

if steady:
    iv = intervals(steady)
    rpm = sum(x[2] for x in iv) / sum(x[0] for x in iv) * 60
    print(f"        steady ride cadence {rpm:.1f} rpm, "
          f"console avg_cadence {REC424_RPM}")
    # avg_cadence is a u8, so the console's 40 covers [40.0, 41.0).
    check("frame rate is cadence (matches console avg_cadence)",
          REC424_RPM <= rpm < REC424_RPM + 1.5, True)

print()
if fails:
    sys.exit(f"{len(fails)} FAILED: {', '.join(fails)}")
print("all checks passed")
