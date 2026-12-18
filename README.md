
# Overview

This project offers tooling to work on Eclipse PDE projects. Works well with an ["issue directory"](https://github.com/xnhp/issue) approach.

## CLI
This projects provides a CLI to facilitate the basic steps for working on PDE projects.

Basic configuration is put into `pde.yaml`:
```
target:
  definition: /home/ben/Desktop/ap-dev-setup/target/KNIME-AP-internal.target
  # installer is optional when using the packaged pde distribution
  bundlePool: /home/ben/Desktop/issues/bundle-pool/
  # optional: force already-installed target/workspace bundles onto compile/run/test classpaths
  extraBundles:
    - org.example.some.bundle
    - org.example.other.bundle@1.2.3

# the "workspace"
bundles:
    - path: knime-com-gateway/com.knime.gateway.executor
    - path: knime-com-gateway/com.knime.gateway.executor.tests
    - path: knime-core-ui/org.knime.core.ui
    - path: knime-core-ui/org.knime.core.ui.tests
      classRoots: # can override if needed
          - bin/eclipse
# corresponds to a PDE launch configuration
launches:
    - name: AP
      product: org.knime.product.KNIME_PRODUCT
      application: org.knime.product.KNIME_APPLICATION
      splash: org.knime.product
      vmArgs:
        - -ea
        - [...]
      env:
        KNIME_PROFILE: development
        FEATURE_FLAG: "true"
# run JUnit Plug-In tests
tests:
    - className: com.knime.gateway.executor.server.GatewayServerTest
      name: GatewayServerTest
      programArgs: []
      runner: junit5
      testPluginName: com.knime.gateway.executor
      vmArgs: []

```

Example commands are:

- `pde target install` -- install/update Target Platform state
- `pde compile` -- compile java sources (with TP/workspace dependency resolution)
- `pde run` -- start a PDE application (with TP/workspace dependency resolution)
- `pde test` -- run PDE JUnit-Plug-In tests
- `pde format` -- (experimental) invoke the Eclipse JDT code formatter
- `pde api-baseline check` -- (experimental) run API analysis
- `pde runtimes install` -- install the Eclipse runtime that the optional commands need (see below)

The full CLI command reference is available directly in `--help` output
(`pde --help` and `pde <command> --help`).

Use `target.extraBundles` when a compile/run/test classpath needs bundles that are already present
in the target platform but are not selected by normal dependency resolution. It avoids editing the
`.target` file, but it does not install missing bundles or resolve dependencies of the forced bundle.

Use `target.pinnedVersions` when the target platform contains several versions of the same bundle
and pde should select a specific bundle version. Pins still use normal dependency/import checks:
invalid version strings fail config validation, out-of-range `Require-Bundle` pins are warned about,
and `Import-Package` providers must still export the requested package version.

### Optional commands and `pde runtimes`

`pde api-baseline check`, `pde format`, `pde jdt-workspace init|build` and `pde lsp init|run` run on an
Eclipse (Equinox) runtime that is not part of the CLI download. Install it once per pde version:

```
pde runtimes install    # assembles it: pinned Eclipse bundles from Eclipse's p2 repository, pde's app bundle from the CLI
pde runtimes status     # is it installed, and where
pde runtimes remove     # delete it again (--all: the runtimes of all pde versions)
```

`pde runtimes install` installs exactly the Eclipse bundles this pde version pins
(`tools/pde-runtime/runtime-bundles.lock`, shipped inside the CLI) from
`https://download.eclipse.org/releases/2024-12`, with the same p2 installer as `pde target install`,
and copies pde's own app bundle from `lib/pde-runtime/` of the CLI. It needs network access to
download.eclipse.org; point it at a mirror of that repository with `--repository <url>` (or
`PDE_RUNTIMES_REPOSITORY`; a local directory works too). For offline use, install an archive built
with `./gradlew :pde-runtime:runtimeDist` (see Development) with `pde runtimes install --from <zip>`.

The runtime goes to `~/.cache/pde/runtimes/<pde-version>/` (set `PDE_RUNTIMES_DIR` for another root).
Nothing installs it implicitly: until it is installed, those commands fail with a message that names
`pde runtimes install`. A runtime is used only while it holds exactly the pinned bundles and the same
app bundle as the CLI; otherwise the commands ask for `pde runtimes install --force`.

The core commands (`pde target install`, `pde compile`, `pde run`, `pde test`, `pde fetch-jars`) never
need it.

## IntelliJ integration

Tight integration into IntelliJ, containing all functionality of core/CLI apps, plus:
- full code navigation, autocomplete, etc
- linting for MANIFEST.MF files
- launch configurations
- GUI to configure target platform root
- bootstrap an IntelliJ project config based on the PDE project config (`pde ide-init idea`)
- Target platform configuration (Eclipse SDK, p2, target definitions, directory bundle roots) with indexing
- `MANIFEST.MF` language support: header parsing, completion, inspections, quick fixes
- `plugin.xml`/`.exsd` extension point model with completion and validation
- Eclipse application run configuration and workspace/module resolve actions

## LSP integration

To support arbitrary other editors (or agents), `pde ide-init jdtls` bootstraps project configuration to support LSP
integration using [jdt-ls](https://github.com/eclipse-jdtls/eclipse.jdt.ls). This has been tested only with specific
project setups and emacs.


# Getting Started

Download release artifacts from the GitHub [releases](https://github.com/xnhp/pde/releases) page.

- CLI: See [CLI Quickstart](docs/cli-quickstart.md)
- IntelliJ Plugin: "Install plugin from disk" and select zip from releases page. More documentation can be provided if there is interest.

# See Also

- [Jetbrains feature request](https://youtrack.jetbrains.com/issue/IDEA-124520) for PDE support
- [Eclipse PDE repository](https://github.com/eclipse-pde/eclipse.pde)

# Repository Layout

This repository contains:

- `core/` – reusable libraries (target platform indexing, launch planning, remote test protocol)
  plus internal CLI engine/runtime modules (`:pde-launch-engine`, `:pde-remote-test-runtime`)
- `apps/` – headless CLI entrypoints (`:pde-cli` public, `:pde-format` internal)
- `intellij/` – IntelliJ IDEA plugin to support working with PDE projects


# Development

## Build

The build needs an extracted Eclipse SDK: the target installer compiles against the jars in its
`plugins/`, and the Equinox runtimes are provisioned from it. Pass its path as a Gradle property,
`-PeclipseSdk=/path/to/eclipse-sdk`, or set `eclipseSdk=/path/to/eclipse-sdk` once in
`~/.gradle/gradle.properties`. The SDK version has to match the one CI uses (see
[How CI gets an Eclipse SDK](#how-ci-gets-an-eclipse-sdk)).

- Build everything: `./gradlew build -PeclipseSdk=/path/to/eclipse-sdk`
- Run unit tests as CI does: `./gradlew check -PeclipseSdk=/path/to/eclipse-sdk -PskipEclipseRuntimes=true`
- Run a single `pde-cli` test: `./gradlew :pde-cli:test --tests cn.varsa.pde.launch.JdtlsInitTest`

## Missing prerequisites

When a command can't run because another command has to run first (target installed, bundles compiled, jars
fetched, JDT workspace initialised, pde.yaml generated), it fails with a non-zero exit code and its message
names that command, e.g. `Run 'pde target install' first.` Build these messages with
`cn.varsa.pde.resolver.cli.Prerequisites`.

## IntelliJ plugin

- Run a sandbox IDE with the plugin: `./gradlew :intellij:runIde`

## Headless tools

- Build/install the CLI: `./gradlew :pde-cli:installDist`
  - Binary: `apps/pde-launch/build/install/pde/bin/pde`
- The shared runtime of the optional commands: a CLI built with `installDist` installs it with
  `pde runtimes install` like a released one (its app bundle is in `lib/pde-runtime/`).
  - Offline, or to test the runtime without download.eclipse.org: `./gradlew :pde-runtime:runtimeDist`
    builds `tools/pde-runtime/build/distributions/pde-runtime-<version>.zip`; install it with
    `pde runtimes install --from <that zip>`. It has to come from the same build as the CLI.
  - Its bundle set is pinned in `tools/pde-runtime/runtime-bundles.lock`; regenerate it with
    `./gradlew :pde-runtime:regeneratePinnedRuntimeBundles` after an Eclipse SDK bump or an
    `installIUs` change (see `buildSrc/src/main/kotlin/EclipseP2Tasks.kt`). Every pinned bundle has to
    be in the repository `pde runtimes install` uses by default, `p2Repositories` in
    `gradle.properties` (`PdeRuntimeTest` checks that `PdeRuntime.DEFAULT_REPOSITORY` matches it).
- IntelliJ/PDE project setup: `pde ide-init idea`
- JDT LS project setup: `pde ide-init jdtls` (Emacs/Eglot guide: `docs/jdtls-eglot.md`)

## Target installer

The target-installer lives under `tools/target-installer` and is built as a
Gradle-managed subproject. It remains a standalone Equinox/OSGi application at
runtime because Eclipse p2 provisioning requires OSGi services.

- Build the launcher jar: `./gradlew :target-installer:targetInstallerLauncherJar`
  - Root helper task: `./gradlew buildTargetInstallerLauncher`
  - Gradle properties:
    - `-PeclipseSdk=/path/to/eclipse-sdk` (required, see [Build](#build)) provisions the runtime
      from a local Eclipse SDK
    - `-Pp2Repositories=https://download.eclipse.org/releases/2024-12` adds p2
      repositories for SDK-based runtime provisioning; `gradle.properties` sets this default
  - Output: `tools/target-installer/build/libs/target-installer-launcher.jar`
- The `pde` distribution includes this launcher jar under `lib/`, so
  `target.installer` can be omitted when running from the packaged CLI. Set
  `target.installer` or `-Dpde.targetInstaller=/path/to/target-installer-launcher.jar`
  only when using a custom launcher jar.

## Versioning

All published artifacts in this repo use semantic versioning via the `pluginVersion` Gradle property. Commit
messages follow the [Conventional Commits](https://www.conventionalcommits.org/) format; the `Conventional Commits`
GitHub workflow enforces this on every pull request.

## Runtime requirements

- The `pde` CLI requires a Java 21 runtime (JRE or JDK) available on `PATH` (or via `JAVA_HOME`).

## Release (GitHub Releases)

Releases are produced via the **Release** GitHub Actions workflow:

1. Run `./gradlew generateReleaseInfo` locally (or `./gradlew updateChangelog` if you also want to
   update `CHANGELOG.md`). The task compares `HEAD` with the previous release tag, recommends the
   next semantic version (bumping `major` for breaking changes, `minor` for features, otherwise
   `patch`), and renders release notes under `build/release/`.
2. Review `build/release/notes.md` and the generated `CHANGELOG.md` entry. Commit the changelog update
   alongside your release preparation changes.
3. Run the release smoke test on the commit you are about to release:
   `scripts/release-smoke-test.sh` (add `-PeclipseSdk=...` unless `~/.gradle/gradle.properties` sets
   `eclipseSdk`). It builds the distribution and the runtime archive and, with an empty runtime cache,
   checks that the optional commands fail with the `pde runtimes install` hint and the core commands
   (`target install`, `fetch-jars`, `compile`, `run`, `test`) work on a fixture project
   (`scripts/release-smoke/fixture`); then installs the runtime with `pde runtimes install` from
   download.eclipse.org and runs every optional command on the fixture, and does the same once more
   with a runtime installed from the archive with `--from`. It needs network access to
   download.eclipse.org (the target platform is cached in `~/.cache/pde/smoke-bundle-pool`). Do not
   release when it fails.
4. Open the **Actions → Release → Run workflow** dialog.
   - Leave the version input empty to use the recommended version from `generateReleaseInfo`, or
     override it with a specific `X.Y.Z`.
   - Select whether to publish the CLI bundle, the IntelliJ plugin, or both.
5. The workflow checks out the tip of `knime`, provisions an Eclipse SDK (see below), runs
   `./gradlew check :pde-cli:distZip :intellij:buildPlugin -PpluginVersion=<calculated version>`
   (authenticating against GitHub Packages with the workflow token), and produces
   the ZIP artifacts under `apps/pde-launch/build/distributions/` and `intellij/build/distributions/`.
6. For each selected product the workflow creates a tag (`cli/vX.Y.Z` or
   `ij/vX.Y.Z`) pointing at the triggering commit, creates a GitHub release, and
   uploads the corresponding ZIP asset along with the generated release notes. The CLI release has
   one asset, `pde-X.Y.Z.zip`: the runtime of the optional commands is not a release asset, since
   `pde runtimes install` assembles it from Eclipse's p2 repository and the app bundle in that zip.
7. After the workflow succeeds, confirm the release pages contain the correct
   artifacts. Use `gh release view <tag> --repo xnhp/pde --json assets --jq '.assets | length'`
   if you want to script the verification.

Notes:
- CLI and IntelliJ plugin tags remain separate so they can be released independently.
- The Release workflow only runs on demand (`workflow_dispatch`); normal CI jobs do not publish.
- Do not publish a release without the expected assets; users install
  directly from the GitHub release archives.

### How CI gets an Eclipse SDK

A GitHub runner has no Eclipse SDK. All three workflows therefore provision one through the
composite action in `.github/actions/setup-eclipse-sdk`, which downloads the Eclipse SDK and caches
it, and pass its path via `-PeclipseSdk`. The SDK version pinned there **must** match the version
`tools/*/runtime-bundles.lock` was generated against; the action regenerates the lockfiles and
fails the build if they come back changed, which is the signal that the two have drifted apart.

Two levels of provisioning:

- **`ci.yml`** (unit tests) takes the SDK only and adds `-PskipEclipseRuntimes=true`. The tools'
  Java sources compile against jars in the SDK's `plugins/`, so the SDK itself is unavoidable, but
  the flag unhooks the Equinox runtime archives from `processResources`/`assemble` -- those need
  `p2.director` runs and the pinned bundle cache (see `EclipseP2Tasks.kt`), and nothing under
  `src/test` loads them.
- **`build.yml` and `release.yml`** additionally populate the pinned bundle cache
  (`pinned-bundles: 'true'`) and never pass `-PskipEclipseRuntimes`, because the CLI zip ships the
  target installer runtime. The release job also runs `verifyTargetInstallerLauncherInDist` and
  `verifyPdeRuntimeAppBundleInDist`, so a distribution missing the target installer or the runtime's
  app bundle fails the build instead of being published. Without `-PskipEclipseRuntimes`, `check`
  also runs `PdeRuntimeP2InstallTest`, which installs a runtime with the real p2 installer from p2
  repositories the test writes itself; `ci.yml` skips it.

`-PskipEclipseRuntimes=true` is equally useful locally for compiling and testing on a machine with
no Eclipse SDK. Never use it to produce something you intend to ship.
