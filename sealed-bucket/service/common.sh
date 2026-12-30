# Shared by deploy.sh and teardown.sh (and viewer_files by the gallery app's web/build.sh). Sourcing this file only defines things;
# it runs nothing.
# Written for bash 3.2 (the macOS one) and zsh: no associative arrays, no mapfile, no [[ =~ ]].

REGION=ap-south-1
STACK=${GALLERY_STACK_NAME:-gallery-share}
SSM_PREFIX=/$STACK

die() { printf 'Error: %s\n' "$*" >&2; exit 1; }
say() { printf '%s\n' "$*"; }

# Every AWS call goes through here, with the profile and the region spelled out. No call relies on a default.
awsx() { aws --profile "$GALLERY_AWS_PROFILE" --region "$REGION" "$@"; }

# Visible answer into REPLY_VALUE (a variable, because a $( ) subshell could not set it). A default may be offered.
ask() {
  if [ -n "${2:-}" ]; then printf '%s [%s]: ' "$1" "$2" >&2; else printf '%s: ' "$1" >&2; fi
  IFS= read -r REPLY_VALUE || die "no input"
  if [ -z "$REPLY_VALUE" ]; then REPLY_VALUE=${2:-}; fi
}

# Hidden answer (nothing is echoed) into REPLY_VALUE.
ask_secret() {
  printf '%s: ' "$1" >&2
  IFS= read -r -s REPLY_VALUE || die "no input"
  printf '\n' >&2
}

yes_no() {
  printf '%s [y/N]: ' "$1" >&2
  IFS= read -r _answer || die "no input"
  case $_answer in y|Y|yes|YES) return 0 ;; *) return 1 ;; esac
}

# matches VALUE EXTENDED-REGEX (the newline gives an empty value one empty line to match)
matches() { printf '%s\n' "$1" | grep -Eq "$2"; }

# valid_prefix VALUE: the viewer's folder rule (the same as config.mjs and the template's KeyPrefix pattern): empty, or parts that
# each end in one slash; at most 100 characters before the last slash, no control character, backslash or quote, no empty, . or ..
# part, no part named o, t, x, k, s or repo.json, nothing that trim() would take off the front.
valid_prefix() {
  _p=$1
  [ -n "$_p" ] || return 0
  [ "${#_p}" -le 101 ] || return 1
  case $_p in */) ;; *) return 1 ;; esac
  case $_p in *'
'*) return 1 ;; esac
  matches "$_p" '^[^[:space:]/]' || return 1
  matches "$_p" '[[:cntrl:]\\"]' && return 1
  while [ -n "$_p" ]; do
    _part=${_p%%/*}
    _p=${_p#*/}
    case $_part in ''|.|..|o|t|x|k|s|repo.json) return 1 ;; esac
  done
  return 0
}

sha256_hex() { openssl dgst -sha256 | awk '{print $NF}'; }

# 32 random bytes as 43 base64url characters (used for the owner token and the origin secret).
new_secret() { openssl rand -base64 32 | tr -d '\n' | tr '+/' '-_' | tr -d '='; }

# The files of the viewer folder $1 that ship, one per line, in upload order: the folders assets, lib and app (modules and styles)
# first, then the top-level files, the pages last, so that nobody gets a new page with old modules. Files that are hidden or in a
# hidden folder, tests or notes never ship, even inside these folders, and nothing not named here does (dev/, a README, anything new). A folder that is a
# link is followed (in the gallery app lib is a link to the package's js/lib); a link below one is never published.
# Step 5 of deploy.sh removes every key the list lacks, so a viewer that would not work stops here, before any AWS call: assets,
# lib and app must be folders with a file that ships in each and no link below them, index.html, library.html and sw.js must be
# there, and every file the pages name (href, src) or sw.js imports from ./lib/ must be on the list.
viewer_files() {
  for _dir in assets lib app; do
    if [ ! -d "$1/$_dir" ]; then
      [ ! -L "$1/$_dir" ] || die "$1/$_dir is a link that does not resolve ($(readlink "$1/$_dir")): in the gallery app run git submodule update --init; copy a viewer with cp -RL (cp -R keeps the link, which then points nowhere)"
      die "no $_dir folder in $1: the viewer needs assets, lib and app"
    fi
    _links=$(cd "$1" && find -H "$_dir" -mindepth 1 -type l | LC_ALL=C sort | tr '\n' ' ')
    [ -z "$_links" ] || die "links below $1/$_dir are never published (only a link to the folder itself is followed), put the files there instead: $_links"
  done
  for _page in index.html library.html sw.js; do
    [ -f "$1/$_page" ] || die "$1 has no $_page: the viewer needs index.html, library.html and sw.js"
  done
  _files=$(cd "$1" && for _dir in assets lib app; do
      find -H "$_dir" -type f ! -path '*/.*' ! -name '*.md' ! -name '*.test.*' | LC_ALL=C sort || exit 1
    done
    for _file in favicon.ico favicon.svg favicon.png apple-touch-icon.png sw.js library.html index.html; do
      if [ -f "$_file" ]; then printf '%s\n' "$_file"; fi
    done) || die "could not list the viewer files in $1"
  _nl='
'
  for _dir in assets lib app; do
    case "$_nl$_files" in *"$_nl$_dir/"*) ;; *) die "$_dir in $1 holds no file that ships (only notes or tests): the viewer would not work" ;; esac
  done
  # What the pages and the worker load, read in this shell (a loop fed by a pipe could not stop the script). An address with a
  # scheme (data:, https:) or only a fragment is not a file of the viewer; a query or a fragment is cut off, and ./ or / in front.
  _missing=
  while IFS= read -r _ref; do
    case ${_ref%%[/?#]*} in *:*) continue ;; esac
    _ref=${_ref%%[?#]*}
    while :; do case $_ref in ./*) _ref=${_ref#./} ;; /*) _ref=${_ref#/} ;; *) break ;; esac; done
    [ -n "$_ref" ] || continue
    case "$_nl$_files$_nl" in *"$_nl$_ref$_nl"*) continue ;; esac
    case " $_missing " in *" $_ref "*) ;; *) _missing="$_missing $_ref" ;; esac
  done <<EOF
$(cd "$1" && { grep -ohE "(href|src)=(\"[^\"]*\"|'[^']*')" index.html library.html | sed -e 's/^[a-z]*=.//' -e 's/.$//'; grep -oE "\./lib/[^'\"\`[:space:]]+" sw.js; })
EOF
  [ -z "$_missing" ] || die "the pages or sw.js name files that do not ship:$_missing (add them to assets, lib or app, or fix the name)"
  printf '%s\n' "$_files"
}

# A private work folder under this folder (it is gitignored): mode 700, files 600, removed when the script ends, however it ends.
# Secrets only ever touch it as a short-lived file for the AWS CLI to read, never a command line (the process table is logged on
# some machines). Needs HERE to be set by the caller.
make_work_dir() {
  umask 077
  WORK=$(mktemp -d "$HERE/.work.XXXXXX") || die "could not make a work folder"
  chmod 700 "$WORK"
  trap 'exit 129' HUP
  trap 'exit 130' INT
  trap 'exit 143' TERM
  trap 'rm -rf "$WORK"' EXIT
}

# put_param NAME TYPE VALUE. The value goes to a 600 file in the work folder (written with the shell's own printf, so it is
# not in any argument list), the CLI reads it with file://, and the file is removed at once.
put_param() {
  matches "$3" '^[A-Za-z0-9+/=_.-]+$' || die "a value has characters this script does not pass on"
  printf '{"Name":"%s","Type":"%s","Value":"%s"}' "$1" "$2" "$3" > "$WORK/param.json"
  awsx ssm put-parameter --overwrite --cli-input-json "file://$WORK/param.json" >/dev/null
  rm -f "$WORK/param.json"
}

param_exists() { awsx ssm get-parameter --name "$SSM_PREFIX/$1" --query Parameter.Name --output text >/dev/null 2>&1; }

# First gate, no AWS call yet: refuses unless the profile is named on purpose, and clears the environment of other credentials.
need_profile() {
  [ -n "${GALLERY_AWS_PROFILE:-}" ] || die "GALLERY_AWS_PROFILE is not set. Name the AWS profile of YOUR OWN account (never an employer's) and run again. The default profile is never used."
  [ "$GALLERY_AWS_PROFILE" != default ] || die "the profile 'default' is refused: it may be an employer account. Make a named profile for your own account."
  matches "$STACK" '^[A-Za-z][A-Za-z0-9-]{0,40}$' || die "GALLERY_STACK_NAME must be letters, digits and hyphens, starting with a letter"
  unset AWS_ACCESS_KEY_ID AWS_SECRET_ACCESS_KEY AWS_SESSION_TOKEN AWS_SECURITY_TOKEN AWS_PROFILE AWS_DEFAULT_PROFILE AWS_ENDPOINT_URL
  export AWS_PAGER=
  command -v aws >/dev/null || die "the AWS CLI (version 2) is not installed"
  command -v openssl >/dev/null || die "openssl is not installed"
  [ -t 0 ] || die "run this in a terminal: it asks questions"
}

# Second gate: shows which account the profile is, and goes on only if the person types the account id back.
confirm_account() {
  ACCOUNT_ID=$(awsx sts get-caller-identity --query Account --output text) || die "could not read the identity of profile $GALLERY_AWS_PROFILE"
  CALLER=$(awsx sts get-caller-identity --query Arn --output text)
  ALIAS=$(awsx iam list-account-aliases --query 'AccountAliases[0]' --output text 2>/dev/null || true)
  say "Profile : $GALLERY_AWS_PROFILE"
  say "Account : $ACCOUNT_ID (alias: ${ALIAS:-none})"
  say "Caller  : $CALLER"
  say "Region  : $REGION"
  say "If this is not your OWN account, stop now (Ctrl-C)."
  ask "Type the account id to go on"
  [ "$REPLY_VALUE" = "$ACCOUNT_ID" ] || die "that is not the account id"
}

stack_resource() { awsx cloudformation describe-stack-resource --stack-name "$STACK" --logical-resource-id "$1" --query StackResourceDetail.PhysicalResourceId --output text; }

# stack_status: StackStatus of this stack in STATUS, empty when there is no such stack. Any other error stops the script: a throttled
# or refused call must never be read as "no stack" (deploy would then make a new origin secret).
stack_status() {
  if _out=$(awsx cloudformation describe-stacks --stack-name "$STACK" --query 'Stacks[0].StackStatus' --output text 2>&1); then
    STATUS=$_out
  else
    case $_out in
      *"does not exist"*) STATUS= ;;
      *) die "could not read stack $STACK: $_out" ;;
    esac
  fi
}

# stack_param NAME: that parameter's current value in the stack, in PARAM_VALUE (empty if there is none).
stack_param() {
  PARAM_VALUE=$(awsx cloudformation describe-stacks --stack-name "$STACK" --query "Stacks[0].Parameters[?ParameterKey=='$1'].ParameterValue | [0]" --output text 2>/dev/null || true)
  if [ "$PARAM_VALUE" = None ]; then PARAM_VALUE=; fi
}

# The marker of a stack made by deploy.sh. teardown.sh deletes nothing without it.
STACK_TAG=gallery-share-service

# The Lambda code bucket. Its name ends in a random suffix that nobody can guess, so nobody can make it first in another account;
# it is found again by that name prefix among OUR buckets plus a tag, and every call that takes --expected-bucket-owner passes it.
ARTIFACT_BUCKET_PREFIX=gallery-share-artifacts

# find_artifacts_bucket: ARTIFACTS is this stack's bucket, or empty. Needs ACCOUNT_ID.
find_artifacts_bucket() {
  ARTIFACTS=
  _names=$(awsx s3api list-buckets --query "Buckets[?starts_with(Name, '$ARTIFACT_BUCKET_PREFIX-$ACCOUNT_ID-$REGION-')].Name" --output text) || die "could not list buckets"
  while IFS= read -r _name; do
    [ -n "$_name" ] && [ "$_name" != None ] || continue
    _tag=$(awsx s3api get-bucket-tagging --bucket "$_name" --expected-bucket-owner "$ACCOUNT_ID" --query "TagSet[?Key=='$STACK_TAG'].Value | [0]" --output text 2>/dev/null || true)
    if [ "$_tag" = "$STACK" ]; then ARTIFACTS=$_name; return 0; fi
  done <<EOT
$(printf '%s' "$_names" | tr '\t' '\n')
EOT
}

# make_artifacts_bucket: a new private bucket, tagged with this stack's name.
make_artifacts_bucket() {
  ARTIFACTS=$ARTIFACT_BUCKET_PREFIX-$ACCOUNT_ID-$REGION-$(openssl rand -hex 6)
  awsx s3api create-bucket --bucket "$ARTIFACTS" --create-bucket-configuration "LocationConstraint=$REGION" >/dev/null
  awsx s3api put-bucket-tagging --bucket "$ARTIFACTS" --expected-bucket-owner "$ACCOUNT_ID" --tagging "TagSet=[{Key=$STACK_TAG,Value=$STACK}]"
  awsx s3api put-public-access-block --bucket "$ARTIFACTS" --expected-bucket-owner "$ACCOUNT_ID" --public-access-block-configuration BlockPublicAcls=true,IgnorePublicAcls=true,BlockPublicPolicy=true,RestrictPublicBuckets=true
  awsx s3api put-bucket-encryption --bucket "$ARTIFACTS" --expected-bucket-owner "$ACCOUNT_ID" --server-side-encryption-configuration '{"Rules":[{"ApplyServerSideEncryptionByDefault":{"SSEAlgorithm":"AES256"}}]}'
}
