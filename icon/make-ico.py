"""Packs square PNGs into a Windows .ico: 32-bit BMP entries, the 256 px one PNG-compressed (as Windows' own icons are).
usage: python3 make-ico.py <out.ico> <png> [<png> ...]   (needs Pillow)"""
import struct
import sys

from PIL import Image


def bmp_entry(im):
    w, h = im.size
    rows = [im.tobytes("raw", "BGRA")[y * w * 4:(y + 1) * w * 4] for y in range(h)]
    xor = b"".join(reversed(rows))  # BMP rows go bottom-up
    stride = (w + 31) // 32 * 4
    alpha = im.getchannel("A").load()
    mask = bytearray()
    for y in reversed(range(h)):  # the 1-bit mask for old readers: set where fully transparent
        row = bytearray(stride)
        for x in range(w):
            if alpha[x, y] == 0:
                row[x // 8] |= 0x80 >> (x % 8)
        mask += row
    header = struct.pack("<IiiHHIIiiII", 40, w, h * 2, 1, 32, 0, len(xor) + len(mask), 0, 0, 0, 0)
    return header + xor + bytes(mask)


def main(out, pngs):
    entries = []
    for path in pngs:
        im = Image.open(path).convert("RGBA")
        assert im.width == im.height, path
        data = open(path, "rb").read() if im.width >= 256 else bmp_entry(im)
        entries.append((im.width, data))
    blob = struct.pack("<HHH", 0, 1, len(entries))
    offset = 6 + 16 * len(entries)
    for size, data in entries:
        blob += struct.pack("<BBBBHHII", size % 256, size % 256, 0, 0, 1, 32, len(data), offset)
        offset += len(data)
    with open(out, "wb") as f:
        f.write(blob + b"".join(d for _, d in entries))
    sizes = sorted(Image.open(out).info["sizes"])  # self-check: Pillow reads every entry back
    assert sizes == sorted((s, s) for s, _ in entries), sizes


if __name__ == "__main__":
    main(sys.argv[1], sys.argv[2:])
