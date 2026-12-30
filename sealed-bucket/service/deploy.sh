#!/usr/bin/env bash
# Deploys the share service to YOUR OWN AWS account (never an employer's) and uploads the viewer. Read README.md first.
# Needs: AWS CLI v2, openssl, and GALLERY_AWS_PROFILE naming a profile of your own account.
set -euo pipefail
HERE=$(cd "$(dirname "${BASH_SOURCE:-$0}")" && pwd)
. "$HERE/common.sh"

# The content type of each kind of file the viewer may ship. It is set by hand: the browser blocks a script served with the wrong
# one (nosniff), and the CLI guesses. A file of any other type inside the folders below stops the deploy.
TYPES='js:text/javascript; charset=utf-8
mjs:text/javascript; charset=utf-8
css:text/css; charset=utf-8
json:application/json; charset=utf-8
webmanifest:application/manifest+json
svg:image/svg+xml
png:image/png
jpg:image/jpeg
jpeg:image/jpeg
webp:image/webp
ico:image/x-icon
woff2:font/woff2
txt:text/plain; charset=utf-8
wasm:application/wasm
html:text/html; charset=utf-8'
NL='
'

content_type() {
  _ext=${1##*.}
  _line=$(printf '%s\n' "$TYPES" | sed -n "s/^$_ext://p")
  [ -n "$_line" ] || die "unknown file type .$_ext ($1): add it to TYPES in deploy.sh"
  printf '%s' "$_line"
}

need_profile

# The viewer to upload: GALLERY_VIEWER_DIR, or else the host app's web/viewer beside the package (the gallery app holds the package
# as sealed-bucket/). The package on its own has no viewer, so there the variable is required.
if [ -n "${GALLERY_VIEWER_DIR:-}" ]; then
  VIEWER_DIR=$GALLERY_VIEWER_DIR
else
  _host=$(cd "$HERE/../.." && pwd)/web/viewer
  [ -d "$_host" ] || die "GALLERY_VIEWER_DIR is not set and there is no host app's viewer at $_host: set GALLERY_VIEWER_DIR to the viewer folder to upload"
  VIEWER_DIR=$(cd "$_host" && pwd)
  # The host's viewer must take its lib from this package: one that resolves into another checkout would ship that one's modules.
  _own=$(cd "$HERE/../js/lib" 2>/dev/null && pwd -P) || _own=none
  if _theirs=$(cd "$VIEWER_DIR/lib" 2>/dev/null && pwd -P) && [ "$_theirs" != "$_own" ]; then
    die "the host app's viewer $VIEWER_DIR takes lib from $_theirs, not from this package's js/lib ($_own): run the deploy.sh of the package it uses, or set GALLERY_VIEWER_DIR"
  fi
fi
[ -f "$VIEWER_DIR/index.html" ] || die "no viewer found: expected $VIEWER_DIR/index.html (set GALLERY_VIEWER_DIR to another folder)"
say "Viewer: $VIEWER_DIR (lib: $(cd "$VIEWER_DIR/lib" 2>/dev/null && pwd -P || printf 'a link that does not resolve'))"

# Exactly what the viewer ships (viewer_files in common.sh), and viewer-config.json (written below). The list is checked before any
# AWS call: whatever the bucket holds that is not on it is removed in step 5.
_files=$(viewer_files "$VIEWER_DIR")
make_work_dir
printf '%s\n' "$_files" > "$WORK/files.txt"
while IFS= read -r _file; do
  case ${_file##*/} in *.*) ;; *) die "a viewer file without an extension: $_file" ;; esac
  content_type "$_file" >/dev/null
done < "$WORK/files.txt"
_left=$(cd "$VIEWER_DIR" && find -L . -type f | sed 's|^\./||' | LC_ALL=C sort | while IFS= read -r _f; do
  [ "$_f" = viewer-config.json ] || grep -qxF -- "$_f" "$WORK/files.txt" || printf '%s\n' "$_f"
done)
if [ -n "$_left" ]; then say "Not uploaded (not part of what the viewer ships):"; printf '%s\n' "$_left" | sed 's/^/  /'; fi

confirm_account

stack_status
# A stack that failed on its first deploy and was rolled back cannot be updated: it has to go.
case $STATUS in
  ROLLBACK_COMPLETE|ROLLBACK_FAILED|CREATE_FAILED|DELETE_FAILED|DELETE_IN_PROGRESS) die "stack $STACK is in state $STATUS and cannot be updated: run teardown.sh, then deploy again" ;;
esac
# Later deploys offer what the stack has now, so a typing slip does not silently re-pin the service. A stack that only has a failed
# first changeset (REVIEW_IN_PROGRESS) has nothing yet.
CURRENT=0
if [ -n "$STATUS" ] && [ "$STATUS" != REVIEW_IN_PROGRESS ]; then CURRENT=1; fi
current() { PARAM_VALUE=; if [ "$CURRENT" = 1 ]; then stack_param "$1"; fi; }

say ""
say "Step 1 of 6: settings (none of these is secret)"
current B2Endpoint
ask "B2 S3 endpoint host, for example s3.us-west-004.backblazeb2.com" "$PARAM_VALUE"
B2_ENDPOINT=$(printf '%s' "$REPLY_VALUE" | tr 'A-Z' 'a-z') # browsers send the host in lower case, and it is signed
matches "$B2_ENDPOINT" '^[a-z0-9.-]+$' || die "that is not a host name"
current B2Region
ask "B2 region" "${PARAM_VALUE:-$(printf '%s' "$B2_ENDPOINT" | sed -n 's/^s3\.\([a-z0-9-]*\)\.backblazeb2\.com$/\1/p')}"
B2_REGION=$REPLY_VALUE
matches "$B2_REGION" '^[a-z0-9-]+$' || die "that is not a region"
current B2Bucket
ask "B2 bucket name" "$PARAM_VALUE"
B2_BUCKET=$REPLY_VALUE
matches "$B2_BUCKET" '^[a-z0-9][a-z0-9.-]{1,61}[a-z0-9]$' || die "that is not a bucket name"
current KeyPrefix
ask "Folder prefix the phone uses in the bucket (empty, or ending in a slash)" "$PARAM_VALUE"
KEY_PREFIX=$REPLY_VALUE
valid_prefix "$KEY_PREFIX" || die "the prefix must be empty, or parts that end in a slash: no leading slash, backslash, quote or control character, no empty, . or .. part, no part named o, t, x, k, s or repo.json, at most 100 characters"
current BucketHost
ask "Hosts the viewer may load photos from" "${PARAM_VALUE:-*.backblazeb2.com}"
BUCKET_HOST=$REPLY_VALUE
matches "$BUCKET_HOST" '^(\*\.)?[A-Za-z0-9.-]+$' || die "that is not a host pattern"
current AlarmEmail
ask "Email for a USD 5 a month budget warning of the whole account (empty for none)" "$PARAM_VALUE"
ALARM_EMAIL=$REPLY_VALUE
matches "$ALARM_EMAIL" '^([A-Za-z0-9._%+-]+@[A-Za-z0-9.-]+)?$' || die "that is not an email address"
current ReservedConcurrency
ask "Reserved concurrency for the PUBLIC function (empty for none; a new AWS account may refuse any)" "$PARAM_VALUE"
RESERVED=$REPLY_VALUE
matches "$RESERVED" '^([1-9][0-9]{0,3})?$' || die "that is not a number"
current OwnerReservedConcurrency
ask "Reserved concurrency for the OWNER function, which keeps Cancel working in a flood (empty for none)" "$PARAM_VALUE"
OWNER_RESERVED=$REPLY_VALUE
matches "$OWNER_RESERVED" '^([1-9][0-9]{0,3})?$' || die "that is not a number"

say ""
say "Step 2 of 6: the B2 key (a READ-ONLY key limited to this one bucket AND this folder)"
say "In the Backblaze website: App Keys > Add a New Application Key. Allow access to the ONE bucket, type of access"
say "Read Only, and set the file name prefix to the folder prefix above. Copy both values at once (shown only once)."
if param_exists b2-app-key && ! yes_no "A B2 key is already stored. Replace it?"; then
  say "Keeping the stored B2 key."
else
  ask_secret "B2 key id (typing is hidden)"
  _key_id=$REPLY_VALUE
  ask_secret "B2 application key (typing is hidden)"
  put_param "$SSM_PREFIX/b2-key-id" SecureString "$_key_id"
  put_param "$SSM_PREFIX/b2-app-key" SecureString "$REPLY_VALUE"
  _key_id=
  REPLY_VALUE=
  say "Stored as encrypted SSM parameters."
fi

say ""
say "Step 3 of 6: the owner token"
if param_exists owner-token-sha256 && ! yes_no "An owner token already exists. Make a new one (the app must be updated)?"; then
  say "Keeping the stored owner token. It cannot be shown again."
else
  _token=$(new_secret)
  put_param "$SSM_PREFIX/owner-token-sha256" SecureString "$(printf '%s' "$_token" | sha256_hex)"
  say ""
  say "OWNER TOKEN (shown once; type it into the app next to the viewer URL):"
  say ""
  say "    $_token"
  say ""
  _token=
  ask "Press Enter once you have copied it"
fi

say ""
say "Step 4 of 6: packaging and deploying the stack (CloudFront takes about 5 to 15 minutes)"
find_artifacts_bucket
if [ -z "$ARTIFACTS" ]; then
  make_artifacts_bucket
else
  awsx s3api head-bucket --bucket "$ARTIFACTS" --expected-bucket-owner "$ACCOUNT_ID" || die "the artifacts bucket is not in this account: stopping"
fi
# `package` has no --expected-bucket-owner option; the bucket was just checked, and its name cannot be guessed by anyone else.
awsx cloudformation package --template-file "$HERE/template.yaml" --s3-bucket "$ARTIFACTS" --s3-prefix "$STACK" --use-json --output-template-file "$WORK/packaged.json" >/dev/null

# The origin secret is made on the first deploy (or when rotating) and goes to CloudFormation in a 600 file, never a command line.
# On later deploys it is left out, and CloudFormation keeps the stack's own value. A stack with only a failed first changeset has
# no value to keep, so it counts as new.
{
  printf '[{"ParameterKey":"BucketHost","ParameterValue":"%s"},{"ParameterKey":"B2Endpoint","ParameterValue":"%s"},' "$BUCKET_HOST" "$B2_ENDPOINT"
  printf '{"ParameterKey":"B2Region","ParameterValue":"%s"},{"ParameterKey":"B2Bucket","ParameterValue":"%s"},' "$B2_REGION" "$B2_BUCKET"
  printf '{"ParameterKey":"KeyPrefix","ParameterValue":"%s"},{"ParameterKey":"AlarmEmail","ParameterValue":"%s"},' "$KEY_PREFIX" "$ALARM_EMAIL"
  printf '{"ParameterKey":"ReservedConcurrency","ParameterValue":"%s"},{"ParameterKey":"OwnerReservedConcurrency","ParameterValue":"%s"}' "$RESERVED" "$OWNER_RESERVED"
  if [ "$CURRENT" = 0 ] || [ "${GALLERY_ROTATE_ORIGIN:-}" = 1 ]; then
    printf ',{"ParameterKey":"OriginSecret","ParameterValue":"%s"}' "$(new_secret)"
  fi
  printf ']'
} > "$WORK/params.json"
awsx cloudformation deploy --template-file "$WORK/packaged.json" --stack-name "$STACK" --capabilities CAPABILITY_IAM --no-fail-on-empty-changeset \
  --tags "$STACK_TAG=true" --parameter-overrides "file://$WORK/params.json"
rm -f "$WORK/params.json"

say ""
say "Step 5 of 6: uploading the viewer files"
VIEWER_BUCKET=$(stack_resource ViewerBucket)
DISTRIBUTION=$(stack_resource Distribution)
# The viewer pins itself to this bucket: a link for any other host, bucket or folder is refused.
printf '{"host":"%s","bucket":"%s","prefix":"%s"}\n' "$B2_ENDPOINT" "$B2_BUCKET" "$KEY_PREFIX" > "$WORK/viewer-config.json"
# Every file is no-cache: there is no build step and so no hashed names, and a changed file must reach the next visit. (Browsers
# revalidate with the ETag, which costs a short answer for files this small.) The config goes first, the pages last.
awsx s3 cp "$WORK/viewer-config.json" "s3://$VIEWER_BUCKET/viewer-config.json" --only-show-errors --content-type "application/json; charset=utf-8" --cache-control "no-cache"
while IFS= read -r _file; do
  awsx s3 cp "$VIEWER_DIR/$_file" "s3://$VIEWER_BUCKET/$_file" --only-show-errors --content-type "$(content_type "$_file")" --cache-control "no-cache"
done < "$WORK/files.txt"
# Whatever else is in the bucket (an old file, something an earlier deploy put there) is removed: the bucket holds the list and no more.
_remote=$(awsx s3api list-objects-v2 --bucket "$VIEWER_BUCKET" --expected-bucket-owner "$ACCOUNT_ID" --query 'Contents[].Key' --output text)
while IFS= read -r _key; do
  [ -n "$_key" ] && [ "$_key" != None ] || continue
  [ "$_key" != viewer-config.json ] || continue
  grep -qxF -- "$_key" "$WORK/files.txt" || awsx s3 rm "s3://$VIEWER_BUCKET/$_key" --only-show-errors
done <<EOT
$(printf '%s' "$_remote" | tr '\t' '\n')
EOT

say ""
say "Step 6 of 6: clearing the CloudFront cache"
awsx cloudfront create-invalidation --distribution-id "$DISTRIBUTION" --paths '/*' >/dev/null

URL=$(awsx cloudformation describe-stacks --stack-name "$STACK" --query "Stacks[0].Outputs[?OutputKey=='ViewerUrl'].OutputValue" --output text)
say ""
say "Done. Viewer URL: $URL"
say ""
say "Next:"
say "  1. Set the CORS rule on the B2 bucket so the viewer may read photos (the XML is in README.md, with $URL as the origin)."
say "  2. In the app, enter the viewer URL and the owner token, then use Test connection."
