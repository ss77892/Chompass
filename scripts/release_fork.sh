#!/usr/bin/env bash
# Build signed phone + watch APKs and publish them as a GitHub release, which is
# what Obtainium polls. For this fork only; upstream uses publish_release.sh.
#
# Before running: raise versionName/versionCode in android/app/build.gradle.kts
# (and versionCode in android/wear/build.gradle.kts if the watch app changed),
# then commit. The tag is always "v" + versionName so Obtainium can match it.
#
# Usage: ./scripts/release_fork.sh [--build-only] [--notes-file <file>]
set -euo pipefail

ROOT="$(cd "$(dirname "$0")/.." && pwd)"
REPO="${GITHUB_REPO:-ss77892/Chompass}"
REMOTE="${GITHUB_REMOTE:-github}"
SDK="${ANDROID_HOME:-$HOME/Android/Sdk}"
export ANDROID_HOME="$SDK"
# The on-device LLM unit tests load Java 21 classes, so JDK 17 fails them.
export JAVA_HOME="${RELEASE_JAVA_HOME:-$HOME/.asdf/installs/java/openjdk-21.0.2}"
[[ -x "$JAVA_HOME/bin/javac" ]] || { echo "Set RELEASE_JAVA_HOME to a JDK 21" >&2; exit 1; }
BUILD_ONLY=0
NOTES=(--generate-notes)
while [[ $# -gt 0 ]]; do
  case "$1" in
    --build-only) BUILD_ONLY=1; shift ;;
    --notes-file) NOTES=(--notes-file "$(realpath "${2:?--notes-file needs a path}")"); shift 2 ;;
    *) sed -n '2,10p' "$0"; exit 2 ;;
  esac
done

cd "$ROOT"
[[ -f android/keystore.properties ]] || { echo "android/keystore.properties is missing" >&2; exit 1; }
VERSION="$(sed -n 's/.*versionName = "\(.*\)".*/\1/p' android/app/build.gradle.kts | head -1)"
TAG="v$VERSION"
if [[ "$BUILD_ONLY" -eq 0 ]]; then
  [[ -z "$(git status --porcelain)" ]] || { echo "Commit your changes first" >&2; exit 1; }
  if [[ -n "$(git ls-remote "$REMOTE" "refs/tags/$TAG")" ]]; then
    echo "$TAG is already published; raise versionName and versionCode" >&2; exit 1
  fi
fi

(cd android && ./gradlew -Pwear=true :app:testDebugUnitTest :app:assembleRelease :wear:assembleRelease)

mkdir -p releases
PHONE="releases/Chompass-phone-$VERSION.apk"
WATCH="releases/Chompass-watch-$VERSION.apk"
cp android/app/build/outputs/apk/release/app-universal-release.apk "$PHONE"
cp android/wear/build/outputs/apk/release/wear-release.apk "$WATCH"

# The watch and phone only talk to each other when ID and signer match.
TOOLS="$(ls -d "$SDK"/build-tools/* | sort -V | tail -1)"
identity() {
  "$TOOLS/aapt2" dump packagename "$1"
  "$TOOLS/apksigner" verify --print-certs "$1" | grep 'certificate SHA-256'
}
PHONE_ID="$(identity "$PHONE")"
WATCH_ID="$(identity "$WATCH")"
echo "$PHONE_ID"
[[ "$PHONE_ID" == "$WATCH_ID" ]] || { echo "Phone and watch ID or signer differ: $WATCH_ID" >&2; exit 1; }
[[ "$BUILD_ONLY" -eq 0 ]] || exit 0

git tag -a "$TAG" -m "Chompass $VERSION"
git push "$REMOTE" HEAD "$TAG"
gh release create "$TAG" -R "$REPO" --verify-tag --latest --title "Chompass $VERSION" "${NOTES[@]}" "$PHONE" "$WATCH"
