#!/bin/bash
# Regenerates every app icon file from the SVGs in this folder. Run on a Mac; the outputs are committed,
# so build.sh (also on Linux) never needs this.
#   app-f.svg          the f with the patch-cable crossbar, used for 40 px and up
#   app-f-small.svg    the plain f on a 128 grid, used for 16-32 px (straight edges land on whole pixels)
#   AppIcon.icon       Icon Composer document for macOS (background = its gradient fill, Assets/f.svg = the f layer)
# Needs: Xcode 26 or later (swift, actool; .icon support), python3 with Pillow (only for the Windows .ico).
set -euo pipefail
cd "$(dirname "$0")"
ROOT=..
TMP=$(mktemp -d)
trap 'rm -rf "$TMP"' EXIT

png() { swift svg2png.swift "$@"; }

# 0. the f layer of AppIcon.icon: app-f.svg without its square, the square's 824 grown to the full 1024 canvas
#    (Icon Composer's canvas is the icon shape; the system draws the shape and adds the margin)
python3 - <<'EOF'
import re
s = open("app-f.svg").read()
s = re.sub(r"\s*<defs>.*?</defs>|\s*<rect[^>]*/>|\s*<!--.*?-->", "", s, flags=re.S)
s = s.replace('viewBox="0 0 1024 1024">', 'width="1024" height="1024" viewBox="100 100 824 824">\n <!-- made from app-f.svg by build-icons.sh -->', 1)
open("AppIcon.icon/Assets/f.svg", "w").write(s)
EOF

# 1. macOS: Assets.car (light, dark, tinted and clear looks, plus flat images for macOS 11-15) and AppIcon.icns
RES="$ROOT/macos/app/Patchbay Launcher.app/Contents/Resources"
mkdir -p "$TMP/car"
xcrun actool --compile "$TMP/car" --app-icon AppIcon --platform macosx --minimum-deployment-target 12.0 \
  --target-device mac --output-partial-info-plist "$TMP/car/partial.plist" \
  --errors --warnings --output-format human-readable-text AppIcon.icon
cp "$TMP/car/Assets.car" "$TMP/car/AppIcon.icns" "$RES/"

# 2. sizes from both drawings
SMALL="16 24 32"
LARGE="40 48 64 96 128 256 512"
png app-f-small.svg $(for s in $SMALL; do echo "$s:$TMP/$s.png"; done)
png app-f.svg $(for s in $LARGE; do echo "$s:$TMP/$s.png"; done)
png app-f-small.svg "20:$TMP/20.png"   # Windows only

# 3. Windows
python3 make-ico.py "$ROOT/windows/app.ico" $(for s in 16 20 24 32 40 48 64 96 128 256; do echo "$TMP/$s.png"; done)

# 4. Linux: the window icon sizes inside the jar, and a hicolor theme tree for the tarball
for s in 16 32 64 128 256; do cp "$TMP/$s.png" "$ROOT/res/icon-$s.png"; done
for s in 16 24 32 48 64 128 256 512; do
  mkdir -p "linux/hicolor/${s}x${s}/apps"
  cp "$TMP/$s.png" "linux/hicolor/${s}x${s}/apps/patchbay-launcher.png"
done
mkdir -p linux/hicolor/scalable/apps
cp app-f.svg linux/hicolor/scalable/apps/patchbay-launcher.svg
cp app-f.svg patchbay-launcher.svg
echo "icons done"
