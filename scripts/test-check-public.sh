#!/bin/bash
# scripts/test-check-public.sh -- tests scripts/check-public.sh and the local.env plumbing (scripts/local-env.sh,
# android/build.sh, android/push-model.sh, tests/eval/run.sh). Runs on the Pi: bash, git, grep, sha256sum only,
# nothing is compiled, no network, no device (fake adb / fake cluster scripts on a temp PATH).
#   bash scripts/test-check-public.sh
# The personal-value checks (hosts, email user, name, checkout dir) are driven with FAKE values plus the test-only
# CHECK_PUBLIC_TOKEN_SHA256 override, and through local.env / the environment's CHECK_PUBLIC_TOKENS; that the REAL
# values are caught is checked by copying the git-ignored local.env into the scratch tree (skipped where there is
# none). check-public.sh itself carries no personal value, not even hashed (guarded below). The generic patterns'
# fixtures (LAN address, /home path, gmail address) are built by concatenation so this file does not match itself.
set -u
ROOT="$(cd "$(dirname "${BASH_SOURCE[0]}")/.." && pwd)"
TMP="$(mktemp -d)"; trap 'rm -rf "$TMP"' EXIT
pass=0; fail=0
ok() { pass=$((pass + 1)); echo "ok   $1"; }
bad() { fail=$((fail + 1)); echo "FAIL $1"; [ -n "${2:-}" ] && printf '     %s\n' "$2" | head -20; }
# expect <name> <want rc> <got rc> [<output> <ERE the output must match>]
expect() {
  if [ "$3" != "$2" ]; then bad "$1 (exit $3, want $2)" "${4:-}"; return; fi
  if [ $# -ge 5 ] && ! printf '%s' "$4" | grep -Eq -- "$5"; then bad "$1 (output lacks /$5/)" "$4"; return; fi
  ok "$1"
}
# a run with no BASICLY_*/site variables from the caller's environment
clean() { env -u BASICLY_ADB_SERIAL -u ADB_SERIAL -u BASICLY_STEP_NODE -u STEP_NODE -u BASICLY_CLUSTER_TOOLS \
  -u BASICLY_WORKERS -u WORKERS -u MODEL_HOST -u BASICLY_TEST_LAN_IP -u BASICLY_LOCAL_ENV \
  -u CHECK_PUBLIC_TOKENS -u CHECK_PUBLIC_TOKEN_SHA256 -u CHECK_PUBLIC_SERIAL_SHA256 -u CHECK_PUBLIC_REQUIRE_LOCAL "$@"; }

sha() { printf '%s' "$1" | sha256sum | cut -d' ' -f1; }
IP="192"".168.7.7"; HOMEP="/ho""me/someone/x"; GM="someone@gm""ail.com"
HOSTA="fake-host-a"; HOSTB="fake-worker-b2"; MAILU="fake.user"; NAME="Zed"; DIR="SecretDir"
FAKESERIAL="ZX12AB34CD56EF"; FAKESHA="$(sha "$FAKESERIAL")"
FAKETOK="hosts:$(sha "$HOSTA") hosts:$(sha "$HOSTB") email:$(sha "$MAILU") name:$(sha zed) checkout:$(sha secretdir)"

# ---- a scratch tree: a git repo holding a copy of the check ------------------------------------------------
mk() { # mk <dir>: fresh repo with scripts/check-public.sh, a clean README, .gitignore (log/, local.env)
  rm -rf "$1"; mkdir -p "$1/scripts" "$1/log"
  cp "$ROOT/scripts/check-public.sh" "$1/scripts/"
  printf 'clean text, Zedekiah, %sb, %s3, fake.users, SecretDir, ~/secretdirs, 192.0.2.1, $HOME/toolchains\n' "$HOSTA" "$HOSTB" > "$1/README.md"
  printf 'log/\nlocal.env\n' > "$1/.gitignore"
  git -C "$1" init -q && git -C "$1" add -A && git -C "$1" -c user.name=t -c user.email=t@t commit -qm init
}
run() { clean CHECK_PUBLIC_SERIAL_SHA256="$FAKESHA" CHECK_PUBLIC_TOKEN_SHA256="$FAKETOK" bash "$1/scripts/check-public.sh" 2>&1; }
T="$TMP/t"

mk "$T"; out="$(run "$T")"; expect "clean tree passes (no false hit on near-miss tokens, a bare dir name, TEST-NET, \$HOME)" 0 $? "$out" '^check-public: no hits'

for c in "lan|$IP" "home|$HOMEP" "email|$GM" "serial|adb -s $FAKESERIAL" \
         "hosts|ssh $HOSTA true" "hosts|$HOSTA." "hosts|$(printf '%s' "$HOSTB" | tr a-z A-Z)" "hosts|($HOSTB:5555)" \
         "email|$MAILU" "email|Fake.User0042@example.org" "name|$NAME" "name|said $NAME." "name|$(printf '%s' "$NAME" | tr a-z A-Z)" \
         "checkout|~/$DIR/x" "checkout|\$HOME/$DIR" "checkout|\${HOME}/secretdir/y"; do
  k="${c%%|*}"; v="${c#*|}"
  mk "$T"; printf 'line one\nsee %s here\n' "$v" >> "$T/README.md"
  out="$(run "$T")"; expect "hit [$k]: '$v' -> printed with path:line and exit 1" 1 $? "$out" "^README.md:3: \\[$k\\]"
done
mk "$T"; out="$(clean CHECK_PUBLIC_TOKEN_SHA256="bogus:$(sha x)" bash "$T/scripts/check-public.sh" 2>&1)"
expect "an unknown token check name is an error (exit 2)" 2 $? "$out" 'unknown token check'
# local.env's CHECK_PUBLIC_TOKENS adds hashed entries
mk "$T"; printf 'CHECK_PUBLIC_TOKENS="hosts:Other-Box name:quill checkout:vault"\n' > "$T/local.env"
printf 'ssh other-box\nasked Quill\ncd ~/Vault/x\nvault quills\n' >> "$T/README.md"
out="$(run "$T")"; expect "local.env CHECK_PUBLIC_TOKENS: a host entry is a hit" 1 $? "$out" '^README.md:2: \[(hosts|serial)\]'
printf '%s' "$out" | grep -q '^README.md:3: \[name\]' && ok "local.env CHECK_PUBLIC_TOKENS: a name entry is a hit" || bad "CHECK_PUBLIC_TOKENS name" "$out"
printf '%s' "$out" | grep -q '^README.md:4: \[checkout\]' && ok "local.env CHECK_PUBLIC_TOKENS: a checkout entry is a hit" || bad "CHECK_PUBLIC_TOKENS checkout" "$out"
printf '%s' "$out" | grep -q '^README.md:5:' && bad "CHECK_PUBLIC_TOKENS: near-miss line hit" "$out" || ok "local.env CHECK_PUBLIC_TOKENS: bare dir name / longer word not hits"

# CHECK_PUBLIC_TOKENS from the environment works like local.env's
mk "$T"; printf 'ssh other-box\n' >> "$T/README.md"
out="$(clean CHECK_PUBLIC_TOKENS="hosts:Other-Box" bash "$T/scripts/check-public.sh" 2>&1)"
expect "environment CHECK_PUBLIC_TOKENS: a host entry is a hit (no local.env)" 1 $? "$out" '^README.md:2: \[hosts\]'

# no personal values built in: with nothing configured the personal checks are off, and the script says so
mk "$T"; printf 'ssh %s true\nasked %s.\n' "$HOSTA" "$NAME" >> "$T/README.md"
out="$(clean bash "$T/scripts/check-public.sh" 2>&1)"; rc=$?
expect "no local.env, no CHECK_PUBLIC_TOKENS: passes (rc 0) but warns" 0 $rc "$out" 'WARNING: personal-value checks disabled: no local[.]env'
printf '%s' "$out" | grep -q 'CHECK_PUBLIC_TOKENS' && ok "the warning names CHECK_PUBLIC_TOKENS" || bad "warning lacks CHECK_PUBLIC_TOKENS" "$out"
out="$(clean bash "$T/scripts/check-public.sh" 2>&1 >/dev/null)"
printf '%s' "$out" | grep -q 'WARNING: personal-value checks disabled' && ok "the warning goes to stderr" || bad "warning not on stderr" "$out"
out="$(clean bash "$T/scripts/check-public.sh" --strict 2>&1)"
expect "no local.env, --strict: exit 2 with the warning" 2 $? "$out" 'personal-value checks disabled'
out="$(clean CHECK_PUBLIC_REQUIRE_LOCAL=1 bash "$T/scripts/check-public.sh" 2>&1)"
expect "no local.env, CHECK_PUBLIC_REQUIRE_LOCAL=1: exit 2" 2 $? "$out" 'refusing to pass'
mk "$T"; printf 'BASICLY_STEP_NODE=my-step-host\n' > "$T/local.env"
out="$(clean bash "$T/scripts/check-public.sh" 2>&1)"
expect "local.env without CHECK_PUBLIC_TOKENS: warns, naming CHECK_PUBLIC_TOKENS" 0 $? "$out" 'disabled: no CHECK_PUBLIC_TOKENS in'
out="$(clean bash "$T/scripts/check-public.sh" --strict 2>&1)"
expect "local.env without CHECK_PUBLIC_TOKENS, --strict: exit 2" 2 $? "$out" 'refusing to pass'
mk "$T"; printf 'CHECK_PUBLIC_TOKENS="hosts:other-box"\n' > "$T/local.env"
out="$(clean bash "$T/scripts/check-public.sh" --strict 2>&1)"; rc=$?
expect "local.env with CHECK_PUBLIC_TOKENS, --strict: passes" 0 $rc "$out" '^check-public: no hits'
printf '%s' "$out" | grep -q 'WARNING' && bad "local.env present: still warned" "$out" || ok "local.env present: no warning"
out="$(clean CHECK_PUBLIC_TOKENS="hosts:other-box" bash "$T/scripts/check-public.sh" --strict 2>&1)"
expect "no local.env, CHECK_PUBLIC_TOKENS in the environment, --strict: passes, no warning" 0 $? "$out" '^check-public: no hits'
out="$(clean bash "$T/scripts/check-public.sh" --bogus 2>&1)"
expect "an unknown argument is an error (exit 2)" 2 $? "$out" 'unknown argument'

# regression guard: no sha256 literal (a personal value's hash) may come back into check-public.sh
lits="$(grep -nE '[0-9A-Fa-f]{64}' "$ROOT/scripts/check-public.sh")"
[ -z "$lits" ] && ok "check-public.sh contains no 64-hex (sha256) literal" || bad "check-public.sh has sha256 literals" "$lits"
grep -qE 'CHECK_PUBLIC_(SERIAL|TOKEN)_SHA256:-[^}]' "$ROOT/scripts/check-public.sh" \
  && bad "a CHECK_PUBLIC_*_SHA256 override has a non-empty default" "$(grep -nE 'CHECK_PUBLIC_(SERIAL|TOKEN)_SHA256:-' "$ROOT/scripts/check-public.sh")" \
  || ok "the CHECK_PUBLIC_*_SHA256 overrides default to empty"

# the REAL values: each is caught when the real local.env is in the tree (only checkable where it exists)
if [ -f "$ROOT/local.env" ]; then
  REAL="$(env -i HOME="$HOME" PATH="$PATH" bash -c 'set -a; . "$1" >/dev/null 2>&1; echo "${BASICLY_ADB_SERIAL:-}"' _ "$ROOT/local.env")"
  if [ -n "$REAL" ]; then
    mk "$T"; cp "$ROOT/local.env" "$T/local.env"; printf 'adb -s %s shell\n' "$REAL" >> "$T/README.md"
    out="$(clean bash "$T/scripts/check-public.sh" 2>&1)"; expect "the real BASICLY_ADB_SERIAL is a hit (real local.env in the tree)" 1 $? "$out" '^README.md:2: \[serial\]'
  else echo "skip the real-serial check: no BASICLY_ADB_SERIAL in local.env"; fi
  REALTOK="$(env -i HOME="$HOME" PATH="$PATH" bash -c 'set -a; . "$1" >/dev/null 2>&1; echo "${CHECK_PUBLIC_TOKENS:-}"' _ "$ROOT/local.env")"
  for e in $REALTOK; do
    k="${e%%:*}"; v="${e#*:}"
    case "$k" in checkout) line="cd ~/$v/x" ;; name) line="asked $v." ;; *) line="use $v here" ;; esac
    mk "$T"; cp "$ROOT/local.env" "$T/local.env"; printf '%s\n' "$line" >> "$T/README.md"
    out="$(clean bash "$T/scripts/check-public.sh" 2>&1)"
    expect "a real local.env $k value is a hit (real local.env in the tree)" 1 $? "$out" "^README.md:2: \\[([a-z]+,)*$k(,[a-z]+)*\\]"
  done
  [ -n "$REALTOK" ] || echo "skip the real token checks: no CHECK_PUBLIC_TOKENS in local.env"
  mk "$T"; cp "$ROOT/local.env" "$T/local.env"
  out="$(clean bash "$T/scripts/check-public.sh" --strict 2>&1)"; rc=$?
  if [ -n "$REALTOK" ]; then
    expect "the real local.env in a clean tree: passes --strict" 0 $rc "$out" '^check-public: no hits'
    printf '%s' "$out" | grep -q 'WARNING' && bad "real local.env: warned" "$out" || ok "real local.env: no warning"
  fi
else echo "skip the real-value checks: no local.env"; fi

mk "$T"; printf 'Z9Y8X7W6V5U4T3 is serial-shaped but not the serial\n' >> "$T/README.md"
out="$(run "$T")"; expect "a serial-shaped token with another hash is not a hit" 0 $? "$out"

# untracked files: included unless ignored; local.env never
mk "$T"; printf '%s\n' "$IP" > "$T/new-untracked.txt"
out="$(run "$T")"; expect "untracked, not ignored file is scanned" 1 $? "$out" '^new-untracked.txt:1: \[lan\]'
mk "$T"; printf '%s\n' "$IP" > "$T/log/x.txt"
out="$(run "$T")"; expect "git-ignored file (log/) is not scanned" 0 $? "$out"
mk "$T"; printf 'BASICLY_STEP_NODE=%s\nBASICLY_TEST_LAN_IP=%s\n' "other-host-z" "$IP" > "$T/local.env"
out="$(run "$T")"; expect "local.env itself is never reported" 0 $? "$out"
mk "$T"; rm "$T/.gitignore"; git -C "$T" add -A; git -C "$T" -c user.name=t -c user.email=t@t commit -qm x
printf 'BASICLY_TEST_LAN_IP=%s\n' "$IP" > "$T/local.env"; mkdir -p "$T/android"; cp "$T/local.env" "$T/android/local.env"
out="$(run "$T")"; expect "local.env (and android/local.env) excluded even when not git-ignored" 0 $? "$out"

# values from local.env are checked as fixed strings
mk "$T"; printf 'BASICLY_STEP_NODE=my-step-host\nBASICLY_WORKERS="my-step-host other-worker-9"\nBASICLY_ADB_SERIAL=QQ55:5555\n' > "$T/local.env"
printf 'ssh other-worker-9 true\nadb -s QQ55:5555\n' >> "$T/README.md"
out="$(run "$T")"; expect "local.env's host/serial values are hits elsewhere" 1 $? "$out" 'README.md:2: \[serial\].*other-worker-9'
printf '%s' "$out" | grep -q 'README.md:3: \[serial\].*QQ55:5555' && ok "local.env's serial value is a hit" || bad "local.env serial value" "$out"
out="$(clean BASICLY_LOCAL_ENV="$TMP/none" CHECK_PUBLIC_SERIAL_SHA256="$FAKESHA" CHECK_PUBLIC_TOKEN_SHA256="$FAKETOK" bash "$T/scripts/check-public.sh" 2>&1)"
expect "BASICLY_LOCAL_ENV picks which local.env's values are checked" 0 $? "$out"

# deleted tracked file, non-git tree
mk "$T"; printf 'x\n' > "$T/gone.txt"; git -C "$T" add gone.txt; rm "$T/gone.txt"
out="$(run "$T")"; expect "a tracked file deleted in the work tree is skipped" 0 $? "$out"
mk "$T"; rm -rf "$T/.git"; printf '%s\n' "$HOMEP" > "$T/a.txt"
out="$(run "$T")"; expect "outside git: every file is scanned" 1 $? "$out" '^a.txt:1: \[home\]'

# allow-list
mk "$T"; printf 'docs: %s\nother: %s\n' "$IP" "$IP" > "$T/doc.md"
printf '# comment\n\ndoc.md :: ^docs: 192[.]168 :: the documented example address\n' > "$T/scripts/check-public.allow"
out="$(run "$T")"; expect "allow-list: only the matching line is allowed, the other is still a hit" 1 $? "$out" '^doc.md:2: \[lan\]'
printf '%s' "$out" | grep -q '^doc.md:1:' && bad "allow-list: allowed line still printed" "$out" || ok "allow-list: allowed line not printed"
printf 'doc.md :: 192[.]168 :: the documented example address\n' > "$T/scripts/check-public.allow"
out="$(run "$T")"; expect "allow-list: both allowed -> pass, count reported" 0 $? "$out" '2 allowed'
printf '*.txt :: 192[.]168 :: wrong glob\n' > "$T/scripts/check-public.allow"
out="$(run "$T")"; expect "allow-list: an entry for another path does not allow" 1 $? "$out"
printf 'doc.md :: 192[.]168 :: \n' > "$T/scripts/check-public.allow"
out="$(run "$T")"; expect "allow-list: an entry without a reason is an error (exit 2)" 2 $? "$out" 'reason is mandatory'
printf 'doc.md 192[.]168\n' > "$T/scripts/check-public.allow"
out="$(run "$T")"; expect "allow-list: a malformed entry is an error (exit 2)" 2 $? "$out"

# the real tree passes (its own patterns do not match themselves)
if [ -f "$ROOT/local.env" ]; then
  out="$(bash "$ROOT/scripts/check-public.sh" --strict 2>&1)"; expect "this tree passes check-public.sh --strict" 0 $? "$out"
else out="$(bash "$ROOT/scripts/check-public.sh" 2>&1)"; expect "this tree passes check-public.sh" 0 $? "$out"; fi

# ---- local.env loading and fail-fast, through the real entrypoints ------------------------------------------
FAKE="$TMP/fake"; mkdir -p "$FAKE/bin" "$FAKE/tools"
cat > "$FAKE/bin/adb" <<'EOF'
#!/bin/sh
echo "adb $*" >> "$FAKE_LOG"; exit 1
EOF
for f in cluster-build.sh step-build.sh stamp.sh; do
  printf '#!/bin/sh\necho "%s $*" >> "$FAKE_LOG"; exit 0\n' "$f" > "$FAKE/tools/$f"
done
chmod +x "$FAKE/bin/adb" "$FAKE"/tools/*.sh
export FAKE_LOG="$TMP/fake.log"
NOENV="$TMP/empty.env"; : > "$NOENV"

# loader: the adb helper
: > "$FAKE_LOG"; clean PATH="$FAKE/bin:$PATH" BASICLY_LOCAL_ENV="$NOENV" bash -c '. "$1/scripts/local-env.sh"; basicly_adb shell true' _ "$ROOT"
[ "$(cat "$FAKE_LOG")" = "adb shell true" ] && ok "no serial configured: plain adb (its only device), no -s" || bad "no serial: adb args" "$(cat "$FAKE_LOG")"
: > "$FAKE_LOG"; clean PATH="$FAKE/bin:$PATH" BASICLY_LOCAL_ENV="$NOENV" ADB_SERIAL=OLD1 bash -c '. "$1/scripts/local-env.sh"; basicly_adb shell true' _ "$ROOT"
[ "$(cat "$FAKE_LOG")" = "adb -s OLD1 shell true" ] && ok "the older ADB_SERIAL still works" || bad "ADB_SERIAL" "$(cat "$FAKE_LOG")"
printf 'BASICLY_ADB_SERIAL=FILE1\nBASICLY_STEP_NODE=file-host\n' > "$TMP/site.env"
: > "$FAKE_LOG"; clean PATH="$FAKE/bin:$PATH" BASICLY_LOCAL_ENV="$TMP/site.env" bash -c '. "$1/scripts/local-env.sh"; basicly_adb shell true' _ "$ROOT"
[ "$(cat "$FAKE_LOG")" = "adb -s FILE1 shell true" ] && ok "serial from the local.env file" || bad "serial from file" "$(cat "$FAKE_LOG")"
: > "$FAKE_LOG"; clean PATH="$FAKE/bin:$PATH" BASICLY_LOCAL_ENV="$TMP/site.env" BASICLY_ADB_SERIAL=ENV1 bash -c '. "$1/scripts/local-env.sh"; basicly_adb shell true' _ "$ROOT"
[ "$(cat "$FAKE_LOG")" = "adb -s ENV1 shell true" ] && ok "environment wins over local.env" || bad "env over file" "$(cat "$FAKE_LOG")"
out="$(clean BASICLY_LOCAL_ENV="$TMP/missing.env" bash -c '. "$1/scripts/local-env.sh"' _ "$ROOT" 2>&1)"
expect "an explicit BASICLY_LOCAL_ENV that does not exist is an error" 2 $? "$out" 'does not exist'

# tests/eval/run.sh: no serial -> plain adb, and the failure names the variable
: > "$FAKE_LOG"; out="$(clean PATH="$FAKE/bin:$PATH" BASICLY_LOCAL_ENV="$NOENV" bash "$ROOT/tests/eval/run.sh" "$TMP/eval" 2>&1)"
expect "eval/run.sh without a serial: adb's only device, clear message" 1 $? "$out" 'set BASICLY_ADB_SERIAL'
grep -q -- ' -s ' "$FAKE_LOG" && bad "eval/run.sh used a -s serial with none configured" "$(cat "$FAKE_LOG")" || ok "eval/run.sh: no fallback serial"

# build.sh: fail fast naming the variable, before any cluster script runs
B="$ROOT/android/build.sh"
for cmd in test apk native gv all; do
  : > "$FAKE_LOG"; out="$(clean BASICLY_LOCAL_ENV="$NOENV" bash "$B" $cmd 2>&1)"
  expect "build.sh $cmd without local.env: stops naming BASICLY_CLUSTER_TOOLS" 2 $? "$out" 'BASICLY_CLUSTER_TOOLS is not set'
  out="$(clean BASICLY_LOCAL_ENV="$NOENV" BASICLY_CLUSTER_TOOLS="$FAKE/tools" bash "$B" $cmd 2>&1)"
  expect "build.sh $cmd with the cluster dir but no step node: stops naming BASICLY_STEP_NODE" 2 $? "$out" 'BASICLY_STEP_NODE is not set'
  [ -s "$FAKE_LOG" ] && bad "build.sh $cmd ran a cluster script before failing" "$(cat "$FAKE_LOG")" || ok "build.sh $cmd: nothing ran"
done
out="$(clean BASICLY_LOCAL_ENV="$NOENV" BASICLY_CLUSTER_TOOLS="$TMP/nowhere" bash "$B" test 2>&1)"
expect "build.sh with a BASICLY_CLUSTER_TOOLS lacking the scripts: stops naming the script" 2 $? "$out" 'has no executable cluster-build.sh'
# the real `build.sh test` path: the configured step node reaches step-build.sh (env > file > nothing)
printf 'BASICLY_CLUSTER_TOOLS=%s\nBASICLY_STEP_NODE=file-host\nBASICLY_BUILD_DIR=%s\n' "$FAKE/tools" "$TMP/build" > "$TMP/build.env"
: > "$FAKE_LOG"; out="$(clean BASICLY_LOCAL_ENV="$TMP/build.env" bash "$B" test 2>&1)"
grep -q "^step-build.sh file-host $ROOT/android/\.\. sh android/tests/run.sh" "$FAKE_LOG" && ok "build.sh test: step node from local.env reaches step-build.sh" || bad "build.sh test step node (file)" "$out $(cat "$FAKE_LOG")"
: > "$FAKE_LOG"; out="$(clean BASICLY_LOCAL_ENV="$TMP/build.env" BASICLY_STEP_NODE=env-host bash "$B" test 2>&1)"
grep -q "^step-build.sh env-host " "$FAKE_LOG" && ok "build.sh test: BASICLY_STEP_NODE in the environment wins" || bad "build.sh test step node (env)" "$out $(cat "$FAKE_LOG")"
[ -d "$TMP/build/basicly-android/test" ] && ok "build.sh test: the build tree is under BASICLY_BUILD_DIR" || bad "build.sh test tree"

# push-model.sh: no model host -> stop naming it (before any adb call)
: > "$FAKE_LOG"; out="$(clean PATH="$FAKE/bin:$PATH" BASICLY_LOCAL_ENV="$NOENV" bash "$ROOT/android/push-model.sh" 2>&1)"
expect "push-model.sh without a step node: stops naming MODEL_HOST / BASICLY_STEP_NODE" 2 $? "$out" 'MODEL_HOST is not set.*BASICLY_STEP_NODE'
[ -s "$FAKE_LOG" ] && bad "push-model.sh called adb before failing" "$(cat "$FAKE_LOG")" || ok "push-model.sh: no adb call"

echo "$pass passed, $fail failed"
[ "$fail" = 0 ]
