# scripts/local-env.sh -- sourced (bash) by basicly's build and device scripts. Loads the site-specific values
# (adb serial, step-node host, cluster scripts, toolchain/source/output dirs, ...) from basicly/local.env, the ONE
# local config file. local.env is git-ignored; copy local.env.example to start one. BASICLY_LOCAL_ENV=<file>
# reads another file instead (BASICLY_LOCAL_ENV=/dev/null: none at all).
#
# A variable already set in the environment wins over the file, so a one-off override still works:
#   BASICLY_ADB_SERIAL=<other serial> android/build.sh install
#
# Also defines:
#   basicly_need VAR "what it is"   fail fast (exit 2) when VAR is empty, naming VAR and where to set it
_basicly_root="$(cd "$(dirname "${BASH_SOURCE[0]}")/.." && pwd)"
BASICLY_LOCAL_ENV="${BASICLY_LOCAL_ENV:-$_basicly_root/local.env}"
# the older ADB_SERIAL name, set in the environment, counts as an environment BASICLY_ADB_SERIAL
[ -z "${BASICLY_ADB_SERIAL:-}" ] && [ -n "${ADB_SERIAL:-}" ] && export BASICLY_ADB_SERIAL="$ADB_SERIAL"
if [ -f "$BASICLY_LOCAL_ENV" ] || [ "$BASICLY_LOCAL_ENV" = /dev/null ]; then
  # every variable exported by the caller, re-applied after the file (environment > file)
  _basicly_saved="$(export -p | grep -v '^declare -[a-zA-Z]*r')"
  set -a
  # shellcheck disable=SC1090
  . "$BASICLY_LOCAL_ENV"
  set +a
  eval "$_basicly_saved"
  unset _basicly_saved
elif [ "$BASICLY_LOCAL_ENV" != "$_basicly_root/local.env" ]; then
  echo "$(basename "$0"): BASICLY_LOCAL_ENV=$BASICLY_LOCAL_ENV does not exist" >&2; exit 2
fi
unset _basicly_root

basicly_need() {
  local v="$1" what="$2"
  if [ -z "${!v:-}" ]; then
    echo "$(basename "$0"): $v is not set ($what)." >&2
    echo "  Set it in basicly/local.env (start from basicly/local.env.example) or in the environment." >&2
    exit 2
  fi
}

BASICLY_ADB_SERIAL="${BASICLY_ADB_SERIAL:-}"
# adb against the configured device: BASICLY_ADB_SERIAL (or the older ADB_SERIAL); empty = adb's only device
basicly_adb() { adb ${BASICLY_ADB_SERIAL:+-s "$BASICLY_ADB_SERIAL"} "$@"; }
