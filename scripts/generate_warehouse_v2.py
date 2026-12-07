#!/usr/bin/env python3
"""Derive versioned warehouse files from shipped v1; requires nbtlib.

Keep v1 untouched: saved cursors and repair records depend on its exact sequence.
"""
from pathlib import Path
import nbtlib

root = Path(__file__).resolve().parents[1] / 'src/main/resources/data/villagerplus/templates'
for family in ('plains', 'desert', 'taiga'):
    source = nbtlib.load(root / f'lagerhaus_{family}.nbt')
    palette = source['palette']
    blocks = source['blocks']
    positions = {tuple(map(int, block['pos'])): block for block in blocks}
    def valid(block):
        state = palette[int(block['state'])]
        if not str(state['Name']).endswith('_door'):
            return True
        x, y, z = map(int, block['pos'])
        half = str(state['Properties']['half'])
        other = positions.get((x, y + (1 if half == 'lower' else -1), z))
        if other is None:
            return False
        candidate = palette[int(other['state'])]
        return (candidate['Name'] == state['Name'] and
                str(candidate['Properties']['half']) == ('upper' if half == 'lower' else 'lower'))
    source['blocks'] = nbtlib.List[nbtlib.Compound]([b for b in blocks if valid(b)])
    source.save(root / f'lagerhaus_v2_{family}.nbt', gzipped=True)
