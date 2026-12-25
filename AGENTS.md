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
3. In that checkout, fetch the release tags and fast-forward to the landed `knime`
   (`git fetch --tags origin && git pull --ff-only`), then rebuild with
   `./gradlew :pde-cli:installDist -PeclipseSdk=<eclipse-sdk>`. Do not pass `-PpluginVersion`: that is
   for the Release workflow. Without it the build stamps the version from
   `git describe --tags --match 'cli/v*' --dirty`.
4. Run `pde --version`. It names the commit the build came from relative to the latest CLI release,
   e.g. `2.0.0-8-gaef4792f` (8 commits after `cli/v2.0.0`, at `aef4792f`), or just `2.0.0` on the tag
   itself; `-dirty` means uncommitted changes. Confirm that the hash is that of `origin/knime`.
   `0.0.0` means the build found no release tag; `0.0.7` comes from a checkout that still took the
   version from `gradle.properties`.

The optional commands (`pde format`, `pde lsp`, ...) need a runtime of exactly this version. A
development version has no release to download it from; build and install it with
`./gradlew :pde-runtime:runtimeDist -PeclipseSdk=<eclipse-sdk>` and
`pde runtimes install --from tools/pde-runtime/build/distributions/pde-runtime-<version>.zip`.

Report the result of this check on its own line, apart from any test or release verification.

## Isolated verification is not an update

Release smoke tests and similar checks often run a freshly built CLI with a temporary `PATH` or
runtime cache, for example `scripts/release-smoke-test.sh`. That verifies the build but leaves the
normal `pde` untouched. Do not count it as updating the local executable, and do not point the
normal executable at a scratch build or worktree; update it only through the steps above.
