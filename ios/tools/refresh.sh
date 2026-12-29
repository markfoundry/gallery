#!/usr/bin/env bash
# Builds the iPhone app and installs it over the one on the iPhone, so a free Apple ID's 7-day signing starts again (docs/IOS_APP.md section 6).
# It installs over the top and never removes the app: the app's data and Keychain items stay.
# Needs: Xcode with the owner's Apple ID added (Settings > Accounts), Xcode's iOS platform component, the iPhone paired and reachable.
set -euo pipefail

usage() {
  cat <<'EOF'
Usage: refresh.sh --dry-run|--run [--device <id>]
  --dry-run       print every command, run none
  --run           build, then install over the app on the iPhone
  --device <id>   the iPhone's identifier (default: $GALLERY_DEVICE)
With no mode it prints this and does nothing.
EOF
}

mode=""
device="${GALLERY_DEVICE:-}"
while [ $# -gt 0 ]; do
  case "$1" in
    --dry-run) mode=dry ;;
    --run) mode=run ;;
    --device)
      shift
      device="${1:-}"
      ;;
    -h | --help)
      usage
      exit 0
      ;;
    *)
      usage >&2
      exit 2
      ;;
  esac
  shift
done

if [ -z "$mode" ]; then
  usage
  exit 0
fi
if [ -z "$device" ]; then
  echo "refresh.sh: no device: pass --device <id> or set GALLERY_DEVICE" >&2
  exit 2
fi

here="$(cd "$(dirname "$0")" && pwd)"
project="$here/../App/Gallery.xcodeproj"
derived="${GALLERY_DERIVED:-$HOME/Library/Developer/GalleryRefresh}"
app="$derived/Build/Products/Debug-iphoneos/Gallery.app"

# Prints a command, and runs it only in --run.
step() {
  printf '+'
  printf ' %q' "$@"
  printf '\n'
  if [ "$mode" = run ]; then
    "$@"
  fi
}

# The iPhone must be listed (connected by cable, or on the same network with "Connect via network" on) before anything is built.
printf '+ xcrun devicectl list devices | grep -q %q\n' "$device"
if [ "$mode" = run ] && ! xcrun devicectl list devices | grep -q -- "$device"; then
  echo "refresh.sh: the iPhone is not reachable now; nothing was built or installed" >&2
  exit 1
fi

step xcodebuild -project "$project" -scheme Gallery -configuration Debug -destination "id=$device" \
  -derivedDataPath "$derived" -allowProvisioningUpdates build
step xcrun devicectl device install app --device "$device" "$app"
