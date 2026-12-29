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
B2_ENDPOINT=$(printf '%s' "$REPLY_VALUE" | tr 'A-Z' 'a-z') # browsers send the host in lower case, and it is signed
matches "$B2_ENDPOINT" '^[a-z0-9.-]+$' || die "that is not a host name"
ask "B2 region" "$(printf '%s' "$B2_ENDPOINT" | sed -n 's/^s3\.\([a-z0-9-]*\)\.backblazeb2\.com$/\1/p')"
B2_REGION=$REPLY_VALUE
matches "$B2_REGION" '^[a-z0-9-]+$' || die "that is not a region"
ask "B2 bucket name"
B2_BUCKET=$REPLY_VALUE
matches "$B2_BUCKET" '^[a-z0-9][a-z0-9.-]{1,61}[a-z0-9]$' || die "that is not a bucket name"
ask "Folder prefix the phone uses in the bucket (empty, or ending in a slash)"
KEY_PREFIX=$REPLY_VALUE
valid_prefix "$KEY_PREFIX" || die "the prefix must be empty, or parts that end in a slash: no leading slash, backslash, quote or control character, no empty, . or .. part, no part named o, t, x, k, s or repo.json, at most 100 characters"
ask "Hosts the viewer may load photos from" "*.backblazeb2.com"
BUCKET_HOST=$REPLY_VALUE
matches "$BUCKET_HOST" '^(\*\.)?[A-Za-z0-9.-]+$' || die "that is not a host pattern"
ask "Email for a USD 5 a month budget warning (empty for none)"
ALARM_EMAIL=$REPLY_VALUE
matches "$ALARM_EMAIL" '^([A-Za-z0-9._%+-]+@[A-Za-z0-9.-]+)?$' || die "that is not an email address"
ask "Reserved concurrency for the public function (empty for none; a new AWS account may refuse any)"
RESERVED=$REPLY_VALUE
matches "$RESERVED" '^([1-9][0-9]{0,3})?$' || die "that is not a number"

make_work_dir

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
ARTIFACTS=$ARTIFACT_BUCKET_PREFIX-$ACCOUNT_ID-$REGION
if ! awsx s3api head-bucket --bucket "$ARTIFACTS" >/dev/null 2>&1; then
  awsx s3api create-bucket --bucket "$ARTIFACTS" --create-bucket-configuration "LocationConstraint=$REGION" >/dev/null
  awsx s3api put-public-access-block --bucket "$ARTIFACTS" --public-access-block-configuration BlockPublicAcls=true,IgnorePublicAcls=true,BlockPublicPolicy=true,RestrictPublicBuckets=true
  awsx s3api put-bucket-encryption --bucket "$ARTIFACTS" --server-side-encryption-configuration '{"Rules":[{"ApplyServerSideEncryptionByDefault":{"SSEAlgorithm":"AES256"}}]}'
fi
awsx cloudformation package --template-file "$HERE/template.yaml" --s3-bucket "$ARTIFACTS" --s3-prefix "$STACK" --use-json --output-template-file "$WORK/packaged.json" >/dev/null

# The origin secret is made on the first deploy (or when rotating) and goes to CloudFormation in a 600 file, never a command line.
# On later deploys it is left out, and CloudFormation keeps the stack's own value. A stack that only has a failed first changeset
# (REVIEW_IN_PROGRESS) has no value to keep, so it counts as new.
STATUS=$(awsx cloudformation describe-stacks --stack-name "$STACK" --query 'Stacks[0].StackStatus' --output text 2>/dev/null || true)
case $STATUS in
  ROLLBACK_COMPLETE|ROLLBACK_FAILED|CREATE_FAILED|DELETE_FAILED|DELETE_IN_PROGRESS) die "stack $STACK is in state $STATUS and cannot be updated: run teardown.sh, then deploy again" ;;
esac
{
  printf '[{"ParameterKey":"BucketHost","ParameterValue":"%s"},{"ParameterKey":"B2Endpoint","ParameterValue":"%s"},' "$BUCKET_HOST" "$B2_ENDPOINT"
  printf '{"ParameterKey":"B2Region","ParameterValue":"%s"},{"ParameterKey":"B2Bucket","ParameterValue":"%s"},' "$B2_REGION" "$B2_BUCKET"
  printf '{"ParameterKey":"KeyPrefix","ParameterValue":"%s"},{"ParameterKey":"AlarmEmail","ParameterValue":"%s"},' "$KEY_PREFIX" "$ALARM_EMAIL"
  printf '{"ParameterKey":"ReservedConcurrency","ParameterValue":"%s"}' "$RESERVED"
  if [ -z "$STATUS" ] || [ "$STATUS" = REVIEW_IN_PROGRESS ] || [ "${GALLERY_ROTATE_ORIGIN:-}" = 1 ]; then
    printf ',{"ParameterKey":"OriginSecret","ParameterValue":"%s"}' "$(new_secret)"
  fi
  printf ']'
} > "$WORK/params.json"
awsx cloudformation deploy --template-file "$WORK/packaged.json" --stack-name "$STACK" --capabilities CAPABILITY_IAM --no-fail-on-empty-changeset \
  --parameter-overrides "file://$WORK/params.json"
rm -f "$WORK/params.json"

say ""
say "Step 5 of 6: uploading the viewer files"
VIEWER_BUCKET=$(stack_resource ViewerBucket)
DISTRIBUTION=$(stack_resource Distribution)
# The viewer pins itself to this bucket: a link for any other host, bucket or folder is refused.
printf '{"host":"%s","bucket":"%s","prefix":"%s"}\n' "$B2_ENDPOINT" "$B2_BUCKET" "$KEY_PREFIX" > "$WORK/viewer-config.json"
# Everything is no-cache (there is no build step, so no hashed names) except assets/.
sync_tree "$VIEWER_DIR" "s3://$VIEWER_BUCKET/" "no-cache" --exclude 'assets/*' --exclude 'viewer-config.json' --exclude '*.md' --exclude '.*'
if [ -d "$VIEWER_DIR/assets" ]; then
  sync_tree "$VIEWER_DIR/assets" "s3://$VIEWER_BUCKET/assets/" "public, max-age=31536000, immutable"
else
  awsx s3 rm "s3://$VIEWER_BUCKET/assets/" --recursive --only-show-errors
fi
awsx s3 cp "$WORK/viewer-config.json" "s3://$VIEWER_BUCKET/viewer-config.json" --only-show-errors --content-type "application/json; charset=utf-8" --cache-control "no-cache"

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
