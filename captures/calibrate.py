#!/usr/bin/env python3
"""Derive mi/revolution and JOULES_PER_COUNT from a steady calibration ride.

Both constants are solved from *rates*, not totals, so the ride's elapsed time
cancels out and the edge effects of a capture that starts a frame or two after
the console's state-1 event contribute nothing:

    mi_per_rev = avg_speed_mph / (3600 * rev_per_sec)
    JPC        = avg_power_watts / B_counts_per_sec

That only requires the captured window to be representative of the ride, which
is exactly what "hold one cadence" buys us.  The steadiness report below is the
check on that assumption.

Usage: calibrate.py <capture.log> <avg_speed_mph> <avg_power_watts> [<distance_mi>]
"""
import re
import statistics
import sys


def parse(path):
    rows, lastraw = [], None
    for line in open(path):
        m = re.search(r'raw <- ((?:[0-9a-f]{2} )+[0-9a-f]{2})', line)
        if m:
            b = bytes.fromhex(m.group(1).replace(' ', ''))
            if len(b) >= 17 and b[1] == 0x20:
                lastraw = b
            continue
        m = re.match(r'\[(\d\d:\d\d:\d\d)\] t=\s*([\d.]+)s', line)
        if m and lastraw is not None:
            rows.append((float(m.group(2)), lastraw))
            lastraw = None
    return rows


def main():
    path, mph, watts = sys.argv[1], float(sys.argv[2]), float(sys.argv[3])
    dist = float(sys.argv[4]) if len(sys.argv) > 4 else None
    rows = parse(path)
    if len(rows) < 30:
        sys.exit(f"only {len(rows)} frames -- too short to calibrate")

    seq = lambda b: int.from_bytes(b[3:7], 'little')
    A = lambda b: int.from_bytes(b[7:10], 'little') / 256
    B = lambda b: int.from_bytes(b[10:14], 'little')

    span = rows[-1][0] - rows[0][0]
    n = len(rows) - 1
    dseq = sorted({seq(rows[i + 1][1]) - seq(rows[i][1]) for i in range(n)})
    revs = (seq(rows[-1][1]) - seq(rows[0][1])) / 32
    dA = sum((A(rows[i + 1][1]) - A(rows[i][1])) % 65536 for i in range(n))
    dB = sum((B(rows[i + 1][1]) - B(rows[i][1])) % (1 << 32) for i in range(n))
    res = sorted({b[16] for _, b in rows})

    rev_s, B_s, A_s = revs / span, dB / span, dA / span
    print(f"capture: {len(rows)} frames, {span:.1f}s, resistance {res}, dSeq {dseq}")
    if len(res) > 1:
        print("  !! resistance changed mid-ride -- recapture")

    # Steadiness: per-frame cadence across thirds of the ride.
    third = span / 3
    print("\nsteadiness (cadence by third of ride):")
    for k in range(3):
        sub = [r for r in rows if k * third <= r[0] - rows[0][0] < (k + 1) * third]
        if len(sub) > 1:
            s = sub[-1][0] - sub[0][0]
            r = (seq(sub[-1][1]) - seq(sub[0][1])) / 32
            print(f"  third {k + 1}: {r / s * 60:6.1f} rpm   ({len(sub)} frames)")
    inst = [60 / ((rows[i + 1][0] - rows[i][0]) /
                  ((seq(rows[i + 1][1]) - seq(rows[i][1])) / 32))
            for i in range(n) if rows[i + 1][0] > rows[i][0]]
    print(f"  overall {rev_s * 60:.1f} rpm, per-frame sd "
          f"{statistics.pstdev(inst):.1f} rpm ({100 * statistics.pstdev(inst) / statistics.mean(inst):.1f}%)")

    print(f"\nA clock check: {A_s:.1f} counts/sec "
          f"(expect ~1023 if it is still a clock)")

    mi_per_rev = mph / (3600 * rev_s)
    jpc = watts / B_s
    print(f"\n{'':22}{'derived':>16}")
    print(f"{'MILES_PER_REV':22}{mi_per_rev:>16.8f}   ({1/mi_per_rev:.0f} rev/mile)")
    print(f"{'JOULES_PER_COUNT':22}{jpc:>16.8e}   ({1/jpc:.0f} counts/joule)")
    print(f"{'  (was)':22}{2.194351e-04:>16.8e}   -> {jpc/2.194351e-04:.3f}x")
    if dist:
        print(f"\ncross-check via record distance {dist} mi over {revs:.0f} captured revs: "
              f"{dist/revs:.8f} mi/rev ({100*(dist/revs)/mi_per_rev-100:+.1f}% vs rate method)")


if __name__ == "__main__":
    main()
