package cn.varsa.pde.launch

import cn.varsa.cli.core.CliArgs
import cn.varsa.cli.core.CliCommandGroup
import cn.varsa.cli.core.CliCommandLeaf
import cn.varsa.cli.core.CliMain
import cn.varsa.cli.core.CliMcpRegistrationConfig
import cn.varsa.cli.core.CliOption
import cn.varsa.cli.core.CliPositionalArg
import cn.varsa.cli.core.cliMcpToolsListText
import cn.varsa.pde.resolver.cli.compileMain
import cn.varsa.pde.resolver.cli.launchMain
import cn.varsa.pde.resolver.cli.prepareRunMain
import cn.varsa.pde.resolver.cli.workspaceSetupMain
import cn.varsa.pde.resolver.cli.jdtBuildMain
import pde.format.run as formatRun
import picocli.CommandLine
import io.modelcontextprotocol.kotlin.sdk.server.Server
import kotlin.system.exitProcess

private fun forwardToLaunch(commandName: String, vararg prefix: String): (Array<String>) -> Int = { args ->
  launchMain((prefix.toList() + args).toTypedArray(), commandName = commandName)
}

private val ideInitOptions = listOf(
  CliOption(listOf("--issue-dir"), "Issue directory containing pde.yaml and repos", takesValue = true, valueLabel = "String"),
  CliOption(listOf("--config"), "YAML launch configuration path", takesValue = true, valueLabel = "String")
)

private val ideInitPositionals = listOf(
  CliPositionalArg(0, "configPos", "YAML launch configuration (positional)", "0..1")
)

private val addTestPositionals = listOf(
  CliPositionalArg(0, "pluginName", "Test plugin name (bundle ID)", "1"),
  CliPositionalArg(1, "className", "Fully-qualified test class name", "1")
)

private val launchPositionals = listOf(
  CliPositionalArg(0, "configPos", "YAML launch configuration (positional)", "0..1"),
  CliPositionalArg(1, "launchPos", "Launch name (optional, from launches entry)", "0..1")
)

private val launchOptions = listOf(
  CliOption(listOf("--config"), "YAML launch configuration (supports launches/tests)", takesValue = true, valueLabel = "String"),
  CliOption(listOf("--log-level"), "Logging level (error|warn|info|debug|trace)", takesValue = true, valueLabel = "String"),
  CliOption(listOf("--log"), "Write launched PDE process stdout/stderr to a file", takesValue = true, valueLabel = "String"),
  CliOption(listOf("--verbose", "-v"), "Enable INFO logging"),
  CliOption(listOf("--debug"), "Enable JDWP for launch JVM"),
  CliOption(listOf("--osgiDebug"), "Enable OSGi debug output (-debug)"),
  CliOption(listOf("--clean"), "Launch with Eclipse -clean and rebuild OSGi framework state"),
  CliOption(listOf("--dry-run"), "Parse configuration only"),
  CliOption(listOf("--framework"), "Framework BSN", takesValue = true, valueLabel = "String", defaultValue = "org.eclipse.osgi"),
  CliOption(listOf("--output", "-o"), "Output directory for config.ini/bundles.info/dev.properties", takesValue = true, valueLabel = "String")
)

private val prepareRunOptions = listOf(
  CliOption(listOf("--config"), "YAML launch configuration", takesValue = true, valueLabel = "String"),
  CliOption(listOf("--output", "-o"), "Directory to write config.ini, dev.properties and bundles.info to (defaults to the launch's configDir)", takesValue = true, valueLabel = "String"),
  CliOption(listOf("--log-level"), "Logging level (error|warn|info|debug|trace)", takesValue = true, valueLabel = "String"),
  CliOption(listOf("--verbose", "-v"), "Enable INFO logging")
)

private val prepareRunPositionals = listOf(
  CliPositionalArg(0, "configPos", "YAML launch configuration (positional)", "0..1"),
  CliPositionalArg(1, "launchPos", "Launch name or 1-based index (default: the first launch)", "0..1")
)

private val testPositionals = listOf(
  CliPositionalArg(0, "testPos", "Test name/index, optionally with #<method> to run one test method (optional, repeatable; defaults to all configured tests)", "0..*")
)

private val testOptions = listOf(
  CliOption(listOf("--config"), "YAML launch configuration", takesValue = true, valueLabel = "String"),
  CliOption(listOf("--log-level"), "Logging level (error|warn|info|debug|trace)", takesValue = true, valueLabel = "String"),
  CliOption(listOf("--log"), "Write application stdout/stderr to log file", takesValue = true, valueLabel = "String"),
  CliOption(listOf("--verbose", "-v"), "Enable INFO logging"),
  CliOption(listOf("--debug"), "Enable DEBUG logging"),
  CliOption(listOf("--osgiDebug"), "Enable OSGi debug output (-debug)"),
  CliOption(listOf("--clean"), "Launch with Eclipse -clean and rebuild OSGi framework state"),
  CliOption(listOf("--listen-host"), "Host to bind", takesValue = true, valueLabel = "String", defaultValue = "127.0.0.1"),
  CliOption(listOf("--listen-port"), "Fixed port to bind", takesValue = true, valueLabel = "Int"),
  CliOption(listOf("--port-range"), "Inclusive port range start-end", takesValue = true, valueLabel = "String"),
  CliOption(listOf("--timeout"), "Seconds to wait for PDE connection", takesValue = true, valueLabel = "Int", defaultValue = "180"),
  CliOption(listOf("--report"), "Reporting sink (teamcity, junit-xml:/path)", takesValue = true, valueLabel = "String", arity = "1", repeatable = true),
  CliOption(listOf("--forward-log"), "Prefix and stream an existing log source (label=path)", takesValue = true, valueLabel = "String", arity = "1", repeatable = true),
  CliOption(listOf("--quiet"), "Suppress console test logs"),
  CliOption(listOf("--merged"), "Run compatible test entries in a single platform instance (overrides testStrategy)"),
  CliOption(listOf("--isolated"), "Run every test entry in its own platform instance (overrides testStrategy)"),
)

private val targetInstallPositionals = listOf(
  CliPositionalArg(0, "configPos", "YAML launch configuration (positional)", "0..1"),
  CliPositionalArg(1, "modePos", "Install mode: pass 'api-baseline' to provision the API baseline profile instead of the primary target", "0..1")
)

private val targetInstallOptions = listOf(
  CliOption(listOf("--config"), "YAML launch configuration", takesValue = true, valueLabel = "String"),
  CliOption(listOf("--launch"), "Installer launch name (defaults to 'install' if present)", takesValue = true, valueLabel = "String"),
  CliOption(listOf("--log-level"), "Logging level (error|warn|info|debug|trace)", takesValue = true, valueLabel = "String"),
  CliOption(listOf("--log"), "Write application stdout/stderr to log file", takesValue = true, valueLabel = "String"),
  CliOption(listOf("--copy-path"), "Copy installed profile path to the clipboard"),
  CliOption(listOf("--verbose", "-v"), "Enable INFO logging"),
  CliOption(listOf("--debug"), "Enable DEBUG logging"),
  CliOption(listOf("--baseline-root"), "Baseline source for 'api-baseline' install mode (target root, profile path, or .target file; defaults from target config)", takesValue = true, valueLabel = "String"),
  CliOption(listOf("--skip-reachability-check"), "Do not probe remote update sites before running p2")
)

private val targetMirrorPositionals = listOf(
  CliPositionalArg(0, "configPos", "YAML launch configuration (positional)", "0..1")
)

private val targetMirrorOptions = listOf(
  CliOption(listOf("--config"), "YAML launch configuration", takesValue = true, valueLabel = "String"),
  CliOption(listOf("--destination", "-d"), "Destination repository path or URI", takesValue = true, valueLabel = "String"),
  CliOption(listOf("--write-mode"), "Write mode (clean)", takesValue = true, valueLabel = "String"),
  CliOption(listOf("--metadata-only"), "Mirror metadata only"),
  CliOption(listOf("--artifacts-only"), "Mirror artifacts only"),
  CliOption(listOf("--skip-reachability-check"), "Do not probe remote update sites before running p2"),
  CliOption(listOf("--log-level"), "Logging level (error|warn|info|debug|trace)", takesValue = true, valueLabel = "String"),
  CliOption(listOf("--log"), "Write application stdout/stderr to log file", takesValue = true, valueLabel = "String"),
  CliOption(listOf("--verbose", "-v"), "Enable INFO logging"),
  CliOption(listOf("--debug"), "Enable DEBUG logging")
)

private val targetInspectPositionals = listOf(
  CliPositionalArg(0, "configPos", "YAML launch configuration (positional)", "0..1")
)

private val targetInspectProfileOptions = listOf(
  CliOption(listOf("--config"), "YAML launch configuration", takesValue = true, valueLabel = "String"),
  CliOption(listOf("--json"), "Emit JSON output")
)

private val targetInspectIusOptions = listOf(
  CliOption(listOf("--config"), "YAML launch configuration", takesValue = true, valueLabel = "String"),
  CliOption(listOf("--json"), "Emit JSON output"),
  CliOption(listOf("--list"), "Print bundle names only, one per line"),
  CliOption(listOf("--limit"), "Maximum number of IUs to print", takesValue = true, valueLabel = "Int", defaultValue = "200")
)

private val targetInspectDiffOptions = listOf(
  CliOption(listOf("--config"), "YAML launch configuration", takesValue = true, valueLabel = "String"),
  CliOption(listOf("--json"), "Emit JSON output")
)

private val targetInspectHealthOptions = listOf(
  CliOption(listOf("--config"), "YAML launch configuration", takesValue = true, valueLabel = "String"),
  CliOption(listOf("--json"), "Emit JSON output"),
  CliOption(listOf("--limit"), "Maximum number of health issues to print", takesValue = true, valueLabel = "Int", defaultValue = "100")
)

private val targetHealthOptions = targetInspectHealthOptions

private val targetRepairOptions = listOf(
  CliOption(listOf("--config"), "YAML launch configuration", takesValue = true, valueLabel = "String"),
  CliOption(listOf("--dry-run"), "Print repair actions without changing files")
)

private val targetRepairRefetchOptions = targetInstallOptions

private val targetRepairPositionals = listOf(
  CliPositionalArg(0, "configPos", "YAML launch configuration (positional)", "0..1")
)

private val targetInspectSnapshotsOptions = listOf(
  CliOption(listOf("--config"), "YAML launch configuration", takesValue = true, valueLabel = "String"),
  CliOption(listOf("--json"), "Emit JSON output")
)

private val compilePositionals = listOf(
  CliPositionalArg(0, "configPos", "YAML launch configuration (positional)", "0..1")
)

private val compileOptions = listOf(
  CliOption(listOf("--config"), "YAML launch configuration", takesValue = true, valueLabel = "String"),
  CliOption(listOf("--framework"), "Framework BSN", takesValue = true, valueLabel = "String", defaultValue = "org.eclipse.osgi"),
  CliOption(listOf("--json"), "Emit compile specs as JSON"),
  CliOption(listOf("--debug"), "Emit debug info (lines/vars/source)"),
  CliOption(listOf("--results-json"), "Write compile results to JSON file", takesValue = true, valueLabel = "String"),
  CliOption(listOf("--output-root"), "Override workspace bundle output dir (relative to module root, e.g., bin); pde run/prepare-run find the classes there only if the bundle sets matching classRoots in pde.yaml", takesValue = true, valueLabel = "String"),
  CliOption(listOf("--warnings"), "Print full compiler warning and info text (default: one summary line per bundle)")
)

// Mirrors the kotlinx-cli parser in workspaceSetupMain (core/pde-launch-engine Main.kt).
private val jdtWorkspaceInitOptions = listOf(
  CliOption(listOf("--config"), "YAML launch configuration", takesValue = true, valueLabel = "String"),
  CliOption(listOf("--workspace", "-w"), "Workspace bundle directory (repeatable)", takesValue = true, valueLabel = "String", arity = "1", repeatable = true),
  CliOption(listOf("--output-root"), "Output directory (default: .jdtls/workspace)", takesValue = true, valueLabel = "String"),
  CliOption(listOf("--data-dir"), "Workspace data directory for Eclipse projects (default: <output-root>/data)", takesValue = true, valueLabel = "String"),
  CliOption(listOf("--framework"), "Framework BSN", takesValue = true, valueLabel = "String", defaultValue = "org.eclipse.osgi")
)

// Mirrors the kotlinx-cli parser in jdtBuildMain (core/pde-launch-engine Main.kt).
private val jdtWorkspaceBuildOptions = listOf(
  CliOption(listOf("--data"), "Workspace data directory (default: <output-root>/data, matching 'pde jdt-workspace init')", takesValue = true, valueLabel = "String"),
  CliOption(listOf("--full"), "Force full rebuild"),
  CliOption(listOf("--clean-runtime"), "Rewrite the Equinox configuration of the pde runtime instead of reusing it"),
  CliOption(listOf("--output-root"), "Output directory (default: .jdtls/workspace)", takesValue = true, valueLabel = "String")
)

private val apiBaselineCheckPositionals = listOf(
  CliPositionalArg(0, "configPos", "Launch config YAML (auto-discovered if absent)", "0..1")
)

private val apiBaselineCheckOptions = listOf(
  CliOption(listOf("--config"), "Path to launch config YAML (auto-discovered from current directory if absent)", takesValue = true, valueLabel = "String"),
  CliOption(listOf("--log-level"), "Log level (trace, debug, info, warn, error)", takesValue = true, valueLabel = "String"),
  CliOption(listOf("--log"), "Write the analyzer launcher output log (one shared log for the whole batch invocation)", takesValue = true, valueLabel = "String"),
  CliOption(listOf("--verbose", "-v"), "Enable verbose logging"),
  CliOption(listOf("--debug"), "Enable debug logging"),
  CliOption(listOf("--baseline-root"), "Baseline source (target root, profile path, or .target file; defaults from target config)", takesValue = true, valueLabel = "String"),
  CliOption(listOf("--bundle"), "Analyze only the named workspace bundle BSN (repeatable; default: all workspace bundles)", takesValue = true, valueLabel = "String", arity = "1", repeatable = true),
  CliOption(listOf("--workspace-data"), "Path to workspace data directory from 'pde jdt-workspace init'; auto-detected at .jdtls/workspace/data, fails if absent (use --legacy to skip)", takesValue = true, valueLabel = "String"),
  CliOption(listOf("--legacy"), "Skip workspace-data / @since-tag detection; run the legacy binary-only analysis path"),
  CliOption(listOf("--no-sanity-check"), "Accept a result that looks degraded (many types 'no longer an API' plus most filters unused) instead of failing"),
  CliOption(listOf("--report"), "Write JSON problem report; with multiple bundles, written per-bundle to .api-baseline/reports/ (consumed by filters add-all-from-report / add-filter / prune). Unused .api_filters entries appear as category \"usage\" problems", takesValue = true, valueLabel = "String")
)

private val apiBaselineAddAllFromReportPositionals = listOf(
  CliPositionalArg(0, "reportPos", "Path to a report JSON; auto-inferred from .api-baseline/reports/ when absent", "0..1")
)

private val apiBaselineAddAllFromReportOptions = listOf(
  CliOption(listOf("--report"), "Path to a report JSON from 'pde api-baseline check'; auto-inferred from .api-baseline/reports/ when absent", takesValue = true, valueLabel = "String"),
  CliOption(listOf("--problem"), "Select a specific problemRef (repeatable; use --all to select everything)", takesValue = true, valueLabel = "String", arity = "1", repeatable = true),
  CliOption(listOf("--all"), "Select all problems; can still be narrowed with --bundle, --category, --severity"),
  CliOption(listOf("--bundle"), "Narrow selection to specific bundle BSNs (repeatable)", takesValue = true, valueLabel = "String", arity = "1", repeatable = true),
  CliOption(listOf("--category"), "Narrow selection to specific problem categories (repeatable, case-insensitive)", takesValue = true, valueLabel = "String", arity = "1", repeatable = true),
  CliOption(listOf("--severity"), "Narrow selection to specific severities (repeatable, case-insensitive)", takesValue = true, valueLabel = "String", arity = "1", repeatable = true),
  CliOption(listOf("--comment-template"), "Filter comment with {problemRef}, {bundleBsn}, {timestamp} placeholders", takesValue = true, valueLabel = "String"),
  CliOption(listOf("--allow-empty-selection"), "Exit 0 when selection yields no problems (default: exit 3)"),
  CliOption(listOf("--allow-missing-fields"), "Skip problems with missing required fields instead of failing"),
  CliOption(listOf("--dry-run"), "Print the filters that would be added or updated without writing .api_filters")
)

private val apiBaselineAddFilterPositionals = listOf(
  CliPositionalArg(0, "id", "problemRef from the report (e.g. P000001)", "1")
)

private val apiBaselineAddFilterOptions = listOf(
  CliOption(listOf("--report"), "Path to a report JSON from 'pde api-baseline check'; auto-inferred from .api-baseline/reports/ when absent", takesValue = true, valueLabel = "String"),
  CliOption(listOf("--comment-template"), "Filter comment with {problemRef}, {bundleBsn}, {timestamp} placeholders", takesValue = true, valueLabel = "String")
)

private val apiBaselineFiltersPrunePositionals = listOf(
  CliPositionalArg(0, "reportPos", "Path to a report JSON; auto-inferred from .api-baseline/reports/ when absent", "0..1")
)

private val apiBaselineFiltersPruneOptions = listOf(
  CliOption(listOf("--report"), "Path to a report JSON from 'pde api-baseline check'; auto-inferred from .api-baseline/reports/ when absent", takesValue = true, valueLabel = "String"),
  CliOption(listOf("--bundle"), "Narrow to specific bundle BSNs (repeatable)", takesValue = true, valueLabel = "String", arity = "1", repeatable = true),
  CliOption(listOf("--allow-empty-selection"), "Exit 0 when no unused filters are found (default: exit 3)"),
  CliOption(listOf("--dry-run"), "Print the filters that would be removed without writing .api_filters")
)

private val validateConfigPositionals = listOf(
  CliPositionalArg(0, "file", "YAML config file to validate", "1")
)

internal val pdeCommand = CliCommandGroup(
  name = "pde",
  description = "PDE tooling CLI",
  children = listOf(
    CliCommandGroup(
      name = "ide-init",
      description = "Generate IDE project files",
      children = listOf(
        CliCommandLeaf(
          name = "idea",
          description = "Generate IntelliJ project",
          handler = { args -> IjInit.main(args) },
          mixinStandardHelpOptions = true,
          options = ideInitOptions + CliOption(
            listOf("--static-classpath"),
            "Write the compile classpath that pde compile resolves (module dependencies, target bundles as project libraries with sources) into the module files, for IntelliJ without the PDE plugin"
          ),
          positionalArgs = ideInitPositionals
        ),
        CliCommandLeaf(
          name = "vscode",
          description = "Generate VS Code multi-root workspace (run 'pde lsp init' for JDT LS project files)",
          handler = { args -> VscodeInit.main(args) },
          mixinStandardHelpOptions = true,
          options = ideInitOptions + CliOption(
            listOf("--out"), "Destination .code-workspace file (defaults to <issue-dir>/pde.code-workspace)",
            takesValue = true, valueLabel = "String"
          ),
          positionalArgs = ideInitPositionals
        )
      )
    ),
    CliCommandLeaf(
      name = "init-config",
      description = "Generate pde.yaml for an issue workspace by detecting modified OSGi bundles from git diff (or all bundles with --all)",
      handler = { args -> InitConfig.main(args) },
      options = listOf(
        CliOption(listOf("--issue-dir"), "Issue directory containing git worktrees (defaults to cwd)", takesValue = true, valueLabel = "String"),
        CliOption(listOf("--base"), "Git base ref for diff (default: origin/master; ignored with --all)", takesValue = true, valueLabel = "String"),
        CliOption(listOf("--all"), "Include every OSGi bundle in each worktree without diffing"),
        CliOption(listOf("--dry-run"), "Print generated pde.yaml without writing it")
      ),
      positionalArgs = listOf(
        CliPositionalArg(0, "issueDir", "Issue directory (defaults to cwd)", "0..1")
      )
    ),
    CliCommandGroup(
      name = "lsp",
      description = "Java Language Server (JDT LS) integration",
      children = listOf(
        CliCommandLeaf(
          name = "init",
          description = "Generate JDT LS project files (.project/.classpath) for this workspace (needs the pde runtime, see 'pde runtimes')",
          handler = requiresPdeRuntime("pde lsp init") { args -> JdtlsInitCommand.main(args) }
        ),
        CliCommandLeaf(
          name = "run",
          description = "Generate metadata and launch JDT LS for this workspace (needs the pde runtime, see 'pde runtimes')",
          handler = requiresPdeRuntime("pde lsp run") { args -> LspRunCommand.main(args) }
        ),
        CliCommandLeaf(
          name = "ignore",
          description = "Git skip-worktree the .project/.classpath/.settings/*.prefs files rewritten by lsp init " +
            "(they are already tracked, not gitignored, so this hides local modifications instead)",
          handler = { args -> LspIgnoreCommand.main(args) }
        ),
        CliCommandLeaf(
          name = "unignore",
          description = "Undo 'pde lsp ignore': clear the git skip-worktree bit on those files",
          handler = { args -> LspIgnoreCommand.mainUndo(args) }
        )
      )
    ),
    CliCommandLeaf(
      name = "compile",
      description = "Compile PDE Java bundles",
      handler = { args -> compileMain(args, failureHint = ::fetchJarsCompileHint) },
      mixinStandardHelpOptions = true,
      options = compileOptions,
      positionalArgs = compilePositionals
    ),
    CliCommandGroup(
      name = "jdt-workspace",
      description = "Eclipse workspace management",
      children = listOf(
        CliCommandLeaf(
          name = "init",
          description = "Create Eclipse IProject/IJavaProject from resolver output (needs the pde runtime, see 'pde runtimes')",
          handler = requiresPdeRuntime("pde jdt-workspace init") { args -> workspaceSetupMain(args) },
          mixinStandardHelpOptions = true,
          options = jdtWorkspaceInitOptions,
          positionalArgs = compilePositionals
        ),
        CliCommandLeaf(
          name = "build",
          description = "Run incremental JDT compilation in an Equinox workspace (needs the pde runtime, see 'pde runtimes')",
          handler = requiresPdeRuntime("pde jdt-workspace build") { args -> jdtBuildMain(args) },
          mixinStandardHelpOptions = true,
          options = jdtWorkspaceBuildOptions
        )
      )
    ),
    CliCommandLeaf(
      name = "format",
      // Checks for the pde runtime itself: --eclipse-home or an explicit runtime archive replace it.
      description = "Format Java sources via Eclipse formatter (needs the pde runtime unless --eclipse-home is given, see 'pde runtimes')",
      handler = { args -> formatRun(args) }
    ),
    CliCommandLeaf(
      name = "add-test",
      description = "Append a test entry to launch config",
      handler = { args -> AddTestCommand.main(args) },
      mixinStandardHelpOptions = true,
      positionalArgs = addTestPositionals
    ),
    CliCommandLeaf(
      name = "fetch-jars",
      description = "Run 'mvn clean package' in every fetch-jars helper directory (fetch_jars, fetch_v422_jars, ...) under configured bundles",
      handler = { args -> FetchJarsCommand.main(args) },
      options = listOf(
        CliOption(listOf("--config"), "YAML launch configuration", takesValue = true, valueLabel = "String")
      )
    ),
    CliCommandLeaf(
      name = "run",
      description = "Run a launch config (alias of launch)",
      handler = forwardToLaunch("pde run"),
      mixinStandardHelpOptions = true,
      options = launchOptions,
      positionalArgs = launchPositionals
    ),
    CliCommandLeaf(
      name = "prepare-run",
      description = "Write a launch's config.ini, bundles.info and dev.properties to a directory without starting it",
      handler = { args -> prepareRunMain(args) },
      mixinStandardHelpOptions = true,
      options = prepareRunOptions,
      positionalArgs = prepareRunPositionals
    ),
    CliCommandLeaf(
      name = "launch",
      description = "Run a launch config (alias of run)",
      handler = forwardToLaunch("pde launch"),
      mixinStandardHelpOptions = true,
      options = launchOptions,
      positionalArgs = launchPositionals
    ),
    CliCommandGroup(
      name = "target",
      description = "Target platform commands (install, mirror, inspect)",
      children = listOf(
        CliCommandLeaf(
          name = "install",
          description = "Resolve/prepare target platform state",
          handler = forwardToLaunch("pde target install", "target", "install"),
          mixinStandardHelpOptions = true,
          options = targetInstallOptions,
          positionalArgs = targetInstallPositionals
        ),
        CliCommandLeaf(
          name = "mirror",
          description = "Mirror update sites from a .target definition",
          handler = forwardToLaunch("pde target mirror", "target", "mirror"),
          mixinStandardHelpOptions = true,
          options = targetMirrorOptions,
          positionalArgs = targetMirrorPositionals
        ),
        CliCommandLeaf(
          name = "health",
          description = "Run consistency checks for the configured bundle pool",
          handler = forwardToLaunch("pde target health", "target", "health"),
          mixinStandardHelpOptions = true,
          options = targetHealthOptions,
          positionalArgs = targetInspectPositionals
        ),
        CliCommandGroup(
          name = "repair",
          description = "Repair reusable target bundle-pool state",
          children = listOf(
            CliCommandLeaf(
              name = "re-fetch",
              description = "Re-run target install to fetch currently required artifacts",
              handler = forwardToLaunch("pde target repair re-fetch", "target", "repair", "re-fetch"),
              mixinStandardHelpOptions = true,
              options = targetRepairRefetchOptions,
              positionalArgs = targetRepairPositionals
            ),
            CliCommandLeaf(
              name = "quarantine",
              description = "Move cached features that pin missing bundles out of the pool",
              handler = forwardToLaunch("pde target repair quarantine", "target", "repair", "quarantine"),
              mixinStandardHelpOptions = true,
              options = targetRepairOptions,
              positionalArgs = targetRepairPositionals
            ),
            CliCommandLeaf(
              name = "rebuild-index",
              description = "Rebuild bundle-pool artifacts.xml from physical files",
              handler = forwardToLaunch("pde target repair rebuild-index", "target", "repair", "rebuild-index"),
              mixinStandardHelpOptions = true,
              options = targetRepairOptions,
              positionalArgs = targetRepairPositionals
            )
          )
        ),
        CliCommandGroup(
          name = "inspect",
          description = "Inspect target profile state and health",
          children = listOf(
            CliCommandLeaf(
              name = "profile",
              description = "Show profile location and bundle-pool basics",
              handler = forwardToLaunch("pde target inspect profile", "target", "inspect", "profile"),
              mixinStandardHelpOptions = true,
              options = targetInspectProfileOptions,
              positionalArgs = targetInspectPositionals
            ),
            CliCommandLeaf(
              name = "ius",
              description = "List installable units from latest profile snapshot",
              handler = forwardToLaunch("pde target inspect ius", "target", "inspect", "ius"),
              mixinStandardHelpOptions = true,
              options = targetInspectIusOptions,
              positionalArgs = targetInspectPositionals
            ),
            CliCommandLeaf(
              name = "diff",
              description = "Diff auto-selected latest/previous snapshots (use `inspect snapshots` to view)",
              handler = forwardToLaunch("pde target inspect diff", "target", "inspect", "diff"),
              mixinStandardHelpOptions = true,
              options = targetInspectDiffOptions,
              positionalArgs = targetInspectPositionals
            ),
            CliCommandLeaf(
              name = "health",
              description = "Run consistency checks for profile and bundle pool",
              handler = forwardToLaunch("pde target inspect health", "target", "inspect", "health"),
              mixinStandardHelpOptions = true,
              options = targetInspectHealthOptions,
              positionalArgs = targetInspectPositionals
            ),
            CliCommandLeaf(
              name = "snapshots",
              description = "List available profile snapshots",
              handler = forwardToLaunch("pde target inspect snapshots", "target", "inspect", "snapshots"),
              mixinStandardHelpOptions = true,
              options = targetInspectSnapshotsOptions,
              positionalArgs = targetInspectPositionals
            )
          )
        )
      )
    ),
    RuntimesCommand.commandGroup,
    CliCommandLeaf(
      name = "test",
      description = "Run PDE test launch",
      handler = forwardToLaunch("pde test", "test"),
      mixinStandardHelpOptions = true,
      options = testOptions,
      positionalArgs = testPositionals
    ),
    CliCommandGroup(
      name = "api-baseline",
      description = "API baseline compatibility analysis and filter management",
      children = listOf(
        CliCommandLeaf(
          name = "check",
          description = "Run API compatibility analysis against the baseline target (needs the pde runtime, see 'pde runtimes')",
          handler = requiresPdeRuntime("pde api-baseline check", forwardToLaunch("pde api-baseline check", "api-baseline", "check")),
          mixinStandardHelpOptions = true,
          options = apiBaselineCheckOptions,
          positionalArgs = apiBaselineCheckPositionals
        ),
        CliCommandGroup(
          name = "filters",
          description = "Manage .settings/.api_filters entries",
          children = listOf(
            CliCommandLeaf(
              name = "add-all-from-report",
              description = "Add .api_filters entries for problems in api-baseline check report(s)",
              handler = forwardToLaunch(
                "pde api-baseline filters add-all-from-report",
                "api-baseline", "filters", "add-all-from-report"
              ),
              mixinStandardHelpOptions = true,
              options = apiBaselineAddAllFromReportOptions,
              positionalArgs = apiBaselineAddAllFromReportPositionals
            ),
            CliCommandLeaf(
              name = "add-filter",
              description = "Add a .api_filters entry for a specific problem reference",
              handler = forwardToLaunch(
                "pde api-baseline filters add-filter",
                "api-baseline", "filters", "add-filter"
              ),
              mixinStandardHelpOptions = true,
              options = apiBaselineAddFilterOptions,
              positionalArgs = apiBaselineAddFilterPositionals
            ),
            CliCommandLeaf(
              name = "prune",
              description = "Remove .api_filters entries reported as UNUSED_PROBLEM_FILTERS (category \"usage\" in the check report; inspect the report to preview)",
              handler = forwardToLaunch(
                "pde api-baseline filters prune",
                "api-baseline", "filters", "prune"
              ),
              mixinStandardHelpOptions = true,
              options = apiBaselineFiltersPruneOptions,
              positionalArgs = apiBaselineFiltersPrunePositionals
            )
          )
        )
      )
    ),
    CliCommandLeaf(
      name = "validate-config",
      description = "Validate a pde YAML config against the schema",
      handler = { args -> ValidateConfigCommand.main(args) },
      mixinStandardHelpOptions = true,
      positionalArgs = validateConfigPositionals
    ),
    CliCommandLeaf(
      name = "schema",
      description = "print the full path to the config file schema",
      handler = { args -> SchemaCommand.main(args) }
    ),
    CliCommandGroup(
      name = "mcp",
      description = pdeMcpHelpText(),
      handler = {
        runPdeMcpServer()
        0
      },
      mixinStandardHelpOptions = true,
      children = listOf(
        CliCommandGroup(
          name = "tools",
          description = "Inspect PDE MCP tools",
          children = listOf(
            CliCommandLeaf(
              name = "list",
              description = "List implemented MCP tools and parameters",
              handler = { args ->
                CliArgs.requireArgCount(args, 0, "pde mcp tools list")
                println(pdeMcpWorkflowCommand.cliMcpToolsListText())
                0
              },
              mixinStandardHelpOptions = true
            )
          )
        )
      )
    )
  )
)

private fun pdeMcpHelpText(): String = """
  Run MCP server over stdin/stdout exposing PDE workflow tools.

  Use `pde mcp tools list` to inspect available MCP tools and their parameters.

  Opencode example:
  {
    "mcp": {
      "pde": {
        "type": "local",
        "command": ["/path/to/pde", "mcp"],
        "cwd": "/path/to/workspace",
        "enabled": true
      }
    }
  }
""".trimIndent()

private val topLevelHelpArgs = setOf("--help", "-h")
private val topLevelVersionArgs = setOf("--version", "-V")

internal fun runPde(args: Array<String>): Int {
  if (args.isEmpty() || (args.size == 1 && args[0] in topLevelHelpArgs)) {
    println(pdeCommandTreeHelpText(pdeCommand))
    return 0
  }
  if (args.size == 1 && args[0] in topLevelVersionArgs) {
    println("pde version ${detectedVersion()}")
    return 0
  }
  return CliMain.run(createPdeCommandLine(), args)
}

fun main(args: Array<String>) {
  exitProcess(runPde(args))
}

internal fun createPdeCommandLine(): CommandLine = CliMain.createCommandLine(pdeCommand)

fun Server.registerPdeTools(config: CliMcpRegistrationConfig = CliMcpRegistrationConfig()) {
  this.registerPdeWorkflowTools(config)
}
