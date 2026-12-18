
## Set up configuration `pde.yaml`

Configuration is documented exhaustively in a json-schema at the path returned by `pde schema`.

[Here](config-yaml.md) are some non-exhaustive examples.


## Install target platform state: `pde target install`

If not otherwise specified, this will set up a p2 profile (usable as target platform state) in the current working
directory, based on a _shared_ bundle pool. This means

1. You have to download dependencies only once
2. The individual profiles are still completely isolated

The installed `pde` distribution includes `target-installer-launcher.jar`, so `target.installer` is normally optional.
Set `target.installer` in `pde.yaml` or `-Dpde.targetInstaller=/path/to/target-installer-launcher.jar` only when
debugging or testing a different launcher. Relative target paths such as `target.definition`, `target.install`,
`target.p2Path`, and `target.bundlePool` are resolved against the `pde.yaml` directory.

By default the installer prints coarse progress only (one `started`/`done` line per step). Pass `--interactive` to
get the live per-artifact download view, which redraws the terminal and is unsuitable for log files.

Before starting p2, `pde target install` (also `pde target install api-baseline`, `pde target repair re-fetch` and
`pde target mirror`) sends one HEAD request to every remote `<repository location>` of the `.target` file. If a host
cannot be reached (DNS, connect, timeout - typically because you are not on the VPN), the command exits with code 2
and lists the unreachable sites instead of letting p2 retry for minutes. Any HTTP response, including 401/403/404,
counts as reachable; `file:` repositories are not probed. Pass `--skip-reachability-check` to bypass the probe.

## Compile your sources: `pde compile`

<details>
<summary>
We have basic module-level change detection
</summary>

```
➜ 15:39 ben todo_NXT-4622-executor-to-serve-web-resources-dire pde compile
[INFO] Discovered launch config in /home/ben/Desktop/issues/todo_NXT-4622-executor-to-serve-web-resources-dire/pde.yaml and will use it.
[WARN] Using lowercase profile registry path: /home/ben/Desktop/issues/todo_NXT-4622-executor-to-serve-web-resources-dire/.target/p2/org.eclipse.equinox.p2.engine/profileRegistry/profile.profile
[INFO] skipped com.knime.gateway.executor: Up-to-date; compile skipped
[INFO] skipped com.knime.gateway.executor.tests: Up-to-date; compile skipped
```

</details>

`pde compile` reports warnings and infos per the bundle's Eclipse compiler preferences: one
summary line per bundle by default, full text with `pde compile --warnings`.

## Set up and run a PDE Application/Product

```
launches:
  - name: Analytics-Platform
    product: org.knime.product.KNIME_PRODUCT
    application: org.knime.product.KNIME_APPLICATION
    splash: org.knime.product
    vmArgs:
      - -ea
      [...]
    env:
      KNIME_PROFILE: development
      FEATURE_FLAG: "true"
```


`pde run` (or `pde run <name>`) writes the launch's `config.ini`, `bundles.info` and `dev.properties` into
its own configuration directory on every launch and starts it.

### Prepare a launch for another launcher: `pde prepare-run`

When something other than `pde run` starts the runtime, `pde prepare-run <name> --output <dir>` writes the
same files for that launch into `<dir>` and starts nothing. Point the launcher at it with
`-configuration <dir>`. The bundles are the ones `pde run` starts: every target bundle, with the workspace
bundles in place of their target copies. The launch only adds its product, application and splash to
`config.ini`. Workspace bundles load their classes from their output folders through `osgi.dev`, so run
`pde compile` first.

`--output` can be omitted if the launch sets `configDir` in `pde.yaml`; `prepare-run` then writes there
instead, the same `configDir` `pde run`/`pde test` already use. Set it once alongside the rest of the
launch instead of passing `--output <dir>` on every invocation.

#### Example: a KNIME Hub executor started by the executor agent

The executor agent starts the executor from a regular executor installation: it copies the install's
`knime.ini`, adds the application and VM arguments from the Hub's execution context, and runs
`start-executor.sh --launcher.ini <that copy> -data <workspace>`. Without a `-configuration` argument the
executor reads `<install>/configuration`. To run your workspace code in it instead:

```
launches:
  - name: executor
    product: org.knime.product.KNIME_PRODUCT
    application: com.knime.enterprise.slave.KNIME_REMOTE_APPLICATION
    configDir: <dir>
```

1. `pde compile`
2. `pde prepare-run executor` (writes to the `configDir` above; pass `--output <dir>` instead if you'd
   rather not add it to `pde.yaml`)
3. Add two lines before `-vmargs` in `<install>/knime.ini`, or add them as application arguments in the
   Hub's execution context:
   ```
   -configuration
   <dir>
   ```
4. Start or restart the executor through the agent.

The stock `<install>/configuration` stays untouched, so removing the two lines switches back to the
installed bundles. The install still has to exist: the agent checks its version and features and takes the
JRE from its `knime.ini`. With `KNIME_CRAC_RESTORE=true` the executor restores a snapshot and ignores all of
this.

## Set up and run unit tests

Configure a test in `pde.yaml` (see schema definition for guaranteed up-to-date info)

```
tests:
    - className: com.knime.gateway.executor.server.GatewayServerEarlyStartupTest
      debug: false
      name: foo
      programArgs: []
      runner: junit5
      testPluginName: com.knime.gateway.executor
      vmArgs: []
```

Then launch with `pde test` (runs all configured tests) or `pde test foo` to run a specific test
and observe nice output:

```
➜ 15:36 ben todo_NXT-4622-executor-to-serve-web-resources-dire pde test
[TEST] START testNeitherSet()
[PASS] testNeitherSet() (36ms)
[TEST] START testSystemPropertySet()
[PASS] testSystemPropertySet() (0ms)
[TEST] START testEnvVarSet()
[PASS] testEnvVarSet() (0ms)
[TEST] START testEnvVarTakesPrecedenceOverSystemProperty()
[PASS] testEnvVarTakesPrecedenceOverSystemProperty() (0ms)
[INFO] Remote test session finished at 2026-03-31T13:36:47.243668156Z
[INFO] Tests=4 failed=0 errors=0 elapsedMs=122
```

(Dont forget to compile first e.g. with `pde compile`)

By default every test entry gets its own platform instance, so a suite of many small test classes
starts the platform once per class. On Windows that startup can dominate: a 20-entry suite took
7m59s isolated and 25.8s merged. Set `testStrategy: merged` at the top level of `pde.yaml` (or pass
`pde test --merged`) to run compatible entries in a single instance; see
[the configuration notes](config-yaml.md) for what makes entries compatible.

JaCoCo coverage can be collected by adding a JaCoCo `-javaagent` entry to `vmArgs`.
See [the coverage notes](coverage.md) for the report-generation command.

## Optional commands: install the pde runtime once

`pde api-baseline check`, `pde format`, `pde jdt-workspace init|build` and `pde lsp init|run` need an
Eclipse runtime that the CLI download does not contain. Install it once per pde version with
`pde runtimes install`: it installs the Eclipse bundles pinned for this pde version from Eclipse's p2
repository (download.eclipse.org; `--repository <url>` for a mirror) and adds pde's app bundle from the
CLI. Offline, install an archive built with `./gradlew :pde-runtime:runtimeDist` with
`pde runtimes install --from <zip>`. `pde runtimes status`
shows whether it is installed. Until then those commands fail and name `pde runtimes install`; the core
commands above never need it.
