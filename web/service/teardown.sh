#!/usr/bin/env bash
# Deletes the share service from YOUR OWN AWS account: the stack, and (if you agree) its SSM parameters and artifacts bucket.
# Your photos in B2 are not touched. Links stop working.
set -euo pipefail
HERE=$(cd "$(dirname "${BASH_SOURCE:-$0}")" && pwd)
. "$HERE/common.sh"

need_profile
confirm_account

say ""
say "This deletes stack $STACK: the viewer, the share table (every share link stops working) and the API."
ask "Type the stack name to confirm"
[ "$REPLY_VALUE" = "$STACK" ] || die "not confirmed"

VIEWER_BUCKET=$(stack_resource ViewerBucket) || die "the stack $STACK was not found"
awsx s3 rm "s3://$VIEWER_BUCKET" --recursive --only-show-errors
awsx cloudformation delete-stack --stack-name "$STACK"
say "Waiting for the stack to go (CloudFront can take 15 minutes or more)..."
awsx cloudformation wait stack-delete-complete --stack-name "$STACK"

if yes_no "Delete the stored B2 key, the owner token hash and the origin secret from SSM?"; then
  awsx ssm delete-parameters --names "$SSM_PREFIX/b2-key-id" "$SSM_PREFIX/b2-app-key" "$SSM_PREFIX/owner-token-sha256" "$SSM_PREFIX/origin-secret" >/dev/null
  say "SSM parameters deleted."
fi

ARTIFACTS=$ARTIFACT_BUCKET_PREFIX-$ACCOUNT_ID-$REGION
if yes_no "Delete the artifacts bucket $ARTIFACTS (it only holds the zipped Lambda code)?"; then
  awsx s3 rm "s3://$ARTIFACTS" --recursive --only-show-errors
  awsx s3api delete-bucket --bucket "$ARTIFACTS"
  say "Artifacts bucket deleted."
fi
say "Done."
