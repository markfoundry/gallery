#!/usr/bin/env bash
# Deploys the share service to YOUR OWN AWS account (never an employer's) and uploads the viewer. Read README.md first.
# Needs: AWS CLI v2, openssl, and GALLERY_AWS_PROFILE naming a profile of your own account.
set -euo pipefail
HERE=$(cd "$(dirname "${BASH_SOURCE:-$0}")" && pwd)
. "$HERE/common.sh"

# Content types are set by hand: the browser blocks a script served with the wrong one (nosniff), and `s3 sync` guesses.
TYPES='html:text/html; charset=utf-8
js:text/javascript; charset=utf-8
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
wasm:application/wasm'

NL='
'

# sync_tree SRC DEST CACHE_CONTROL [extra sync filters]: one pass per file type, each with its own content type.
sync_tree() {
  _src=$1; _dest=$2; _cache=$3; shift 3
  while IFS=: read -r _ext _ctype; do
    awsx s3 sync "$_src" "$_dest" --only-show-errors --delete --exclude '*' --include "*.$_ext" "$@" --content-type "$_ctype" --cache-control "$_cache"
  done <<EOT
$TYPES
EOT
}

need_profile

VIEWER_DIR=${GALLERY_VIEWER_DIR:-$HERE/../viewer}
[ -f "$VIEWER_DIR/index.html" ] || die "no viewer found: expected $VIEWER_DIR/index.html (set GALLERY_VIEWER_DIR to another folder)"
while IFS= read -r _file; do
  _name=${_file##*/}
  case $_name in *.*) ;; *) die "a viewer file without an extension: $_file" ;; esac
  _ext=${_name##*.}
  case "$NL$TYPES" in *"$NL$_ext:"*) ;; *) die "unknown file type .$_ext ($_file): add it to TYPES in deploy.sh" ;; esac
done <<EOT
$(find "$VIEWER_DIR" -type f ! -name '*.md' ! -name '.*')
EOT

confirm_account

say ""
say "Step 1 of 6: settings (none of these is secret)"
ask "B2 S3 endpoint host, for example s3.us-west-004.backblazeb2.com"
B2_ENDPOINT=$REPLY_VALUE
matches "$B2_ENDPOINT" '^[A-Za-z0-9.-]+$' || die "that is not a host name"
ask "B2 region" "$(printf '%s' "$B2_ENDPOINT" | sed -n 's/^s3\.\([a-z0-9-]*\)\.backblazeb2\.com$/\1/p')"
B2_REGION=$REPLY_VALUE
matches "$B2_REGION" '^[a-z0-9-]+$' || die "that is not a region"
ask "B2 bucket name"
B2_BUCKET=$REPLY_VALUE
matches "$B2_BUCKET" '^[a-z0-9][a-z0-9.-]{1,61}[a-z0-9]$' || die "that is not a bucket name"
ask "Folder prefix the phone uses in the bucket (empty, or ending in a slash)"
KEY_PREFIX=$REPLY_VALUE
matches "$KEY_PREFIX" '^([^/\\][^\\]{0,99}/)?$' || die "the prefix must be empty or end in a slash, with no backslash"
ask "Hosts the viewer may load photos from" "*.backblazeb2.com"
BUCKET_HOST=$REPLY_VALUE
matches "$BUCKET_HOST" '^(\*\.)?[A-Za-z0-9.-]+$' || die "that is not a host pattern"
ask "Email for a USD 5 a month budget warning (empty for none)"
ALARM_EMAIL=$REPLY_VALUE
matches "$ALARM_EMAIL" '^([^@ ]+@[^@ ]+)?$' || die "that is not an email address"

say ""
say "Step 2 of 6: the B2 key (a READ-ONLY key limited to this one bucket)"
say "In the Backblaze website: App Keys > Add a New Application Key. Allow access to the ONE bucket,"
say "type of access Read Only, and copy both values at once (the key is shown only once)."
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

# Only the number of the version goes into the template; CloudFront reads the value itself.
if ! param_exists origin-secret || [ "${GALLERY_ROTATE_ORIGIN:-}" = 1 ]; then
  put_param "$SSM_PREFIX/origin-secret" String "$(new_secret)"
fi
ORIGIN_VERSION=$(awsx ssm get-parameter --name "$SSM_PREFIX/origin-secret" --query Parameter.Version --output text)

say ""
say "Step 4 of 6: packaging and deploying the stack (CloudFront takes about 5 to 15 minutes)"
ARTIFACTS=$ARTIFACT_BUCKET_PREFIX-$ACCOUNT_ID-$REGION
if ! awsx s3api head-bucket --bucket "$ARTIFACTS" >/dev/null 2>&1; then
  awsx s3api create-bucket --bucket "$ARTIFACTS" --create-bucket-configuration "LocationConstraint=$REGION" >/dev/null
  awsx s3api put-public-access-block --bucket "$ARTIFACTS" --public-access-block-configuration BlockPublicAcls=true,IgnorePublicAcls=true,BlockPublicPolicy=true,RestrictPublicBuckets=true
  awsx s3api put-bucket-encryption --bucket "$ARTIFACTS" --server-side-encryption-configuration '{"Rules":[{"ApplyServerSideEncryptionByDefault":{"SSEAlgorithm":"AES256"}}]}'
fi
WORK=$(mktemp -d "${TMPDIR:-.}/gallery-share.XXXXXX")
trap 'rm -rf "$WORK"' EXIT
awsx cloudformation package --template-file "$HERE/template.yaml" --s3-bucket "$ARTIFACTS" --s3-prefix "$STACK" --use-json --output-template-file "$WORK/packaged.json" >/dev/null
awsx cloudformation deploy --template-file "$WORK/packaged.json" --stack-name "$STACK" --capabilities CAPABILITY_IAM --no-fail-on-empty-changeset \
  --parameter-overrides "BucketHost=$BUCKET_HOST" "B2Endpoint=$B2_ENDPOINT" "B2Region=$B2_REGION" "B2Bucket=$B2_BUCKET" "KeyPrefix=$KEY_PREFIX" "AlarmEmail=$ALARM_EMAIL" "OriginSecretVersion=$ORIGIN_VERSION"

say ""
say "Step 5 of 6: uploading the viewer files"
VIEWER_BUCKET=$(stack_resource ViewerBucket)
DISTRIBUTION=$(stack_resource Distribution)
sync_tree "$VIEWER_DIR" "s3://$VIEWER_BUCKET/" "no-cache" --exclude 'assets/*' --exclude '*.md' --exclude '.*'
if [ -d "$VIEWER_DIR/assets" ]; then
  sync_tree "$VIEWER_DIR/assets" "s3://$VIEWER_BUCKET/assets/" "public, max-age=31536000, immutable"
else
  awsx s3 rm "s3://$VIEWER_BUCKET/assets/" --recursive --only-show-errors
fi

say ""
say "Step 6 of 6: clearing the CloudFront cache"
awsx cloudfront create-invalidation --distribution-id "$DISTRIBUTION" --paths '/*' >/dev/null

URL=$(awsx cloudformation describe-stacks --stack-name "$STACK" --query "Stacks[0].Outputs[?OutputKey=='ViewerUrl'].OutputValue" --output text)
say ""
say "Done. Viewer URL: $URL"
say ""
say "Next:"
say "  1. Set the CORS rule on the B2 bucket so the viewer may read photos (command in README.md, with $URL as the origin)."
say "  2. In the app, enter the viewer URL and the owner token, then use Test connection."
