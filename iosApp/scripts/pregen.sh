#!/bin/sh
# Generated inputs for the Xcode project; run by XcodeGen from the iosApp directory.
set -e
python3 scripts/generate_strings.py ../app/src/main/res Sources/Localizable.xcstrings
# ponytail: upscales the 512px Play Store icon; render the vector foreground at 1024px if it looks soft.
sips -z 1024 1024 ../assets/ic_launcher-playstore.png --out Sources/Assets.xcassets/AppIcon.appiconset/AppIcon.png >/dev/null
