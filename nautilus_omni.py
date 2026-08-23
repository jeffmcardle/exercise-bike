#!/usr/bin/env python3
"""
nautilus_omni.py -- talk to a Nautilus / Bowflex "Omni" console over BLE.

Reverse-engineered from Nautilus Trainer 2 v1.2.0-47 (com.nautilus.omni).
Target hardware: Nautilus R618 recumbent bike (MY17 "B618" service).

What this protocol is:
    Two separate things live on this console.

    1. A *stored-record sync* protocol, which is all the app uses. The
       console keeps completed-workout summary records in NVM and the app
       downloads them afterwards. Every metric there is an AVERAGE or TOTAL.
       A record is only committed when the workout ENDS -- polling record 0
       mid-ride returns the previous workout, verified on hardware.

    2. A *live telemetry stream* on the EVENT characteristic, which the app
       never subscribes to. While a workout runs the console pushes a
       17-byte frame every ~1.33 s carrying a clock, a distance accumulator,
       a work accumulator and the current resistance level. See `live`.

    There is still no command that SETS resistance -- the app has exactly
    one write path and it only sends read requests. Several undocumented
    characteristics remain unprobed; see UNDOCUMENTED and `explore`.

Usage:
    pip install bleak
    python3 nautilus_omni.py scan              # live console state from adverts
    python3 nautilus_omni.py info              # product/system/user data
    python3 nautilus_omni.py sync              # download workout records
    python3 nautilus_omni.py live              # LIVE telemetry while riding
    python3 nautilus_omni.py monitor           # poll record 0 (post-ride only)
    python3 nautilus_omni.py explore           # dump every notifying char

Add --address AA:BB:CC:DD:EE:FF to skip the scan, --user N to pick a console
user slot (default 1), and --debug to see every packet in hex.
"""

import argparse
import asyncio
import struct
import sys
import time
from datetime import datetime

try:
    from bleak import BleakClient, BleakScanner
except ImportError:
    sys.exit("bleak is not installed.  Run:  pip install bleak")


# ---------------------------------------------------------------------------
# GATT UUIDs
#   evidence: com/nautilus/omni/bleservices/ble/OmniGattAttributes.java
# ---------------------------------------------------------------------------

# Per-model "identity" services. The console advertises exactly one of these;
# it carries no characteristics of its own that we need -- it just tells you
# which machine you're talking to. The record characteristics below live on
# the console regardless of model.
MACHINE_SERVICES = {
    "ac8f2400-9804-11e3-b25b-0002a5d5c51b": "MY14 Bike / Elliptical",
    "4b2387a0-be8e-11e3-8039-0002a5d5c51b": "MY14 Treadmill",
    "219fbae0-9df6-11e5-a87d-0002a5d5c51b": "MY16 Bike / Elliptical",
    "4f61e700-9df6-11e5-b820-0002a5d5c51b": "MY16 Treadmill",
    "19df5b20-31c7-11e6-a336-0002a5d5c51b": "MY16 Treadmill (International)",
    "7df7a3f7-f013-492f-a58e-68a8f078ab96": "E628 Elliptical (International)",
    "b1f93401-d4bd-4839-b7d7-b7434e9656cc": "UR628 Upright Bike (International)",
    "386c91ac-d22c-4b23-9325-e39a3c456003": "MY16 Recumbent Bike (International)",
    "f12f71ab-c228-45f2-98a2-6654f9adbe78": "MY17 T618 Treadmill",
    "3d455463-07ab-4bce-a678-a33c433a5973": "MY17 E618 Elliptical",
    "44f8d44f-7e03-4baf-9cc1-bd5a9c7a076b": "MY17 618 Bike  <-- R618",
    "89e14b5e-a841-48ad-b580-935f4545fffc": "MY17 T616 Treadmill",
    "3a1a1d3f-3d83-4c43-aa7b-81664ed75ec8": "MY17 E616 Elliptical",
    "f755c9cf-e1fc-4ecd-8d90-f2d7ebf56b81": "MY17 UR616 Upright Bike",
}

# The actual protocol endpoints -- identical across every model.
CHAR_COMMAND = "1717b3c0-9803-11e3-90e1-0002a5d5c51b"  # write  : command records
CHAR_ACK     = "35ddd0a0-9803-11e3-9a8b-0002a5d5c51b"  # notify : "command done/busy"
CHAR_DATA    = "4ed124e0-9803-11e3-b14c-0002a5d5c51b"  # read   : response records
CHAR_EVENT   = "5c7d82a0-9803-11e3-8a6c-0002a5d5c51b"  # notify : console events
CHAR_STATUS  = "4e349c00-999e-11e3-b341-0002a5d5c51b"  # (app never touches this)
CHAR_UNIQUE  = "e3f9af20-2674-11e3-879e-0002a5d5c51b"  # read   : console unique id

# Characteristics that exist on real R618 firmware but appear NOWHERE in the
# APK -- not in OmniGattAttributes.java, not in any resource. The app is a
# sync-only client and simply ignores them. If live telemetry or resistance
# control exists on this console, it is behind one of these. Read-only probing
# is safe; writing to them is not characterised, so this tool never does.
UNDOCUMENTED = {
    "b8066ec0-9803-11e3-8346-0002a5d5c51b": "undocumented (notify)",
    "d57cda20-9803-11e3-8426-0002a5d5c51b": "undocumented (notify)",
    "a46a4a80-9803-11e3-8f3c-0002a5d5c51b": "undocumented (notify)",
    "6be8f580-9803-11e3-ab03-0002a5d5c51b": "undocumented (notify)",
    "5ec4e520-9804-11e3-b4b9-0002a5d5c51b": "undocumented (read/write) - reads ab cd 78 56",
    "7241b880-a560-11e3-9f31-0002a5d5c51b": "undocumented (read) - 20B counter block",
    "ec865fc0-9803-11e3-8bf6-0002a5d5c51b": "undocumented (write-without-response)",
}

FRIENDLY = {
    CHAR_COMMAND: "COMMAND", CHAR_ACK: "ACK", CHAR_DATA: "DATA",
    CHAR_EVENT: "EVENT", CHAR_STATUS: "STATUS", CHAR_UNIQUE: "UNIQUE-ID",
}

# The MY17/MY16 consoles are the ones that ACK. MY14 uses a lock/release
# handshake instead (REQUEST_BLE_ACCESS) -- not needed for the R618.
MY14_SERVICES = {
    "ac8f2400-9804-11e3-b25b-0002a5d5c51b",
    "4b2387a0-be8e-11e3-8039-0002a5d5c51b",
}


# ---------------------------------------------------------------------------
# Command codes -- OmniCommands.java
# ---------------------------------------------------------------------------
CMD_REQUEST_BLE_ACCESS = 11
CMD_GIVEUP_BLE_ACCESS  = 12
CMD_GET_STATUS         = 13
CMD_CLEAR_NVM_FLAGS    = 18
CMD_GET_PRODUCT_DATA   = 21
CMD_GET_SYSTEM_DATA    = 23
CMD_GET_USER_DATA      = 24
CMD_GET_WORKOUT_DATA   = 25

# TLV data-type tags -- OmniConstants.java
T_PRODUCT_CONSUMER_VARIANT = 11
T_PRODUCT_HW_VARIANT       = 12
T_PRODUCT_MFG_NAME         = 13
T_PRODUCT_MODEL_NAME       = 14
T_PRODUCT_FW_VERSION       = 20
T_PROGRAM_ID               = 25
T_SYSTEM_MAX_USERS         = 36
T_SYSTEM_NUM_PROGRAMS      = 37
T_USER_INDEX               = 40
T_USER_NUM_WORKOUTS        = 41
T_USER_AGE                 = 42
T_USER_GENDER              = 43
T_USER_UNITS               = 44
T_USER_WEIGHT              = 45
T_USER_HEIGHT              = 46
T_USER_NAME                = 47
T_WORKOUT_INDEX            = 50
T_WORKOUT_RECORD_ID        = 51
T_WORKOUT_DATE             = 52
T_WORKOUT_USER_INDEX       = 53
T_WORKOUT_FINISH_TIME      = 54
T_WORKOUT_DELTA_TIME       = 55
T_WORKOUT_ELAPSED_TIME     = 60
T_WORKOUT_CALORIES         = 61
T_WORKOUT_DISTANCE         = 62
T_WORKOUT_FITNESS_SCORE    = 63
T_WORKOUT_FITNESS_QUAL     = 64
T_WORKOUT_AVG_HR           = 70
T_WORKOUT_AVG_HR_TIME      = 71
T_WORKOUT_AVG_RESISTANCE   = 72
T_WORKOUT_AVG_RPM          = 75
T_WORKOUT_AVG_POWER        = 76
T_WORKOUT_AVG_SPEED        = 77
T_WORKOUT_AVG_INCLINE      = 78
T_WORKOUT_AVG_LAP_TIME     = 79
T_WORKOUT_LAPS_COMPLETED   = 80
T_CLOCK_RESET_COUNT        = 122
T_FLAGS                    = 207

# Response status byte (offset 3) -- OmniBLEService.processOmniCharacteristicUpdate
STATUS_TEXT = {
    0:  "OK",
    1:  "console is busy",
    2:  "no workout record",
    4:  "user index invalid",
    8:  "checksum was not correct",
    9:  "parameter invalid",
    10: "command unknown",
}


# ---------------------------------------------------------------------------
# Live event stream (CHAR_EVENT).
#
# Not documented in the app at all: Nautilus Trainer 2 stores the EVENT
# characteristic and reads only byte 1 as an "event code" for logging
# (OmniBLEService.java:837-843). It never enables notifications. Real R618
# firmware pushes a 17-byte live telemetry frame here roughly every 1.33 s
# while a workout is running.
#
# Frame layout, established empirically against an R618:
#     [0]     length (0x11 = 17)
#     [1]     event code (0x20 = live telemetry)
#     [2]     always 0x00
#     [3:7]   u32 LE  frame sequence, +32 every frame (NOT a clock -- see below)
#     [7]     always 0x00
#     [8:10]  u16 LE  accumulator A -- kinematic (wraps at 65536)
#     [10:14] u32 LE  accumulator B -- work / energy
#     [14:16] always 0x0000
#     [16]    resistance level, matches the console display (user-confirmed)
#
# A's rate is independent of resistance (42.6 / 41.6 / 41.9 counts per tick at
# levels 4 / 5 / 6, sd < 1) while B's rate climbs with it (7408 / 7784 / 8245),
# so A integrates distance and B integrates work. The B/A ratio is the force
# term and tracks the resistance level monotonically.
# ---------------------------------------------------------------------------
EVENT_LIVE          = 0x20
EVENT_CONSOLE_STATE = 0x09

# The [3:7] field is NOT a clock. It advances by exactly 32 every frame --
# 58/58 frames in one capture and 43/43 in another -- yet the implied rate
# differs between rides (24.1 Hz vs 20.5 Hz measured against wall clock). A
# fixed-frequency counter cannot do that, so it is a frame sequence number
# scaled by 32, and it carries no timing information.
#
# Rates are therefore derived from notification ARRIVAL TIME. Tick deltas are
# used only to spot dropped frames. Cumulative distance comes from the
# accumulator directly and needs no timing at all, which makes it the most
# trustworthy number on the live display.
TICKS_PER_FRAME = 32

# Absolute scale factors for the two accumulators.
#
#   speed_mph = A_counts_per_second * MILES_PER_COUNT * 3600
#   power_w   = B_counts_per_second * JOULES_PER_COUNT
#
# Solved against a complete captured workout (R618, record #418: 92 s,
# 11.03 mph avg, 36.60 W avg) with A_total = 93,468 and B_total = 15,084,775
# over 98.3% of the ride:
#
#       MILES_PER_COUNT  = distance_mi / A_total          -> 337,308 counts/mile
#       JOULES_PER_COUNT = (avg_w * elapsed_s) / B_total  ->   4,557 counts/joule
#
# Neither involves the frame clock, so neither inherits the tick-rate problem
# described above. Cross-checked against a second, partial capture (record
# #416): predicted 0.0921 mi for the captured window vs 0.0943 mi expected
# from that record's own average -- 2.4% agreement on an independent ride.
#
# Earlier revisions used 1/360000 and then 1/364000, both derived by reading
# speed off the console display while trusting the bogus 24 Hz clock. Both
# read high in practice. Superseded.
MILES_PER_COUNT  = 2.964653e-06
JOULES_PER_COUNT = 2.194351e-04


class OmniError(Exception):
    pass


# ---------------------------------------------------------------------------
# Packet construction
#
# Layout:  [0]=total length  [1]=sequence  [2]=checksum
#          [3]=status (0 when we send)  [4]=command code  [5..]=TLV payload
#
# The checksum is chosen so the *whole packet* sums to 0 mod 256. Verified
# against all six hardcoded commands in OmniBLEService.java, e.g.
#   omniGetStatusCmd = {5, 3, -21, 0, 13} -> 5+3+235+0+13 = 256 = 0 mod 256
# ---------------------------------------------------------------------------

def _checksum(packet_without_checksum):
    """Return the byte that makes the packet sum to zero (mod 256)."""
    return (-sum(packet_without_checksum)) & 0xFF


def build_command(seq, cmd_code, payload=b""):
    total_len = 5 + len(payload)
    body = bytes([total_len, seq, 0x00, 0x00, cmd_code]) + bytes(payload)
    pkt = bytearray(body)
    pkt[2] = _checksum(pkt)
    return bytes(pkt)


# Canonical commands. Sequence numbers copied from the app so the console sees
# traffic that looks exactly like Nautilus Trainer 2.
def cmd_get_status():        return build_command(3, CMD_GET_STATUS)
def cmd_get_product_data():  return build_command(4, CMD_GET_PRODUCT_DATA)
def cmd_get_system_data():   return build_command(5, CMD_GET_SYSTEM_DATA)
def cmd_clear_nvm_flags():   return build_command(2, CMD_CLEAR_NVM_FLAGS)
def cmd_request_ble():       return build_command(1, CMD_REQUEST_BLE_ACCESS)
def cmd_giveup_ble():        return build_command(2, CMD_GIVEUP_BLE_ACCESS)


def cmd_get_user_data(user_index):
    """07 06 <chk> 00 18 28 <user>  -- OmniBLEService.getUserData()"""
    return build_command(6, CMD_GET_USER_DATA,
                         bytes([T_USER_INDEX, user_index]))


MAX_RECORD_INDEX = 255   # the index field is one byte -- see below


def cmd_get_workout_data(user_index, record_index):
    """
    0A 14 <chk> 00 19 28 <user> 32 <record> 00

    OmniBLEService.getWorkoutData() computes the same value the long way
    round (it reuses BLEScanManager.CONVERT_TO_SIGNAL_STRENGTH == 125 as a
    magic number, which is just 145-20 with the constant bytes folded in).

    The record index occupies a single byte, so only indices 0-255 are
    addressable no matter what the user record's num_workouts claims. The
    app casts with `(byte) recordIndex` and truncates silently; worse, its
    checksum uses the untruncated value, so an out-of-range request goes out
    with a mismatched checksum and the console answers "checksum was not
    correct". Refusing up front is more useful.
    """
    if not 0 <= record_index <= MAX_RECORD_INDEX:
        raise OmniError(
            f"record index {record_index} out of range -- the protocol's "
            f"index field is one byte, so only 0-{MAX_RECORD_INDEX} can be "
            f"requested")
    payload = bytes([T_USER_INDEX, user_index,
                     T_WORKOUT_INDEX, record_index,
                     0x00])
    return build_command(20, CMD_GET_WORKOUT_DATA, payload)


# ---------------------------------------------------------------------------
# TLV response parsing
# ---------------------------------------------------------------------------

class Reader:
    """Little-endian cursor over a response record's TLV payload."""

    def __init__(self, buf):
        self.buf = buf
        self.pos = 5                       # DATA_RECORD_FIRST_DATA_POS
        self.end = buf[0] if buf else 0    # DATA_RECORD_LEN_POS

    def __bool__(self):
        return self.pos < self.end and self.pos < len(self.buf)

    def tag(self):
        t = self.buf[self.pos]
        self.pos += 1
        return t

    def u8(self):
        v = self.buf[self.pos]
        self.pos += 1
        return v

    def u16(self):
        v = struct.unpack_from("<H", self.buf, self.pos)[0]
        self.pos += 2
        return v

    def skip(self, n):
        self.pos += n

    def string(self):
        n = self.buf[self.pos]
        self.pos += 1
        s = self.buf[self.pos:self.pos + n].decode("ascii", "replace")
        self.pos += n
        return s


def check_response(buf, expect_cmd=None):
    """Validate the 5-byte response header; raise on a console error status."""
    if len(buf) < 5:
        raise OmniError(f"short response ({len(buf)} bytes): {buf.hex()}")
    status, cmd = buf[3], buf[4]
    if status != 0:
        raise OmniError(STATUS_TEXT.get(status, f"unknown error {status}"))
    if expect_cmd is not None and cmd != expect_cmd:
        raise OmniError(f"expected reply to cmd {expect_cmd}, got {cmd}")
    return cmd


def parse_workout(buf):
    """
    Decode a GET_WORKOUT_DATA response.
    Mirrors OmniBLEService.processWorkoutData() tag for tag.
    """
    check_response(buf, CMD_GET_WORKOUT_DATA)
    w = {}
    r = Reader(buf)
    while r:
        t = r.tag()
        if t == T_PROGRAM_ID:              w["program_id"] = r.u8()
        elif t == T_USER_INDEX:            w["user_index"] = r.u8()
        elif t == T_WORKOUT_RECORD_ID:     w["record_id"] = r.u16()
        elif t == T_WORKOUT_DATE:
            w["day"] = r.u8()
            w["month"] = r.u8()
            w["year"] = r.u16()
        elif t == T_WORKOUT_FINISH_TIME:
            # NB: the app skips the first value byte, then reads sec, min, hour.
            r.skip(1)
            w["second"] = r.u8()
            w["minute"] = r.u8()
            w["hour"] = r.u8()
        elif t == T_WORKOUT_DELTA_TIME:    r.skip(4)      # parsed but unused
        elif t == T_WORKOUT_ELAPSED_TIME:  w["elapsed_s"] = r.u16()
        elif t == T_WORKOUT_CALORIES:      w["calories"] = r.u16()
        elif t == T_WORKOUT_DISTANCE:      w["distance_raw"] = r.u16()
        elif t == T_WORKOUT_FITNESS_SCORE: w["fitness_score"] = r.u8()
        elif t == T_WORKOUT_FITNESS_QUAL:  w["fitness_qualified"] = r.u8()
        elif t == T_WORKOUT_AVG_HR:        w["avg_hr"] = r.u8()
        elif t == T_WORKOUT_AVG_HR_TIME:   w["avg_hr_time_s"] = r.u16()
        elif t == T_WORKOUT_AVG_RESISTANCE:w["avg_resistance"] = r.u8()
        elif t == T_WORKOUT_AVG_RPM:       w["avg_rpm"] = r.u8()
        elif t == T_WORKOUT_AVG_POWER:     w["avg_power_raw"] = r.u16()
        elif t == T_WORKOUT_AVG_SPEED:     w["avg_speed_raw"] = r.u16()
        elif t == T_WORKOUT_AVG_INCLINE:   w["avg_incline"] = r.u8()
        elif t == T_WORKOUT_AVG_LAP_TIME:  w["avg_lap_time"] = r.u16()
        elif t == T_WORKOUT_LAPS_COMPLETED:w["laps"] = r.u16()
        elif t == T_CLOCK_RESET_COUNT:     r.skip(2)
        elif t == T_FLAGS:                 w["flags"] = r.u8()
        else:                              r.skip(1)      # app's default branch

    # Scaling -- Util.getWorkoutSpeedInMiles / getWorkoutDistanceInMiles:
    # the wire value is hundredths of a mile / mph, always imperial.
    if "avg_speed_raw" in w:
        w["avg_speed_mph"] = w["avg_speed_raw"] / 100.0
        w["avg_speed_kph"] = w["avg_speed_mph"] * 1.6093440055847168
    if "distance_raw" in w:
        w["distance_mi"] = w["distance_raw"] / 100.0
        w["distance_km"] = w["distance_mi"] * 1.6093440055847168
    # Power follows the same hundredths convention, but Util.java never scales
    # it -- which is why the original app rendered 4325 as "4325 W" instead of
    # 43.25 W. Keep the raw value under a _raw name so it cannot be printed as
    # watts by accident.
    if "avg_power_raw" in w:
        w["avg_power_watts"] = w["avg_power_raw"] / 100.0
    return w


def parse_event(buf):
    """Decode a CHAR_EVENT frame. Returns None for shapes we don't know."""
    if len(buf) < 2:
        return None
    length, code = buf[0], buf[1]

    if code == EVENT_CONSOLE_STATE and len(buf) >= 4:
        # 05 09 <user> <state> 00 -- indices match OmniConstants
        # CONSOLE_STATE_EVENT_USER_INDEX=2 / _STATE_INDEX=3
        return {"type": "state", "user": buf[2], "state": buf[3]}

    if code == EVENT_LIVE and len(buf) >= 17:
        return {
            "type": "live",
            "ticks": struct.unpack_from("<I", buf, 3)[0],
            "dist_acc": struct.unpack_from("<H", buf, 8)[0],
            "work_acc": struct.unpack_from("<I", buf, 10)[0],
            "resistance": buf[16],
        }

    return {"type": "unknown", "code": code, "raw": bytes(buf)}


class LiveDecoder:
    """
    Turns successive live frames into rates.

    Timing comes from notification arrival, not from the frame's counter
    field -- see the TICKS_PER_FRAME note above for why that field cannot be
    trusted as a clock. Instantaneous speed and power therefore carry BLE
    delivery jitter; smoothing over a few frames settles them down.
    Cumulative distance and energy are jitter-free, being pure accumulator
    differences.
    """

    def __init__(self, smooth=3):
        self.prev = None
        self.prev_t = None
        self.elapsed = 0.0
        self.total_dist = 0
        self.total_work = 0
        self.dropped = 0
        self.smooth = smooth
        self._recent = []

    def update(self, ev, now=None):
        now = time.monotonic() if now is None else now
        out = dict(ev)
        if self.prev is None:
            self.prev, self.prev_t = ev, now
            return None

        d_ticks = ev["ticks"] - self.prev["ticks"]
        if d_ticks <= 0:
            return None
        if d_ticks > TICKS_PER_FRAME:
            self.dropped += d_ticks // TICKS_PER_FRAME - 1

        secs = now - self.prev_t
        if secs <= 0:
            return None

        d_dist = (ev["dist_acc"] - self.prev["dist_acc"]) % 65536
        d_work = ev["work_acc"] - self.prev["work_acc"]
        self.elapsed += secs
        self.total_dist += d_dist
        self.total_work += d_work

        self._recent.append((secs, d_dist, d_work))
        del self._recent[:-self.smooth]
        s_t = sum(r[0] for r in self._recent)
        s_d = sum(r[1] for r in self._recent)
        s_w = sum(r[2] for r in self._recent)

        out["dist_rate"] = s_d / s_t
        out["work_rate"] = s_w / s_t
        out["force"] = (d_work / d_dist) if d_dist else 0.0
        out["elapsed_s"] = self.elapsed
        out["total_dist"] = self.total_dist
        out["total_work"] = self.total_work
        out["dropped"] = self.dropped
        out["speed_mph"] = out["dist_rate"] * MILES_PER_COUNT * 3600
        out["distance_mi"] = self.total_dist * MILES_PER_COUNT
        out["power_w"] = out["work_rate"] * JOULES_PER_COUNT
        out["energy_j"] = self.total_work * JOULES_PER_COUNT
        self.prev, self.prev_t = ev, now
        return out


def parse_user(buf):
    """Decode GET_USER_DATA -- OmniBLEService.processUserData()."""
    check_response(buf, CMD_GET_USER_DATA)
    u = {}
    r = Reader(buf)
    while r:
        t = r.tag()
        if t == T_USER_INDEX:           u["user_index"] = r.u8()
        elif t == T_USER_NUM_WORKOUTS:  u["num_workouts"] = r.u16()
        elif t == T_USER_AGE:           u["age"] = r.u8()
        elif t == T_USER_GENDER:        u["gender"] = r.u8()
        elif t == T_USER_UNITS:         u["units"] = r.u8()   # 1 = metric
        elif t == T_USER_WEIGHT:        u["weight"] = r.u16()
        elif t == T_USER_HEIGHT:        u["height"] = r.u16()
        elif t == T_USER_NAME:          u["name"] = r.string()
        else:                           r.skip(1)
    return u


def parse_product(buf):
    """Decode GET_PRODUCT_DATA -- OmniBLEService.processProductData()."""
    check_response(buf, CMD_GET_PRODUCT_DATA)
    p = {}
    r = Reader(buf)
    while r:
        t = r.tag()
        if t == T_PRODUCT_CONSUMER_VARIANT: p["consumer_variant"] = r.u16()
        elif t == T_PRODUCT_HW_VARIANT:     p["hw_variant"] = r.u16()
        elif t == T_PRODUCT_MFG_NAME:       p["mfg_name"] = r.string()
        elif t == T_PRODUCT_MODEL_NAME:     p["model_name"] = r.string()
        elif t == T_PRODUCT_FW_VERSION:
            b = r.buf[r.pos:r.pos + 4]
            r.skip(4)
            # "%c%02d.%02d.%02d" % (b[1], b[0], b[3], b[2])
            p["fw_version"] = "%c%02d.%02d.%02d" % (b[1], b[0], b[3], b[2])
        else:                               r.skip(0)  # app doesn't advance
    return p


def parse_system(buf):
    """Decode GET_SYSTEM_DATA -- OmniBLEService.processSystemData()."""
    check_response(buf, CMD_GET_SYSTEM_DATA)
    s = {}
    r = Reader(buf)
    while r:
        t = r.tag()
        if t == T_SYSTEM_MAX_USERS:      s["max_users"] = r.u8()
        elif t == T_SYSTEM_NUM_PROGRAMS: s["num_programs"] = r.u8()
        else:                            break   # app can't advance past these
    return s


def parse_status(buf, my17=True):
    """Decode GET_STATUS -- OmniBLEService.processGetStatusData()."""
    check_response(buf, CMD_GET_STATUS)
    st = {}
    r = Reader(buf)
    while r:
        t = r.tag()
        if t == T_PROGRAM_ID:    st["program_id"] = r.u8()
        elif t == T_USER_INDEX:  st["user_index"] = r.u8()
        elif t == T_FLAGS:
            f = r.u8()
            st["nvm_flags"] = f
            # MY17 bit layout differs from MY16 (OmniConstants FLAGS_*_MASK)
            if my17:
                st["user_modified"] = bool(f & 0x02)
                st["system_modified"] = bool(f & 0x04)
            else:
                st["user_modified"] = bool(f & 0x04)
                st["system_modified"] = bool(f & 0x10)
            st["workout_modified"] = bool(f & 0x08)
        else:                    r.skip(1)
    return st


# ---------------------------------------------------------------------------
# Advertising-data decode (the only genuinely live signal in this protocol)
#   evidence: BLEScanManager.getOmniAdData()
# ---------------------------------------------------------------------------

def decode_advert(manufacturer_data):
    """
    The app reads a raw AD type-0xFF blob and indexes bytes 6 and 7. Because
    that blob still includes the 2-byte company identifier, and bleak strips
    it, we glue it back on to keep the offsets honest.
    """
    for company_id, payload in manufacturer_data.items():
        blob = struct.pack("<H", company_id) + payload
        if len(blob) < 8:
            continue
        status_byte = blob[6]
        connectable_byte = blob[7]
        return {
            "user_number": status_byte & 0x03,
            "console_state": (status_byte & 0xF0) >> 4,
            "connectable": bool((connectable_byte & 0x80) >> 7),
            "raw": blob.hex(),
        }
    return None


# ---------------------------------------------------------------------------
# Transport: the write -> ACK -> read cycle
# ---------------------------------------------------------------------------

class OmniConsole:
    """
    One command exchange looks like:
        1. write the command record to CHAR_COMMAND
        2. wait for a notification on CHAR_ACK
        3. if ACK byte 2 has bit 0 set the console is still busy -- re-read
           CHAR_ACK every 500 ms until it clears
        4. read the response record from CHAR_DATA
    """

    def __init__(self, client, debug=False, my14=False):
        self.client = client
        self.debug = debug
        self.my14 = my14
        self._ack = asyncio.Event()
        self._ack_value = None
        self._write_response = True

    def _log(self, direction, data):
        if self.debug:
            print(f"    {direction} {data.hex(' ')}")

    async def start(self):
        await self.client.start_notify(CHAR_ACK, self._on_ack)
        # Pick the write mode the characteristic actually supports.
        for service in self.client.services:
            for ch in service.characteristics:
                if ch.uuid.lower() == CHAR_COMMAND:
                    self._write_response = "write" in ch.properties
        if self.my14:
            await self.request_ble_access()

    async def stop(self):
        try:
            if self.my14:
                await self.command(cmd_giveup_ble(), CMD_GIVEUP_BLE_ACCESS)
            await self.client.stop_notify(CHAR_ACK)
        except Exception:
            pass

    def _on_ack(self, _sender, data):
        self._ack_value = bytes(data)
        self._log("ACK <-", self._ack_value)
        self._ack.set()

    async def request_ble_access(self):
        # MY14 consoles need an explicit lock. MY16/MY17 grant access
        # implicitly -- the app just fakes it with a 200 ms delay.
        await self.command(cmd_request_ble(), CMD_REQUEST_BLE_ACCESS)

    async def command(self, packet, expect_cmd=None, timeout=8.0):
        """Send one command record and return the raw response record."""
        self._ack.clear()
        self._ack_value = None
        self._log("TX ->", packet)

        await self.client.write_gatt_char(CHAR_COMMAND, packet,
                                          response=self._write_response)

        # Wait for the ACK notification, then honour the busy bit.
        try:
            await asyncio.wait_for(self._ack.wait(), timeout=timeout)
        except asyncio.TimeoutError:
            raise OmniError("console never ACKed (not responsive)")

        deadline = asyncio.get_event_loop().time() + timeout
        while self._ack_value and len(self._ack_value) > 2 \
                and (self._ack_value[2] & 0x01):
            if asyncio.get_event_loop().time() > deadline:
                raise OmniError("console stayed busy")
            await asyncio.sleep(0.5)
            self._ack_value = bytes(await self.client.read_gatt_char(CHAR_ACK))
            self._log("ACK re-read <-", self._ack_value)

        data = bytes(await self.client.read_gatt_char(CHAR_DATA))
        self._log("RX <-", data)
        check_response(data, expect_cmd)
        return data

    # -- convenience wrappers --------------------------------------------
    async def get_status(self):
        return parse_status(await self.command(cmd_get_status(), CMD_GET_STATUS))

    async def get_product(self):
        return parse_product(await self.command(cmd_get_product_data(),
                                                CMD_GET_PRODUCT_DATA))

    async def get_system(self):
        return parse_system(await self.command(cmd_get_system_data(),
                                               CMD_GET_SYSTEM_DATA))

    async def get_user(self, user_index):
        return parse_user(await self.command(cmd_get_user_data(user_index),
                                             CMD_GET_USER_DATA))

    async def get_workout(self, user_index, record_index):
        return parse_workout(await self.command(
            cmd_get_workout_data(user_index, record_index),
            CMD_GET_WORKOUT_DATA))


# ---------------------------------------------------------------------------
# Discovery
# ---------------------------------------------------------------------------

async def find_console(timeout=12.0, address=None):
    """Return (BLEDevice, service_uuid) for the first Omni console seen."""
    print(f"Scanning for a Nautilus console ({timeout:.0f}s)...")
    found = {}

    def cb(device, adv):
        if address and device.address.upper() != address.upper():
            return
        for uuid in adv.service_uuids or []:
            if uuid.lower() in MACHINE_SERVICES and device.address not in found:
                found[device.address] = (device, uuid.lower(), adv)

    scanner = BleakScanner(detection_callback=cb)
    await scanner.start()
    deadline = asyncio.get_event_loop().time() + timeout
    while asyncio.get_event_loop().time() < deadline and not found:
        await asyncio.sleep(0.25)
    await scanner.stop()

    if not found:
        # Fall back: connect by address even if it didn't advertise a match.
        if address:
            dev = await BleakScanner.find_device_by_address(address, timeout=5.0)
            if dev:
                return dev, None
        return None, None

    device, uuid, adv = next(iter(found.values()))
    print(f"Found {device.name or '(unnamed)'} [{device.address}]  "
          f"{MACHINE_SERVICES[uuid]}")
    state = decode_advert(adv.manufacturer_data)
    if state:
        print(f"  console state={state['console_state']} "
              f"user={state['user_number']} "
              f"connectable={state['connectable']}")
    return device, uuid


async def connect(args):
    device, uuid = await find_console(args.timeout, args.address)
    if not device:
        raise OmniError("no Nautilus console found -- is it awake? "
                        "The console must be on and not already paired "
                        "to a phone.")
    client = BleakClient(device)
    await client.connect()
    my14 = uuid in MY14_SERVICES if uuid else False
    console = OmniConsole(client, debug=args.debug, my14=my14)
    await console.start()
    return client, console


# ---------------------------------------------------------------------------
# Output formatting
# ---------------------------------------------------------------------------

def format_workout(w, metric=False):
    when = ""
    if w.get("year"):
        try:
            when = datetime(w["year"], w["month"], w["day"],
                            w.get("hour", 0) % 24, w.get("minute", 0) % 60,
                            w.get("second", 0) % 60).strftime("%Y-%m-%d %H:%M")
        except ValueError:
            when = f"{w.get('year')}-{w.get('month')}-{w.get('day')} (invalid)"

    elapsed = w.get("elapsed_s", 0)
    dur = f"{elapsed // 60}:{elapsed % 60:02d}"
    if metric:
        dist = f"{w.get('distance_km', 0):.2f} km"
        speed = f"{w.get('avg_speed_kph', 0):.2f} km/h"
    else:
        dist = f"{w.get('distance_mi', 0):.2f} mi"
        speed = f"{w.get('avg_speed_mph', 0):.2f} mph"

    lines = [
        f"  record #{w.get('record_id', '?')}   {when}",
        f"    duration      {dur}  ({elapsed}s)",
        f"    distance      {dist}",
        f"    avg speed     {speed}",
        f"    avg cadence   {w.get('avg_rpm', 0)} rpm",
        f"    avg resistance{w.get('avg_resistance', 0):>4}",
        f"    avg power     {w.get('avg_power_watts', 0):.2f} W",
        f"    calories      {w.get('calories', 0)}",
    ]
    if w.get("avg_hr"):
        lines.append(f"    avg heart rate{w['avg_hr']:>4} bpm "
                     f"(measured {w.get('avg_hr_time_s', 0)}s)")
    if w.get("fitness_score"):
        lines.append(f"    fitness score {w['fitness_score']} "
                     f"(qualified={w.get('fitness_qualified')})")
    if w.get("program_id") is not None:
        lines.append(f"    program id    {w['program_id']}")
    return "\n".join(lines)


# ---------------------------------------------------------------------------
# Modes
# ---------------------------------------------------------------------------

async def mode_scan(args):
    """Live console state straight out of the advertising packets."""
    print("Listening for console adverts. Ctrl-C to stop.\n")
    seen = {}

    def cb(device, adv):
        match = [u for u in (adv.service_uuids or [])
                 if u.lower() in MACHINE_SERVICES]
        if not match:
            return
        state = decode_advert(adv.manufacturer_data)
        key = device.address
        line = (f"[{datetime.now():%H:%M:%S}] {device.address} "
                f"{MACHINE_SERVICES[match[0].lower()]:<36} rssi={adv.rssi}")
        if state:
            line += (f" state={state['console_state']}"
                     f" user={state['user_number']}"
                     f" connectable={int(state['connectable'])}")
            if args.debug:
                line += f"  mfg={state['raw']}"
        if seen.get(key) != line[11:]:
            print(line)
            seen[key] = line[11:]

    scanner = BleakScanner(detection_callback=cb)
    await scanner.start()
    try:
        while True:
            await asyncio.sleep(1)
    except asyncio.CancelledError:
        pass
    finally:
        await scanner.stop()


async def mode_info(args):
    client, console = await connect(args)
    try:
        print("\n--- product ---")
        for k, v in (await console.get_product()).items():
            print(f"  {k:20} {v}")
        print("\n--- system ---")
        for k, v in (await console.get_system()).items():
            print(f"  {k:20} {v}")
        print("\n--- status ---")
        for k, v in (await console.get_status()).items():
            print(f"  {k:20} {v}")
        print(f"\n--- user {args.user} ---")
        for k, v in (await console.get_user(args.user)).items():
            print(f"  {k:20} {v}")
        try:
            uid = await client.read_gatt_char(CHAR_UNIQUE)
            print(f"\n  console unique id    {uid.hex()}")
        except Exception:
            pass
    finally:
        await console.stop()
        await client.disconnect()


async def mode_sync(args):
    client, console = await connect(args)
    try:
        user = await console.get_user(args.user)
        total = user.get("num_workouts", 0)
        print(f"\nUser {args.user}: {user.get('name', '?')}  "
              f"{total} stored workout record(s)")
        metric = user.get("units") == 1

        limit = args.count if args.count else total
        if limit == 0:
            print("Nothing stored on the console.")
            return
        if limit > MAX_RECORD_INDEX + 1:
            print(f"  note: console reports {total} records but only the most "
                  f"recent {MAX_RECORD_INDEX + 1} are addressable "
                  f"(one-byte index field); fetching those.")
            limit = MAX_RECORD_INDEX + 1

        print(f"Downloading {limit} record(s). Index 0 is the most recent.\n")
        for i in range(limit):
            try:
                w = await console.get_workout(args.user, i)
            except OmniError as e:
                print(f"  record index {i}: {e}")
                break
            print(format_workout(w, metric))
            print()
    finally:
        await console.stop()
        await client.disconnect()


async def mode_monitor(args):
    """
    Poll workout record 0 on an interval.

    This is the closest thing to 'live' the verified protocol offers. Whether
    record 0 updates DURING a workout or only once you press Stop is a
    property of the console firmware, not the app -- the app only ever polls
    after the fact. Pedal for a minute and watch: if the numbers move, the
    console commits in-progress data; if they don't, it doesn't.
    """
    client, console = await connect(args)
    try:
        user = await console.get_user(args.user)
        metric = user.get("units") == 1
        print(f"\nPolling record 0 every {args.interval}s. Ctrl-C to stop.\n")
        last = None
        while True:
            try:
                w = await console.get_workout(args.user, 0)
            except OmniError as e:
                print(f"[{datetime.now():%H:%M:%S}] {e}")
                await asyncio.sleep(args.interval)
                continue

            snap = (w.get("record_id"), w.get("elapsed_s"),
                    w.get("distance_raw"), w.get("calories"),
                    w.get("avg_rpm"), w.get("avg_speed_raw"),
                    w.get("avg_resistance"))
            if snap != last:
                spd = (f"{w.get('avg_speed_kph', 0):.2f} km/h" if metric
                       else f"{w.get('avg_speed_mph', 0):.2f} mph")
                dst = (f"{w.get('distance_km', 0):.2f} km" if metric
                       else f"{w.get('distance_mi', 0):.2f} mi")
                print(f"[{datetime.now():%H:%M:%S}] "
                      f"rec#{w.get('record_id')} "
                      f"t={w.get('elapsed_s', 0)}s "
                      f"{dst}  {spd}  "
                      f"{w.get('avg_rpm', 0)}rpm  "
                      f"L{w.get('avg_resistance', 0)}  "
                      f"{w.get('avg_power_watts', 0):.2f}W  "
                      f"{w.get('calories', 0)}kcal"
                      + (f"  {w['avg_hr']}bpm" if w.get("avg_hr") else ""))
                last = snap
            else:
                print(f"[{datetime.now():%H:%M:%S}] (unchanged)")
            await asyncio.sleep(args.interval)
    finally:
        await console.stop()
        await client.disconnect()


# ---------------------------------------------------------------------------
# Big-digit console display, for reading from the saddle
# ---------------------------------------------------------------------------

_GLYPHS = {
    "0": ["#####", "#   #", "#   #", "#   #", "#   #", "#   #", "#####"],
    "1": ["  ## ", " ### ", "  ## ", "  ## ", "  ## ", "  ## ", " ####"],
    "2": ["#####", "    #", "    #", "#####", "#    ", "#    ", "#####"],
    "3": ["#####", "    #", "    #", "#####", "    #", "    #", "#####"],
    "4": ["#   #", "#   #", "#   #", "#####", "    #", "    #", "    #"],
    "5": ["#####", "#    ", "#    ", "#####", "    #", "    #", "#####"],
    "6": ["#####", "#    ", "#    ", "#####", "#   #", "#   #", "#####"],
    "7": ["#####", "    #", "    #", "   # ", "  #  ", "  #  ", "  #  "],
    "8": ["#####", "#   #", "#   #", "#####", "#   #", "#   #", "#####"],
    "9": ["#####", "#   #", "#   #", "#####", "    #", "    #", "#####"],
    ".": ["     ", "     ", "     ", "     ", "     ", "  ## ", "  ## "],
    ":": ["     ", "  ## ", "  ## ", "     ", "  ## ", "  ## ", "     "],
    "-": ["     ", "     ", "     ", "#####", "     ", "     ", "     "],
    " ": ["     ", "     ", "     ", "     ", "     ", "     ", "     "],
}

CSI = "\x1b["
DIM, BOLD, RESET = f"{CSI}2m", f"{CSI}1m", f"{CSI}0m"
CYAN, YELLOW, GREEN = f"{CSI}96m", f"{CSI}93m", f"{CSI}92m"


def big_text(s):
    """Render a short string as 7 rows of block glyphs."""
    rows = [""] * 7
    for ch in s:
        g = _GLYPHS.get(ch, _GLYPHS[" "])
        for i in range(7):
            rows[i] += g[i].replace("#", "██").replace(" ", "  ") + "  "
    return rows


def render_big(row):
    """Full-screen dashboard. Returns the frame as one string."""
    speed = f"{row['speed_mph']:.1f}" if "speed_mph" in row else "--.-"
    watts = f"{row['power_w']:.0f}" if "power_w" in row else "--"
    res = str(row.get("resistance", 0))
    dist = f"{row.get('distance_mi', 0):.2f}"
    el = int(row.get("elapsed_s", 0))
    clock = f"{el // 60}:{el % 60:02d}"

    out = [f"{CSI}H"]                       # cursor home, no clear -> no flicker
    out.append(f"{CYAN}{BOLD}")
    for line in big_text(speed):
        out.append(f"  {line}{CSI}K")
    out.append(f"{RESET}{CYAN}                    M P H{CSI}K{RESET}")
    out.append(f"{CSI}K")

    out.append(f"{YELLOW}{BOLD}")
    for line in big_text(f"{res:>2}"):
        out.append(f"  {line}{CSI}K")
    out.append(f"{RESET}{YELLOW}          R E S I S T A N C E{CSI}K{RESET}")
    out.append(f"{CSI}K")

    out.append(f"  {GREEN}{BOLD}{watts:>5} W{RESET}     "
               f"{BOLD}{dist:>6} mi{RESET}     "
               f"{BOLD}{clock:>6}{RESET}{CSI}K")
    out.append(f"  {DIM}watts          distance        time{RESET}{CSI}K")
    out.append(f"{CSI}J")                   # clear anything below
    return "\n".join(out)


async def mode_live(args):
    """
    Print live workout telemetry from the EVENT characteristic.

    This is the real live data path, and no part of Nautilus Trainer 2 ever
    uses it. Nothing is emitted until a workout is actually running on the
    console -- start pedalling and the frames begin.

    With --calibrate MPH, read the speed off the console display while
    pedalling steadily and pass it in; the tool solves MILES_PER_COUNT (and
    JOULES_PER_COUNT from the resistance/work relation) and prints the
    constants to paste back into this file.
    """
    global MILES_PER_COUNT
    device, _uuid = await find_console(args.timeout, args.address)
    if not device:
        raise OmniError("no console found")
    client = BleakClient(device)
    await client.connect()
    dec = LiveDecoder()
    samples = []

    def on_event(_sender, data):
        ev = parse_event(bytes(data))
        if not ev:
            return
        if args.debug:
            print(f"    raw <- {bytes(data).hex(' ')}")
        if ev["type"] == "state":
            print(f"[{datetime.now():%H:%M:%S}] console state -> {ev['state']} "
                  f"(user {ev['user']})")
            return
        if ev["type"] != "live":
            print(f"[{datetime.now():%H:%M:%S}] unknown event "
                  f"code={ev.get('code')} {ev['raw'].hex(' ')}")
            return

        row = dec.update(ev)
        if not row:
            return
        samples.append(row)
        if args.big:
            print(render_big(row), flush=True)
            return
        line = (f"[{datetime.now():%H:%M:%S}] "
                f"t={row['elapsed_s']:6.1f}s  "
                f"resistance {row['resistance']:2d}  ")
        if "speed_mph" in row:
            line += (f"{row['speed_mph']:5.2f} mph  "
                     f"{row['distance_mi']:5.3f} mi  ")
        else:
            line += f"dist {row['dist_rate']:7.1f} cnt/s  "
        if "power_w" in row:
            line += f"{row['power_w']:5.1f} W  "
        else:
            line += f"work {row['work_rate']:9.0f} cnt/s  "
        line += f"force {row['force']:6.1f}"
        print(line)

    try:
        await client.start_notify(CHAR_EVENT, on_event)
        if args.big:
            print(f"{CSI}2J{CSI}?25l", end="")      # clear once, hide cursor
        print("\nListening for live telemetry on the EVENT characteristic.")
        print("Start a workout on the console and pedal. Ctrl-C to stop.\n")
        while True:
            await asyncio.sleep(1)
    except asyncio.CancelledError:
        pass
    finally:
        if args.big:
            print(f"{CSI}?25h", end="")             # restore cursor
        if args.calibrate and samples:
            steady = [s for s in samples if s["dist_rate"] > 0]
            if steady:
                avg_rate = sum(s["dist_rate"] for s in steady) / len(steady)
                mpc = args.calibrate / 3600.0 / avg_rate
                print(f"\n--- calibration ---")
                print(f"  mean A rate     {avg_rate:.2f} counts/s")
                print(f"  console speed   {args.calibrate} mph")
                print(f"  MILES_PER_COUNT = {mpc:.10g}")
                print(f"  ({1/mpc:,.0f} counts per mile)")
                print("  Paste that into the constant at the top of this file.")
        try:
            await client.stop_notify(CHAR_EVENT)
        except Exception:
            pass
        await client.disconnect()


async def mode_explore(args):
    """
    Hunt for live telemetry.

    Subscribes to every notifiable characteristic AND polls every readable
    one, printing only values that CHANGE. Real R618 firmware exposes seven
    notify characteristics; Nautilus Trainer 2 subscribes to exactly one of
    them (ACK) and never reads STATUS at all. Anything live lives in that
    gap.

    Run this, then get on the bike and pedal. Whatever starts moving is
    your live data source.
    """
    device, uuid = await find_console(args.timeout, args.address)
    if not device:
        raise OmniError("no console found")
    client = BleakClient(device)
    await client.connect()
    try:
        def label_for(u):
            u = u.lower()
            return FRIENDLY.get(u) or UNDOCUMENTED.get(u, "")

        print("\nServices and characteristics:\n")
        notifiable, readable = [], []
        for service in client.services:
            svc_label = MACHINE_SERVICES.get(service.uuid.lower(), "")
            print(f"  [service] {service.uuid}  {svc_label}")
            for ch in service.characteristics:
                props = ",".join(ch.properties)
                print(f"      {ch.uuid}  ({props:26}) {label_for(ch.uuid)}")
                if "notify" in ch.properties or "indicate" in ch.properties:
                    notifiable.append(ch.uuid)
                # Skip DATA: it latches the last command response and would
                # just echo whatever we fetched earlier.
                if "read" in ch.properties and ch.uuid.lower() != CHAR_DATA:
                    readable.append(ch.uuid)

        def make_cb(u):
            def cb(_sender, data):
                print(f"[{datetime.now():%H:%M:%S}] NOTIFY {u[:8]} "
                      f"{label_for(u):24} <- {bytes(data).hex(' ')}")
            return cb

        subscribed = 0
        for u in notifiable:
            try:
                await client.start_notify(u, make_cb(u))
                subscribed += 1
            except Exception as e:
                print(f"  could not subscribe to {u}: {type(e).__name__}")

        print(f"\nSubscribed to {subscribed} characteristic(s), polling "
              f"{len(readable)} readable one(s) every {args.interval}s.")
        print("Only CHANGED values are printed. Pedal the bike. Ctrl-C to stop.\n")

        baseline = {}
        while True:
            for u in readable:
                try:
                    v = bytes(await client.read_gatt_char(u))
                except Exception:
                    continue
                if baseline.get(u) != v:
                    tag = "READ  " if u in baseline else "BASE  "
                    print(f"[{datetime.now():%H:%M:%S}] {tag}{u[:8]} "
                          f"{label_for(u):24} <- {v.hex(' ')}")
                    baseline[u] = v
            await asyncio.sleep(args.interval)
    except asyncio.CancelledError:
        pass
    finally:
        await client.disconnect()


# ---------------------------------------------------------------------------

MODES = {
    "scan": mode_scan,
    "info": mode_info,
    "sync": mode_sync,
    "live": mode_live,
    "monitor": mode_monitor,
    "explore": mode_explore,
}


def main():
    ap = argparse.ArgumentParser(
        description="Nautilus / Bowflex Omni console BLE client",
        formatter_class=argparse.RawDescriptionHelpFormatter,
        epilog=__doc__)
    ap.add_argument("mode", choices=MODES, nargs="?", default="sync")
    ap.add_argument("--address", help="BLE MAC / UUID of the console")
    ap.add_argument("--user", type=int, default=1,
                    help="console user slot (default 1)")
    ap.add_argument("--count", type=int, default=0,
                    help="how many workout records to pull (default: all)")
    ap.add_argument("--interval", type=float, default=3.0,
                    help="monitor poll interval in seconds")
    ap.add_argument("--timeout", type=float, default=12.0,
                    help="scan timeout in seconds")
    ap.add_argument("--debug", action="store_true",
                    help="hexdump every packet")
    ap.add_argument("--big", action="store_true",
                    help="live mode: giant block-digit display")
    ap.add_argument("--calibrate", type=float, metavar="MPH",
                    help="live mode: the speed the console is displaying, "
                         "used to solve MILES_PER_COUNT")
    args = ap.parse_args()

    try:
        asyncio.run(MODES[args.mode](args))
    except KeyboardInterrupt:
        print("\nStopped.")
    except OmniError as e:
        sys.exit(f"error: {e}")


if __name__ == "__main__":
    main()
