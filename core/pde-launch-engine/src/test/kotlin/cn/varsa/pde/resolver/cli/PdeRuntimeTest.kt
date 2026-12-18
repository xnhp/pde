package cn.varsa.pde.resolver.cli

import com.sun.net.httpserver.HttpServer
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import java.io.ByteArrayOutputStream
import java.net.InetSocketAddress
import java.nio.charset.StandardCharsets
import java.nio.file.Files
import java.nio.file.Path
import java.util.jar.Attributes
import java.util.jar.JarOutputStream
import java.util.jar.Manifest
import java.util.zip.ZipEntry
import java.util.zip.ZipOutputStream
import kotlin.test.assertContains
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertFalse
import kotlin.test.assertNotEquals
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertTrue

class PdeRuntimeTest {
  @Rule @JvmField val tmp = TemporaryFolder()

  private fun runtime(version: String = "1.2.3", baseUrl: String = PdeRuntime.releaseBaseUrl(PdeRuntime.DEFAULT_RELEASE_REPOSITORY)) =
    PdeRuntime(tmp.root.toPath().resolve("runtimes"), version, baseUrl)

  @Test
  fun `nothing is installed in an empty root`() {
    val runtime = runtime()
    assertNull(runtime.installed())
    assertEquals(emptyList(), runtime.installedVersions())
    assertEquals(tmp.root.toPath().resolve("runtimes").resolve("1.2.3"), runtime.installDir)
  }

  @Test
  fun `install from a local archive puts the runtime under the CLI version`() {
    val runtime = runtime()
    val archive = writeFakeRuntimeArchive(tmp.root.toPath().resolve("pde-runtime-1.2.3.zip"), "1.2.3")

    val installed = runtime.installFromArchive(archive)

    assertEquals(runtime.installDir, installed.dir)
    assertEquals("1.2.3", installed.version)
    assertEquals(installed, runtime.installed())
    assertEquals(listOf("1.2.3"), runtime.installedVersions())
    // No staging directories are left behind.
    assertEquals(listOf("1.2.3"), Files.list(runtime.root).use { s -> s.map { it.fileName.toString() }.toList() })
  }

  @Test
  fun `install replaces an existing install of the same version`() {
    val runtime = runtime()
    val archive = writeFakeRuntimeArchive(tmp.root.toPath().resolve("a.zip"), "1.2.3")
    runtime.installFromArchive(archive)
    val stale = runtime.installDir.resolve("plugins").resolve("stale.jar")
    Files.writeString(stale, "x")

    runtime.installFromArchive(archive)

    assertFalse(Files.exists(stale))
    assertNotNull(runtime.installed())
  }

  @Test
  fun `archive of another version is refused`() {
    val runtime = runtime()
    val archive = writeFakeRuntimeArchive(tmp.root.toPath().resolve("pde-runtime-9.9.9.zip"), "9.9.9")

    val error = assertFailsWith<PdeRuntimeInstallException> { runtime.installFromArchive(archive) }

    assertContains(error.message!!, "9.9.9")
    assertContains(error.message!!, "1.2.3")
    assertNull(runtime.installed())
  }

  @Test
  fun `sha256 mismatch against the sibling sha256 file is refused`() {
    val runtime = runtime()
    val archive = writeFakeRuntimeArchive(tmp.root.toPath().resolve("pde-runtime-1.2.3.zip"), "1.2.3")
    Files.writeString(archive.resolveSibling("pde-runtime-1.2.3.zip.sha256"), "${"0".repeat(64)}  pde-runtime-1.2.3.zip\n")

    val error = assertFailsWith<PdeRuntimeInstallException> { runtime.installFromArchive(archive) }

    assertContains(error.message!!, "sha256 mismatch")
    assertNull(runtime.installed())
  }

  @Test
  fun `matching sibling sha256 file is accepted`() {
    val runtime = runtime()
    val archive = writeFakeRuntimeArchive(tmp.root.toPath().resolve("pde-runtime-1.2.3.zip"), "1.2.3")
    Files.writeString(archive.resolveSibling("pde-runtime-1.2.3.zip.sha256"), "${PdeRuntime.sha256(archive)}  pde-runtime-1.2.3.zip\n")

    assertNotNull(runtime.installFromArchive(archive))
  }

  @Test
  fun `archive without runtime properties is refused`() {
    val archive = tmp.root.toPath().resolve("not-a-runtime.zip")
    ZipOutputStream(Files.newOutputStream(archive)).use { zip ->
      zip.putNextEntry(ZipEntry("plugins/a.txt")); zip.write(1); zip.closeEntry()
    }
    val error = assertFailsWith<PdeRuntimeInstallException> { runtime().installFromArchive(archive) }
    assertContains(error.message!!, PdeRuntime.PROPERTIES_FILE)
  }

  @Test
  fun `archive without Equinox is refused and leaves nothing installed`() {
    val runtime = runtime()
    val archive = tmp.root.toPath().resolve("pde-runtime-1.2.3.zip")
    ZipOutputStream(Files.newOutputStream(archive)).use { zip ->
      zip.putNextEntry(ZipEntry(PdeRuntime.PROPERTIES_FILE)); zip.write("version=1.2.3\n".toByteArray()); zip.closeEntry()
      zip.putNextEntry(ZipEntry("plugins/")); zip.closeEntry()
    }
    val error = assertFailsWith<PdeRuntimeInstallException> { runtime.installFromArchive(archive) }
    assertContains(error.message!!, "org.eclipse.equinox.launcher")
    assertNull(runtime.installed())
    assertEquals(emptyList(), runtime.installedVersions())
  }

  @Test
  fun `remove deletes this version only and removeAll deletes every version`() {
    val root = tmp.root.toPath().resolve("runtimes")
    val current = PdeRuntime(root, "1.2.3")
    val other = PdeRuntime(root, "1.0.0")
    current.installFromArchive(writeFakeRuntimeArchive(tmp.root.toPath().resolve("c.zip"), "1.2.3"))
    other.installFromArchive(writeFakeRuntimeArchive(tmp.root.toPath().resolve("o.zip"), "1.0.0"))

    assertTrue(current.remove())
    assertFalse(current.remove())
    assertEquals(listOf("1.0.0"), current.installedVersions())
    assertEquals(listOf("1.0.0"), current.removeAll())
    assertEquals(emptyList(), current.installedVersions())
  }

  @Test
  fun `asset url follows the cli release tag scheme`() {
    val runtime = runtime(baseUrl = "https://example.org/releases/download/")
    assertEquals("https://example.org/releases/download/cli/v1.2.3/pde-runtime-1.2.3.zip", runtime.assetUrl)
  }

  @Test
  fun `default download source is the release repository stamped into the build`() {
    // The test classpath carries the generated pde-release.properties. The build passes the repository
    // it stamped (-PpdeReleaseRepository, else the default), so the release workflow's check passes
    // from any repository.
    val stamped = System.getProperty("pde.test.releaseRepository")
    assertEquals(stamped, PdeRuntime.releaseRepository())
    assertEquals("knime-sandbox/pde", PdeRuntime.DEFAULT_RELEASE_REPOSITORY)
    assertEquals(
      "https://github.com/$stamped/releases/download/cli/v1.2.3/pde-runtime-1.2.3.zip",
      PdeRuntime(tmp.root.toPath(), "1.2.3").assetUrl
    )
    assertEquals("https://github.com/acme/pde-fork/releases/download", PdeRuntime.releaseBaseUrl("acme/pde-fork"))
  }

  @Test
  fun `base url override replaces the stamped repository`() {
    val saved = System.getProperty(PdeRuntime.BASE_URL_PROPERTY)
    try {
      System.setProperty(PdeRuntime.BASE_URL_PROPERTY, "http://mirror.example/dl")
      assertEquals("http://mirror.example/dl/cli/v${PdeRuntime.cliVersion()}/pde-runtime-${PdeRuntime.cliVersion()}.zip", PdeRuntime.current().assetUrl)
    } finally {
      if (saved == null) System.clearProperty(PdeRuntime.BASE_URL_PROPERTY) else System.setProperty(PdeRuntime.BASE_URL_PROPERTY, saved)
    }
  }

  @Test
  fun `install from release downloads the asset and checks its sha256`() {
    val archive = writeFakeRuntimeArchive(tmp.root.toPath().resolve("served.zip"), "1.2.3")
    withServer(mapOf(
      "/cli/v1.2.3/pde-runtime-1.2.3.zip" to Files.readAllBytes(archive),
      "/cli/v1.2.3/pde-runtime-1.2.3.zip.sha256" to "${PdeRuntime.sha256(archive)}  pde-runtime-1.2.3.zip\n".toByteArray()
    )) { baseUrl ->
      val runtime = runtime(baseUrl = baseUrl)
      val installed = runtime.installFromRelease()
      assertEquals(runtime.installDir, installed.dir)
      // The download is not left in the runtimes root.
      assertEquals(listOf("1.2.3"), Files.list(runtime.root).use { s -> s.map { it.fileName.toString() }.toList() })
    }
  }

  @Test
  fun `install from release refuses a download with the wrong sha256`() {
    val archive = writeFakeRuntimeArchive(tmp.root.toPath().resolve("served.zip"), "1.2.3")
    withServer(mapOf(
      "/cli/v1.2.3/pde-runtime-1.2.3.zip" to Files.readAllBytes(archive),
      "/cli/v1.2.3/pde-runtime-1.2.3.zip.sha256" to "${"a".repeat(64)}  pde-runtime-1.2.3.zip\n".toByteArray()
    )) { baseUrl ->
      val runtime = runtime(baseUrl = baseUrl)
      val error = assertFailsWith<PdeRuntimeInstallException> { runtime.installFromRelease() }
      assertContains(error.message!!, "sha256 mismatch")
      assertNull(runtime.installed())
    }
  }

  @Test
  fun `install from release reports a missing release`() {
    withServer(emptyMap()) { baseUrl ->
      val error = assertFailsWith<PdeRuntimeInstallException> { runtime(baseUrl = baseUrl).installFromRelease() }
      assertContains(error.message!!, "HTTP 404")
    }
  }

  @Test
  fun `unversioned development build cannot install from a release`() {
    val error = assertFailsWith<PdeRuntimeInstallException> { runtime(version = PdeRuntime.UNVERSIONED).installFromRelease() }
    assertContains(error.message!!, "--from")
  }

  @Test
  fun `missing message names the install command`() {
    val message = PdeRuntime.missingMessage("pde format", runtime())
    assertContains(message, "pde format")
    assertContains(message, "pde runtimes install")
  }

  @Test
  fun `equinox launch is refused with the install hint when no runtime is installed`() {
    val logged = captureSevere {
      assertNull(resolveInstalledEquinoxAppRuntime(tmp.newFolder("out").toPath(), JDT_BUILD_APPLICATION_ID, "pde jdt-workspace build", pdeRuntime = runtime()))
    }
    assertContains(logged, "pde runtimes install")
  }

  @Test
  fun `equinox launch configuration points into the shared runtime and is reused until cleaned`() {
    val runtime = runtime()
    runtime.installFromArchive(writeFakeRuntimeArchive(tmp.root.toPath().resolve("r.zip"), "1.2.3"))
    val outputRoot = tmp.newFolder("out").toPath()
    val legacy = outputRoot.resolve("runtime-jdt-build-runtime.zip").also { Files.createDirectories(it.resolve("plugins")) }

    val first = assertNotNull(resolveInstalledEquinoxAppRuntime(outputRoot, JDT_BUILD_APPLICATION_ID, "pde jdt-workspace build", pdeRuntime = runtime))

    assertTrue(first.launcherExecutable.startsWith(runtime.installDir))
    assertTrue(first.configurationDir.startsWith(outputRoot))
    assertFalse(Files.exists(legacy))
    val configIni = Files.readString(first.configurationDir.resolve("config.ini"))
    assertContains(configIni, "eclipse.application=$JDT_BUILD_APPLICATION_ID")
    assertContains(configIni, runtime.installDir.toUri().toString())
    val bundlesInfo = Files.readString(first.configurationDir.resolve("org.eclipse.equinox.simpleconfigurator/bundles.info"))
    assertContains(bundlesInfo, "org.eclipse.osgi,")
    assertContains(bundlesInfo, runtime.installDir.resolve("plugins").toUri().toString())

    val marker = first.configurationDir.resolve("marker")
    Files.writeString(marker, "keep")
    resolveInstalledEquinoxAppRuntime(outputRoot, JDT_BUILD_APPLICATION_ID, "pde jdt-workspace build", pdeRuntime = runtime)
    assertTrue(Files.exists(marker))

    resolveInstalledEquinoxAppRuntime(outputRoot, JDT_BUILD_APPLICATION_ID, "pde jdt-workspace build", cleanRuntime = true, pdeRuntime = runtime)
    assertFalse(Files.exists(marker))
    // The shared runtime itself is not written to.
    assertEquals(listOf("plugins", PdeRuntime.PROPERTIES_FILE).sorted(), Files.list(runtime.installDir).use { s -> s.map { it.fileName.toString() }.sorted().toList() })
  }

  @Test
  fun `equinox launch configuration leaves lazy bundles to their activation policy`() {
    val runtime = runtime()
    runtime.installFromArchive(
      writeFakeRuntimeArchive(
        tmp.root.toPath().resolve("r.zip"), "1.2.3",
        lazyBundles = listOf("org.eclipse.core.runtime" to "3.32.0", "org.eclipse.debug.core" to "3.22.0")
      )
    )
    val config = assertNotNull(resolveInstalledEquinoxAppRuntime(tmp.newFolder("out").toPath(), JDT_BUILD_APPLICATION_ID, "b", pdeRuntime = runtime))
      .configurationDir
    val startMarks = Files.readAllLines(config.resolve("org.eclipse.equinox.simpleconfigurator/bundles.info"))
      .filterNot { it.startsWith("#") }
      .associate { line -> line.split(',').let { it[0] to it[4] } }
    assertEquals("true", startMarks["org.eclipse.osgi"])
    assertEquals("true", startMarks["org.eclipse.equinox.simpleconfigurator"])
    // The application launcher needs org.eclipse.core.runtime started; any other lazy bundle starts on first use.
    assertEquals("true", startMarks["org.eclipse.core.runtime"])
    assertEquals("false", startMarks["org.eclipse.debug.core"])
  }

  @Test
  fun `equinox launch configuration of an older layout is rewritten`() {
    val runtime = runtime()
    runtime.installFromArchive(writeFakeRuntimeArchive(tmp.root.toPath().resolve("r.zip"), "1.2.3"))
    val outputRoot = tmp.newFolder("out").toPath()
    val first = assertNotNull(resolveInstalledEquinoxAppRuntime(outputRoot, JDT_BUILD_APPLICATION_ID, "b", pdeRuntime = runtime))
    val stampFile = first.configurationDir.resolveSibling(EQUINOX_RUNTIME_STAMP_FILE)
    Files.writeString(stampFile, Files.readString(stampFile).lineSequence().filterNot { it.startsWith("layout=") }.joinToString("\n"))
    val marker = Files.writeString(first.configurationDir.resolve("marker"), "stale")

    resolveInstalledEquinoxAppRuntime(outputRoot, JDT_BUILD_APPLICATION_ID, "b", pdeRuntime = runtime)

    assertFalse(Files.exists(marker))
  }

  @Test
  fun `each application gets its own configuration area`() {
    val runtime = runtime()
    runtime.installFromArchive(writeFakeRuntimeArchive(tmp.root.toPath().resolve("r.zip"), "1.2.3"))
    val outputRoot = tmp.newFolder("out").toPath()
    val build = assertNotNull(resolveInstalledEquinoxAppRuntime(outputRoot, JDT_BUILD_APPLICATION_ID, "b", pdeRuntime = runtime))
    val setup = assertNotNull(resolveInstalledEquinoxAppRuntime(outputRoot, WORKSPACE_SETUP_APPLICATION_ID, "s", pdeRuntime = runtime))
    assertNotEquals(build.configurationDir, setup.configurationDir)
    assertEquals(build.launcherExecutable, setup.launcherExecutable)
  }

  private fun captureSevere(block: () -> Unit): String {
    val logger = java.util.logging.Logger.getLogger("pde-launch-engine")
    val out = ByteArrayOutputStream()
    val handler = java.util.logging.StreamHandler(out, java.util.logging.SimpleFormatter())
    logger.addHandler(handler)
    try {
      block()
    } finally {
      handler.flush()
      logger.removeHandler(handler)
    }
    return out.toString(StandardCharsets.UTF_8)
  }

  private fun withServer(files: Map<String, ByteArray>, block: (String) -> Unit) {
    val server = HttpServer.create(InetSocketAddress("127.0.0.1", 0), 0)
    server.createContext("/") { exchange ->
      val body = files[exchange.requestURI.path]
      if (body == null) {
        exchange.sendResponseHeaders(404, -1)
      } else {
        exchange.sendResponseHeaders(200, body.size.toLong())
        exchange.responseBody.use { it.write(body) }
      }
      exchange.close()
    }
    server.start()
    try {
      block("http://127.0.0.1:${server.address.port}")
    } finally {
      server.stop(0)
    }
  }

  companion object {
    /** A runtime archive with just enough in it to pass validation: properties, launcher, framework. */
    fun writeFakeRuntimeArchive(archive: Path, version: String, lazyBundles: List<Pair<String, String>> = emptyList()): Path {
      ZipOutputStream(Files.newOutputStream(archive)).use { zip ->
        zip.putNextEntry(ZipEntry(PdeRuntime.PROPERTIES_FILE))
        zip.write("version=$version\n".toByteArray())
        zip.closeEntry()
        zip.putNextEntry(ZipEntry("plugins/"))
        zip.closeEntry()
        listOf(
          "org.eclipse.osgi" to "3.22.0",
          "org.eclipse.equinox.launcher" to "1.6.900",
          "org.eclipse.equinox.simpleconfigurator" to "1.5.300"
        ).forEach { (bsn, bundleVersion) ->
          zip.putNextEntry(ZipEntry("plugins/${bsn}_$bundleVersion.jar"))
          zip.write(bundleJar(bsn, bundleVersion))
          zip.closeEntry()
        }
        lazyBundles.forEach { (bsn, bundleVersion) ->
          zip.putNextEntry(ZipEntry("plugins/${bsn}_$bundleVersion.jar"))
          zip.write(bundleJar(bsn, bundleVersion, lazy = true))
          zip.closeEntry()
        }
      }
      return archive
    }

    private fun bundleJar(bsn: String, version: String, lazy: Boolean = false): ByteArray {
      val manifest = Manifest().apply {
        mainAttributes[Attributes.Name.MANIFEST_VERSION] = "1.0"
        mainAttributes.putValue("Bundle-SymbolicName", bsn)
        mainAttributes.putValue("Bundle-Version", version)
        if (lazy) mainAttributes.putValue("Bundle-ActivationPolicy", "lazy")
      }
      val bytes = ByteArrayOutputStream()
      JarOutputStream(bytes, manifest).use { }
      return bytes.toByteArray()
    }
  }
}
