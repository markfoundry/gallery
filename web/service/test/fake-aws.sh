#!/usr/bin/env bash
# A stand-in for the `aws` command, for testing deploy.sh and teardown.sh. It never talks to anything.
# It logs every call (one argument per line, then a line with --) and answers just enough. For a file:// argument it also
# copies the file's contents and the modes of the file and its folder into files/ (so a test can see what the CLI would have read).
# FAKE_AWS_DIR holds: calls.log, puts.log, params.log, files.log, state/ (one empty file per stored SSM parameter, and `stack`).
# FAKE_AWS_FAIL=deploy makes the CloudFormation deploy fail. FAKE_AWS_STATUS sets the stack status that describe-stacks reports.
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

case "$1 $2" in
  "sts get-caller-identity") case "$all" in *"--query Arn"*) echo "arn:aws:iam::111122223333:user/me" ;; *) echo 111122223333 ;; esac ;;
  "iam list-account-aliases") echo None ;;
  "ssm get-parameter") [ -f "$(param_file "$(arg_after --name "$@")")" ] || exit 254; echo name ;;
  "ssm put-parameter")
    json=$(read_file_arg --cli-input-json "$@")
    echo "$json" >> "$FAKE_AWS_DIR/puts.log"
    : > "$(param_file "$(printf '%s' "$json" | sed -n 's/.*"Name":"\([^"]*\)".*/\1/p')")" ;;
  "s3api head-bucket") exit 254 ;;
  "cloudformation package") echo '{}' > "$(arg_after --output-template-file "$@")" ;;
  "cloudformation deploy")
    [ "${FAKE_AWS_FAIL:-}" != deploy ] || exit 1
    read_file_arg --parameter-overrides "$@" >> "$FAKE_AWS_DIR/params.log"; echo >> "$FAKE_AWS_DIR/params.log"
    : > "$state/stack" ;;
  "cloudformation describe-stack-resource") echo "physical-$(arg_after --logical-resource-id "$@")" ;;
  "cloudformation describe-stacks")
    [ -f "$state/stack" ] || exit 254
    case "$all" in *StackStatus*) echo "${FAKE_AWS_STATUS:-CREATE_COMPLETE}" ;; *) echo "https://d111111abcdef8.example.net" ;; esac ;;
  "s3 cp") case "$3" in *viewer-config.json) cp "$3" "$FAKE_AWS_DIR/viewer-config.uploaded" ;; esac ;;
esac
exit 0
