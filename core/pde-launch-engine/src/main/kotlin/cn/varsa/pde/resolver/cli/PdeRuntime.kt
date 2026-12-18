package cn.varsa.pde.resolver.cli

import java.io.File
import java.net.URI
import java.nio.charset.StandardCharsets
import java.nio.file.Files
import java.nio.file.Path
import java.nio.file.Paths
import java.nio.file.StandardCopyOption
import java.security.MessageDigest
import java.util.Properties
import java.util.zip.ZipFile

/**
 * The shared Equinox runtime of the optional commands (`pde api-baseline check`, `pde format`,
 * `pde jdt-workspace init|build`, `pde lsp init|run`).
 *
 * The runtime is not part of the CLI distribution. `pde runtimes install` assembles it in
 * `<root>/<cli-version>/` (root: `~/.cache/pde/runtimes`), and the commands that need it only look
 * there ([installed]); nothing installs it implicitly. It consists of
 * - the Eclipse bundles pinned in `tools/pde-runtime/runtime-bundles.lock` ([pins], shipped with the CLI),
 *   which [installFromRepository] installs from a p2 repository (default [DEFAULT_REPOSITORY]) with the
 *   p2 installer that `pde target install` uses, and
 * - pde's own app bundle `cn.varsa.pde` ([appBundle]), which ships in the CLI distribution and is copied in.
 *
 * A runtime is valid only while its `plugins/` holds exactly the pinned bundles plus an app bundle identical
 * to the CLI's, so a CLI of another build never runs on it.
 */
class PdeRuntime(
  val root: Path,
  val cliVersion: String,
  val pins: List<PinnedBundle> = bundledPins(),
  val appBundle: Path? = findBundledAppBundle(),
  private val installer: P2Installer = P2Installer.Bundled
) {
  /** Where the runtime of this CLI version is (or would be) installed. */
  val installDir: Path get() = root.resolve(cliVersion)

  /** The installed runtime of this CLI version, or null when there is none or it is not valid. Never installs. */
  fun installed(): InstalledPdeRuntime? = validate(installDir).getOrNull()

  /** Why the runtime directory of this CLI version is not a valid runtime; null when it is valid or absent. */
  fun invalidReason(): String? =
    if (!Files.exists(installDir)) null else validate(installDir).exceptionOrNull()?.message

  /** Versions with a runtime directory under [root], this CLI's version included. */
  fun installedVersions(): List<String> {
    if (!Files.isDirectory(root)) return emptyList()
    return Files.list(root).use { stream ->
      stream.filter { Files.isDirectory(it) && !it.fileName.toString().startsWith(".") }
        .map { it.fileName.toString() }
        .sorted()
        .toList()
    }
  }

  /**
   * Installs the pinned bundles from the p2 [repository] and copies the CLI's app bundle next to them.
   * Replaces an existing install of this version only once the new one is complete. Installer output
   * goes to [log], line by line.
   */
  fun installFromRepository(repository: String = DEFAULT_REPOSITORY, log: (String) -> Unit = {}): InstalledPdeRuntime {
    val app = appBundle ?: throw PdeRuntimeInstallException(
      "This pde has no app bundle ($APP_BUNDLE_DIR/$APP_BUNDLE_BSN*.jar next to its jars), so it can't assemble a runtime. " +
        "Run pde from its distribution, or install a locally built archive with 'pde runtimes install --from <zip>'."
    )
    if (pins.isEmpty()) throw PdeRuntimeInstallException("This pde ships no pinned runtime bundles ($PINS_RESOURCE).")
    val repositoryUri = toRepositoryUri(repository)
    Files.createDirectories(root)
    val work = Files.createTempDirectory(root, ".$cliVersion.p2-")
    val staging = Files.createTempDirectory(root, ".$cliVersion.partial-")
    try {
      val targetFile = work.resolve("pde-runtime.target")
      Files.writeString(targetFile, targetDefinition(repositoryUri, pins), StandardCharsets.UTF_8)
      val bundlePool = work.resolve("bundle-pool")
      val exit = installer.install(
        P2Installer.Request(
          targetDefinition = targetFile,
          p2Path = work.resolve("p2"),
          installFolder = work.resolve("install"),
          bundlePool = bundlePool,
          workingDir = work
        ),
        log
      )
      if (exit != 0) throw PdeRuntimeInstallException(installFailure(repositoryUri, exit))
      val pool = bundlePool.resolve("plugins")
      val plugins = Files.createDirectories(staging.resolve("plugins"))
      val notInstalled = mutableListOf<PinnedBundle>()
      pins.forEach { pin ->
        val source = pin.candidates().map(pool::resolve).firstOrNull(Files::exists)
        if (source == null) notInstalled += pin else Files.move(source, plugins.resolve(source.fileName))
      }
      if (notInstalled.isNotEmpty()) {
        throw PdeRuntimeInstallException(
          "The p2 installer did not install ${notInstalled.size} of the ${pins.size} pinned bundles from $repositoryUri: " +
            notInstalled.take(10).joinToString(", ") { it.fileName } + if (notInstalled.size > 10) ", ..." else ""
        )
      }
      Files.copy(app, plugins.resolve(app.fileName))
      writeProperties(staging, "repository" to repositoryUri.toString())
      return activate(staging) { "Runtime installed from $repositoryUri is not valid: $it" }
    } finally {
      deleteRecursively(work)
      deleteRecursively(staging)
    }
  }

  /**
   * Installs a runtime archive built by `./gradlew :pde-runtime:runtimeDist` (offline use, development builds).
   * The archive has to hold exactly the pinned bundles and the same app bundle as this CLI.
   */
  fun installFromArchive(archive: Path): InstalledPdeRuntime {
    if (!Files.isRegularFile(archive)) throw PdeRuntimeInstallException("Runtime archive not found: ${archive.toAbsolutePath().normalize()}")
    Files.createDirectories(root)
    val staging = Files.createTempDirectory(root, ".$cliVersion.partial-")
    try {
      extractZip(archive, staging)
      writeProperties(staging, "archive" to archive.toAbsolutePath().normalize().toString())
      return activate(staging) { "${archive.fileName} doesn't fit this pde: $it" }
    } finally {
      deleteRecursively(staging)
    }
  }

  /** Removes the runtime of this CLI version; returns false when none was installed. */
  fun remove(): Boolean {
    if (!Files.exists(installDir)) return false
    deleteRecursively(installDir)
    return true
  }

  /** Removes the runtimes of all versions under [root]; returns the removed versions. */
  fun removeAll(): List<String> {
    val versions = installedVersions()
    if (Files.isDirectory(root)) {
      Files.list(root).use { stream -> stream.toList() }.forEach(::deleteRecursively)
    }
    return versions
  }

  /** Validates [staging] and moves it to [installDir], replacing what was there. */
  private fun activate(staging: Path, describe: (String) -> String): InstalledPdeRuntime {
    validate(staging).onFailure { throw PdeRuntimeInstallException(describe(it.message.orEmpty())) }
    deleteRecursively(installDir)
    Files.move(staging, installDir, StandardCopyOption.ATOMIC_MOVE)
    return installed() ?: throw PdeRuntimeInstallException("Runtime installed to $installDir but does not validate.")
  }

  private fun writeProperties(dir: Path, source: Pair<String, String>) {
    val text = "# Installed by 'pde runtimes install'.\nversion=$cliVersion\n${source.first}=${escapeProperty(source.second)}\n"
    Files.writeString(dir.resolve(PROPERTIES_FILE), text, StandardCharsets.UTF_8)
  }

  private fun validate(dir: Path): Result<InstalledPdeRuntime> = runCatching {
    val propertiesFile = dir.resolve(PROPERTIES_FILE)
    require(Files.isRegularFile(propertiesFile)) { "missing $PROPERTIES_FILE" }
    val properties = Properties().apply { Files.newInputStream(propertiesFile).use(::load) }
    val version = properties.getProperty("version")?.trim().orEmpty()
    require(version.isNotEmpty()) { "$PROPERTIES_FILE has no version" }
    val plugins = dir.resolve("plugins")
    require(Files.isDirectory(plugins)) { "missing plugins/ directory" }
    val entries = Files.list(plugins).use { stream -> stream.toList() }
    val (appEntries, bundleEntries) = entries.partition { it.fileName.toString().startsWith(APP_BUNDLE_BSN) }
    val present = bundleEntries.map { PinnedBundle.key(it.fileName.toString()) }.toSet()
    val pinned = pins.map { it.key }.toSet()
    val missing = pins.filter { it.key !in present }
    require(missing.isEmpty()) {
      "${missing.size} pinned bundles are missing (${missing.take(5).joinToString(", ") { it.fileName }}${if (missing.size > 5) ", ..." else ""})"
    }
    val extra = bundleEntries.filter { PinnedBundle.key(it.fileName.toString()) !in pinned }
    require(extra.isEmpty()) {
      "${extra.size} bundles are not pinned (${extra.take(5).joinToString(", ") { it.fileName.toString() }}${if (extra.size > 5) ", ..." else ""})"
    }
    require(appEntries.size == 1) { if (appEntries.isEmpty()) "no $APP_BUNDLE_BSN app bundle" else "${appEntries.size} $APP_BUNDLE_BSN app bundles" }
    require(entries.any { it.fileName.toString().startsWith("org.eclipse.equinox.launcher_") }) { "plugins/ has no org.eclipse.equinox.launcher" }
    require(entries.any { it.fileName.toString().startsWith("org.eclipse.osgi_") }) { "plugins/ has no org.eclipse.osgi" }
    appBundle?.let { cliApp ->
      require(sameContent(appEntries.single(), cliApp)) {
        "its $APP_BUNDLE_BSN app bundle differs from this pde's ($cliApp); it was built by another pde build"
      }
    }
    InstalledPdeRuntime(dir, version, entries.size)
  }

  /** Runs the p2 installer on a target definition; returns its exit code. Replaceable in tests. */
  fun interface P2Installer {
    data class Request(val targetDefinition: Path, val p2Path: Path, val installFolder: Path, val bundlePool: Path, val workingDir: Path)

    fun install(request: Request, log: (String) -> Unit): Int

    /** Arguments of the target installer application (see `tools/target-installer`). */
    fun arguments(request: Request): List<String> = listOf(
      "-profileId", "pde-runtime",
      "-p2Path", request.p2Path.toString(),
      "-targetDefinition", request.targetDefinition.toString(),
      "-install-folder", request.installFolder.toString(),
      "-bundlePool", request.bundlePool.toString(),
      "-includeConfigurePhase", "false"
    )

    /**
     * The installer jar of `pde target install` ([installerJar], default: `lib/target-installer-launcher.jar` of
     * the distribution or `-Dpde.targetInstaller`), with its own runtime cache in [cacheOptions].
     */
    class Launcher(
      private val installerJar: () -> Path?,
      private val cacheOptions: List<String> = listOf("--cache=persistent")
    ) : P2Installer {
      override fun install(request: Request, log: (String) -> Unit): Int {
        val jar = installerJar() ?: throw PdeRuntimeInstallException(
          "This pde has no p2 installer (lib/$TARGET_INSTALLER_JAR next to its jars, or -D$TARGET_INSTALLER_PROPERTY=<jar>)."
        )
        val command = listOf(resolveJavaBin(), "-jar", jar.toString()) + cacheOptions + "--" + arguments(request)
        val process = ProcessBuilder(command).directory(request.workingDir.toFile()).redirectErrorStream(true).start()
        process.inputStream.bufferedReader().useLines { lines -> lines.forEach(log) }
        return process.waitFor()
      }
    }

    companion object {
      /** The installer the CLI ships for `pde target install`. */
      val Bundled: P2Installer = Launcher({ findTargetInstallerJar() })
    }
  }

  companion object {
    const val PROPERTIES_FILE = "pde-runtime.properties"
    const val UNVERSIONED = "0.0.0"

    /**
     * The p2 repository the pins were resolved from; keep it equal to `p2Repositories` in gradle.properties
     * (PdeRuntimeTest checks this).
     */
    const val DEFAULT_REPOSITORY = "https://download.eclipse.org/releases/2024-12"
    const val APP_BUNDLE_BSN = "cn.varsa.pde"
    /** Directory next to the CLI's jars (`lib/`) with the app bundle. */
    const val APP_BUNDLE_DIR = "pde-runtime"
    /** Classpath resource with the pinned bundle file names (a copy of `tools/pde-runtime/runtime-bundles.lock`). */
    const val PINS_RESOURCE = "pde-runtime-bundles.lock"
    private const val TARGET_INSTALLER_JAR = "target-installer-launcher.jar"
    private const val TARGET_INSTALLER_PROPERTY = "pde.targetInstaller"

    /** Overrides the runtimes root (default `~/.cache/pde/runtimes`). */
    const val ROOT_PROPERTY = "pde.runtimes.dir"
    const val ROOT_ENV = "PDE_RUNTIMES_DIR"
    /** Overrides the p2 repository of `pde runtimes install` (default [DEFAULT_REPOSITORY]), e.g. for a mirror. */
    const val REPOSITORY_PROPERTY = "pde.runtimes.repository"
    const val REPOSITORY_ENV = "PDE_RUNTIMES_REPOSITORY"
    /** Overrides the app bundle (default: `lib/pde-runtime/cn.varsa.pde*.jar` of the distribution). */
    const val APP_BUNDLE_PROPERTY = "pde.runtimes.appBundle"

    /** The runtime location of the running CLI, honouring [ROOT_PROPERTY]/[ROOT_ENV]. */
    fun current(): PdeRuntime {
      val root = (System.getProperty(ROOT_PROPERTY) ?: System.getenv(ROOT_ENV))
        ?.takeIf { it.isNotBlank() }
        ?.let { Paths.get(it) }
        ?: Paths.get(System.getProperty("user.home"), ".cache", "pde", "runtimes")
      return PdeRuntime(root.toAbsolutePath().normalize(), cliVersion())
    }

    /** The repository `pde runtimes install` uses without `--repository`: [REPOSITORY_PROPERTY], [REPOSITORY_ENV] or [DEFAULT_REPOSITORY]. */
    fun configuredRepository(): String =
      (System.getProperty(REPOSITORY_PROPERTY) ?: System.getenv(REPOSITORY_ENV))?.trim()?.takeIf { it.isNotEmpty() }
        ?: DEFAULT_REPOSITORY

    /** The version of this CLI build, from the jar manifest; [UNVERSIONED] when run from classes. */
    fun cliVersion(): String =
      PdeRuntime::class.java.`package`?.implementationVersion?.takeIf { it.isNotBlank() } ?: UNVERSIONED

    /** The pinned bundles this CLI was built with; empty when the resource is missing. */
    fun bundledPins(): List<PinnedBundle> =
      PdeRuntime::class.java.getResourceAsStream(PINS_RESOURCE)?.use { input ->
        parsePins(String(input.readAllBytes(), StandardCharsets.UTF_8))
      } ?: emptyList()

    /** One pinned file name (`<bsn>_<version>[.jar]`) per line; blank lines and `#` comments are skipped. */
    fun parsePins(text: String): List<PinnedBundle> =
      text.lineSequence().map { it.trim() }.filter { it.isNotEmpty() && !it.startsWith("#") }.map(::PinnedBundle).toList()

    /** The app bundle of the distribution: `-Dpde.runtimes.appBundle`, else `lib/pde-runtime/cn.varsa.pde*.jar` next to the CLI's jars. */
    fun findBundledAppBundle(): Path? {
      System.getProperty(APP_BUNDLE_PROPERTY)?.takeIf { it.isNotBlank() }?.let { return Paths.get(it).toAbsolutePath().normalize() }
      return classPathSiblings().map { it.resolve(APP_BUNDLE_DIR) }.filter(Files::isDirectory).firstNotNullOfOrNull { dir ->
        Files.list(dir).use { stream ->
          stream.filter { it.fileName.toString().startsWith(APP_BUNDLE_BSN) && it.fileName.toString().endsWith(".jar") }.findFirst().orElse(null)
        }
      }?.toAbsolutePath()?.normalize()
    }

    /** The p2 installer of `pde target install`: `-Dpde.targetInstaller`, else `lib/target-installer-launcher.jar` next to the CLI's jars. */
    fun findTargetInstallerJar(): Path? {
      System.getProperty(TARGET_INSTALLER_PROPERTY)?.takeIf { it.isNotBlank() }?.let { return Paths.get(it).toAbsolutePath().normalize() }
      return classPathSiblings().map { it.resolve(TARGET_INSTALLER_JAR) }.firstOrNull(Files::isRegularFile)?.toAbsolutePath()?.normalize()
    }

    private fun classPathSiblings(): Sequence<Path> =
      System.getProperty("java.class.path").orEmpty().split(File.pathSeparatorChar).asSequence()
        .filter { it.isNotBlank() }
        .mapNotNull { runCatching { Paths.get(it).toAbsolutePath().parent }.getOrNull() }
        .distinct()

    /** The error an optional command prints when the runtime is not installed (or not usable for this pde). */
    fun missingMessage(command: String, runtime: PdeRuntime = current()): String {
      val invalid = runtime.invalidReason()
      val state = if (invalid == null) "is not installed" else "at ${runtime.installDir} is not usable ($invalid)"
      val install = if (invalid == null) "pde runtimes install" else "pde runtimes install --force"
      return "'$command' needs the pde runtime, which $state for pde ${runtime.cliVersion} " +
        (if (invalid == null) "(looked in ${runtime.installDir}). " else ". ") +
        "${Prerequisites.runFirst(install)} It installs the runtime from Eclipse's p2 repository; " +
        "'pde runtimes install --from <pde-runtime-${runtime.cliVersion}.zip>' installs a locally built archive instead."
    }

    /** A p2 repository given as a URL or as a local directory. */
    internal fun toRepositoryUri(repository: String): URI {
      val trimmed = repository.trim()
      if (trimmed.isEmpty()) throw PdeRuntimeInstallException("The p2 repository is empty.")
      if (!trimmed.contains("://") && !trimmed.startsWith("file:")) {
        return Paths.get(trimmed).toAbsolutePath().normalize().toUri()
      }
      return runCatching { URI(trimmed) }.getOrElse { throw PdeRuntimeInstallException("Not a p2 repository URL: $trimmed") }
    }

    /** A target definition with one InstallableUnit location: [repository] and each pin at its exact version. */
    internal fun targetDefinition(repository: URI, pins: List<PinnedBundle>): String = buildString {
      appendLine("""<?xml version="1.0" encoding="UTF-8" standalone="no"?>""")
      appendLine("""<?pde version="3.8"?>""")
      appendLine("""<target name="pde-runtime">""")
      appendLine("  <locations>")
      appendLine("""    <location includeAllPlatforms="false" includeConfigurePhase="false" includeMode="planner" includeSource="false" type="InstallableUnit">""")
      appendLine("""      <repository location="${xmlEscape(repository.toString())}"/>""")
      pins.forEach { appendLine("""      <unit id="${xmlEscape(it.bsn)}" version="${xmlEscape(it.version)}"/>""") }
      appendLine("    </location>")
      appendLine("  </locations>")
      appendLine("</target>")
    }

    private fun installFailure(repository: URI, exit: Int): String {
      val what = when (exit) {
        2 -> "the repository could not be loaded (is it reachable?)"
        3 -> "pinned bundles are missing from it (listed above)"
        4 -> "the pinned bundles could not be resolved together (see the status above)"
        5 -> "downloading or verifying the bundles failed (see the status above)"
        else -> "the p2 installer exited with code $exit (see its output above)"
      }
      return "Installing the pde runtime from $repository failed: $what. " +
        "Use --repository <url> (or $REPOSITORY_ENV) for a mirror of $DEFAULT_REPOSITORY, " +
        "or --from <zip> for a locally built archive."
    }

    private fun xmlEscape(value: String): String =
      value.replace("&", "&amp;").replace("<", "&lt;").replace(">", "&gt;").replace("\"", "&quot;")

    private fun escapeProperty(value: String): String = value.replace("\\", "\\\\")

    private fun sameContent(a: Path, b: Path): Boolean =
      Files.isRegularFile(a) && Files.isRegularFile(b) && Files.size(a) == Files.size(b) && sha256(a) == sha256(b)

    fun sha256(file: Path): String {
      val digest = MessageDigest.getInstance("SHA-256")
      Files.newInputStream(file).use { input ->
        val buffer = ByteArray(1 shl 16)
        while (true) {
          val read = input.read(buffer)
          if (read < 0) break
          digest.update(buffer, 0, read)
        }
      }
      return digest.digest().joinToString("") { "%02x".format(it) }
    }

    private fun extractZip(zip: Path, destination: Path) {
      val archive = try {
        ZipFile(zip.toFile())
      } catch (e: java.util.zip.ZipException) {
        throw PdeRuntimeInstallException("${zip.fileName} is not a zip archive: ${e.message}")
      }
      archive.use {
        archive.entries().asSequence().forEach { entry ->
          val output = destination.resolve(entry.name).normalize()
          if (!output.startsWith(destination)) throw PdeRuntimeInstallException("Runtime archive entry escapes destination: ${entry.name}")
          if (entry.isDirectory) {
            Files.createDirectories(output)
          } else {
            output.parent?.let(Files::createDirectories)
            archive.getInputStream(entry).use { input -> Files.copy(input, output, StandardCopyOption.REPLACE_EXISTING) }
          }
        }
      }
    }

    internal fun deleteRecursively(path: Path) {
      if (!Files.exists(path)) return
      Files.walk(path).use { stream -> stream.sorted(Comparator.reverseOrder()).forEach(Files::delete) }
    }
  }
}

/**
 * One line of the lock file: the file name p2 gives the bundle in a bundle pool, `<bsn>_<version>.jar`, or
 * `<bsn>_<version>` for a bundle p2 unpacks into a directory.
 */
data class PinnedBundle(val fileName: String) {
  val bsn: String get() = fileName.removeSuffix(".jar").substringBeforeLast('_')
  val version: String get() = fileName.removeSuffix(".jar").substringAfterLast('_')
  internal val key: String get() = key(fileName)

  init {
    require(fileName.removeSuffix(".jar").contains('_')) { "Pinned bundle '$fileName' is not <bsn>_<version>[.jar]" }
  }

  /** Names the bundle may have in a bundle pool: as pinned, or jar and directory forms swapped. */
  internal fun candidates(): List<String> = listOf(fileName, fileName.removeSuffix(".jar"), fileName.removeSuffix(".jar") + ".jar").distinct()

  companion object {
    /** `<bsn>_<version>` of a bundle file name, the same for its jar and directory forms. */
    internal fun key(fileName: String): String = fileName.removeSuffix(".jar")
  }
}

/** A validated runtime directory: `pde-runtime.properties` plus `plugins/` with the pinned bundles and the app bundle. */
data class InstalledPdeRuntime(val dir: Path, val version: String, val bundleCount: Int) {
  val plugins: Path get() = dir.resolve("plugins")
}

class PdeRuntimeInstallException(message: String) : RuntimeException(message)

/** Thrown by code paths without an exit code of their own when the runtime is missing. */
class PdeRuntimeMissingException(message: String) : IllegalStateException(message)
