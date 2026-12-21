#!/bin/sh
# Generated inputs for the Xcode project; run by XcodeGen from the iosApp directory.
set -e
python3 scripts/generate_strings.py ../app/src/main/res Sources/Localizable.xcstrings
# The phonetics packs for romanization and furigana, which the iOS artifacts do not carry.
(cd .. && ./gradlew --console=plain -q :shared:presentation:syncPhoneticPacks)
# ponytail: upscales the 512px Play Store icon; render the vector foreground at 1024px if it looks soft.
# The Last.fm keys come from the environment (the GitHub secrets in CI) and reach the app through Info.plist.
# Without them the values are empty and the Last.fm page says so. Never print them.
printf 'LASTFM_API_KEY = %s\nLASTFM_SECRET = %s\n' "$LASTFM_API_KEY" "$LASTFM_SECRET" > Secrets.xcconfig
# The commit shown in About, beside the version.
printf 'METROLIST_COMMIT = %s\n' "$(git rev-parse --short=7 HEAD 2>/dev/null)" >> Secrets.xcconfig
sips -z 1024 1024 ../assets/ic_launcher-playstore.png --out Sources/Assets.xcassets/AppIcon.appiconset/AppIcon.png >/dev/null
# The launch screen's icon: 360 px at 3x, 120 pt, on the black of the icon's own background.
sips -z 360 360 ../assets/ic_launcher-playstore.png --out Sources/Assets.xcassets/LaunchIcon.imageset/LaunchIcon.png >/dev/null
