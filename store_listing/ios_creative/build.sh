#!/bin/bash
# App Store creative art for SlicePilot iOS: product page header (3840x1646) and search results
# (3840x2560), in the app icon's style - cream/peach/teal gradient, gold sparkles, the mascot - with
# real iOS screens from store_listing/ios_screenshots in phone frames. Needs ImageMagick 6 and the
# urw-base35 fonts. Run from the repo root:  store_listing/ios_creative/build.sh
# Upload with ios/scripts/asc_creative_assets.py.
set -euo pipefail
OUT=store_listing/ios_creative
W=$(mktemp -d); trap 'rm -rf "$W"' EXIT
FONT=/usr/share/fonts/opentype/urw-base35/URWGothic-Demi.otf
UI_BOLD=/usr/share/fonts/opentype/urw-base35/NimbusSans-Bold.otf
UI_REG=/usr/share/fonts/opentype/urw-base35/NimbusSans-Regular.otf
SHOTS=store_listing/ios_screenshots/iphone-69

# Mascot + sparkles cut from the app icon: dark blob (holes filled) plus gold pixels.
ICON=ios/Assets.xcassets/AppIcon.appiconset/AppIcon.png
convert "$ICON" -colorspace gray -threshold 22% -negate \
  -fill red -draw "color 0,0 floodfill" -fill white +opaque red -fill black -opaque red "$W/blob.png"
convert "$ICON" -fx "(r>0.75 && g>0.55 && b<0.5) ? 1 : 0" -colorspace gray "$W/gold.png"
convert "$W/blob.png" "$W/gold.png" -compose lighten -composite -morphology close disk:2 -blur 0x1.2 "$W/mask.png"
convert "$ICON" "$W/mask.png" -alpha off -compose CopyOpacity -composite -trim +repage "$W/mascot.png"
MASCOT="$W/mascot.png"

# Marketing copies of two screens with a short model name instead of the long download file name.
convert "$SHOTS/02-print-setup-multicolour.png" \
  -fill "rgb(255,247,237)" -draw "rectangle 112,458 905,524" -draw "rectangle 112,528 880,612" \
  -font "$UI_BOLD" -pointsize 58 -fill "rgb(31,27,26)" -annotate +124+510 "Capybara.3mf" \
  -font "$UI_REG" -pointsize 38 -fill "rgb(122,106,96)" -annotate +124+566 "Centauri Carbon 2 · 0.4 mm nozzle" \
  "$W/setup.png"
convert "$SHOTS/03-gcode-preview.png" -fill "rgb(255,250,242)" -draw "rectangle 278,256 1102,314" \
  -font "$UI_BOLD" -pointsize 44 -fill "rgb(31,27,26)" -gravity north -annotate +0+262 "Capybara.gcode" "$W/gcode.png"

# phone <screenshot> <out>: rounded screen in a dark frame with a soft shadow, transparent around it.
phone() {
  local s=$1 o=$2 b=58 r=190
  local sw sh; read -r sw sh < <(identify -format "%w %h\n" "$s")
  local fw=$((sw + 2*b)) fh=$((sh + 2*b)) pad=300
  convert -size ${sw}x${sh} xc:black -fill white -draw "roundrectangle 0,0 $((sw-1)),$((sh-1)) $r,$r" "$W/smask.png"
  convert "$s" "$W/smask.png" -alpha off -compose CopyOpacity -composite "$W/screen.png"
  convert -size $((fw + 2*pad))x$((fh + 2*pad)) xc:none \
    \( -size $((fw + 2*pad))x$((fh + 2*pad)) xc:none -fill "rgba(70,40,20,0.30)" \
       -draw "roundrectangle $pad,$((pad + 60)) $((pad + fw - 1)),$((pad + 60 + fh - 1)) $((r+b)),$((r+b))" \
       -channel RGBA -blur 0x55 +channel \) -geometry +0+0 -compose over -composite \
    \( -size ${fw}x${fh} xc:none -fill "#1d1d1f" -stroke "#4a4a4e" -strokewidth 8 \
       -draw "roundrectangle 4,4 $((fw-5)),$((fh-5)) $((r+b)),$((r+b))" \) -geometry +${pad}+${pad} -compose over -composite \
    "$W/screen.png" -geometry +$((pad + b))+$((pad + b)) -compose over -composite "$o"
}

# canvas <w> <h> <out>: the icon's gradient - cream base, peach centre, teal and mint corners.
canvas() {
  local w=$1 h=$2 m=$(( $1 > $2 ? $1 : $2 ))
  convert -size ${w}x${h} xc:"#F5EEE7" \
    \( -size $((m*11/10))x$((m*11/10)) radial-gradient:"rgba(248,214,190,0.95)-rgba(245,238,231,0)" \) -gravity center -geometry +0+0 -compose over -composite \
    \( -size $((m*8/10))x$((m*8/10)) radial-gradient:"rgba(178,216,205,0.95)-rgba(245,238,231,0)" \) -gravity southeast -geometry -$((m*25/100))-$((m*25/100)) -compose over -composite \
    \( -size $((m*6/10))x$((m*6/10)) radial-gradient:"rgba(214,236,226,0.9)-rgba(245,238,231,0)" \) -gravity northwest -geometry -$((m*18/100))-$((m*18/100)) -compose over -composite \
    -gravity northwest "$3"
}

# sparkle <in> <out> <x> <y> <size> <alpha>: the icon's rounded gold plus.
sparkle() {
  local t=$(( $5 * 30 / 100 ))
  convert "$1" -stroke "rgba(232,184,74,$6)" -strokewidth $t -fill none \
    -draw "stroke-linecap round line $(( $3 - $5/2 )),$4 $(( $3 + $5/2 )),$4" -draw "stroke-linecap round line $3,$(( $4 - $5/2 )) $3,$(( $4 + $5/2 ))" "$2"
}

# put <base> <layer> <scale%> <rotate> <cx> <cy> <out>: place a layer centred on (cx,cy).
put() {
  convert "$2" -background none -resize "$3%" -rotate "$4" "$W/layer.png"
  local lw lh; read -r lw lh < <(identify -format "%w %h\n" "$W/layer.png")
  convert "$1" "$W/layer.png" -gravity northwest -geometry +$(( $5 - lw/2 ))+$(( $6 - lh/2 )) -compose over -composite "$7"
}

phone "$W/setup.png" "$W/p-setup.png"
phone "$W/gcode.png" "$W/p-gcode.png"

# ---- Header 3840x1646. Safe area 1646x661 @ (1097,493) holds the mascot; two phones flank it.
canvas 3840 1646 "$W/h.png"
for s in "560 300 70 0.5" "3300 1380 80 0.45" "3330 250 56 0.4"; do
  set -- $s; sparkle "$W/h.png" "$W/h.png" $1 $2 $3 $4; done
put "$W/h.png" "$W/p-setup.png" 50  -6  760 900 "$W/h.png"
put "$W/h.png" "$W/p-gcode.png" 50   6 3080 900 "$W/h.png"
put "$W/h.png" "$MASCOT"       100   0 1920 823 "$W/h.png"
convert "$W/h.png" -alpha off -depth 8 -define png:color-type=2 "$OUT/header-3840x1646.png"

# ---- Search results 3840x2560. Safe area 2168x1030 @ (836,765): mascot + phrase left, phones right.
canvas 3840 2560 "$W/s.png"
for s in "620 560 70 0.45" "3450 520 80 0.45" "560 2100 60 0.35"; do
  set -- $s; sparkle "$W/s.png" "$W/s.png" $1 $2 $3 $4; done
put "$W/s.png" "$W/p-setup.png" 52 -6 2600 1500 "$W/s.png"
put "$W/s.png" "$W/p-gcode.png" 52  6 3180 1440 "$W/s.png"
put "$W/s.png" "$MASCOT"        50  0 1060 1000 "$W/s.png"
convert "$W/s.png" -font "$FONT" -fill "#2B2420" -pointsize 140 -gravity northwest \
  -annotate +880+1230 "Slice & print" -fill "#D94F3D" -annotate +880+1420 "from your iPhone" \
  -alpha off -depth 8 -define png:color-type=2 "$OUT/search-3840x2560.png"

identify "$OUT/header-3840x1646.png" "$OUT/search-3840x2560.png"
