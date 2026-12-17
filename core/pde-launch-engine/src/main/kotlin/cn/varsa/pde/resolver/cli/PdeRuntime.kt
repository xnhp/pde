package cn.varsa.pde.resolver.cli

import java.io.IOException
import java.net.URI
import java.net.http.HttpClient
import java.net.http.HttpRequest
import java.net.http.HttpResponse
import java.nio.charset.StandardCharsets
import java.nio.file.Files
import java.nio.file.Path
import java.nio.file.Paths
import java.nio.file.StandardCopyOption
import java.security.MessageDigest
import java.time.Duration
import java.util.Properties
import java.util.zip.ZipFile

/**
 * The shared Equinox runtime of the optional commands (`pde api-baseline check`, `pde format`,
 * `pde jdt-workspace init|build`, `pde lsp init|run`).
 *
 * The runtime is not part of the CLI distribution. `pde runtimes install` puts it into
 * `<root>/<cli-version>/` (root: `~/.cache/pde/runtimes`), and the commands that need it only look
 * there ([installed]); nothing downloads it implicitly. The runtime contains pde's own app bundle,
 * so it has to come from the same build as the CLI: an archive whose `pde-runtime.properties`
 * names another version is refused.
 */
class PdeRuntime(
  val root: Path,
  val cliVersion: String,
  private val releaseBaseUrl: String = releaseBaseUrl(DEFAULT_RELEASE_REPOSITORY)
) {
  /** Where the runtime of this CLI version is (or would be) installed. */
  val installDir: Path get() = root.resolve(cliVersion)

  /** File name of the release asset of this CLI version. */
  val assetName: String get() = "pde-runtime-$cliVersion.zip"

  /** URL of the release asset of this CLI version; the sha256 is at the same URL plus `.sha256`. */
  val assetUrl: String get() = "${releaseBaseUrl.trimEnd('/')}/cli/v$cliVersion/$assetName"

  /** The installed runtime of this CLI version, or null when there is none (or it is incomplete). Never downloads. */
  fun installed(): InstalledPdeRuntime? = validate(installDir).getOrNull()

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
   * Installs the runtime from a local [archive]. When [expectedSha256] is null and a `<archive>.sha256`
   * file exists next to it, that file is checked. Replaces an existing install of this version.
   */
  fun installFromArchive(archive: Path, expectedSha256: String? = null): InstalledPdeRuntime {
    if (!Files.isRegularFile(archive)) throw PdeRuntimeInstallException("Runtime archive not found: ${archive.toAbsolutePath().normalize()}")
    val expected = expectedSha256 ?: readSha256File(archive.resolveSibling("${archive.fileName}.sha256"))
    if (expected != null) verifySha256(archive, expected)
    val archiveVersion = readArchiveVersion(archive)
    if (archiveVersion != cliVersion) {
      throw PdeRuntimeInstallException(
        "Runtime archive ${archive.fileName} is for pde $archiveVersion, but this CLI is $cliVersion. " +
          "The runtime contains pde's own app bundle and must match the CLI version exactly."
      )
    }
    Files.createDirectories(root)
    val staging = Files.createTempDirectory(root, ".$cliVersion.partial-")
    try {
      extractZip(archive, staging)
      val runtime = validate(staging).getOrElse { throw PdeRuntimeInstallException("Invalid runtime archive ${archive.fileName}: ${it.message}") }
      check(runtime.version == cliVersion)
      deleteRecursively(installDir)
      Files.move(staging, installDir, StandardCopyOption.ATOMIC_MOVE)
    } finally {
      deleteRecursively(staging)
    }
    return installed() ?: throw PdeRuntimeInstallException("Runtime installed to $installDir but does not validate.")
  }

  /** Downloads the release asset of this CLI version, checks its sha256 and installs it. */
  fun installFromRelease(log: (String) -> Unit = {}): InstalledPdeRuntime {
    if (cliVersion == UNVERSIONED) {
      throw PdeRuntimeInstallException(
        "This pde is a development build without a version, so there is no release runtime for it. " +
          "Build one with './gradlew :pde-runtime:runtimeDist' and install it with 'pde runtimes install --from <zip>'."
      )
    }
    val client = HttpClient.newBuilder()
      .followRedirects(HttpClient.Redirect.NORMAL)
      .connectTimeout(Duration.ofSeconds(30))
      .build()
    log("Downloading $assetUrl.sha256")
    val shaText = String(httpGet(client, "$assetUrl.sha256"), StandardCharsets.UTF_8)
    val expected = parseSha256(shaText) ?: throw PdeRuntimeInstallException("No sha256 found in $assetUrl.sha256")
    Files.createDirectories(root)
    val download = Files.createTempFile(root, ".$assetName.", ".download")
    try {
      log("Downloading $assetUrl")
      httpDownload(client, assetUrl, download)
      log("Downloaded ${Files.size(download) / (1024 * 1024)} MB")
      return installFromArchive(download, expected)
    } finally {
      Files.deleteIfExists(download)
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

  private fun validate(dir: Path): Result<InstalledPdeRuntime> = runCatching {
    val propertiesFile = dir.resolve(PROPERTIES_FILE)
    require(Files.isRegularFile(propertiesFile)) { "missing $PROPERTIES_FILE" }
    val properties = Properties().apply { Files.newInputStream(propertiesFile).use(::load) }
    val version = properties.getProperty("version")?.trim().orEmpty()
    require(version.isNotEmpty()) { "$PROPERTIES_FILE has no version" }
    val plugins = dir.resolve("plugins")
    require(Files.isDirectory(plugins)) { "missing plugins/ directory" }
    val names = Files.list(plugins).use { stream -> stream.map { it.fileName.toString() }.toList() }
    require(names.any { it.startsWith("org.eclipse.equinox.launcher_") && it.endsWith(".jar") }) { "plugins/ has no org.eclipse.equinox.launcher" }
    require(names.any { it.startsWith("org.eclipse.osgi_") }) { "plugins/ has no org.eclipse.osgi" }
    InstalledPdeRuntime(dir, version, names.size)
  }

  companion object {
    const val PROPERTIES_FILE = "pde-runtime.properties"
    /** Used when the build did not stamp a repository (see `pdeReleaseRepository` in the Gradle build). */
    const val DEFAULT_RELEASE_REPOSITORY = "knime-sandbox/pde"
    private const val RELEASE_PROPERTIES_RESOURCE = "pde-release.properties"
    const val UNVERSIONED = "0.0.0"

    /** Overrides the runtimes root (default `~/.cache/pde/runtimes`). */
    const val ROOT_PROPERTY = "pde.runtimes.dir"
    const val ROOT_ENV = "PDE_RUNTIMES_DIR"
    /** Overrides the release download base (default: the releases of [releaseRepository]). */
    const val BASE_URL_PROPERTY = "pde.runtimes.baseUrl"
    const val BASE_URL_ENV = "PDE_RUNTIMES_BASE_URL"

    /** The runtime location of the running CLI, honouring the overrides above. */
    fun current(): PdeRuntime {
      val root = (System.getProperty(ROOT_PROPERTY) ?: System.getenv(ROOT_ENV))
        ?.takeIf { it.isNotBlank() }
        ?.let { Paths.get(it) }
        ?: Paths.get(System.getProperty("user.home"), ".cache", "pde", "runtimes")
      val baseUrl = (System.getProperty(BASE_URL_PROPERTY) ?: System.getenv(BASE_URL_ENV))
        ?.takeIf { it.isNotBlank() }
        ?: releaseBaseUrl(releaseRepository())
      return PdeRuntime(root.toAbsolutePath().normalize(), cliVersion(), baseUrl)
    }

    /** `https://github.com/<repository>/releases/download`. */
    fun releaseBaseUrl(repository: String): String = "https://github.com/${repository.trim().trim('/')}/releases/download"

    /**
     * The GitHub repository (`owner/name`) this build was released from, stamped into
     * `pde-release.properties` by the build; [DEFAULT_RELEASE_REPOSITORY] when it is absent.
     */
    fun releaseRepository(): String {
      val properties = Properties()
      PdeRuntime::class.java.getResourceAsStream(RELEASE_PROPERTIES_RESOURCE)?.use(properties::load)
      return properties.getProperty("repository")?.trim()?.takeIf { it.isNotEmpty() } ?: DEFAULT_RELEASE_REPOSITORY
    }

    /** The version of this CLI build, from the jar manifest; [UNVERSIONED] when run from classes. */
    fun cliVersion(): String =
      PdeRuntime::class.java.`package`?.implementationVersion?.takeIf { it.isNotBlank() } ?: UNVERSIONED

    /** The error an optional command prints when the runtime is not installed. */
    fun missingMessage(command: String, runtime: PdeRuntime = current()): String =
      "'$command' needs the pde runtime, which is not installed for pde ${runtime.cliVersion} " +
        "(looked in ${runtime.installDir}). Run 'pde runtimes install' to download it " +
        "(or 'pde runtimes install --from <pde-runtime-${runtime.cliVersion}.zip>' for a local archive)."

    internal fun readArchiveVersion(archive: Path): String = try {
      ZipFile(archive.toFile()).use { zip ->
        val entry = zip.getEntry(PROPERTIES_FILE)
          ?: throw PdeRuntimeInstallException("${archive.fileName} is not a pde runtime archive: no $PROPERTIES_FILE")
        val properties = Properties().apply { zip.getInputStream(entry).use(::load) }
        properties.getProperty("version")?.trim()?.takeIf { it.isNotEmpty() }
          ?: throw PdeRuntimeInstallException("$PROPERTIES_FILE in ${archive.fileName} has no version")
      }
    } catch (e: java.util.zip.ZipException) {
      throw PdeRuntimeInstallException("${archive.fileName} is not a zip archive: ${e.message}")
    }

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

    /** Parses `sha256sum` output (`<hex>  <name>`) or a bare hex digest. */
    internal fun parseSha256(text: String): String? =
      text.trim().split(Regex("\\s+")).firstOrNull()?.lowercase()?.takeIf { it.matches(Regex("[0-9a-f]{64}")) }

    private fun readSha256File(file: Path): String? {
      if (!Files.isRegularFile(file)) return null
      return parseSha256(Files.readString(file, StandardCharsets.UTF_8))
        ?: throw PdeRuntimeInstallException("No sha256 found in $file")
    }

    private fun verifySha256(archive: Path, expected: String) {
      val actual = sha256(archive)
      if (!actual.equals(expected.trim(), ignoreCase = true)) {
        throw PdeRuntimeInstallException("sha256 mismatch for ${archive.fileName}: expected $expected, got $actual")
      }
    }

    private fun httpGet(client: HttpClient, url: String): ByteArray {
      val response = send(client, url, HttpResponse.BodyHandlers.ofByteArray())
      return response.body()
    }

    private fun httpDownload(client: HttpClient, url: String, target: Path) {
      send(client, url, HttpResponse.BodyHandlers.ofFile(target))
    }

    private fun <T> send(client: HttpClient, url: String, handler: HttpResponse.BodyHandler<T>): HttpResponse<T> {
      val request = HttpRequest.newBuilder(URI(url)).timeout(Duration.ofMinutes(10)).GET().build()
      val response = try {
        client.send(request, handler)
      } catch (e: IOException) {
        throw PdeRuntimeInstallException("Download of $url failed: ${e.message ?: e.javaClass.simpleName}")
      }
      if (response.statusCode() !in 200..299) {
        throw PdeRuntimeInstallException(
          "Download of $url failed with HTTP ${response.statusCode()}" +
            if (response.statusCode() == 404) " (is there a release for this pde version?)" else ""
        )
      }
      return response
    }

    private fun extractZip(zip: Path, destination: Path) {
      ZipFile(zip.toFile()).use { archive ->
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

/** A validated runtime directory: `pde-runtime.properties` plus `plugins/` with Equinox in it. */
data class InstalledPdeRuntime(val dir: Path, val version: String, val bundleCount: Int) {
  val plugins: Path get() = dir.resolve("plugins")
}

class PdeRuntimeInstallException(message: String) : RuntimeException(message)

/** Thrown by code paths without an exit code of their own when the runtime is missing. */
class PdeRuntimeMissingException(message: String) : IllegalStateException(message)
