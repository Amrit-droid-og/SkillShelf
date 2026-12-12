#!/bin/sh
# Publish a new version; installed apps pick it up on their own.
#   ./release.sh 3.1 "What changed"
set -eu
cd "$(dirname "$0")"
[ $# -ge 1 ] || { echo "usage: $0 <version> [notes]"; exit 1; }
[ -f "$HOME/.android/skillshelf-release.jks" ] || { echo "Missing signing key: updates would be rejected."; exit 1; }
code=$(($(sed -n 's/.*versionCode = \([0-9]*\).*/\1/p' app/build.gradle.kts) + 1))
sed -i "s/versionCode = [0-9]*/versionCode = $code/; s/versionName = \"[^\"]*\"/versionName = \"$1\"/" app/build.gradle.kts
JAVA_HOME=${JAVA_HOME:-$HOME/Android/jdk} ./gradlew testDebugUnitTest assembleRelease
cp app/build/outputs/apk/release/app-release.apk SkillShelf.apk
git add -A
git commit -m "Release $1" ${TRAILER:+-m "$TRAILER"}
git push
gh release create "v$1" SkillShelf.apk --title "SkillShelf $1" --notes "${2:-SkillShelf $1}"
rm SkillShelf.apk
