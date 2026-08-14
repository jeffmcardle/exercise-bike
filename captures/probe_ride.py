#!/usr/bin/env python3
"""Subscribe to every undocumented notify characteristic during a real ride.

Deliberately lighter than `explore`, which killed a capture at 26.7s of a 73s
ride by polling 15 characteristics every second alongside the notifications.
This subscribes to five characteristics and polls exactly one, every 2s.

Strictly read-only: no write_gatt_char, no write-without-response, nothing sent
to ec865fc0 or 5ec4e520.  5ec4e520 is not even read -- reading it increments a
counter on the console, and there is no reason to perturb anything mid-ride.
"""
import asyncio
import time
from datetime import datetime

from bleak import BleakClient, BleakScanner

ADDR = "80:4B:50:BD:E5:6D"
EVENT = "5c7d82a0-9803-11e3-8a6c-0002a5d5c51b"
UNDOC_NOTIFY = {
    "b8066ec0": "b8066ec0-9803-11e3-8346-0002a5d5c51b",
    "d57cda20": "d57cda20-9803-11e3-8426-0002a5d5c51b",
    "a46a4a80": "a46a4a80-9803-11e3-8f3c-0002a5d5c51b",
    "6be8f580": "6be8f580-9803-11e3-ab03-0002a5d5c51b",
}
COUNTERS = "7241b880-a560-11e3-9f31-0002a5d5c51b"

t0 = time.monotonic()


def stamp():
    return f"[{datetime.now():%H:%M:%S}] t={time.monotonic()-t0:7.2f}s"


async def main():
    dev = await BleakScanner.find_device_by_address(ADDR, timeout=15)
    if not dev:
        raise SystemExit("console not found")
    print(f"connected to {dev.address}; subscribing read-only")
    async with BleakClient(dev) as c:

        def cb(name):
            def inner(_s, data):
                print(f"{stamp()}  NOTIFY {name}  <- {bytes(data).hex(' ')}",
                      flush=True)
            return inner

        def on_event(_s, data):
            b = bytes(data)
            tag = "LIVE " if len(b) >= 2 and b[1] == 0x20 else "EVENT"
            print(f"{stamp()}  {tag} EVENT     <- {b.hex(' ')}", flush=True)

        await c.start_notify(EVENT, on_event)
        for name, uuid in UNDOC_NOTIFY.items():
            try:
                await c.start_notify(uuid, cb(name))
            except Exception as e:
                print(f"  could not subscribe {name}: {type(e).__name__}")

        print("subscribed. start a workout and ride. Ctrl-C to stop.", flush=True)
        last = None
        while True:
            try:
                v = bytes(await c.read_gatt_char(COUNTERS))
                if v != last:
                    print(f"{stamp()}  READ  7241b880  <- {v.hex(' ')}", flush=True)
                    last = v
            except Exception as e:
                print(f"{stamp()}  read failed: {type(e).__name__}", flush=True)
            await asyncio.sleep(2.0)


asyncio.run(main())
