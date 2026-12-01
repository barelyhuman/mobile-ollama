#!/usr/bin/env bash
# Regenerates the launcher icons from design/logo.svg.
# Requires rsvg-convert (brew install librsvg) and python3.
# Usage: scripts/generate-icons.sh [res-dir]   (default: app/src/main/res)
set -euo pipefail

ROOT="$(cd "$(dirname "$0")/.." && pwd)"
SRC="$ROOT/design/logo.svg"
RES="${1:-$ROOT/app/src/main/res}"
BG_COLOR="#0A0A0A"   # adaptive icon background (flat; adaptive layers can't use the SVG gradient)
FG_SCALE="0.85"      # keeps the artwork inside the 66/108 adaptive safe zone
FG_CENTER_Y="549"    # vertical centre of the artwork's bounding box in the SVG

command -v rsvg-convert >/dev/null || { echo "rsvg-convert not found (brew install librsvg)" >&2; exit 1; }
[ -f "$SRC" ] || { echo "missing $SRC" >&2; exit 1; }

TMP="$(mktemp -d)"
trap 'rm -rf "$TMP"' EXIT

# Derive the foreground-only and round variants from the source SVG.
python3 - "$SRC" "$TMP" "$FG_SCALE" "$FG_CENTER_Y" <<'PY'
import sys
src, tmp, scale, cy = sys.argv[1:]
s = open(src).read()
g0 = s.index('<g transform="translate(512 560)')
inner = s[s.index('>', g0) + 1 : s.rindex('</g>\n</svg>')]
head = s[: s.index('<rect')]
art = (f'<g transform="translate(512 512) scale({scale}) translate(-512 -{cy})">'
       f'<g transform="translate(512 560) scale(0.78) translate(-512 -540)">{inner}</g></g>')
open(f"{tmp}/fg.svg", "w").write(head + art + "\n</svg>")
open(f"{tmp}/round.svg", "w").write(
    head + '<rect width="1024" height="1024" rx="512" fill="url(#bg)"/>' + art + "\n</svg>")
PY

# density  legacy-px  adaptive-px
while read -r d legacy adaptive; do
  dir="$RES/mipmap-$d"; mkdir -p "$dir"
  rsvg-convert -w "$legacy"   "$SRC"         -o "$dir/ic_launcher.png"
  rsvg-convert -w "$legacy"   "$TMP/round.svg" -o "$dir/ic_launcher_round.png"
  rsvg-convert -w "$adaptive" "$TMP/fg.svg"    -o "$dir/ic_launcher_foreground.png"
done <<'DENS'
mdpi 48 108
hdpi 72 162
xhdpi 96 216
xxhdpi 144 324
xxxhdpi 192 432
DENS

mkdir -p "$RES/mipmap-anydpi-v26" "$RES/values"
for n in ic_launcher ic_launcher_round; do
  cat > "$RES/mipmap-anydpi-v26/$n.xml" <<'XML'
<?xml version="1.0" encoding="utf-8"?>
<adaptive-icon xmlns:android="http://schemas.android.com/apk/res/android">
    <background android:drawable="@color/ic_launcher_background" />
    <foreground android:drawable="@mipmap/ic_launcher_foreground" />
</adaptive-icon>
XML
done
cat > "$RES/values/ic_launcher_background.xml" <<XML
<?xml version="1.0" encoding="utf-8"?>
<resources>
    <color name="ic_launcher_background">$BG_COLOR</color>
</resources>
XML
echo "Icons written to $RES"
