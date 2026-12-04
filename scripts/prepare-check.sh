#!/bin/sh
# BML's own preparation of the user's enabled mods against one map pack and one Bitwig jar folder, with no Bitwig
# running: the launcher's Doctor check in a throwaway root. macOS packs only (BML prepares for the host platform).
#   sh scripts/prepare-check.sh INSTALL PACK_DIR JAR_DIR
# INSTALL  a BML install (loader/, mods/); PACK_DIR  a map pack folder; JAR_DIR  folder with bitwig.jar (+ libs.jar)
set -eu
INSTALL=$1 PACK=$2 JARS=$3
T=$(mktemp -d /tmp/prepare-check.XXXXXX)
trap 'rm -rf "$T"' EXIT
mkdir -p "$T/loader" "$T/maps" "$T/state"
for p in "$INSTALL"/loader/*; do [ "$(basename "$p")" = mod-runtime ] || cp -cR "$p" "$T/loader/"; done
cp -cR "$(cd "$PACK" && pwd -P)" "$T/maps/"  # the real folder, also for a symlink or a trailing slash
for f in BUILD-INFO.json RELEASE-MANIFEST.json; do [ -f "$INSTALL/$f" ] && cp "$INSTALL/$f" "$T/"; done
# mods read Bitwig's resources next to the jars; borrow the installed app's when the jar folder has none
if [ ! -d "$JARS/../Resources" ]; then
  mkdir -p "$T/app/Contents/Java"
  for f in "$JARS"/*; do cp -cR "$f" "$T/app/Contents/Java/"; done
  cp -cR "/Applications/Bitwig Studio.app/Contents/Resources" "$T/app/Contents/Resources"
  ln -s "/Applications/Bitwig Studio.app/Contents/PlugIns" "$T/app/Contents/PlugIns"
  JARS=$T/app/Contents/Java
fi
# the mods the user last started Bitwig with, or $MODS (comma list); BML adds what they require
MODS=${MODS:-$(tr '\n' ',' < "$INSTALL/state/launch-enabled-mods.txt" | sed 's/,$//')}
printf '%s\n' "$MODS" | tr ',' '\n' > "$T/state/check-mods.txt"
BML_MOD_SELECTION_ACTIVE=1 BML_ENABLED_MODS_FILE="$T/state/check-mods.txt" BML_ENABLED_MOD_IDS="$MODS" BML_TRACE_ENABLED=0 \
  sh "$T/loader/prepare-mod.sh" "$JARS" "$INSTALL/mods"
