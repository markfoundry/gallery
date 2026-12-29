#!/usr/bin/env bash
# A stand-in for the `aws` command, for testing deploy.sh and teardown.sh. It never talks to anything.
# It logs every call (one argument per line, then a line with --) and answers just enough. For a file:// argument it also
# notes the modes of the file and its folder (files.log) and the contents (puts.log, params.log).
# FAKE_AWS_DIR holds: calls.log, puts.log, params.log, files.log, state/ (one empty file per stored SSM parameter, `stack` when a
# stack exists, `buckets` with the bucket names that were made, tag_<bucket>, params.json of the last deploy).
# Switches (environment): FAKE_AWS_FAIL=deploy fails the CloudFormation deploy; FAKE_AWS_STATUS is the stack status;
# FAKE_AWS_TAG is the value of the stack's gallery-share-service tag (default true, `none` for no tag);
# FAKE_AWS_DESCRIBE_ERROR=1 makes describe-stacks fail with an error that is not "does not exist"; FAKE_AWS_NO_BUCKET=1 makes the
# viewer bucket resource unknown; FAKE_AWS_BUCKET_GONE=1 makes head-bucket fail for the viewer bucket; FAKE_REMOTE_KEYS is what
# the viewer bucket holds (tab separated); FAKE_ARTIFACT_KEYS the code objects of the stack (tab separated).
set -u
state=$FAKE_AWS_DIR/state
mkdir -p "$state"
{ printf '%s\n' "$@"; echo '--'; } >> "$FAKE_AWS_DIR/calls.log"

# Every call must name the profile and the region first, as awsx does.
if [ "${1:-}" != --profile ] || [ "${3:-}" != --region ]; then echo "BAD CALL" >> "$FAKE_AWS_DIR/calls.log"; exit 97; fi
shift 4
all=" $* "

mode() { stat -f %Lp "$1" 2>/dev/null || stat -c %a "$1"; }
param_file() { printf '%s' "$state/$(printf '%s' "$1" | tr '/' '_')"; }
arg_after() { # arg_after FLAG ARGS...: the argument that follows FLAG
  local want=$1 prev=
  shift
  for a in "$@"; do if [ "$prev" = "$want" ]; then printf '%s' "$a"; return; fi; prev=$a; done
}
# Reads a file:// argument like the CLI would, and notes who could have read it.
read_file_arg() { # read_file_arg FLAG ARGS...
  local path
  path=$(arg_after "$@" | sed 's|^file://||')
  echo "$(mode "$path") $(mode "$(dirname "$path")") $path" >> "$FAKE_AWS_DIR/files.log"
  cat "$path"
}
# Every s3api call that names a bucket (but create-bucket, which has no such option) must carry the account id as the owner.
if [ "$1" = s3api ] && [ "$2" != create-bucket ] && [ "$2" != list-buckets ]; then
  [ "$(arg_after --expected-bucket-owner "$@")" = 111122223333 ] || echo "NO OWNER: $1 $2" >> "$FAKE_AWS_DIR/calls.log"
fi
is_artifacts() { case "$(arg_after --bucket "$@")" in gallery-share-artifacts-*) return 0 ;; *) return 1 ;; esac; }

case "$1 $2" in
  "sts get-caller-identity") case "$all" in *"--query Arn"*) echo "arn:aws:iam::111122223333:user/me" ;; *) echo 111122223333 ;; esac ;;
  "iam list-account-aliases") echo None ;;
  "ssm get-parameter") [ -f "$(param_file "$(arg_after --name "$@")")" ] || exit 254; echo name ;;
  "ssm put-parameter")
    json=$(read_file_arg --cli-input-json "$@")
    echo "$json" >> "$FAKE_AWS_DIR/puts.log"
    : > "$(param_file "$(printf '%s' "$json" | sed -n 's/.*"Name":"\([^"]*\)".*/\1/p')")" ;;
  "s3api list-buckets") if [ -s "$state/buckets" ]; then paste -s -d '\t' "$state/buckets"; else echo; fi ;;
  "s3api create-bucket") arg_after --bucket "$@" >> "$state/buckets"; echo >> "$state/buckets" ;;
  "s3api put-bucket-tagging") printf '%s' "$(arg_after --tagging "$@")" | sed -n 's/.*Value=\([^}]*\)}.*/\1/p' > "$state/tag_$(arg_after --bucket "$@")" ;;
  "s3api get-bucket-tagging") [ -f "$state/tag_$(arg_after --bucket "$@")" ] || exit 254; cat "$state/tag_$(arg_after --bucket "$@")" ;;
  "s3api head-bucket")
    if is_artifacts "$@"; then command grep -qxF "$(arg_after --bucket "$@")" "$state/buckets" 2>/dev/null || exit 254
    elif [ -n "${FAKE_AWS_BUCKET_GONE:-}" ]; then exit 254; fi ;;
  "s3api list-objects-v2")
    if is_artifacts "$@"; then
      case "$all" in *"--max-items 1"*) if [ -n "${FAKE_ARTIFACT_OTHER:-}" ]; then echo other/key; else echo None; fi ;; *) echo "${FAKE_ARTIFACT_KEYS:-None}" ;; esac
    else echo "${FAKE_REMOTE_KEYS:-None}"; fi ;;
  "cloudformation package") echo '{}' > "$(arg_after --output-template-file "$@")" ;;
  "cloudformation deploy")
    [ "${FAKE_AWS_FAIL:-}" != deploy ] || exit 1
    read_file_arg --parameter-overrides "$@" | tee "$state/params.json" >> "$FAKE_AWS_DIR/params.log"; echo >> "$FAKE_AWS_DIR/params.log"
    : > "$state/stack" ;;
  "cloudformation describe-stack-resource")
    [ -z "${FAKE_AWS_NO_BUCKET:-}" ] || exit 254
    echo "physical-$(arg_after --logical-resource-id "$@")" ;;
  "cloudformation describe-stacks")
    [ -z "${FAKE_AWS_DESCRIBE_ERROR:-}" ] || { echo "An error occurred (Throttling) when calling the DescribeStacks operation: Rate exceeded" >&2; exit 254; }
    [ -f "$state/stack" ] || { echo "An error occurred (ValidationError) when calling the DescribeStacks operation: Stack with id gallery-share does not exist" >&2; exit 254; }
    case "$all" in
      *StackStatus*) echo "${FAKE_AWS_STATUS:-CREATE_COMPLETE}" ;;
      *"Tags[?"*) if [ "${FAKE_AWS_TAG:-true}" = none ]; then echo None; else echo "${FAKE_AWS_TAG:-true}"; fi ;;
      *"ParameterKey=="*)
        key=$(printf '%s' "$all" | sed -n "s/.*ParameterKey=='\([A-Za-z0-9]*\)'.*/\1/p")
        if command grep -q "\"ParameterKey\":\"$key\"" "$state/params.json" 2>/dev/null; then
          sed -n "s/.*\"ParameterKey\":\"$key\",\"ParameterValue\":\"\([^\"]*\)\".*/\1/p" "$state/params.json"; echo
        else echo None; fi ;;
      *) echo "https://d111111abcdef8.example.net" ;;
    esac ;;
  "s3 cp") case "$3" in *viewer-config.json) cp "$3" "$FAKE_AWS_DIR/viewer-config.uploaded" ;; esac ;;
esac
exit 0
