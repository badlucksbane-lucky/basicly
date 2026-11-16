#!/bin/bash
# scripts/check-public.sh -- is this tree publishable? Greps every file that would be committed (tracked
# files plus untracked files that .gitignore does not exclude; never local.env) for personal setup:
#
#   lan      any 192.168.x.x address
#   home     paths under the /home directory
#   email    any gmail address
# plus the personal values, which this file never contains (not even hashed); they come only from the
# git-ignored local.env (BASICLY_LOCAL_ENV=<file> to use another) or the environment:
#   serial   the values local.env sets for BASICLY_ADB_SERIAL, BASICLY_STEP_NODE, BASICLY_WORKERS and
#            BASICLY_TEST_LAN_IP (fixed strings)
#   hosts / email / name / checkout
#            the "<check>:<value>" entries of CHECK_PUBLIC_TOKENS, from local.env and/or the environment (see
#            local.env.example): hosts = a host alias (whole token, any case); email = an e-mail user name (any
#            case; a trailing run of digits is ignored); name = a name as a whole word (any case); checkout = a
#            private directory written as ~/<dir>, $HOME/<dir> or ${HOME}/<dir>.
# With no CHECK_PUBLIC_TOKENS entry (typically: no local.env) those checks are OFF; the script then warns on
# stderr, and with --strict (or CHECK_PUBLIC_REQUIRE_LOCAL=1) it exits 2 instead of passing.
#
# Every hit is printed as  <path>:<line>: [<check>] <text>  and the script exits 1; no hits: exit 0.
# Usage/config errors (a bad allow-list entry, personal checks off under --strict): exit 2.
#   bash scripts/check-public.sh [--strict]
#
# The generic patterns below are written with character classes so that this file does not match itself.
# Token checks: every line is split into tokens three ways ([A-Za-z0-9._-]+, [A-Za-z._-]+ and [A-Za-z0-9]+, each
# trimmed of leading/trailing . _ -), lower-cased and hashed; a token whose sha256 is that of a CHECK_PUBLIC_TOKENS
# value under check hosts/email/name is a hit. For check checkout the token is the path component after ~/, $HOME/ or ${HOME}/.
# Needs bash 4; hashing uses perl's core Digest::SHA when perl is present, else one sha256sum per token (slow).
#
# Allow-list: scripts/check-public.allow (CHECK_PUBLIC_ALLOW=<file> to use another). One entry per line:
#   <path glob> :: <ERE the hit's text must match> :: <reason>
# A hit is allowed only when its path matches the glob AND its text matches the ERE; the reason is
# mandatory. Blank lines and lines starting with # are ignored.
set -u
ROOT="$(cd "$(dirname "${BASH_SOURCE[0]}")/.." && pwd)"
ALLOW="${CHECK_PUBLIC_ALLOW:-$ROOT/scripts/check-public.allow}"

# <check name> <grep -E pattern> [i = case-insensitive]
CHECKS=(
  "lan|192[.]168[.][0-9]{1,3}[.][0-9]{1,3}|"
  "home|/hom[e]/|"
  "email|[A-Za-z0-9._%+-]*@gmai[l][.]com|i"
)
STRICT="${CHECK_PUBLIC_REQUIRE_LOCAL:-0}"
for a in "$@"; do
  case "$a" in --strict) STRICT=1 ;; *) echo "check-public: unknown argument '$a' (usage: check-public.sh [--strict])" >&2; exit 2 ;; esac
done
# Test-only overrides, empty by default (no personal value is built in):
#   CHECK_PUBLIC_SERIAL_SHA256=<sha256>  also hit any 14-character upper-case/digit token with that sha256
#   CHECK_PUBLIC_TOKEN_SHA256="<check>:<sha256> ..."  token hashes added to those of CHECK_PUBLIC_TOKENS
SERIAL_SHA256="${CHECK_PUBLIC_SERIAL_SHA256:-}"
read -r -a TOKEN_SHA256 <<< "${CHECK_PUBLIC_TOKEN_SHA256:-}"

# sha256 of each stdin line "<kind> <token>" -> "<kind> <sha256> <token>"
hash_tokens() {
  if command -v perl >/dev/null 2>&1 && perl -MDigest::SHA -e1 2>/dev/null; then
    perl -MDigest::SHA=sha256_hex -ne 'chomp; my ($k, $t) = split / /, $_, 2; print "$k ", sha256_hex($t), " $t\n"'
  else
    local k t; while read -r k t; do printf '%s %s %s\n' "$k" "$(printf '%s' "$t" | sha256sum | cut -d' ' -f1)" "$t"; done
  fi
}

cd "$ROOT" || exit 2

# ---- the files that would be committed ----------------------------------------------------------------
FILES=()
if git rev-parse --is-inside-work-tree >/dev/null 2>&1; then
  while IFS= read -r -d '' f; do FILES+=("$f"); done < <(git ls-files -z --cached --others --exclude-standard -- .)
else
  while IFS= read -r -d '' f; do FILES+=("${f#./}"); done < <(find . -path ./.git -prune -o -type f -print0)
fi
KEEP=()
for f in "${FILES[@]}"; do
  case "/$f" in */local.env) continue ;; esac   # the local config itself is never committed
  [ -f "$f" ] && KEEP+=("$f")                     # a tracked file deleted in the work tree is not published
done
FILES=("${KEEP[@]}")
[ "${#FILES[@]}" -gt 0 ] || { echo "check-public: no files found under $ROOT" >&2; exit 2; }

# ---- the allow-list -----------------------------------------------------------------------------------
A_GLOB=(); A_RE=(); A_WHY=()
if [ -f "$ALLOW" ]; then
  n=0
  while IFS= read -r line || [ -n "$line" ]; do
    n=$((n + 1))
    case "$line" in ''|'#'*) continue ;; esac
    g="${line%% :: *}"; rest="${line#* :: }"
    re="${rest%% :: *}"; why="${rest#* :: }"
    if [ "$g" = "$line" ] || [ "$re" = "$rest" ] || [ -z "$g" ] || [ -z "$re" ] || [ -z "${why// /}" ]; then
      echo "check-public: $ALLOW:$n: want '<path glob> :: <ERE> :: <reason>' (the reason is mandatory)" >&2; exit 2
    fi
    A_GLOB+=("$g"); A_RE+=("$re"); A_WHY+=("$why")
  done < "$ALLOW"
fi

# ---- the values configured in local.env (fixed strings), and CHECK_PUBLIC_TOKENS (hashed) -----------------------
LOCAL_VALUES=()
LOCAL_ENV="${BASICLY_LOCAL_ENV:-$ROOT/local.env}"
TOKENS="${CHECK_PUBLIC_TOKENS:-}"
if [ -f "$LOCAL_ENV" ]; then
  while IFS= read -r v; do [ "${#v}" -ge 4 ] && LOCAL_VALUES+=("$v"); done < <(
    env -i HOME="$HOME" PATH="$PATH" bash -c 'set -a; . "$1" >/dev/null 2>&1; set +a
      for v in ${BASICLY_ADB_SERIAL:-} ${BASICLY_STEP_NODE:-} ${BASICLY_WORKERS:-} ${BASICLY_TEST_LAN_IP:-}; do echo "$v"; done' _ "$LOCAL_ENV" | sort -u)
  TOKENS="$TOKENS $(env -i HOME="$HOME" PATH="$PATH" bash -c 'set -a; . "$1" >/dev/null 2>&1; echo "${CHECK_PUBLIC_TOKENS:-}"' _ "$LOCAL_ENV")"
fi
while read -r k h _; do TOKEN_SHA256+=("$k:$h"); done < <(
  for e in $TOKENS; do c="${e%%:*}"; v="${e#*:}"
    [ "$c" != "$e" ] && [ -n "$v" ] && printf '%s %s\n' "$c" "$v" | tr '[:upper:]' '[:lower:]'; done | hash_tokens)
DISABLED=""   # why the personal-value checks are off, if they are
if [ "${#TOKEN_SHA256[@]}" -eq 0 ]; then
  if [ -f "$LOCAL_ENV" ]; then DISABLED="no CHECK_PUBLIC_TOKENS in $LOCAL_ENV or the environment"
  else DISABLED="no local.env ($LOCAL_ENV) and no CHECK_PUBLIC_TOKENS in the environment"; fi
fi
warn_disabled() {
  [ -n "$DISABLED" ] || return 0
  echo "check-public: WARNING: personal-value checks disabled: $DISABLED -- host aliases, e-mail user, name and checkout dir are NOT checked; create local.env (see local.env.example) or set CHECK_PUBLIC_TOKENS" >&2
}
if [ -n "$DISABLED" ] && [ "$STRICT" = 1 ]; then warn_disabled; echo "check-public: --strict: refusing to pass without the personal-value checks" >&2; exit 2; fi
declare -A TOKEN_CHECK=()   # "<kind>:<sha256>" -> check; kind p = a path component after ~/ or $HOME/, g = any token
for e in "${TOKEN_SHA256[@]+"${TOKEN_SHA256[@]}"}"; do
  c="${e%%:*}"; h="${e#*:}"
  case "$c" in hosts|email|name) TOKEN_CHECK["g:$h"]="$c" ;; checkout) TOKEN_CHECK["p:$h"]="$c" ;;
    *) echo "check-public: unknown token check '$c' (want hosts, email, name or checkout)" >&2; exit 2 ;; esac
done

# ---- scan ----------------------------------------------------------------------------------------------
HITS=(); allowed=0
report() { # <check> <path:line:text>
  local check="$1" hit="$2" path text i
  path="${hit%%:*}"; text="${hit#*:}"; text="${text#*:}"
  for i in "${!A_GLOB[@]}"; do
    # shellcheck disable=SC2053
    if [[ "$path" == ${A_GLOB[$i]} ]] && [[ "$text" =~ ${A_RE[$i]} ]]; then allowed=$((allowed + 1)); return; fi
  done
  HITS+=("${hit%%:*}:$(printf '%s' "${hit#*:}" | cut -d: -f1): [$check] $(printf '%s' "$text" | cut -c1-200)")
}
for c in "${CHECKS[@]}"; do
  name="${c%%|*}"; rest="${c#*|}"; pat="${rest%|*}"; flags="${rest##*|}"
  opt=(-naHE); [ "$flags" = i ] && opt=(-naHiE)
  while IFS= read -r hit; do report "$name" "$hit"; done < <(grep "${opt[@]}" -e "$pat" -- "${FILES[@]}" 2>/dev/null)
done
for v in "${LOCAL_VALUES[@]+"${LOCAL_VALUES[@]}"}"; do
  while IFS= read -r hit; do report "serial" "$hit"; done < <(grep -naHF -e "$v" -- "${FILES[@]}" 2>/dev/null)
done
# test-only: a serial by hash (CHECK_PUBLIC_SERIAL_SHA256): every 14-character upper-case/digit token with a letter and a digit
[ -n "$SERIAL_SHA256" ] && while IFS= read -r tok; do
  [[ "$tok" =~ [0-9] && "$tok" =~ [A-Z] ]] || continue
  [ "$(printf '%s' "$tok" | sha256sum | cut -d' ' -f1)" = "$SERIAL_SHA256" ] || continue
  while IFS= read -r hit; do report "serial" "$hit"; done < <(grep -naHwF -e "$tok" -- "${FILES[@]}" 2>/dev/null)
done < <(grep -ohaE '\b[0-9A-Z]{14}\b' -- "${FILES[@]}" 2>/dev/null | sort -u)

# the token checks by hash (see the header)
if [ "${#TOKEN_CHECK[@]}" -gt 0 ]; then
  declare -A SEEN=()
  while read -r kind h tok; do
    c="${TOKEN_CHECK["$kind:$h"]:-}"; [ -n "$c" ] || continue
    [ -z "${SEEN["$c:$tok"]:-}" ] || continue; SEEN["$c:$tok"]=1
    case "$c" in
      email) opt=(-naHiF -e "$tok") ;;
      checkout) opt=(-naHiE -e "(~|[$]HOME|[$][{]HOME[}])/${tok//./[.]}([^A-Za-z0-9._-]|\$)") ;;
      *)     opt=(-naHiwF -e "$tok") ;;
    esac
    while IFS= read -r hit; do report "$c" "$hit"; done < <(grep "${opt[@]}" -- "${FILES[@]}" 2>/dev/null)
  done < <( {
    { grep -ohaE '[A-Za-z0-9._-]+' -- "${FILES[@]}"; grep -ohaE '[A-Za-z._-]+' -- "${FILES[@]}"
      grep -ohaE '[A-Za-z0-9]+' -- "${FILES[@]}"; } 2>/dev/null \
      | sed -E 's/^[._-]+//; s/[._-]+$//; /^$/d; s/^/g /'
    grep -ohaE '(~|[$]HOME|[$][{]HOME[}])/[A-Za-z0-9._-]+' -- "${FILES[@]}" 2>/dev/null | sed -E 's|^[^/]*/|p |; s/[._-]+$//'
  } | tr '[:upper:]' '[:lower:]' | sort -u | hash_tokens)
fi

# one line per hit, in file/line order (a line matching several checks is listed once, as [check1,check2])
if [ "${#HITS[@]}" -gt 0 ]; then
  out="$(printf '%s\n' "${HITS[@]}" | sort -t: -k1,1 -k2,2n -s | awk '
    { i = index($0, ": ["); key = substr($0, 1, i - 1); rest = substr($0, i + 3); j = index(rest, "] ")
      c = substr(rest, 1, j - 1); text = substr(rest, j + 2)
      if (key != last) { if (NR > 1) print last ": [" cs "] " t; last = key; cs = c; t = text; seen[key, c] = 1; next }
      if (!((key, c) in seen)) { cs = cs "," c; seen[key, c] = 1 } }
    END { if (NR) print last ": [" cs "] " t }')"
  printf '%s\n' "$out"
  warn_disabled
  echo "check-public: $(printf '%s\n' "$out" | wc -l) hit(s) in ${#FILES[@]} files ($allowed allowed by $(basename "$ALLOW")): NOT publishable" >&2
  exit 1
fi
warn_disabled
echo "check-public: no hits in ${#FILES[@]} files ($allowed allowed by $(basename "$ALLOW"))"
exit 0
