#!/usr/bin/env bash
# Builds the iPhone app from one named commit and installs it over the one on the iPhone, so a free Apple ID's 7-day signing starts again (docs/IOS_APP.md
# section 6). It installs over the top and never removes the app: the app's data and Keychain items stay.
# Needs: Xcode with the owner's Apple ID added (Settings > Accounts), Xcode's iOS platform component, the iPhone paired and reachable.
set -euo pipefail
umask 077

usage() {
  cat <<'EOF'
Usage: refresh.sh --dry-run|--run --ref <branch or commit> [--device <udid>]
  --dry-run              print every command, run none, touch no device
  --run                  build, then install over the app on the iPhone
  --ref <ref>            the branch or commit to build (required): never whatever the checkout holds
  --device <udid>        the iPhone's UDID (default: $GALLERY_DEVICE)
  --devices-json <file>  check the device against this saved `devicectl list devices --json-output` instead of asking devicectl
With no mode it prints this and does nothing. It refuses a checkout with changes.
EOF
}

# The value of an option, or a word and exit 2 when there is none.
value() {
  if [ $# -lt 2 ] || [ -z "$2" ] || [ "${2#--}" != "$2" ]; then
    echo "refresh.sh: $1 needs a value" >&2
    exit 2
  fi
  printf '%s' "$2"
}

mode=""
ref=""
device="${GALLERY_DEVICE:-}"
devices_json=""
while [ $# -gt 0 ]; do
  case "$1" in
    --dry-run) mode=dry ;;
    --run) mode=run ;;
    --ref) ref="$(value "$@")"; shift ;;
    --device) device="$(value "$@")"; shift ;;
    --devices-json) devices_json="$(value "$@")"; shift ;;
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
if [ -z "$ref" ]; then
  echo "refresh.sh: no --ref: name the branch or commit to build" >&2
  exit 2
fi
if [ -z "$device" ]; then
  echo "refresh.sh: no device: pass --device <udid> or set GALLERY_DEVICE" >&2
  exit 2
fi

here="$(cd "$(dirname "$0")" && pwd)"
repo="$(git -C "$here" rev-parse --show-toplevel)"
if [ -n "$(git -C "$repo" status --porcelain)" ]; then
  echo "refresh.sh: the checkout $repo has changes; commit or remove them first. Nothing was built." >&2
  exit 1
fi
if ! commit="$(git -C "$repo" rev-parse --verify --quiet "$ref^{commit}")"; then
  echo "refresh.sh: $ref is not a branch or commit of $repo" >&2
  exit 2
fi
echo "refresh.sh: building $commit $(git -C "$repo" log -1 --format=%s "$commit")"

derived="${GALLERY_DERIVED:-$HOME/Library/Developer/GalleryRefresh}"
src="$derived/src"
app="$derived/Build/Products/Release-iphoneos/Gallery.app"
json="$derived/devices.json"

# Prints a command, and runs it only in --run.
step() {
  printf '+'
  printf ' %q' "$@"
  printf '\n'
  if [ "$mode" = run ]; then
    "$@"
  fi
}

# True when the listing has a device with exactly this UDID that is reachable now. The field names (`result.devices`, `hardwareProperties.udid`,
# `connectionProperties.transportType`) are read from devicectl's JSON as documented by others: unconfirmed, devicectl was never run while writing this.
device_ready() {
  local i=0 udid transport
  while udid="$(plutil -extract "result.devices.$i.hardwareProperties.udid" raw -o - "$1" 2>/dev/null)"; do
    if [ "$udid" = "$device" ]; then
      transport="$(plutil -extract "result.devices.$i.connectionProperties.transportType" raw -o - "$1" 2>/dev/null || true)"
      [ -n "$transport" ] && return 0
      return 1
    fi
    i=$((i + 1))
  done
  return 1
}

# The iPhone must be listed and reachable (by cable, or on the same network with "Connect via network" on) before anything is built.
if [ -n "$devices_json" ]; then
  json="$devices_json"
else
  step mkdir -p "$derived"
  step xcrun devicectl list devices --json-output "$json"
fi
if [ -n "$devices_json" ] || [ "$mode" = run ]; then
  if ! device_ready "$json"; then
    echo "refresh.sh: the iPhone $device is not reachable now; nothing was built or installed" >&2
    exit 1
  fi
  echo "refresh.sh: the iPhone $device is reachable"
fi

# Exactly the named commit, in a folder of its own: nothing uncommitted and no other branch gets in.
step rm -rf "$src"
step mkdir -p "$src"
printf '+ git -C %q archive %q | tar -x -C %q\n' "$repo" "$commit" "$src"
if [ "$mode" = run ]; then
  git -C "$repo" archive "$commit" | tar -x -C "$src"
fi
# The Swift core is the package in sealed-bucket/: a folder of the commit's tree, or a submodule, whose files git archive leaves
# out. Then the commit the app pins is archived from the submodule's own checkout.
if [ "$(git -C "$repo" ls-tree "$commit" sealed-bucket | awk '{print $1}')" = 160000 ]; then
  pkg="$(git -C "$repo" rev-parse "$commit:sealed-bucket")"
  if [ ! -e "$repo/sealed-bucket/.git" ] || ! git -C "$repo/sealed-bucket" cat-file -e "$pkg^{commit}" 2> /dev/null; then
    echo "refresh.sh: the package's commit $pkg is not in $repo/sealed-bucket: run git submodule update --init. Nothing was built." >&2
    exit 1
  fi
  step mkdir -p "$src/sealed-bucket"
  printf '+ git -C %q archive %q | tar -x -C %q\n' "$repo/sealed-bucket" "$pkg" "$src/sealed-bucket"
  if [ "$mode" = run ]; then
    git -C "$repo/sealed-bucket" archive "$pkg" | tar -x -C "$src/sealed-bucket"
  fi
fi
if [ "$mode" = run ] && [ ! -f "$src/sealed-bucket/Package.swift" ]; then
  echo "refresh.sh: the package is missing from the build folder ($src/sealed-bucket/Package.swift). Nothing was built." >&2
  exit 1
fi
step xcodebuild -quiet -project "$src/ios/App/Gallery.xcodeproj" -scheme Gallery -configuration Release -destination "id=$device" \
  -derivedDataPath "$derived" -allowProvisioningUpdates build
step xcrun devicectl device install app --device "$device" "$app"
