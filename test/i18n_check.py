#!/usr/bin/env python3
"""Every literal t("...") in src/ has a German/French entry in src/I18n.java; also lists repeated and unused keys.
python3 test/i18n_check.py   (exit 1 when a text has no entry or a key is repeated)"""
import pathlib, re, sys

src = pathlib.Path(__file__).resolve().parent.parent / "src"
LIT = r'"((?:[^"\\]|\\.)*)"'
used, keys = {}, {}
for f in sorted(src.glob("*.java")):
    text = f.read_text(encoding="utf-8")
    if f.name == "I18n.java":
        for m in re.finditer(r'\badd\(\s*' + LIT, text):
            keys.setdefault(m.group(1), []).append(text.count("\n", 0, m.start()) + 1)
    else:
        for m in re.finditer(r'\bt\(\s*' + LIT + r'\s*\)', text):
            used.setdefault(m.group(1), f"{f.name}:{text.count(chr(10), 0, m.start()) + 1}")

missing = [(w, s) for w, s in used.items() if w not in keys]
repeated = [(k, l) for k, l in keys.items() if len(l) > 1]
all_src = "".join(f.read_text(encoding="utf-8") for f in src.glob("*.java") if f.name != "I18n.java")
unused = [k for k in keys if '"' + k + '"' not in all_src]
for w, s in missing: print(f"no entry  {s}  {w}")
for k, l in repeated: print(f"repeated  I18n.java:{l}  {k}")
for k in unused: print(f"unused    {k}")
print(f"{len(used)} texts, {len(keys)} entries: {len(missing)} without entry, {len(repeated)} repeated, {len(unused)} unused")
sys.exit(1 if missing or repeated else 0)
