package cn.varsa.pde.launch

import cn.varsa.cli.core.CliCommandGroup
import cn.varsa.cli.core.CliCommandLeaf
import cn.varsa.cli.core.CliOption
import cn.varsa.pde.resolver.cli.PdeRuntime
import cn.varsa.pde.resolver.cli.PdeRuntimeInstallException
import java.nio.file.Paths

/**
 * `pde runtimes install|status|remove`: manages the shared Eclipse runtime of the optional commands
 * (see [PdeRuntime]). Nothing else downloads it; the optional commands only look for it
 * ([requiresPdeRuntime]).
 */
internal object RuntimesCommand {
  /** Replaceable in tests; production code always uses the runtime location of the running CLI. */
  internal var runtimeProvider: () -> PdeRuntime = { PdeRuntime.current() }

  fun install(args: Array<String>): Int {
    var from: String? = null
    var force = false
    var index = 0
    while (index < args.size) {
      when (val arg = args[index]) {
        "--from" -> from = args.getOrNull(++index) ?: return usageError("--from needs a path to a runtime archive")
        "--force" -> force = true
        else -> if (arg.startsWith("--from=")) from = arg.removePrefix("--from=") else return usageError("Unknown argument '$arg'")
      }
      index++
    }
    val runtime = runtimeProvider()
    val existing = runtime.installed()
    if (existing != null && !force) {
      println("pde runtime ${existing.version} is already installed at ${existing.dir} (use --force to reinstall).")
      return 0
    }
    return try {
      val installed = if (from != null) {
        val archive = Paths.get(from).toAbsolutePath().normalize()
        println("Installing pde runtime ${runtime.cliVersion} from $archive")
        runtime.installFromArchive(archive)
      } else {
        println("Installing pde runtime ${runtime.cliVersion} from ${runtime.assetUrl}")
        runtime.installFromRelease { println(it) }
      }
      println("Installed pde runtime ${installed.version} (${installed.bundleCount} bundles) at ${installed.dir}")
      0
    } catch (e: PdeRuntimeInstallException) {
      System.err.println("[ERROR] ${e.message}")
      1
    }
  }

  fun status(args: Array<String>): Int {
    if (args.isNotEmpty()) return usageError("'pde runtimes status' takes no arguments")
    val runtime = runtimeProvider()
    val installed = runtime.installed()
    println("pde version:  ${runtime.cliVersion}")
    if (installed != null) {
      println("runtime:      installed (${installed.bundleCount} bundles)")
      println("location:     ${installed.dir}")
    } else {
      println("runtime:      not installed")
      println("location:     ${runtime.installDir}")
      println("install with: pde runtimes install")
    }
    val others = runtime.installedVersions().filter { it != runtime.cliVersion }
    if (others.isNotEmpty()) {
      println("other versions in ${runtime.root}: ${others.joinToString(", ")} (remove with 'pde runtimes remove --all')")
    }
    return if (installed != null) 0 else 1
  }

  fun remove(args: Array<String>): Int {
    val all = when {
      args.isEmpty() -> false
      args.toList() == listOf("--all") -> true
      else -> return usageError("Unknown argument '${args.first()}'")
    }
    val runtime = runtimeProvider()
    if (all) {
      val removed = runtime.removeAll()
      println(if (removed.isEmpty()) "No pde runtimes installed in ${runtime.root}." else "Removed pde runtimes ${removed.joinToString(", ")} from ${runtime.root}.")
    } else if (runtime.remove()) {
      println("Removed pde runtime ${runtime.cliVersion} from ${runtime.installDir}.")
    } else {
      println("No pde runtime ${runtime.cliVersion} installed at ${runtime.installDir}.")
    }
    return 0
  }

  private fun usageError(message: String): Int {
    System.err.println("[ERROR] $message")
    return 2
  }

  val commandGroup = CliCommandGroup(
    name = "runtimes",
    description = """
      Install the Eclipse runtime of the optional commands (api-baseline, format, jdt-workspace, lsp init/run)

      Those commands run on a shared Equinox runtime that is not part of the pde distribution.
      Install it once per pde version with `pde runtimes install`; it goes to
      ~/.cache/pde/runtimes/<pde-version>/ (override the root with PDE_RUNTIMES_DIR).
      Nothing downloads it implicitly: a command that needs it fails until it is installed.
      The core commands (target install, compile, run, test, fetch-jars) never need it.
    """.trimIndent(),
    children = listOf(
      CliCommandLeaf(
        name = "install",
        description = "Download the runtime of this pde version from its GitHub release and verify its sha256 " +
          "(--from <zip> installs a local archive, e.g. a development build)",
        handler = { args -> install(args) },
        mixinStandardHelpOptions = true,
        options = listOf(
          CliOption(listOf("--from"), "Install from a local pde-runtime-<version>.zip instead of downloading it; a <zip>.sha256 next to it is checked", takesValue = true, valueLabel = "zip"),
          CliOption(listOf("--force"), "Reinstall even if the runtime is already installed")
        )
      ),
      CliCommandLeaf(
        name = "status",
        description = "Show whether the runtime of this pde version is installed, and where (exit 1 if not)",
        handler = { args -> status(args) },
        mixinStandardHelpOptions = true
      ),
      CliCommandLeaf(
        name = "remove",
        description = "Delete the runtime of this pde version (--all: of every version)",
        handler = { args -> remove(args) },
        mixinStandardHelpOptions = true,
        options = listOf(CliOption(listOf("--all"), "Delete the runtimes of all pde versions"))
      )
    )
  )
}

/**
 * Wraps the handler of a command that runs on the shared pde runtime: fails with the install hint before the
 * command does anything when the runtime is missing. `--help` still works without it.
 */
internal fun requiresPdeRuntime(command: String, handler: (Array<String>) -> Int): (Array<String>) -> Int = { args ->
  val runtime = RuntimesCommand.runtimeProvider()
  if (args.any { it == "--help" || it == "-h" } || runtime.installed() != null) {
    handler(args)
  } else {
    System.err.println("[ERROR] ${PdeRuntime.missingMessage(command, runtime)}")
    2
  }
}
