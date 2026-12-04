#!/usr/bin/env python3
"""Compares two map pack folders (e.g. the Rust and the Python automap output): remap rows as sets, builds.json entries."""
import gzip, json, pathlib, sys

def rows(p):
    return set(gzip.open(p, 'rt', encoding='utf-8').read().splitlines())

def builds(d):
    return {b['build_key']: b for b in json.loads((d / 'builds.json').read_text())['builds']}

a, b = pathlib.Path(sys.argv[1]), pathlib.Path(sys.argv[2])
fa = sorted(p.name for p in (a / 'remap').glob('*.tsv.gz'))
fb = sorted(p.name for p in (b / 'remap').glob('*.tsv.gz'))
same = fa == fb
if not same:
    print('remap files differ:', set(fa) ^ set(fb))
for n in sorted(set(fa) & set(fb)):
    ra, rb = rows(a / 'remap' / n), rows(b / 'remap' / n)
    if ra != rb:
        same = False
        print(f'{n}: {len(ra)} vs {len(rb)} rows, only A {len(ra - rb)}, only B {len(rb - ra)}')
        for r in sorted(ra - rb)[:5]: print('  A', r)
        for r in sorted(rb - ra)[:5]: print('  B', r)
    else:
        print(f'{n}: {len(ra)} rows identical')
ba, bb = builds(a), builds(b)
if ba != bb:
    same = False
    print('builds.json differs')
    for k in sorted(set(ba) | set(bb)):
        if ba.get(k) != bb.get(k): print(' ', k, ba.get(k), '|', bb.get(k))
print('IDENTICAL' if same else 'DIFFERENT')
sys.exit(0 if same else 1)
