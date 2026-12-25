# Agent notes for pde

Build, test and release instructions are in [README.md](README.md#development). The CLI's user
documentation is under `docs/` and in `skills/pde/SKILL.md`; update them along with behaviour they
describe.

## After landing a change

Changes land on `knime` through a pull request. Once it is merged, the local `pde` on `PATH` still
runs whatever its checkout was last built from. Check it before you report the change as done:

1. `command -v pde` shows which executable is in use.
2. `readlink -f "$(command -v pde)"` shows the checkout it belongs to, normally
   `<checkout>/apps/pde-launch/build/install/pde/bin/pde`.
3. In that checkout, fast-forward to the landed `knime` (`git pull --ff-only`), then rebuild with
   `./gradlew :pde-cli:installDist -PeclipseSdk=<eclipse-sdk>`.
4. Run `pde --version`. It prints the build's `pluginVersion` (from `gradle.properties` unless the
   build passed `-PpluginVersion`), not the commit, so also confirm that
   `git -C <checkout> rev-parse HEAD` equals `origin/knime`. A `0.0.0` version comes from a checkout
   older than version stamping.

Report the result of this check on its own line, apart from any test or release verification.

## Isolated verification is not an update

Release smoke tests and similar checks often run a freshly built CLI with a temporary `PATH` or
runtime cache, for example `scripts/release-smoke-test.sh`. That verifies the build but leaves the
normal `pde` untouched. Do not count it as updating the local executable, and do not point the
normal executable at a scratch build or worktree; update it only through the steps above.
