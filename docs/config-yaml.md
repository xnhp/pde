# pde YAML config

The `pde` CLI (`run`, `compile`, `test`, `api-baseline check`, `target`) reads a strict YAML config.
The schema is the single source of truth for property-level semantics, defaults, and descriptions.

## Schema-first reference

- Show the active schema path for your build/runtime: `pde schema`
- Main schema file in this repo: `core/pde-launch-engine/src/main/resources/schema/pde.schema.yaml`

When docs and schema differ, treat the schema as authoritative.

## File discovery

If `--config` is omitted, the CLI discovers a nearby config file using these names:

- `pde.yaml`
- `launch.yaml`
- `launch.yml`
- `pde-launch.yaml`
- `pde-launch.yml`

## Minimal examples

### Basic target + workspace

```yaml
target:
  definition: /abs/path/to/knime.target
  apiBaselineRoot: /abs/path/to/API-Baseline.target
  eclipseRuntimeCache: .cache/eclipse-runtime
  p2Repositories:
    - https://download.eclipse.org/releases/2024-12

bundles:
  - path: /abs/path/to/knime/org.knime.gateway.impl
```

### Includes + launch presets

```yaml
includes:
  - common/target.yaml

launches:
  - name: AP
    product: org.knime.product.KNIME_PRODUCT
    application: org.knime.product.KNIME_APPLICATION
    dataDir: .runtime/data
    configDir: .runtime/config
    workDir: .runtime/work
    env:
      KNIME_PROFILE: development
      FEATURE_FLAG: "true"
```

`configDir` also doubles as `pde prepare-run`'s output directory when its `--output` flag is omitted —
set it once here instead of repeating `--output <dir>` on every `prepare-run` call for that launch.

### Test preset

```yaml
tests:
  - name: GatewayDefaultServiceTests
    testPluginName: org.knime.gateway.impl
    className: org.knime.gateway.impl.webui.service.GatewayDefaultServiceTests
```

### Running one test method

```yaml
tests:
  - name: discard-no-retry
    testPluginName: org.knime.gateway.impl
    className: org.knime.gateway.impl.BasicJobHandlingTest
    methodName: testDiscardListenerFailureDoesNotRetry
```

`pde test pde.yaml <test>#<method>` does the same for one run without editing the entry. Do not
put the method into `programArgs`: the JUnit runner skips arguments it does not know, so a method
passed as `-testname` would run the whole class. pde rejects `-testname`, `-testmethod`, `-method`
and `-methodname` for that reason.

### Running many test classes in one platform instance

```yaml
testStrategy: merged
tests:
  - name: persist-paths
    testPluginName: org.knime.gateway.impl
    className: org.knime.gateway.impl.PersistPathsTest
    runner: junit5
  - name: scope-paths
    testPluginName: org.knime.gateway.impl
    className: org.knime.gateway.impl.ScopePathsTest
    runner: junit5
```

## Practical notes

- `pde run` and `pde test` require compiled `.class` files in configured class roots.
- `testStrategy` decides how `pde test` runs several test entries. The default `isolated` starts one
  platform instance per entry, which is clean but pays the full startup cost per test class.
  `merged` runs compatible entries in a single instance, so a suite of many small test classes
  starts the platform once. Entries are compatible when they agree on the resolved test plugin (a
  fragment counts as its host, since a fragment's classes load through its host), `runner`,
  `programArgs`, `vmArgs`, `dataDir`, `configDir`, `workDir` and `debug`; anything else still gets
  its own instance, as does an entry without a `className` or with a `methodName`. Merged entries share one JVM, so static
  state outlives a single test class: a test that passes isolated but fails merged is usually
  leaking state. Override per run with `pde test --merged` or `pde test --isolated`.
- `--report junit-xml:<path>` covers the whole run. When a run needs several platform instances,
  their results are combined into that one file instead of each instance overwriting the previous.
- `target.eclipseRuntimeCache` can pin where ad-hoc Eclipse runtime archives are cached.
- `target.p2Repositories` can provide p2 source repositories used by runtime bootstrap provisioning.
- `target.extraBundles` can add already-installed target/workspace bundles to `pde compile`,
  `pde run`, and `pde test` classpaths without editing the `.target` file. Use `bsn` for the
  highest available version or `bsn@version` for an exact version. It does not install missing
  bundles from p2 repositories or recursively resolve dependencies of the forced bundle, and it is
  appended after normal resolution, so multiple versions of the same symbolic name can coexist.
- `target.pinnedVersions` maps bundle symbolic names to exact bundle versions when the target
  platform contains multiple versions. Pins apply when a bundle is selected by dependency,
  `Import-Package` provider selection or `target.extraBundles`. Invalid version strings
  fail config validation. If a pin is outside a requested `Require-Bundle` or fragment-host range,
  pde warns and still uses the pin. For `Import-Package`, the pinned bundle must still export the
  requested package with an export version matching the import range.
- If `bundles[].classRoots` is omitted, `pde run/test/prepare-run` first infer roots from
  bundle `build.properties` `output..`, then fall back to `bin`. That is where `pde compile`
  writes classes, unless it runs with `--output-root`; then set `classRoots` to match.
- `pde compile` is the explicit ECJ-based compile step.
- `pde compile` honors each bundle's `.settings/org.eclipse.jdt.core.prefs` diagnostic
  configuration (problem severities, null analysis, task tags), so its warnings, infos, and
  errors match what Eclipse shows for that bundle; a problem configured as `error` fails the
  compile. Bundles with warnings or infos print one summary line each; `--warnings` prints the
  full text, and `--results-json` carries per-bundle `warningCount`/`infoCount` plus the raw
  compiler output. Language levels stay governed by the BREE and the prefs source/target keys,
  never by the diagnostic pass-through.
- Like Eclipse PDE's Plug-in Dependencies container, a bundle's compile classpath (`pde compile`,
  `pde ide-init idea --static-classpath`) also holds, with their dependencies: the bundles listed in
  `additional.bundles` of its `build.properties`, the target definition's `<implicitDependencies>`,
  and, when it uses JUnit Jupiter directly, the JUnit 5 runtime bundles (engine, launcher, JUnit 4).
  `pde run` and `pde test` don't add these.
- `pde jdtls-init` generates metadata only; it does not compile sources.
- `pde api-baseline check` reads workspace bundles from config and supports `--baseline-root` overrides.
- `target.apiBaselineRoot` is used by `pde api-baseline check` when `--baseline-root` is omitted.

## Related docs

- CLI command usage: `pde --help` (or `pde <command> --help`)
- JaCoCo coverage workflow: `docs/coverage.md`
- JDT LS/Eglot workflow: `docs/jdtls-eglot.md`
- JDT LS smoke tests: `docs/jdtls-smoke-tests.md`
