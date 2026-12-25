#!/usr/bin/env bash
# Creates the Play UPLOAD key. Run it yourself, in a terminal (in Claude Code: `! tools/play/make-upload-key.sh`).
#
#   tools/play/make-upload-key.sh [--check] [--store /path/to/file.jks] [--alias name]
#
# What it does:
#   1. asks you to TYPE the keystore password twice (nothing is echoed, nothing is stored anywhere but the two files below);
#   2. creates the keystore with keytool, OUTSIDE the repo (default ~/.android/markfoundry-upload.jks);
#   3. writes keystore.properties at the repo root (mode 0600, gitignored) so app/build.gradle.kts signs `bundleRelease` with it;
#   4. prints the SHA-256 fingerprint of the certificate (never a password).
# It refuses to overwrite an existing keystore or keystore.properties. --check does every test and prompts for nothing.
#
# After it: BACK UP the .jks file and the password (1Password: one item, the file attached). The upload key only proves to Play that an
# upload comes from you. With Play App Signing (on by default for new apps) Google keeps the real app signing key, so a lost upload
# key can be reset through Play support, but a lost app signing key cannot exist: it is not on your machine. Enrol in Play App Signing
# when you make the first upload, and never reuse this key for anything else.
set -euo pipefail
umask 077

root="$(cd "$(dirname "${BASH_SOURCE[0]}")/../.." && pwd)"
store="$HOME/.android/markfoundry-upload.jks"
alias_name="upload"
check_only=0

while [ $# -gt 0 ]; do
  case "$1" in
    --check) check_only=1 ;;
    --store) store="${2:?--store needs a path}"; shift ;;
    --alias) alias_name="${2:?--alias needs a name}"; shift ;;
    -h|--help) sed -n '2,19p' "${BASH_SOURCE[0]}"; exit 0 ;;
    *) echo "unknown option: $1" >&2; exit 2 ;;
  esac
  shift
done

die() { echo "make-upload-key: $*" >&2; exit 1; }

# keytool: JAVA_HOME, then Android Studio's bundled JDK, then PATH (macOS ships a stub that fails without a JDK, so each one is run once).
keytool_bin=""
for candidate in "${JAVA_HOME:-/nonexistent}/bin/keytool" "/Applications/Android Studio.app/Contents/jbr/Contents/Home/bin/keytool" "$(command -v keytool || true)"; do
  if [ -x "$candidate" ] && "$candidate" -help >/dev/null 2>&1; then keytool_bin="$candidate"; break; fi
done
[ -n "$keytool_bin" ] || die "keytool not found (set JAVA_HOME to a JDK)"

case "$store" in /*) ;; *) store="$PWD/$store" ;; esac
props="$root/keystore.properties"
[ ! -e "$store" ] || die "$store already exists; I will not overwrite a key. Pick another path with --store, or remove it yourself if you are sure."
[ ! -e "$props" ] || die "$props already exists; I will not overwrite it."
case "$store" in "$root"/*) die "the keystore must live OUTSIDE the repository ($root)" ;; esac
git -C "$root" check-ignore -q keystore.properties || die "keystore.properties is not gitignored; fix .gitignore first"

if [ "$check_only" -eq 1 ]; then
  echo "check ok: keytool=$keytool_bin"
  echo "check ok: would create $store (alias $alias_name) and $props, nothing else"
  exit 0
fi

mkdir -p "$(dirname "$store")"
[ -t 0 ] || die "run this in a terminal: it asks you to type the password"

read -rsp "Keystore password (8 or more characters, typed here, not shown): " pw; echo
read -rsp "Same password again: " pw2; echo
[ "$pw" = "$pw2" ] || die "the two passwords differ"
unset pw2
[ "${#pw}" -ge 8 ] || die "use at least 8 characters"
case "$pw" in " "*|*" ") die "the password may not start or end with a space" ;; esac
case "$pw" in *$'\n'*|*$'\r'*) die "the password may not contain a line break" ;; esac

created=0
cleanup() {
  unset pw KS_PASS 2>/dev/null || true
  # A keystore half made is useless and would block the next run: remove what this run created, only if it did not finish.
  if [ "$created" -eq 1 ] && [ ! -e "$props" ]; then rm -f "$store"; fi
}
trap cleanup EXIT

# The password goes to keytool through the environment of that one command, never through its argument list (ps shows arguments).
KS_PASS="$pw" "$keytool_bin" -genkeypair -v \
  -storetype PKCS12 -keystore "$store" -alias "$alias_name" \
  -keyalg RSA -keysize 4096 -validity 10000 \
  -dname "CN=Upload key, O=markfoundry" \
  -storepass:env KS_PASS >/dev/null
created=1
chmod 600 "$store"

# A PKCS12 keystore has one password for the store and the key. A .properties value treats a backslash as an escape: double it.
escaped="${pw//\\/\\\\}"
{
  printf 'storeFile=%s\n' "${store//\\/\\\\}"
  printf 'storePassword=%s\n' "$escaped"
  printf 'keyAlias=%s\n' "$alias_name"
  printf 'keyPassword=%s\n' "$escaped"
} > "$props"
chmod 600 "$props"

echo
echo "Keystore:            $store"
echo "Gradle reads it from: $props (mode 600, gitignored)"
echo -n "Certificate SHA-256:  "
KS_PASS="$pw" "$keytool_bin" -list -keystore "$store" -alias "$alias_name" -storepass:env KS_PASS 2>/dev/null \
  | sed -n 's/.*SHA-256): *//p;s/.*SHA256: *//p' | head -1
echo
echo "Now: back up $store and the password (one 1Password item, the file attached)."
echo "Play App Signing: choose it at the first upload; Google then holds the app signing key and this stays the upload key."
