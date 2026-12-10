#!/usr/bin/env python3
"""Generate the compact warehouse v3 structures, or verify bytes with --check.

Requires nbtlib. This generator never reads or alters the v1/v2 templates.
File axes: x across the facade, z toward the south entrance, y=0 the floor.
"""
import argparse
from collections import Counter, deque
import gzip
import io
from pathlib import Path

import nbtlib


SIZE = (11, 7, 9)
DATA_VERSION = 3953  # Same vanilla structure schema as the shipped v1/v2 templates.
MATERIALS = {
    "plains": ("oak", "cobblestone"),
    "desert": ("acacia", "sandstone"),
    "taiga": ("spruce", "cobblestone"),
}
BARRELS = {(x, 1, z) for x in (2, 8) for z in range(2, 6)}
OUT = Path(__file__).resolve().parents[1] / "src/main/resources/data/villagerplus/templates"


def design(wood, masonry):
    blocks = {}

    def put(x, y, z, name, **properties):
        point = (x, y, z)
        if point in blocks or any(not 0 <= v < bound for v, bound in zip(point, SIZE)):
            raise ValueError(f"duplicate or out-of-range block: {point}")
        blocks[point] = (name, tuple(sorted(properties.items())))

    # Stone footing and covered loading apron; the slab roof does not create an upstairs.
    for x in range(1, 10):
        for z in range(1, 8):
            edge = x in (1, 9) or z in (1, 7)
            put(x, 0, z, masonry if edge else f"{wood}_planks")
    for x in range(3, 8):
        put(x, 0, 8, masonry)

    for x in range(1, 10):
        for z in range(1, 8):
            if x not in (1, 9) and z not in (1, 7):
                continue
            for y in range(1, 4):
                if z == 7 and 4 <= x <= 6 and y < 3:
                    continue
                corner = x in (1, 9) and z in (1, 7)
                loading_frame = z == 7 and (x in (3, 7) or 4 <= x <= 6 and y == 3)
                # Low side slit windows overlook the working aisle, not the storage banks.
                window = x in (1, 9) and z in (3, 5) and y == 2
                if window:
                    continue
                if corner or loading_frame:
                    put(x, y, z, f"{wood}_log", axis="x" if y == 3 and 4 <= x <= 6 else "y")
                else:
                    put(x, y, z, masonry if y == 1 else f"{wood}_planks")

    for x in (3, 7):
        for y in (1, 2):
            put(x, y, 8, f"{wood}_log", axis="y")
    for x in range(3, 8):
        put(x, 3, 8, f"{wood}_slab", type="top", waterlogged="false")

    # A three-course stepped gable in purchasable full planks. Early villages
    # already need shaped stock for barrels; don't add 66 stair demands.
    for x in range(11):
        for z in range(9):
            height = min(6, max(4, 3 + min(z, 8 - z)))
            put(x, height, z, f"{wood}_planks")

    for x in (1, 9):
        for z in range(2, 7):
            put(x, 4, z, f"{wood}_planks")
        for z in range(3, 6):
            put(x, 5, z, f"{wood}_planks")

    for x, y, z in sorted(BARRELS):
        put(x, y, z, "barrel", facing="east" if x == 2 else "west", open="false")
    return blocks


def validate(blocks):
    assert {point for point, (name, _) in blocks.items() if name == "barrel"} == BARRELS
    assert not any(name.endswith(("_door", "_bed", "chest")) for name, _ in blocks.values())
    assert all((x, y, z) not in blocks for x in range(4, 7) for y in (1, 2) for z in (7, 8))

    # Check two-high walkability from the entrance through the aisle.
    start = (5, 8)
    seen = {start}
    pending = deque([start])
    while pending:
        x, z = pending.popleft()
        for stand in ((x - 1, z), (x + 1, z), (x, z - 1), (x, z + 1)):
            sx, sz = stand
            if (stand in seen or (sx, 0, sz) not in blocks
                    or any((sx, y, sz) in blocks for y in (1, 2))):
                continue
            seen.add(stand)
            pending.append(stand)
    assert all((5, z) in seen for z in range(2, 9))
    assert all(((3 if x == 2 else 7), z) in seen for x, _, z in BARRELS)


def encode(blocks):
    states = sorted(set(blocks.values()))
    indexes = {state: idx for idx, state in enumerate(states)}
    palette = []
    for name, properties in states:
        state = nbtlib.Compound({"Name": nbtlib.String(f"minecraft:{name}")})
        if properties:
            state["Properties"] = nbtlib.Compound({key: nbtlib.String(value) for key, value in properties})
        palette.append(state)
    entries = [
        nbtlib.Compound({"pos": nbtlib.List[nbtlib.Int](point), "state": nbtlib.Int(indexes[blocks[point]])})
        for point in sorted(blocks, key=lambda p: (p[1], p[2], p[0]))
    ]
    nbt = nbtlib.File({
        "DataVersion": nbtlib.Int(DATA_VERSION),
        "size": nbtlib.List[nbtlib.Int](SIZE),
        "palette": nbtlib.List[nbtlib.Compound](palette),
        "blocks": nbtlib.List[nbtlib.Compound](entries),
        "entities": nbtlib.List[nbtlib.Compound](),
    })
    raw = io.BytesIO()
    nbt.write(raw)
    compressed = io.BytesIO()
    with gzip.GzipFile(filename="", fileobj=compressed, mode="wb", mtime=0) as out:
        out.write(raw.getvalue())
    return compressed.getvalue()


def main():
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument("--check", action="store_true", help="compare deterministic output with checked-in files")
    args = parser.parse_args()
    for family, materials in MATERIALS.items():
        path = OUT / f"lagerhaus_v3_{family}.nbt"
        blocks = design(*materials)
        validate(blocks)
        expected = encode(blocks)
        if args.check:
            if not path.is_file() or path.read_bytes() != expected:
                parser.exit(1, f"{path.name} is not up to date\n")
        else:
            path.write_bytes(expected)
        counts = Counter(name for name, _ in blocks.values())
        print(f"{path.name}: {SIZE}, {len(blocks)} blocks, {counts['barrel']} barrels; {dict(sorted(counts.items()))}")


if __name__ == "__main__":
    main()
