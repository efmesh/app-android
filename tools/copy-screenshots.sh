#!/bin/sh
# SPDX-License-Identifier: GPL-3.0-or-later
# Copies the latest Paparazzi output (app/src/test/snapshots/images, git-ignored, long test names) into the committed
# screenshots/<variant>/<screen>.png. The variant folders are replaced, so screens that no longer exist go too;
# screenshots/map-render/ (from tools/map-render-check.mjs) is left alone. Run after ./gradlew :app:recordPaparazziDebug.
set -eu
cd "$(dirname "$0")/.."
SRC=app/src/test/snapshots/images
[ -d "$SRC" ] || { echo "no $SRC: run ./gradlew --no-daemon :app:recordPaparazziDebug first" >&2; exit 1; }
for v in small-day small-night large-day large-night small-day-text150 large-day-text200 small-day-text200; do
  mkdir -p "screenshots/$v"; find "screenshots/$v" -maxdepth 1 -name '*.png' -delete
done
n=0
for f in "$SRC"/*.png; do
  b=$(basename "$f")
  case "$b" in
    *ScreenshotTest_*) v=$(printf '%s' "$b" | sed -E 's/.*\[([^]]+)\]_.*/\1/'); name=$(printf '%s' "$b" | sed -E 's/.*\]_//') ;;
    *LargeTextSmallPhoneTest_*) v=small-day-text200; name=$(printf '%s' "$b" | sed -E 's/^.*LargeTextSmallPhoneTest_[^_]+_[^_]+_//') ;;
    *) continue ;;
  esac
  cp "$f" "screenshots/$v/$name"; n=$((n + 1))
done
echo "copied $n screenshots"
