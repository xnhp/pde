package cn.varsa.pde.resolver.cli

import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import java.io.ByteArrayOutputStream
import java.nio.charset.StandardCharsets
import java.nio.file.Files
import java.nio.file.Path
import java.nio.file.Paths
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

  private val appBundle: Path by lazy { writeAppBundle(tmp.root.toPath().resolve("lib/pde-runtime/cn.varsa.pde-1.0.0.jar")) }

  private fun runtime(
    version: String = "1.2.3",
    pins: List<PinnedBundle> = PINS,
    app: Path? = appBundle,
    installer: PdeRuntime.P2Installer = PdeRuntime.P2Installer { _, _ -> error("no p2 installer in this test") }
  ) = PdeRuntime(tmp.root.toPath().resolve("runtimes"), version, pins, app, installer)

  /** A runtime archive as runtimeDist builds it: [pins] in plugins/, the app bundle, pde-runtime.properties. */
  private fun archive(
    name: String = "pde-runtime-1.2.3.zip",
    pins: List<PinnedBundle> = PINS,
    app: Path? = appBundle,
    extra: List<String> = emptyList(),
    lazy: Set<String> = emptySet()
  ): Path {
    val archive = tmp.root.toPath().resolve(name)
    ZipOutputStream(Files.newOutputStream(archive)).use { zip ->
      zip.putNextEntry(ZipEntry(PdeRuntime.PROPERTIES_FILE))
      zip.write("version=1.2.3\n".toByteArray())
      zip.closeEntry()
      zip.putNextEntry(ZipEntry("plugins/"))
      zip.closeEntry()
      (pins.map { it.fileName } + extra).forEach { fileName ->
        val pin = PinnedBundle(fileName)
        zip.putNextEntry(ZipEntry("plugins/${pin.bsn}_${pin.version}.jar"))
        zip.write(LocalP2Repository.bundleJar(pin.bsn, pin.version, lazy = pin.bsn in lazy))
        zip.closeEntry()
      }
      if (app != null) {
        zip.putNextEntry(ZipEntry("plugins/${app.fileName}"))
        zip.write(Files.readAllBytes(app))
        zip.closeEntry()
      }
    }
    return archive
  }

  /** A p2 installer stand-in: checks the target definition and puts [served] into the bundle pool. */
  private fun fakeInstaller(served: List<PinnedBundle>, exit: Int = 0, seen: MutableList<String> = mutableListOf()) =
    PdeRuntime.P2Installer { request, log ->
      seen += Files.readString(request.targetDefinition)
      log("installing ${served.size} units")
      val plugins = Files.createDirectories(request.bundlePool.resolve("plugins"))
      served.forEach { Files.write(plugins.resolve(it.fileName), LocalP2Repository.bundleJar(it.bsn, it.version)) }
      exit
    }

  @Test
  fun `nothing is installed in an empty root`() {
    val runtime = runtime()
    assertNull(runtime.installed())
    assertNull(runtime.invalidReason())
    assertEquals(emptyList(), runtime.installedVersions())
    assertEquals(tmp.root.toPath().resolve("runtimes").resolve("1.2.3"), runtime.installDir)
  }

  @Test
  fun `install from the repository installs the pins with the p2 installer and adds the app bundle`() {
    val seen = mutableListOf<String>()
    val runtime = runtime(installer = fakeInstaller(PINS + PinnedBundle("not.pinned_1.0.0.jar"), seen = seen))
    val log = mutableListOf<String>()

    val installed = runtime.installFromRepository("https://mirror.example/eclipse/2024-12") { log += it }

    assertEquals(runtime.installDir, installed.dir)
    assertEquals(installed, runtime.installed())
    val names = Files.list(installed.plugins).use { s -> s.map { it.fileName.toString() }.sorted().toList() }
    assertEquals((PINS.map { it.fileName } + appBundle.fileName.toString()).sorted(), names)
    assertEquals(PdeRuntime.sha256(appBundle), PdeRuntime.sha256(installed.plugins.resolve(appBundle.fileName)))
    val target = seen.single()
    assertContains(target, """<repository location="https://mirror.example/eclipse/2024-12"/>""")
    PINS.forEach { assertContains(target, """<unit id="${it.bsn}" version="${it.version}"/>""") }
    assertEquals(listOf("installing 4 units"), log)
    val properties = Files.readString(installed.dir.resolve(PdeRuntime.PROPERTIES_FILE))
    assertContains(properties, "version=1.2.3")
    assertContains(properties, "repository=https://mirror.example/eclipse/2024-12")
    // The p2 work area and the staging directory are gone.
    assertEquals(listOf("1.2.3"), Files.list(runtime.root).use { s -> s.map { it.fileName.toString() }.toList() })
  }

  @Test
  fun `a failing p2 installer names the repository and leaves nothing installed`() {
    val runtime = runtime(installer = fakeInstaller(emptyList(), exit = 2))

    val error = assertFailsWith<PdeRuntimeInstallException> { runtime.installFromRepository("https://unreachable.example/p2") }

    assertContains(error.message!!, "https://unreachable.example/p2")
    assertContains(error.message!!, "could not be loaded")
    assertContains(error.message!!, "--repository")
    assertNull(runtime.installed())
    assertEquals(emptyList<String>(), Files.list(runtime.root).use { s -> s.map { it.fileName.toString() }.toList() })
  }

  @Test
  fun `bundles missing from the repository are named with the repository`() {
    val runtime = runtime(installer = fakeInstaller(PINS.drop(1), exit = 3))
    val error = assertFailsWith<PdeRuntimeInstallException> { runtime.installFromRepository("https://mirror.example/p2") }
    assertContains(error.message!!, "https://mirror.example/p2")
    assertContains(error.message!!, "missing")
  }

  @Test
  fun `a pinned bundle the installer did not install is named`() {
    val runtime = runtime(installer = fakeInstaller(PINS.drop(1)))
    val error = assertFailsWith<PdeRuntimeInstallException> { runtime.installFromRepository("https://mirror.example/p2") }
    assertContains(error.message!!, PINS.first().fileName)
    assertContains(error.message!!, "https://mirror.example/p2")
    assertNull(runtime.installed())
  }

  @Test
  fun `a pde without its app bundle cannot install from the repository`() {
    val error = assertFailsWith<PdeRuntimeInstallException> { runtime(app = null).installFromRepository() }
    assertContains(error.message!!, "--from")
  }

  @Test
  fun `a local directory is taken as a file repository`() {
    val dir = tmp.newFolder("mirror").toPath()
    assertEquals(dir.toUri(), PdeRuntime.toRepositoryUri(dir.toString()))
    assertEquals("https://download.eclipse.org/releases/2024-12", PdeRuntime.toRepositoryUri(PdeRuntime.DEFAULT_REPOSITORY).toString())
  }

  @Test
  fun `install from a local archive puts the runtime under the CLI version`() {
    val runtime = runtime()

    val installed = runtime.installFromArchive(archive())

    assertEquals(runtime.installDir, installed.dir)
    assertEquals("1.2.3", installed.version)
    assertEquals(installed, runtime.installed())
    assertEquals(listOf("1.2.3"), runtime.installedVersions())
    assertContains(Files.readString(installed.dir.resolve(PdeRuntime.PROPERTIES_FILE)), "archive=")
    // No staging directories are left behind.
    assertEquals(listOf("1.2.3"), Files.list(runtime.root).use { s -> s.map { it.fileName.toString() }.toList() })
  }

  @Test
  fun `install replaces an existing install of the same version`() {
    val runtime = runtime()
    runtime.installFromArchive(archive())
    val stale = runtime.installDir.resolve("stale.txt")
    Files.writeString(stale, "x")

    runtime.installFromArchive(archive())

    assertFalse(Files.exists(stale))
    assertNotNull(runtime.installed())
  }

  @Test
  fun `archive missing a pinned bundle is refused`() {
    val runtime = runtime()
    val error = assertFailsWith<PdeRuntimeInstallException> { runtime.installFromArchive(archive(pins = PINS.drop(1))) }
    assertContains(error.message!!, PINS.first().fileName)
    assertNull(runtime.installed())
    assertEquals(emptyList(), runtime.installedVersions())
  }

  @Test
  fun `archive with a bundle that is not pinned is refused`() {
    val error = assertFailsWith<PdeRuntimeInstallException> { runtime().installFromArchive(archive(extra = listOf("org.example.other_1.0.0.jar"))) }
    assertContains(error.message!!, "org.example.other_1.0.0.jar")
    assertContains(error.message!!, "not pinned")
  }

  @Test
  fun `archive with the app bundle of another build is refused`() {
    val other = writeAppBundle(tmp.root.toPath().resolve("other/cn.varsa.pde-1.0.0.jar"), marker = "another build")
    val error = assertFailsWith<PdeRuntimeInstallException> { runtime().installFromArchive(archive(app = other)) }
    assertContains(error.message!!, "another pde build")
  }

  @Test
  fun `archive without an app bundle is refused`() {
    val error = assertFailsWith<PdeRuntimeInstallException> { runtime().installFromArchive(archive(app = null)) }
    assertContains(error.message!!, "no cn.varsa.pde app bundle")
  }

  @Test
  fun `a file that is not a zip is refused`() {
    val file = Files.writeString(tmp.root.toPath().resolve("runtime.zip"), "not a zip")
    val error = assertFailsWith<PdeRuntimeInstallException> { runtime().installFromArchive(file) }
    assertContains(error.message!!, "not a zip archive")
  }

  @Test
  fun `a runtime of other pins or another app bundle is not used, and the message asks for a reinstall`() {
    runtime().installFromArchive(archive())
    val newerPins = runtime(pins = PINS.dropLast(1) + PinnedBundle("org.eclipse.equinox.simpleconfigurator_1.5.400.jar"))
    val newerApp = runtime(app = writeAppBundle(tmp.root.toPath().resolve("new/cn.varsa.pde-1.0.0.jar"), marker = "new"))

    listOf(newerPins, newerApp).forEach { runtime ->
      assertNull(runtime.installed())
      assertNotNull(runtime.invalidReason())
      assertContains(PdeRuntime.missingMessage("pde format", runtime), "Run 'pde runtimes install --force' first.")
    }
    assertContains(newerPins.invalidReason()!!, "org.eclipse.equinox.simpleconfigurator_1.5.400.jar")
    assertContains(newerApp.invalidReason()!!, "another pde build")
  }

  @Test
  fun `remove deletes this version only and removeAll deletes every version`() {
    val current = runtime("1.2.3")
    val other = runtime("1.0.0")
    current.installFromArchive(archive())
    other.installFromArchive(archive())

    assertTrue(current.remove())
    assertFalse(current.remove())
    assertEquals(listOf("1.0.0"), current.installedVersions())
    assertEquals(listOf("1.0.0"), current.removeAll())
    assertEquals(emptyList(), current.installedVersions())
  }

  @Test
  fun `the default repository is the one the pins were resolved from`() {
    // p2Repositories in gradle.properties is what regeneratePinnedRuntimeBundles resolved runtime-bundles.lock against.
    assertEquals(System.getProperty("pde.test.p2Repositories"), PdeRuntime.DEFAULT_REPOSITORY)
  }

  @Test
  fun `the repository can be overridden by a system property`() {
    val saved = System.getProperty(PdeRuntime.REPOSITORY_PROPERTY)
    try {
      System.setProperty(PdeRuntime.REPOSITORY_PROPERTY, "https://mirror.example/2024-12")
      assertEquals("https://mirror.example/2024-12", PdeRuntime.configuredRepository())
      System.clearProperty(PdeRuntime.REPOSITORY_PROPERTY)
      if (System.getenv(PdeRuntime.REPOSITORY_ENV) == null) assertEquals(PdeRuntime.DEFAULT_REPOSITORY, PdeRuntime.configuredRepository())
    } finally {
      if (saved == null) System.clearProperty(PdeRuntime.REPOSITORY_PROPERTY) else System.setProperty(PdeRuntime.REPOSITORY_PROPERTY, saved)
    }
  }

  @Test
  fun `the CLI ships the pins of tools pde-runtime runtime-bundles lock`() {
    val lock = Paths.get(System.getProperty("pde.test.runtimeBundlesLock"))
    assertEquals(PdeRuntime.parsePins(Files.readString(lock)), PdeRuntime.bundledPins())
    assertTrue(PdeRuntime.bundledPins().any { it.bsn == "org.eclipse.equinox.launcher" }, "the launcher is pinned")
    assertTrue(PdeRuntime.bundledPins().none { it.bsn == PdeRuntime.APP_BUNDLE_BSN }, "the app bundle is not pinned")
  }

  @Test
  fun `pinned file names split into symbolic name and version`() {
    val jar = PinnedBundle("org.eclipse.core.runtime_3.32.0.v20241003-0436.jar")
    assertEquals("org.eclipse.core.runtime", jar.bsn)
    assertEquals("3.32.0.v20241003-0436", jar.version)
    val dir = PinnedBundle("com.sun.jna_5.15.0.v20240915-2000")
    assertEquals("com.sun.jna", dir.bsn)
    assertEquals("5.15.0.v20240915-2000", dir.version)
    assertEquals(listOf(jar, dir), PdeRuntime.parsePins("# comment\n\n${jar.fileName}\n${dir.fileName}\n"))
  }

  @Test
  fun `missing message names the install command`() {
    val message = PdeRuntime.missingMessage("pde format", runtime())
    assertContains(message, "'pde format'")
    assertContains(message, "Run 'pde runtimes install' first.")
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
    runtime.installFromArchive(archive())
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
    val lazyBundles = listOf("org.eclipse.core.runtime" to "3.32.0", "org.eclipse.debug.core" to "3.22.0")
    val runtime = runtime(pins = PINS + lazyBundles.map { (bsn, version) -> PinnedBundle("${bsn}_$version.jar") })
    runtime.installFromArchive(archive(lazy = lazyBundles.map { it.first }.toSet(), pins = runtime.pins))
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
    runtime.installFromArchive(archive())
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
    runtime.installFromArchive(archive())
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

  companion object {
    /** Just enough pins for a runtime that validates and launches: framework, launcher, simpleconfigurator. */
    val PINS = listOf(
      PinnedBundle("org.eclipse.osgi_3.22.0.jar"),
      PinnedBundle("org.eclipse.equinox.launcher_1.6.900.jar"),
      PinnedBundle("org.eclipse.equinox.simpleconfigurator_1.5.300.jar")
    )

    fun writeAppBundle(path: Path, marker: String = "this build"): Path {
      Files.createDirectories(path.parent)
      return Files.write(path, LocalP2Repository.bundleJar("cn.varsa.pde", "1.0.0" + if (marker == "this build") "" else ".${marker.replace(" ", "")}"))
    }
  }
}
