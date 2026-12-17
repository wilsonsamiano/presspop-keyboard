#!/usr/bin/env python3
"""Read a SafePop "Export typing log" file and report where typing goes wrong.

Usage:
    python3 tools/analyze_typing_log.py safepop-typing-log.txt

The export holds three kinds of line (see TypingLog.tuningExportText):
    t <tab> word <tab> x,y x,y ...                          a tapped word
    s <tab> word <tab> size <tab> lang <tab> x,y x,y ...     a swiped word
    f <tab> s|t <tab> shown <tab> meant <tab> path or keys   a fixed miss
Points are in key units from the top-left letter key (q), one key across,
one row down. Nothing here touches the network; it only reads the file.

The report lists the most common misses, how far taps land from each key
centre, how swipes start, end and stretch compared with the word's keys,
and plain suggestions for the next round of tuning. Suggestions never
widen or resize key hit targets.
"""
import math
import sys
from collections import Counter, defaultdict

# Key centres in key units, matching FixMemory.kt's QWERTY map
# (row offsets 0, 0.5 and 1.5 keys).
ROWS = ["qwertyuiop", "asdfghjkl", "zxcvbnm"]
OFFSETS = [0.0, 0.5, 1.5]
KEY = {c: (OFFSETS[r] + i, float(r)) for r, row in enumerate(ROWS) for i, c in enumerate(row)}


def points(text):
    out = []
    for pair in text.split():
        try:
            x, y = pair.split(",")
            out.append((float(x), float(y)))
        except ValueError:
            return []
    return out


def word_keys(word):
    return [KEY[c] for c in word.lower() if c in KEY]


def dist(a, b):
    return math.hypot(a[0] - b[0], a[1] - b[1])


def path_length(pts):
    return sum(dist(pts[i], pts[i + 1]) for i in range(len(pts) - 1))


def ideal_length(word):
    keys = word_keys(word)
    # Doubled letters add nothing to a swipe.
    keys = [k for i, k in enumerate(keys) if i == 0 or k != keys[i - 1]]
    return path_length(keys)


def mean(xs):
    return sum(xs) / len(xs) if xs else 0.0


def read(path):
    taps, swipes, fixes = [], [], []
    with open(path, encoding="utf-8") as f:
        for line in f:
            line = line.rstrip("\n")
            if not line or line.startswith("#"):
                continue
            p = line.split("\t")
            if p[0] == "t" and len(p) == 3:
                pts = points(p[2])
                if len(pts) == len(p[1]):
                    taps.append((p[1], pts))
            elif p[0] == "s" and len(p) == 5:
                pts = points(p[4])
                if len(pts) >= 2:
                    swipes.append((p[1], p[2], pts))
            elif p[0] == "f" and len(p) == 5:
                fixes.append((p[1], p[2].lower(), p[3].lower(), p[4]))
    return taps, swipes, fixes


def report(path):
    taps, swipes, fixes = read(path)
    print(f"File: {path}")
    print(f"{len(taps)} tapped words, {len(swipes)} swiped words, {len(fixes)} fixed misses\n")
    suggestions = []

    # 1. Misses the user fixed.
    if fixes:
        print("Most common fixed misses (shown -> meant):")
        pairs = Counter((k, shown, meant) for k, shown, meant, _ in fixes)
        for (k, shown, meant), n in pairs.most_common(25):
            how = "swipe" if k == "s" else "tap"
            print(f"  {n:3d}  {shown} -> {meant}  ({how})")
        meant_counts = Counter(meant for _, _, meant, _ in fixes)
        often = [w for w, n in meant_counts.most_common(10) if n >= 2]
        if often:
            suggestions.append(
                "Add a WilsonMissesTest case for each word fixed twice or more: " + ", ".join(often) + ".")
        # Fixed swipes whose path starts or ends far from the meant word.
        far = []
        for k, shown, meant, data in fixes:
            if k != "s":
                continue
            pts, keys = points(data), word_keys(meant)
            if len(pts) >= 2 and keys:
                far.append((dist(pts[0], keys[0]), dist(pts[-1], keys[-1])))
        if far:
            print(f"  Fixed swipes: start {mean([a for a, _ in far]):.2f} keys and end "
                  f"{mean([b for _, b in far]):.2f} keys from the meant word's first and last letter.")
        print()

    # 2. Taps: offset from each key centre.
    if taps:
        per_key = defaultdict(list)
        for word, pts in taps:
            for c, p in zip(word.lower(), pts):
                if c in KEY:
                    k = KEY[c]
                    per_key[c].append((p[0] - k[0], p[1] - k[1]))
        all_off = [o for v in per_key.values() for o in v]
        dx, dy = mean([o[0] for o in all_off]), mean([o[1] for o in all_off])
        spread = math.sqrt(mean([(o[0] - dx) ** 2 + (o[1] - dy) ** 2 for o in all_off]))
        print(f"Taps: {len(all_off)} letters. Average landing {dx:+.2f} keys across, {dy:+.2f} rows down; "
              f"spread {spread:.2f} keys.")
        print("Keys with the biggest average offset (at least 8 taps):")
        rows = []
        for c, v in per_key.items():
            if len(v) >= 8:
                ox, oy = mean([o[0] for o in v]), mean([o[1] for o in v])
                rows.append((math.hypot(ox, oy), c, ox, oy, len(v)))
        for d, c, ox, oy, n in sorted(rows, reverse=True)[:10]:
            print(f"  {c}: {ox:+.2f} across, {oy:+.2f} down over {n} taps")
        if abs(dy) > 0.15 or abs(dx) > 0.15:
            suggestions.append(
                f"Taps land {dx:+.2f} across and {dy:+.2f} down on average. The on-device touch model "
                "already learns this; start its prior from these offsets (TouchModel), not from wider keys.")
        if spread > 0.45:
            suggestions.append(
                f"Tap spread is {spread:.2f} keys. Raise the tap decoder's spatial sigma toward this "
                "so near-miss keys cost less in TapDecoder.")
        print()

    # 3. Swipes: start, end and length against the word's own keys.
    if swipes:
        starts, ends, ratios, by_size = [], [], [], defaultdict(list)
        for word, size, pts in swipes:
            keys = word_keys(word)
            if len(keys) < 2:
                continue
            starts.append((pts[0][0] - keys[0][0], pts[0][1] - keys[0][1]))
            ends.append((pts[-1][0] - keys[-1][0], pts[-1][1] - keys[-1][1]))
            ideal = ideal_length(word)
            if ideal > 0.5:
                r = path_length(pts) / ideal
                ratios.append(r)
                by_size[size].append(r)
        if starts:
            sd = mean([math.hypot(*s) for s in starts])
            ed = mean([math.hypot(*e) for e in ends])
            print(f"Swipes: {len(starts)} words. Start lands {sd:.2f} keys from the first letter "
                  f"(average {mean([s[0] for s in starts]):+.2f}, {mean([s[1] for s in starts]):+.2f}); "
                  f"end lands {ed:.2f} keys from the last letter "
                  f"(average {mean([e[0] for e in ends]):+.2f}, {mean([e[1] for e in ends]):+.2f}).")
            ratios.sort()
            med = ratios[len(ratios) // 2] if ratios else 0
            print(f"Swipe length is {med:.2f} times the straight key-to-key length (median).")
            for size, v in sorted(by_size.items()):
                v.sort()
                print(f"  size {size}: median {v[len(v) // 2]:.2f} over {len(v)} swipes")
            if ed > 0.6:
                suggestions.append(
                    f"Swipes end {ed:.2f} keys from the last letter. Loosen the end weight or end radius "
                    "in SwipeDecoder so short last strokes are forgiven.")
            if sd > 0.6:
                suggestions.append(
                    f"Swipes start {sd:.2f} keys from the first letter. Loosen the start weight in SwipeDecoder.")
            if med and (med < 0.85 or med > 1.4):
                suggestions.append(
                    f"Swipe length is {med:.2f} times the key path. Re-centre SwipeDecoder's length gate "
                    "and length cost on this ratio.")
        print()

    print("Suggestions for the next round:")
    if not suggestions:
        suggestions.append("Nothing stands out yet. More words in the log will sharpen this.")
    for s in suggestions:
        print(f"  - {s}")


if __name__ == "__main__":
    if len(sys.argv) != 2:
        print(__doc__)
        sys.exit(1)
    report(sys.argv[1])
