#!/usr/bin/env bash
# Deletes the share service from YOUR OWN AWS account: the stack, and (if you agree) its SSM parameters and artifacts bucket.
# Your photos in B2 are not touched. Links stop working. Also removes a stack whose first deploy failed and was rolled back.
set -euo pipefail
HERE=$(cd "$(dirname "${BASH_SOURCE:-$0}")" && pwd)
. "$HERE/common.sh"

need_profile
confirm_account

say ""
say "This deletes stack $STACK: the viewer, the share table (every share link stops working) and the API."
ask "Type the stack name to confirm"
[ "$REPLY_VALUE" = "$STACK" ] || die "not confirmed"

# Ours only: the stack must carry the tag that deploy.sh puts on it. A stack of the same name that was made any other way is left alone.
stack_status
[ -n "$STATUS" ] || die "there is no stack $STACK in this account and region"
_tag=$(awsx cloudformation describe-stacks --stack-name "$STACK" --query "Stacks[0].Tags[?Key=='$STACK_TAG'].Value | [0]" --output text)
[ "$_tag" = true ] || die "stack $STACK was not made by deploy.sh (it has no $STACK_TAG tag): not deleting it"

# Empty the viewer bucket so the stack can delete it. After a failed first deploy there may be no bucket at all, or one that was
# rolled back: then there is nothing to empty.
VIEWER_BUCKET=$(stack_resource ViewerBucket 2>/dev/null || true)
if [ -n "$VIEWER_BUCKET" ] && [ "$VIEWER_BUCKET" != None ] && awsx s3api head-bucket --bucket "$VIEWER_BUCKET" --expected-bucket-owner "$ACCOUNT_ID" >/dev/null 2>&1; then
  awsx s3 rm "s3://$VIEWER_BUCKET" --recursive --only-show-errors
fi
awsx cloudformation delete-stack --stack-name "$STACK"
say "Waiting for the stack to go (CloudFront can take 15 minutes or more)..."
awsx cloudformation wait stack-delete-complete --stack-name "$STACK"

if yes_no "Delete the stored B2 key and the owner token hash from SSM?"; then
  awsx ssm delete-parameters --names "$SSM_PREFIX/b2-key-id" "$SSM_PREFIX/b2-app-key" "$SSM_PREFIX/owner-token-sha256" >/dev/null
  say "SSM parameters deleted."
fi

# This stack's code only, and the bucket only when nothing else is left in it (it is this stack's own, but make sure).
find_artifacts_bucket
if [ -n "$ARTIFACTS" ] && yes_no "Delete this stack's Lambda code in the artifacts bucket $ARTIFACTS, and the bucket if it is then empty?"; then
  _keys=$(awsx s3api list-objects-v2 --bucket "$ARTIFACTS" --expected-bucket-owner "$ACCOUNT_ID" --prefix "$STACK/" --query 'Contents[].Key' --output text)
  while IFS= read -r _key; do
    [ -n "$_key" ] && [ "$_key" != None ] || continue
    awsx s3api delete-object --bucket "$ARTIFACTS" --expected-bucket-owner "$ACCOUNT_ID" --key "$_key" >/dev/null
  done <<EOT
$(printf '%s' "$_keys" | tr '\t' '\n')
EOT
  _left=$(awsx s3api list-objects-v2 --bucket "$ARTIFACTS" --expected-bucket-owner "$ACCOUNT_ID" --max-items 1 --query 'Contents[0].Key' --output text)
  if [ -z "$_left" ] || [ "$_left" = None ]; then
    awsx s3api delete-bucket --bucket "$ARTIFACTS" --expected-bucket-owner "$ACCOUNT_ID"
    say "Artifacts bucket deleted."
  else
    say "The artifacts bucket still holds other files, so it was kept."
  fi
fi
say "Done."
