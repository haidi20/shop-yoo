"""Finds the centered logo square as a uniform region.

The backdrop is a smooth gradient, so neighbouring pixels differ by a
little; the logo square is a flat fill, so a run of near-identical pixels
marks it. Prints the longest flat run per axis.
"""

import sys

from PIL import Image


def flat_runs(values: list[tuple[int, int, int]], tolerance: int) -> list[tuple[int, int]]:
    runs = []
    start = 0
    for i in range(1, len(values)):
        previous, current = values[i - 1], values[i]
        if max(abs(a - b) for a, b in zip(previous, current)) > tolerance:
            if i - start >= 24:
                runs.append((start, i - 1))
            start = i
    if len(values) - start >= 24:
        runs.append((start, len(values) - 1))
    return runs


def main(path: str) -> None:
    img = Image.open(path).convert("RGB")
    w, h = img.size
    px = img.load()
    for tolerance in (6, 10, 14):
        row = [px[x, h // 2] for x in range(w)]
        col = [px[w // 2, y] for y in range(h)]
        print(tolerance, "x", flat_runs(row, tolerance))
        print(tolerance, "y", flat_runs(col, tolerance))


if __name__ == "__main__":
    main(sys.argv[1])
