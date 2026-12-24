#!/bin/sh
# Copies the uBlock Origin Lite files that the app bundles, unchanged, from a clone of
# https://github.com/uBlockOrigin/uBOL-home
#   tools/update-ublock.sh /path/to/uBOL-home
set -eu
from="$1"
app="$(cd "$(dirname "$0")/.." && pwd)/app"
to="$app/src/main/assets/ublock"   # goes into the app as it is
lists="$app/blocker"               # is prepared for it by the build
rm -rf "$to" "$lists"
mkdir -p "$to" "$lists"
cp "$from/LICENSE" "$to/LICENSE.txt"
cp -r "$from/chromium/web_accessible_resources" "$to/web_accessible_resources"
cd "$from/chromium"
cp manifest.json "$to"
cp --parents \
  rulesets/main/ublock-filters.json rulesets/main/easylist.json rulesets/main/easyprivacy.json \
  rulesets/main/pgl.json rulesets/main/ublock-badware.json rulesets/main/adguard-mobile.json \
  rulesets/scripting/specific/ublock-filters.json rulesets/scripting/specific/easylist.json \
  rulesets/scripting/specific/adguard-mobile.json rulesets/scripting/specific/annoyances-overlays.json \
  rulesets/scripting/scriptlet/main/scriptlet-begin.js rulesets/scripting/scriptlet/main/ublock-filters.js \
  rulesets/scripting/scriptlet/main/scriptlet-end.js "$lists"
