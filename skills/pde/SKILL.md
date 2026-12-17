---
name: pde CLI
description: "Compile and run OSGi/Eclipse-PDE projects and tests"
---

Note: This replaces in effect the maven configuration in many of our OSGi/Eclipse-PDE projects.
Do _not_ try to use any maven config or run any maven commands in these projects when you can use `pde` instead.
This maven config is only for CI and does not run on a local dev machine.

# Configuration

Set up `pde.yaml` if not present. See the schema file at the path returned
by `pde schema`. Place it either in the issue root or the repo root. Use includes
from `~/Desktop/issues/`.

`pde init-config [issue-dir]` generates the issue-root `pde.yaml`: it lists the bundles
(directories with `META-INF/MANIFEST.MF`) containing files changed against `--base`
(default `origin/master`) in each git worktree of the issue dir, plus shared includes
found in the parent directory. With `--all` it skips the diff and lists every bundle
in each worktree (hidden directories, `target`, `bin`, `build` and `node_modules` are
skipped). `--dry-run` prints the result instead of writing it.

Issue-root example `pde.yaml`:
```yaml
bundles:
    - path: knime-ui_todo_NXT-4566-path-traversal/org.knime.ui.java
    - path: knime-ui_todo_NXT-4566-path-traversal/org.knime.ui.java.tests
includes:
    - ../../launches.yaml
    - ../../target.yaml
tests:
    - className: org.knime.ui.java.util.UserDirectoryTest
      debug: false
      name: UserDirectoryTest
      programArgs: []
      runner: junit5
      testPluginName: org.knime.ui.java  # note: not the test fragment bundle
      vmArgs: []
```


Each issue directory gets its own `pde.yaml`, referencing the shared `../target.yaml` (KNIME AP target definition plus a shared `bundlePool`) and the bundles touched. Leave it uncommitted (see hygiene below).

# Basic PDE flow

Run PDE commands as separate steps for clearer diagnostics:

   - once at initalisation: `pde target install`
   - to compile changes to sources `pde compile`
   - `pde test pde.yaml <TestName>`

Do not chain these commands unless you intentionally want a single combined failure output.


# Target Install

`pde target install`: This installs dependencies into the p2 profile in the issue dir.
First run in a new issue dir is slow (downloads the target platform into the shared bundle pool) and needs VPN for the internal p2 site `jenkins.devops.knime.com`. On a timeout, start the VPN yourself (`vpn-start`, alias for `openvpn3 session-start --config knime`, usually no interactive auth) and retry once before asking.

One install per issue dir, run once from the issue root with the issue-root `pde.yaml`. Agents working in parallel, in the issue dir or in forks, each get a `pde.<area>.yaml` in the issue (or fork) root with `includes: [../target.yaml]` and `target.p2Path` / `target.install` set to the absolute paths of the issue root's `.target/p2` and `.target/install`. They run `pde compile pde.<area>.yaml` and never `pde target install`; no `pde.yaml` or `.target/` in repo roots. Before dispatching agents that build with pde, set this up and tell each agent its file.

Refreshing an issue dir's install (e.g. when master needs newer nightly bundles) needs no OK if you validate the result (health check, compile, a few tests). Check first that it resolves the shared `bundlePool` of `~/Desktop/issues/target.yaml`, so nothing downloads twice, and don't overlap it with other pde runs of the issue dir. Never point a config at another issue dir's install.

## Troubleshooting

- If you see `Can't download artifact ... from .../composites/master`, first verify VPN and repository reachability, then retry.
- Intermittent ECF transfer errors can show up as `InterruptedIOException: Timeout while closing input stream`.
- If needed, tune ECF transfer behavior with:
  - `org.eclipse.ecf.provider.filetransfer.retrieve.readTimeout`
  - `org.eclipse.ecf.provider.filetransfer.retrieve.retryAttempts`
  - `org.eclipse.ecf.provider.filetransfer.retrieve.closeTimeout`


# Compilation

`pde compile` -- compiles workspace bundles.

`pde prepare-run <launch> --output <dir>` -- writes the launch's `config.ini`, `bundles.info` and `dev.properties` to `<dir>` without starting it, for a launcher other than `pde run` (point it at the directory with `-configuration <dir>`). `--output` can be omitted if the launch sets `configDir` in `pde.yaml`.

## Troubleshooting

If a bundle declares local jars in `Bundle-ClassPath`, make sure those jars
exist before compiling or analyzing. Some bundles provide a `lib/fetch_jars`
helper for that.

If compilation fails due to missing libraries, look for `lib/fetch_jars` in bundles and inspect the readme there on how to pull extra dependencies. See also CLI `issue fetch_jars --help`. `pde ide-init` warns automatically when a bundle's `lib`/`libs` folder ships a `fetch_jars` helper but has no jars yet.


# Running and Testing

Run product with `pde launch` or run tests with `pde test`.

Test selection note: `pde test` uses a positional test name (for example `pde test pde.yaml UserDirectoryTest`), not `--name`.

## Troubleshooting

Invalid configuration may cause the run to not discover tests, in which the command successfuly completes and reports 0 tests.


# API Analysis

See `pde api-baseline check --help`.

Make sure the following prerequisites are met:
- `pde runtimes install` (once per pde version; `pde runtimes status` shows whether it is installed)
- `pde target install`
- `pde target install api-baseline`
- `pde compile`
- `pde jdt-workspace init` (writes workspace data to `.jdtls/workspace/data` by default; required for since-tag analysis unless `--legacy` is passed)
Basic usage:
- `pde api-baseline check --bundle <bundle-id>` references a bundle in the config yaml, invokes api analysis for that bundle only.



# Common warnings

- `Using lowercase profile registry path ... profile.profile`
- `Launch plan has unresolved bundles/dependencies; continuing anyway`

These warnings do not always block test execution.

`WARNING: Classpath contains class files requiring a newer Java version than the bundle target` is noise from pre-existing dependency jars (Java 21 class files against a Java 17 BREE) and predates your change.

# How much to run locally

`pde compile` is fast and catches real problems. A full integration suite locally is rarely worth it: CI runs the tests on the PR. Compile, run `pde test` only when it is cheap and targeted, then push. Report the real `pde compile` and `pde test` results; never claim a build you did not run.

# Configuring tests

Note that for `tests` launches, the `testPluginName` is the main bundle and _not_ the `.tests` fragment bundle.

PDE startup is slow, so put several test classes in one `tests` entry instead of one `pde test` launch per class:
- Omit `className` and pass `-classnames <fqcn> <fqcn> ...` in `programArgs`. With `className` set, pde adds `-classname` and ignores the extra classes.
- For classes from several host bundles, also pass `-testpluginnames <host> <host> ...`.
- Use one entry per `runner`: junit4 and junit5 classes need separate launches.
- The classes share one JVM and can see each other's static state. Rerun a class alone before you trust a failure that only shows up in the batch.

# Local workspace hygiene

If `pde.yaml` is created only for local issue execution, leave it uncommitted unless explicitly requested.
