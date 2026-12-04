#!/bin/sh
# Indexes of the Bitwig jars we have, for the maps release: index-<build>.bin.gz holds what the launcher's map
# builder reads from a source build's jar, so users can build a map from a pack whose jar they do not have.
#   sh scripts/make-indexes.sh LAUNCHER_JAR OUT JAR...
# The build key is read from each jar (platform-version).
set -eu
L=$1 OUT=$2
shift 2
mkdir -p "$OUT"
for j in "$@"; do
  key=$(java -cp "$L" PatchbayLauncher --automap-identify "$j" | sed -n 's/^key=//p')
  [ -n "$key" ] || { echo "no build key in $j" >&2; exit 1; }
  java -Xmx2g -cp "$L" PatchbayLauncher --automap-index "$j" "$key" "$OUT/index-$key.bin.gz"
  echo "$key $(du -h "$OUT/index-$key.bin.gz" | cut -f1)"
done
