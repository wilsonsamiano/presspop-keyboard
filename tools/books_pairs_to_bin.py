#!/usr/bin/env python3
"""Turns the text book-pair table into app/src/main/assets/books_pairs.bin.

Usage: python3 tools/books_pairs_to_bin.py table.txt books_pairs.bin

The text table has one line per word, "word|next:p,next:p,...", with p in
millionths when the file has a "# units: ppm" line and in ten-thousandths
otherwise. The binary layout is read by BookPairs.read (see BookPairs.kt):
"BKP1", word count, UTF-8 word block (newline separated), row count, then
per row the word's number, its pair count and, per pair, the next word's
number (ascending) and a one-byte log probability. Big-endian.
"""
import math
import struct
import sys

STEPS = 42.5


def quantize(p):
    if p <= 0:
        return 0
    return max(1, min(255, int(math.floor((math.log10(p) + 6) * STEPS + 0.5))))


def main(src, dst):
    scale = 1e-4
    rows = []
    words = {}
    order = []

    def wid(w):
        if w not in words:
            words[w] = len(order)
            order.append(w)
        return words[w]

    with open(src, encoding="utf-8") as f:
        for line in f:
            line = line.rstrip("\n")
            if line.startswith("#"):
                if "units: ppm" in line:
                    scale = 1e-6
                continue
            if "|" not in line:
                continue
            prev, rest = line.split("|", 1)
            pairs = []
            for item in rest.split(","):
                w, _, v = item.rpartition(":")
                if not w or not v.isdigit() or int(v) <= 0:
                    continue
                pairs.append((wid(w), quantize(int(v) * scale)))
            if pairs:
                rows.append((wid(prev), sorted(pairs)))
    if len(order) > 32767:
        sys.exit("too many words for 2-byte numbers")
    block = "\n".join(order).encode("utf-8")
    with open(dst, "wb") as out:
        out.write(b"BKP1")
        out.write(struct.pack(">ii", len(order), len(block)))
        out.write(block)
        out.write(struct.pack(">i", len(rows)))
        for prev, pairs in rows:
            out.write(struct.pack(">HH", prev, len(pairs)))
            out.write(b"".join(struct.pack(">HB", i, q) for i, q in pairs))
    print(f"{len(order)} words, {len(rows)} rows, {sum(len(p) for _, p in rows)} pairs")


if __name__ == "__main__":
    main(sys.argv[1], sys.argv[2])
