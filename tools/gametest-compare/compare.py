"""Compares two directories of client game test screenshots.

Usage: uv run compare.py <reference dir> <candidate dir> <output dir>

Screenshots are matched by name without the numeric prefix. For each pair, the script prints how much of the image
differs and writes "<name>.png" with the reference, the candidate, and an amplified difference side by side.
"""
import sys
from pathlib import Path

import numpy as np
from PIL import Image

# Channel difference (0-255) above which a pixel counts as different
THRESHOLD = 12


def load(directory: Path) -> dict[str, Path]:
    return {path.name.split("_", 1)[1]: path for path in sorted(directory.glob("*.png"))}


def main() -> None:
    reference_dir, candidate_dir, output_dir = (Path(arg) for arg in sys.argv[1:4])
    output_dir.mkdir(parents=True, exist_ok=True)

    reference, candidate = load(reference_dir), load(candidate_dir)

    for name in sorted(reference.keys() & candidate.keys()):
        a = np.asarray(Image.open(reference[name]).convert("RGB"), dtype=np.int16)
        b = np.asarray(Image.open(candidate[name]).convert("RGB"), dtype=np.int16)

        if a.shape != b.shape:
            print(f"{name}: size mismatch {a.shape} vs {b.shape}")
            continue

        diff = np.abs(a - b).max(axis=2)
        changed = diff > THRESHOLD
        rows, cols = np.nonzero(changed)
        box = f"x {cols.min()}-{cols.max()}, y {rows.min()}-{rows.max()}" if rows.size else "-"

        print(f"{name}: {changed.mean() * 100:6.2f}% pixels differ, mean {diff.mean():5.2f}, max {diff.max():3d}, "
              f"area {box}")

        amplified = np.clip(diff * 4, 0, 255).astype(np.uint8)
        sheet = np.concatenate([a.astype(np.uint8), b.astype(np.uint8), np.stack([amplified] * 3, axis=2)], axis=1)
        Image.fromarray(sheet).save(output_dir / name)

    for name in sorted(reference.keys() ^ candidate.keys()):
        print(f"{name}: only in {'reference' if name in reference else 'candidate'}")


if __name__ == "__main__":
    main()
