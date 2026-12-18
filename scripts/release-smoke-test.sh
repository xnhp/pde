#!/usr/bin/env bash
# Release smoke test: the pde distribution and the shared pde runtime, end to end, on a fixture
# project. Opt-in and slow (downloads a small target platform on the first run and the runtime
# from download.eclipse.org on every run); not part of
# `./gradlew check`. Run it before each release, see "Release" in README.md.
#
# Usage: scripts/release-smoke-test.sh [extra Gradle arguments, e.g. -PeclipseSdk=/opt/eclipse]
#
# Environment:
#   PDE_SMOKE_WORK         work directory (default: a new temp directory; kept for inspection)
#   PDE_SMOKE_BUNDLE_POOL  bundle pool shared by runs (default: ~/.cache/pde/smoke-bundle-pool)
#   PDE_SMOKE_SKIP_BUILD=1 use the existing build outputs instead of running Gradle
#   PDE_SMOKE_REPOSITORY   p2 repository for `pde runtimes install` (default: the CLI's own default,
#                          https://download.eclipse.org/releases/2024-12)
set -uo pipefail

REPO=$(cd "$(dirname "$0")/.." && pwd)
WORK=${PDE_SMOKE_WORK:-$(mktemp -d -t pde-smoke-XXXXXX)}
BUNDLE_POOL=${PDE_SMOKE_BUNDLE_POOL:-$HOME/.cache/pde/smoke-bundle-pool}
LOGS=$WORK/logs
mkdir -p "$LOGS"

passed=0
failed=0
failures=()
n=0

step() { printf '\n==> %s\n' "$*"; }

# Set to 1 to also fail a run whose output contains a Java stack frame: a passing command that prints
# an exception stack (e.g. from a bundle's stop() at Equinox shutdown) looks broken to its users.
forbid_stack=0
stack_frame='^[[:space:]]+at [[:alnum:]_$.]+\('

# run <description> <expected exit|any> <pattern or ''> <command...>: runs the command with its
# output in $LOGS, and checks the exit code, that the output matches the pattern and, with
# forbid_stack=1, that it has no stack trace.
run() {
  local desc=$1 expected=$2 pattern=$3
  shift 3
  n=$((n + 1))
  local log
  log=$LOGS/$(printf '%02d' "$n")-$(echo "$desc" | tr -c 'a-zA-Z0-9' '-' | cut -c1-50).log
  "$@" >"$log" 2>&1
  local code=$?
  local ok=1
  if [[ $expected != any && $code -ne $expected ]]; then ok=0; fi
  if [[ -n $pattern ]] && ! grep -qE -- "$pattern" "$log"; then ok=0; fi
  local stack=''
  if [[ $forbid_stack -eq 1 ]] && grep -qE -- "$stack_frame" "$log"; then ok=0; stack=', no stack trace'; fi
  if [[ $ok -eq 1 ]]; then
    passed=$((passed + 1))
    printf '  PASS  %s (exit %s)\n' "$desc" "$code"
  else
    failed=$((failed + 1))
    failures+=("$desc")
    printf '  FAIL  %s (exit %s, expected %s%s%s); log: %s\n' "$desc" "$code" "$expected" "${pattern:+, output matching /$pattern/}" "$stack" "$log"
    if [[ -n $stack ]]; then
      grep -m 1 -B 3 -A 6 -E -- "$stack_frame" "$log" | sed 's/^/        /'
    else
      tail -n 15 "$log" | sed 's/^/        /'
    fi
  fi
}

check() {
  local desc=$1
  shift
  if "$@"; then
    passed=$((passed + 1)); printf '  PASS  %s\n' "$desc"
  else
    failed=$((failed + 1)); failures+=("$desc"); printf '  FAIL  %s\n' "$desc"
  fi
}

step "1. Build the distribution and the runtime archive"
if [[ ${PDE_SMOKE_SKIP_BUILD:-} != 1 ]]; then
  (cd "$REPO" && ./gradlew :pde-cli:installDist :pde-runtime:runtimeDist --console=plain "$@") >"$LOGS/00-gradle.log" 2>&1 \
    || { echo "Gradle build failed; see $LOGS/00-gradle.log"; tail -n 30 "$LOGS/00-gradle.log"; exit 1; }
fi
PDE=$REPO/apps/pde-launch/build/install/pde/bin/pde
VERSION=$("$PDE" --version | awk '{print $3}')
ARCHIVE=$REPO/tools/pde-runtime/build/distributions/pde-runtime-$VERSION.zip
echo "  pde $VERSION: $PDE"
echo "  runtime archive: $ARCHIVE ($(du -h "$ARCHIVE" | cut -f1))"
echo "  work directory: $WORK"
[[ -f $ARCHIVE ]] || { echo "Runtime archive is missing"; exit 1; }

# An empty runtime cache of its own; the user's ~/.cache/pde/runtimes is not touched.
export PDE_RUNTIMES_DIR=$WORK/runtimes
PROJECT=$WORK/project
rm -rf "$PROJECT"
cp -r "$REPO/scripts/release-smoke/fixture" "$PROJECT"
mkdir -p "$BUNDLE_POOL"
sed -i "s|@BUNDLE_POOL@|$BUNDLE_POOL|" "$PROJECT/pde.yaml"
cd "$PROJECT" || exit 1

step "2. Without a runtime: optional commands fail with the install hint, core commands work"
hint='pde runtimes install'
run "api-baseline check needs the runtime" 2 "$hint" "$PDE" api-baseline check
run "format needs the runtime" 2 "$hint" "$PDE" format check --profile formatter.prefs smoke.bundle
run "jdt-workspace init needs the runtime" 2 "$hint" "$PDE" jdt-workspace init
run "jdt-workspace build needs the runtime" 2 "$hint" "$PDE" jdt-workspace build
run "lsp init needs the runtime" 2 "$hint" "$PDE" lsp init
run "target install" 0 '' "$PDE" target install
run "fetch-jars" 0 '' "$PDE" fetch-jars
run "compile" 0 '' "$PDE" compile
run "run (application prints its marker)" 0 'SMOKE-APP: Hello, pde' "$PDE" run
run "test (JUnit plug-in test passes)" 0 'failed=0' "$PDE" test
check "core commands left the runtime cache empty" test ! -e "$PDE_RUNTIMES_DIR/$VERSION"

# optional_commands: every optional command on the fixture project, with the runtime installed. None may
# print a stack trace. Restores the test bundle's unformatted sources first, so it can run more than once.
optional_commands() {
  cp -r "$REPO/scripts/release-smoke/fixture/smoke.bundle.tests/." "$PROJECT/smoke.bundle.tests/"
  rm -rf "$PROJECT/.api-baseline"
  forbid_stack=1
  run "jdt-workspace init" 0 'Workspace setup complete' "$PDE" jdt-workspace init
  run "jdt-workspace build" 0 '' "$PDE" jdt-workspace build
  run "api-baseline check" any 'report|API|analy' "$PDE" api-baseline check --baseline-root "$PROJECT/.target/install"
  check "api-baseline check wrote a report" test -n "$(find "$PROJECT/.api-baseline" -name '*.json' -path '*report*' 2>/dev/null | head -n 1)"
  run "format check finds unformatted code" 1 'Formatting changes needed' "$PDE" format check --profile formatter.prefs smoke.bundle.tests
  run "format fix" 0 '' "$PDE" format fix --profile formatter.prefs smoke.bundle.tests
  run "format check after fix" 0 '' "$PDE" format check --profile formatter.prefs smoke.bundle.tests
  run "lsp init" 0 'Generated .project/.classpath' "$PDE" lsp init
  check "lsp init wrote smoke.bundle/.classpath" test -f "$PROJECT/smoke.bundle/.classpath"
  forbid_stack=0
}

step "3. Install the runtime from Eclipse's p2 repository"
repository_args=()
[[ -n ${PDE_SMOKE_REPOSITORY:-} ]] && repository_args=(--repository "$PDE_SMOKE_REPOSITORY")
started=$(date +%s)
run "runtimes install" 0 "Installed pde runtime $VERSION" "$PDE" runtimes install "${repository_args[@]}"
echo "  took $(($(date +%s) - started)) s"
run "runtimes status" 0 'runtime: +installed' "$PDE" runtimes status
run "runtimes install again is a no-op" 0 'already installed' "$PDE" runtimes install "${repository_args[@]}"

step "4. Optional commands on the fixture project, runtime from the p2 repository"
optional_commands

step "5. Remove the runtime, install it from the archive (--from), run the optional commands again"
run "runtimes remove" 0 "Removed pde runtime $VERSION" "$PDE" runtimes remove
run "runtimes status after remove" 1 'not installed' "$PDE" runtimes status
run "format needs the runtime again" 2 "$hint" "$PDE" format check --profile formatter.prefs smoke.bundle
run "runtimes install --from" 0 "Installed pde runtime $VERSION" "$PDE" runtimes install --from "$ARCHIVE"
run "runtimes status" 0 'runtime: +installed' "$PDE" runtimes status
optional_commands

printf '\n%s passed, %s failed. Logs: %s\n' "$passed" "$failed" "$LOGS"
if [[ $failed -gt 0 ]]; then
  printf '  failed: %s\n' "${failures[@]}"
  exit 1
fi
