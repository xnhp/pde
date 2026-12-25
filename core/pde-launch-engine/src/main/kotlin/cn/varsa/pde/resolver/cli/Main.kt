package cn.varsa.pde.resolver.cli

import cn.varsa.cli.core.CliStyle
import cn.varsa.cli.core.ColorMode
import cn.varsa.pde.remoterunner.CompositeRemoteTestListener
import cn.varsa.pde.remoterunner.JUnitXmlReporter
import cn.varsa.pde.remoterunner.LoggingRemoteTestListener
import cn.varsa.pde.remoterunner.PortAllocator
import cn.varsa.pde.remoterunner.RecordingRemoteTestListener
import cn.varsa.pde.remoterunner.RemoteTestListener
import cn.varsa.pde.remoterunner.RemoteTestProcessor
import cn.varsa.pde.remoterunner.RemoteTestResult
import cn.varsa.pde.remoterunner.RemoteTestSummary
import cn.varsa.pde.remoterunner.ReportTarget
import cn.varsa.pde.remoterunner.RunnerAnnouncement
import cn.varsa.pde.remoterunner.TeamCityRemoteTestListener
import cn.varsa.pde.remoterunner.parseForwardSpec
import cn.varsa.pde.remoterunner.parsePortRange
import cn.varsa.pde.remoterunner.parseReportTarget
import cn.varsa.pde.remoterunner.startForwarders
import cn.varsa.pde.resolver.algo.ClasspathExtras
import cn.varsa.pde.resolver.algo.ResolveOptions
import cn.varsa.pde.resolver.algo.WorkspaceBundleDescriptor
import cn.varsa.pde.resolver.api.AnalyzerBundleArtifact
import cn.varsa.pde.resolver.api.ApiAnalysisFailureSummaryJson
import cn.varsa.pde.resolver.api.BatchApiAnalyzerInput
import cn.varsa.pde.resolver.api.BatchApiAnalyzerInputJson
import cn.varsa.pde.resolver.api.CurrentBundleInfo
import cn.varsa.pde.resolver.api.artifact.AnalyzerArtifactDiagnostic
import cn.varsa.pde.resolver.api.artifact.AnalyzerArtifactDiagnosticSeverity
import cn.varsa.pde.resolver.api.artifact.AnalyzerArtifactMaterializer
import cn.varsa.pde.resolver.api.artifact.AnalyzerArtifactMaterializerInput
import cn.varsa.pde.resolver.api.artifact.AnalyzerArtifactMaterializerOptions
import cn.varsa.pde.resolver.index.TargetPlatformCache
import cn.varsa.pde.resolver.index.TargetPlatformIndex
import cn.varsa.pde.resolver.index.ResolvedBundle as TargetResolvedBundle
import cn.varsa.pde.resolver.index.findProfileFile
import cn.varsa.pde.resolver.index.getBundlePoolPath
import cn.varsa.pde.resolver.launch.*
import cn.varsa.pde.resolver.manifest.BundleManifest
import cn.varsa.pde.resolver.manifest.fragmentHostAndVersionRange
import cn.varsa.pde.resolver.manifest.importedPackageAndVersion
import cn.varsa.pde.resolver.manifest.requireCapabilityClauses
import cn.varsa.pde.resolver.manifest.requiredBundleAndVersion
import cn.varsa.pde.resolver.compile.BundleCompileResult
import cn.varsa.pde.resolver.compile.CompileExecutor
import cn.varsa.pde.resolver.compile.CompileService
import cn.varsa.pde.resolver.compile.CompileSpec
import cn.varsa.pde.resolver.cli.config.LaunchConfig
import cn.varsa.pde.resolver.cli.config.LaunchConfigContext
import cn.varsa.pde.resolver.cli.config.LaunchConfigLoader
import cn.varsa.pde.resolver.cli.config.DEFAULT_STARTUP_LEVELS
import cn.varsa.pde.resolver.cli.config.defaultStartupLevelsForTarget
import cn.varsa.pde.resolver.cli.config.LaunchLayout
import cn.varsa.pde.resolver.cli.config.LaunchLayoutResolver
import cn.varsa.pde.resolver.cli.config.TargetDefinitionStartupParser
import cn.varsa.pde.resolver.cli.config.TargetFileParser
import cn.varsa.pde.resolver.cli.config.TargetLaunchArgs
import cn.varsa.pde.resolver.cli.config.TestEntry
import cn.varsa.pde.resolver.cli.config.WorkspaceModuleResolver
import kotlinx.cli.ArgParser
import kotlinx.cli.ArgType
import kotlinx.cli.default
import kotlinx.cli.multiple
import kotlinx.cli.optional
import kotlinx.cli.required
import com.fasterxml.jackson.databind.ObjectMapper
import com.fasterxml.jackson.module.kotlin.KotlinModule
import java.awt.GraphicsEnvironment
import java.awt.Toolkit
import java.awt.datatransfer.StringSelection
import java.io.File
import java.net.URI
import java.net.SocketTimeoutException
import java.nio.charset.StandardCharsets
import java.nio.file.Files
import java.nio.file.Path
import java.nio.file.Paths
import java.time.Instant
import java.util.Comparator
import java.util.Locale
import java.util.Properties
import java.util.jar.Manifest
import java.util.zip.ZipFile
import java.util.zip.GZIPInputStream
import java.util.logging.Formatter
import java.util.logging.Level
import java.util.logging.LogRecord
import java.util.logging.Logger
import cn.varsa.pde.remoterunner.ConsoleTags
import javax.xml.stream.XMLInputFactory
import javax.xml.stream.XMLStreamConstants
import kotlin.io.path.inputStream
import kotlin.system.exitProcess
import cn.varsa.pde.resolver.workspace.WorkspaceBundleLoader
import cn.varsa.pde.resolver.workspace.WorkspaceDefaults
import cn.varsa.pde.resolver.workspace.WorkspaceModuleException
import cn.varsa.pde.resolver.workspace.WorkspaceProjectNames
import cn.varsa.pde.resolver.workspace.WorkspaceSetupInput
import cn.varsa.pde.resolver.workspace.WorkspaceSetupInputJson
import cn.varsa.pde.resolver.workspace.JdtBuildInput
import cn.varsa.pde.resolver.workspace.JdtBuildInputJson
import cn.varsa.pde.resolver.workspace.toWorkspaceProjectSpec
import cn.varsa.pde.resolver.launch.RuntimeLayoutWriter
import org.osgi.framework.FrameworkUtil
import org.osgi.framework.Version
import org.osgi.framework.VersionRange

internal const val PDE_JUNIT_PLUGIN_TEST_APPLICATION = "org.eclipse.pde.junit.runtime.coretestapplication"
private const val CRAC_CHECKPOINT_EXIT_CODE = 137
private const val CRAC_CHECKPOINT_ARG_PREFIX = "-XX:CRaCCheckpointTo="
// Exit codes with which an Eclipse application asks its launcher to start it again
// (`IApplication.EXIT_RESTART` and `IApplication.EXIT_RELAUNCH`).
internal const val ECLIPSE_EXIT_RESTART = 23
internal const val ECLIPSE_EXIT_RELAUNCH = 24
internal const val API_BASELINE_PROFILE_ID = "api-baseline-profile"
internal const val P2_METADATA_MIRROR_APPLICATION = "org.eclipse.equinox.p2.metadata.repository.mirrorApplication"
internal const val P2_ARTIFACT_MIRROR_APPLICATION = "org.eclipse.equinox.p2.artifact.repository.mirrorApplication"
internal const val DEFAULT_TEST_DEBUG_PORT = 5005
internal const val DEFAULT_WORKSPACE_OUTPUT_ROOT = ".jdtls/workspace"
private const val TARGET_INSTALLER_LAUNCHER_JAR = "target-installer-launcher.jar"
/** Installer-side switch (see target-installer Arguments.java) that turns on live per-artifact progress output. */
internal const val TARGET_INSTALLER_INTERACTIVE_FLAG = "-interactive"
private const val TARGET_INSTALLER_OVERRIDE_PROPERTY = "pde.targetInstaller"
private val jsonMapper = ObjectMapper().registerModule(KotlinModule.Builder().build())
private val logger: Logger = Logger.getLogger("pde-launch-engine")

internal data class TargetInstallInputs(
  val profileId: String,
  val p2Path: Path,
  val targetDefinition: Path,
  val installRoot: Path,
  val bundlePool: Path,
  val installerJar: Path,
  val includeConfigurePhase: Boolean,
  /** `<repository location>` entries of the .target file, verbatim - the URLs the installer JVM will download from. */
  val repositories: List<URI> = emptyList()
) {
  fun installerArgs(): List<String> = buildTargetInstallerArgs(
    profileId = profileId,
    p2Path = p2Path,
    targetDefinition = targetDefinition,
    installPath = installRoot,
    bundlePool = bundlePool,
    includeConfigurePhase = includeConfigurePhase
  )
}

private fun createFormatter(useColor: Boolean) = object : Formatter() {
  override fun format(record: LogRecord): String {
    val message = formatMessage(record)
    val builder = StringBuilder()
    builder.append(logPrefix(record.level, useColor)).append(' ').append(message).append('\n')
    record.thrown?.let { thrown ->
      val writer = java.io.StringWriter()
      val printer = java.io.PrintWriter(writer)
      thrown.printStackTrace(printer)
      printer.flush()
      builder.append(writer.toString())
    }
    return builder.toString()
  }
}
private fun logPrefix(level: Level, useColor: Boolean): String {
  val value = level.intValue()
  return when {
    value >= Level.SEVERE.intValue() -> ConsoleTags.error(useColor)
    value >= Level.WARNING.intValue() -> ConsoleTags.warn(useColor)
    value >= Level.INFO.intValue() -> ConsoleTags.info(useColor)
    value >= Level.FINE.intValue() -> ConsoleTags.debug(useColor)
    else -> ConsoleTags.trace(useColor)
  }
}
private fun configureLogging(level: Level, useColor: Boolean) {
  logger.level = level
  val root = Logger.getLogger("")
  root.level = level
  val formatter = createFormatter(useColor)
  root.handlers?.forEach { handler ->
    root.removeHandler(handler)
  }
  val handler = object : java.util.logging.StreamHandler(System.err, formatter) {
    override fun publish(record: LogRecord) {
      super.publish(record)
      flush()
    }

    override fun close() {
      flush()
    }
  }.apply {
    this.level = level
  }
  root.addHandler(handler)
}
private fun parseLogLevel(value: String?): Level = when (value?.lowercase()) {
  "error", "severe" -> Level.SEVERE
  "warn", "warning" -> Level.WARNING
  "info" -> Level.INFO
  "debug", "fine" -> Level.FINE
  "trace", "finest" -> Level.FINEST
  else -> Level.WARNING
}
private fun resolveLogLevel(logLevel: String?, verbose: Boolean, debug: Boolean): Level = when {
  logLevel != null -> parseLogLevel(logLevel)
  debug -> Level.FINE
  verbose -> Level.INFO
  else -> Level.WARNING
}
private fun shouldUseColor(noColor: Boolean = false): Boolean = !noColor && System.console() != null
fun maturityTag(label: String): String = CliStyle.maturityTag(label, CliStyle.useColor(ColorMode.AUTO))
internal val launchOptionsRequiringValue = setOf(
  "--config",
  "--log",
  "--target-root",
  "-t",
  "--workspace",
  "-w",
  "--dev-prop",
  "--product",
  "--application",
  "--splash",
  "--framework",
  "--output",
  "--launch"
)
internal val prepareRunOptionsRequiringValue = setOf(
  "--config",
  "--log-level",
  "--output",
  "-o"
)
internal val testOptionsRequiringValue = setOf(
  "--config",
  "--log",
  "--listen-host",
  "--listen-port",
  "--port-range",
  "--timeout",
  "--report",
  "--forward-log"
)
internal val compileOptionsRequiringValue = setOf(
  "--config",
  "--workspace",
  "-w",
  "--framework",
  "--results-json",
  "--output-root"
)
internal val apiBaselineOptionsRequiringValue = setOf(
  "--config",
  "--log",
  "--baseline-root",
  "--bundle",
  "--report",
  "--workspace-data"
)
internal val targetMirrorOptionsRequiringValue = setOf(
  "--config",
  "--log",
  "--destination",
  "--write-mode",
  "-d"
)
internal val targetInspectOptionsRequiringValue = setOf(
  "--config",
  "--limit"
)
internal val targetRepairOptionsRequiringValue = setOf(
  "--config",
  "--limit",
  "--log",
  "--log-level",
  "--launch"
)

fun looksLikeYamlFile(arg: String): Boolean {
  val lower = arg.lowercase()
  return lower.endsWith(".yaml") || lower.endsWith(".yml")
}

internal fun normalizeArgsWithImplicitConfig(
  rawArgs: Array<String>,
  optionsRequiringValue: Set<String>
): Array<String> {
  if (rawArgs.any { it == "--config" || it.startsWith("--config=") }) return rawArgs

  var skipNext = false
  rawArgs.forEachIndexed { index, arg ->
    if (skipNext) {
      skipNext = false
      return@forEachIndexed
    }

    if (arg.startsWith("-")) {
      val optionName = arg.substringBefore('=')
      if (optionsRequiringValue.contains(optionName) && !arg.contains('=')) {
        skipNext = true
      }
      return@forEachIndexed
    }

    if (looksLikeYamlFile(arg)) {
      val normalized = rawArgs.toMutableList()
      normalized.add(index, "--config")
      return normalized.toTypedArray()
    }
  }

  return rawArgs
}

internal data class NormalizedTestArgs(
  val parserArgs: Array<String>,
  val requestedTests: List<String>
)

internal fun normalizeTestArgs(rawArgs: Array<String>): NormalizedTestArgs {
  val hasExplicitConfig = rawArgs.any { it == "--config" || it.startsWith("--config=") }
  val parserTokens = mutableListOf<String>()
  val requestedTests = mutableListOf<String>()

  var index = 0
  while (index < rawArgs.size) {
    val arg = rawArgs[index]
    if (arg.startsWith("-")) {
      parserTokens += arg
      val optionName = arg.substringBefore('=')
      if (testOptionsRequiringValue.contains(optionName) && !arg.contains('=') && index + 1 < rawArgs.size) {
        parserTokens += rawArgs[index + 1]
        index += 2
      } else {
        index += 1
      }
      continue
    }

    if (!hasExplicitConfig && parserTokens.isEmpty() && looksLikeYamlFile(arg)) {
      parserTokens += arg
    } else {
      requestedTests += arg
    }
    index += 1
  }

  return NormalizedTestArgs(
    parserArgs = parserTokens.toTypedArray(),
    requestedTests = requestedTests
  )
}

internal fun inferTestConfigFile(configFileOpt: String?, normalizedTestArgs: NormalizedTestArgs): String? =
  configFileOpt ?: normalizedTestArgs.parserArgs.firstOrNull()?.takeIf(::looksLikeYamlFile)

data class PreparedLaunch(
  val command: List<String>,
  val planResult: LaunchPlanner.PlanResult,
  val layout: LaunchLayout
)

private fun logCommand(command: List<String>) {
  if (logger.isLoggable(Level.INFO)) {
    logger.log(Level.INFO, "Executing: {0}", command.joinToString(" "))
  }
}

internal fun resolveJavaBin(env: Map<String, String> = emptyMap()): String {
  val javaExecutable = if (System.getProperty("os.name").lowercase(Locale.ROOT).contains("windows")) "java.exe" else "java"
  val javaHome = env["JAVA_HOME"] ?: System.getenv("JAVA_HOME")
  return javaHome?.let { Path.of(it, "bin", javaExecutable).toString() } ?: javaExecutable
}

private fun buildCompilePlanForWarning(
  context: LaunchConfigContext,
  targetIndex: cn.varsa.pde.resolver.index.TargetPlatformIndex,
  workspaceInputs: cn.varsa.pde.resolver.launch.WorkspaceInputs
): LaunchPlanner.PlanResult {
  val extraBundles = configuredExtraBundles(context)
  logActiveExtraBundles(extraBundles)
  val pinnedVersions = configuredPinnedVersions(context)
  val hasWorkspaceModules = workspaceInputs.descriptors.isNotEmpty()
  val workspaceEntries = if (hasWorkspaceModules) {
    workspaceInputs.descriptors
  } else {
    listOfNotNull(syntheticEntry(context, targetIndex))
  }
  val env = LaunchEnvironment(
    targetIndex = targetIndex,
    workspaceEntries = workspaceEntries,
    resolverOptions = ResolveOptions(
      whitelistPrefixes = emptySet(),
      preferWorkspace = hasWorkspaceModules,
      includeHostsForFragments = true,
      pinnedVersions = pinnedVersions,
      extraBundles = extraBundles
    ),
    autoStartBundles = emptyMap(),
    startupLevels = emptyMap(),
    devProperties = emptyMap()
  )
  val options = LauncherOptions(frameworkBSN = "org.eclipse.osgi", autoStartDefault = false)
  return LaunchPlanner.build(env, options)
}

fun launchMain(args: Array<String>, commandName: String = "pde run"): Int {
  if (args.isNotEmpty() && args[0] == "target") {
    val subcommand = args.getOrNull(1)
    when {
      subcommand == null || subcommand == "-h" || subcommand == "--help" || subcommand == "help" -> {
        printTargetHelp()
        return 0
      }
      subcommand == "install" -> {
        val installArgs = args.drop(2)
        val exit = if (installArgs.firstOrNull() == "api-baseline") {
          targetInstallApiBaselineMain(installArgs.drop(1).toTypedArray())
        } else {
          targetMain(installArgs.toTypedArray())
        }
        return exit
      }
      subcommand == "mirror" -> {
        val exit = targetMirrorMain(args.drop(2).toTypedArray())
        return exit
      }
      subcommand == "health" -> return targetHealthMain(args.drop(2).toTypedArray())
      subcommand == "repair" -> {
        val repairSubcommand = args.getOrNull(2)
        when {
          repairSubcommand == null || repairSubcommand == "-h" || repairSubcommand == "--help" || repairSubcommand == "help" -> {
            printTargetRepairHelp()
            return 0
          }
          repairSubcommand == "re-fetch" -> return targetRepairRefetchMain(args.drop(3).toTypedArray())
          repairSubcommand == "quarantine" -> return targetRepairQuarantineMain(args.drop(3).toTypedArray())
          repairSubcommand == "rebuild-index" -> return targetRepairRebuildIndexMain(args.drop(3).toTypedArray())
          else -> {
            logger.severe("Unknown target repair subcommand '$repairSubcommand'. Use 'pde target repair --help'.")
            return 2
          }
        }
      }
      subcommand == "inspect" -> {
        val inspectSubcommand = args.getOrNull(2)
        when {
          inspectSubcommand == null || inspectSubcommand == "-h" || inspectSubcommand == "--help" || inspectSubcommand == "help" -> {
            printTargetInspectHelp()
            return 0
          }
          inspectSubcommand == "profile" -> return targetInspectProfileMain(args.drop(3).toTypedArray())
          inspectSubcommand == "ius" -> return targetInspectIusMain(args.drop(3).toTypedArray())
          inspectSubcommand == "diff" -> return targetInspectDiffMain(args.drop(3).toTypedArray())
          inspectSubcommand == "health" -> return targetInspectHealthMain(args.drop(3).toTypedArray())
          inspectSubcommand == "snapshots" -> return targetInspectSnapshotsMain(args.drop(3).toTypedArray())
          else -> {
            logger.severe("Unknown target inspect subcommand '$inspectSubcommand'. Use 'pde target inspect --help'.")
            return 2
          }
        }
      }
      else -> {
        logger.severe("Unknown target subcommand '$subcommand'. Use 'pde target --help'.")
        return 2
      }
    }
  }
  if (args.isNotEmpty() && args[0] == "test") {
    val exit = testMain(args.drop(1).toTypedArray())
    return exit
  }
  if (args.isNotEmpty() && args[0] == "api-baseline") {
    val subcommand = args.getOrNull(1)
    val exit = when (subcommand) {
      null -> apiBaselineCheckMain(emptyArray())
      "-h", "--help", "help" -> {
        printApiBaselineHelp()
        0
      }
      "check" -> apiBaselineCheckMain(args.drop(2).toTypedArray())
      "filters" -> {
        val filtersSubcommand = args.getOrNull(2)
        when (filtersSubcommand) {
          null, "-h", "--help", "help" -> {
            printApiBaselineFiltersHelp()
            0
          }
          "add-all-from-report" -> apiBaselineFiltersAddAllFromReportMain(args.drop(3).toTypedArray())
          "add-filter" -> apiBaselineFiltersAddFilterMain(args.drop(3).toTypedArray())
          "prune" -> apiBaselineFiltersPruneMain(args.drop(3).toTypedArray())
          else -> {
            logger.severe("Unknown api-baseline filters subcommand '$filtersSubcommand'. Use 'pde api-baseline filters --help'.")
            2
          }
        }
      }
      else -> apiBaselineCheckMain(args.drop(1).toTypedArray())
    }
    return exit
  }
  val normalizedArgs = normalizeArgsWithImplicitConfig(args, launchOptionsRequiringValue)

  val parser = ArgParser("$commandName ${maturityTag("usable")}")
  val configFileOpt by parser.option(
    ArgType.String,
    fullName = "config",
    description = "YAML launch configuration (supports launches/tests, target.extraBundles, and target.pinnedVersions)"
  )
  val logLevelOpt by parser.option(
    ArgType.String,
    fullName = "log-level",
    description = "Logging level (error|warn|info|debug|trace)"
  )
  val logFileOpt by parser.option(
    ArgType.String,
    fullName = "log",
    description = "Write launched PDE process stdout/stderr to a file"
  )
  val verbose by parser.option(
    ArgType.Boolean,
    fullName = "verbose",
    shortName = "v",
    description = "Enable INFO logging"
  ).default(false)
  val debug by parser.option(
    ArgType.Boolean,
    fullName = "debug",
    description = "Enable JDWP for launch JVM"
  ).default(false)
  val osgiDebug by parser.option(
    ArgType.Boolean,
    fullName = "osgiDebug",
    description = "Enable OSGi debug output (-debug)"
  ).default(false)
  val clean by parser.option(
    ArgType.Boolean,
    fullName = "clean",
    description = "Launch with Eclipse -clean and rebuild OSGi framework state"
  ).default(false)
  val configPos by parser.argument(
    ArgType.String,
    description = "YAML launch configuration (positional)"
  ).optional()
  val launchPos by parser.argument(
    ArgType.String,
    description = "Launch name (optional, from launches entry)"
  ).optional()
  val dryRun by parser.option(ArgType.Boolean, fullName = "dry-run", description = "Parse configuration only").default(false)
  val targetRoots by parser.option(ArgType.String, fullName = "target-root", shortName = "t", description = "Target root (repeatable)").multiple()
  val workspaceRoots by parser.option(ArgType.String, fullName = "workspace", shortName = "w", description = "Workspace bundle directory (repeatable)").multiple()
  val devPropsOpt by parser.option(ArgType.String, fullName = "dev-prop", description = "Dev properties entry in form bsn=path1,path2").multiple()
  val product by parser.option(ArgType.String, fullName = "product")
  val application by parser.option(ArgType.String, fullName = "application")
  val splash by parser.option(ArgType.String, fullName = "splash")
  val framework by parser.option(ArgType.String, fullName = "framework", description = "Framework BSN").default("org.eclipse.osgi")
  val outputDirOpt by parser.option(ArgType.String, fullName = "output", shortName = "o", description = "Output directory for config.ini/bundles.info/dev.properties")

  parser.parse(normalizedArgs)
  configureLogging(resolveLogLevel(logLevelOpt, verbose, false), shouldUseColor())

  val configPosValue = configPos
  val configFile = configFileOpt ?: configPosValue?.takeIf { looksLikeYamlFile(it) }
  val launchName = when {
    configPosValue != null && !looksLikeYamlFile(configPosValue) -> configPosValue
    launchPos != null -> launchPos
    else -> null
  }

  val discoveredConfig = configFile?.let { Paths.get(it) } ?: discoverConfigFile()

  if (discoveredConfig != null) {
    if (configFile == null) {
      logger.info("Discovered launch config in ${discoveredConfig.toAbsolutePath()} and will use it.")
    }
    val configContext = LaunchConfigLoader.load(discoveredConfig).copy(clean = clean)
    val selected = selectLaunchConfig(configContext, launchName, debug)
    if (selected == null) return 2
    val osgiContext = applyOsgiDebug(selected, osgiDebug)
    val targetDefinition = resolveTargetDefinition(osgiContext)
    val targetArgs = resolveTargetArgs(osgiContext, targetDefinition)
    val profilePath = resolveProfilePath(osgiContext)
    describeConfig(osgiContext, targetDefinition, profilePath, targetArgs)
    if (dryRun) {
      logger.info("Dry run: validation only. Exiting.")
      return 0
    }
    val logFile = logFileOpt?.let { Paths.get(it) }
    executeLaunch(osgiContext, targetArgs, showLogPathWhenDebugging = debug, logFile = logFile)
    return 0
  }

  if (targetRoots.isEmpty()) {
    logger.severe("${Prerequisites.noLaunchConfig()} (A legacy launch without a config takes --target-root.)")
    return 2
  }

  val targetPaths = targetRoots.map { Paths.get(it) }
  val targetIndex = TargetPlatformCache.buildWithCache(targetPaths)

  val workspaceDescriptors = workspaceRoots.map { loadWorkspaceDescriptor(it) }
  val devProps = parseDevProperties(devPropsOpt)

  val environment = LaunchEnvironment(
    targetIndex = targetIndex,
    workspaceEntries = workspaceDescriptors,
    devProperties = devProps
  )
  val options = LauncherOptions(
    product = product,
    application = application,
    splashBSN = splash,
    frameworkBSN = framework,
    autoStartDefault = false
  )

  val planResult = LaunchPlanner.build(environment, options)
  val outDir = outputDirOpt?.let { Paths.get(it) }
  if (outDir != null) {
    writeOutputs(outDir, planResult.plan, planResult.context, options)
    logger.info("Wrote config.ini, bundles.info, dev.properties under $outDir")
  } else {
    logger.info("Framework: ${planResult.plan.framework?.bsn ?: "<none>"}; bundles=${planResult.plan.bundles.size}")
  }
  return 0
}

/**
 * `pde prepare-run`: writes the selected launch's config.ini, bundles.info and dev.properties into a directory
 * and starts nothing. It is for a launcher other than `pde run`, which points the runtime at that directory
 * (e.g. `-configuration <dir>`). The files are the ones `pde run` writes for the same launch; since such a
 * launcher passes no `-dev` argument, config.ini also carries `osgi.dev`.
 */
fun prepareRunMain(args: Array<String>): Int {
  val normalizedArgs = normalizeArgsWithImplicitConfig(args, prepareRunOptionsRequiringValue)
  val parser = ArgParser("pde prepare-run ${maturityTag("usable")}")
  val configFileOpt by parser.option(ArgType.String, fullName = "config", description = "YAML launch configuration")
  val logLevelOpt by parser.option(
    ArgType.String,
    fullName = "log-level",
    description = "Logging level (error|warn|info|debug|trace)"
  )
  val verbose by parser.option(ArgType.Boolean, fullName = "verbose", shortName = "v", description = "Enable INFO logging")
    .default(false)
  val outputOpt by parser.option(
    ArgType.String,
    fullName = "output",
    shortName = "o",
    description = "Directory to write config.ini, dev.properties and org.eclipse.equinox.simpleconfigurator/bundles.info to " +
      "(defaults to the launch's configDir)"
  )
  val configPos by parser.argument(ArgType.String, description = "YAML launch configuration (positional)").optional()
  val launchPos by parser.argument(ArgType.String, description = "Launch name or 1-based index (default: the first launch)")
    .optional()
  parser.parse(normalizedArgs)
  configureLogging(resolveLogLevel(logLevelOpt, verbose, false), shouldUseColor())

  val configFile = configFileOpt ?: configPos?.takeIf { looksLikeYamlFile(it) }
  val launchName = when {
    configPos != null && !looksLikeYamlFile(configPos!!) -> configPos
    else -> launchPos
  }
  val discoveredConfig = configFile?.let { Paths.get(it) } ?: discoverConfigFile()
  if (discoveredConfig == null) {
    logger.severe("pde prepare-run needs a YAML config with a 'launches' entry. ${Prerequisites.noLaunchConfig()}")
    return 2
  }
  val context = selectLaunchConfig(LaunchConfigLoader.load(discoveredConfig), launchName, debugJvm = false) ?: return 2
  val profilePath = resolveProfilePath(context)
  if (profilePath == null) {
    logger.severe("target profile path missing in YAML config; set target.profileId + target.p2Path.")
    return 2
  }
  if (!Files.exists(profilePath)) {
    logger.severe(Prerequisites.targetNotInstalled(profilePath))
    return 2
  }
  logActiveExtraBundles(configuredExtraBundles(context))
  val workspaceInputs = try {
    resolveCompiledWorkspaceInputs(context)
  } catch (e: WorkspaceModuleException) {
    logger.severe(e.message)
    return 1
  }
  val targetIndex = TargetPlatformCache.buildWithCache(listOf(profilePath))
  val setup = planLaunch(context, targetIndex, workspaceInputs)
  logPlanSummary(setup.planResult)
  val outDir = (outputOpt ?: context.runtime.configDir)?.let { context.baseDir.resolve(it) }?.toAbsolutePath()?.normalize()
  if (outDir == null) {
    logger.severe(
      "pde prepare-run needs --output, or a configDir on the selected launch in $discoveredConfig " +
        "(a temporary directory would be useless here since nothing starts from it)."
    )
    return 2
  }
  val layout = RuntimeLayoutWriter.LayoutPaths.fromConfigDir(outDir)
  val defaults = RuntimeLayoutWriter.Defaults(
    installArea = profilePath,
    instanceArea = context.runtime.dataDir?.let { context.baseDir.resolve(it) } ?: outDir.resolve("workspace"),
    fallbackConfig = loadExistingConfig(profilePath),
    extraProperties = setup.extraProperties + ("osgi.dev" to layout.devPropertiesFile.toUri().toString())
  )
  RuntimeLayoutWriter.write(layout, setup.planResult.plan, setup.planResult.context, setup.options, defaults)
  logger.info("Wrote config.ini, dev.properties and bundles.info for ${setup.planResult.plan.bundles.size} bundles under $outDir")
  return 0
}

private fun printTargetHelp() {
  println("pde target ${maturityTag("usable")} - target platform commands")
  println()
  println("Usage:")
  println("  pde target <subcommand> [options]")
  println()
  println("Subcommands:")
  println("  install ${maturityTag("usable")} Resolve/prepare target platform state")
  println("  mirror  ${maturityTag("usable")} Mirror update sites from a .target definition")
  println("  health  ${maturityTag("usable")} Run consistency checks for the configured bundle pool")
  println("  repair  ${maturityTag("usable")} Repair reusable target bundle-pool state")
  println("  inspect ${maturityTag("usable")} Inspect target profile state and health")
  println()
  println("See also:")
  println("  pde target install --help")
  println("  pde target mirror --help")
  println("  pde target health --help")
  println("  pde target repair --help")
  println("  pde target inspect --help")
  println("  docs/cli-quickstart.md")
}

private fun printTargetInspectHelp() {
  println("pde target inspect ${maturityTag("usable")} - inspect target profile state")
  println()
  println("Usage:")
  println("  pde target inspect <subcommand> [options]")
  println()
  println("Subcommands:")
  println("  profile   ${maturityTag("usable")} Show profile location and bundle-pool basics")
  println("  ius       ${maturityTag("usable")} List installable units from latest profile snapshot")
  println("  diff      ${maturityTag("usable")} Diff latest and previous profile snapshots")
  println("  health    ${maturityTag("usable")} Run consistency checks for profile and bundle pool")
  println("  snapshots ${maturityTag("usable")} List available profile snapshots")
  println()
  println("Examples:")
  println("  pde target inspect profile --config pde.yaml")
  println("  pde target inspect ius --list")
  println("  pde target inspect health")
}

private fun printTargetRepairHelp() {
  println("pde target repair ${maturityTag("usable")} - repair reusable target bundle-pool state")
  println()
  println("Usage:")
  println("  pde target repair <subcommand> [options]")
  println()
  println("Subcommands:")
  println("  re-fetch      ${maturityTag("usable")} Re-run target install to fetch currently required artifacts")
  println("  quarantine    ${maturityTag("usable")} Move cached features that pin missing bundles out of the pool")
  println("  rebuild-index ${maturityTag("usable")} Rebuild bundle-pool artifacts.xml from physical files")
  println()
  println("Examples:")
  println("  pde target health")
  println("  pde target repair re-fetch")
  println("  pde target repair quarantine")
  println("  pde target repair rebuild-index")
}

private data class ProfileArtifact(
  val classifier: String,
  val id: String,
  val version: String,
  val folder: Boolean = false
)

private data class HealthIssue(
  val kind: String,
  val id: String,
  val version: String,
  val source: String,
  val expected: String
) {
  fun label(): String = "$kind: $id@$version from $source (expected $expected)"
}

private data class BundlePoolHealth(
  val configContext: LaunchConfigContext,
  val bundlePool: Path,
  val artifactsXmlExists: Boolean,
  val advertisedArtifacts: List<ProfileArtifact>,
  val missingAdvertisedArtifacts: List<HealthIssue>,
  val missingFeaturePins: List<HealthIssue>,
  val missingRequireBundles: List<HealthIssue>
) {
  val issues: List<HealthIssue>
    get() = missingAdvertisedArtifacts + missingFeaturePins + missingRequireBundles

  val healthy: Boolean
    get() = artifactsXmlExists && issues.isEmpty()
}

private data class TargetInspectionContext(
  val configContext: LaunchConfigContext,
  val profileDir: Path,
  val snapshots: List<Path>,
  val latestSnapshot: Path,
  val previousSnapshot: Path?
)

private fun loadTargetInspectionContext(configFileOpt: String?, configPos: String?): TargetInspectionContext? {
  val configFile = configFileOpt ?: configPos?.takeIf { looksLikeYamlFile(it) }
  val discoveredConfig = configFile?.let { Paths.get(it) } ?: discoverConfigFile()
  if (discoveredConfig == null) {
    logger.severe(Prerequisites.noLaunchConfig())
    return null
  }
  if (configFile == null) {
    logger.info("Discovered launch config in ${discoveredConfig.toAbsolutePath()} and will use it.")
  }

  val configContext = LaunchConfigLoader.load(discoveredConfig)
  val profilePath = resolveProfilePath(configContext)
  if (profilePath == null) {
    logger.severe("target profile path missing in YAML config; set target.profileId + target.p2Path.")
    return null
  }
  if (!Files.exists(profilePath)) {
    logger.severe(Prerequisites.targetNotInstalled(profilePath))
    return null
  }
  if (!Files.isDirectory(profilePath)) {
    logger.severe("target profile path is not a directory: ${profilePath.toAbsolutePath().normalize()}")
    return null
  }
  val snapshots = listProfileSnapshots(profilePath)
  if (snapshots.isEmpty()) {
    logger.severe("No profile snapshots found under ${profilePath.toAbsolutePath().normalize()}. ${Prerequisites.runFirst("pde target install")}")
    return null
  }
  return TargetInspectionContext(
    configContext = configContext,
    profileDir = profilePath,
    snapshots = snapshots,
    latestSnapshot = snapshots.last(),
    previousSnapshot = snapshots.getOrNull(snapshots.size - 2)
  )
}

private fun listProfileSnapshots(profileDir: Path): List<Path> {
  return Files.newDirectoryStream(profileDir).use { stream ->
    stream
      .filter { Files.isRegularFile(it) }
      .filter {
        val name = it.fileName.toString().lowercase(Locale.ROOT)
        name.endsWith(".profile") || name.endsWith(".profile.gz")
      }
      .sortedWith(compareBy({ snapshotTimestamp(it) }, { it.fileName.toString() }))
      .toList()
  }
}

private fun snapshotTimestamp(snapshot: Path): Long {
  return snapshot.fileName.toString().substringBefore('.').toLongOrNull() ?: Long.MIN_VALUE
}

private fun parseProfileArtifacts(snapshot: Path): List<ProfileArtifact> {
  val artifacts = mutableListOf<ProfileArtifact>()
  val xmlFactory = XMLInputFactory.newInstance()
  val input = snapshot.inputStream().let { raw ->
    if (snapshot.fileName.toString().lowercase(Locale.ROOT).endsWith(".gz")) GZIPInputStream(raw) else raw
  }
  input.use { stream ->
    val reader = xmlFactory.createXMLStreamReader(stream)
    try {
      while (reader.hasNext()) {
        if (reader.next() == XMLStreamConstants.START_ELEMENT && reader.localName == "artifact") {
          val classifier = reader.getAttributeValue("", "classifier") ?: continue
          val id = reader.getAttributeValue("", "id") ?: continue
          val version = reader.getAttributeValue("", "version") ?: continue
          artifacts += ProfileArtifact(classifier = classifier, id = id, version = version)
        }
      }
    } finally {
      reader.close()
    }
  }
  return artifacts
}

private fun loadTargetConfigContext(configFileOpt: String?, configPos: String?): LaunchConfigContext? {
  val configFile = configFileOpt ?: configPos?.takeIf { looksLikeYamlFile(it) }
  val discoveredConfig = configFile?.let { Paths.get(it) } ?: discoverConfigFile()
  if (discoveredConfig == null) {
    logger.severe(Prerequisites.noLaunchConfig())
    return null
  }
  if (configFile == null) {
    logger.info("Discovered launch config in ${discoveredConfig.toAbsolutePath()} and will use it.")
  }
  val context = LaunchConfigLoader.load(discoveredConfig)
  if (context.config.target == null) {
    logger.severe(
      "Missing target config in ${context.file}. " +
        "Add a target section to pde.yaml and see docs/config-yaml.md#target."
    )
    return null
  }
  return context
}

private fun configuredBundlePool(context: LaunchConfigContext): Path {
  val raw = context.config.target?.bundlePool?.takeIf { it.isNotBlank() } ?: ".target/bundle-pool"
  val path = Paths.get(raw)
  return (if (path.isAbsolute) path else context.baseDir.resolve(path)).normalize()
}

private fun scanBundlePoolHealth(context: LaunchConfigContext): BundlePoolHealth {
  val bundlePool = configuredBundlePool(context)
  val artifactsXml = bundlePool.resolve("artifacts.xml")
  val advertisedArtifacts = if (Files.isRegularFile(artifactsXml)) parseArtifactRepository(artifactsXml) else emptyList()
  val missingAdvertisedArtifacts = advertisedArtifacts
    .filter { it.classifier == "osgi.bundle" || it.classifier == "org.eclipse.update.feature" }
    .filter { artifactPhysicalPath(bundlePool, it) == null }
    .map { artifact ->
      HealthIssue(
        kind = "missing-advertised-artifact",
        id = artifact.id,
        version = artifact.version,
        source = artifactsXml.toAbsolutePath().normalize().toString(),
        expected = expectedArtifactPath(bundlePool, artifact)
      )
    }
  val missingFeaturePins = cachedFeaturePins(bundlePool)
    .filter { pin -> pluginArtifactPath(bundlePool, pin.id, pin.version) == null }
    .map { pin ->
      HealthIssue(
        kind = "missing-feature-plugin-pin",
        id = pin.id,
        version = pin.version,
        source = pin.source.toAbsolutePath().normalize().toString(),
        expected = expectedPluginPath(bundlePool, pin.id, pin.version)
      )
    }
  val missingRequireBundles = cachedBundleRequirements(bundlePool)
    .filter { requirement -> pluginArtifactPath(bundlePool, requirement.id, requirement.version) == null }
    .map { requirement ->
      HealthIssue(
        kind = "missing-require-bundle",
        id = requirement.id,
        version = requirement.version,
        source = requirement.source.toAbsolutePath().normalize().toString(),
        expected = expectedPluginPath(bundlePool, requirement.id, requirement.version)
      )
    }
  return BundlePoolHealth(
    configContext = context,
    bundlePool = bundlePool,
    artifactsXmlExists = Files.isRegularFile(artifactsXml),
    advertisedArtifacts = advertisedArtifacts,
    missingAdvertisedArtifacts = missingAdvertisedArtifacts,
    missingFeaturePins = missingFeaturePins,
    missingRequireBundles = missingRequireBundles
  )
}

private fun parseArtifactRepository(path: Path): List<ProfileArtifact> {
  val artifacts = mutableListOf<ProfileArtifact>()
  val xmlFactory = XMLInputFactory.newInstance()
  path.inputStream().use { stream ->
    val reader = xmlFactory.createXMLStreamReader(stream)
    try {
      while (reader.hasNext()) {
        if (reader.next() == XMLStreamConstants.START_ELEMENT && reader.localName == "artifact") {
          val classifier = reader.getAttributeValue("", "classifier") ?: continue
          val id = reader.getAttributeValue("", "id") ?: continue
          val version = reader.getAttributeValue("", "version") ?: continue
          artifacts += ProfileArtifact(classifier = classifier, id = id, version = version)
        }
      }
    } finally {
      reader.close()
    }
  }
  return artifacts
}

private data class FeaturePin(val id: String, val version: String, val source: Path)
private data class BundleRequirement(val id: String, val version: String, val source: Path)

private fun cachedFeaturePins(bundlePool: Path): List<FeaturePin> {
  val featuresDir = bundlePool.resolve("features")
  if (!Files.isDirectory(featuresDir)) return emptyList()
  val pins = mutableListOf<FeaturePin>()
  Files.walk(featuresDir).use { paths ->
    paths.iterator().asSequence().filter { Files.isRegularFile(it) }.forEach { path ->
      when {
        path.fileName.toString() == "feature.xml" -> pins += parseFeaturePins(path, Files.readString(path))
        path.fileName.toString().endsWith(".jar") -> pins += readZipEntry(path, "feature.xml")?.let { parseFeaturePins(path, it) }.orEmpty()
      }
    }
  }
  return pins
}

private fun parseFeaturePins(source: Path, content: String): List<FeaturePin> {
  val pins = mutableListOf<FeaturePin>()
  val xmlFactory = XMLInputFactory.newInstance()
  content.byteInputStream(StandardCharsets.UTF_8).use { stream ->
    val reader = xmlFactory.createXMLStreamReader(stream)
    try {
      while (reader.hasNext()) {
        if (reader.next() == XMLStreamConstants.START_ELEMENT && reader.localName == "plugin") {
          val id = reader.getAttributeValue("", "id")?.takeIf { it.isNotBlank() } ?: continue
          val version = reader.getAttributeValue("", "version")?.takeIf { it.isNotBlank() && it != "0.0.0" } ?: continue
          if (!matchesCurrentTargetEnvironment(reader)) continue
          pins += FeaturePin(id = id, version = version, source = source)
        }
      }
    } finally {
      reader.close()
    }
  }
  return pins
}

private fun matchesCurrentTargetEnvironment(reader: javax.xml.stream.XMLStreamReader): Boolean {
  fun matches(attr: String, current: String): Boolean {
    val value = reader.getAttributeValue("", attr)?.trim()?.takeIf { it.isNotEmpty() } ?: return true
    return value.split(',').map { it.trim() }.any { it == current }
  }
  return matches("os", currentOsgiOs()) && matches("ws", currentOsgiWs()) && matches("arch", currentOsgiArch())
}

private fun cachedBundleRequirements(bundlePool: Path): List<BundleRequirement> {
  val pluginsDir = bundlePool.resolve("plugins")
  if (!Files.isDirectory(pluginsDir)) return emptyList()
  val requirements = mutableListOf<BundleRequirement>()
  Files.walk(pluginsDir, 2).use { paths ->
    paths.iterator().asSequence().forEach { path ->
      val manifest = when {
        Files.isRegularFile(path) && path.fileName.toString().endsWith(".jar") -> readZipEntry(path, "META-INF/MANIFEST.MF")
        Files.isRegularFile(path) && path.fileName.toString() == "MANIFEST.MF" && path.parent?.fileName?.toString() == "META-INF" -> Files.readString(path)
        else -> null
      } ?: return@forEach
      requirements += parseRequireBundlePins(path, manifest)
    }
  }
  return requirements
}

private fun parseRequireBundlePins(source: Path, content: String): List<BundleRequirement> {
  val manifest = Manifest(content.byteInputStream(StandardCharsets.UTF_8))
  val parsed = BundleManifest.parse(manifest)
  return parsed.requireBundle
    ?.mapNotNull { (id, attrs) ->
      val version = attrs.attribute["bundle-version"]?.let(::exactRequireBundleVersion) ?: return@mapNotNull null
      BundleRequirement(id = id, version = version, source = source)
    }
    .orEmpty()
}

private fun exactRequireBundleVersion(value: String): String? {
  val trimmed = value.trim('"')
  if (!trimmed.startsWith("[") || !trimmed.endsWith("]")) return null
  val bounds = trimmed.removePrefix("[").removeSuffix("]").split(',')
  val lower = bounds.getOrNull(0)?.trim()?.takeIf { it.isNotBlank() } ?: return null
  val upper = bounds.getOrNull(1)?.trim()?.takeIf { it == lower } ?: return null
  return upper.takeIf { it != "0.0.0" }
}

private fun readZipEntry(path: Path, entryName: String): String? = runCatching {
  ZipFile(path.toFile()).use { zip ->
    val entry = zip.getEntry(entryName) ?: return null
    zip.getInputStream(entry).use { stream -> stream.readBytes().toString(StandardCharsets.UTF_8) }
  }
}.getOrNull()

private fun artifactPhysicalPath(bundlePool: Path, artifact: ProfileArtifact): Path? = when (artifact.classifier) {
  "osgi.bundle" -> pluginArtifactPath(bundlePool, artifact.id, artifact.version)
  "org.eclipse.update.feature" -> featureArtifactPath(bundlePool, artifact.id, artifact.version)
  else -> null
}

private fun pluginArtifactPath(bundlePool: Path, id: String, version: String): Path? {
  val base = bundlePool.resolve("plugins").resolve("${id}_${version}")
  return listOf(base.resolveSibling("${base.fileName}.jar"), base).firstOrNull { Files.exists(it) }
}

private fun featureArtifactPath(bundlePool: Path, id: String, version: String): Path? {
  val base = bundlePool.resolve("features").resolve("${id}_${version}")
  return listOf(base.resolveSibling("${base.fileName}.jar"), base).firstOrNull { Files.exists(it) }
}

private fun expectedArtifactPath(bundlePool: Path, artifact: ProfileArtifact): String = when (artifact.classifier) {
  "osgi.bundle" -> expectedPluginPath(bundlePool, artifact.id, artifact.version)
  "org.eclipse.update.feature" -> expectedFeaturePath(bundlePool, artifact.id, artifact.version)
  else -> bundlePool.toAbsolutePath().normalize().toString()
}

private fun expectedPluginPath(bundlePool: Path, id: String, version: String): String =
  bundlePool.resolve("plugins").resolve("${id}_${version}.jar").toAbsolutePath().normalize().toString()

private fun expectedFeaturePath(bundlePool: Path, id: String, version: String): String =
  bundlePool.resolve("features").resolve("${id}_${version}.jar").toAbsolutePath().normalize().toString()

private fun printHealth(health: BundlePoolHealth, limit: Int) {
  val advertisedCount = health.advertisedArtifacts.count {
    it.classifier == "osgi.bundle" || it.classifier == "org.eclipse.update.feature"
  }
  println("Config: ${health.configContext.file.toAbsolutePath().normalize()}")
  println("Bundle pool: ${health.bundlePool.toAbsolutePath().normalize()}")
  println("artifacts.xml exists: ${health.artifactsXmlExists}")
  println("Advertised bundle/feature artifacts: $advertisedCount")
  println("Missing advertised artifacts: ${health.missingAdvertisedArtifacts.size}")
  println("Missing cached feature plugin pins: ${health.missingFeaturePins.size}")
  println("Missing exact Require-Bundle dependencies: ${health.missingRequireBundles.size}")
  health.issues.take(limit.coerceAtLeast(1)).forEach { println("- ${it.label()}") }
  println("Healthy: ${health.healthy}")
}

private fun healthPayload(health: BundlePoolHealth, limit: Int): Map<String, Any> = mapOf(
  "config" to health.configContext.file.toAbsolutePath().normalize().toString(),
  "bundlePool" to health.bundlePool.toAbsolutePath().normalize().toString(),
  "artifactsXmlExists" to health.artifactsXmlExists,
  "advertisedArtifactsCount" to health.advertisedArtifacts.size,
  "missingAdvertisedArtifactsCount" to health.missingAdvertisedArtifacts.size,
  "missingFeaturePinsCount" to health.missingFeaturePins.size,
  "missingRequireBundlesCount" to health.missingRequireBundles.size,
  "issues" to health.issues.take(limit.coerceAtLeast(1)),
  "healthy" to health.healthy
)

internal fun targetInspectProfileMain(args: Array<String>): Int {
  val normalizedArgs = normalizeArgsWithImplicitConfig(args, targetInspectOptionsRequiringValue)
  val parser = ArgParser("pde target inspect profile ${maturityTag("usable")}")
  val configFileOpt by parser.option(ArgType.String, fullName = "config", description = "YAML launch configuration (supports target.extraBundles and target.pinnedVersions)")
  val json by parser.option(ArgType.Boolean, fullName = "json", description = "Emit JSON output").default(false)
  val configPos by parser.argument(ArgType.String, description = "YAML launch configuration (positional)").optional()
  parser.parse(normalizedArgs)
  configureLogging(Level.WARNING, shouldUseColor())

  val context = loadTargetInspectionContext(configFileOpt, configPos) ?: return 2
  val bundlePool = getBundlePoolPath(context.latestSnapshot.toFile())
  val payload = mapOf(
    "config" to context.configContext.file.toAbsolutePath().normalize().toString(),
    "profileDir" to context.profileDir.toAbsolutePath().normalize().toString(),
    "latestSnapshot" to context.latestSnapshot.fileName.toString(),
    "snapshotCount" to context.snapshots.size,
    "bundlePool" to bundlePool,
    "bundlePoolExists" to (bundlePool?.let { Files.exists(Paths.get(it.removePrefix("file:"))) } == true)
  )
  if (json) {
    println(jsonMapper.writerWithDefaultPrettyPrinter().writeValueAsString(payload))
  } else {
    println("Config: ${payload["config"]}")
    println("Profile dir: ${payload["profileDir"]}")
    println("Latest snapshot: ${payload["latestSnapshot"]}")
    println("Snapshots: ${payload["snapshotCount"]}")
    println("Bundle pool: ${payload["bundlePool"] ?: "<missing in profile properties>"}")
    println("Bundle pool exists: ${payload["bundlePoolExists"]}")
  }
  return 0
}

internal fun targetInspectSnapshotsMain(args: Array<String>): Int {
  val normalizedArgs = normalizeArgsWithImplicitConfig(args, targetInspectOptionsRequiringValue)
  val parser = ArgParser("pde target inspect snapshots ${maturityTag("usable")}")
  val configFileOpt by parser.option(ArgType.String, fullName = "config", description = "YAML launch configuration")
  val json by parser.option(ArgType.Boolean, fullName = "json", description = "Emit JSON output").default(false)
  val configPos by parser.argument(ArgType.String, description = "YAML launch configuration (positional)").optional()
  parser.parse(normalizedArgs)
  configureLogging(Level.WARNING, shouldUseColor())

  val context = loadTargetInspectionContext(configFileOpt, configPos) ?: return 2
  val rows = context.snapshots.map { snapshot ->
    mapOf(
      "file" to snapshot.fileName.toString(),
      "timestamp" to snapshotTimestamp(snapshot)
    )
  }
  if (json) {
    println(jsonMapper.writerWithDefaultPrettyPrinter().writeValueAsString(rows))
  } else {
    println("Profile dir: ${context.profileDir.toAbsolutePath().normalize()}")
    rows.forEach { row ->
      println("- ${row["file"]} (timestamp=${row["timestamp"]})")
    }
  }
  return 0
}

internal fun targetInspectIusMain(args: Array<String>): Int {
  val normalizedArgs = normalizeArgsWithImplicitConfig(args, targetInspectOptionsRequiringValue)
  val parser = ArgParser("pde target inspect ius ${maturityTag("usable")}")
  val configFileOpt by parser.option(ArgType.String, fullName = "config", description = "YAML launch configuration")
  val json by parser.option(ArgType.Boolean, fullName = "json", description = "Emit JSON output").default(false)
  val list by parser.option(ArgType.Boolean, fullName = "list", description = "Print bundle names only, one per line").default(false)
  val limit by parser.option(ArgType.Int, fullName = "limit", description = "Maximum number of IUs to print").default(200)
  val configPos by parser.argument(ArgType.String, description = "YAML launch configuration (positional)").optional()
  parser.parse(normalizedArgs)
  configureLogging(Level.WARNING, shouldUseColor())

  val context = loadTargetInspectionContext(configFileOpt, configPos) ?: return 2
  val artifacts = parseProfileArtifacts(context.latestSnapshot)
  val filtered = artifacts
    .filter { it.classifier == "osgi.bundle" }
    .sortedWith(compareBy<ProfileArtifact> { it.id }.thenBy { it.version })
  val selected = filtered.take(limit.coerceAtLeast(1))
  if (list) {
    selected.forEach { println(it.id) }
  } else if (json) {
    println(jsonMapper.writerWithDefaultPrettyPrinter().writeValueAsString(selected))
  } else {
    println("Profile snapshot: ${context.latestSnapshot.fileName}")
    println("Bundles: ${filtered.size}")
  }
  return 0
}

internal fun targetInspectDiffMain(args: Array<String>): Int {
  val normalizedArgs = normalizeArgsWithImplicitConfig(args, targetInspectOptionsRequiringValue)
  val parser = ArgParser(
    "pde target inspect diff ${maturityTag("usable")} " +
      "(uses latest + previous snapshots from target profile; run 'pde target inspect snapshots' to inspect available files)"
  )
  val configFileOpt by parser.option(ArgType.String, fullName = "config", description = "YAML launch configuration")
  val json by parser.option(ArgType.Boolean, fullName = "json", description = "Emit JSON output").default(false)
  val configPos by parser.argument(ArgType.String, description = "YAML launch configuration (positional)").optional()
  parser.parse(normalizedArgs)
  configureLogging(Level.WARNING, shouldUseColor())

  val context = loadTargetInspectionContext(configFileOpt, configPos) ?: return 2
  val previous = context.previousSnapshot
  if (previous == null) {
    logger.severe("Need at least two snapshots to diff.")
    return 2
  }

  fun toMap(artifacts: List<ProfileArtifact>): Map<String, String> {
    return artifacts
      .filter { it.classifier == "osgi.bundle" }
      .associate { it.id to it.version }
  }

  val oldMap = toMap(parseProfileArtifacts(previous))
  val newMap = toMap(parseProfileArtifacts(context.latestSnapshot))
  val added = (newMap.keys - oldMap.keys).sorted().map { mapOf("id" to it, "version" to newMap.getValue(it)) }
  val removed = (oldMap.keys - newMap.keys).sorted().map { mapOf("id" to it, "version" to oldMap.getValue(it)) }
  val changed = (newMap.keys intersect oldMap.keys)
    .filter { oldMap[it] != newMap[it] }
    .sorted()
    .map { id -> mapOf("id" to id, "from" to oldMap.getValue(id), "to" to newMap.getValue(id)) }

  val payload = mapOf(
    "from" to previous.fileName.toString(),
    "to" to context.latestSnapshot.fileName.toString(),
    "added" to added,
    "removed" to removed,
    "changed" to changed
  )
  if (json) {
    println(jsonMapper.writerWithDefaultPrettyPrinter().writeValueAsString(payload))
  } else {
    println("Diff: ${payload["from"]} -> ${payload["to"]}")
    println("Added: ${added.size}")
    println("Removed: ${removed.size}")
    println("Changed: ${changed.size}")
    changed.take(25).forEach { println("- ${it["id"]}: ${it["from"]} -> ${it["to"]}") }
  }
  return 0
}

internal fun targetInspectHealthMain(args: Array<String>): Int {
  return targetHealthMain(args, commandName = "pde target inspect health")
}

internal fun targetHealthMain(args: Array<String>, commandName: String = "pde target health"): Int {
  val normalizedArgs = normalizeArgsWithImplicitConfig(args, targetInspectOptionsRequiringValue)
  val parser = ArgParser("$commandName ${maturityTag("usable")}")
  val configFileOpt by parser.option(ArgType.String, fullName = "config", description = "YAML launch configuration")
  val json by parser.option(ArgType.Boolean, fullName = "json", description = "Emit JSON output").default(false)
  val limit by parser.option(ArgType.Int, fullName = "limit", description = "Maximum number of health issues to print").default(100)
  val configPos by parser.argument(ArgType.String, description = "YAML launch configuration (positional)").optional()
  parser.parse(normalizedArgs)
  configureLogging(Level.INFO, shouldUseColor())

  val context = loadTargetConfigContext(configFileOpt, configPos) ?: return 2
  val health = scanBundlePoolHealth(context)
  if (!Files.isDirectory(health.bundlePool)) {
    logger.severe(Prerequisites.bundlePoolMissing(health.bundlePool))
  }
  if (json) {
    println(jsonMapper.writerWithDefaultPrettyPrinter().writeValueAsString(healthPayload(health, limit)))
  } else {
    printHealth(health, limit)
  }
  return if (health.healthy) 0 else 1
}

internal fun targetRepairRefetchMain(args: Array<String>): Int {
  configureLogging(Level.INFO, shouldUseColor())
  logger.info("Repair re-fetch: running target install so p2 can fetch currently required artifacts into the configured bundle pool.")
  val exit = targetMain(args)
  if (exit == 0) {
    logger.info("Repair re-fetch: target install completed successfully.")
  } else {
    logger.warning("Repair re-fetch: target install exited with code $exit.")
  }
  return exit
}

internal fun targetRepairQuarantineMain(args: Array<String>): Int {
  val normalizedArgs = normalizeArgsWithImplicitConfig(args, targetRepairOptionsRequiringValue)
  val parser = ArgParser("pde target repair quarantine ${maturityTag("usable")}")
  val configFileOpt by parser.option(ArgType.String, fullName = "config", description = "YAML launch configuration")
  val dryRun by parser.option(ArgType.Boolean, fullName = "dry-run", description = "Print quarantine actions without moving files").default(false)
  val configPos by parser.argument(ArgType.String, description = "YAML launch configuration (positional)").optional()
  parser.parse(normalizedArgs)
  configureLogging(Level.INFO, shouldUseColor())

  val context = loadTargetConfigContext(configFileOpt, configPos) ?: return 2
  configuredBundlePool(context).takeUnless { Files.isDirectory(it) }?.let { missingBundlePool ->
    logger.severe(Prerequisites.bundlePoolMissing(missingBundlePool))
    return 2
  }
  val health = scanBundlePoolHealth(context)
  logger.info("Repair quarantine: scanned ${health.bundlePool.toAbsolutePath().normalize()} and found ${health.issues.size} health issue(s).")
  val sources = health.missingFeaturePins
    .mapNotNull { featureArtifactRoot(health.bundlePool, Paths.get(it.source)) }
    .distinct()
    .sortedBy { it.toString() }
  if (sources.isEmpty()) {
    logger.info("Repair quarantine: no cached feature artifacts need quarantine.")
    return if (health.healthy) 0 else 1
  }

  val quarantineRoot = health.bundlePool.resolve(".quarantine").resolve(Instant.now().toString().replace(':', '-'))
  sources.forEach { source ->
    val relative = health.bundlePool.relativize(source)
    val destination = uniquePath(quarantineRoot.resolve(relative))
    if (dryRun) {
      logger.info("Repair quarantine: would move $source to $destination")
    } else {
      Files.createDirectories(destination.parent)
      Files.move(source, destination)
      logger.info("Repair quarantine: moved $source to $destination")
    }
  }
  if (dryRun) {
    logger.info("Repair quarantine: dry run completed; no files were moved.")
  } else {
    logger.info("Repair quarantine: moved ${sources.size} cached feature artifact(s) to $quarantineRoot.")
    logger.info("Repair quarantine: run `pde target repair re-fetch` or `pde target install` to provision replacements if needed.")
  }
  return 0
}

internal fun targetRepairRebuildIndexMain(args: Array<String>): Int {
  val normalizedArgs = normalizeArgsWithImplicitConfig(args, targetRepairOptionsRequiringValue)
  val parser = ArgParser("pde target repair rebuild-index ${maturityTag("usable")}")
  val configFileOpt by parser.option(ArgType.String, fullName = "config", description = "YAML launch configuration")
  val dryRun by parser.option(ArgType.Boolean, fullName = "dry-run", description = "Print rebuild actions without writing files").default(false)
  val configPos by parser.argument(ArgType.String, description = "YAML launch configuration (positional)").optional()
  parser.parse(normalizedArgs)
  configureLogging(Level.INFO, shouldUseColor())

  val context = loadTargetConfigContext(configFileOpt, configPos) ?: return 2
  val bundlePool = configuredBundlePool(context)
  if (!Files.isDirectory(bundlePool)) {
    logger.severe(Prerequisites.bundlePoolMissing(bundlePool))
    return 2
  }
  val artifacts = physicalBundlePoolArtifacts(bundlePool)
  logger.info("Repair rebuild-index: found ${artifacts.size} physical bundle/feature artifact(s) in $bundlePool.")
  val artifactsXml = bundlePool.resolve("artifacts.xml")
  val artifactsJar = bundlePool.resolve("artifacts.jar")
  if (dryRun) {
    logger.info("Repair rebuild-index: would back up $artifactsXml and write a regenerated artifact index.")
    if (Files.exists(artifactsJar)) logger.info("Repair rebuild-index: would quarantine $artifactsJar so artifacts.xml is authoritative.")
    return 0
  }

  Files.createDirectories(bundlePool)
  if (Files.exists(artifactsXml)) {
    val backup = uniquePath(bundlePool.resolve("artifacts.xml.${Instant.now().toString().replace(':', '-')}.bak"))
    Files.move(artifactsXml, backup)
    logger.info("Repair rebuild-index: backed up existing artifacts.xml to $backup")
  }
  if (Files.exists(artifactsJar)) {
    val backup = uniquePath(bundlePool.resolve("artifacts.jar.${Instant.now().toString().replace(':', '-')}.bak"))
    Files.move(artifactsJar, backup)
    logger.info("Repair rebuild-index: backed up existing artifacts.jar to $backup")
  }
  Files.writeString(artifactsXml, renderArtifactsXml(artifacts), StandardCharsets.UTF_8)
  logger.info("Repair rebuild-index: wrote regenerated artifact index to $artifactsXml")
  logger.info("Repair rebuild-index: stale advertised artifacts were dropped; run `pde target health` to verify.")
  return 0
}

private fun featureArtifactRoot(bundlePool: Path, source: Path): Path? {
  val featuresDir = bundlePool.resolve("features").toAbsolutePath().normalize()
  val normalized = source.toAbsolutePath().normalize()
  if (!normalized.startsWith(featuresDir)) return null
  val relative = featuresDir.relativize(normalized)
  if (relative.nameCount == 0) return null
  return featuresDir.resolve(relative.getName(0)).normalize()
}

private fun uniquePath(path: Path): Path {
  if (!Files.exists(path)) return path
  val parent = path.parent ?: Paths.get("")
  val fileName = path.fileName.toString()
  var index = 1
  while (true) {
    val candidate = parent.resolve("$fileName.$index")
    if (!Files.exists(candidate)) return candidate
    index++
  }
}

private fun physicalBundlePoolArtifacts(bundlePool: Path): List<ProfileArtifact> {
  val bundles = physicalArtifactsIn(bundlePool.resolve("plugins"), "osgi.bundle")
  val features = physicalArtifactsIn(bundlePool.resolve("features"), "org.eclipse.update.feature")
  return (bundles + features).sortedWith(compareBy<ProfileArtifact> { it.classifier }.thenBy { it.id }.thenBy { it.version })
}

private fun physicalArtifactsIn(dir: Path, classifier: String): List<ProfileArtifact> {
  if (!Files.isDirectory(dir)) return emptyList()
  return Files.list(dir).use { paths ->
    paths.iterator().asSequence().mapNotNull { path ->
      when (classifier) {
        "osgi.bundle" -> physicalBundleArtifact(path)
        "org.eclipse.update.feature" -> physicalFeatureArtifact(path)
        else -> null
      }
    }.toList()
  }
}

private fun physicalBundleArtifact(path: Path): ProfileArtifact? {
  val content = when {
    Files.isRegularFile(path) && path.fileName.toString().endsWith(".jar") -> readZipEntry(path, "META-INF/MANIFEST.MF")
    Files.isDirectory(path) -> path.resolve("META-INF/MANIFEST.MF").takeIf { Files.isRegularFile(it) }?.let { Files.readString(it) }
    else -> null
  } ?: return null
  val manifest = Manifest(content.byteInputStream(StandardCharsets.UTF_8))
  val parsed = BundleManifest.parse(manifest)
  val id = parsed.bundleSymbolicName?.key ?: return null
  return ProfileArtifact(
    classifier = "osgi.bundle",
    id = id,
    version = parsed.bundleVersion.toString(),
    folder = Files.isDirectory(path)
  )
}

private fun physicalFeatureArtifact(path: Path): ProfileArtifact? {
  val content = when {
    Files.isRegularFile(path) && path.fileName.toString().endsWith(".jar") -> readZipEntry(path, "feature.xml")
    Files.isDirectory(path) -> path.resolve("feature.xml").takeIf { Files.isRegularFile(it) }?.let { Files.readString(it) }
    else -> null
  } ?: return null
  return parseFeatureIdentity(path, content)?.copy(folder = Files.isDirectory(path))
}

private fun parseFeatureIdentity(source: Path, content: String): ProfileArtifact? {
  val xmlFactory = XMLInputFactory.newInstance()
  content.byteInputStream(StandardCharsets.UTF_8).use { stream ->
    val reader = xmlFactory.createXMLStreamReader(stream)
    try {
      while (reader.hasNext()) {
        if (reader.next() == XMLStreamConstants.START_ELEMENT && reader.localName == "feature") {
          val id = reader.getAttributeValue("", "id")?.takeIf { it.isNotBlank() } ?: return null
          val version = reader.getAttributeValue("", "version")?.takeIf { it.isNotBlank() } ?: return null
          return ProfileArtifact(classifier = "org.eclipse.update.feature", id = id, version = version)
        }
      }
    } finally {
      reader.close()
    }
  }
  logger.info("Repair rebuild-index: skipped feature without id/version in $source")
  return null
}

private fun renderArtifactsXml(artifacts: List<ProfileArtifact>): String = buildString {
  appendLine("<?xml version='1.0' encoding='UTF-8'?>")
  appendLine("<repository name='bundle pool' type='org.eclipse.equinox.p2.artifact.repository.simpleRepository' version='1.0.0'>")
  appendLine("  <properties size='1'>")
  appendLine("    <property name='p2.timestamp' value='${System.currentTimeMillis()}'/>")
  appendLine("  </properties>")
  appendLine("  <mappings size='2'>")
  appendLine("    <rule filter='(&amp; (classifier=osgi.bundle))' output='\${repoUrl}/plugins/\${id}_\${version}.jar'/>")
  appendLine("    <rule filter='(&amp; (classifier=org.eclipse.update.feature))' output='\${repoUrl}/features/\${id}_\${version}.jar'/>")
  appendLine("  </mappings>")
  appendLine("  <artifacts size='${artifacts.size}'>")
  artifacts.forEach { artifact ->
    if (artifact.folder) {
      appendLine("    <artifact classifier='${xmlEscape(artifact.classifier)}' id='${xmlEscape(artifact.id)}' version='${xmlEscape(artifact.version)}'>")
      appendLine("      <repositoryProperties size='1'>")
      appendLine("        <property name='artifact.folder' value='true'/>")
      appendLine("      </repositoryProperties>")
      appendLine("    </artifact>")
    } else {
      appendLine("    <artifact classifier='${xmlEscape(artifact.classifier)}' id='${xmlEscape(artifact.id)}' version='${xmlEscape(artifact.version)}'/>")
    }
  }
  appendLine("  </artifacts>")
  appendLine("</repository>")
}

private fun xmlEscape(value: String): String = value
  .replace("&", "&amp;")
  .replace("'", "&apos;")
  .replace("\"", "&quot;")
  .replace("<", "&lt;")
  .replace(">", "&gt;")

private fun printApiBaselineHelp() {
  println("pde api-baseline ${maturityTag("WIP")} - API baseline compatibility analysis")
  println()
  println("Usage:")
  println("  pde api-baseline <subcommand> [options]")
  println()
  println("Subcommands:")
  println("  check               ${maturityTag("WIP")} Run API compatibility analysis against the baseline target")
  println("  filters             Manage .settings/.api_filters entries (see 'pde api-baseline filters --help')")
  println()
  println("Examples:")
  println("  pde api-baseline check")
  println("  pde api-baseline check --report .api-baseline/custom-report.json")
  println("  pde api-baseline check --no-filters")
  println("  pde api-baseline check --no-sanity-check")
  println("  pde api-baseline filters add-all-from-report --all")
  println("  pde api-baseline filters prune")
  println("  pde target install api-baseline --baseline-root .target/p2")
  println()
  println("See also:")
  println("  pde api-baseline check --help")
  println("  pde api-baseline filters --help")
  println("  pde --help")
}

private fun printApiBaselineFiltersHelp() {
  println("pde api-baseline filters ${maturityTag("WIP")} - Manage .settings/.api_filters entries")
  println()
  println("Usage:")
  println("  pde api-baseline filters <subcommand> [options]")
  println()
  println("Subcommands:")
  println("  add-all-from-report       Add .api_filters entries for problems in report(s)")
  println("  add-filter <id>           Add a .api_filters entry for one problem reference")
  println("  prune                     Remove .api_filters entries reported as UNUSED_PROBLEM_FILTERS (category \"usage\" in the check report; inspect the report to preview)")
  println()
  println("Examples:")
  println("  pde api-baseline filters add-all-from-report --all")
  println("  pde api-baseline filters add-filter P000001")
  println("  pde api-baseline filters prune --dry-run")
  println("  pde api-baseline filters prune")
  println()
  println("See also:")
  println("  pde api-baseline filters add-all-from-report --help")
  println("  pde api-baseline filters add-filter --help")
  println("  pde api-baseline filters prune --help")
  println("  pde api-baseline --help")
}

private fun describeConfig(
  config: LaunchConfigContext,
  targetDefinition: Path?,
  profilePath: Path?,
  targetArgs: TargetLaunchArgs?
) {
  val workspaceCount = WorkspaceModuleResolver.resolveDefinitions(config).size
  val runtime = config.runtime
  logger.info("Loaded launch config from ${config.file}")
  logger.info("  product: ${runtime.product?.takeUnless { it.isBlank() } ?: "<unspecified>"}")
  logger.info("  application: ${runtime.application ?: "<unspecified>"}")
  logger.info("  workspace bundles: $workspaceCount")
  logger.info("  target definition: ${targetDefinition ?: "<unspecified>"}")
  logger.info("  profile path: ${profilePath ?: "<unspecified>"}")
  logger.info("  target vm args: ${targetArgs?.vmArgs?.size ?: 0}")
  logger.info("  target program args: ${targetArgs?.programArgs?.size ?: 0}")
  logActiveExtraBundles(configuredExtraBundles(config))
  if (config.jvmDebug) {
    val requiresTestApp = config.jvmDebugRequiresPdeTestApp
    val isTestApp = runtime.application?.equals(PDE_JUNIT_PLUGIN_TEST_APPLICATION, ignoreCase = true) == true
    val message = if (!requiresTestApp || isTestApp) {
      "enabled (JDWP on port $DEFAULT_TEST_DEBUG_PORT)"
    } else {
      "requested but only applies when application=$PDE_JUNIT_PLUGIN_TEST_APPLICATION"
    }
    logger.info("  jvm debug: $message")
  }
}

private fun configuredExtraBundles(config: LaunchConfigContext): List<String> =
  config.config.target?.extraBundles.orEmpty()
    .map { it.trim() }
    .filter { it.isNotEmpty() }

private fun configuredPinnedVersions(config: LaunchConfigContext): Map<String, Version> =
  config.config.target?.pinnedVersions.orEmpty()
    .mapKeys { it.key.trim() }
    .filterKeys { it.isNotEmpty() }
    .mapValues { (bsn, version) ->
      try {
        Version.parseVersion(version.trim())
      } catch (ex: IllegalArgumentException) {
        error("Invalid target.pinnedVersions entry for '$bsn': '$version'")
      }
    }

private fun logActiveExtraBundles(extraBundles: List<String>) {
  if (extraBundles.isNotEmpty()) {
    logger.info("target.extraBundles active: ${extraBundles.joinToString(", ")}")
  }
}

private fun parseEnvFile(path: Path): Map<String, String> {
  if (!Files.exists(path)) {
    logger.warning("envFile not found: $path")
    return emptyMap()
  }
  return try {
    Files.readAllLines(path, StandardCharsets.UTF_8)
      .mapNotNull(::parseEnvLine)
      .toMap()
  } catch (ex: RuntimeException) {
    logger.warning("Failed to load envFile $path: ${ex.message}")
    emptyMap()
  }
}

private fun parseEnvLine(line: String): Pair<String, String>? {
  val trimmed = line.trim()
  if (trimmed.isEmpty() || trimmed.startsWith('#')) return null
  val assignment = trimmed.removePrefix("export ").trimStart()
  val separator = assignment.indexOf('=')
  if (separator <= 0) return null
  val key = assignment.substring(0, separator).trim()
  if (key.isEmpty()) return null
  val value = parseEnvValue(assignment.substring(separator + 1))
  return key to value
}

private fun parseEnvValue(raw: String): String {
  val trimmed = raw.trim()
  if (trimmed.length >= 2 && (trimmed.first() == '"' || trimmed.first() == '\'')) {
    val quote = trimmed.first()
    val end = trimmed.indexOf(quote, startIndex = 1)
    if (end > 0) return trimmed.substring(1, end)
  }
  return trimmed.replace(Regex("\\s+#.*$"), "").trim()
}

private fun selectLaunchConfig(
  context: LaunchConfigContext,
  launchName: String?,
  debugJvm: Boolean
): LaunchConfigContext? {
  if (context.config.launches.isEmpty()) {
    logger.severe("No launches defined in ${context.file}. Add a 'launches' entry or pass a legacy launch.yaml.")
    return null
  }
  val selected = if (launchName == null) {
    context.config.launches.first()
  } else {
    val index = launchName.toIntOrNull()
    if (index != null) {
      if (index in 1..context.config.launches.size) {
        context.config.launches[index - 1]
      } else {
        logger.severe("Launch index $index out of range. Available launches: 1..${context.config.launches.size}")
        return null
      }
    } else {
      context.config.launches.firstOrNull { it.name == launchName }
    }
  }
  if (selected == null) {
    val available = context.config.launches.joinToString { it.name }
    logger.severe("Launch '$launchName' not found in ${context.file}. Available launches: $available")
    return null
  }
  val fileEnv: Map<String, String> = selected.envFile
    ?.let { context.baseDir.resolve(it) }
    ?.let { parseEnvFile(it) }
    ?: emptyMap()
  val env = fileEnv + selected.env
  val runtime = context.runtime.copy(
    product = selected.product,
    application = selected.application,
    splash = selected.splash,
    vmArgs = selected.vmArgs,
    programArgs = selected.programArgs,
    dataDir = selected.dataDir,
    configDir = selected.configDir,
    workDir = selected.workDir,
    env = env
  )
  if (launchName == null) {
    logger.info("Using default launch '${selected.name}'.")
  } else {
    logger.info("Using launch '${selected.name}'.")
  }
  return context.copy(
    runtime = runtime,
    jvmDebug = debugJvm,
    jvmDebugRequiresPdeTestApp = false
  )
}

/**
 * Resolve a positional test selector. `<selector>#<method>` selects the entry that `<selector>`
 * names and narrows it to one test method, as if the entry set `methodName`.
 */
internal fun resolveTestEntry(
  context: LaunchConfigContext,
  testName: String?
): TestEntry? {
  val hash = testName?.lastIndexOf('#') ?: -1
  if (testName == null || hash < 0) return resolveTestEntryBySelector(context, testName)
  val method = testName.substring(hash + 1)
  if (method.isBlank()) {
    logger.severe("Test '$testName' has no method name after '#'.")
    return null
  }
  return resolveTestEntryBySelector(context, testName.substring(0, hash))?.copy(methodName = method)
}

private fun resolveTestEntryBySelector(
  context: LaunchConfigContext,
  testName: String?
): TestEntry? {
  if (context.config.tests.isEmpty()) {
    logger.severe("No tests defined in ${context.file}. Add a 'tests' entry or pass a legacy launch.yaml.")
    return null
  }
  val selected = if (testName == null) {
    context.config.tests.first()
  } else {
    val index = testName.toIntOrNull()
    if (index != null) {
      if (index in 1..context.config.tests.size) {
        context.config.tests[index - 1]
      } else {
        logger.severe("Test index $index out of range. Available tests: 1..${context.config.tests.size}")
        return null
      }
    } else {
    val exactMatches = context.config.tests.filter { entry ->
      entry.name == testName || entry.className == testName || entry.testPluginName == testName
    }
    if (exactMatches.size > 1) {
      val available = exactMatches.joinToString { entry ->
        entry.name ?: entry.className ?: entry.testPluginName ?: "<unnamed>"
      }
      logger.severe("Test '$testName' matches multiple entries: $available. Use a unique name/classname.")
      return null
    }
    if (exactMatches.size == 1) {
      exactMatches.first()
    } else {
      val substringMatches = context.config.tests.filter { entry ->
        entry.className?.contains(testName) == true
      }
      if (substringMatches.size > 1) {
        val available = substringMatches.joinToString { entry ->
          entry.className ?: entry.name ?: entry.testPluginName ?: "<unnamed>"
        }
        logger.severe("Test '$testName' matches multiple classnames: $available. Use the full classname.")
        return null
      }
      substringMatches.singleOrNull()
    }
    }
  }
  if (selected == null) {
    val available = context.config.tests.joinToString { entry ->
      entry.name ?: entry.className ?: entry.testPluginName ?: "<unnamed>"
    }
    logger.severe("Test '$testName' not found in ${context.file}. Available tests: $available")
    return null
  }
  return selected
}

private fun testLabel(entry: TestEntry): String {
  val label = entry.name ?: entry.className ?: entry.testPluginName ?: "<unnamed>"
  return if (entry.methodName != null) "$label#${entry.methodName}" else label
}

/**
 * Program arguments that look like a test method selection but that the JDT JUnit runner does not
 * know. The runner skips unknown arguments without a word and then runs the whole class.
 */
private val UNSUPPORTED_METHOD_ARGS = setOf("-testname", "-testmethod", "-method", "-methodname")

/** Returns why [entry] cannot be launched as written, or null if it can. */
internal fun validateTestEntry(entry: TestEntry): String? {
  val label = testLabel(entry)
  val lowerArgs = entry.programArgs.map { it.lowercase(Locale.ROOT) }
  lowerArgs.firstOrNull { it in UNSUPPORTED_METHOD_ARGS }?.let { arg ->
    return "Test '$label' passes '$arg' in programArgs, which the JUnit runner ignores, so the whole " +
      "class would run. Select a method with 'methodName: <method>' in the test entry or " +
      "'pde test <config> <test>#<method>'."
  }
  if (entry.methodName != null) {
    if (entry.className == null) {
      return "Test '$label' sets methodName but no className."
    }
    val conflicting = lowerArgs.firstOrNull { it == "-test" || it == "-classname" || it == "-classnames" }
    if (conflicting != null) {
      return "Test '$label' sets methodName and also passes '$conflicting' in programArgs; use one of them."
    }
  }
  return null
}

internal enum class TestStrategy { ISOLATED, MERGED }

/** CLI flags win over the config value; without either, entries run one platform instance each. */
internal fun resolveTestStrategy(configValue: String?, merged: Boolean, isolated: Boolean): TestStrategy {
  if (merged) return TestStrategy.MERGED
  if (isolated) return TestStrategy.ISOLATED
  return when (configValue?.trim()?.lowercase(Locale.ROOT)) {
    null, "", "isolated" -> TestStrategy.ISOLATED
    "merged" -> TestStrategy.MERGED
    else -> {
      logger.warning("Unknown testStrategy '$configValue'; running each test in its own platform instance.")
      TestStrategy.ISOLATED
    }
  }
}

/**
 * Everything that has to match for two test entries to share one platform instance. A launch
 * carries a single `-testpluginname` and the PDE runner loads every test class through that
 * bundle's classloader, so the test plugin is part of the key; the rest of the fields shape the
 * launch itself (loader flags, JVM, directories) and cannot differ within one instance.
 */
private data class TestGroupKey(
  val testPlugin: String?,
  val runner: String?,
  val programArgs: List<String>,
  val vmArgs: List<String>,
  val dataDir: String?,
  val configDir: String?,
  val workDir: String?,
  val debug: Boolean
)

private fun testGroupKey(entry: TestEntry, fragmentHosts: Map<String, String>) = TestGroupKey(
  testPlugin = entry.testPluginName?.let { fragmentHosts[it] ?: it },
  runner = entry.runner?.trim()?.lowercase(Locale.ROOT),
  programArgs = entry.programArgs,
  vmArgs = entry.vmArgs,
  dataDir = entry.dataDir,
  configDir = entry.configDir,
  workDir = entry.workDir,
  debug = entry.debug
)

/**
 * Partition test entries into groups that can each run in a single platform instance, preserving
 * the order in which the groups first appear. Entries without a class name keep their own instance
 * because their launch is open-ended (program args may select the tests instead). So do entries
 * with a method name: the JUnit runner takes one `-test Class:method` per launch.
 */
internal fun groupTestEntries(
  entries: List<TestEntry>,
  fragmentHosts: Map<String, String> = emptyMap()
): List<List<TestEntry>> {
  val groups = mutableListOf<MutableList<TestEntry>>()
  val indexByKey = linkedMapOf<TestGroupKey, Int>()
  entries.forEach { entry ->
    if (entry.className == null || entry.methodName != null) {
      groups += mutableListOf(entry)
      return@forEach
    }
    val key = testGroupKey(entry, fragmentHosts)
    val existing = indexByKey[key]
    if (existing != null) {
      groups[existing] += entry
    } else {
      indexByKey[key] = groups.size
      groups += mutableListOf(entry)
    }
  }
  return groups
}

/**
 * Workspace fragment BSN to its host BSN. A fragment has no classloader of its own and its classes
 * are loaded through the host, so an entry naming the fragment and one naming the host address the
 * same bundle and belong in the same instance. A BSN that is not a workspace fragment maps to
 * itself.
 */
internal fun workspaceFragmentHosts(context: LaunchConfigContext): Map<String, String> =
  WorkspaceModuleResolver.resolveDefinitions(context).mapNotNull { definition ->
    val descriptor = runCatching { WorkspaceBundleLoader.load(definition.moduleDir) }.getOrNull()
      ?: return@mapNotNull null
    val bsn = descriptor.manifest.bundleSymbolicName?.key ?: return@mapNotNull null
    val host = descriptor.fragmentHost?.symbolicName ?: return@mapNotNull null
    bsn to host
  }.toMap()

/**
 * Turn one group of test entries into the launch context that runs them. All entries in [group]
 * must be compatible (see [groupTestEntries]); the first one supplies everything but the class
 * names. More than one class is passed as `-classnames`, which the JDT runner reads up to the next
 * `-`-prefixed argument, so the whole group runs in a single platform instance.
 */
internal fun applyTestEntries(
  context: LaunchConfigContext,
  group: List<TestEntry>
): LaunchConfigContext {
  val selected = group.first()
  val programArgs = context.runtime.programArgs.toMutableList()
  programArgs.addAll(selected.programArgs)
  if (selected.testPluginName != null && "-testpluginname" !in programArgs) {
    programArgs += listOf("-testpluginname", selected.testPluginName)
  }
  val classNames = group.mapNotNull { it.className }
  val classesAlreadyGiven = "-classname" in programArgs || "-classnames" in programArgs
  if (selected.methodName != null && selected.className != null) {
    require(group.size == 1) { "A test entry with methodName runs in its own platform instance" }
    programArgs += listOf("-test", "${selected.className}:${selected.methodName}")
  } else if (!classesAlreadyGiven) {
    if (classNames.size > 1) {
      programArgs += "-classnames"
      programArgs += classNames
    } else if (selected.className != null) {
      programArgs += listOf("-classname", selected.className)
    }
  }
  val normalizedRunner = selected.runner?.trim()?.lowercase()
    ?: error("Missing required test runner in config test entry '${testLabel(selected)}'")
  fun hasFlag(flag: String): Boolean = programArgs.indexOf(flag) != -1
  when (normalizedRunner) {
    "junit5" -> {
      if (!hasFlag("-testLoaderClass")) {
        programArgs += listOf("-testLoaderClass", "org.eclipse.jdt.internal.junit5.runner.JUnit5TestLoader")
      }
      if (!hasFlag("-loaderpluginname")) {
        programArgs += listOf("-loaderpluginname", "org.eclipse.jdt.junit5.runtime")
      }
    }
    "junit4" -> {
      if (!hasFlag("-testLoaderClass")) {
        programArgs += listOf("-testLoaderClass", "org.eclipse.jdt.internal.junit4.runner.JUnit4TestLoader")
      }
      if (!hasFlag("-loaderpluginname")) {
        programArgs += listOf("-loaderpluginname", "org.eclipse.jdt.junit4.runtime")
      }
    }
    else -> logger.warning("Unknown test runner '${selected.runner}'.")
  }
  val vmArgs = context.runtime.vmArgs + selected.vmArgs
  val runtime = context.runtime.copy(
    product = null,
    application = PDE_JUNIT_PLUGIN_TEST_APPLICATION,
    splash = null,
    vmArgs = vmArgs,
    programArgs = programArgs,
    dataDir = selected.dataDir ?: context.runtime.dataDir,
    configDir = selected.configDir ?: context.runtime.configDir,
    workDir = selected.workDir ?: context.runtime.workDir
  )
  return context.copy(
    runtime = runtime,
    jvmDebug = selected.debug,
    jvmDebugRequiresPdeTestApp = true
  )
}

private fun logTestGroup(index: Int, groupCount: Int, group: List<TestEntry>) {
  val labels = group.joinToString(", ") { testLabel(it) }
  if (group.size > 1) {
    logger.info("Running test group ${index + 1}/$groupCount in one platform instance (${group.size} classes): $labels")
  } else {
    logger.info("Running test ${index + 1}/$groupCount: '$labels'.")
  }
}

private fun executeLaunch(
  context: LaunchConfigContext,
  targetArgs: TargetLaunchArgs?,
  showLogPathWhenDebugging: Boolean,
  logFile: Path?,
  extraProgramArgs: List<String> = emptyList(),
  includeDevProperties: Boolean = true,
  preLaunch: ((PreparedLaunch) -> Unit)? = null
) {
  val prepared = prepareLaunch(context, targetArgs, extraProgramArgs, includeDevProperties)
  preLaunch?.invoke(prepared)
  logPlanSummary(prepared.planResult)
  if (showLogPathWhenDebugging) {
    val logPath = prepared.layout.dataDir.resolve(".metadata").resolve(".log").toAbsolutePath().normalize()
    logger.info("OSGi log path: $logPath")
  }
  logCommand(prepared.command)
  val processBuilder = ProcessBuilder(prepared.command)
  if (context.runtime.env.isNotEmpty()) {
    processBuilder.environment().putAll(context.runtime.env)
  }
  val outputLog = logFile?.toAbsolutePath()?.normalize()
  if (outputLog != null) {
    outputLog.parent?.let { Files.createDirectories(it) }
    processBuilder.redirectErrorStream(true)
    processBuilder.redirectOutput(outputLog.toFile())
  } else {
    processBuilder.redirectErrorStream(true)
  }
  processBuilder.directory(prepared.layout.workDir.toFile())
  val exit = runRelaunchingOnRestart { attempt ->
    if (outputLog != null && attempt > 0) {
      // A relaunch appends, so the log keeps the output of the run that asked for the restart.
      processBuilder.redirectOutput(ProcessBuilder.Redirect.appendTo(outputLog.toFile()))
    }
    val process = processBuilder.start()
    val outputThread = if (outputLog == null) {
      Thread {
        process.inputStream.use { input -> input.copyTo(System.out) }
      }.also { thread ->
        thread.isDaemon = true
        thread.start()
      }
    } else {
      null
    }
    val code = process.waitFor()
    outputThread?.join()
    code
  }
  if (isSuccessfulCracCheckpointExit(exit, prepared.command, prepared.layout.workDir)) {
    logger.info("Checkpoint completed; launcher exited with CRaC checkpoint code $exit")
    return
  }
  if (exit != 0) error("Launcher exited with code $exit")
}

/**
 * Run [launchOnce] until it ends with an exit code other than Eclipse's restart codes, the way the
 * native Eclipse launcher does, and return that final exit code. [launchOnce] receives the attempt
 * number, starting at 0.
 *
 * An in-application `IWorkbench.restart()` ends the platform with [ECLIPSE_EXIT_RESTART]; without
 * this loop `pde run` reported it as a launcher failure instead of bringing the application back.
 * [ECLIPSE_EXIT_RELAUNCH] also re-runs the same command: the native launcher would pick up a new
 * command line from the exit data (a workspace switch, for example), but that data travels through
 * the native launcher's shared memory, which a plain `java` launch does not have.
 */
internal fun runRelaunchingOnRestart(launchOnce: (attempt: Int) -> Int): Int {
  var attempt = 0
  while (true) {
    val exit = launchOnce(attempt)
    if (exit != ECLIPSE_EXIT_RESTART && exit != ECLIPSE_EXIT_RELAUNCH) return exit
    logger.info("Application exited with code $exit (Eclipse restart/relaunch); relaunching")
    attempt++
  }
}

private fun isSuccessfulCracCheckpointExit(exit: Int, command: List<String>, workDir: Path): Boolean {
  if (exit != CRAC_CHECKPOINT_EXIT_CODE) return false
  val checkpointDir = cracCheckpointDirectory(command, workDir) ?: return false
  return hasCheckpointImageFiles(checkpointDir)
}

private fun cracCheckpointDirectory(command: List<String>, workDir: Path): Path? {
  for (index in command.indices) {
    val rawPath = when {
      command[index].startsWith(CRAC_CHECKPOINT_ARG_PREFIX) -> command[index].removePrefix(CRAC_CHECKPOINT_ARG_PREFIX)
      command[index] == "-XX:CRaCCheckpointTo" -> command.getOrNull(index + 1)
      else -> null
    }?.takeIf { it.isNotBlank() } ?: continue
    val path = Paths.get(rawPath)
    return if (path.isAbsolute) path.normalize() else workDir.resolve(path).normalize()
  }
  return null
}

private fun hasCheckpointImageFiles(checkpointDir: Path): Boolean {
  if (!Files.isDirectory(checkpointDir)) return false
  return Files.newDirectoryStream(checkpointDir).use { entries ->
    entries.iterator().hasNext()
  }
}

private fun writePdeTargetPreferences(layout: LaunchLayout, targetDefinition: Path) {
  val settingsDirs = listOf(
    layout.dataDir
      .resolve(".metadata")
      .resolve(".plugins")
      .resolve("org.eclipse.core.runtime")
      .resolve(".settings"),
    layout.dataDir
      .resolve(".metadata")
      .resolve(".plugins")
      .resolve("org.eclipse.pde.core")
      .resolve(".settings")
  )
  val targetHandle = targetDefinition.toUri().toString()
  settingsDirs.forEach { settingsDir ->
    Files.createDirectories(settingsDir)
    val prefsFile = settingsDir.resolve("org.eclipse.pde.core.prefs")
    Files.newBufferedWriter(prefsFile, StandardCharsets.UTF_8).use { writer ->
      writer.write("eclipse.preferences.version=1")
      writer.newLine()
      writer.write("workspace_target_handle=$targetHandle")
      writer.newLine()
    }
    logger.info("Wrote PDE target preferences to ${prefsFile.toAbsolutePath().normalize()}")
  }
}

private fun writeBundlePoolTarget(outputRoot: Path, bundlePool: Path): Path? {
  val pluginsDir = when {
    Files.isDirectory(bundlePool.resolve("plugins")) -> bundlePool.resolve("plugins")
    Files.isDirectory(bundlePool) -> bundlePool
    else -> null
  } ?: run {
    logger.warning("Bundle pool path does not exist: ${bundlePool.toAbsolutePath().normalize()}")
    return null
  }
  val targetFile = outputRoot.resolve("bundle-pool.target")
  Files.createDirectories(targetFile.parent)
  Files.newBufferedWriter(targetFile, StandardCharsets.UTF_8).use { writer ->
    writer.write("<?xml version=\"1.0\" encoding=\"UTF-8\" standalone=\"no\"?>")
    writer.newLine()
    writer.write("<?pde version=\"3.8\"?>")
    writer.newLine()
    writer.write("<target name=\"Bundle Pool Target\" sequenceNumber=\"1\">")
    writer.newLine()
    writer.write("  <locations>")
    writer.newLine()
    writer.write("    <location type=\"Directory\" includeAllPlatforms=\"false\" includeSource=\"true\" path=\"")
    writer.write(pluginsDir.toAbsolutePath().normalize().toString())
    writer.write("\"/>")
    writer.newLine()
    writer.write("  </locations>")
    writer.newLine()
    writer.write("</target>")
    writer.newLine()
  }
  logger.info("Wrote bundle pool target to ${targetFile.toAbsolutePath().normalize()}")
  return targetFile
}

private fun prepareBaselineWorkspace(outputRoot: Path, baselineTarget: Path): Pair<Path, Path> {
  val baselineWorkspace = outputRoot.resolve("baseline-workspace")
  Files.createDirectories(baselineWorkspace)
  val targetCopy = baselineWorkspace.resolve(baselineTarget.fileName)
  Files.copy(baselineTarget, targetCopy, java.nio.file.StandardCopyOption.REPLACE_EXISTING)
  return baselineWorkspace to targetCopy
}

private fun cleanBaselineWorkspace(workspaceDir: Path) {
  val pluginsDir = workspaceDir.resolve(".metadata").resolve(".plugins")
  val resourceDir = pluginsDir.resolve("org.eclipse.core.resources")
  val jdtDir = pluginsDir.resolve("org.eclipse.jdt.core")
  if (Files.exists(resourceDir)) {
    resourceDir.toFile().deleteRecursively()
  }
  if (Files.exists(jdtDir)) {
    jdtDir.toFile().deleteRecursively()
  }
}

internal data class ApiAnalyzerInvocation(
  val launcherExecutable: Path,
  val configurationDir: String,
  val dataDir: String,
  val applicationId: String,
  val args: List<String>,
  val logFile: Path?
)

internal data class ApiAnalyzerRuntime(
  val launcherExecutable: Path,
  val configurationDir: Path,
  val dataDir: Path
)

data class EquinoxAppInvocation(
  val launcherExecutable: Path,
  val configurationDir: String,
  val dataDir: String,
  val applicationId: String,
  val args: List<String>,
  val logFile: Path? = null
)

data class EquinoxAppRuntime(
  val launcherExecutable: Path,
  val configurationDir: Path,
  val dataDir: Path
)

internal const val DIRECT_API_ANALYZER_APPLICATION_ID = "cn.varsa.pde.api_analyzer"
// All three applications live in the one app bundle (cn.varsa.pde) of the shared pde runtime.
internal const val WORKSPACE_SETUP_APPLICATION_ID = "cn.varsa.pde.workspace_setup"
internal const val JDT_BUILD_APPLICATION_ID = "cn.varsa.pde.jdt_build"

internal data class BatchApiAnalyzerLaunchPlan(
  val inputPath: Path,
  val outputReportPaths: List<Path>,
  val invocation: ApiAnalyzerInvocation
)

/** One selected bundle's resolved artifact set, before folding it into the batch input. */
internal data class ResolvedAnalyzerBundleInput(
  val currentBundle: AnalyzerBundleArtifact,
  val dependencyArtifacts: List<AnalyzerBundleArtifact>,
  val baselineArtifacts: List<AnalyzerBundleArtifact>,
  val outputReportPath: Path,
  val apiFilterFile: Path? = null
)

internal fun resolveAnalyzerBundleInput(
  currentBundleSymbolicName: String,
  currentArtifacts: List<AnalyzerBundleArtifact>,
  dependencyArtifacts: List<AnalyzerBundleArtifact>,
  baselineArtifacts: List<AnalyzerBundleArtifact>,
  outputReportPath: Path,
  apiFilterFile: Path? = null
): ResolvedAnalyzerBundleInput {
  val currentMatches = currentArtifacts.filter { it.bundleSymbolicName == currentBundleSymbolicName }
  val currentBundle = when (currentMatches.size) {
    1 -> currentMatches.single()
    0 -> error("No current analyzer artifact for $currentBundleSymbolicName")
    else -> error("Multiple current analyzer artifacts for $currentBundleSymbolicName")
  }
  val currentPath = currentBundle.path.toAbsolutePath().normalize()
  return ResolvedAnalyzerBundleInput(
    currentBundle = currentBundle,
    dependencyArtifacts = dependencyArtifacts
      .filterNot { it.path.toAbsolutePath().normalize() == currentPath }
      .distinctBy { it.path.toAbsolutePath().normalize().toString() },
    baselineArtifacts = baselineArtifacts.distinctBy { it.path.toAbsolutePath().normalize().toString() },
    outputReportPath = outputReportPath,
    apiFilterFile = apiFilterFile
  )
}

internal fun writeBatchApiAnalyzerLaunchPlan(
  launcherExecutable: Path,
  configurationDir: String,
  dataDir: String,
  applicationId: String,
  inputPath: Path,
  input: BatchApiAnalyzerInput,
  logFile: Path? = null
): BatchApiAnalyzerLaunchPlan {
  inputPath.parent?.let { Files.createDirectories(it) }
  input.currentBundles.forEach { bundleInfo -> bundleInfo.outputReportPath.parent?.let { Files.createDirectories(it) } }
  Files.writeString(inputPath, BatchApiAnalyzerInputJson.write(input), StandardCharsets.UTF_8)
  return BatchApiAnalyzerLaunchPlan(
    inputPath = inputPath,
    outputReportPaths = input.currentBundles.map { it.outputReportPath },
    invocation = ApiAnalyzerInvocation(
      launcherExecutable = launcherExecutable,
      configurationDir = configurationDir,
      dataDir = dataDir,
      applicationId = applicationId,
      args = listOf("--input", inputPath.toString()),
      logFile = logFile
    )
  )
}

private fun runApiAnalyzer(
  invocation: ApiAnalyzerInvocation
): Int = runEquinoxApp(
  EquinoxAppInvocation(
    launcherExecutable = invocation.launcherExecutable,
    configurationDir = invocation.configurationDir,
    dataDir = invocation.dataDir,
    applicationId = invocation.applicationId,
    args = invocation.args,
    logFile = invocation.logFile
  )
)

internal fun buildApiAnalyzerCommand(
  invocation: ApiAnalyzerInvocation,
  javaBin: String = resolveJavaBin()
): List<String> = buildEquinoxAppCommand(
  EquinoxAppInvocation(
    launcherExecutable = invocation.launcherExecutable,
    configurationDir = invocation.configurationDir,
    dataDir = invocation.dataDir,
    applicationId = invocation.applicationId,
    args = invocation.args,
    logFile = invocation.logFile
  ),
  javaBin
)

internal fun buildEquinoxAppCommand(
  invocation: EquinoxAppInvocation,
  javaBin: String = resolveJavaBin()
): List<String> {
  val command = mutableListOf(
    javaBin,
    "-jar",
    invocation.launcherExecutable.toString(),
    "-nosplash",
    "-consoleLog",
    "-configuration",
    invocation.configurationDir,
    "-data",
    invocation.dataDir,
    "-application",
    invocation.applicationId
  )
  command.addAll(invocation.args)
  return command
}

private fun runEquinoxApp(
  invocation: EquinoxAppInvocation
): Int {
  val command = buildEquinoxAppCommand(invocation)
  val process = ProcessBuilder(command).apply {
    redirectErrorStream(true)
    if (invocation.logFile != null) {
      invocation.logFile.parent?.let { Files.createDirectories(it) }
      redirectOutput(invocation.logFile.toFile())
    } else {
      inheritIO()
    }
  }.start()
  val exitCode = process.waitFor()
  if (exitCode != 0) {
    logger.severe("Equinox app ${invocation.applicationId} exited with code $exitCode")
  }
  return exitCode
}

/**
 * Prepares a launch of [applicationId] in the shared pde runtime that `pde runtimes install` put into the user cache
 * (see [PdeRuntime]), or logs the missing-runtime error naming [command] and returns null.
 *
 * The runtime's `plugins/` directory is shared and never written to. Each application gets its own configuration and
 * `-data` area under `<outputRoot>/runtime/<application>/`, whose `bundles.info` points into the shared `plugins/`.
 * A stamp file records which runtime, and which version of this configuration layout, the configuration was written
 * for; while it matches, the configuration area (bundle caches, resolver state) is reused. [cleanRuntime], a different
 * runtime or a new layout rewrites it.
 */
internal fun resolveInstalledEquinoxAppRuntime(
  outputRoot: Path,
  applicationId: String,
  command: String,
  cleanRuntime: Boolean = false,
  pdeRuntime: PdeRuntime = PdeRuntime.current()
): EquinoxAppRuntime? {
  val installed = pdeRuntime.installed()
  if (installed == null) {
    logger.severe(PdeRuntime.missingMessage(command, pdeRuntime))
    return null
  }
  removeLegacyRuntimeExtractions(outputRoot)
  val appRoot = outputRoot.resolve("runtime").resolve(applicationId)
  val configurationDir = appRoot.resolve("configuration")
  val stampFile = appRoot.resolve(EQUINOX_RUNTIME_STAMP_FILE)
  val stamp = "runtime=${installed.dir.toAbsolutePath().normalize()}\nversion=${installed.version}\n" +
    "layout=$EQUINOX_RUNTIME_CONFIGURATION_LAYOUT\n"
  val upToDate = !cleanRuntime && Files.isRegularFile(configurationDir.resolve("config.ini")) &&
    runCatching { Files.readString(stampFile, StandardCharsets.UTF_8) }.getOrNull() == stamp
  if (!upToDate) {
    recreateDirectory(configurationDir)
    ensureEquinoxAppRuntimeConfiguration(installed.dir, configurationDir, applicationId)
    Files.writeString(stampFile, stamp, StandardCharsets.UTF_8)
    logger.fine("Wrote Equinox configuration for $applicationId to ${configurationDir.toAbsolutePath().normalize()}")
  }
  val launcher = findRuntimeBundle(installed.plugins, "org.eclipse.equinox.launcher")
  if (launcher == null) {
    logger.severe("The pde runtime at ${installed.dir} has no org.eclipse.equinox.launcher; reinstall it with 'pde runtimes install --force'.")
    return null
  }
  val workspace = appRoot.resolve("workspace")
  Files.createDirectories(workspace)
  return EquinoxAppRuntime(launcherExecutable = launcher, configurationDir = configurationDir, dataDir = workspace)
}

/** Drops the per-workspace runtime extractions of pde versions that shipped the runtimes in the distribution. */
private fun removeLegacyRuntimeExtractions(outputRoot: Path) {
  if (!Files.isDirectory(outputRoot)) return
  Files.list(outputRoot).use { stream ->
    stream.filter { Files.isDirectory(it) && it.fileName.toString().matches(Regex("runtime-[a-z-]+-runtime\\.zip")) }.toList()
  }.forEach { legacy ->
    runCatching { recreateDirectory(legacy); Files.delete(legacy) }
      .onSuccess { logger.info("Removed outdated runtime extraction ${legacy.toAbsolutePath().normalize()}") }
  }
}

private fun resolvePackagedApiAnalyzerRuntime(outputRoot: Path): ApiAnalyzerRuntime? =
  resolveInstalledEquinoxAppRuntime(outputRoot, DIRECT_API_ANALYZER_APPLICATION_ID, "pde api-baseline check")?.let {
    ApiAnalyzerRuntime(it.launcherExecutable, it.configurationDir, it.dataDir)
  }

internal const val EQUINOX_RUNTIME_STAMP_FILE = ".runtime-stamp"

/**
 * The version of the configuration [ensureEquinoxAppRuntimeConfiguration] writes. Raise it when the configuration
 * changes in a way the framework's persisted state doesn't pick up by itself, such as which bundles are marked
 * started: Equinox keeps a bundle's start setting in its storage, so a rewritten `bundles.info` alone doesn't undo it.
 */
private const val EQUINOX_RUNTIME_CONFIGURATION_LAYOUT = 2

private fun recreateDirectory(path: Path) {
  if (Files.exists(path)) {
    Files.walk(path).use { stream ->
      stream.sorted(Comparator.reverseOrder()).forEach(Files::delete)
    }
  }
  Files.createDirectories(path)
}

private fun ensureEquinoxAppRuntimeConfiguration(runtimeRoot: Path, configDir: Path, applicationId: String): Path {
  Files.createDirectories(configDir)
  val bundlesInfo = configDir.resolve("org.eclipse.equinox.simpleconfigurator").resolve("bundles.info")
  Files.createDirectories(bundlesInfo.parent)
  writeEquinoxAppBundlesInfo(bundlesInfo, runtimeRoot.resolve("plugins"))
  writeEquinoxAppConfigIni(configDir.resolve("config.ini"), runtimeRoot, bundlesInfo, applicationId)
  return configDir
}

private fun writeEquinoxAppConfigIni(configIni: Path, runtimeRoot: Path, bundlesInfo: Path, applicationId: String) {
  val framework = findRuntimeBundle(runtimeRoot.resolve("plugins"), "org.eclipse.osgi")
    ?: throw IllegalStateException("Unable to locate org.eclipse.osgi in ${runtimeRoot.resolve("plugins")}")
  val osgiBundles = buildList {
    add("org.eclipse.equinox.simpleconfigurator@1:start")
    if (findRuntimeBundle(runtimeRoot.resolve("plugins"), "org.apache.felix.scr") != null) {
      add("org.apache.felix.scr@2:start")
    }
  }.joinToString(",")
  Files.writeString(
    configIni,
    listOf(
      "#Configuration File",
      "eclipse.application=$applicationId",
      "eclipse.p2.data.area=@config.dir/.p2",
      "org.eclipse.equinox.simpleconfigurator.configUrl=${bundlesInfo.toUri()}",
      "org.eclipse.update.reconcile=false",
      "osgi.bundles=$osgiBundles",
      "osgi.bundles.defaultStartLevel=4",
      "osgi.configuration.cascaded=false",
      "osgi.framework=${framework.toUri()}",
      "osgi.install.area=${runtimeRoot.toUri()}"
    ).joinToString(System.lineSeparator()) + System.lineSeparator(),
    StandardCharsets.UTF_8
  )
}

/**
 * Lists every bundle of the shared runtime in `bundles.info` and marks it started unless it has a lazy activation
 * policy. A lazy bundle is left unmarked, so Equinox keeps its activation policy and activates it on first use; the
 * exception is `org.eclipse.core.runtime`, which the application launcher needs started, as in Eclipse's own
 * configurations. Marking a lazy bundle started makes simpleconfigurator start it eagerly, and with no lazy bundle
 * left Equinox stops the bundles at framework shutdown in reverse install order instead of reverse dependency order:
 * `org.eclipse.equinox.registry` then stops before `org.eclipse.debug.core`, whose `stop()` reads the extension
 * registry.
 */
private fun writeEquinoxAppBundlesInfo(bundlesInfo: Path, plugins: Path) {
  val entries = Files.list(plugins).use { stream ->
    stream
      .map { path ->
        readRuntimeBundleMetadata(path)?.let { metadata ->
          RuntimeBundleEntry(metadata.bsn, metadata.version, runtimeBundleLocation(path), started = !metadata.lazy || metadata.bsn == "org.eclipse.core.runtime")
        }
      }
      .filter { it != null }
      .map { it!! }
      .filter { it.bsn != "org.eclipse.equinox.launcher" }
      .sorted(Comparator.comparing(RuntimeBundleEntry::bsn))
      .toList()
  }
  Files.writeString(
    bundlesInfo,
    (listOf("#version=1") + entries.map { "${it.bsn},${it.version},${it.location},4,${it.started}" })
      .joinToString(System.lineSeparator()) + System.lineSeparator(),
    StandardCharsets.UTF_8
  )
}

private fun findRuntimeBundle(plugins: Path, bsn: String): Path? = Files.list(plugins).use { stream ->
  stream.filter { readRuntimeBundleMetadata(it)?.bsn == bsn }.findFirst().orElse(null)
}

private fun readRuntimeBundleMetadata(path: Path): RuntimeBundleMetadata? {
  val manifest = if (Files.isDirectory(path)) {
    path.resolve("META-INF").resolve("MANIFEST.MF").takeIf(Files::isRegularFile)?.inputStream()?.use(::Manifest)
  } else {
    runCatching { java.util.jar.JarFile(path.toFile()).use { it.manifest } }.getOrNull()
  } ?: return null
  val attrs = manifest.mainAttributes
  val bsn = attrs.getValue("Bundle-SymbolicName")?.substringBefore(';')?.trim().orEmpty()
  val version = attrs.getValue("Bundle-Version")?.trim().orEmpty()
  if (bsn.isBlank() || version.isBlank()) return null
  val lazy = attrs.getValue("Bundle-ActivationPolicy")?.substringBefore(';')?.trim() == "lazy"
  return RuntimeBundleMetadata(bsn, version, lazy)
}

private fun runtimeBundleLocation(path: Path): String {
  val uri = path.toUri().toString()
  return if (Files.isDirectory(path) && !uri.endsWith("/")) "$uri/" else uri
}

private data class RuntimeBundleMetadata(val bsn: String, val version: String, val lazy: Boolean)
private data class RuntimeBundleEntry(val bsn: String, val version: String, val location: String, val started: Boolean)

private fun resolveP2DirectorLauncher(
  installPath: Path?,
  installerPath: Path?,
  targetDefinition: Path?
): Path? {
  val candidates = mutableListOf<Path>()
  if (installPath != null) {
    candidates.add(installPath.resolve("eclipse"))
    candidates.add(installPath.resolve("launcher"))
    candidates.add(installPath.resolve(".target").resolve("install").resolve("eclipse"))
    candidates.add(installPath.resolve(".target").resolve("install").resolve("launcher"))
  }
  val installerRoot = when {
    installerPath == null -> null
    Files.isDirectory(installerPath) -> installerPath
    Files.isRegularFile(installerPath) -> installerPath.parent
    else -> installerPath
  }
  if (installerRoot != null) {
    candidates.add(installerRoot.resolve("eclipse"))
    candidates.add(installerRoot.resolve("launcher"))
    candidates.add(installerRoot.resolve(".target").resolve("install").resolve("eclipse"))
    candidates.add(installerRoot.resolve(".target").resolve("install").resolve("launcher"))
  }
  candidates.firstOrNull { Files.exists(it) }?.let { return it }

  val roots = buildList {
    if (installPath != null) add(installPath)
    if (installerRoot != null) {
      add(installerRoot)
      add(installerRoot.resolve(".target"))
    }
    if (targetDefinition != null) {
      targetDefinition.parent?.let { add(it) }
    }
  }
  roots.forEach { root ->
    if (Files.isDirectory(root)) {
      Files.newDirectoryStream(root).use { stream ->
        stream.filter { Files.isDirectory(it) && it.fileName.toString().startsWith("standalone-install-") }
          .map { it.resolve("eclipse") }
          .filter { Files.exists(it) }
          .sortedBy { it.toAbsolutePath().normalize().toString() }
          .lastOrNull()
          ?.let { return it }
      }
    }
  }
  return null
}

private fun logPlanSummary(planResult: LaunchPlanner.PlanResult) {
  logger.info("Launch plan built:")
  logger.info("  bundles: ${planResult.plan.bundles.size}")
  logger.info("  workspace bundles: ${planResult.plan.bundles.count { it.isWorkspace }}")
  logger.info("  problems: ${planResult.problemsByScope.values.sumOf { it.size }}")
  if (planResult.problemsByScope.isNotEmpty()) {
    val details = buildString {
      planResult.problemsByScope.forEach { (scope, probs) ->
        appendLine("$scope:")
        probs.forEach { p ->
          appendLine("  - [${p.type}] ${p.symbol}${p.range?.let { " $it" } ?: ""}: ${p.message}")
        }
      }
      val hints = buildResolutionHints(planResult)
      if (hints.isNotEmpty()) {
        appendLine("Potential root causes:")
        hints.forEach { hint -> appendLine("  - $hint") }
      }
    }
    logger.warning(
      ("Launch plan has unresolved bundles/dependencies; continuing anyway.\n$details").trim()
    )
  }
}

private fun buildResolutionHints(planResult: LaunchPlanner.PlanResult): List<String> {
  val workspaceByBsn = planResult.selectedBundles
    .filter { it.isWorkspace }
    .associateBy { it.bsn }
  if (workspaceByBsn.isEmpty()) return emptyList()

  val hints = linkedSetOf<String>()
  planResult.problemsByScope.forEach { (scope, problems) ->
    problems.forEach { problem ->
      val workspaceBundle = workspaceByBsn[problem.symbol] ?: return@forEach
      val requestedRange = problem.range ?: return@forEach
      if (!requestedRange.includes(workspaceBundle.version)) {
        val firstHop = when {
          scope == "Launch Plan" -> ""
          scope == problem.symbol -> ""
          else -> "First hop: $scope -> ${problem.symbol} $requestedRange. "
        }
        hints +=
          firstHop +
            "Workspace override for ${problem.symbol} in scope '$scope' does not satisfy $requestedRange " +
            "(selected ${workspaceBundle.version} from ${workspaceBundle.path})."
      }
    }
  }
  return hints.toList()
}

private fun applyOsgiDebug(context: LaunchConfigContext, osgiDebug: Boolean): LaunchConfigContext {
  if (!osgiDebug) return context
  val programArgs = context.runtime.programArgs.toMutableList()
  if (!programArgs.contains("-debug")) {
    programArgs += "-debug"
  }
  return context.copy(runtime = context.runtime.copy(programArgs = programArgs))
}


private fun collectTargetBundles(targetIndex: TargetPlatformIndex, excludedBsns: Set<String> = emptySet()): List<TargetResolvedBundle> {
  return targetIndex.bundlesByBsn()
    .entries
    .flatMap { (bsn, nav) ->
      if (excludedBsns.contains(bsn)) emptyList() else nav.values
    }
    .filter { it.manifest.eclipseSourceBundle == null }
    .distinctBy { it.location.toAbsolutePath().normalize().toString() }
    .sortedBy { it.location.toString() }
}

private fun selectedTargetBundlesForAnalyzer(
  dependencyPlan: LaunchPlanner.PlanResult,
  targetIndex: TargetPlatformIndex,
  extraRequirerManifests: List<BundleManifest> = emptyList(),
  extraSeedBundles: List<TargetResolvedBundle> = emptyList()
): List<TargetResolvedBundle> {
  val targetBundlesByPath = collectTargetBundles(targetIndex)
    .associateBy { it.location.toAbsolutePath().normalize().toString() }
  val selected = (
    dependencyPlan.selectedBundles
      .filterNot { it.isWorkspace }
      .mapNotNull { targetBundlesByPath[it.path.toAbsolutePath().normalize().toString()] } + extraSeedBundles
    ).distinctBy { it.location.toAbsolutePath().normalize().toString() }
  return augmentTargetBundlesForRequireBundleProviders(selected, targetIndex, extraRequirerManifests)
}

/**
 * LaunchPlanner's selection (see [selectedTargetBundlesForAnalyzer]) picks exactly ONE artifact
 * per bundle-symbolic-name across the whole workspace, which is correct for an actual runnable
 * OSGi launch (`pde run`/`pde compile`) but wrong for API analysis: different bundles pulled into
 * the analyzer's dependency set can Require-Bundle disjoint, non-overlapping version ranges of
 * the very same BSN (e.g. one needs guava [19.0.0,20.0.0), another needs whatever range resolves
 * to 33.4.8.jre), and only one of those versions survives the single-version-per-BSN selection.
 *
 * This walks the Require-Bundle headers of [selected] plus [extraRequirerManifests] (typically the
 * workspace bundles being analyzed), and for any requirement not satisfied by an already-selected
 * provider, looks up [targetIndex] for any other version of that BSN that does satisfy the range
 * and adds it ADDITIONALLY (never replacing the originally selected version, since other requirers
 * may still need that one). Newly-added target bundles are themselves enqueued and their own
 * Require-Bundle headers walked too -- a full fixed-point closure, not just one level. A single
 * level was tried first and is NOT sufficient in practice: real target platforms contain large
 * bundles (e.g. org.knime.core) whose own Require-Bundle closure is many bundles deep, and PDE API
 * Tools reports the whole component as unresolved if any of that closure is missing, even when the
 * component itself is present. The closure is bounded by the (finite) target platform BSN space and
 * guarded by [byPath], so it always terminates even with cyclic Require-Bundle graphs.
 *
 * Symmetrically, every host bundle that ends up in the closure (whether originally [selected] or
 * pulled in transitively via Require-Bundle) also pulls in any target-platform fragment whose
 * `Fragment-Host` resolves to it. Fragments are only attached to a host at runtime -- they are
 * never referenced via Require-Bundle -- so without this a fragment can be entirely missing from
 * the analyzer's dependency set even though it is genuinely present in the target platform, making
 * `component-resolution` results for the host (and its dependents) incomplete. Fragments hosting
 * other fragments is not valid OSGi/PDE, so the fragment closure is not itself walked for further
 * Fragment-Host matches -- only its own Require-Bundle headers are resolved, same as any other bundle.
 *
 * The closure also walks mandatory Import-Package requirements, not just Require-Bundle: a bundle
 * several Require-Bundle hops deep can depend on a package via Import-Package alone (no
 * Require-Bundle edge at all), and PDE API Tools marks the whole component chain unresolved if that
 * provider is missing, even though it is genuinely present in the target platform. Optional imports
 * (`resolution:=optional`) are skipped, matching [cn.varsa.pde.resolver.manifest.importedPackageAndVersion]'s
 * own mandatory-only filtering.
 *
 * Finally, the closure walks mandatory Require-Capability requirements the same way (e.g.
 * `slf4j.api` requiring the `osgi.extender=osgi.serviceloader.processor` capability that
 * `org.apache.aries.spifly.dynamic.bundle` provides). Require-Capability filters are arbitrary LDAP
 * expressions rather than a simple BSN+range or package+range lookup, so matching is delegated to
 * [org.osgi.framework.Filter] against each candidate's typed Provide-Capability attributes, instead
 * of hand-rolling filter evaluation.
 */
internal fun augmentTargetBundlesForRequireBundleProviders(
  selected: List<TargetResolvedBundle>,
  targetIndex: TargetPlatformIndex,
  extraRequirerManifests: List<BundleManifest> = emptyList()
): List<TargetResolvedBundle> {
  val byPath = linkedMapOf<String, TargetResolvedBundle>()
  selected.forEach { byPath[it.location.toAbsolutePath().normalize().toString()] = it }

  val providers = mutableMapOf<String, MutableSet<Version>>()
  selected.forEach { bundle ->
    val bsn = bundle.manifest.bundleSymbolicName?.key ?: return@forEach
    providers.getOrPut(bsn) { mutableSetOf() } += bundle.manifest.bundleVersion
  }

  val fragmentsByHostBsn: Map<String, List<Pair<VersionRange, TargetResolvedBundle>>> =
    collectTargetBundles(targetIndex)
      .mapNotNull { candidate ->
        candidate.manifest.fragmentHostAndVersionRange()?.let { (hostBsn, range) -> hostBsn to (range to candidate) }
      }
      .groupBy({ it.first }, { it.second })

  val queue = ArrayDeque<TargetResolvedBundle>()
  val satisfiedCapabilityRequirements = mutableSetOf<Pair<String, String>>()

  fun addCandidate(bsn: String, candidate: TargetResolvedBundle) {
    val key = candidate.location.toAbsolutePath().normalize().toString()
    if (byPath.putIfAbsent(key, candidate) == null) {
      providers.getOrPut(bsn) { mutableSetOf() } += candidate.manifest.bundleVersion
      queue += candidate
    }
  }

  fun resolveRequirements(manifest: BundleManifest) {
    manifest.requiredBundleAndVersion().forEach { (requiredBsn, range) ->
      val satisfied = providers[requiredBsn]?.any { range.includes(it) } == true
      if (satisfied) return@forEach
      val candidate = targetIndex.get(requiredBsn, range) ?: return@forEach
      addCandidate(requiredBsn, candidate)
    }
    manifest.importedPackageAndVersion().forEach { (pkg, range) ->
      val candidate = targetIndex.exportedBundlesByPackageNav()[pkg]
        ?.descendingMap()?.entries?.firstOrNull { range.includes(it.key) }?.value ?: return@forEach
      val bsn = candidate.manifest.bundleSymbolicName?.key ?: return@forEach
      val satisfied = providers[bsn]?.contains(candidate.manifest.bundleVersion) == true
      if (satisfied) return@forEach
      addCandidate(bsn, candidate)
    }
    manifest.requireCapabilityClauses().forEach { requirement ->
      val filterString = requirement.directive["filter"] ?: return@forEach
      val memoKey = requirement.namespace to filterString
      if (!satisfiedCapabilityRequirements.add(memoKey)) return@forEach
      val filter = runCatching { FrameworkUtil.createFilter(filterString) }.getOrNull() ?: return@forEach
      val (candidate, _) = targetIndex.providersByCapabilityNamespace()[requirement.namespace]
        ?.firstOrNull { (_, clause) -> filter.matches(java.util.Hashtable(clause.attribute)) } ?: return@forEach
      val bsn = candidate.manifest.bundleSymbolicName?.key ?: return@forEach
      addCandidate(bsn, candidate)
    }
  }

  fun resolveFragments(bundle: TargetResolvedBundle) {
    val bsn = bundle.manifest.bundleSymbolicName?.key ?: return
    val version = bundle.manifest.bundleVersion
    fragmentsByHostBsn[bsn]?.forEach { (range, fragment) ->
      if (!range.includes(version)) return@forEach
      val key = fragment.location.toAbsolutePath().normalize().toString()
      if (byPath.putIfAbsent(key, fragment) == null) {
        val fragmentBsn = fragment.manifest.bundleSymbolicName?.key
        if (fragmentBsn != null) providers.getOrPut(fragmentBsn) { mutableSetOf() } += fragment.manifest.bundleVersion
        queue += fragment
      }
    }
  }

  selected.forEach { resolveRequirements(it.manifest); resolveFragments(it) }
  extraRequirerManifests.forEach { resolveRequirements(it) }
  while (queue.isNotEmpty()) {
    val next = queue.removeFirst()
    resolveRequirements(next.manifest)
    resolveFragments(next)
  }

  return byPath.values.toList()
}

private fun selectedWorkspaceBundlesForAnalyzer(
  dependencyPlan: LaunchPlanner.PlanResult,
  workspaceBundles: List<WorkspaceBundleDescriptor>,
  currentBundleSymbolicName: String
): List<WorkspaceBundleDescriptor> {
  val workspaceByBsn = workspaceBundles.mapNotNull { descriptor ->
    descriptor.manifest.bundleSymbolicName?.key?.let { it to descriptor }
  }.toMap()
  return dependencyPlan.selectedBundles
    .filter { it.isWorkspace && it.bsn != currentBundleSymbolicName }
    .mapNotNull { workspaceByBsn[it.bsn] }
    .distinctBy { it.path.toAbsolutePath().normalize().toString() }
}

private fun logAnalyzerArtifactDiagnostics(scope: String, diagnostics: List<AnalyzerArtifactDiagnostic>): Boolean {
  var hasErrors = false
  diagnostics.forEach { diagnostic ->
    val prefix = if (diagnostic.bundleSymbolicName != null) {
      "[$scope] ${diagnostic.bundleSymbolicName}: "
    } else {
      "[$scope] "
    }
    val message = prefix + diagnostic.message
    when (diagnostic.severity) {
      AnalyzerArtifactDiagnosticSeverity.INFO -> logger.info(message)
      AnalyzerArtifactDiagnosticSeverity.WARNING -> logger.warning(message)
      AnalyzerArtifactDiagnosticSeverity.ERROR -> {
        hasErrors = true
        logger.severe(message)
      }
    }
  }
  return !hasErrors
}

private fun prepareLaunch(
  context: LaunchConfigContext,
  targetArgs: TargetLaunchArgs?,
  extraProgramArgs: List<String> = emptyList(),
  includeDevProperties: Boolean = true
): PreparedLaunch {
  val profilePath = resolveProfilePath(context)
    ?: error(
      "Target profile path missing in YAML config. Add a target section to pde.yaml " +
        "(set target.profileId + target.p2Path). See docs/config-yaml.md#target."
    )
  if (!Files.exists(profilePath)) {
    error(Prerequisites.targetNotInstalled(profilePath))
  }
  // After the target check: `pde compile` needs the installed target too.
  val workspaceInputs = resolveCompiledWorkspaceInputs(context)
  val targetIndex = TargetPlatformCache.buildWithCache(listOf(profilePath))
  val layoutResolution = LaunchLayoutResolver.resolve(context)
  val layout = layoutResolution.layout
  LaunchLayoutResolver.cleanIfRequested(layout, false)
  val setup = planLaunch(context, targetIndex, workspaceInputs)
  val planResult = setup.planResult
  val fallbackConfig = loadExistingConfig(profilePath)
  writeLaunchArtifacts(context, layout, planResult, setup.options, profilePath, fallbackConfig, setup.extraProperties)
  val launcherJar = resolveLauncherJar(targetIndex)
  val command = assembleCommand(
    context,
    layout,
    targetArgs,
    planResult,
    launcherJar,
    extraProgramArgs,
    includeDevProperties
  )
  return PreparedLaunch(command, planResult, layout)
}

/**
 * The workspace bundles of [context] for a command that launches them. A bundle with Java sources but no
 * compiled classes, whether its class roots are empty or don't exist yet, fails with a
 * [WorkspaceModuleException] that names `pde compile`.
 */
private fun resolveCompiledWorkspaceInputs(context: LaunchConfigContext): cn.varsa.pde.resolver.launch.WorkspaceInputs {
  val inputs = try {
    WorkspaceModuleResolver.resolve(context)
  } catch (e: cn.varsa.pde.resolver.workspace.MissingCompiledClassesException) {
    throw WorkspaceModuleException("${e.message}. ${Prerequisites.runFirst("pde compile")}")
  }
  // The resolver skips class roots that don't exist, so a bundle that was never compiled has no dev classpath.
  val neverCompiled = inputs.descriptors
    .filter { hasJavaSources(it.sourceRoots) }
    .map { it.manifest.bundleSymbolicName?.key ?: it.path.fileName.toString() }
    .filter { it !in inputs.devProperties }
  if (neverCompiled.isNotEmpty()) {
    throw WorkspaceModuleException(
      "No compiled classes found for workspace bundle(s) ${neverCompiled.joinToString(", ")}. " +
        Prerequisites.runFirst("pde compile")
    )
  }
  return inputs
}

private fun hasJavaSources(sourceRoots: List<Path>): Boolean = sourceRoots.any { root ->
  Files.isDirectory(root) && Files.walk(root).use { paths -> paths.anyMatch { it.toString().endsWith(".java") } }
}

/** The plan of one launch, with the launcher options and extra config.ini properties that go with it. */
internal class LaunchPlanSetup(
  val options: LauncherOptions,
  val planResult: LaunchPlanner.PlanResult,
  val extraProperties: Map<String, String>
)

/**
 * Plans [context]'s selected launch: every target bundle is in the plan, the workspace bundles' resolved
 * closures take precedence over target bundles of the same name, and the default and target-definition
 * startup levels apply. `pde run` and `pde prepare-run` both write this plan.
 */
internal fun planLaunch(
  context: LaunchConfigContext,
  targetIndex: TargetPlatformIndex,
  workspaceInputs: WorkspaceInputs
): LaunchPlanSetup {
  val targetDefinitionStartupLevels = loadTargetDefinitionStartupLevels(context)
  val requestedStartupLevels = DEFAULT_STARTUP_LEVELS
  val combinedStartup = defaultStartupLevelsForTarget(targetIndex.bundlesByBsn().keys) +
    targetDefinitionStartupLevels +
    requestedStartupLevels
  val resolverWhitelist = defaultWhitelistPrefixes()
  val hasWorkspaceModules = workspaceInputs.descriptors.isNotEmpty()
  val workspaceEntries = if (hasWorkspaceModules) {
    workspaceInputs.descriptors
  } else {
    listOfNotNull(syntheticEntry(context, targetIndex))
  }
  val supplementalBundles = targetIndex.bundlesByBsn().flatMap { (bsn, nav) ->
    nav.entries
      .map { it.key to it.value }
      .filter { (_, bundle) -> bundle.manifest.eclipseSourceBundle == null }
      .map { (version, bundle) ->
        LaunchEnvironment.SupplementalBundle(bsn, version, bundle.location, isWorkspace = false)
      }
  }
  val devProperties = workspaceInputs.devProperties
  val extraBundles = configuredExtraBundles(context)
  val pinnedVersions = configuredPinnedVersions(context)
  val env = LaunchEnvironment(
    targetIndex = targetIndex,
    workspaceEntries = workspaceEntries,
    devProperties = devProperties,
    libraryBundles = supplementalBundles,
    resolverOptions = ResolveOptions(
      whitelistPrefixes = resolverWhitelist,
      preferWorkspace = hasWorkspaceModules,
      includeHostsForFragments = true,
      pinnedVersions = pinnedVersions,
      extraBundles = extraBundles
    ),
    requiredStartupBundles = combinedStartup.keys,
    startupLevels = combinedStartup,
    autoStartBundles = combinedStartup.keys.associateWith { true }
  )
  val productId = context.runtime.product?.takeUnless { it.isBlank() }
  val options = LauncherOptions(
    product = productId,
    application = context.runtime.application,
    splashBSN = context.runtime.splash,
    autoStartDefault = false
  )
  val planResult = LaunchPlanner.build(env, options)
  val extraProperties = buildMap {
    val splash = context.runtime.splash?.takeIf { it.isNotBlank() }
    if (splash != null) {
      val bundle = targetIndex.get(splash)
        ?: targetIndex.get(splash.substringBeforeLast('.', missingDelimiterValue = splash))
      if (bundle != null) {
        put("osgi.splashPath", bundle.location.toUri().toString())
      } else {
        logger.warning("Splash bundle '$splash' not found in target platform; osgi.splashPath will be omitted.")
      }
    }
  }
  return LaunchPlanSetup(options, planResult, extraProperties)
}

/**
 * A fragment bundle has no classloader of its own, so the PDE test runner's
 * `bundle.loadClass(testClass)` throws "Can not load a class from a fragment bundle". When
 * `-testpluginname` names a fragment, rewrite it to the fragment's host (e.g.
 * `org.knime.core.workflow.tests` -> `org.knime.core`); the host's classloader loads the
 * fragment's classes.
 */
private fun rewriteFragmentTestPluginNameToHost(
  programArgs: MutableList<String>,
  planResult: LaunchPlanner.PlanResult
) {
  val idx = programArgs.indexOf("-testpluginname")
  if (idx < 0 || idx + 1 >= programArgs.size) return
  val bsn = programArgs[idx + 1]
  val host = planResult.selectedBundles.firstOrNull { it.bsn == bsn }?.fragmentHost ?: return
  logger.info("-testpluginname '$bsn' is a fragment; using host '$host' so its classes can be loaded.")
  programArgs[idx + 1] = host
}

private fun assembleCommand(
  context: LaunchConfigContext,
  layout: LaunchLayout,
  targetArgs: TargetLaunchArgs?,
  planResult: LaunchPlanner.PlanResult,
  launcherJar: Path,
  extraProgramArgs: List<String> = emptyList(),
  includeDevProperties: Boolean = true
): List<String> {
  val javaBin = resolveJavaBin(context.runtime.env)
  val configVmArgs = expandArgs(context.runtime.vmArgs)
  val configProgramArgs = expandArgs(context.runtime.programArgs)
  val vmArgs = mutableListOf<String>().apply {
    addAll(targetArgs?.vmArgs ?: emptyList())
    addAll(configVmArgs)
    addAll(buildDebugVmArgs(context, this))
  }
  val programArgs = mutableListOf<String>().apply {
    addAll(targetArgs?.programArgs ?: emptyList())
    addAll(configProgramArgs)
  }
  rewriteFragmentTestPluginNameToHost(programArgs, planResult)
  val stdArgs = mutableListOf<String>().apply {
    if (context.clean) {
      add("-clean")
    }
    addAll(listOf(
      "-os", currentOsgiOs(),
      "-ws", currentOsgiWs(),
      "-arch", currentOsgiArch(),
      "-nl", "en_GB"
    ))
  }
  if (context.clean && context.runtime.configDir != null) {
    logger.info("Using -clean with persistent configDir '${context.runtime.configDir}'; OSGi framework state will be rebuilt.")
  }
  val launchArgs = mutableListOf<String>().apply {
    addAll(programArgs)
    addAll(stdArgs)
    add("-name")
    add("Eclipse")
    context.runtime.splash?.takeIf { it.isNotBlank() }?.let {
      add("-showsplash")
      add(it)
    }
    add("-application")
    add(context.runtime.application ?: error("application missing"))
    context.runtime.product?.takeUnless { it.isBlank() }?.let {
      add("-product")
      add(it)
    }
    add("-data")
    add(layout.dataDir.toString())
    add("-configuration")
    add(layout.configDir.toUri().toString())
    if (includeDevProperties) {
      add("-dev")
      add(layout.devPropertiesFile.toUri().toString())
    }
    add("-consoleLog")
    addAll(extraProgramArgs)
  }
  return buildList {
    add(javaBin)
    addAll(vmArgs)
    add("-classpath")
    add(launcherJar.toString())
    add("org.eclipse.equinox.launcher.Main")
    addAll(launchArgs)
  }
}

internal fun buildDebugVmArgs(context: LaunchConfigContext, existingVmArgs: List<String>): List<String> {
  if (!context.jvmDebug) return emptyList()
  if (context.jvmDebugRequiresPdeTestApp &&
    !context.runtime.application.equals(PDE_JUNIT_PLUGIN_TEST_APPLICATION, ignoreCase = true)
  ) return emptyList()
  if (existingVmArgs.any { it.contains("jdwp", ignoreCase = true) }) return emptyList()
  return listOf("-agentlib:jdwp=transport=dt_socket,server=y,suspend=y,address=*:$DEFAULT_TEST_DEBUG_PORT")
}

internal fun expandArgs(raw: List<String>): List<String> = raw.filter { it.isNotBlank() }

private fun resolveLauncherJar(targetIndex: cn.varsa.pde.resolver.index.TargetPlatformIndex): Path {
  return targetIndex.get("org.eclipse.equinox.launcher")?.location
    ?: error("Target platform lacks org.eclipse.equinox.launcher bundle")
}

private fun syntheticEntry(
  context: LaunchConfigContext,
  targetIndex: cn.varsa.pde.resolver.index.TargetPlatformIndex
): WorkspaceBundleDescriptor? {
  val bsn = context.runtime.product ?: context.runtime.application ?: return null
  val resolved = targetIndex.get(bsn)
    ?: targetIndex.get(bsn.substringBeforeLast('.', missingDelimiterValue = bsn))
    ?: error("Target platform does not contain bundle $bsn required for product/application")
  return WorkspaceBundleDescriptor(
    path = resolved.location,
    manifest = resolved.manifest,
    classPathEntries = listOf(resolved.location)
  )
}

private fun writeLaunchArtifacts(
  context: LaunchConfigContext,
  layout: LaunchLayout,
  planResult: LaunchPlanner.PlanResult,
  options: LauncherOptions,
  installArea: Path,
  fallbackConfig: Properties,
  extraProperties: Map<String, String>
) {
  val defaults = RuntimeLayoutWriter.Defaults(
    installArea = installArea,
    instanceArea = layout.dataDir,
    fallbackConfig = fallbackConfig,
    extraProperties = extraProperties
  )
  RuntimeLayoutWriter.write(layout.asRuntimeLayout(), planResult.plan, planResult.context, options, defaults)
}

private fun loadWorkspaceDescriptor(root: String): WorkspaceBundleDescriptor {
  val path = Paths.get(root)
  val manifestFile = path.resolve("META-INF/MANIFEST.MF").toFile()
  val manifest = manifestFile.inputStream().use { BundleManifest.parse(java.util.jar.Manifest(it)) }
  return WorkspaceBundleDescriptor(path, manifest)
}

private fun loadTargetDefinitionStartupLevels(context: LaunchConfigContext): Map<String, Int> {
  val defaultYaml = context.baseDir.resolve("startupLevels.yaml")
  val defaultYml = context.baseDir.resolve("startupLevels.yml")
  val legacyXml = context.baseDir.resolve("startupLevels.xml")
  val candidates = listOf(defaultYaml, defaultYml, legacyXml).distinct()
  candidates.forEach { candidate ->
    TargetDefinitionStartupParser.parse(candidate)?.let { return it }
  }
  return emptyMap()
}

private val DEFAULT_WHITELIST = setOf(
  "org.eclipse.jdt.annotation",
  "org.eclipse.io",
  "org.eclipse.swt"
)

private fun defaultWhitelistPrefixes(): Set<String> = if (isBundleWhitelistEnabled()) DEFAULT_WHITELIST else emptySet()

private fun isBundleWhitelistEnabled(): Boolean =
  java.lang.Boolean.getBoolean("pde.bundleWhitelist") ||
    System.getenv("PDE_BUNDLE_WHITELIST")?.toBooleanStrictOrNull() == true

private fun loadExistingConfig(profilePath: Path): Properties {
  val props = Properties()
  val configPath = profilePath.resolve("configuration").resolve("config.ini")
  if (Files.exists(configPath)) {
    configPath.toFile().inputStream().use { props.load(it) }
  }
  return props
}

private fun parseDevProperties(entries: List<String>): Map<String, List<String>> = entries
  .mapNotNull { raw ->
    val parts = raw.split('=')
    if (parts.size != 2) null
    else parts[0] to parts[1].split(',').filter { it.isNotBlank() }
  }
  .toMap()

fun discoverConfigFile(baseDir: Path = Paths.get("").toAbsolutePath()): Path? {
  val candidates = listOf(
    "pde.yaml",
    "launch.yaml",
    "launch.yml",
    "pde-launch.yaml",
    "pde-launch.yml"
  )
  var current = baseDir.toAbsolutePath().normalize()
  while (true) {
    for (candidate in candidates) {
      val candidatePath = current.resolve(candidate)
      if (Files.exists(candidatePath) && Files.isRegularFile(candidatePath)) {
        return candidatePath
      }
    }
    val parent = current.parent ?: break
    current = parent
  }
  return null
}

private fun resolveTargetArgs(
  context: LaunchConfigContext,
  targetDefinition: Path? = resolveTargetDefinition(context)
): TargetLaunchArgs? {
  val targetArgs = if (targetDefinition != null) {
    runCatching { TargetFileParser.parse(targetDefinition) }
      .onFailure { logger.warning("Failed to parse target file args: ${it.message}") }
      .getOrNull()
  } else null
  if (targetDefinition == null) {
    logger.warning("target.definition is not set; skipping target argument import.")
  }
  return targetArgs
}

private fun resolveTargetDefinition(context: LaunchConfigContext): Path? {
  val baseDir = context.baseDir
  val targetConfig = context.config.target
  val targetDefinition = targetConfig?.definition?.takeUnless { it.isBlank() }
    ?.let { baseDir.resolve(it).normalize() }
  if (targetDefinition != null) return targetDefinition
  val discovered = discoverTargetDefinition(baseDir)
  if (discovered != null) {
    logger.info("Discovered target definition at ${discovered.toAbsolutePath()}")
  }
  return discovered
}

private fun discoverTargetDefinition(baseDir: Path): Path? {
  if (!Files.isDirectory(baseDir)) return null
  val matches = Files.newDirectoryStream(baseDir, "*.target").use { stream ->
    stream.toList()
  }
  return when {
    matches.isEmpty() -> null
    matches.size == 1 -> matches.first().toAbsolutePath().normalize()
    else -> error("Multiple .target files found in $baseDir; set target.definition explicitly.")
  }
}

/**
 * Fails when the target installer exited with 0 but the profile has no installed artifacts. Installers before
 * real exit codes reported success when an update site was unreachable or a unit was missing from it, and left
 * an empty profile behind.
 */
private fun verifyInstalledProfile(context: LaunchConfigContext) {
  val profileDir = resolveProfilePath(context)
  val snapshot = profileDir?.toFile()?.let(::findProfileFile)
  val artifactCount = snapshot?.let { parseProfileArtifacts(it.toPath()).size } ?: 0
  if (artifactCount == 0) {
    error(
      "Target installer exited with code 0 but installed nothing: no artifacts in ${profileDir ?: "the target profile"}. " +
        "The installer output above names the cause, typically an unreachable update site or a unit its repositories lack."
    )
  }
  logger.info("Installed $artifactCount artifacts into $profileDir")
}

private fun resolveProfilePath(context: LaunchConfigContext): Path? {
  val baseDir = context.baseDir
  val targetConfig = context.config.target
  if (targetConfig == null) return null
  val profileId = targetConfig.profileId?.takeUnless { it.isBlank() }
    ?: error("Missing target.profileId after schema validation")
  val p2Path = targetConfig.p2Path?.takeUnless { it.isBlank() }
    ?: error("Missing target.p2Path after schema validation")
  val registryDir = baseDir.resolve(p2Path)
    .resolve("org.eclipse.equinox.p2.engine/profileRegistry")
    .normalize()
  val preferred = registryDir.resolve("$profileId.Profile").normalize()
  if (Files.exists(preferred)) return preferred
  val lowercase = registryDir.resolve("$profileId.profile").normalize()
  if (Files.exists(lowercase)) {
    logger.warning("Using lowercase profile registry path: $lowercase")
    return lowercase
  }
  return preferred
}

private fun copyStringToClipboard(value: String): Boolean {
  return try {
    if (GraphicsEnvironment.isHeadless()) {
      return false
    }
    val clipboard = Toolkit.getDefaultToolkit().systemClipboard
    val selection = StringSelection(value)
    clipboard.setContents(selection, selection)
    true
  } catch (ex: Throwable) {
    false
  }
}

private fun resolveTargetInstallerJar(context: LaunchConfigContext): Path? {
  val configured = context.config.target?.installer?.takeUnless { it.isBlank() }
  if (configured != null) {
    return context.baseDir.resolve(configured).normalize()
  }
  System.getProperty(TARGET_INSTALLER_OVERRIDE_PROPERTY)?.takeUnless { it.isBlank() }?.let {
    return Paths.get(it).toAbsolutePath().normalize()
  }
  return findBundledTargetInstallerJar()
}

private fun findBundledTargetInstallerJar(): Path? {
  val classPath = System.getProperty("java.class.path").orEmpty()
  return classPath.split(File.pathSeparatorChar)
    .asSequence()
    .mapNotNull { entry -> entry.takeUnless { it.isBlank() }?.let(Paths::get) }
    .flatMap { entry ->
      sequenceOf(
        entry.takeIf { it.fileName?.toString() == TARGET_INSTALLER_LAUNCHER_JAR },
        entry.parent?.resolve(TARGET_INSTALLER_LAUNCHER_JAR)
      ).filterNotNull()
    }
    .firstOrNull { Files.exists(it) && Files.isRegularFile(it) }
    ?.toAbsolutePath()
    ?.normalize()
}

private fun validateTargetInstallerJar(installerJar: Path, missingMessage: String): Boolean {
  if (Files.isDirectory(installerJar)) {
    logger.severe("target.installer must point to the target-installer launcher jar, not a directory: $installerJar")
    return false
  }
  if (!Files.exists(installerJar)) {
    logger.severe(missingMessage)
    return false
  }
  if (!installerJar.toString().lowercase(Locale.ROOT).endsWith(".jar")) {
    logger.severe("target.installer must be a launcher jar: $installerJar")
    return false
  }
  return true
}

internal fun buildTargetInstallInputs(
  context: LaunchConfigContext,
  installerJar: Path,
  targetDefinition: Path
): TargetInstallInputs {
  val targetConfig = context.config.target
    ?: error("Missing target config while building target install inputs. See docs/config-yaml.md#target.")
  val baseDir = context.baseDir
  val profileId = targetConfig.profileId?.takeUnless { it.isBlank() }
    ?: error("Missing target.profileId after schema validation")
  val p2Path = targetConfig.p2Path?.takeUnless { it.isBlank() }
    ?: error("Missing target.p2Path after schema validation")
  val installPath = targetConfig.install?.takeUnless { it.isBlank() }
    ?: error("Missing target.install after schema validation")
  val bundlePool = targetConfig.bundlePool?.takeUnless { it.isBlank() }
    ?: error("Missing target.bundlePool after schema validation")
  val resolvedP2 = baseDir.resolve(p2Path).normalize()
  val resolvedInstall = baseDir.resolve(installPath).normalize()
  val resolvedBundlePool = baseDir.resolve(bundlePool).normalize()
  val targetContents = TargetFileParser.parseContents(targetDefinition)
  return TargetInstallInputs(
    profileId = profileId,
    p2Path = resolvedP2,
    targetDefinition = targetDefinition,
    installRoot = resolvedInstall,
    bundlePool = resolvedBundlePool,
    installerJar = installerJar.toAbsolutePath().normalize(),
    includeConfigurePhase = targetContents.includeConfigurePhase,
    repositories = targetContents.repositories
  )
}

private fun validateTargetDefinition(targetDefinition: Path, configFile: Path): Boolean {
  if (Files.isDirectory(targetDefinition)) {
    logger.severe("target.definition must point to a .target file, not a directory: $targetDefinition")
    return false
  }
  if (!Files.exists(targetDefinition)) {
    logger.severe("target.definition does not exist: $targetDefinition (from $configFile)")
    return false
  }
  if (!targetDefinition.toString().lowercase(Locale.ROOT).endsWith(".target")) {
    logger.severe("target.definition must point to a .target file: $targetDefinition")
    return false
  }
  return true
}

private fun buildTargetInstallerArgs(
  profileId: String,
  p2Path: Path,
  targetDefinition: Path,
  installPath: Path,
  bundlePool: Path,
  includeConfigurePhase: Boolean = true
): List<String> {
  return listOf(
    "-profileId", profileId,
    "-p2Path", p2Path.toString(),
    "-targetDefinition", targetDefinition.toString(),
    "-install-folder", installPath.toString(),
    "-bundlePool", bundlePool.toString(),
    "-includeConfigurePhase", includeConfigurePhase.toString()
  )
}

private fun runTargetInstallerLauncher(
  installerJar: Path,
  installerArgs: List<String>,
  workingDir: Path,
  logFile: Path?,
  trustAllAuthorities: Boolean = false
): Int {
  val javaBin = resolveJavaBin()
  val command = mutableListOf(
    javaBin,
    "-jar",
    installerJar.toString(),
    "--cache=persistent",
    "--"
  ).apply { addAll(installerArgs) }
  logCommand(command)
  val processBuilder = ProcessBuilder(command)
    .directory(workingDir.toFile())
    .redirectErrorStream(true)
  if (trustAllAuthorities) {
    // target.trustAllAuthorities: true -> hand the installer JVM the opt-in it reads, so p2 skips the
    // HttpClient-based authority check that fails where the NIO loopback/AF_UNIX self-pipe is blocked.
    processBuilder.environment()["PDE_TRUST_ALL_AUTHORITIES"] = "true"
  }
  if (logFile != null) {
    val outputLog = logFile.toAbsolutePath().normalize()
    outputLog.parent?.let { Files.createDirectories(it) }
    processBuilder.redirectOutput(outputLog.toFile())
  } else {
    processBuilder.inheritIO()
  }
  return processBuilder.start().waitFor()
}

private fun provisionBaselineTargetProfile(
  context: LaunchConfigContext,
  outputRoot: Path,
  baselineTargetDefinition: Path,
  logFile: Path?,
  skipReachabilityCheck: Boolean = false
): Path? {
  val targetConfig = context.config.target
  if (targetConfig == null) {
    logger.severe("Missing target config; cannot provision baseline target definition for api-baseline check.")
    return null
  }
  val installerJar = resolveTargetInstallerJar(context)
  if (installerJar == null) {
    logger.severe("target.installer is required to use a .target baseline in api-baseline check unless the packaged target installer is available.")
    return null
  }
  if (!validateTargetInstallerJar(installerJar, "target.installer does not exist: $installerJar")) {
    return null
  }
  val bundlePoolValue = targetConfig.bundlePool?.takeUnless { it.isBlank() }
    ?: run {
      logger.severe("target.bundlePool is required to use a .target baseline in api-baseline check.")
      return null
    }
  val bundlePoolPath = context.baseDir.resolve(bundlePoolValue).normalize()
  Files.createDirectories(bundlePoolPath)

  val baselineInstallRoot = outputRoot.resolve("baseline-target")
  val baselineP2Path = baselineInstallRoot.resolve("p2")
  val baselineInstallPath = baselineInstallRoot.resolve("install")
  val baselineProfileId = API_BASELINE_PROFILE_ID
  val baselineTargetContents = runCatching { TargetFileParser.parseContents(baselineTargetDefinition) }
    .getOrElse { error ->
      logger.severe("Failed to parse baseline target definition $baselineTargetDefinition: ${error.message}")
      return null
    }
  if (!UpdateSiteReachability.check(baselineTargetContents.repositories, skipReachabilityCheck, "pde target install api-baseline")) {
    return null
  }

  val installerArgs = buildTargetInstallerArgs(
    profileId = baselineProfileId,
    p2Path = baselineP2Path,
    targetDefinition = baselineTargetDefinition,
    installPath = baselineInstallPath,
    bundlePool = bundlePoolPath,
    includeConfigurePhase = baselineTargetContents.includeConfigurePhase
  )
  val exitCode = runTargetInstallerLauncher(
    installerJar = installerJar,
    installerArgs = installerArgs,
    workingDir = context.baseDir,
    logFile = logFile,
    trustAllAuthorities = context.config.target.trustAllAuthorities == true
  )
  if (exitCode != 0) {
    logger.severe("Target installer exited with code $exitCode while provisioning baseline target.")
    return null
  }

  val baselineContext = context.copy(
    config = context.config.copy(
      target = targetConfig.copy(
        profileId = baselineProfileId,
        p2Path = baselineP2Path.toString()
      )
    )
  )
  val profilePath = resolveProfilePath(baselineContext)
  if (profilePath == null || !Files.exists(profilePath)) {
    logger.severe("Provisioned baseline profile path does not exist: ${profilePath?.toAbsolutePath()?.normalize()}")
    return null
  }
  return profilePath
}

private fun resolveApiAnalyzeBaselineRootPath(
  context: LaunchConfigContext,
  baselineRootValue: String?,
  profilePath: Path
): Path {
  val targetConfig = context.config.target
  fun resolveTargetConfigPath(path: String): Path = context.baseDir.resolve(path).normalize()
  val baselineRoot = when {
    baselineRootValue != null -> Paths.get(baselineRootValue)
    !targetConfig?.apiBaselineRoot.isNullOrBlank() -> {
      logger.info("Using target.apiBaselineRoot from config as baseline root.")
      resolveTargetConfigPath(targetConfig.apiBaselineRoot)
    }
    !targetConfig?.install.isNullOrBlank() -> {
      logger.info("Using target.install from config as baseline root.")
      resolveTargetConfigPath(targetConfig.install)
    }
    !targetConfig?.p2Path.isNullOrBlank() -> {
      logger.info("Using target.p2Path from config as baseline root.")
      resolveTargetConfigPath(targetConfig.p2Path)
    }
    else -> {
      logger.info("Using target profile path as baseline root.")
      profilePath
    }
  }
  val configuredP2Root = targetConfig?.p2Path
    ?.takeUnless { it.isBlank() }
    ?.let(::resolveTargetConfigPath)
    ?.toAbsolutePath()
    ?.normalize()
  return if (configuredP2Root != null && baselineRoot.toAbsolutePath().normalize() == configuredP2Root) {
    profilePath
  } else {
    baselineRoot
  }
}

private fun resolveApiAnalyzeProvisionedBaselineProfilePath(
  context: LaunchConfigContext,
  outputRoot: Path
): Path? {
  val targetConfig = context.config.target ?: return null
  val baselineP2Path = outputRoot.resolve("baseline-target").resolve("p2")
  val baselineContext = context.copy(
    config = context.config.copy(
      target = targetConfig.copy(
        profileId = API_BASELINE_PROFILE_ID,
        p2Path = baselineP2Path.toString()
      )
    )
  )
  return resolveProfilePath(baselineContext)
}

private fun targetInstallApiBaselineMain(args: Array<String>): Int {
  val normalizedArgs = normalizeArgsWithImplicitConfig(args, apiBaselineOptionsRequiringValue)
  val parser = ArgParser("pde target install api-baseline ${maturityTag("WIP")}")
  val configFileOpt by parser.option(
    ArgType.String,
    fullName = "config",
    description = "Path to launch config YAML"
  )
  val logLevelOpt by parser.option(
    ArgType.String,
    fullName = "log-level",
    description = "Log level (trace, debug, info, warn, error)"
  )
  val logFileOpt by parser.option(
    ArgType.String,
    fullName = "log",
    description = "Redirect launcher output to file"
  )
  val verboseOpt by parser.option(
    ArgType.Boolean,
    shortName = "v",
    fullName = "verbose",
    description = "Enable verbose logging"
  ).default(false)
  val debugOpt by parser.option(
    ArgType.Boolean,
    fullName = "debug",
    description = "Enable debug logging"
  ).default(false)
  val baselineRootOpt by parser.option(
    ArgType.String,
    fullName = "baseline-root",
    description = "Baseline target root, profile path, or .target file (defaults to target.apiBaselineRoot, target.install, target.p2Path, or target profile)"
  )
  val skipReachabilityCheck by parser.option(
    ArgType.Boolean,
    fullName = SKIP_REACHABILITY_CHECK_FLAG,
    description = SKIP_REACHABILITY_CHECK_DESCRIPTION
  ).default(false)
  val configPosOpt by parser.argument(
    ArgType.String,
    description = "Launch config YAML"
  ).optional()

  parser.parse(normalizedArgs)
  configureLogging(resolveLogLevel(logLevelOpt, verboseOpt, debugOpt), shouldUseColor())

  val configFile = configFileOpt ?: configPosOpt?.takeIf { looksLikeYamlFile(it) }
  val resolvedConfigFile = configFile?.let { Paths.get(it) } ?: discoverConfigFile()
  if (resolvedConfigFile == null) {
    logger.severe(Prerequisites.noLaunchConfig())
    return 2
  }
  if (configFile == null) {
    logger.info("Discovered launch config in ${resolvedConfigFile.toAbsolutePath().normalize()} and will use it.")
  }

  val apiContext = LaunchConfigLoader.load(resolvedConfigFile)
  val outputRoot = apiContext.file.parent?.resolve(".api-baseline") ?: Paths.get(".api-baseline")
  val profilePath = resolveProfilePath(apiContext)
  if (profilePath == null) {
    logger.severe("No target profile path resolved from config.")
    return 2
  }

  val baselineRootPath = resolveApiAnalyzeBaselineRootPath(apiContext, baselineRootOpt, profilePath)
  if (!Files.exists(baselineRootPath)) {
    logger.severe("Baseline root path does not exist: ${baselineRootPath.toAbsolutePath().normalize()}")
    return 2
  }
  val baselineTargetDefinition = baselineRootPath.takeIf { it.toString().lowercase(Locale.ROOT).endsWith(".target") }
  if (baselineTargetDefinition == null) {
    logger.info("Baseline root is not a .target file; nothing to provision.")
    return 0
  }

  logger.info("Provisioning baseline target definition via target installer and configured bundle pool.")
  val provisioned = provisionBaselineTargetProfile(
    context = apiContext,
    outputRoot = outputRoot,
    baselineTargetDefinition = baselineTargetDefinition,
    logFile = logFileOpt?.let { Paths.get(it) },
    skipReachabilityCheck = skipReachabilityCheck
  ) ?: return 2
  logger.info("Provisioned baseline profile: ${provisioned.toAbsolutePath().normalize()}")
  return 0
}

/**
 * Outcome of one platform launch. The results travel back to the caller so that a run made up of
 * several launches can report on all of them instead of the last one overwriting the rest.
 */
internal data class TestLaunchOutcome(
  val exitCode: Int,
  val summary: RemoteTestSummary? = null,
  val results: List<RemoteTestResult> = emptyList()
)

private fun runTestLaunch(
  configContext: LaunchConfigContext,
  targetArgs: TargetLaunchArgs?,
  listenHost: String,
  listenPort: Int?,
  portRangeSpec: String?,
  timeoutSeconds: Int,
  reports: List<ReportTarget>,
  forwardSpecs: List<cn.varsa.pde.remoterunner.ForwardLogSpec>,
  quiet: Boolean,
  logFile: Path?,
  debug: Boolean
): TestLaunchOutcome {
  val useColor = shouldUseColor()
  val allocator = PortAllocator(listenHost, listenPort, parsePortRange(portRangeSpec))
  val server = try {
    allocator.bind()
  } catch (ex: Exception) {
    logger.severe("Failed to bind server socket: ${ex.message}")
    return TestLaunchOutcome(2)
  }
  server.soTimeout = timeoutSeconds.coerceAtLeast(1) * 1000

  val announcement = RunnerAnnouncement(
    host = listenHost,
    port = server.localPort,
    timeoutSeconds = timeoutSeconds,
    instructions = listOf(
      "Add '-port ${server.localPort}' to PDE launch program arguments.",
      "Example: pde run --programArg \"-port ${server.localPort}\""
    ),
    issuedAt = Instant.now().toString()
  )
  logger.info(jsonMapper.writeValueAsString(announcement))
  logger.info("Listening on ${announcement.host}:${announcement.port}")
  logger.info("Waiting up to ${timeoutSeconds}s for RemoteTestRunner connection...")

  logActiveExtraBundles(configuredExtraBundles(configContext))
  val prepared = runCatching { prepareLaunch(configContext, targetArgs, listOf("-port", server.localPort.toString())) }
    .getOrElse { error ->
      server.close()
      logger.severe("Failed to build launch plan: ${error.message}")
      return TestLaunchOutcome(2)
    }

  logPlanSummary(prepared.planResult)
  if (debug) {
    val logPath = prepared.layout.dataDir.resolve(".metadata").resolve(".log").toAbsolutePath().normalize()
    logger.info("OSGi log path: $logPath")
  }
  if (configContext.jvmDebug) {
    logger.info("Waiting for debugger to attach on port $DEFAULT_TEST_DEBUG_PORT...")
  }
  logCommand(prepared.command)
  val processBuilder = ProcessBuilder(prepared.command)
    .directory(prepared.layout.workDir.toFile())
  if (configContext.runtime.env.isNotEmpty()) {
    processBuilder.environment().putAll(configContext.runtime.env)
  }
  val outputLog = logFile?.toAbsolutePath()?.normalize()
  if (outputLog != null) {
    outputLog.parent?.let { Files.createDirectories(it) }
    processBuilder.redirectErrorStream(true)
    processBuilder.redirectOutput(outputLog.toFile())
  } else {
    processBuilder.redirectErrorStream(true)
    processBuilder.redirectOutput(ProcessBuilder.Redirect.DISCARD)
  }
  val process = processBuilder.start()

  val client = try {
    server.accept()
  } catch (timeout: SocketTimeoutException) {
    logger.severe("Timed out waiting for PDE connection after ${timeoutSeconds}s")
    server.close()
    process.destroy()
    return TestLaunchOutcome(3)
  }
  logger.info("Connection established from ${client.inetAddress.hostAddress}:${client.port}")

  startForwarders(forwardSpecs, color = useColor)

  val listeners = mutableListOf<RemoteTestListener>()
  if (!quiet) {
    listeners += LoggingRemoteTestListener(System.out, emptyList(), emptyList(), color = useColor)
  }
  val recorder = RecordingRemoteTestListener()
  listeners += recorder
  if (reports.any { it is ReportTarget.TeamCity }) {
    listeners += TeamCityRemoteTestListener(System.out)
  }
  val composite = CompositeRemoteTestListener(listeners)
  val processor = RemoteTestProcessor(composite)

  val summary: RemoteTestSummary
  client.getInputStream().bufferedReader(StandardCharsets.UTF_8).use { reader ->
    summary = processor.process(reader)
  }
  client.close()
  server.close()

  val junit4InvalidTests = recorder.results
    .asSequence()
    .filter { it.trace?.contains("InvalidTestClassError") == true }
    .filter { it.trace?.contains("JUnit4TestLoader") == true }
    .map { it.descriptor.className }
    .distinct()
    .toList()
  val junit5Configured = configContext.config.tests
    .any { it.runner?.lowercase(Locale.ROOT) == "junit5" }
  if (junit4InvalidTests.isNotEmpty() && !junit5Configured) {
    val preview = junit4InvalidTests.take(3).joinToString(", ")
    val suffix = if (junit4InvalidTests.size > 3) " ... and ${junit4InvalidTests.size - 3} more" else ""
    logger.warning(
      "Hint: JUnit4 reported InvalidTestClassError for $preview$suffix. " +
        "If these are JUnit 5 tests, set tests[].runner: junit5 in pde.yaml."
    )
  }

  val processExit = process.waitFor()
  val testExit = if (summary.failures == 0 && summary.errors == 0 && !summary.stopped) 0 else 1
  val exitCode = when {
    testExit != 0 -> testExit
    processExit != 0 -> processExit
    else -> 0
  }
  if (exitCode != 0) {
    logger.severe("Remote tests reported failures=${summary.failures} errors=${summary.errors} stopped=${summary.stopped}; processExit=$processExit")
  }
  return TestLaunchOutcome(exitCode, summary, recorder.results)
}

/**
 * Fold the outcomes of every launch in a run into one summary and one result list, so a run split
 * over several platform instances still produces a single complete report.
 */
internal fun aggregateTestOutcomes(outcomes: List<TestLaunchOutcome>): Pair<RemoteTestSummary, List<RemoteTestResult>>? {
  val summaries = outcomes.mapNotNull { it.summary }
  if (summaries.isEmpty()) return null
  val aggregate = RemoteTestSummary(startedAt = summaries.minOf { it.startedAt })
  aggregate.finishedTests = summaries.sumOf { it.finishedTests }
  aggregate.failures = summaries.sumOf { it.failures }
  aggregate.errors = summaries.sumOf { it.errors }
  aggregate.stopped = summaries.any { it.stopped }
  aggregate.endedAt = summaries.mapNotNull { it.endedAt }.maxOrNull()
  val elapsed = summaries.mapNotNull { it.elapsedMillis }
  aggregate.elapsedMillis = if (elapsed.isEmpty()) null else elapsed.sum()
  return aggregate to outcomes.flatMap { it.results }
}

private fun writeJUnitReports(reports: List<ReportTarget>, outcomes: List<TestLaunchOutcome>) {
  val targets = reports.filterIsInstance<ReportTarget.JUnitXml>()
  if (targets.isEmpty()) return
  val (summary, results) = aggregateTestOutcomes(outcomes) ?: return
  targets.forEach { target ->
    try {
      JUnitXmlReporter(target.path).write(summary, results)
      logger.info("Wrote JUnit report to ${target.path}")
    } catch (ex: Exception) {
      logger.severe("Failed to write JUnit report: ${ex.message}")
    }
  }
}

private fun writeOutputs(dir: Path, plan: LauncherPlan, ctx: LaunchContext, opts: LauncherOptions) {
  val layout = RuntimeLayoutWriter.LayoutPaths.fromConfigDir(dir)
  val defaults = RuntimeLayoutWriter.Defaults(
    installArea = dir,
    instanceArea = dir
  )
  RuntimeLayoutWriter.write(layout, plan, ctx, opts, defaults)
}

internal fun targetMain(
  args: Array<String>,
  runInstallerLauncher: (installerJar: Path, installerArgs: List<String>, workingDir: Path, logFile: Path?, trustAllAuthorities: Boolean) -> Int = ::runTargetInstallerLauncher,
  clipboardCopier: (String) -> Boolean = ::copyStringToClipboard
): Int {
  val normalizedArgs = normalizeArgsWithImplicitConfig(args, launchOptionsRequiringValue)
  val parser = ArgParser("pde target install ${maturityTag("usable")}")
  val configFileOpt by parser.option(ArgType.String, fullName = "config", description = "YAML launch configuration")
  val configPos by parser.argument(ArgType.String, description = "YAML launch configuration (positional)").optional()
  val launchOpt by parser.option(ArgType.String, fullName = "launch", description = "Installer launch name (defaults to 'install' if present)")
  val logLevelOpt by parser.option(
    ArgType.String,
    fullName = "log-level",
    description = "Logging level (error|warn|info|debug|trace)"
  )
  val logFileOpt by parser.option(
    ArgType.String,
    fullName = "log",
    description = "Write application stdout/stderr to log file"
  )
  val verbose by parser.option(
    ArgType.Boolean,
    fullName = "verbose",
    shortName = "v",
    description = "Enable INFO logging"
  ).default(false)
  val debug by parser.option(
    ArgType.Boolean,
    fullName = "debug",
    description = "Enable DEBUG logging"
  ).default(false)
  val copyPath by parser.option(
    ArgType.Boolean,
    fullName = "copy-path",
    description = "Copy target profile path to clipboard after successful install"
  ).default(false)
  val interactive by parser.option(
    ArgType.Boolean,
    fullName = "interactive",
    description = "Show live per-artifact download/install progress (redraws the terminal)"
  ).default(false)
  val skipReachabilityCheck by parser.option(
    ArgType.Boolean,
    fullName = SKIP_REACHABILITY_CHECK_FLAG,
    description = SKIP_REACHABILITY_CHECK_DESCRIPTION
  ).default(false)
  parser.parse(normalizedArgs)
  configureLogging(resolveLogLevel(logLevelOpt, verbose, debug), shouldUseColor())

  val configPosValue = configPos
  val configFile = configFileOpt ?: configPosValue?.takeIf { looksLikeYamlFile(it) }
  val discoveredConfig = configFile?.let { Paths.get(it) } ?: discoverConfigFile()
  if (discoveredConfig == null) {
    logger.severe(Prerequisites.noLaunchConfig())
    return 2
  }
  if (configFile == null) {
    logger.info("Discovered launch config in ${discoveredConfig.toAbsolutePath()} and will use it.")
  }
  val issueContext = LaunchConfigLoader.load(discoveredConfig)
  val targetConfig = issueContext.config.target
  if (targetConfig == null) {
    logger.severe(
      "Missing target config in ${issueContext.file}. " +
        "Add a target section to pde.yaml and see docs/config-yaml.md#target."
    )
    return 2
  }
  val installerJar = resolveTargetInstallerJar(issueContext)
  if (installerJar == null) {
    logger.severe("target.installer is required in ${issueContext.file} unless the packaged target installer is available")
    return 2
  }
  if (!validateTargetInstallerJar(installerJar, "target.installer does not exist: $installerJar")) {
    return 2
  }
  if (launchOpt != null) {
    logger.warning("--launch is ignored when target.installer points to a launcher jar.")
  }
  val targetDefinition = resolveTargetDefinition(issueContext)
  if (targetDefinition == null) {
    logger.severe("Missing target.definition (or a discoverable .target) in ${issueContext.file}")
    return 2
  }
  if (!validateTargetDefinition(targetDefinition, issueContext.file)) {
    return 2
  }
  val installInputs = runCatching { buildTargetInstallInputs(issueContext, installerJar, targetDefinition) }
    .getOrElse { error ->
      logger.severe("Failed to parse target.definition $targetDefinition: ${error.message}")
      return 2
    }
  if (!UpdateSiteReachability.check(installInputs.repositories, skipReachabilityCheck, "pde target install")) {
    return 2
  }
  val logFile = logFileOpt?.let { Paths.get(it) }
  // The installer JVM is quiet by default (coarse progress only); -interactive re-enables the live redraw.
  val installerArgs = installInputs.installerArgs() + (if (interactive) listOf(TARGET_INSTALLER_INTERACTIVE_FLAG) else emptyList())
  val exit = runInstallerLauncher(
    installInputs.installerJar,
    installerArgs,
    issueContext.baseDir,
    logFile,
    targetConfig.trustAllAuthorities == true
  )
  if (exit != 0) error("Target installer exited with code $exit")
  verifyInstalledProfile(issueContext)
  if (copyPath) {
    val profilePath = resolveProfilePath(issueContext)
    if (profilePath == null) {
      val message = "Unable to resolve target profile path for clipboard copy"
      logger.warning(message)
      println(message)
    } else {
      val absolutePath = profilePath.toAbsolutePath().normalize()
      val didCopy = clipboardCopier(absolutePath.toString())
      if (didCopy) {
        val message = "Copied target profile path to clipboard: $absolutePath"
        logger.info(message)
        println(message)
      } else {
        val message = "Failed to copy target profile path to clipboard: $absolutePath"
        logger.warning(message)
        println(message)
      }
    }
  }
  return 0
}

internal fun targetMirrorMain(
  args: Array<String>,
  launcherResolver: (installPath: Path?, installerPath: Path?, targetDefinition: Path?) -> Path? = ::resolveP2DirectorLauncher,
  mirrorRunner: (
    launcherExecutable: Path,
    applicationId: String,
    source: URI,
    destination: URI,
    writeMode: String?,
    logFile: Path?
  ) -> Int = ::runMirrorApplication
): Int {
  val normalizedArgs = normalizeArgsWithImplicitConfig(args, targetMirrorOptionsRequiringValue)
  val parser = ArgParser("pde target mirror ${maturityTag("usable")}")
  val configFileOpt by parser.option(ArgType.String, fullName = "config", description = "YAML launch configuration")
  val configPos by parser.argument(ArgType.String, description = "YAML launch configuration (positional)").optional()
  val destinationOpt by parser.option(
    ArgType.String,
    fullName = "destination",
    shortName = "d",
    description = "Destination repository path or URI"
  )
  val writeModeOpt by parser.option(
    ArgType.String,
    fullName = "write-mode",
    description = "Write mode (clean)"
  )
  val metadataOnly by parser.option(
    ArgType.Boolean,
    fullName = "metadata-only",
    description = "Mirror metadata only"
  ).default(false)
  val artifactsOnly by parser.option(
    ArgType.Boolean,
    fullName = "artifacts-only",
    description = "Mirror artifacts only"
  ).default(false)
  val skipReachabilityCheck by parser.option(
    ArgType.Boolean,
    fullName = SKIP_REACHABILITY_CHECK_FLAG,
    description = SKIP_REACHABILITY_CHECK_DESCRIPTION
  ).default(false)
  val logLevelOpt by parser.option(
    ArgType.String,
    fullName = "log-level",
    description = "Logging level (error|warn|info|debug|trace)"
  )
  val logFileOpt by parser.option(
    ArgType.String,
    fullName = "log",
    description = "Write application stdout/stderr to log file"
  )
  val verbose by parser.option(
    ArgType.Boolean,
    fullName = "verbose",
    shortName = "v",
    description = "Enable INFO logging"
  ).default(false)
  val debug by parser.option(
    ArgType.Boolean,
    fullName = "debug",
    description = "Enable DEBUG logging"
  ).default(false)
  parser.parse(normalizedArgs)
  configureLogging(resolveLogLevel(logLevelOpt, verbose, debug), shouldUseColor())

  val configPosValue = configPos
  val configFile = configFileOpt ?: configPosValue?.takeIf { looksLikeYamlFile(it) }
  val discoveredConfig = configFile?.let { Paths.get(it) } ?: discoverConfigFile()
  if (discoveredConfig == null) {
    logger.severe(Prerequisites.noLaunchConfig())
    return 2
  }
  if (configFile == null) {
    logger.info("Discovered launch config in ${discoveredConfig.toAbsolutePath()} and will use it.")
  }

  val issueContext = LaunchConfigLoader.load(discoveredConfig)
  val targetConfig = issueContext.config.target
  if (targetConfig == null) {
    logger.severe(
      "Missing target config in ${issueContext.file}. " +
        "Add a target section to pde.yaml and see docs/config-yaml.md#target."
    )
    return 2
  }

  if (metadataOnly && artifactsOnly) {
    logger.severe("Cannot use --metadata-only and --artifacts-only together")
    return 2
  }

  val targetDefinition = resolveTargetDefinition(issueContext)
  if (targetDefinition == null) {
    logger.severe("Missing target.definition (or a discoverable .target) in ${issueContext.file}")
    return 2
  }
  if (!Files.exists(targetDefinition)) {
    logger.severe("Target definition does not exist: ${targetDefinition.toAbsolutePath().normalize()}")
    return 2
  }

  val repositories = TargetFileParser.parseContents(targetDefinition).repositories
    .distinct()
  if (repositories.isEmpty()) {
    logger.severe("Target definition does not list any repositories: ${targetDefinition.toAbsolutePath().normalize()}")
    return 2
  }

  val mirrorConfig = targetConfig.mirror
  val destinationValue = destinationOpt ?: mirrorConfig?.destination
  if (destinationValue.isNullOrBlank()) {
    logger.severe("Missing mirror destination (set target.mirror.destination or pass --destination)")
    return 2
  }
  val destination = resolveMirrorDestination(issueContext.baseDir, destinationValue)

  val includeMetadata = when {
    metadataOnly -> true
    artifactsOnly -> false
    mirrorConfig?.includeMetadata != null -> mirrorConfig.includeMetadata
    else -> true
  }
  val includeArtifacts = when {
    artifactsOnly -> true
    metadataOnly -> false
    mirrorConfig?.includeArtifacts != null -> mirrorConfig.includeArtifacts
    else -> true
  }
  if (!includeMetadata && !includeArtifacts) {
    logger.severe("Nothing to mirror: both metadata and artifacts are disabled")
    return 2
  }

  val writeMode = resolveMirrorWriteMode(writeModeOpt ?: mirrorConfig?.writeMode)

  val installPath = targetConfig.install?.let { issueContext.baseDir.resolve(it).normalize() }
  val installerPath = targetConfig.installer?.let { issueContext.baseDir.resolve(it).normalize() }
  val launcherExecutable = launcherResolver(installPath, installerPath, targetDefinition)
  if (launcherExecutable == null) {
    logger.severe(
      "No Eclipse launcher found to run the p2 mirror application. Set target.install in ${issueContext.file} to " +
        "an Eclipse installation with the p2 director: a directory with an 'eclipse' or 'launcher' executable, " +
        "directly, under .target/install/ or in a standalone-install-* subdirectory. The directory of " +
        "target.installer is searched the same way."
    )
    return 2
  }

  if (!UpdateSiteReachability.check(repositories, skipReachabilityCheck, "pde target mirror")) {
    return 2
  }
  val logFileBase = logFileOpt?.let { Paths.get(it) }
  if (includeMetadata) {
    val exit = mirrorRepositories(
      launcherExecutable = launcherExecutable,
      applicationId = P2_METADATA_MIRROR_APPLICATION,
      repositories = repositories,
      destination = destination,
      writeMode = writeMode,
      logFileBase = logFileBase,
      labelPrefix = "metadata",
      mirrorRunner = mirrorRunner
    )
    if (exit != 0) return exit
  }
  if (includeArtifacts) {
    val exit = mirrorRepositories(
      launcherExecutable = launcherExecutable,
      applicationId = P2_ARTIFACT_MIRROR_APPLICATION,
      repositories = repositories,
      destination = destination,
      writeMode = writeMode,
      logFileBase = logFileBase,
      labelPrefix = "artifacts",
      mirrorRunner = mirrorRunner
    )
    if (exit != 0) return exit
  }
  return 0
}

internal fun resolveMirrorDestination(baseDir: Path, value: String): URI {
  val trimmed = value.trim()
  val uri = runCatching { URI(trimmed) }.getOrNull()
  if (uri != null && uri.scheme != null) {
    return uri
  }
  val path = baseDir.resolve(trimmed).normalize()
  return path.toUri()
}

internal fun resolveMirrorWriteMode(value: String?): String? {
  val normalized = value?.trim()?.lowercase(Locale.ROOT)
  if (normalized.isNullOrBlank()) return null
  if (normalized != "clean") {
    logger.warning("Unsupported mirror write-mode '$value' (only 'clean' is supported); ignoring.")
    return null
  }
  return "clean"
}

private fun mirrorRepositories(
  launcherExecutable: Path,
  applicationId: String,
  repositories: List<URI>,
  destination: URI,
  writeMode: String?,
  logFileBase: Path?,
  labelPrefix: String,
  mirrorRunner: (
    launcherExecutable: Path,
    applicationId: String,
    source: URI,
    destination: URI,
    writeMode: String?,
    logFile: Path?
  ) -> Int
): Int {
  repositories.forEachIndexed { index, source ->
    val effectiveWriteMode = if (writeMode == "clean" && index == 0) "clean" else null
    val logFile = logFileBase?.let { deriveMirrorLogFile(it, "$labelPrefix-${index + 1}") }
    val exit = mirrorRunner(
      launcherExecutable,
      applicationId,
      source,
      destination,
      effectiveWriteMode,
      logFile
    )
    if (exit != 0) return exit
  }
  return 0
}

internal fun deriveMirrorLogFile(base: Path, label: String): Path {
  val fileName = base.fileName.toString()
  val dot = fileName.lastIndexOf('.')
  val suffix = label.replace(Regex("[^A-Za-z0-9_.-]"), "_")
  val derived = if (dot > 0) {
    fileName.substring(0, dot) + "-" + suffix + fileName.substring(dot)
  } else {
    fileName + "-" + suffix
  }
  return base.parent?.resolve(derived) ?: Paths.get(derived)
}

private fun runMirrorApplication(
  launcherExecutable: Path,
  applicationId: String,
  source: URI,
  destination: URI,
  writeMode: String?,
  logFile: Path?
): Int {
  val command = mutableListOf(
    launcherExecutable.toString(),
    "-nosplash",
    "-consoleLog",
    "-application",
    applicationId,
    "-source",
    source.toString(),
    "-destination",
    destination.toString()
  )
  if (writeMode != null) {
    command += "-writeMode"
    command += writeMode
  }
  logCommand(command)
  val process = ProcessBuilder(command).apply {
    redirectErrorStream(true)
    if (logFile != null) {
      logFile.parent?.let { Files.createDirectories(it) }
      redirectOutput(logFile.toFile())
    } else {
      inheritIO()
    }
  }.start()
  val exitCode = process.waitFor()
  if (exitCode != 0) {
    logger.severe("Mirror application exited with code $exitCode for ${source}")
  }
  return exitCode
}

private fun testMain(args: Array<String>): Int {
  val normalizedArgs = normalizeArgsWithImplicitConfig(args, testOptionsRequiringValue)
  val normalizedTestArgs = normalizeTestArgs(normalizedArgs)

  val parser = ArgParser("pde test ${maturityTag("usable")}")
  val configFileOpt by parser.option(ArgType.String, fullName = "config", description = "YAML launch configuration")
  val logLevelOpt by parser.option(
    ArgType.String,
    fullName = "log-level",
    description = "Logging level (error|warn|info|debug|trace)"
  )
  val logFileOpt by parser.option(
    ArgType.String,
    fullName = "log",
    description = "Write application stdout/stderr to log file"
  )
  val verbose by parser.option(
    ArgType.Boolean,
    fullName = "verbose",
    shortName = "v",
    description = "Enable INFO logging"
  ).default(false)
  val debug by parser.option(
    ArgType.Boolean,
    fullName = "debug",
    description = "Enable DEBUG logging"
  ).default(false)
  val osgiDebug by parser.option(
    ArgType.Boolean,
    fullName = "osgiDebug",
    description = "Enable OSGi debug output (-debug)"
  ).default(false)
  val listenHost by parser.option(ArgType.String, fullName = "listen-host", description = "Host to bind").default("127.0.0.1")
  val listenPort by parser.option(ArgType.Int, fullName = "listen-port", description = "Fixed port to bind")
  val portRangeSpec by parser.option(ArgType.String, fullName = "port-range", description = "Inclusive port range start-end")
  val timeoutSeconds by parser.option(ArgType.Int, fullName = "timeout", description = "Seconds to wait for PDE connection").default(180)
  val reportValues by parser.option(ArgType.String, fullName = "report", description = "Reporting sink (teamcity, junit-xml:/path)").multiple()
  val forwardValues by parser.option(ArgType.String, fullName = "forward-log", description = "Prefix and stream an existing log source (label=path)").multiple()
  val quiet by parser.option(ArgType.Boolean, fullName = "quiet", description = "Suppress console test logs").default(false)
  val mergedOpt by parser.option(
    ArgType.Boolean,
    fullName = "merged",
    description = "Run compatible test entries in a single platform instance (overrides testStrategy)"
  ).default(false)
  val isolatedOpt by parser.option(
    ArgType.Boolean,
    fullName = "isolated",
    description = "Run every test entry in its own platform instance (overrides testStrategy)"
  ).default(false)
  val clean by parser.option(
    ArgType.Boolean,
    fullName = "clean",
    description = "Launch with Eclipse -clean and rebuild OSGi framework state"
  ).default(false)
  parser.parse(normalizedTestArgs.parserArgs)
  configureLogging(resolveLogLevel(logLevelOpt, verbose, debug), shouldUseColor())

  val configFile = inferTestConfigFile(configFileOpt, normalizedTestArgs)
  val requestedTests = normalizedTestArgs.requestedTests

  val discoveredConfig = configFile?.let { Paths.get(it) } ?: discoverConfigFile()
  if (discoveredConfig == null) {
    logger.severe(Prerequisites.noLaunchConfig())
    return 2
  }
  if (configFile == null) {
    logger.info("Discovered launch config in ${discoveredConfig.toAbsolutePath()} and will use it.")
  }

  val loaded = LaunchConfigLoader.load(discoveredConfig).copy(clean = clean)
  val logFile = logFileOpt?.let { Paths.get(it) }

  val reports = runCatching { reportValues.map(::parseReportTarget) }
    .getOrElse { error ->
      logger.severe("Invalid --report value: ${error.message}")
      return 2
    }
  val forwardSpecs = runCatching { forwardValues.map(::parseForwardSpec) }
    .getOrElse { error ->
      logger.severe("Invalid --forward-log value: ${error.message}")
      return 2
    }
  if (mergedOpt && isolatedOpt) {
    logger.severe("--merged and --isolated cannot be combined")
    return 2
  }
  val strategy = resolveTestStrategy(loaded.config.testStrategy, mergedOpt, isolatedOpt)

  val selectedEntries = if (requestedTests.isEmpty()) {
    if (loaded.config.tests.isEmpty()) {
      logger.severe("No tests defined in ${loaded.file}. Add a 'tests' entry or pass a legacy launch.yaml.")
      return 2
    }
    loaded.config.tests
  } else {
    requestedTests.map { testName -> resolveTestEntry(loaded, testName) ?: return 2 }
  }
  val invalidEntries = selectedEntries.mapNotNull(::validateTestEntry)
  if (invalidEntries.isNotEmpty()) {
    invalidEntries.forEach { logger.severe(it) }
    return 2
  }

  val groups = when (strategy) {
    TestStrategy.MERGED -> groupTestEntries(selectedEntries, workspaceFragmentHosts(loaded))
    TestStrategy.ISOLATED -> selectedEntries.map { listOf(it) }
  }
  if (groups.size < selectedEntries.size) {
    logger.info("Merged ${selectedEntries.size} test entries into ${groups.size} platform instance(s).")
  }

  var exitCode = 0
  val outcomes = mutableListOf<TestLaunchOutcome>()
  for ((index, group) in groups.withIndex()) {
    logTestGroup(index, groups.size, group)
    val configContext = applyOsgiDebug(applyTestEntries(loaded, group), osgiDebug)
    val targetArgs = resolveTargetArgs(configContext)
    val outcome = runTestLaunch(
      configContext = configContext,
      targetArgs = targetArgs,
      listenHost = listenHost,
      listenPort = listenPort,
      portRangeSpec = portRangeSpec,
      timeoutSeconds = timeoutSeconds,
      reports = reports,
      forwardSpecs = forwardSpecs,
      quiet = quiet,
      logFile = logFile,
      debug = debug
    )
    outcomes += outcome
    if (outcome.exitCode != 0 && exitCode == 0) {
      exitCode = outcome.exitCode
    }
  }
  writeJUnitReports(reports, outcomes)
  return exitCode
}

internal fun apiBaselineCheckMain(
  args: Array<String>,
  analyzerRuntimeResolver: (outputRoot: Path) -> ApiAnalyzerRuntime? = ::resolvePackagedApiAnalyzerRuntime,
  analyzerRunner: (ApiAnalyzerInvocation) -> Int = ::runApiAnalyzer,
  // Where `pde jdt-workspace init` writes workspace data by default, relative to the working
  // directory; a parameter so tests do not depend on what that directory happens to contain.
  defaultWorkspaceDataDir: Path = Paths.get(DEFAULT_WORKSPACE_OUTPUT_ROOT, "data")
): Int {
  val normalizedArgs = normalizeArgsWithImplicitConfig(args, apiBaselineOptionsRequiringValue)
  val parser = ArgParser("pde api-baseline check ${maturityTag("WIP")}")
  val configFileOpt by parser.option(
    ArgType.String,
    fullName = "config",
    description = "Path to launch config YAML (auto-discovered from current directory if absent)"
  )
  val logLevelOpt by parser.option(
    ArgType.String,
    fullName = "log-level",
    description = "Log level (trace, debug, info, warn, error)"
  )
  val logFileOpt by parser.option(
    ArgType.String,
    fullName = "log",
    description = "Redirect launcher output to file"
  )
  val verboseOpt by parser.option(
    ArgType.Boolean,
    shortName = "v",
    fullName = "verbose",
    description = "Enable verbose logging"
  ).default(false)
  val debugOpt by parser.option(
    ArgType.Boolean,
    fullName = "debug",
    description = "Enable debug logging"
  ).default(false)
  val baselineRootOpt by parser.option(
    ArgType.String,
    fullName = "baseline-root",
    description = "Baseline target root, profile path, or .target file (defaults to target.apiBaselineRoot, target.install, target.p2Path, or target profile)"
  )
  val reportOpt by parser.option(
    ArgType.String,
    fullName = "report",
    description = "Write JSON problem report to this path; written per-bundle to .api-baseline/reports/<bsn> when multiple bundles are analyzed (consumed by filters add-all-from-report / add-filter / prune). Unused .api_filters entries appear as category \"usage\" problems (\"The API problem filter for: '...' is no longer used\")"
  )
  val bundleFilters by parser.option(
    ArgType.String,
    fullName = "bundle",
    description = "Analyze only the named workspace bundle BSN (repeatable; default: all workspace bundles)"
  ).multiple()
  val workspaceDataOpt by parser.option(
    ArgType.String,
    fullName = "workspace-data",
    description = "Path to workspace data directory produced by 'pde jdt-workspace init' for @since-tag analysis; auto-detected at .jdtls/workspace/data, fails loudly if absent (use --legacy to skip)"
  )
  val legacyOpt by parser.option(
    ArgType.Boolean,
    fullName = "legacy",
    description = "Run the legacy binary-only (BundleComponent) analysis path, skipping workspace-data / since-tag detection"
  ).default(false)
  val noFiltersOpt by parser.option(
    ArgType.Boolean,
    fullName = "no-filters",
    description = "Disable .api_filters suppression; show all problems"
  ).default(false)
  val noSanityCheckOpt by parser.option(
    ArgType.Boolean,
    fullName = "no-sanity-check",
    description = "Accept a result that looks degraded (many types 'no longer an API' plus most existing filters unused) instead of failing"
  ).default(false)
  val configPosOpt by parser.argument(
    ArgType.String,
    description = "Launch config YAML (auto-discovered if absent)"
  ).optional()

  parser.parse(normalizedArgs)
  configureLogging(resolveLogLevel(logLevelOpt, verboseOpt, debugOpt), shouldUseColor())
  val baselineRootValue = baselineRootOpt

  val configFile = configFileOpt ?: configPosOpt?.takeIf { looksLikeYamlFile(it) }
  val resolvedConfigFile = configFile?.let { Paths.get(it) } ?: discoverConfigFile()
  if (resolvedConfigFile == null) {
    logger.severe(Prerequisites.noLaunchConfig())
    return 2
  }
  if (!Files.exists(resolvedConfigFile)) {
    logger.severe("Launch config does not exist: ${resolvedConfigFile.toAbsolutePath().normalize()}")
    return 2
  }
  if (configFile == null) {
    logger.info("Discovered launch config in ${resolvedConfigFile.toAbsolutePath().normalize()} and will use it.")
  }

  val baseContext = LaunchConfigLoader.load(resolvedConfigFile)
  val outputRoot = baseContext.file.parent?.resolve(".api-baseline") ?: Paths.get(".api-baseline")
  val apiContext = baseContext.copy(
    runtime = baseContext.runtime.copy(
      application = DIRECT_API_ANALYZER_APPLICATION_ID,
      product = null,
      splash = null,
      programArgs = emptyList()
    )
  )

  // No-silent-fallback: --workspace-data is not simply optional. If it's missing, fall back to the
  // default location `pde jdt-workspace init` writes to; if that's also absent, fail loudly instead of
  // quietly degrading to the binary-only BundleComponent path (which reports since-tag/usage/version
  // problems using the older analysis that misses newly-added-API since-tag checks). The only
  // way to intentionally run that legacy path is --legacy.
  val explicitWorkspaceData = workspaceDataOpt?.let { Paths.get(it) }
  if (explicitWorkspaceData != null && !Files.isDirectory(explicitWorkspaceData)) {
    logger.severe("--workspace-data does not exist or is not a directory: ${explicitWorkspaceData.toAbsolutePath().normalize()}")
    return 2
  }
  val workspaceDataPath: Path? = when {
    legacyOpt -> {
      if (explicitWorkspaceData != null) {
        logger.warning("--legacy ignores --workspace-data; running the legacy binary-only (BundleComponent) analysis path.")
      } else {
        logger.info("--legacy: running the binary-only (BundleComponent) analysis path; since-tag detection disabled.")
      }
      null
    }
    explicitWorkspaceData != null -> explicitWorkspaceData
    Files.isDirectory(defaultWorkspaceDataDir) -> {
      logger.info("Using default workspace data directory: ${defaultWorkspaceDataDir.toAbsolutePath().normalize()}")
      defaultWorkspaceDataDir
    }
    else -> null
  }
  if (workspaceDataPath == null && !legacyOpt) {
    logger.severe(
      "No workspace data found (looked for --workspace-data and ${defaultWorkspaceDataDir.toAbsolutePath().normalize()}). " +
        "Run 'pde jdt-workspace init' first (writes workspace data to $DEFAULT_WORKSPACE_OUTPUT_ROOT/data by default), " +
        "or pass --workspace-data <path>. Pass --legacy to run the binary-only (BundleComponent) analysis path " +
        "without since-tag detection."
    )
    return 2
  }
  if (workspaceDataPath != null) {
    WorkspaceLiveMarker.liveOwner(workspaceDataPath)?.let { owner ->
      logger.severe(WorkspaceLiveMarker.inUseMessage("pde api-baseline check", workspaceDataPath, owner, WorkspaceLiveMarker.HINT_BUILD_VIA_EDITOR))
      return 2
    }
  }

  val targetDefinition = resolveTargetDefinition(apiContext)
  if (targetDefinition != null) {
    if (!Files.exists(targetDefinition)) {
      logger.severe("Target definition does not exist: ${targetDefinition.toAbsolutePath().normalize()}")
      return 2
    }
    logger.info("Using target definition at ${targetDefinition.toAbsolutePath().normalize()}")
  }
  val profilePath = resolveProfilePath(apiContext)
  if (profilePath == null) {
    logger.severe("No target profile path resolved from config.")
    return 2
  }
  if (!Files.exists(profilePath)) {
    logger.severe(Prerequisites.targetNotInstalled(profilePath.toAbsolutePath().normalize()))
    return 2
  }

  val targetIndex = TargetPlatformCache.buildWithCache(listOf(profilePath))
  val workspaceInputs = WorkspaceModuleResolver.resolve(apiContext, allowMissingClasses = true)
  if (workspaceInputs.descriptors.isEmpty()) {
    logger.severe("No workspace bundles resolved from config; add bundles.")
    return 2
  }
  val workspaceDescriptors = workspaceInputs.descriptors
  val nonTestDescriptors = workspaceDescriptors.filter { descriptor ->
    val bsn = descriptor.manifest.bundleSymbolicName?.key.orEmpty()
    !bsn.contains(".tests") && !bsn.endsWith(".test")
  }
  val requestedBundles = bundleFilters.toSet()
  val descriptorsToAnalyze = if (requestedBundles.isEmpty()) {
    nonTestDescriptors
  } else {
    nonTestDescriptors.filter { descriptor ->
      descriptor.manifest.bundleSymbolicName?.key in requestedBundles
    }
  }
  val missingBundles = requestedBundles - descriptorsToAnalyze.mapNotNull { it.manifest.bundleSymbolicName?.key }.toSet()
  if (missingBundles.isNotEmpty()) {
    logger.severe("No workspace bundle matched --bundle: ${missingBundles.joinToString(", ")}")
    return 2
  }
  val skippedCount = workspaceDescriptors.size - nonTestDescriptors.size
  if (skippedCount > 0) {
    logger.info("Skipping $skippedCount test bundles for API analysis.")
  }
  logger.info("Analyzing ${descriptorsToAnalyze.size} workspace bundles.")

  val baselineRootPath = resolveApiAnalyzeBaselineRootPath(apiContext, baselineRootValue, profilePath)
  val baselineTargetDefinition = baselineRootPath.takeIf { it.toString().lowercase(Locale.ROOT).endsWith(".target") }
  if (!Files.exists(baselineRootPath)) {
    logger.severe("Baseline root path does not exist: ${baselineRootPath.toAbsolutePath().normalize()}")
    return 2
  }
  val baselineRootForIndex = if (baselineTargetDefinition != null) {
    val existingBaselineProfilePath = resolveApiAnalyzeProvisionedBaselineProfilePath(apiContext, outputRoot)
    if (existingBaselineProfilePath == null || !Files.exists(existingBaselineProfilePath)) {
      logger.severe(
        "Baseline target is a .target file, but no provisioned api-baseline profile exists. " +
          "Run 'pde target install api-baseline' first."
      )
      return 2
    }
    logger.info("Baseline: using existing provisioned profile ${existingBaselineProfilePath.toAbsolutePath().normalize()}")
    existingBaselineProfilePath
  } else {
    baselineRootPath
  }
  val baselineIndex = TargetPlatformCache.buildWithCache(listOf(baselineRootForIndex))

  val analyzerRuntime = analyzerRuntimeResolver(outputRoot)
  if (analyzerRuntime == null) {
    return 2
  }
  val launcherExecutable = analyzerRuntime.launcherExecutable
  val configurationDirOverride = analyzerRuntime.configurationDir.toString()
  val dataDirOverride = analyzerRuntime.dataDir.toString()
  val dependencyPlan = buildCompilePlanForWarning(apiContext, targetIndex, workspaceInputs)

  val syntheticRoot = outputRoot.resolve("synthetic-artifacts")
  val directDependencyTargetBundles = selectedTargetBundlesForAnalyzer(
    dependencyPlan,
    targetIndex,
    extraRequirerManifests = workspaceDescriptors.map { it.manifest }
  )
  val baselineDependencyPlan = buildCompilePlanForWarning(apiContext, baselineIndex, workspaceInputs)
  val baselineCounterparts = descriptorsToAnalyze.mapNotNull { descriptor ->
    descriptor.manifest.bundleSymbolicName?.key?.let { baselineIndex.get(it) }
  }
  val directBaselineTargetBundles = selectedTargetBundlesForAnalyzer(
    baselineDependencyPlan,
    baselineIndex,
    extraRequirerManifests = workspaceDescriptors.map { it.manifest },
    extraSeedBundles = baselineCounterparts
  )
  logger.info("Reduced baseline closure to ${directBaselineTargetBundles.size} bundle(s) for ${descriptorsToAnalyze.size} analyzed bundle(s).")
  val baselineArtifacts = AnalyzerArtifactMaterializer.materialize(
    AnalyzerArtifactMaterializerInput(targetBundles = directBaselineTargetBundles),
    AnalyzerArtifactMaterializerOptions(syntheticRoot.resolve("baseline"))
  )
  if (!logAnalyzerArtifactDiagnostics("baseline", baselineArtifacts.diagnostics)) return 2

  // Materialize each selected bundle's own current/dependency artifacts individually (cheap file
  // IO), but fold them into ONE BatchApiAnalyzerInput so only a single analyzer JVM gets launched
  // for the whole run. Building the OSGi baselines inside that JVM is the expensive part
  // (~seconds to a minute per JVM startup), so it must happen once per invocation, not once per
  // bundle.
  val currentBundleInfos = mutableListOf<CurrentBundleInfo>()
  val dependencyArtifactsByPath = linkedMapOf<String, AnalyzerBundleArtifact>()
  descriptorsToAnalyze.forEach { descriptor ->
    val label = descriptor.manifest.bundleSymbolicName?.key ?: descriptor.path.toString()
    logger.info("Running API analysis for $label")
    val suffix = label.replace(Regex("[^A-Za-z0-9_.-]"), "_")
    val currentBsn = descriptor.manifest.bundleSymbolicName?.key
    if (currentBsn == null) {
      logger.severe("Workspace bundle has no Bundle-SymbolicName: ${descriptor.path}")
      return 2
    }
    val dependencyWorkspaceBundles = selectedWorkspaceBundlesForAnalyzer(dependencyPlan, workspaceInputs.descriptors, currentBsn)
    // The "current" and "dependencies" scopes are materialized via two separate materialize() calls
    // (each a narrow slice of this bundle's real analyzer input), so neither call's own manifest
    // list is a complete provider universe for Require-Bundle resolution: the current bundle's own
    // Require-Bundle entries are typically satisfied by dependency-scope artifacts, and a
    // dependency-scope bundle may legitimately Require-Bundle the current bundle itself. Skip each
    // call's self-contained UNRESOLVED_REQUIRE_BUNDLE_PROVIDER check and instead compute it once
    // against the union of both scopes' manifests below, so a requirement satisfied by the OTHER
    // scope isn't falsely flagged.
    val currentArtifacts = AnalyzerArtifactMaterializer.materialize(
      AnalyzerArtifactMaterializerInput(workspaceBundles = listOf(descriptor)),
      AnalyzerArtifactMaterializerOptions(syntheticRoot.resolve("current").resolve(suffix)),
      computeRequireBundleDiagnostics = false
    )
    val dependencyArtifacts = AnalyzerArtifactMaterializer.materialize(
      AnalyzerArtifactMaterializerInput(
        targetBundles = directDependencyTargetBundles,
        workspaceBundles = dependencyWorkspaceBundles
      ),
      AnalyzerArtifactMaterializerOptions(syntheticRoot.resolve("dependencies").resolve(suffix)),
      computeRequireBundleDiagnostics = false
    )
    val combinedRequireBundleDiagnostics = AnalyzerArtifactMaterializer.unresolvedRequireBundleDiagnostics(
      currentArtifacts.manifests + dependencyArtifacts.manifests
    )
    val currentManifestPaths = currentArtifacts.manifests.map { it.first }.toSet()
    val (currentRequireBundleDiagnostics, dependencyRequireBundleDiagnostics) =
      combinedRequireBundleDiagnostics.partition { it.path in currentManifestPaths }
    val diagnosticsOk = listOf(
      "current" to currentArtifacts.diagnostics + currentRequireBundleDiagnostics,
      "dependencies" to dependencyArtifacts.diagnostics + dependencyRequireBundleDiagnostics
    ).all { (scope, diagnostics) -> logAnalyzerArtifactDiagnostics("$label $scope", diagnostics) }
    if (!diagnosticsOk) return 2
    val reportPath = if (reportOpt != null && descriptorsToAnalyze.size == 1) {
      Paths.get(reportOpt)
    } else {
      // Must end in .json: inferReportPaths() (add-all-from-report / add-filter) discovers reports
      // by file extension. Without it, a bundle whose BSN happens to end in ".json" (e.g.
      // org.knime.gateway.json) would be the ONLY report discovered, and every other bundle's
      // report would silently go unmatched.
      outputRoot.resolve("reports").resolve("$suffix.json")
    }
    val builtInput = resolveAnalyzerBundleInput(
      currentBundleSymbolicName = currentBsn,
      currentArtifacts = currentArtifacts.artifacts,
      dependencyArtifacts = dependencyArtifacts.artifacts,
      baselineArtifacts = baselineArtifacts.artifacts,
      outputReportPath = reportPath,
      apiFilterFile = descriptor.path.resolve(".settings").resolve(".api_filters")
    )
    val workspaceProjectName: String? = if (workspaceDataPath != null) {
      WorkspaceProjectNames.projectName(currentBsn)
    } else null
    currentBundleInfos += CurrentBundleInfo(
      currentBundle = builtInput.currentBundle.copy(workspaceProjectName = workspaceProjectName),
      outputReportPath = builtInput.outputReportPath,
      apiFilterPath = builtInput.apiFilterFile
    )
    builtInput.dependencyArtifacts.forEach { artifact ->
      dependencyArtifactsByPath.putIfAbsent(artifact.path.toAbsolutePath().normalize().toString(), artifact)
    }
  }
  if (currentBundleInfos.isEmpty()) {
    return 0
  }

  val currentBsns = currentBundleInfos.map { it.currentBundle.bundleSymbolicName }.toSet()
  val batchDependencyArtifacts = dependencyArtifactsByPath.values.filterNot { it.bundleSymbolicName in currentBsns }
  val batchBaselineArtifacts = baselineArtifacts.artifacts.distinctBy { it.path.toAbsolutePath().normalize().toString() }

  // --log convention for the batch invocation: there is now exactly one analyzer JVM for the
  // whole run, so --log (when given) names that single shared log file directly -- no more
  // per-bundle suffixing. Falling back to a fixed "batch.log" name (instead of the old
  // per-bundle "<suffix>.log") when only --report is given keeps the same "auto-log-when-
  // reporting" behavior for the common single-bundle case.
  val batchLogFile = logFileOpt?.let { Paths.get(it) }
    ?: reportOpt?.let { outputRoot.resolve("report-logs").resolve("batch.log") }

  val workspaceDataDirString = workspaceDataPath?.toAbsolutePath()?.normalize()?.toString()
  // The analyzer JVM's own log goes to batchLogFile (when set), so a hard failure inside it would
  // otherwise surface here only as "exited with code 1". The harness writes the per-bundle reason
  // to this file; delete any previous one so a stale summary is never attributed to this run.
  val failureSummaryPath = outputRoot.resolve("results").resolve("api-baseline-failures.json")
  Files.deleteIfExists(failureSummaryPath)
  val invocation = writeBatchApiAnalyzerLaunchPlan(
    launcherExecutable = launcherExecutable,
    configurationDir = configurationDirOverride,
    dataDir = workspaceDataDirString ?: dataDirOverride,
    applicationId = DIRECT_API_ANALYZER_APPLICATION_ID,
    inputPath = outputRoot.resolve("inputs").resolve("batch.json"),
    input = BatchApiAnalyzerInput(
      currentBundles = currentBundleInfos,
      dependencyArtifacts = batchDependencyArtifacts,
      baselineArtifacts = batchBaselineArtifacts,
      workspaceDataDir = workspaceDataDirString,
      applyApiFilters = !noFiltersOpt,
      sanityCheck = !noSanityCheckOpt,
      failureSummaryPath = failureSummaryPath.toAbsolutePath().normalize().toString()
    ),
    logFile = batchLogFile
  ).invocation
  logger.info("Launching one analyzer JVM for ${currentBundleInfos.size} bundle(s): ${currentBsns.sorted().joinToString(", ")}")
  val exitCode = if (workspaceDataPath != null) {
    WorkspaceLiveMarker.liveOwner(workspaceDataPath)?.let { owner ->
      logger.severe(WorkspaceLiveMarker.inUseMessage("pde api-baseline check", workspaceDataPath, owner, WorkspaceLiveMarker.HINT_BUILD_VIA_EDITOR))
      return 2
    }
    WorkspaceLiveMarker.hold(workspaceDataPath, "pde api-baseline check").use { analyzerRunner(invocation) }
  } else {
    analyzerRunner(invocation)
  }
  if (exitCode == 0) {
    currentBundleInfos.forEach { info ->
      println("Wrote API baseline report: ${info.outputReportPath.toAbsolutePath().normalize()}")
    }
  } else {
    reportApiAnalysisFailures(failureSummaryPath, batchLogFile)
  }
  return exitCode
}

/**
 * Prints the reasons the analyzer JVM recorded for each failed bundle. No report was written for
 * those bundles (a stale one from an earlier run is deleted by the harness).
 */
internal fun reportApiAnalysisFailures(failureSummaryPath: Path, logFile: Path?) {
  val summary = if (Files.isRegularFile(failureSummaryPath)) {
    try {
      ApiAnalysisFailureSummaryJson.read(failureSummaryPath)
    } catch (e: Exception) {
      logger.warning("Could not read analyzer failure summary ${failureSummaryPath.toAbsolutePath().normalize()}: ${e.message}")
      null
    }
  } else null
  if (summary == null || summary.failures.isEmpty()) {
    logger.severe(
      "API analysis failed without a recorded per-bundle reason" +
        (logFile?.let { "; see ${it.toAbsolutePath().normalize()}" } ?: "") + "."
    )
    return
  }
  summary.failures.forEach { failure ->
    logger.severe("API analysis failed for ${failure.bundleSymbolicName}: ${failure.message}")
  }
  logger.severe("No API baseline report written for ${summary.failures.size} bundle(s)" +
    (logFile?.let { "; analyzer log: ${it.toAbsolutePath().normalize()}" } ?: "") + ".")
}

private fun resolvePackagedWorkspaceSetupRuntime(outputRoot: Path): EquinoxAppRuntime? =
  resolveInstalledEquinoxAppRuntime(outputRoot, WORKSPACE_SETUP_APPLICATION_ID, "pde jdt-workspace init")

fun workspaceSetupMain(
  args: Array<String>,
  equinoxRuntimeResolver: (outputRoot: Path) -> EquinoxAppRuntime? = ::resolvePackagedWorkspaceSetupRuntime,
  equinoxAppRunner: (EquinoxAppInvocation) -> Int = ::runEquinoxApp
): Int {
  val normalizedArgs = normalizeArgsWithImplicitConfig(args, compileOptionsRequiringValue)
  val parser = ArgParser("pde jdt-workspace init ${maturityTag("WIP")}")
  val configFileOpt by parser.option(
    ArgType.String,
    fullName = "config",
    description = "YAML launch configuration"
  )
  val workspaceRoots by parser.option(ArgType.String, fullName = "workspace", shortName = "w", description = "Workspace bundle directory (repeatable)").multiple()
  val outputRoot by parser.option(ArgType.String, fullName = "output-root", description = "Output directory (default: .jdtls/workspace)")
  val dataDirOpt by parser.option(ArgType.String, fullName = "data-dir", description = "Workspace data directory for Eclipse projects (default: <output-root>/data)")
  val framework by parser.option(ArgType.String, fullName = "framework", description = "Framework BSN").default("org.eclipse.osgi")
  parser.parse(normalizedArgs)
  configureLogging(Level.INFO, shouldUseColor())

  val configFile = configFileOpt ?: discoverConfigFile()?.toString()
  if (configFile == null) {
    logger.severe(Prerequisites.noLaunchConfig())
    return 2
  }
  val resolvedConfigFile = Paths.get(configFile)
  if (!Files.exists(resolvedConfigFile)) {
    logger.severe("Launch config does not exist: ${resolvedConfigFile.toAbsolutePath().normalize()}")
    return 2
  }
  logger.info("Using launch config at ${resolvedConfigFile.toAbsolutePath().normalize()}")

  val configContext = LaunchConfigLoader.load(resolvedConfigFile)
  val extraBundles = configuredExtraBundles(configContext)
  val pinnedVersions = configuredPinnedVersions(configContext)
  logActiveExtraBundles(extraBundles)
  val profilePath = resolveProfilePath(configContext)
  if (profilePath == null) {
    logger.severe("target profile path missing in YAML config; set target.profileId + target.p2Path.")
    return 2
  }
  if (!Files.exists(profilePath)) {
    logger.severe(Prerequisites.targetNotInstalled(profilePath))
    return 2
  }

  val targetIndex = TargetPlatformCache.buildWithCache(listOf(profilePath))
  val workspaceInputs = WorkspaceModuleResolver.resolve(configContext, allowMissingClasses = true)
  if (workspaceInputs.descriptors.isEmpty()) {
    logger.severe("No workspace bundles resolved from config; add bundles.")
    return 2
  }
  val env = LaunchEnvironment(
    targetIndex = targetIndex,
    workspaceEntries = workspaceInputs.descriptors,
    resolverOptions = ResolveOptions(
      whitelistPrefixes = emptySet(),
      preferWorkspace = true,
      includeHostsForFragments = true,
      pinnedVersions = pinnedVersions,
      extraBundles = extraBundles
    ),
    autoStartBundles = emptyMap(),
    startupLevels = emptyMap(),
    devProperties = emptyMap()
  )
  val options = LauncherOptions(
    frameworkBSN = framework,
    autoStartDefault = false
  )
  val planResult = LaunchPlanner.build(env, options)
  logPlanSummary(planResult)

  val workspaceSpecs = workspaceInputs.descriptors.map { descriptor ->
    val bsn = descriptor.manifest.bundleSymbolicName?.key ?: error("No BSN")
    val version = descriptor.manifest.bundleVersion?.toString() ?: "0.0.0"
    val deps = planResult.workspaceDependencies[bsn]?.toList() ?: emptyList()
    descriptor.toWorkspaceProjectSpec(version, deps)
  }
  // Bundle-ClassPath-aware: some target bundles (e.g. org.knime.core) declare their actual
  // classes inside nested jars (Bundle-ClassPath: knime-core.jar,...) rather than at the bundle
  // root. planResult.plan.bundles (BundleStartSpec.location) is scoped for launching an Equinox
  // runtime, where the OSGi classloader resolves Bundle-ClassPath itself -- it deliberately only
  // carries the bundle's raw install directory, which JDT can't see classes through. selectedBundles
  // carries the same ResolvedBundle set with classPathEntries already expanded (the same field
  // `pde compile`'s CompileClasspathResolver consumes), so use that instead.
  val targetClasspath = planResult.selectedBundles
    .filter { !it.isWorkspace }
    .flatMap { it.classPathEntries }
    .map { it.toString() }
    .distinct()
  val input = WorkspaceSetupInput(projects = workspaceSpecs, targetClasspath = targetClasspath)

  val resolvedOutputRoot = outputRoot?.let { Paths.get(it) } ?: Paths.get(DEFAULT_WORKSPACE_OUTPUT_ROOT)
  val inputsDir = resolvedOutputRoot.resolve("inputs")
  Files.createDirectories(inputsDir)
  val inputPath = inputsDir.resolve("workspace-setup.json")
  Files.writeString(inputPath, WorkspaceSetupInputJson.write(input))

  val dataDir = dataDirOpt?.let { Paths.get(it) } ?: resolvedOutputRoot.resolve("data")
  WorkspaceLiveMarker.liveOwner(dataDir)?.let { owner ->
    logger.severe(WorkspaceLiveMarker.inUseMessage("pde jdt-workspace init", dataDir, owner, WorkspaceLiveMarker.HINT_BUILD_VIA_EDITOR))
    return 2
  }
  val runtime = equinoxRuntimeResolver(resolvedOutputRoot) ?: return 2
  val invocation = EquinoxAppInvocation(
    launcherExecutable = runtime.launcherExecutable,
    configurationDir = runtime.configurationDir.toString(),
    dataDir = dataDir.toString(),
    applicationId = WORKSPACE_SETUP_APPLICATION_ID,
    args = listOf("--input", inputPath.toString())
  )
  val exitCode = WorkspaceLiveMarker.hold(dataDir, "pde jdt-workspace init").use { equinoxAppRunner(invocation) }
  if (exitCode == 0) {
    logger.info("Workspace setup complete. Data dir: ${dataDir.toAbsolutePath()}")
  }
  return exitCode
}

private fun resolvePackagedJdtBuildRuntime(outputRoot: Path, cleanRuntime: Boolean): EquinoxAppRuntime? =
  resolveInstalledEquinoxAppRuntime(outputRoot, JDT_BUILD_APPLICATION_ID, "pde jdt-workspace build", cleanRuntime)

fun jdtBuildMain(
  args: Array<String>,
  equinoxRuntimeResolver: (outputRoot: Path, cleanRuntime: Boolean) -> EquinoxAppRuntime? = ::resolvePackagedJdtBuildRuntime,
  equinoxAppRunner: (EquinoxAppInvocation) -> Int = ::runEquinoxApp
): Int {
  val parser = ArgParser("pde jdt-workspace build ${maturityTag("WIP")}")
  val dataDir by parser.option(ArgType.String, fullName = "data", description = "Workspace data directory (default: <output-root>/data, matching 'pde jdt-workspace init')")
  val fullRebuild by parser.option(ArgType.Boolean, fullName = "full", description = "Force full rebuild").default(false)
  val cleanRuntime by parser.option(ArgType.Boolean, fullName = "clean-runtime", description = "Rewrite the Equinox configuration of the pde runtime instead of reusing it").default(false)
  val outputRoot by parser.option(ArgType.String, fullName = "output-root", description = "Output directory (default: .jdtls/workspace)")
  parser.parse(args)
  configureLogging(Level.INFO, shouldUseColor())

  val resolvedOutputRoot = outputRoot?.let { Paths.get(it) } ?: Paths.get(DEFAULT_WORKSPACE_OUTPUT_ROOT)
  val resolvedDataDir = dataDir?.let { Paths.get(it) } ?: resolvedOutputRoot.resolve("data")
  if (!Files.exists(resolvedDataDir)) {
    logger.severe("Workspace data directory not found: ${resolvedDataDir.toAbsolutePath().normalize()}")
    logger.severe("Run 'pde jdt-workspace init' first to create the JDT workspace.")
    return 2
  }
  WorkspaceLiveMarker.liveOwner(resolvedDataDir)?.let { owner ->
    logger.severe(WorkspaceLiveMarker.inUseMessage("pde jdt-workspace build", resolvedDataDir, owner, WorkspaceLiveMarker.HINT_BUILD_VIA_EDITOR))
    return 2
  }

  val resultPath = resolvedOutputRoot.resolve("results").resolve("jdt-build.json")
  Files.deleteIfExists(resultPath)
  val input = JdtBuildInput(fullRebuild = fullRebuild, resultPath = resultPath.toAbsolutePath().normalize().toString())
  val inputsDir = resolvedOutputRoot.resolve("inputs")
  Files.createDirectories(inputsDir)
  val inputPath = inputsDir.resolve("jdt-build.json")
  Files.writeString(inputPath, JdtBuildInputJson.write(input))

  val runtime = equinoxRuntimeResolver(resolvedOutputRoot, cleanRuntime) ?: return 2
  val invocation = EquinoxAppInvocation(
    launcherExecutable = runtime.launcherExecutable,
    configurationDir = runtime.configurationDir.toString(),
    dataDir = resolvedDataDir.toString(),
    applicationId = JDT_BUILD_APPLICATION_ID,
    args = listOf("--input", inputPath.toString())
  )
  // The app prints `path:line: error: message` lines plus a summary on inherited stdout and
  // returns 1 when any ERROR marker remains; the same data lands in <output-root>/results/jdt-build.json.
  val exitCode = WorkspaceLiveMarker.hold(resolvedDataDir, "pde jdt-workspace build").use { equinoxAppRunner(invocation) }
  if (exitCode != 0) {
    logger.severe("JDT build failed (exit $exitCode). Details: ${resultPath.toAbsolutePath().normalize()}")
  }
  return exitCode
}

/**
 * `pde compile`. [failureHint] names a missing prerequisite of a workspace bundle that failed to compile
 * (given the bundle directory), e.g. jars that `pde fetch-jars` has not fetched yet; null when there is none.
 */
fun compileMain(args: Array<String>, failureHint: (bundlePath: Path) -> String? = { null }): Int {
  val normalizedArgs = normalizeArgsWithImplicitConfig(args, compileOptionsRequiringValue)
  val parser = ArgParser("pde compile ${maturityTag("usable")}")
  val configFileOpt by parser.option(
    ArgType.String,
    fullName = "config",
    description = "YAML launch configuration (supports target.extraBundles and target.pinnedVersions)"
  )
  val workspaceRoots by parser.option(ArgType.String, fullName = "workspace", shortName = "w", description = "Workspace bundle directory (repeatable)").multiple()
  val framework by parser.option(ArgType.String, fullName = "framework", description = "Framework BSN").default("org.eclipse.osgi")
  val json by parser.option(ArgType.Boolean, fullName = "json", description = "Emit compile specs as JSON").default(false)
  val debugInfo by parser.option(ArgType.Boolean, fullName = "debug", description = "Emit debug info (lines/vars/source)").default(false)
  val resultsJson by parser.option(ArgType.String, fullName = "results-json", description = "Write compile results to JSON file")
  val outputRoot by parser.option(ArgType.String, fullName = "output-root", description = "Override workspace bundle output dir (relative to module root, e.g., bin); pde run/prepare-run find the classes there only if the bundle sets matching classRoots in pde.yaml")
  val showWarnings by parser.option(
    ArgType.Boolean,
    fullName = "warnings",
    description = "Print full compiler warning and info text (default: one summary line per bundle)"
  ).default(false)
  val configPos by parser.argument(
    ArgType.String,
    description = "YAML launch configuration (positional)"
  ).optional()
  parser.parse(normalizedArgs)
  configureLogging(Level.INFO, shouldUseColor())

  val configFile = configFileOpt ?: configPos?.takeIf { looksLikeYamlFile(it) }
  val discoveredConfig = configFile?.let { Paths.get(it) } ?: discoverConfigFile()

  if (discoveredConfig != null) {
    if (configFile == null) {
      logger.info("Discovered launch config in ${discoveredConfig.toAbsolutePath()} and will use it.")
    }
    val configContext = LaunchConfigLoader.load(discoveredConfig)
    val compileOutput = resolveCompileSpecs(configContext, framework) ?: return 2
    val specs = compileOutput.specs
      .map { spec ->
        val withDebug = if (debugInfo && spec.isWorkspace) {
          val prefs = spec.compilerPrefs.toMutableMap().apply {
            putIfAbsent("org.eclipse.jdt.core.compiler.debug.localVariable", "generate")
            putIfAbsent("org.eclipse.jdt.core.compiler.debug.lineNumber", "generate")
            putIfAbsent("org.eclipse.jdt.core.compiler.debug.sourceFile", "generate")
          }
          spec.copy(compilerPrefs = prefs)
        } else spec
        if (spec.isWorkspace && outputRoot != null) {
          val overrideDir = Paths.get(spec.bundlePath).resolve(outputRoot).normalize()
          withDebug.copy(outputDirectory = overrideDir.toString())
        } else withDebug
      }

    if (json) {
      println(jsonMapper.writerWithDefaultPrettyPrinter().writeValueAsString(specs))
      return 0
    }

    val results = CompileExecutor.compile(
      specs
    )
    resultsJson?.let { path ->
      jsonMapper.writerWithDefaultPrettyPrinter().writeValue(java.io.File(path), results)
      logger.info("Wrote results to $path")
    }
    val specsByBsn = specs.associateBy { it.bsn }
    results.forEach { result ->
      val spec = specsByBsn[result.bsn]
      if (spec?.isWorkspace == true && result.success && !result.skipped) {
        logger.info("built ${result.bsn} in ${formatDuration(result.durationMillis)}")
      }
      if (result.warnings.isNotEmpty()) {
        logger.warning("${result.bsn}:")
        result.warnings.forEach { logger.warning(it) }
      }
      logCompilerProblemCounts(result, showWarnings)
    }
    results.forEach { r ->
      if (!r.success) {
        val errorsOnly = extractErrorBlocks(r.output)
        if (errorsOnly != null) {
          logger.info("${r.bsn}: FAIL")
          logger.severe(errorsOnly)
        } else {
          logger.info("${r.bsn}: FAIL (warnings only)")
        }
        specsByBsn[r.bsn]?.takeIf { it.isWorkspace }
          ?.let { failureHint(Paths.get(it.bundlePath)) }
          ?.let { logger.severe("${r.bsn}: $it") }
      }
    }
    return if (results.all { it.success }) 0 else 1
  }

  if (configFile == null) {
    logger.severe(Prerequisites.noLaunchConfig())
  } else {
    logger.severe("Launch config not found at ${Paths.get(configFile).toAbsolutePath()}")
  }
  return 2
}

/**
 * What [resolveCompileClasspaths] resolves: the compile [output], and the target index and workspace bundles it
 * was resolved from.
 */
data class CompileResolution(
  val output: CompileService.Output,
  val targetIndex: TargetPlatformIndex,
  val workspace: List<WorkspaceBundleDescriptor>
)

/**
 * Resolve what `pde compile` compiles against: the launch plan of [configContext]'s workspace bundles and,
 * for each of them, its own resolve closure as a [CompileSpec]. Shared by `pde compile` and
 * `pde ide-init idea --static-classpath`. Logs the reason and returns null when the target platform
 * is not configured or not installed.
 */
fun resolveCompileSpecs(
  configContext: LaunchConfigContext,
  framework: String = "org.eclipse.osgi"
): CompileService.Output? = resolveCompileClasspaths(configContext, framework)?.output

/**
 * [resolveCompileSpecs] with the target index and workspace bundles it resolved from.
 */
fun resolveCompileClasspaths(
  configContext: LaunchConfigContext,
  framework: String = "org.eclipse.osgi"
): CompileResolution? {
  val extraBundles = configuredExtraBundles(configContext)
  val pinnedVersions = configuredPinnedVersions(configContext)
  logActiveExtraBundles(extraBundles)
  val profilePath = resolveProfilePath(configContext)
  if (profilePath == null) {
    logger.severe("target profile path missing in YAML config; set target.profileId + target.p2Path.")
    return null
  }
  if (!Files.exists(profilePath)) {
    logger.severe(Prerequisites.targetNotInstalled(profilePath))
    return null
  }

  val targetIndex = TargetPlatformCache.buildWithCache(listOf(profilePath))
  val workspaceInputs = WorkspaceModuleResolver.resolve(configContext, allowMissingClasses = true)
  val hasWorkspaceModules = workspaceInputs.descriptors.isNotEmpty()
  val workspaceEntries = if (hasWorkspaceModules) {
    workspaceInputs.descriptors
  } else {
    listOfNotNull(syntheticEntry(configContext, targetIndex))
  }
  val env = LaunchEnvironment(
    targetIndex = targetIndex,
    workspaceEntries = workspaceEntries,
    resolverOptions = ResolveOptions(
      whitelistPrefixes = emptySet(),
      preferWorkspace = hasWorkspaceModules,
      includeHostsForFragments = true,
      pinnedVersions = pinnedVersions,
      extraBundles = extraBundles
    ),
    autoStartBundles = emptyMap(),
    startupLevels = emptyMap(),
    devProperties = emptyMap()
  )
  val options = LauncherOptions(
    frameworkBSN = framework,
    autoStartDefault = false
  )
  val planResult = LaunchPlanner.build(env, options)
  logPlanSummary(planResult)
  // Each workspace bundle compiles against its OWN resolved closure (its declared Require-Bundle
  // ranges), not the aggregate union of every bundle's closure -- which can carry several versions
  // of a multi-version library (e.g. Guava 19 and 33) and make ecj bind an overload the bundle
  // won't have at runtime (compile/launch version skew -> NoSuchMethodError).
  // The closures also get the classpath extras of Eclipse PDE's Plug-in Dependencies container; the
  // launch plan above doesn't, as Eclipse PDE's launch doesn't add them.
  val compileOptions = env.resolverOptions.copy(
    classpathExtras = ClasspathExtras(implicitDependencies = targetImplicitDependencies(configContext))
  )
  val output = CompileService.buildSpecs(
    planResult, workspaceInputs.descriptors, targetIndex, compileOptions
  )
  return CompileResolution(output, targetIndex, workspaceInputs.descriptors)
}

/**
 * Symbolic names in the `<implicitDependencies>` of the target definition, empty without one. Eclipse
 * PDE's RequiredPluginsClasspathContainer.addImplicitDependencies uses only their IDs, not their versions.
 */
private fun targetImplicitDependencies(context: LaunchConfigContext): List<String> {
  val definition = runCatching { resolveTargetDefinition(context) }.getOrNull()
    ?.takeIf { Files.isRegularFile(it) } ?: return emptyList()
  val implicit = runCatching { TargetFileParser.parseImplicitDependencies(definition) }
    .onFailure { logger.warning("Failed to read implicit dependencies from $definition: ${it.message}") }
    .getOrNull().orEmpty()
  if (implicit.isNotEmpty()) {
    logger.info("target implicit dependencies: ${implicit.joinToString(", ") { it.id }}")
  }
  return implicit.map { it.id }
}

private fun formatDuration(durationMillis: Long): String {
  val seconds = durationMillis / 1000.0
  return String.format(Locale.US, "%.2fs", seconds)
}

/**
 * Log one summary line with the bundle's compiler warning and info counts, followed by the full
 * problem text when [showWarnings] is set. Logs nothing for a bundle without warnings or infos.
 */
private fun logCompilerProblemCounts(result: BundleCompileResult, showWarnings: Boolean) {
  val counts = buildList {
    if (result.warningCount > 0) add("${result.warningCount} warning" + if (result.warningCount > 1) "s" else "")
    if (result.infoCount > 0) add("${result.infoCount} info" + if (result.infoCount > 1) "s" else "")
  }
  if (counts.isEmpty()) return
  if (showWarnings) {
    logger.warning("${result.bsn}: ${counts.joinToString(", ")}")
    scanProblemBlocks(result.output, setOf("WARNING", "INFO"))?.let { logger.warning(it) }
  } else {
    logger.warning("${result.bsn}: ${counts.joinToString(", ")} (--warnings for full text)")
  }
}

private fun extractErrorBlocks(output: String): String? {
  val trimmed = output.trim()
  if (trimmed.isEmpty()) return null
  // No structured ECJ problem blocks: surface whatever the compiler said verbatim.
  if (!trimmed.contains("ERROR in")) return trimmed
  return scanProblemBlocks(output, setOf("ERROR"))
}

/**
 * Collect the ECJ problem blocks whose header carries one of [severities] (ERROR, WARNING, INFO),
 * in source order. Blocks run from their header line to the `----------` separator that precedes
 * the next problem entry.
 */
internal fun scanProblemBlocks(output: String, severities: Set<String>): String? {
  val lines = output.lineSequence().toList()
  val blocks = mutableListOf<String>()
  var i = 0
  val entryRegex = Regex("""^\d+\.\s+(ERROR|WARNING|INFO)\s+in\b""")
  val startMarkers = severities.map { "$it in" }
  while (i < lines.size) {
    val line = lines[i]
    if (startMarkers.none { line.contains(it) }) {
      i++
      continue
    }
    val sb = StringBuilder()
    while (i < lines.size) {
      val current = lines[i]
      sb.append(current).append('\n')
      i++
      if (current.startsWith("----------") && i < lines.size && entryRegex.containsMatchIn(lines[i])) {
        break
      }
    }
    blocks += sb.toString().trimEnd()
  }
  if (blocks.isEmpty()) return null
  return blocks.joinToString("\n")
}

fun main(args: Array<String>) {
  if (args.isNotEmpty() && args[0] == "launch") {
    exitProcess(launchMain(args.drop(1).toTypedArray()))
  }
  if (args.isNotEmpty() && args[0] == "test") {
    val exit = testMain(args.drop(1).toTypedArray())
    exitProcess(exit)
  }

  val parser = ArgParser("pde-resolver")

  val rootsOpt by parser.option(ArgType.String, fullName = "root", shortName = "r", description = "Root path (repeatable)").multiple()
  val cacheFilePath by parser.option(ArgType.String, fullName = "cache-file", shortName = "c", description = "Cache file path (optional)")
  val filterBsn by parser.option(ArgType.String, fullName = "bsn", shortName = "b", description = "Filter by bundle symbolic name")
  val json by parser.option(ArgType.Boolean, fullName = "json", shortName = "j", description = "Output JSON").default(false)

  parser.parse(args)

  val roots = rootsOpt
  if (roots.isEmpty()) {
    logger.severe("No roots provided. Pass one or more paths with --root/-r.")
    return
  }

  val paths: List<Path> = roots.map { File(it).toPath() }
  val cacheFile = cacheFilePath?.let { File(it) }
  val index = TargetPlatformCache.buildWithCache(paths, cacheFile)

  val bundles = index.bundlesByBsn()
  val flat = bundles.entries
    .sortedBy { it.key }
    .flatMap { (bsn, nav) -> nav.entries.map { e -> Triple(bsn, e.key.toString(), e.value.location.toString()) } }
    .let { list -> if (filterBsn != null) list.filter { it.first == filterBsn } else list }

  if (json) {
    val items = flat.joinToString(",") { (bsn, ver, path) ->
      "{" +
        "\"bsn\":\"${escape(bsn)}\"," +
        "\"version\":\"${escape(ver)}\"," +
        "\"path\":\"${escape(path)}\"" +
      "}"
    }
    val src = index.source.name
    println("{" +
      "\"source\":\"$src\"," +
      "\"count\":${flat.size}," +
      "\"bundles\":[" + items + "]" +
    "}")
  } else {
    logger.info("Source: ${index.source}; bundles: ${flat.size}")
    flat.forEach { (bsn, ver, path) -> logger.info("$bsn@$ver -> $path") }
  }
}

internal fun currentOsgiOs(): String {
  val name = System.getProperty("os.name").lowercase()
  return when {
    name.contains("mac") -> "macosx"
    name.contains("win") -> "win32"
    else -> "linux"
  }
}

internal fun currentOsgiWs(): String {
  val name = System.getProperty("os.name").lowercase()
  return when {
    name.contains("mac") -> "cocoa"
    name.contains("win") -> "win32"
    else -> "gtk"
  }
}

internal fun currentOsgiArch(): String {
  val arch = System.getProperty("os.arch").lowercase()
  return when {
    arch == "aarch64" || arch == "arm64" -> "aarch64"
    else -> "x86_64"
  }
}

private fun escape(s: String): String = s.replace("\\", "\\\\").replace("\"", "\\\"")
