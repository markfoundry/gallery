#!/usr/bin/env bash
# A stand-in for the `aws` command, for testing deploy.sh and teardown.sh. It never talks to anything.
# It logs every call (one argument per line, then a line with --), keeps what put-parameter was given, and answers just enough.
# FAKE_AWS_DIR holds: calls.log, puts.log, state/ (one empty file per stored SSM parameter).
set -u
state=$FAKE_AWS_DIR/state
mkdir -p "$state"
{ printf '%s\n' "$@"; echo '--'; } >> "$FAKE_AWS_DIR/calls.log"

# Every call must name the profile and the region first, as awsx does.
if [ "${1:-}" != --profile ] || [ "${3:-}" != --region ]; then echo "BAD CALL" >> "$FAKE_AWS_DIR/calls.log"; exit 97; fi
shift 4
all=" $* "

param_file() { printf '%s' "$state/$(printf '%s' "$1" | tr '/' '_')"; }
arg_after() { # arg_after FLAG ARGS...: the argument that follows FLAG
  local want=$1 prev=
  shift
  for a in "$@"; do if [ "$prev" = "$want" ]; then printf '%s' "$a"; return; fi; prev=$a; done
}

case "$1 $2" in
  "sts get-caller-identity") case "$all" in *"--query Arn"*) echo "arn:aws:iam::111122223333:user/me" ;; *) echo 111122223333 ;; esac ;;
  "iam list-account-aliases") echo None ;;
  "ssm get-parameter")
    [ -f "$(param_file "$(arg_after --name "$@")")" ] || exit 254
    case "$all" in *"Parameter.Version"*) echo 1 ;; *) echo name ;; esac ;;
  "ssm put-parameter")
    json=$(cat "$(arg_after --cli-input-json "$@" | sed 's|^file://||')")
    echo "$json" >> "$FAKE_AWS_DIR/puts.log"
    : > "$(param_file "$(printf '%s' "$json" | sed -n 's/.*"Name":"\([^"]*\)".*/\1/p')")" ;;
  "s3api head-bucket") exit 254 ;;
  "cloudformation package") echo '{}' > "$(arg_after --output-template-file "$@")" ;;
  "cloudformation describe-stack-resource") echo "physical-$(arg_after --logical-resource-id "$@")" ;;
  "cloudformation describe-stacks") echo "https://d111111abcdef8.example.net" ;;
esac
exit 0
