#!/bin/bash
# Renders every page of the launcher in dark and light to build/shots/ (needs ./build.sh first).
# Uses a copy of this Mac's launcher data, so My gear lists real mods; nothing of the real data is written.
set -euo pipefail
cd "$(dirname "$0")/.."
REAL="$HOME/Library/Application Support/PatchbayLauncher"
BML="$HOME/Library/Application Support/BML"
D=/tmp/launcher-shots
rm -rf "$D" && mkdir -p "$D/data/installs" "$D/bml"
cp "$REAL/settings.properties" "$REAL/sources.json" "$REAL/current.txt" "$D/data/" 2>/dev/null || true
cp -R "$REAL/cache" "$REAL/devices" "$D/data/" 2>/dev/null || true
for i in "$REAL"/installs/*; do mkdir -p "$D/data/installs/$(basename "$i")" && cp -R "$i/mods" "$i/maps" "$i"/*.sh "$i"/*.command "$i"/*.json "$D/data/installs/$(basename "$i")/"; done
cp "$BML"/*.properties "$D/bml/" 2>/dev/null || true
mkdir -p build/test
# the runtime the installed app uses (Bitwig's Java 25), so the tall Mac title bar is on as in the app
JAVA="/Applications/Bitwig Studio.app/Contents/PlugIns/JavaVM-arm64.bundle/Contents/Home/bin/java"
[ -x "$JAVA" ] || JAVA=/opt/homebrew/opt/openjdk@25/bin/java
/opt/homebrew/opt/openjdk@25/bin/javac -cp build/classes -d build/test test/Shot.java
TABS=(gear:mods gear:devices gear:themes browse:mods browse:devices browse:themes sources guide
      settings/patchbay settings/general settings/appearance settings/github settings/backup settings/advanced)
for look in ${LOOKS:-dark light}; do
  LAUNCHER_DEMO=shot "$JAVA" --enable-native-access=ALL-UNNAMED -cp build/classes:build/test -Dlauncher.data="$D/data" -Dlauncher.bmlsettings="$D/bml" -Dlauncher.logo=true ${SHOT_JAVA_OPTS:-} \
    ${FIXTURES:+-Dlauncher.fixtures=$FIXTURES} Shot build/shots "$look" ${ONLY:-"${TABS[@]}"}
done
